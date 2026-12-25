package top.ispace.wiseeye.rtsp

import android.util.Log
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.net.Socket
import java.util.concurrent.ArrayBlockingQueue

/**
 * 单个 RTSP 客户端会话：解析请求、响应，并在 PLAY 后用有界队列 + 独立写线程
 * 通过 TCP interleaved 发送 RTP/RTCP。编码器回调线程只入队，绝不做阻塞网络写。
 */
class RtspSession(
    private val socket: Socket,
    private val server: RtspServer,
    private val sessionId: String
) {

    private val input = BufferedInputStream(socket.getInputStream())
    private val output = BufferedOutputStream(socket.getOutputStream())

    @Volatile
    private var playing = false

    @Volatile
    private var closed = false

    @Volatile
    private var videoSetup = false

    @Volatile
    private var audioSetup = false

    // 视频轨（track1）默认 interleaved 0-1，音频轨（track2）默认 2-3
    private var videoRtpChannel = 0
    private var videoRtcpChannel = 1
    private var audioRtpChannel = 2
    private var audioRtcpChannel = 3

    private class Outgoing(val channel: Int, val packet: ByteArray)

    private val sendQueue = ArrayBlockingQueue<Outgoing>(SEND_QUEUE_CAPACITY)
    private val writerThread = Thread({ writerLoop() }, "RtspWriter-$sessionId").also {
        it.isDaemon = true
        it.start()
    }

    val isPlaying: Boolean get() = playing

    fun run() {
        try {
            while (!closed) {
                val lines = readRequest() ?: break
                if (lines.isNotEmpty()) handleRequest(lines)
            }
        } catch (e: IOException) {
            // 客户端断开
        } catch (e: Exception) {
            Log.e(TAG, "rtsp session error", e)
        } finally {
            close()
            server.removeSession(this)
        }
    }

    private fun readRequest(): List<String>? {
        while (!closed) {
            val first = input.read()
            if (first < 0) return null
            if (first == '$'.code) {
                skipInterleaved()
                continue
            }
            val lines = readHeaderLines(first) ?: return null
            if (lines.isEmpty()) continue
            val contentLength = lines.firstOrNull { it.startsWith("Content-Length", ignoreCase = true) }
                ?.substringAfter(':')?.trim()?.toIntOrNull() ?: 0
            if (contentLength > MAX_BODY_BYTES) throw IOException("RTSP body too large: $contentLength")
            if (contentLength > 0) {
                val body = ByteArray(contentLength)
                readFully(body, 0, contentLength)
            }
            return lines
        }
        return null
    }

    /** 客户端在 PLAY 后经同一 TCP 连接发来的 $ + channel + len + RTCP 包，必须跳过而不是当作 RTSP 文本。 */
    private fun skipInterleaved() {
        val channel = input.read()
        val hi = input.read()
        val lo = input.read()
        if (channel < 0 || hi < 0 || lo < 0) throw IOException("truncated interleaved packet")
        val length = (hi shl 8) or lo
        if (length < 0 || length > MAX_INTERLEAVED_BYTES) throw IOException("bad interleaved length: $length")
        readFully(ByteArray(length), 0, length)
    }

    private fun readHeaderLines(first: Int): List<String>? {
        val lines = mutableListOf<String>()
        val sb = StringBuilder()
        sb.append(first.toChar())
        var total = 0
        while (true) {
            val b = input.read()
            if (b < 0) return null
            if (b == '\n'.code) {
                val line = sb.toString().trimEnd('\r')
                lines.add(line)
                sb.setLength(0)
                if (line.isEmpty()) break
            } else {
                sb.append(b.toChar())
                total++
                if (total > MAX_HEADER_BYTES) throw IOException("RTSP header too large")
            }
        }
        return lines
    }

    private fun readFully(buf: ByteArray, offset: Int, length: Int) {
        var read = 0
        while (read < length) {
            val r = input.read(buf, offset + read, length - read)
            if (r < 0) throw IOException("unexpected EOF")
            read += r
        }
    }

    private fun handleRequest(lines: List<String>) {
        if (lines.isEmpty()) return
        val parts = lines[0].split(' ')
        if (parts.size < 3) return
        val method = parts[0]
        val uri = parts[1]
        val headers = mutableMapOf<String, String>()
        for (i in 1 until lines.size) {
            val line = lines[i]
            if (line.isEmpty()) break
            val idx = line.indexOf(':')
            if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
        }
        val cseq = headers["cseq"] ?: "0"

        if (!server.isAuthorized(method, uri, headers["authorization"])) {
            respond401(cseq)
            return
        }

        when (method.uppercase()) {
            "OPTIONS" -> respond("RTSP/1.0 200 OK", cseq, extra = "Public: OPTIONS, DESCRIBE, SETUP, TEARDOWN, PLAY, GET_PARAMETER\r\n")
            "DESCRIBE" -> respondDescribe(cseq)
            "SETUP" -> respondSetup(cseq, uri, headers)
            "PLAY" -> respondPlay(cseq, uri)
            "TEARDOWN" -> respondTeardown(cseq)
            "GET_PARAMETER" -> respond("RTSP/1.0 200 OK", cseq)
            else -> respond("RTSP/1.0 405 Method Not Allowed", cseq)
        }
    }

    private fun respond401(cseq: String) {
        val resp = "RTSP/1.0 401 Unauthorized\r\nCSeq: $cseq\r\nWWW-Authenticate: ${server.authChallenge()}\r\n\r\n"
        synchronized(output) {
            output.write(resp.toByteArray())
            output.flush()
        }
    }

    private fun respondDescribe(cseq: String) {
        // 等待编码器给出 SPS/PPS/AAC config（最多 2.5s），否则重启后自动重连会拿到不完整 SDP。
        val body = server.buildSdpAwait().toByteArray()
        val head = "RTSP/1.0 200 OK\r\n" +
            "CSeq: $cseq\r\n" +
            "Content-Type: application/sdp\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "\r\n"
        synchronized(output) {
            output.write(head.toByteArray())
            output.write(body)
            output.flush()
        }
    }

    private fun respondSetup(cseq: String, uri: String, headers: Map<String, String>) {
        val transport = headers["transport"] ?: ""
        val isAudio = uri.contains("track2", ignoreCase = true)
        var rtpChannel = if (isAudio) audioRtpChannel else videoRtpChannel
        var rtcpChannel = if (isAudio) audioRtcpChannel else videoRtcpChannel
        if (transport.contains("TCP", ignoreCase = true)) {
            val m = Regex("interleaved=(\\d+)-(\\d+)").find(transport)
            if (m != null) {
                rtpChannel = m.groupValues[1].toInt()
                rtcpChannel = m.groupValues[2].toInt()
            }
        }
        if (isAudio) {
            audioRtpChannel = rtpChannel
            audioRtcpChannel = rtcpChannel
            audioSetup = true
        } else {
            videoRtpChannel = rtpChannel
            videoRtcpChannel = rtcpChannel
            videoSetup = true
        }
        respond(
            "RTSP/1.0 200 OK", cseq,
            extra = "Transport: RTP/AVP/TCP;unicast;interleaved=$rtpChannel-$rtcpChannel\r\nSession: $sessionId\r\n"
        )
    }

    private fun respondPlay(cseq: String, uri: String) {
        val extra = "Session: $sessionId\r\nRange: npt=0.000-\r\nRTP-Info: ${server.rtpInfo(uri)}\r\n"
        // 先写 PLAY 响应，再把 playing 置 true，避免 RTP 包抢在响应前面。
        respond("RTSP/1.0 200 OK", cseq, extra = extra)
        playing = true
    }

    private fun respondTeardown(cseq: String) {
        playing = false
        respond("RTSP/1.0 200 OK", cseq, extra = "Session: $sessionId\r\n")
        close()
    }

    private fun respond(statusLine: String, cseq: String, extra: String = "") {
        val resp = "$statusLine\r\nCSeq: $cseq\r\n$extra\r\n"
        synchronized(output) {
            output.write(resp.toByteArray())
            output.flush()
        }
    }

    private fun enqueue(channel: Int, packet: ByteArray): Boolean {
        if (!playing || closed) return false
        if (sendQueue.offer(Outgoing(channel, packet))) return true
        // 队列满 = 客户端读得太慢。踢掉它，绝不能让它阻塞其它客户端。
        Log.w(TAG, "slow client, send queue full, closing $sessionId")
        close()
        return false
    }

    fun sendVideoRtp(packet: ByteArray): Boolean = enqueue(videoRtpChannel, packet)

    fun sendAudioRtp(packet: ByteArray): Boolean = enqueue(audioRtpChannel, packet)

    fun sendVideoRtcp(packet: ByteArray): Boolean = if (videoSetup) enqueue(videoRtcpChannel, packet) else false

    fun sendAudioRtcp(packet: ByteArray): Boolean = if (audioSetup) enqueue(audioRtcpChannel, packet) else false

    private fun writerLoop() {
        try {
            while (!closed) {
                val msg = sendQueue.take()
                writeInterleaved(msg.channel, msg.packet)
            }
        } catch (_: InterruptedException) {
        } catch (e: IOException) {
            close()
        } catch (e: Exception) {
            Log.e(TAG, "rtsp writer error", e)
            close()
        }
    }

    private fun writeInterleaved(channel: Int, packet: ByteArray) {
        val header = byteArrayOf(
            0x24,
            channel.toByte(),
            ((packet.size shr 8) and 0xFF).toByte(),
            (packet.size and 0xFF).toByte()
        )
        synchronized(output) {
            output.write(header)
            output.write(packet)
            output.flush()
        }
    }

    fun close() {
        if (closed) return
        closed = true
        playing = false
        sendQueue.clear()
        writerThread.interrupt()
        try {
            socket.close()
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val TAG = "RtspSession"
        private const val SEND_QUEUE_CAPACITY = 512
        private const val MAX_HEADER_BYTES = 64 * 1024
        private const val MAX_BODY_BYTES = 64 * 1024
        private const val MAX_INTERLEAVED_BYTES = 64 * 1024
    }
}
