package top.ispace.wiseeye.stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextureTransformTest {
    // 实测的后置摄像头矩阵（1920x1080，竖屏输出）：矩阵把 buffer 转成竖屏画面。
    private val rear = floatArrayOf(
        0f, -1f, 0f, 0f,
        -1f, 0f, 0f, 0f,
        0f, 0f, 1f, 0f,
        1f, 1f, 0f, 1f
    )

    // 实测的前置摄像头矩阵：旋转方向不同，且自带一次水平镜像。
    private val front = floatArrayOf(
        0f, -1f, 0f, 0f,
        1f, 0f, 0f, 0f,
        0f, 0f, 1f, 0f,
        0f, 1f, 0f, 1f
    )

    @Test
    fun rearMatrixRotatesBufferToPortrait() {
        val t = analyzeTextureTransform(rear)
        assertEquals(90, t.rotation)
        assertTrue(t.swapsDimensions)
        assertFalse(t.mirrored)
    }

    @Test
    fun frontMatrixIsMirrored() {
        val t = analyzeTextureTransform(front)
        assertEquals(270, t.rotation)
        assertTrue(t.swapsDimensions)
        assertTrue(t.mirrored)
    }

    @Test
    fun sensorRotationSwapsOnlyForQuarterTurns() {
        assertTrue(sensorRotationSwapsDimensions(90))
        assertTrue(sensorRotationSwapsDimensions(270))
        assertFalse(sensorRotationSwapsDimensions(0))
        assertFalse(sensorRotationSwapsDimensions(180))
        assertTrue(sensorRotationSwapsDimensions(-90))
    }

    @Test
    fun defaultMatrixMeansNoRotationOrMirror() {
        val t = analyzeTextureTransform(
            floatArrayOf(
                1f, 0f, 0f, 0f,
                0f, -1f, 0f, 0f,
                0f, 0f, 1f, 0f,
                0f, 1f, 0f, 1f
            )
        )
        assertEquals(0, t.rotation)
        assertFalse(t.swapsDimensions)
        assertFalse(t.mirrored)
    }
}
