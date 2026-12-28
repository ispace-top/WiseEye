package top.ispace.wiseeye.rtmp

import android.util.Log
import top.ispace.wiseeye.stream.AudioFrameSink
import top.ispace.wiseeye.stream.VideoFrameSink
import top.ispace.wiseeye.util.H264Utils
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.min
import kotlin.random.Random

/**
 * 轻量 RTMP 推流客户端（简单握手 + AMF0 命令 + FLV 封装）。
 *
 * 设计：连接、握手、读取服务器命令、发送所有 tag 都在同一个 writer 线程完成；
 * 编码器线程只把事件放入有界队列，永不阻塞。整个消息按协商的 chunkSize 分块，
 * 创建流后使用服务器返回的 stream id 发 publish，FLV 时间戳从首个媒体帧开始归零。
 */
class RtmpPusher : VideoFrameSink, AudioFrameSink {

    private sealed class Event {
        class VideoConfig(val sps: ByteArray, val pps: ByteArray) : Event()
        class AudioConfig(val config: ByteArray, val channels: Int) : Event()
        class Video(val data: ByteArray, val ptsUs: Long, val key: Boolean) : Event()
        class Audio(val data: ByteArray, val ptsUs: Long) : Event()
    }

    @Volatile
    private var active = false

    @Volatile
    var connected = false
        private set

    /** 连接失败/对端关闭时回调（在 RTMP 工作线程触发）。 */
    @Volatile
    var onError: ((String) -> Unit)? = null

    private var thread: Thread? = null
    private var readerThread: Thread? = null
    private var socket: Socket? = null
    private var out: BufferedOutputStream? = null
    private var input: BufferedInputStream? = null
    private var chunkReader: RtmpChunkReader? = null

    private val queue = LinkedBlockingQueue<Event>(QUEUE_CAPACITY)
    private val writeLock = Any()
    private var outChunkSize = 128
    private var publishStreamId = 0

    // FLV onMetaData 字段。宽高必须是编码器实际输出的画布尺寸（竖屏时已是旋转后的宽高），
    // 否则会像 v1.2.6 之前那样被 RTMP 平台按错误的方向/比例显示。
    private var metaVideoWidth = 0
    private var metaVideoHeight = 0
    private var metaFps = 0
    private var metaVideoBitrate = 0
    private var metaAudioSampleRate = 0
    private var metaAudioChannels = 0
    private var metaAudioBitrate = 0

    // ---------------------------------------------------------------------
    // 生命周期
    // ---------------------------------------------------------------------

    /**
     * 立即返回：解析 URL 并在独立线程中连接/发布。返回 false 表示 URL 非法。
     * 旧实现从主线程调 connect() 做 Socket 连接，会抛 NetworkOnMainThreadException。
     */
    fun start(
        url: String,
        videoWidth: Int = 0,
        videoHeight: Int = 0,
        fps: Int = 0,
        videoBitrate: Int = 0,
        audioSampleRate: Int = 0,
        audioChannels: Int = 0,
        audioBitrate: Int = 0
    ): Boolean {
        val parsed = parseRtmpUrl(url) ?: return false
        stop()
        queue.clear()
        metaVideoWidth = videoWidth
        metaVideoHeight = videoHeight
        metaFps = fps
        metaVideoBitrate = videoBitrate
        metaAudioSampleRate = audioSampleRate
        metaAudioChannels = audioChannels
        metaAudioBitrate = audioBitrate
        active = true
        thread = Thread({ run(parsed) }, "RtmpPusher").also {
            it.isDaemon = true
            it.start()
        }
        return true
    }

    fun stop() {
        active = false
        connected = false
        queue.clear()
        readerThread?.interrupt()
        readerThread = null
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        thread?.interrupt()
        thread = null
        socket = null
    }

    private fun enqueue(e: Event) {
        if (!active) return
        if (!queue.offer(e)) {
            // 有界队列：连接慢或网络差时丢最旧的一帧，保证不无限占内存。
            queue.poll()
            queue.offer(e)
        }
    }

    override fun onSpsPps(sps: ByteArray, pps: ByteArray) {
        if (active) enqueue(Event.VideoConfig(sps.copyOf(), pps.copyOf()))
    }

