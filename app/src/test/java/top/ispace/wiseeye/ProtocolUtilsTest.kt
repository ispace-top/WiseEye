package top.ispace.wiseeye

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.ispace.wiseeye.data.ConfigStore
import top.ispace.wiseeye.rtmp.Amf0
import top.ispace.wiseeye.rtmp.RtmpUrl
import top.ispace.wiseeye.rtmp.isTelegramRtmpUrl
import top.ispace.wiseeye.rtmp.parseRtmpUrl
import top.ispace.wiseeye.rtsp.DigestAuth
import top.ispace.wiseeye.rtsp.RtcpSender
import top.ispace.wiseeye.rtsp.RtpPacketizer
import top.ispace.wiseeye.util.H264Utils
import java.nio.ByteBuffer

class ProtocolUtilsTest {

    private fun nal(type: Int, size: Int) = ByteArray(size) { 0x55 }.also { it[0] = (0x60 or type).toByte() }

    @Test
    fun splitsAnnexBBothStartCodeLengths() {
        val a = nal(7, 4)
        val b = nal(8, 3)
        val frame = byteArrayOf(0, 0, 0, 1) + a + byteArrayOf(0, 0, 1) + b
        val nals = H264Utils.splitAnnexB(frame)
        assertEquals(2, nals.size)
        assertArrayEquals(a, nals[0])
        assertArrayEquals(b, nals[1])
    }

    @Test
    fun h264FuAFragmentationSetsStartEndAndMarker() {
        val frame = byteArrayOf(0, 0, 0, 1) + nal(5, 3001)
        val out = RtpPacketizer().packetizeH264(frame, 1_000_000L)
        assertEquals(3, out.size)
        assertEquals(28, out[0][12].toInt() and 0x1f)
        assertTrue(out[0][13].toInt() and 0x80 != 0) // start
        assertTrue(out[0][13].toInt() and 0x40 == 0)
        assertTrue(out[2][13].toInt() and 0x40 != 0) // end
        assertEquals(0x80, out[2][1].toInt() and 0x80) // marker on last
        assertTrue(out[0][1].toInt() and 0x80 == 0)
        val ts = ByteBuffer.wrap(out[0], 4, 4).int
        assertEquals((1_000_000L * 9 / 100).toInt(), ts)
    }

    @Test
    fun aacAuHeaderAndSampleRateTimestamp() {
        val aac = ByteArray(200) { 1 }
        val out = RtpPacketizer().packetizeAac(aac, 1_000_000L, 16000)
        assertEquals(1, out.size)
        assertEquals(2 + 200, out[0].size - 12)
        val au = ((out[0][12].toInt() and 0xff) shl 8) or (out[0][13].toInt() and 0xff)
        assertEquals(200 shl 3, au)
        assertEquals(16000, ByteBuffer.wrap(out[0], 4, 4).int)
    }

    @Test
    fun rtcpSenderReportEncodesCorrectFieldsAndSdes() {
        val pkt = RtcpSender.buildSenderReport(0x12345678, 1_700_000_000_500L, 90000, 12, 3456)
        assertEquals(48, pkt.size)
        assertEquals(0x80, pkt[0].toInt() and 0xff)
        assertEquals(200, pkt[1].toInt() and 0xff)
        assertEquals(6, ByteBuffer.wrap(pkt, 2, 2).short.toInt())
        val b = ByteBuffer.wrap(pkt)
        b.position(4)
        assertEquals(0x12345678, b.int)
        assertEquals((1_700_000_000L + 2_208_988_800L).toInt(), b.int)
        assertEquals(1_700_000_000_500L % 1000 * 4_294_967_296L / 1000, b.int.toLong() and 0xffffffffL)
        assertEquals(90000, b.int)
        assertEquals(12, b.int)
        assertEquals(3456, b.int)
        assertEquals(202, pkt[29].toInt() and 0xff) // SDES begins after 28-byte SR
    }

    @Test
    fun digestRoundTrip() {
        val response = DigestAuth.computeDigest("admin", "IPCam", "admin123", "DESCRIBE", "rtsp://x/live", "abc")
        assertTrue(DigestAuth.verify("admin", "IPCam", "admin123", "DESCRIBE", "rtsp://x/live", "abc", response))
        assertTrue(!DigestAuth.verify("admin", "IPCam", "wrong", "DESCRIBE", "rtsp://x/live", "abc", response))
    }

    @Test
    fun rtmpUrlParsing() {
        assertEquals(RtmpUrl("192.168.1.23", 1935, "live", "cam"), parseRtmpUrl("rtmp://192.168.1.23/live/cam"))
        assertEquals(RtmpUrl("example.com", 1940, "app", "key?token=x"), parseRtmpUrl("rtmp://example.com:1940/app/key?token=x"))
        assertNull(parseRtmpUrl("http://example.com/live/cam"))
        assertEquals(RtmpUrl("example.com", 1935, "live", ""), parseRtmpUrl("rtmp://example.com/live"))
        assertEquals(RtmpUrl("dc4-1.rtmp.t.me", 443, "s", "key:secret", true), parseRtmpUrl("rtmps://dc4-1.rtmp.t.me/s/key:secret"))
        assertEquals(RtmpUrl("example.com", 443, "live", "cam", true), parseRtmpUrl("rtmps://example.com:443/live/cam"))
        assertNull(parseRtmpUrl("rtmp://example.com:bad/live/cam"))
    }

    @Test
    fun pushModeGatesRtspAndRtmp() {
        assertTrue(ConfigStore.usesRtsp(ConfigStore.MODE_RTSP))
        assertTrue(!ConfigStore.usesRtmp(ConfigStore.MODE_RTSP))
        assertTrue(!ConfigStore.usesRtsp(ConfigStore.MODE_RTMP))
        assertTrue(ConfigStore.usesRtmp(ConfigStore.MODE_RTMP))
        assertTrue(ConfigStore.usesRtsp(ConfigStore.MODE_BOTH))
        assertTrue(ConfigStore.usesRtmp(ConfigStore.MODE_BOTH))
    }

    @Test
    fun amf0DecodeCreateStreamResultWithNull() {
        val payload = Amf0.string("_result") + Amf0.number(2.0) + Amf0.nullValue() + Amf0.number(1.0)
        val values = Amf0.decodeValues(payload)
        assertEquals(4, values.size)
        assertEquals("_result", values[0])
        assertEquals(2.0, values[1])
        assertNull(values[2])
        assertEquals(1.0, values[3])
    }

    @Test
    fun amf0DecodeNestedObject() {
        val obj = Amf0.objectValue("level" to "status", "code" to "NetStream.Publish.Start")
        val values = Amf0.decodeValues(Amf0.string("onStatus") + Amf0.number(0.0) + Amf0.nullValue() + obj)
        assertEquals("onStatus", values[0])
        assertEquals(0.0, values[1])
        @Suppress("UNCHECKED_CAST")
        val map = values[3] as Map<String, Any?>
        assertEquals("status", map["level"])
        assertNotNull(map["code"])
    }

    @Test
    fun telegramRtmpHostIsRecognized() {
        assertTrue(isTelegramRtmpUrl("rtmps://dc5-1.rtmp.t.me/s/key:secret"))
        assertTrue(isTelegramRtmpUrl("rtmp://rtmp.t.me/s/key"))
        assertFalse(isTelegramRtmpUrl("rtmp://a.rtmp.youtube.com/live2/key"))
        assertFalse(isTelegramRtmpUrl("rtmp://10.1.1.163:1935/live/test"))
    }

}
