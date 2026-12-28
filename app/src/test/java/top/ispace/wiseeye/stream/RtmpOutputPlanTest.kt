package top.ispace.wiseeye.stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RtmpOutputPlanTest {
    @Test
    fun portraitBothTelegramGetsSeparate16By9PillarboxOutput() {
        val plan = planRtmpOutput(
            useRtmp = true, telegramHost = true, useRtsp = true,
            encWidth = 1080, encHeight = 1920, rawWidth = 1920, rawHeight = 1080
        )
        assertEquals(1080, plan.mainWidth)
        assertEquals(1920, plan.mainHeight)
        assertFalse(plan.mainFit)
        assertEquals(1280, plan.rtmpWidth)
        assertEquals(720, plan.rtmpHeight)
        assertTrue(plan.rtmpFit)
        assertTrue(plan.separateRtmpEncoder)
        assertTrue(plan.telegramPillarbox)
    }

    @Test
    fun portraitRtmpOnlyTelegramUsesPillarboxAsPrimaryCanvas() {
        val plan = planRtmpOutput(
            useRtmp = true, telegramHost = true, useRtsp = false,
            encWidth = 720, encHeight = 1280, rawWidth = 1280, rawHeight = 720
        )
        assertEquals(1280, plan.mainWidth)
        assertEquals(720, plan.mainHeight)
        assertTrue(plan.mainFit)
        assertFalse(plan.separateRtmpEncoder)
        assertTrue(plan.telegramPillarbox)
    }

    @Test
    fun nonTelegramPortraitKeepsOriginalPortraitStream() {
        val plan = planRtmpOutput(
            useRtmp = true, telegramHost = false, useRtsp = true,
            encWidth = 1080, encHeight = 1920, rawWidth = 1920, rawHeight = 1080
        )
        assertEquals(1080, plan.mainWidth)
        assertEquals(1920, plan.mainHeight)
        assertEquals(1080, plan.rtmpWidth)
        assertEquals(1920, plan.rtmpHeight)
        assertFalse(plan.rtmpFit)
        assertFalse(plan.separateRtmpEncoder)
        assertFalse(plan.telegramPillarbox)
    }

    @Test
    fun landscape16By9TelegramNeedsNoPillarbox() {
        val plan = planRtmpOutput(
            useRtmp = true, telegramHost = true, useRtsp = true,
            encWidth = 1920, encHeight = 1080, rawWidth = 1920, rawHeight = 1080
        )
        assertFalse(plan.telegramPillarbox)
        assertFalse(plan.separateRtmpEncoder)
        assertEquals(1920, plan.rtmpWidth)
        assertEquals(1080, plan.rtmpHeight)
        assertFalse(plan.rtmpFit)
    }

    @Test
    fun fourByThreeTelegramPortraitGetsSixteenByNineCanvas() {
        val plan = planRtmpOutput(
            useRtmp = true, telegramHost = true, useRtsp = true,
            encWidth = 480, encHeight = 640, rawWidth = 640, rawHeight = 480
        )
        assertEquals(480, plan.mainWidth)
        assertEquals(640, plan.mainHeight)
        assertEquals(640, plan.rtmpWidth)
        assertEquals(360, plan.rtmpHeight)
        assertTrue(plan.rtmpFit)
        assertTrue(plan.separateRtmpEncoder)
    }
}
