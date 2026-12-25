package top.ispace.wiseeye.rtsp

import java.nio.ByteBuffer

/**
 * 构造 RTCP Sender Report（RFC 3550），并把 CNAME 的 SDES 一并带上。
 * 没有 SR 客户端无法把 RTP 时间戳映射到 NTP 墙钟，音视频同步会靠猜。
 */
object RtcpSender {

    private const val NTP_UNIX_OFFSET_SECONDS = 2_208_988_800L

    fun buildSenderReport(
        ssrc: Int,
        wallTimeMs: Long,
        rtpTimestamp: Int,
        packetCount: Long,
        octetCount: Long
    ): ByteArray {
        val ntpSeconds = wallTimeMs / 1000 + NTP_UNIX_OFFSET_SECONDS
        val ntpFraction = ((wallTimeMs % 1000) * 4_294_967_296L / 1000).toInt()

        val sr = ByteBuffer.allocate(28)
        sr.put(0x80.toByte())                 // V=2, P=0, RC=0
        sr.put(200.toByte())                  // PT=SR
        sr.putShort(6)                        // length = 6 words (28 bytes)
        sr.putInt(ssrc)
        sr.putInt(ntpSeconds.toInt())
        sr.putInt(ntpFraction)
        sr.putInt(rtpTimestamp)
        sr.putInt(packetCount.toInt())
        sr.putInt(octetCount.toInt())

        val cname = "WiseEye".toByteArray(Charsets.UTF_8)
        val sdesBytes = 4 + 2 + cname.size + 1
        val padded = (sdesBytes + 3) and 3.inv()
        val sdes = ByteBuffer.allocate(4 + padded)
        sdes.put(0x81.toByte())               // V=2, P=0, SC=1
        sdes.put(202.toByte())                // PT=SDES
        sdes.putShort(((padded / 4)).toShort())
        sdes.putInt(ssrc)
        sdes.put(1)                           // CNAME
        sdes.put(cname.size.toByte())
        sdes.put(cname)
        while (sdes.position() < 4 + padded) sdes.put(0)

        val out = ByteArray(sr.capacity() + sdes.capacity())
        System.arraycopy(sr.array(), 0, out, 0, sr.capacity())
        System.arraycopy(sdes.array(), 0, out, sr.capacity(), sdes.capacity())
        return out
    }
}