    override fun onAudioConfig(aacConfig: ByteArray, sampleRate: Int, channelCount: Int) {
        if (active) enqueue(Event.AudioConfig(aacConfig.copyOf(), channelCount))
    }

    override fun onVideoFrame(data: ByteArray, ptsUs: Long, isKeyFrame: Boolean) {
        if (active) enqueue(Event.Video(data.copyOf(), ptsUs, isKeyFrame))
    }

    override fun onAudioFrame(data: ByteArray, ptsUs: Long) {
        if (active) enqueue(Event.Audio(data.copyOf(), ptsUs))
    }

    // ---------------------------------------------------------------------
    // Writer 线程：连接 → 发布 → 消费事件队列
    // ---------------------------------------------------------------------

    private fun run(parsed: RtmpUrl) {
        var failure: String? = null
        try {
            val raw = Socket()
            raw.tcpNoDelay = true
            raw.connect(InetSocketAddress(parsed.host, parsed.port), CONNECT_TIMEOUT_MS)
            raw.soTimeout = READ_TIMEOUT_MS
            socket = raw
            val s: Socket = if (parsed.tls) {
                // RTMPS（如 Telegram 直播）使用 TLS 隧道；创建 raw 的 TLS 包装后握手。
                val ssl = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                    .createSocket(raw, parsed.host, parsed.port, true) as SSLSocket
                ssl.useClientMode = true
                val protocols = ssl.supportedProtocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }
                if (protocols.isNotEmpty()) ssl.enabledProtocols = protocols.toTypedArray()
                ssl.soTimeout = READ_TIMEOUT_MS
                ssl.startHandshake()
                ssl
            } else raw
            socket = s
            out = BufferedOutputStream(s.getOutputStream())
            input = BufferedInputStream(s.getInputStream())
            outChunkSize = DEFAULT_CHUNK_SIZE
            chunkReader = RtmpChunkReader(input!!)

            handshake()
            sendSetChunkSize(OUT_CHUNK_SIZE)
            outChunkSize = OUT_CHUNK_SIZE

            sendConnect(parsed)
            awaitCommandResult(1.0)
            sendCommand(3, 0, "createStream", 2.0, Amf0.nullValue())
            val streamId = awaitCreateStreamId(2.0)
            publishStreamId = streamId
            sendPublish(streamId, parsed.stream)
            connected = true

            s.soTimeout = 0
            startReader()
            if (metaVideoWidth > 0 && metaVideoHeight > 0) sendMetaData()

            var sps: ByteArray? = null
            var pps: ByteArray? = null
            var aac: ByteArray? = null
            var channels = 1
            var firstMediaMs = -1L
            fun timestamp(ptsUs: Long): Long {
                val ms = ptsUs / 1000
                if (firstMediaMs < 0) firstMediaMs = ms
                return (ms - firstMediaMs).coerceAtLeast(0)
            }

            while (active) {
                val e = queue.poll(500, TimeUnit.MILLISECONDS) ?: continue
                when (e) {
                    is Event.VideoConfig -> {
                        sps = e.sps
                        pps = e.pps
                        sendAvcSequenceHeader(e.sps, e.pps)
                    }
                    is Event.AudioConfig -> {
                        aac = e.config
                        channels = e.channels
                        sendAacSequenceHeader(e.config, e.channels)
                    }
                    is Event.Video -> {
                        val vSps = sps ?: continue
                        val vPps = pps ?: continue
                        if (vSps.size < 4 || vPps.isEmpty()) continue
                        sendVideoFrame(e.data, timestamp(e.ptsUs), e.key)
                    }
                    is Event.Audio -> {
                        if (aac == null) continue
                        sendAudioFrame(e.data, timestamp(e.ptsUs), channels)
                    }
                }
            }
        } catch (e: Exception) {
            failure = e.message ?: e.javaClass.simpleName
            Log.e(TAG, "RTMP failed: $failure")
        } finally {
            connected = false
            val reportError = active && failure != null
            if (active) active = false
            queue.clear()
            try {
                socket?.close()
            } catch (_: Exception) {
            }
            socket = null
            if (reportError) onError?.invoke(failure ?: "RTMP failed")
        }
    }

    private fun startReader() {
        val r = Thread({
            try {
                while (active && connected) {
                    val msg = chunkReader?.readMessage() ?: break
                    handleServerMessage(msg)
                }
            } catch (e: Exception) {
                if (active) Log.w(TAG, "RTMP reader stopped: ${e.message}")
            }
            if (active && connected) {
                connected = false
                active = false
                try {
                    socket?.close()
                } catch (_: Exception) {
                }
                onError?.invoke("RTMP connection closed by server")
            }
        }, "RtmpReader")
        r.isDaemon = true
        readerThread = r
        r.start()
    }

    private fun handleServerMessage(msg: RtmpMessage) {
        when (msg.type) {
            1 -> if (msg.payload.size >= 4) {
                val size = readIntBE(msg.payload, 0) and 0x7FFFFFFF
                if (size > 0) chunkReader?.inChunkSize = size
            }
            4 -> {
                // User Control: PingRequest (event type 6) -> 回 PingResponse (7)
                if (msg.payload.size >= 6) {
                    val eventType = ((msg.payload[0].toInt() and 0xFF) shl 8) or (msg.payload[1].toInt() and 0xFF)
                    if (eventType == 6) {
                        val pong = ByteArray(6)
                        pong[1] = 7
                        System.arraycopy(msg.payload, 2, pong, 2, 4)
                        writeMessage(2, 4, 0, 0, pong)
                    }
                }
            }
            20 -> {
                val text = String(msg.payload, Charsets.ISO_8859_1)
                if (text.contains("NetStream.Publish.Start")) Log.i(TAG, "RTMP publish started")
                if (text.contains("_error") || text.contains("NetStream.Publish.BadName") || text.contains("NetStream.Publish.Denied")) {
                    Log.e(TAG, "RTMP server rejected publish: $text")
                }
            }
        }
    }

    // ---------------------------------------------------------------------
    // 握手 / 命令
    // ---------------------------------------------------------------------

    private fun handshake() {
        val o = out ?: throw IOException("no output stream")
        val i = input ?: throw IOException("no input stream")
        o.write(3) // C0
        val c1 = ByteArray(1536)
        Random.nextBytes(c1)
        c1[0] = 0; c1[1] = 0; c1[2] = 0; c1[3] = 0
        o.write(c1)
        o.flush()

        if (i.read() != 3) throw IOException("RTMP handshake failed (S0)")
        val s1 = ByteArray(1536)
        readFully(i, s1, 0, s1.size)
        val s2 = ByteArray(1536)
        readFully(i, s2, 0, s2.size)
        o.write(s1) // C2 = echo S1
        o.flush()
    }

    private fun sendSetChunkSize(size: Int) {
        val p = ByteArray(4)
        p[0] = ((size shr 24) and 0xFF).toByte()
        p[1] = ((size shr 16) and 0xFF).toByte()
        p[2] = ((size shr 8) and 0xFF).toByte()
        p[3] = (size and 0xFF).toByte()
        writeMessage(2, 1, 0, 0, p)
    }

    private fun sendConnect(url: RtmpUrl) {
        val hostPart = if (url.host.contains(':') && !url.host.startsWith("[")) "[${url.host}]" else url.host
        val scheme = if (url.tls) "rtmps" else "rtmp"
        val tcUrl = "$scheme://$hostPart:${url.port}/${url.app}"
        sendCommand(
            3, 0, "connect", 1.0,
            Amf0.objectValue(
                "app" to url.app,
                "type" to "nonprivate",
                "tcUrl" to tcUrl,
                "flashVer" to "FMLE/3.0",
                "objectEncoding" to 3.0
            )
        )
    }

    private fun sendPublish(streamId: Int, streamName: String) {
        val payload = ByteArrayOutputStream()
        payload.write(Amf0.string("publish"))
        payload.write(Amf0.number(2.0))
        payload.write(Amf0.nullValue())
        payload.write(Amf0.string(streamName))
        payload.write(Amf0.string("live"))
        writeMessage(3, 20, streamId, 0, payload.toByteArray())
    }

    private fun sendCommand(csid: Int, messageStreamId: Int, command: String, txid: Double, vararg args: ByteArray) {
        val payload = ByteArrayOutputStream()
        payload.write(Amf0.string(command))
        payload.write(Amf0.number(txid))
        for (a in args) payload.write(a)
        writeMessage(csid, 20, messageStreamId, 0, payload.toByteArray())
    }

    private fun awaitCommandResult(txid: Double): List<Any?> {
        val deadline = System.currentTimeMillis() + COMMAND_TIMEOUT_MS
        val reader = chunkReader ?: throw IOException("no chunk reader")
        while (System.currentTimeMillis() < deadline) {
            val msg = reader.readMessage() ?: throw IOException("RTMP closed during connect")
            // 服务器通常会在 connect 结果前先发 Set Chunk Size；必须更新 reader 的 chunk size，
            // 否则后面按旧 128 字节就解析错了。
            if (msg.type == 1 && msg.payload.size >= 4) {
                val size = readIntBE(msg.payload, 0) and 0x7FFFFFFF
                if (size > 0) reader.inChunkSize = size
                continue
            }
            if (msg.type != 20) {
                handleServerMessage(msg)
                continue
            }
            val values = Amf0.decodeValues(msg.payload)
            val name = values.getOrNull(0) as? String
            val id = (values.getOrNull(1) as? Double) ?: continue
            if (name == "_error" && id == txid) throw IOException("RTMP command error: ${values.getOrNull(3)}")
            if (name == "_result" && id == txid) return values
        }
        throw IOException("RTMP timeout waiting for command result txid=$txid")
    }

    private fun awaitCreateStreamId(txid: Double): Int {
        val values = awaitCommandResult(txid)
        val number = values.drop(2).filterIsInstance<Double>().lastOrNull()
            ?: throw IOException("RTMP createStream returned no stream id")
        val id = number.toInt()
        if (id <= 0) throw IOException("RTMP invalid stream id: $number")
        return id
    }

    // ---------------------------------------------------------------------
    // FLV 封装 / 数据发送
    // ---------------------------------------------------------------------

    /**
     * 发布后、首个媒体包前发送 FLV `onMetaData`。宽高是编码器实际输出尺寸：
     * 通用 RTMP 目标（如 YouTube）依赖它正确识别竖屏；Telegram 群组/频道直播则由
     * 调用方在推流前将画面适配到 16:9 画布（服务端固定 1280x720，不保持宽高比）。
     */
    private fun sendMetaData() {
        val entries = mutableListOf<Pair<String, Any>>(
            "duration" to 0.0,
            "width" to metaVideoWidth.toDouble(),
            "height" to metaVideoHeight.toDouble(),
            "videodatarate" to metaVideoBitrate / 1000.0,
            "framerate" to metaFps.toDouble(),
            "videocodecid" to 7.0,
            "encoder" to "WiseEye"
        )
        val hasAudio = metaAudioSampleRate > 0
        if (hasAudio) {
            entries += "audiodatarate" to metaAudioBitrate / 1000.0
            entries += "audiosamplerate" to metaAudioSampleRate.toDouble()
            entries += "audiosamplesize" to 16.0
            entries += "stereo" to (metaAudioChannels > 1)
            entries += "audiochannels" to metaAudioChannels.toDouble()
            entries += "audiocodecid" to 10.0
        }
        entries += "hasVideo" to true
        entries += "hasAudio" to hasAudio
        entries += "hasMetadata" to true

        val payload = ByteArrayOutputStream()
        payload.write(Amf0.string("@setDataFrame"))
        payload.write(Amf0.string("onMetaData"))
        payload.write(Amf0.ecmaArray(entries))
        writeMessage(3, 18, publishStreamId, 0, payload.toByteArray())
    }

    private fun sendAvcSequenceHeader(sps: ByteArray, pps: ByteArray) {
        if (sps.size < 4) return
        val body = ByteArrayOutputStream()
        body.write(0x01) // version
        body.write(sps[1].toInt() and 0xFF) // profile
        body.write(sps[2].toInt() and 0xFF) // compatibility
        body.write(sps[3].toInt() and 0xFF) // level
        body.write(0xFF) // lengthSizeMinusOne = 3
        body.write(0xE1) // numOfSequenceParameterSets = 1
        body.write((sps.size shr 8) and 0xFF); body.write(sps.size and 0xFF)
        body.write(sps)
        body.write(0x01) // numOfPictureParameterSets = 1
        body.write((pps.size shr 8) and 0xFF); body.write(pps.size and 0xFF)
        body.write(pps)
        val header = byteArrayOf(0x17, 0x00, 0x00, 0x00, 0x00) // key frame, AVC, sequence header
        sendMediaMessage(9, 0, header + body.toByteArray())
    }

    private fun sendAacSequenceHeader(config: ByteArray, channels: Int) {
        val header = byteArrayOf(aacHeader(channels), 0x00)
        sendMediaMessage(8, 0, header + config)
    }

    private fun sendVideoFrame(data: ByteArray, tsMs: Long, keyFrame: Boolean) {
        val nals = H264Utils.splitAnnexB(data)
        if (nals.isEmpty()) return
        val body = ByteArrayOutputStream()
        for (nal in nals) {
            body.write((nal.size shr 24) and 0xFF)
            body.write((nal.size shr 16) and 0xFF)
            body.write((nal.size shr 8) and 0xFF)
            body.write(nal.size and 0xFF)
            body.write(nal)
        }
        val frameType = if (keyFrame) 1 else 2
        val header = byteArrayOf(
            ((frameType shl 4) or 7).toByte(), // codec 7 = H.264
            0x01, // AVCPacketType = NALU
            0x00, 0x00, 0x00 // CompositionTime
        )
        sendMediaMessage(9, tsMs, header + body.toByteArray())
    }

    private fun sendAudioFrame(data: ByteArray, tsMs: Long, channels: Int) {
        val header = byteArrayOf(aacHeader(channels), 0x01)
        sendMediaMessage(8, tsMs, header + data)
    }

    private fun aacHeader(channels: Int): Byte {
        // AAC 的 SoundRate 固定写 3（44kHz）；真实采样率/声道在 AudioSpecificConfig 里。
        val channelBit = if (channels > 1) 1 else 0
        return (0xA0 or (3 shl 2) or (1 shl 1) or channelBit).toByte()
    }

    /**
     * 发送一条 RTMP 媒体消息（type 9=video，8=audio）。RTMP 发布时直接发消息，
     * 不是写 FLV 文件：没有 FLV header，也没有 11 字节 FLV tag header / prevTagSize。
     * 时间戳与 stream id 都在 RTMP message header 里。
     */
    private fun sendMediaMessage(messageType: Int, timestampMs: Long, payload: ByteArray) {
        val csid = if (messageType == 9) 6 else 4 // 视频 6，音频 4
        writeMessage(csid, messageType, publishStreamId, timestampMs, payload)
    }

    /** 发送一条完整 RTMP message，必要时按 chunkSize 分块（fmt0 首块 + fmt3 续块）。 */
    private fun writeMessage(csid: Int, type: Int, streamId: Int, timestampMs: Long, payload: ByteArray) {
        synchronized(writeLock) {
            val o = out ?: return
            var offset = 0
            var first = true
            val extended = timestampMs >= 0xFFFFFFL
            val tsField = if (extended) 0xFFFFFF else timestampMs.toInt()
            val totalLength = payload.size
            while (first || offset < totalLength) {
                val chunk = if (first) {
                    o.write(csid and 0x3F)
                    o.write((tsField shr 16) and 0xFF)
                    o.write((tsField shr 8) and 0xFF)
                    o.write(tsField and 0xFF)
                    o.write((totalLength shr 16) and 0xFF)
                    o.write((totalLength shr 8) and 0xFF)
                    o.write(totalLength and 0xFF)
                    o.write(type)
                    o.write(streamId and 0xFF)
                    o.write((streamId shr 8) and 0xFF)
                    o.write((streamId shr 16) and 0xFF)
                    o.write((streamId shr 24) and 0xFF)
                    if (extended) writeIntBE(o, timestampMs.toInt())
                    first = false
                    min(outChunkSize, totalLength)
                } else {
                    o.write(0xC0 or (csid and 0x3F))
                    if (extended) writeIntBE(o, timestampMs.toInt())
                    min(outChunkSize, totalLength - offset)
                }
                if (chunk > 0) o.write(payload, offset, chunk)
                offset += chunk
            }
            o.flush()
        }
    }

    private fun writeRaw(data: ByteArray, offset: Int, length: Int) {
        synchronized(writeLock) {
            val o = out ?: return
            o.write(data, offset, length)
            o.flush()
        }
    }

    private fun writeIntBE(o: BufferedOutputStream, v: Int) {
        o.write((v shr 24) and 0xFF); o.write((v shr 16) and 0xFF)
        o.write((v shr 8) and 0xFF); o.write(v and 0xFF)
    }

    private fun readFully(i: InputStream, buf: ByteArray, offset: Int, length: Int) {
        var read = 0
        while (read < length) {
            val r = i.read(buf, offset + read, length - read)
            if (r < 0) throw IOException("unexpected RTMP EOF")
            read += r
        }
    }

    companion object {
        private const val TAG = "RtmpPusher"
        private const val CONNECT_TIMEOUT_MS = 5000
        private const val READ_TIMEOUT_MS = 5000
        private const val COMMAND_TIMEOUT_MS = 5000L
        private const val QUEUE_CAPACITY = 1024
        private const val DEFAULT_CHUNK_SIZE = 128
        private const val OUT_CHUNK_SIZE = 4096

        private fun readIntBE(b: ByteArray, off: Int): Int =
            ((b[off].toInt() and 0xFF) shl 24) or ((b[off + 1].toInt() and 0xFF) shl 16) or
                ((b[off + 2].toInt() and 0xFF) shl 8) or (b[off + 3].toInt() and 0xFF)
    }
}

