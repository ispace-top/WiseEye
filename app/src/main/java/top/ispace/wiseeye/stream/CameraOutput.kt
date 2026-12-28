package top.ispace.wiseeye.stream

import android.view.Surface

/**
 * 一个 GL 输出画布。
 *
 * @param surface 编码器输入 Surface。
 * @param width 编码器画布宽。
 * @param height 编码器画布高。
 * @param fit true：等比缩放完整显示，剩余区域保持黑边（letterbox）；
 *   false：等比铺满画布，超出部分居中裁掉（cover，保持既有行为）。
 */
data class CameraOutput(
    val surface: Surface,
    val width: Int,
    val height: Int,
    val fit: Boolean = false
)
