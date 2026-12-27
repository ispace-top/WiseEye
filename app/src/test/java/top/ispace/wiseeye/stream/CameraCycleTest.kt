package top.ispace.wiseeye.stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraCycleTest {

    @Test
    fun pickerOnlyWithMoreThanTwoFacings() {
        assertFalse(CameraManager.shouldShowCameraPicker(emptyList()))
        assertFalse(CameraManager.shouldShowCameraPicker(listOf(0, 1)))
        assertFalse(CameraManager.shouldShowCameraPicker(listOf(2)))
        assertTrue(CameraManager.shouldShowCameraPicker(listOf(0, 1, 2)))
    }

    @Test
    fun cyclesBackFrontExternalAndWraps() {
        val cams = listOf(0, 1, 2) // BACK, FRONT, EXTERNAL
        assertEquals(1, CameraManager.nextFacing(cams, 0))
        assertEquals(2, CameraManager.nextFacing(cams, 1))
        assertEquals(0, CameraManager.nextFacing(cams, 2))
    }

    @Test
    fun onlyExternalBoardSelectsIt() {
        assertEquals(2, CameraManager.nextFacing(listOf(2), 0))
        assertEquals(2, CameraManager.nextFacing(listOf(2), 1))
    }

    @Test
    fun currentMissingFallsToFirstAvailable() {
        assertEquals(1, CameraManager.nextFacing(listOf(1, 2), 0))
    }

    @Test
    fun emptyAvailableFallsBackToFrontBackToggle() {
        assertEquals(1, CameraManager.nextFacing(emptyList(), 0))
        assertEquals(0, CameraManager.nextFacing(emptyList(), 1))
    }
}