internal data class RtmpUrl(val host: String, val port: Int, val app: String, val stream: String, val tls: Boolean = false)

/**
 * Telegram 的 RTMP 直播（群组/频道）服务端固定把画面缩放为 1280x720 且不保持宽高比。
 * 仅对 Telegram 的 RTMP 域名做 16:9 黑边适配；其他 RTMP 目标仍发送原始方向码流。
 */
internal fun isTelegramRtmpUrl(url: String): Boolean {
    val host = parseRtmpUrl(url)?.host?.lowercase() ?: return false
    return host == "rtmp.t.me" || host.endsWith(".rtmp.t.me")
}

internal class RtmpMessage(val type: Int, val streamId: Int, val timestamp: Int, val payload: ByteArray)

internal fun parseRtmpUrl(url: String): RtmpUrl? {
    val schemeLen = when {
        url.startsWith("rtmp://", ignoreCase = true) -> 7
        url.startsWith("rtmps://", ignoreCase = true) -> 8
        else -> return null
    }
    val tls = schemeLen == 8
    val rest = url.substring(schemeLen)
    val slash = rest.indexOf('/')
    if (slash <= 0) return null
    val authority = rest.substring(0, slash)
    val pathWithQuery = rest.substring(slash + 1)
    var host: String
    var port = if (tls) 443 else 1935
    if (authority.startsWith("[")) {
        // IPv6 literal: [::1]:1935
        val end = authority.indexOf(']')
        if (end < 0) return null
        host = authority.substring(1, end)
        if (end + 1 < authority.length && authority[end + 1] == ':') {
            port = authority.substring(end + 2).toIntOrNull() ?: return null
        }
    } else {
        val c = authority.lastIndexOf(':')
        if (c > 0) {
            host = authority.substring(0, c)
            port = authority.substring(c + 1).toIntOrNull() ?: return null
        } else {
            host = authority
        }
    }
    if (host.isEmpty() || port !in 1..65535) return null
    val q = pathWithQuery.indexOf('?')
    val path = if (q >= 0) pathWithQuery.substring(0, q) else pathWithQuery
    val query = if (q >= 0) pathWithQuery.substring(q) else ""
    // MediaMTX 等允许「单段路径」推流：rtmp://host:1935/mystream → app=mystream, stream 为空。
    val pathSlash = path.indexOf('/')
    val app = if (pathSlash < 0) path else path.substring(0, pathSlash)
    val stream = (if (pathSlash < 0) "" else path.substring(pathSlash + 1)) + query
    if (app.isEmpty()) return null
    return RtmpUrl(host, port, app, stream, tls)
}

