package top.ispace.wiseeye.stream

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import top.ispace.wiseeye.util.H264Utils
import top.ispace.wiseeye.util.H264Utils.nalType

/**
 * H.264 硬件编码器（MediaCodec，Surface 输入）。
 * 通过 [start] 返回一个输入 Surface，供相机（CameraX Preview）直接写入，实现零拷贝。
 */
class VideoEncoder {

    private var codec: MediaCodec? = null
    private var sink: VideoFrameSink? = null
    private var handlerThread: HandlerThread? = null
    private var pollThread: Thread? = null

    /** 编码器内部错误回调（在 codec 回调线程触发，调用方需自行切换线程）。 */
    var onError: ((String) -> Unit)? = null

    @Volatile
    var lastFrameTime = 0L
        private set

    fun start(width: Int, height: Int, fps: Int, bitrate: Int, sink: VideoFrameSink): Surface {
        this.sink = sink
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2) // GOP 2s，保证首屏与断线恢复
            setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
        }
        val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        c.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val inputSurface = c.createInputSurface()

        // 编码回调跑在后台线程，避免 RTP socket 发送触发 NetworkOnMainThreadException
        val ht = HandlerThread("VideoEncoderThread")
        ht.start()
        handlerThread = ht

        codec = c
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            // API 23+ 使用异步编码回调。
            c.setCallback(object : MediaCodec.Callback() {
                override fun onInputBufferAvailable(codec: MediaCodec, index: Int) {
                    // Surface 输入模式下无需处理输入 buffer
                }

                override fun onOutputBufferAvailable(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
                    handleOutputBuffer(codec, index, info)
                }

                override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) {
                    Log.e(TAG, "encoder error", e)
                    onError?.invoke(e.message ?: "MediaCodec error")
                }

                override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) {
                    handleOutputFormatChanged(format)
                }
            }, Handler(ht.looper))
            c.start()
        } else {
            // Android 5.0/5.1（API 21/22）没有 MediaCodec#setCallback，使用阻塞 polling 线程。
            c.start()
            pollThread = Thread({ pollOutput(c) }, "VideoEncoderPoll").also { it.start() }
        }
        return inputSurface
    }

    /** 解码/编码输出 buffer 的公共处理（异步回调与 API21 polling 共用）。 */
    private fun handleOutputBuffer(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
        try {
            val buffer = codec.getOutputBuffer(index)
            if (buffer != null && info.size > 0) {
                val data = ByteArray(info.size)
                buffer.position(info.offset)
                buffer.limit(info.offset + info.size)
                buffer.get(data)

                if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                    val (sps, pps) = extractSpsPps(data)
                    if (sps != null && pps != null) sink?.onSpsPps(sps, pps)
                } else {
                    val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                    lastFrameTime = System.currentTimeMillis()
                    sink?.onVideoFrame(data, info.presentationTimeUs, key)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "handle output buffer error", e)
        } finally {
            try {
                codec.releaseOutputBuffer(index, false)
            } catch (_: Exception) {
            }
        }
    }

    private fun handleOutputFormatChanged(format: MediaFormat) {
        // 部分机型的 SPS/PPS 只出现在输出 format 的 csd-0 / csd-1 中，
        // 不一定会有 BUFFER_FLAG_CODEC_CONFIG 的输出 buffer。两边都解析。
        var sps: ByteArray? = null
        var pps: ByteArray? = null
        for (key in listOf("csd-0", "csd-1")) {
            val buffer = format.getByteBuffer(key) ?: continue
            val dup = buffer.duplicate()
            val bytes = ByteArray(dup.remaining())
            dup.get(bytes)
            for (nal in H264Utils.splitAnnexB(bytes)) {
                when (nalType(nal)) {
                    7 -> sps = nal
                    8 -> pps = nal
                }
            }
        }
        if (sps != null && pps != null) sink?.onSpsPps(sps.copyOf(), pps.copyOf())
    }

    /** API 21/22：轮询 dequeueOutputBuffer，等效异步 Callback.onOutputBufferAvailable。 */
    private fun pollOutput(c: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        try {
            while (!Thread.currentThread().isInterrupted) {
                val index = c.dequeueOutputBuffer(info, 10_000L)
                when {
                    index == MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> handleOutputFormatChanged(c.outputFormat)
                    index == MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED -> Unit
                    index >= 0 -> handleOutputBuffer(c, index, info)
                }
            }
        } catch (e: Exception) {
            if (!Thread.currentThread().isInterrupted) {
                Log.e(TAG, "encoder polling error", e)
                onError?.invoke(e.message ?: "MediaCodec polling error")
            }
        }
    }

    fun stop() {
        pollThread?.interrupt()
        pollThread = null
        try {
            codec?.stop()
        } catch (_: Exception) {
        }
        try {
            codec?.release()
        } catch (_: Exception) {
        }
        codec = null
        sink = null
        handlerThread?.quitSafely()
        handlerThread = null
    }

    private fun extractSpsPps(codecConfig: ByteArray): Pair<ByteArray?, ByteArray?> {
        var sps: ByteArray? = null
        var pps: ByteArray? = null
        for (nal in H264Utils.splitAnnexB(codecConfig)) {
            when (nalType(nal)) {
                7 -> sps = nal
                8 -> pps = nal
            }
        }
        return sps to pps
    }

    companion object {
        private const val TAG = "VideoEncoder"
    }
}
