package top.ispace.wiseeye.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SubStreamPlanTest {

    @Test
    fun landscape1080pGets640x360At15fps() {
        val p = planSubStream(1920, 1080, 25)
        assertEquals(640, p.width)
        assertEquals(360, p.height)
        assertEquals(15, p.fps)
        assertEquals(512_000, p.bitrate)
    }

    @Test
    fun portrait1080pKeepsPortraitOrientation() {
        val p = planSubStream(1080, 1920, 25)
        assertEquals(360, p.width)
        assertEquals(640, p.height)
        assertEquals(15, p.fps)
    }

    @Test
    fun fourByThreeGets480x360() {
        val p = planSubStream(1920, 1440, 30)
        assertEquals(480, p.width)
        assertEquals(360, p.height)
        assertEquals(15, p.fps)
    }

    @Test
    fun lowFpsMainCapsSubFpsInsteadOfRaisingIt() {
        assertEquals(10, planSubStream(1280, 720, 10).fps)
        assertEquals(15, planSubStream(1280, 720, 15).fps)
        assertEquals(15, planSubStream(1280, 720, 20).fps)
    }

    @Test
    fun dimensionsAreEvenEvenForOddAspectRatios() {
        val p = planSubStream(1001, 563, 25)
        assertEquals(0, p.width % 2)
        assertEquals(0, p.height % 2)
        assertTrue(p.width <= 640)
        assertTrue(p.height <= 640)
    }

    @Test
    fun subRtspPortIsMainPlusOne() {
        assertEquals(8555, subRtspPort(8554))
        assertEquals(1025, subRtspPort(1024))
    }

    @Test
    fun subRtspPortSkipsOnvifHttpAndHandlesUpperBound() {
        // 主端口 7999 时 +1 会撞上 ONVIF HTTP 的 8000，必须跳到 8001。
        assertEquals(8001, subRtspPort(7999))
        assertEquals(65534, subRtspPort(65535))
        assertEquals(65535, subRtspPort(65534))
        assertEquals(8001, subRtspPort(8000))
    }
}