/** 只用于读服务器消息的最小 RTMP chunk reader（支持 fmt0-3、扩展时间戳和分块重组）。 */
internal class RtmpChunkReader(private val input: InputStream) {

    @Volatile
    var inChunkSize: Int = 128

    private class State {
        var timestamp: Int = 0
        var length: Int = 0
        var type: Int = 0
        var streamId: Int = 0
        var extended: Boolean = false
        var buffer: ByteArrayOutputStream? = null
    }

    private val states = HashMap<Int, State>()

    fun readMessage(): RtmpMessage? {
        while (true) {
            val b0 = input.read()
            if (b0 < 0) return null
            val fmt = (b0 shr 6) and 0x03
            var csid = b0 and 0x3F
            if (csid == 0) {
                val b = input.read()
                if (b < 0) return null
                csid = 64 + b
            } else if (csid == 1) {
                val b1 = input.read(); val b2 = input.read()
                if (b1 < 0 || b2 < 0) return null
                csid = 64 + b1 + (b2 shl 8)
            }
            val st = states.getOrPut(csid) { State() }
            if (fmt != 3) st.buffer = ByteArrayOutputStream()
            if (st.buffer == null) st.buffer = ByteArrayOutputStream()

            when (fmt) {
                0 -> {
                    val h = readExact(11)
                    st.timestamp = ((h[0].toInt() and 0xFF) shl 16) or ((h[1].toInt() and 0xFF) shl 8) or (h[2].toInt() and 0xFF)
                    st.length = ((h[3].toInt() and 0xFF) shl 16) or ((h[4].toInt() and 0xFF) shl 8) or (h[5].toInt() and 0xFF)
                    st.type = h[6].toInt() and 0xFF
                    st.streamId = (h[7].toInt() and 0xFF) or ((h[8].toInt() and 0xFF) shl 8) or
                        ((h[9].toInt() and 0xFF) shl 16) or ((h[10].toInt() and 0xFF) shl 24)
                    st.extended = st.timestamp == 0xFFFFFF
                    if (st.extended) st.timestamp = readIntBE(readExact(4))
                }
                1 -> {
                    val h = readExact(7)
                    val delta = ((h[0].toInt() and 0xFF) shl 16) or ((h[1].toInt() and 0xFF) shl 8) or (h[2].toInt() and 0xFF)
                    st.length = ((h[3].toInt() and 0xFF) shl 16) or ((h[4].toInt() and 0xFF) shl 8) or (h[5].toInt() and 0xFF)
                    st.type = h[6].toInt() and 0xFF
                    st.extended = delta == 0xFFFFFF
                    val d = if (st.extended) readIntBE(readExact(4)) else delta
                    st.timestamp = (st.timestamp + d) and 0x7FFFFFFF
                }
                2 -> {
                    val h = readExact(3)
                    val delta = ((h[0].toInt() and 0xFF) shl 16) or ((h[1].toInt() and 0xFF) shl 8) or (h[2].toInt() and 0xFF)
                    st.extended = delta == 0xFFFFFF
                    val d = if (st.extended) readIntBE(readExact(4)) else delta
                    st.timestamp = (st.timestamp + d) and 0x7FFFFFFF
                }
                3 -> {
                    if (st.extended) readIntBE(readExact(4))
                }
            }
            if (st.length > MAX_MESSAGE_BYTES) throw IOException("RTMP message too large: ${st.length}")
            val remain = st.length - st.buffer!!.size()
            val toRead = min(inChunkSize, remain)
            if (toRead > 0) st.buffer!!.write(readExact(toRead))
            if (st.buffer!!.size() >= st.length) {
                val msg = RtmpMessage(st.type, st.streamId, st.timestamp, st.buffer!!.toByteArray())
                st.buffer = null
                return msg
            }
        }
    }

