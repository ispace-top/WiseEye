package top.ispace.wiseeye.stream

/**
 * 视频编码/渲染输出画布方案。
 *
 * @param mainWidth/mainHeight 主编码器（RTSP 优先）画布尺寸。
 * @param mainFit 主画布是否等比完整显示（true 留黑边，false 居中裁满）。
 * @param rtmpWidth/rtmpHeight RTMP 编码器画布尺寸（也是 onMetaData 的宽高）。
 * @param rtmpFit RTMP 画布是否等比完整显示。
 * @param separateRtmpEncoder 是否为 RTMP 单独创建第二个编码器和 GL 输出。
 * @param telegramPillarbox 当前是否为 Telegram 的 16:9 限制做了黑边适配。
 */
internal data class RtmpOutputPlan(
    val mainWidth: Int,
    val mainHeight: Int,
    val mainFit: Boolean,
    val rtmpWidth: Int,
    val rtmpHeight: Int,
    val rtmpFit: Boolean,
    val separateRtmpEncoder: Boolean,
    val telegramPillarbox: Boolean
)

/**
 * 计算视频输出画布。
 *
 * Telegram 的 RTMP 直播（群组/频道）服务端固定输出 1280x720 且不保持宽高比，所以只有
 * Telegram + 非 16:9 主画面时才生成 16:9 黑边画布。其他 RTMP 目标保持原始方向/尺寸，
 * 通用 RTMP 行为不受影响。RTSP/ONVIF 始终使用主画布，因此竖屏 RTSP 不受 Telegram 适配影响。
 *
 * @param useRtmp 是否启用 RTMP。
 * @param telegramHost RTMP 主机是否为 Telegram（*.rtmp.t.me）。
 * @param useRtsp 是否启用 RTSP/ONVIF。
 * @param encWidth/encHeight 按 rotation 处理后的原视频尺寸。
 * @param rawWidth/rawHeight 用户设置里配置的原始宽高。
 */
internal fun planRtmpOutput(
    useRtmp: Boolean,
    telegramHost: Boolean,
    useRtsp: Boolean,
    encWidth: Int,
    encHeight: Int,
    rawWidth: Int,
    rawHeight: Int
): RtmpOutputPlan {
    val encIs16By9 = encWidth * 9 == encHeight * 16
    val pillarbox = useRtmp && telegramHost && !encIs16By9
    val canvas = if (pillarbox) telegram16x9Canvas(rawWidth, rawHeight) else encWidth to encHeight

    // 只有 RTMP 时，主编码器就是 Telegram 专用画布（fit=true）；RTSP 存在时主编码器
    // 仍保持原竖屏/横屏画面，Telegram 画布走第二个编码器。
    val mainWidth: Int
    val mainHeight: Int
    val mainFit: Boolean
    if (useRtsp) {
        mainWidth = encWidth
        mainHeight = encHeight
        mainFit = false
    } else if (pillarbox) {
        mainWidth = canvas.first
        mainHeight = canvas.second
        mainFit = true
    } else {
        mainWidth = encWidth
        mainHeight = encHeight
        mainFit = false
    }

    return RtmpOutputPlan(
        mainWidth = mainWidth,
        mainHeight = mainHeight,
        mainFit = mainFit,
        rtmpWidth = if (pillarbox) canvas.first else encWidth,
        rtmpHeight = if (pillarbox) canvas.second else encHeight,
        rtmpFit = pillarbox,
        separateRtmpEncoder = useRtmp && pillarbox && useRtsp,
        telegramPillarbox = pillarbox
    )
}

/**
 * Telegram 实际画布是 1280x720，黑边画布不必超过它；若用户原配置是 4:3 等比例，
 * 以原始宽为基准生成 16:9（如 640x480 → 640x360），避免把小分辨率源强行放大。
 */
private fun telegram16x9Canvas(rawWidth: Int, rawHeight: Int): Pair<Int, Int> {
    val sourceWidth = if (rawWidth > 0 && rawHeight > 0 && rawWidth * 9 == rawHeight * 16) {
        rawWidth
    } else {
        rawWidth.coerceAtLeast(16)
    }
    val width = minOf(sourceWidth, 1280)
    val evenWidth = (width / 2) * 2
    val height = evenWidth * 9 / 16
    val evenHeight = (height / 2) * 2
    return evenWidth to evenHeight.coerceAtLeast(2)
}
