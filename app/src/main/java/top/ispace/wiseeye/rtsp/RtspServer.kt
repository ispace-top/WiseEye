package top.ispace.wiseeye.rtsp

import android.os.SystemClock
import android.util.Log
import top.ispace.wiseeye.stream.AudioFrameSink
import top.ispace.wiseeye.stream.VideoFrameSink
import top.ispace.wiseeye.util.H264Utils
import top.ispace.wiseeye.util.H264Utils.nalType
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * 自研轻量 RTSP 服务端（TCP 监听 + RTP over TCP interleaved，视频/音频双轨）。
 * 每个会话有独立的有界发送队列，编码回调线程永远不会被慢客户端阻塞。
 */
class RtspServer(
    private val port: Int,
    private val username: String = "admin",
    private val password: String = "admin123"
) : VideoFrameSink, AudioFrameSink {

    private val realm = "IPCam"
    private val nonce = DigestAuth.generateNonce()

    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var rtcpThread: Thread? = null
    private val sessions = CopyOnWriteArrayList<RtspSession>()
    private val videoPacketizer = RtpPacketizer()
    private val audioPacketizer = RtpPacketizer()
    private val sessionCounter = AtomicInteger(0)
    private val sdpLock = Object()

    @Volatile
    private var sps: ByteArray? = null

    @Volatile
    private var pps: ByteArray? = null

    @Volatile
    private var aacConfig: ByteArray? = null

    @Volatile
    private var sampleRate = 16000

    @Volatile
    private var channelCount = 1

    @Volatile
    var running = false
        private set

    fun start() {
        // SO_REUSEADDR：允许重启后立即重绑端口，避免 EADDRINUSE
        serverSocket = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(port))
        }
        running = true
        acceptThread = Thread({
            while (running) {
                try {
                    val socket = serverSocket?.accept() ?: break
                    socket.tcpNoDelay = true
                    val session = RtspSession(socket, this, "session-${sessionCounter.incrementAndGet()}")
                    sessions.add(session)
                    Thread { session.run() }.start()
                } catch (e: Exception) {
                    if (!running) break
                }
            }
        }, "RtspAccept")
        acceptThread?.start()
        rtcpThread = Thread({
            while (running) {
                try {
                    Thread.sleep(RTCP_INTERVAL_MS)
                } catch (e: InterruptedException) {
                    break
                }
                if (!running) break
                try {
                    sendRtcpReports()
                } catch (e: Exception) {
                    Log.e(TAG, "rtcp report error", e)
                }
            }
        }, "RtspRtcp").also { it.isDaemon = true; it.start() }
        Log.i(TAG, "RTSP server listening on port $port")
    }

    /** 发送 RTCP SR：用当前 elapsedRealtime 计算与 RTP 时间戳对应的 NTP 墙钟，让客户端可以对齐音视频。 */
    private fun sendRtcpReports() {
        val elapsedUs = SystemClock.elapsedRealtimeNanos() / 1000
        val wallMs = System.currentTimeMillis()
        val videoTs = (elapsedUs * 9 / 100).toInt()
        val audioTs = (elapsedUs * sampleRate / 1_000_000).toInt()
        val videoSr = RtcpSender.buildSenderReport(
            videoPacketizer.ssrc, wallMs, videoTs,
            videoPacketizer.packetCount, videoPacketizer.octetCount
        )
        val audioSr = RtcpSender.buildSenderReport(
            audioPacketizer.ssrc, wallMs, audioTs,
            audioPacketizer.packetCount, audioPacketizer.octetCount
        )
        for (session in sessions) {
            if (!session.isPlaying) continue
            session.sendVideoRtcp(videoSr)
            session.sendAudioRtcp(audioSr)
        }
    }

    fun stop() {
        running = false
        rtcpThread?.interrupt()
        rtcpThread = null
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        sessions.forEach { it.close() }
        sessions.clear()
    }

    fun removeSession(session: RtspSession) {
        sessions.remove(session)
    }

    fun buildSdp(): String = SdpBuilder.build(sps, pps, aacConfig, sampleRate, channelCount)

    /** DESCRIBE 时等待编码器输出 CSD；否则重启后立即重连的客户端会拿到没有 SPS/PPS（甚至没有音频轨）的 SDP。 */
    fun buildSdpAwait(timeoutMs: Long = 2500): String {
        val deadline = System.currentTimeMillis() + timeoutMs
        synchronized(sdpLock) {
            while ((sps == null || pps == null || aacConfig == null) && System.currentTimeMillis() < deadline) {
                try {
                    sdpLock.wait(50)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
        return buildSdp()
    }

    fun clientCount(): Int = sessions.size

    fun authChallenge(): String = "Digest realm=\"$realm\", nonce=\"$nonce\""

    fun isAuthorized(method: String, uri: String, authHeader: String?): Boolean {
        if (authHeader == null || !authHeader.startsWith("Digest", ignoreCase = true)) return false
        val u = extract(authHeader, "username") ?: return false
        val n = extract(authHeader, "nonce") ?: return false
        val r = extract(authHeader, "response") ?: return false
        if (u != username || n != nonce) return false
        return DigestAuth.verify(u, realm, password, method, uri, n, r)
    }

    private fun extract(header: String, key: String): String? =
        Regex("$key=\"([^\"]*)\"").find(header)?.groupValues?.get(1)

    override fun onSpsPps(sps: ByteArray, pps: ByteArray) {
        synchronized(sdpLock) {
            this.sps = sps.copyOf()
            this.pps = pps.copyOf()
            sdpLock.notifyAll()
        }
    }

    override fun onVideoFrame(data: ByteArray, ptsUs: Long, isKeyFrame: Boolean) {
        if (sessions.isEmpty()) return
        val frame = if (isKeyFrame) withParameterSets(data) else data
        val packets = videoPacketizer.packetizeH264(frame, ptsUs)
        if (packets.isEmpty()) return
        for (session in sessions) {
            if (session.isPlaying) {
                for (p in packets) {
                    if (!session.sendVideoRtp(p)) break
                }
            }
        }
    }

    /** 在每个关键帧前 in-band 补一份缓存的 SPS/PPS（只有缺失时才补），客户端无论何时接入都能解码。 */
    private fun withParameterSets(data: ByteArray): ByteArray {
        val s = sps ?: return data
        val p = pps ?: return data
        val nals = H264Utils.splitAnnexB(data)
        if (nals.isEmpty()) return data
        val hasSps = nals.any { nalType(it) == 7 }
        val hasPps = nals.any { nalType(it) == 8 }
        if (hasSps && hasPps) return data
        val out = ByteArrayOutputStream(data.size + s.size + p.size + 16)
        if (!hasSps) {
            out.write(byteArrayOf(0, 0, 0, 1))
            out.write(s)
        }
        if (!hasPps) {
            out.write(byteArrayOf(0, 0, 0, 1))
            out.write(p)
        }
        out.write(data)
        return out.toByteArray()
    }

    override fun onAudioConfig(aacConfig: ByteArray, sampleRate: Int, channelCount: Int) {
        synchronized(sdpLock) {
            this.aacConfig = aacConfig.copyOf()
            this.sampleRate = sampleRate
            this.channelCount = channelCount
            sdpLock.notifyAll()
        }
    }

    override fun onAudioFrame(data: ByteArray, ptsUs: Long) {
        if (sessions.isEmpty()) return
        val packets = audioPacketizer.packetizeAac(data, ptsUs, sampleRate)
        if (packets.isEmpty()) return
        for (session in sessions) {
            if (session.isPlaying) {
                for (p in packets) {
                    if (!session.sendAudioRtp(p)) break
                }
            }
        }
    }

    /** PLAY 响应的 RTP-Info：告诉客户端第一条 RTP 包的 seq / 时间戳。 */
    fun rtpInfo(requestUri: String): String {
        val video = "url=$requestUri/track1;seq=${videoPacketizer.nextSequence()};rtptime=${videoPacketizer.lastRtpTimestamp}"
        if (aacConfig == null) return video
        val audio = "url=$requestUri/track2;seq=${audioPacketizer.nextSequence()};rtptime=${audioPacketizer.lastRtpTimestamp}"
        return "$video,$audio"
    }

    companion object {
        private const val TAG = "RtspServer"
        private const val RTCP_INTERVAL_MS = 2000L
    }
}