    private fun readExact(n: Int): ByteArray {
        val b = ByteArray(n)
        var read = 0
        while (read < n) {
            val r = input.read(b, read, n - read)
            if (r < 0) throw IOException("RTMP EOF")
            read += r
        }
        return b
    }

    private fun readIntBE(b: ByteArray): Int =
        ((b[0].toInt() and 0xFF) shl 24) or ((b[1].toInt() and 0xFF) shl 16) or
            ((b[2].toInt() and 0xFF) shl 8) or (b[3].toInt() and 0xFF)

    companion object {
        private const val MAX_MESSAGE_BYTES = 8 * 1024 * 1024
    }
}

/** AMF0 最小编码/解码（只覆盖 RTMP 命令需要的类型）。 */
internal object Amf0 {

    fun string(s: String): ByteArray {
        val b = s.toByteArray(Charsets.UTF_8)
        return byteArrayOf(0x02, ((b.size shr 8) and 0xFF).toByte(), (b.size and 0xFF).toByte()) + b
    }

    /** AMF0 object 的属性名是不带 0x02 marker 的 UTF-8（2 字节长度 + 字节）。 */
    fun utf8(s: String): ByteArray {
        val b = s.toByteArray(Charsets.UTF_8)
        return byteArrayOf(((b.size shr 8) and 0xFF).toByte(), (b.size and 0xFF).toByte()) + b
    }

