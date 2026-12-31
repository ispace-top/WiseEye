package top.ispace.wiseeye.stream

import android.content.Context
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Environment
import android.util.Log
import top.ispace.wiseeye.data.ConfigStore
import top.ispace.wiseeye.util.H264Utils
import java.io.File
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * 本地循环录像：复用主编码器的 H.264 / AAC 输出（不二次编码），
 * 在独立线程中按关键帧切成 60 秒左右的 MP4 分段，并按保留天数 + 存储上限清理最旧文件。
 *
 * 调用方在编码回调线程调用 onVideoFrame/onAudioFrame，这里只做拷贝入队，
 * 写盘、MediaMuxer finalize 与文件清理都在 [worker] 线程完成，慢磁盘不会阻塞推流。
 *
 * 录像存放在应用专属外部存储（无需存储权限）：
 * `Android/data/<package>/files/Movies/WiseEyeRecordings`，卸载应用时会一并删除。
 */
class LocalRecorder(
    context: Context,
    private val videoWidth: Int,
    private val videoHeight: Int
) : VideoFrameSink, AudioFrameSink {

    private val appContext = context.applicationContext
    private val rootDir: File = recordingDir(appContext)
    private val maxAgeDays = ConfigStore.recordingMaxDays(appContext)
    private val maxTotalBytes = ConfigStore.recordingMaxMb(appContext).toLong() * 1024L * 1024L

    @Volatile
    private var running = false

    /** 是否正在接收帧并写入分段（用于首页录像状态标签）。 */
    val isActive: Boolean get() = running
    private var worker: Thread? = null
    private val queue = ArrayBlockingQueue<Event>(QUEUE_CAPACITY)
    private val dropped = AtomicLong()

    @Volatile
    private var sps: ByteArray? = null
    @Volatile
    private var pps: ByteArray? = null
    @Volatile
    private var aacConfig: ByteArray? = null
    @Volatile
    private var audioSampleRate = 16_000
    @Volatile
    private var audioChannels = 1

    /** 最近一次因空间不足放弃开新分段的时间，避免每个关键帧都重复扫描目录。 */
    private var lowSpaceRetryAtMs = 0L

    private sealed class Event {
        class Video(val data: ByteArray, val ptsUs: Long, val key: Boolean) : Event()
        class Audio(val data: ByteArray, val ptsUs: Long) : Event()
    }

    private class Segment(
        val muxer: MediaMuxer,
        val file: File,
        val basePtsUs: Long,
        val videoTrack: Int,
        val audioTrack: Int,
        val wallStartMs: Long,
        val canWriteAudio: Boolean
    ) {
        var lastVideoPtsUs = Long.MIN_VALUE
        var lastAudioPtsUs = Long.MIN_VALUE
    }

    fun start() {
        if (running) return
        if (!rootDir.exists()) {
            val ok = rootDir.mkdirs()
            Log.i(TAG, "recording dir=${rootDir.absolutePath} created=$ok maxAgeDays=$maxAgeDays maxTotalMb=${maxTotalBytes / (1024 * 1024)}")
        }
        running = true
        worker = Thread({ runLoop() }, "LocalRecorder").also {
            it.isDaemon = true
            it.start()
        }
    }

    /** 停止接收新帧，等工作线程把队列写完后 finalize 当前分段。 */
    fun stop() {
        if (!running && worker == null) return
        running = false
        val thread = worker
        if (thread != null && thread !== Thread.currentThread()) {
            try {
                thread.join(STOP_DRAIN_TIMEOUT_MS)
            } catch (_: InterruptedException) {
            }
            if (thread.isAlive) {
                Log.w(TAG, "recorder did not finalize within ${STOP_DRAIN_TIMEOUT_MS}ms; interrupting")
                thread.interrupt()
            }
        }
        worker = null
    }

    override fun onSpsPps(sps: ByteArray, pps: ByteArray) {
        this.sps = sps.copyOf()
        this.pps = pps.copyOf()
    }

    override fun onVideoFrame(data: ByteArray, ptsUs: Long, isKeyFrame: Boolean) {
        if (!running) return
        enqueue(Event.Video(data.copyOf(), ptsUs, isKeyFrame))
    }

    override fun onAudioConfig(aacConfig: ByteArray, sampleRate: Int, channelCount: Int) {
        this.aacConfig = aacConfig.copyOf()
        this.audioSampleRate = sampleRate
        this.audioChannels = channelCount
    }

    override fun onAudioFrame(data: ByteArray, ptsUs: Long) {
        if (!running) return
        enqueue(Event.Audio(data.copyOf(), ptsUs))
    }

    private fun enqueue(event: Event) {
        if (queue.offer(event)) return
        val count = dropped.incrementAndGet()
        if (count == 1L || count % 100L == 0L) {
            Log.w(TAG, "recording queue full, dropped $count frames")
        }
    }

    private fun runLoop() {
        var segment: Segment? = null
        try {
            cleanupStaleFiles()
            while (true) {
                val event = try {
                    queue.poll(100, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    break
                }
                if (event == null) {
                    if (!running) break
                    continue
                }
                try {
                    segment = when (event) {
                        is Event.Video -> handleVideo(segment, event)
                        is Event.Audio -> {
                            segment?.let { writeAudio(it, event) }
                            segment
                        }
                    }
                } catch (t: Throwable) {
                    // 单次写入失败（如存储暂时写满）时丢弃当前分段并回到“等下一个关键帧”的状态。
                    Log.e(TAG, "recording segment failed, will retry at next key frame", t)
                    abortSegment(segment)
                    segment = null
                }
            }
        } finally {
            finishSegment(segment)
            val count = dropped.getAndSet(0)
            if (count > 0) Log.w(TAG, "total dropped frames: $count")
            Log.i(TAG, "recorder stopped")
        }
    }

    private fun handleVideo(current: Segment?, event: Event.Video): Segment? {
        if (event.ptsUs <= 0) return current
        if (current != null) {
            val elapsedUs = event.ptsUs - current.basePtsUs
            if (event.key && elapsedUs >= SEGMENT_DURATION_US) {
                finishSegment(current)
                return startSegment(event)
            }
            writeVideo(current, event)
            return current
        }
        if (!event.key) return null
        return startSegment(event)
    }

    private fun startSegment(first: Event.Video): Segment? {
        val now = System.currentTimeMillis()
        if (now < lowSpaceRetryAtMs) return null
        val free = rootDir.usableSpace
        if (free in 1 until MIN_FREE_BYTES) {
            cleanupStaleFiles()
            if (rootDir.usableSpace in 1 until MIN_FREE_BYTES) {
                lowSpaceRetryAtMs = now + LOW_SPACE_RETRY_MS
                Log.w(TAG, "low storage (${rootDir.usableSpace / (1024 * 1024)}MB free), pause opening new segments")
                return null
            }
        }
        val sps = sps ?: return null
        val pps = pps ?: return null
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(now))
        var file = File(rootDir, "WiseEye_$stamp.mp4")
        var suffix = 1
        while (file.exists()) {
            file = File(rootDir, "WiseEye_${stamp}_${suffix++}.mp4")
        }
        val muxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            val videoFormat = MediaFormat.createVideoFormat(VIDEO_MIME, videoWidth, videoHeight).apply {
                setByteBuffer("csd-0", ByteBuffer.wrap(H264Utils.withStartCode(sps)))
                setByteBuffer("csd-1", ByteBuffer.wrap(H264Utils.withStartCode(pps)))
            }
            val videoTrack = muxer.addTrack(videoFormat)
            var audioTrack = -1
            val audioConfig = aacConfig
            if (audioConfig != null) {
                val audioFormat = MediaFormat.createAudioFormat(VIDEO_AUDIO_MIME, audioSampleRate, audioChannels).apply {
                    setByteBuffer("csd-0", ByteBuffer.wrap(audioConfig))
                }
                audioTrack = muxer.addTrack(audioFormat)
            }
            muxer.start()
            val segment = Segment(
                muxer = muxer,
                file = file,
                basePtsUs = first.ptsUs,
                videoTrack = videoTrack,
                audioTrack = audioTrack,
                wallStartMs = now,
                canWriteAudio = audioTrack >= 0
            )
            writeVideo(segment, first)
            Log.i(TAG, "segment started: ${file.name} ${videoWidth}x${videoHeight} audio=${audioTrack >= 0}")
            return segment
        } catch (t: Throwable) {
            try {
                muxer.release()
            } catch (_: Throwable) {
            }
            file.delete()
            throw t
        }
    }

    private fun writeVideo(segment: Segment, event: Event.Video) {
        // MediaMuxer 要求同一轨道的样本时间单调递增；编码器/队列偶发重复或乱序时跳过。
        if (event.ptsUs <= segment.lastVideoPtsUs) return
        // Android MediaMuxer 的 MP4 写入器接收 Annex-B 样本，并自行把每个 NAL 写成
        // 4 字节长度前缀（AVCC）与 avcC。若在这里先转成 AVCC，会被再包一层长度前缀，
        // 导致播放器报 "missing picture in access unit"。
        val sample = event.data
        if (sample.isEmpty()) return
        val info = MediaCodec.BufferInfo()
        info.set(
            0,
            sample.size,
            event.ptsUs - segment.basePtsUs,
            if (event.key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
        )
        segment.muxer.writeSampleData(segment.videoTrack, ByteBuffer.wrap(sample), info)
        segment.lastVideoPtsUs = event.ptsUs
    }

    private fun writeAudio(segment: Segment, event: Event.Audio) {
        if (!segment.canWriteAudio) return
        if (event.ptsUs < segment.basePtsUs) return
        if (event.ptsUs <= segment.lastAudioPtsUs) return
        val info = MediaCodec.BufferInfo()
        info.set(0, event.data.size, event.ptsUs - segment.basePtsUs, 0)
        segment.muxer.writeSampleData(segment.audioTrack, ByteBuffer.wrap(event.data), info)
        segment.lastAudioPtsUs = event.ptsUs
    }

    /** 正常收尾：finalize MP4，关闭后按策略清理。 */
    private fun finishSegment(segment: Segment?) {
        if (segment == null) return
        var stopped = false
        try {
            segment.muxer.stop()
            stopped = true
        } catch (t: Throwable) {
            Log.e(TAG, "muxer stop failed for ${segment.file.name}", t)
        } finally {
            try {
                segment.muxer.release()
            } catch (_: Throwable) {
            }
        }
        if (!stopped) {
            // 未成功 finalize 的分段不可播放，直接删除，避免占用空间。
            segment.file.delete()
            return
        }
        try {
            cleanupStaleFiles()
        } catch (t: Throwable) {
            Log.e(TAG, "cleanup failed", t)
        }
        val durationSec = if (segment.lastVideoPtsUs > segment.basePtsUs) {
            (segment.lastVideoPtsUs - segment.basePtsUs) / 1_000_000L
        } else {
            (System.currentTimeMillis() - segment.wallStartMs) / 1000L
        }
        Log.i(TAG, "segment finalized: ${segment.file.name} ${segment.file.length() / 1024}KB ${durationSec}s")
    }

    /** 写入失败时丢弃当前分段：释放 muxer 并删除未完成的文件。 */
    private fun abortSegment(segment: Segment?) {
        if (segment == null) return
        try {
            segment.muxer.stop()
        } catch (_: Throwable) {
        }
        try {
            segment.muxer.release()
        } catch (_: Throwable) {
        }
        segment.file.delete()
    }

    private fun cleanupStaleFiles() {
        val files = rootDir.listFiles()
        if (files.isNullOrEmpty()) return
        val snapshots = files
            .filter { it.isFile && isRecordingFileName(it.name) }
            .map {
                RecordingFile(
                    path = it.absolutePath,
                    lastModifiedMs = it.lastModified(),
                    sizeBytes = it.length()
                )
            }
        val victims = selectRecordingsToDelete(
            files = snapshots,
            nowMs = System.currentTimeMillis(),
            maxAgeDays = maxAgeDays,
            maxTotalBytes = maxTotalBytes
        )
        for (victim in victims) {
            val file = File(victim.path)
            if (file.delete()) {
                Log.i(TAG, "deleted old recording ${file.name} (${victim.sizeBytes / 1024}KB)")
            } else {
                Log.w(TAG, "failed to delete old recording ${file.name}")
            }
        }
    }

    companion object {
        private const val TAG = "LocalRecorder"
        private const val VIDEO_MIME = "video/avc"
        private const val VIDEO_AUDIO_MIME = "audio/mp4a-latm"
        private const val QUEUE_CAPACITY = 256
        private const val STOP_DRAIN_TIMEOUT_MS = 5_000L
        private const val SEGMENT_DURATION_US = 60_000_000L
        private const val MIN_FREE_BYTES = 128L * 1024L * 1024L
        private const val LOW_SPACE_RETRY_MS = 30_000L
        private const val RECORDING_DIR_NAME = "WiseEyeRecordings"

        /** 应用专属外部存储目录；外部存储不可用时退回内部 files 目录。 */
        fun recordingDir(context: Context): File {
            val base = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: context.filesDir
            return File(base, RECORDING_DIR_NAME)
        }
    }
}
