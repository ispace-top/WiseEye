package top.ispace.wiseeye

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.ispace.wiseeye.rtmp.Amf0
import top.ispace.wiseeye.rtmp.RtmpChunkReader
import top.ispace.wiseeye.rtmp.RtmpMessage
import top.ispace.wiseeye.rtmp.RtmpPusher
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 用一个最小的本地假 RTMP 服务器跑通：握手 → connect → createStream → publish →
 * SPS/PPS/AAC config → 一条 >4096 字节的视频消息（必须被正确分块重组）。
 */
class RtmpPublisherIntegrationTest {

    @Test
    fun rtmpPublishFlowAndLargeMessageChunking() {
        val server = ServerSocket(0)
        val received = CopyOnWriteArrayList<RtmpMessage>()
        val failure = CopyOnWriteArrayList<Throwable>()
        val gotBigVideo = CountDownLatch(1)

        val serverThread = Thread {
            try {
                server.soTimeout = 5000
                server.accept().use { sock ->
                    sock.soTimeout = 5000
                    val inp = BufferedInputStream(sock.getInputStream())
                    val out = BufferedOutputStream(sock.getOutputStream())
                    val c0 = inp.read()
                    assertEquals(3, c0)
                    val c1 = ByteArray(1536); readFully(inp, c1)
                    out.write(3); out.write(ByteArray(1536) { 0x31 }); out.write(ByteArray(1536) { 0x32 }); out.flush()
                    val c2 = ByteArray(1536); readFully(inp, c2)

                    val reader = RtmpChunkReader(inp)
                    // 服务器先下发布 Set Chunk Size 4096，测试客户端会更新 reader 吗？服务器侧也更新。
                    sendServerMessage(out, 2, 1, 0, 0, byteArrayOf(0, 0, 0x10, 0))

                    fun expectCommand(name: String): RtmpMessage {
                        while (true) {
                            val m = reader.readMessage() ?: throw AssertionError("closed")
                            if (m.type == 1) {
                                reader.inChunkSize = 4096
                                continue
                            }
                            if (m.type == 20 && String(m.payload, Charsets.ISO_8859_1).contains(name)) return m
                        }
                    }

                    val connect = expectCommand("connect")
                    assertEquals(0, connect.streamId)
                    sendServerMessage(out, 3, 20, 0, 0,
                        Amf0.string("_result") + Amf0.number(1.0) +
                            Amf0.objectValue("fmsVer" to "FMS/3,0,1,123") +
                            Amf0.objectValue("level" to "status", "code" to "NetConnection.Connect.Success"))
                    val create = expectCommand("createStream")
                    sendServerMessage(out, 3, 20, 0, 0,
                        Amf0.string("_result") + Amf0.number(2.0) + Amf0.nullValue() + Amf0.number(1.0))
                    val publish = expectCommand("publish")
                    assertEquals(1, publish.streamId)
                    sendServerMessage(out, 3, 20, 1, 0,
                        Amf0.string("onStatus") + Amf0.number(0.0) + Amf0.nullValue() +
                            Amf0.objectValue("level" to "status", "code" to "NetStream.Publish.Start"))

                    val deadline = System.currentTimeMillis() + 8000
                    while (System.currentTimeMillis() < deadline) {
                        val m = reader.readMessage() ?: break
                        if (m.type == 1) {
                            reader.inChunkSize = (m.payload[0].toInt() and 0xff shl 24) or
                                ((m.payload[1].toInt() and 0xff) shl 16) or
                                ((m.payload[2].toInt() and 0xff) shl 8) or (m.payload[3].toInt() and 0xff)
                            continue
                        }
                        received.add(m)
                        if (m.type == 9 && m.payload.size > 8000) {
                            gotBigVideo.countDown()
                            break
                        }
                    }
                }
            } catch (t: Throwable) {
                failure.add(t)
            }
        }
        serverThread.isDaemon = true
        serverThread.start()

        val pusher = RtmpPusher()
        assertTrue(
            pusher.start(
                "rtmp://127.0.0.1:${server.localPort}/live/key?token=abc",
                videoWidth = 1080,
                videoHeight = 1920,
                fps = 25,
                videoBitrate = 2_000_000,
                audioSampleRate = 16_000,
                audioChannels = 1,
                audioBitrate = 64_000
            )
        )
        val connectDeadline = System.currentTimeMillis() + 5000
        while (!pusher.connected && System.currentTimeMillis() < connectDeadline) Thread.sleep(10)
        assertTrue("client should connect", pusher.connected)

        val sps = byteArrayOf(0x67, 0x42, 0x00, 0x1F.toByte(), 0x11, 0x22)
        val pps = byteArrayOf(0x68, 0xCE.toByte(), 0x3C, 0x80.toByte())
        pusher.onSpsPps(sps, pps)
        pusher.onAudioConfig(byteArrayOf(0x12, 0x08), 16000, 1)
        val bigNal = ByteArray(9000) { 0x11 }.also { it[0] = 0x65 }
        val frame = byteArrayOf(0, 0, 0, 1) + bigNal
        pusher.onVideoFrame(frame, 1_000_000L, true)
        pusher.onAudioFrame(ByteArray(40) { 0x22 }, 1_020_000L)

        assertTrue("server should receive the chunked video message", gotBigVideo.await(5, TimeUnit.SECONDS))
        assertTrue(failure.toString(), failure.isEmpty())
        Thread.sleep(200)
        pusher.stop()

        val video = received.lastOrNull { it.type == 9 }
        assertNotNull(video)
        assertEquals(1, received.first { it.type == 9 }.streamId)
        // AVCPacketType=1 的 NALU 包：5 字节 FLV 头 + 4 字节长度 + 9000 字节 NAL。
        assertEquals(5 + 4 + 9000, video!!.payload.size)
        assertEquals(0, video.timestamp)
        assertTrue(received.any { it.type == 8 && it.payload.isNotEmpty() })
        // FLV onMetaData 必须带上编码器实际输出的宽高（这里是竖屏 1080x1920）。
        val meta = received.firstOrNull { it.type == 18 }
        assertNotNull(meta)
        assertEquals(1, meta!!.streamId)
        val values = Amf0.decodeValues(meta.payload)
        assertEquals("@setDataFrame", values[0])
        assertEquals("onMetaData", values[1])
        @Suppress("UNCHECKED_CAST")
        val props = values[2] as Map<String, Any?>
        assertEquals(1080.0, props["width"])
        assertEquals(1920.0, props["height"])
        assertEquals(7.0, props["videocodecid"])
        assertEquals(25.0, props["framerate"])
        assertEquals(10.0, props["audiocodecid"])
        assertEquals(true, props["hasVideo"])
        assertEquals(true, props["hasAudio"])
        assertFalse(pusher.connected)
        server.close()
    }

    private fun readFully(inp: BufferedInputStream, buf: ByteArray) {
        var read = 0
        while (read < buf.size) {
            val r = inp.read(buf, read, buf.size - read)
            if (r < 0) throw AssertionError("EOF")
            read += r
        }
    }

    private fun sendServerMessage(out: BufferedOutputStream, csid: Int, type: Int, streamId: Int, ts: Int, payload: ByteArray) {
        out.write(csid and 0x3F)
        out.write((ts shr 16) and 0xFF); out.write((ts shr 8) and 0xFF); out.write(ts and 0xFF)
        out.write((payload.size shr 16) and 0xFF); out.write((payload.size shr 8) and 0xFF); out.write(payload.size and 0xFF)
        out.write(type)
        out.write(streamId and 0xFF); out.write((streamId shr 8) and 0xFF)
        out.write((streamId shr 16) and 0xFF); out.write((streamId shr 24) and 0xFF)
        out.write(payload)
        out.flush()
    }
}