    fun number(n: Double): ByteArray {
        val b = ByteArray(9)
        b[0] = 0x00
        val bits = java.lang.Double.doubleToLongBits(n)
        for (i in 0..7) b[i + 1] = ((bits shr ((7 - i) * 8)) and 0xFF).toByte()
        return b
    }

    fun nullValue(): ByteArray = byteArrayOf(0x05)

    fun objectValue(vararg entries: Pair<String, Any>): ByteArray {
        val b = ByteArrayOutputStream()
        b.write(0x03)
        for ((k, v) in entries) {
            b.write(utf8(k))
            writeValue(b, v)
        }
        b.write(0x00); b.write(0x00); b.write(0x09)
        return b.toByteArray()
    }

    /** FLV onMetaData 使用的 AMF0 ECMA Array（0x08）。 */
    fun ecmaArray(entries: List<Pair<String, Any>>): ByteArray {
        val b = ByteArrayOutputStream()
        b.write(0x08)
        val count = entries.size
        b.write((count shr 24) and 0xFF); b.write((count shr 16) and 0xFF)
        b.write((count shr 8) and 0xFF); b.write(count and 0xFF)
        for ((k, v) in entries) {
            b.write(utf8(k))
            writeValue(b, v)
        }
        b.write(0x00); b.write(0x00); b.write(0x09)
        return b.toByteArray()
    }

