package top.ispace.wiseeye.stream

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import android.util.Log

/**
 * 麦克风 PCM 采集（AudioRecord），独立线程读取并喂给 [AudioEncoder]。
 */
class AudioRecorder {

    private var record: AudioRecord? = null
    private var thread: Thread? = null

    @Volatile
    private var running = false

    private val sampleRate = 16000
    private val channelConfig = AudioFormat.CHANNEL_IN_MONO
    private val audioFormat = AudioFormat.ENCODING_PCM_16BIT

    fun start(encoder: AudioEncoder) {
        val minBuf = AudioRecord.getMinBufferSize(sampleRate, channelConfig, audioFormat)
        val bufSize = maxOf(minBuf * 2, 4096)
        val rec = try {
            AudioRecord(MediaRecorder.AudioSource.MIC, sampleRate, channelConfig, audioFormat, bufSize)
        } catch (e: SecurityException) {
            throw IllegalStateException("RECORD_AUDIO permission is required", e)
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            throw IllegalStateException("AudioRecord init failed (state=${rec.state})")
        }
        rec.startRecording()
        record = rec
        running = true
        thread = Thread({
            val buffer = ByteArray(bufSize)
            while (running) {
                val n = rec.read(buffer, 0, buffer.size)
                if (n > 0) {
                    // 用与视频 PTS 相同的开机单调时钟（elapsedRealtimeNanos），保证 A/V 同一时基。
                    val ptsUs = SystemClock.elapsedRealtimeNanos() / 1000
                    encoder.encodePcm(buffer.copyOf(n), ptsUs)
                } else if (n < 0) {
                    Log.e(TAG, "AudioRecord.read error=$n, stop recording thread")
                    break
                }
            }
        }, "AudioRecordThread")
        thread?.start()
        Log.i(TAG, "audio recording started")
    }

    fun stop() {
        running = false
        try {
            thread?.join(500)
        } catch (_: Exception) {
        }
        try {
            record?.stop()
        } catch (_: Exception) {
        }
        try {
            record?.release()
        } catch (_: Exception) {
        }
        record = null
    }

    companion object {
        private const val TAG = "AudioRecorder"
    }
}
