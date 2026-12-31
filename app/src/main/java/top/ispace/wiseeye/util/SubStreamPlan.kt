package top.ispace.wiseeye.util

/** 子码流编码参数（画面比例与主码流一致，方向已按输出方向交换）。 */
data class SubStreamProfile(
    val width: Int,
    val height: Int,
    val fps: Int,
    val bitrate: Int
)

/**
 * 子码流固定为“短片边约 360、长边不超过 640”的低清画布，帧率不超过 15fps。
 * 分辨率随主码流比例自动匹配：1920x1080 → 640x360，1080x1920 → 360x640，
 * 1920x1440 → 480x360，640x480 → 480x360。尺寸取偶数以兼容 H.264 编码器。
 */
fun planSubStream(encWidth: Int, encHeight: Int, mainFps: Int): SubStreamProfile {
    val w = encWidth.coerceAtLeast(2)
    val h = encHeight.coerceAtLeast(2)
    val scale = 360.0 / minOf(w, h)
    var sw = roundEven(w * scale)
    var sh = roundEven(h * scale)
    val longest = maxOf(sw, sh)
    if (longest > 640) {
        val f = 640.0 / longest
        sw = roundEven(sw * f)
        sh = roundEven(sh * f)
    }
    return SubStreamProfile(
        width = sw.coerceAtLeast(2),
        height = sh.coerceAtLeast(2),
        fps = minOf(mainFps.coerceAtLeast(1), 15),
        bitrate = 512_000
    )
}

private fun roundEven(value: Double): Int = (((value.toInt() + 1) / 2) * 2).coerceAtLeast(2)

/**
 * 子码流监听端口：主端口 + 1，避开固定的 ONVIF HTTP 端口 8000；
 * 主端口为 65535 时退到 65534。
 */
fun subRtspPort(mainPort: Int): Int {
    var candidate = if (mainPort in 1 until 65535) mainPort + 1 else mainPort - 1
    if (candidate == ONVIF_HTTP_PORT) {
        candidate = if (candidate < 65535) candidate + 1 else candidate - 1
    }
    return candidate
}

private const val ONVIF_HTTP_PORT = 8000