    private fun writeValue(b: ByteArrayOutputStream, v: Any) {
        when (v) {
            is String -> b.write(string(v))
            is Double -> b.write(number(v))
            is Boolean -> b.write(byteArrayOf(0x01, if (v) 1 else 0))
            is Number -> b.write(number(v.toDouble()))
            else -> b.write(nullValue())
        }
    }

    fun decodeValues(data: ByteArray): List<Any?> {
        val r = Reader(data)
        val out = mutableListOf<Any?>()
        while (r.pos < data.size) {
            val before = r.pos
            out.add(r.value())
            if (r.pos <= before) break
        }
        return out
    }

    private class Reader(private val data: ByteArray) {
        var pos = 0

        fun value(): Any? {
            if (pos >= data.size) return null
            return when (data[pos++].toInt() and 0xFF) {
                0x00 -> number()
                0x01 -> if (pos < data.size) data[pos++].toInt() != 0 else null
                0x02 -> string()
                0x03 -> map()
                0x05 -> null
                0x06 -> null
                0x07 -> { skip(2); null }
                0x08 -> { skip(4); map() }
                0x09 -> null
                0x0A -> {
                    if (pos + 4 > data.size) return null
                    val count = int32(); List(count.coerceAtMost(1024)) { value() }
                }
                0x0B -> { skip(10); null }
                0x0C -> string()
                else -> null
            }
        }

        private fun number(): Double? {
            if (pos + 8 > data.size) return null
            var bits = 0L
            for (i in 0..7) bits = (bits shl 8) or (data[pos++].toLong() and 0xFF)
            return java.lang.Double.longBitsToDouble(bits)
        }

        private fun string(): String? {
            if (pos + 2 > data.size) return null
            val len = ((data[pos].toInt() and 0xFF) shl 8) or (data[pos + 1].toInt() and 0xFF)
            pos += 2
            if (pos + len > data.size) { pos = data.size; return null }
            val s = String(data, pos, len, Charsets.UTF_8)
            pos += len
            return s
        }

        private fun utf8(): String? = string()

        private fun int32(): Int {
            if (pos + 4 > data.size) { pos = data.size; return 0 }
            val v = ((data[pos].toInt() and 0xFF) shl 24) or ((data[pos + 1].toInt() and 0xFF) shl 16) or
                ((data[pos + 2].toInt() and 0xFF) shl 8) or (data[pos + 3].toInt() and 0xFF)
            pos += 4
            return v
        }

        private fun map(): Map<String, Any?> {
            val m = LinkedHashMap<String, Any?>()
            while (pos < data.size) {
                val key = utf8() ?: break
                if (key.isEmpty()) { pos++; break }
                m[key] = value()
            }
            return m
        }

        private fun skip(n: Int) {
            pos = min(data.size, pos + n)
        }
    }
}
