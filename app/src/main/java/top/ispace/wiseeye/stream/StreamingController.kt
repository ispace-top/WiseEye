package top.ispace.wiseeye.stream

import android.content.Context
import android.util.Log
import android.view.Surface
import androidx.lifecycle.LifecycleOwner
import top.ispace.wiseeye.data.ConfigStore
import top.ispace.wiseeye.onvif.OnvifServer
import top.ispace.wiseeye.onvif.WsDiscoveryServer
import top.ispace.wiseeye.rtmp.RtmpPusher
import top.ispace.wiseeye.rtmp.isTelegramRtmpUrl
import top.ispace.wiseeye.rtsp.RtspServer
import top.ispace.wiseeye.util.NetworkUtil
import top.ispace.wiseeye.util.planSubStream

/**
 * 流控制中心：编排「相机采集 → 硬编 → RTSP 服务端」全链路。
 */
class StreamingController(private val context: Context) {

    private var encoder: VideoEncoder? = null
    private var audioEncoder: AudioEncoder? = null
    private var audioRecorder: AudioRecorder? = null
    private var rtspServer: RtspServer? = null
    private var cameraManager: CameraManager? = null
    private var rtmpEncoder: VideoEncoder? = null
    private var subEncoder: VideoEncoder? = null
    private var subRtspServer: RtspServer? = null
    private var localRecorder: LocalRecorder? = null
    private var onvifServer: OnvifServer? = null
    private var wsDiscovery: WsDiscoveryServer? = null
    private var rtmpPusher: RtmpPusher? = null

    @Volatile
    var isStreaming = false
        private set

    var onError: ((String) -> Unit)? = null

    /** 摄像头朝向列表或当前朝向变化（用于主页判断直接切换/弹列表）。 */
    var onCameraState: ((List<Int>, Int) -> Unit)? = null

    fun start(lifecycleOwner: LifecycleOwner) {
        if (isStreaming) return
        val port = ConfigStore.rtspPort(context)
        val width = ConfigStore.width(context)
        val height = ConfigStore.height(context)
        val fps = ConfigStore.fps(context)
        val bitrate = ConfigStore.bitrate(context)
        val username = ConfigStore.username(context)
        val password = ConfigStore.password(context)
        val rotation = ConfigStore.rotation(context)
        val mode = ConfigStore.pushMode(context)
        val useRtsp = ConfigStore.usesRtsp(mode)
        val rtmpUrl = ConfigStore.rtmpUrl(context)
        val useRtmp = ConfigStore.usesRtmp(mode) && rtmpUrl.isNotBlank()
        val useSubStream = useRtsp && ConfigStore.subStreamEnabled(context)
        val useRecording = ConfigStore.recordingEnabled(context)
        if (!useRtsp && !useRtmp) {
            onError?.invoke("未配置推流地址，请先在设置中选择推流方式")
            return
        }
        // 竖屏时交换宽高
        val encW = if (rotation == 90) height else width
        val encH = if (rotation == 90) width else height
        // Telegram 的 RTMP 直播固定 16:9（1280x720）且不保持宽高比；只对 Telegram 域名
        // 生成 16:9 黑边画布，其他 RTMP 目标仍使用原始方向/尺寸。RTSP 始终用主画布。
        val plan = planRtmpOutput(
            useRtmp = useRtmp,
            telegramHost = useRtmp && isTelegramRtmpUrl(rtmpUrl),
            useRtsp = useRtsp,
            encWidth = encW,
            encHeight = encH,
            rawWidth = width,
            rawHeight = height
        )
        val subProfile = planSubStream(plan.mainWidth, plan.mainHeight, fps)
        val subPort = ConfigStore.subRtspPort(context)
        Log.i(TAG, "video layout: main=${plan.mainWidth}x${plan.mainHeight}${if (plan.mainFit) " fit" else ""}, rtmp=${plan.rtmpWidth}x${plan.rtmpHeight}${if (plan.rtmpFit) " fit" else ""}, separateRtmpEncoder=${plan.separateRtmpEncoder}, telegramPillarbox=${plan.telegramPillarbox}, sub=${if (useSubStream) "${subProfile.width}x${subProfile.height}@${subProfile.fps}/$subPort" else "off"}, recording=$useRecording")
        try {
            val mainVideoMux = StreamSinkMultiplexer()
            val rtmpVideoMux = StreamSinkMultiplexer()
            val audioMux = StreamSinkMultiplexer()

            if (useRecording) {
                try {
                    val rec = LocalRecorder(context, plan.mainWidth, plan.mainHeight)
                    mainVideoMux.addVideo(rec)
                    audioMux.addAudio(rec)
                    rec.start()
                    localRecorder = rec
                } catch (e: Exception) {
                    Log.e(TAG, "local recording failed to start, streaming continues", e)
                    localRecorder = null
                }
            }

            if (useRtsp) {
                val server = RtspServer(port, username, password)
                server.start()
                rtspServer = server // 立即赋值，异常时 stop() 能正确关闭
                mainVideoMux.addVideo(server)
                audioMux.addAudio(server)
            }

            if (useRtmp) {
                val pusher = RtmpPusher()
                pusher.onError = { msg -> Log.e(TAG, "RTMP: $msg") }
                audioMux.addAudio(pusher)
                // 双编码时 RTMP 用自己的视频编码器；其余情况共用主编码器。
                if (plan.separateRtmpEncoder) rtmpVideoMux.addVideo(pusher) else mainVideoMux.addVideo(pusher)
                // start() 只解析 URL 并在独立线程连接，绝不在主线程做 Socket I/O。
                if (pusher.start(
                        rtmpUrl,
                        videoWidth = plan.rtmpWidth,
                        videoHeight = plan.rtmpHeight,
                        fps = fps,
                        videoBitrate = bitrate,
                        audioSampleRate = AUDIO_SAMPLE_RATE,
                        audioChannels = AUDIO_CHANNELS,
                        audioBitrate = AUDIO_BITRATE
                    )
                ) {
                    rtmpPusher = pusher
                } else {
                    Log.e(TAG, "invalid RTMP URL (bad format)")
                }
            }

            val outputs = mutableListOf<CameraOutput>()
            val enc = VideoEncoder()
            enc.onError = { msg -> onError?.invoke(msg) }
            val mainSurface = enc.start(plan.mainWidth, plan.mainHeight, fps, bitrate, mainVideoMux)
            encoder = enc
            outputs.add(CameraOutput(mainSurface, plan.mainWidth, plan.mainHeight, plan.mainFit))
            if (plan.separateRtmpEncoder) {
                // Telegram 16:9 黑边输出：独立编码器 + 独立 GL 画布，RTSP 继续使用主竖屏编码。
                val rtmpEnc = VideoEncoder()
                rtmpEnc.onError = { msg -> onError?.invoke(msg) }
                val rtmpSurface = rtmpEnc.start(plan.rtmpWidth, plan.rtmpHeight, fps, bitrate, rtmpVideoMux)
                rtmpEncoder = rtmpEnc
                outputs.add(CameraOutput(rtmpSurface, plan.rtmpWidth, plan.rtmpHeight, plan.rtmpFit))
            }

            // 子码流失败不能影响主码流：单独兜底，且只把实际启动成功的结果交给 ONVIF/主界面。
            var subStreamActual = false
            if (useSubStream) {
                val subEnc = VideoEncoder()
                var subServer: RtspServer? = null
                try {
                    val subMux = StreamSinkMultiplexer()
                    subEnc.onError = { msg -> Log.w(TAG, "sub stream encoder: $msg") }
                    val subSurface = subEnc.start(subProfile.width, subProfile.height, subProfile.fps, subProfile.bitrate, subMux)
                    val server = RtspServer(subPort, username, password)
                    server.start()
                    subServer = server
                    subEncoder = subEnc
                    subRtspServer = server
                    subMux.addVideo(server)
                    audioMux.addAudio(server)
                    outputs.add(CameraOutput(subSurface, subProfile.width, subProfile.height, false))
                    subStreamActual = true
                    Log.i(TAG, "sub stream ready: ${subProfile.width}x${subProfile.height}@${subProfile.fps} bitrate=${subProfile.bitrate} port=$subPort")
                } catch (e: Exception) {
                    Log.e(TAG, "sub stream unavailable, main stream keeps running", e)
                    subEnc.stop()
                    subServer?.stop()
                    subEncoder = null
                    subRtspServer = null
                }
            }

            val audioEnc = AudioEncoder()
            audioEnc.start(AUDIO_SAMPLE_RATE, AUDIO_CHANNELS, AUDIO_BITRATE, audioMux)
            audioEncoder = audioEnc
            val recorder = AudioRecorder()
            recorder.start(audioEnc)
            audioRecorder = recorder

            var onvif: OnvifServer? = null
            if (useRtsp) {
                val server = OnvifServer(
                    rtspPort = port, width = encW, height = encH, fps = fps,
                    username = username, password = password, context = context,
                    mainBitrate = bitrate,
                    subStreamEnabled = subStreamActual,
                    subRtspPort = subPort,
                    subWidth = subProfile.width,
                    subHeight = subProfile.height,
                    subFps = subProfile.fps,
                    subBitrate = subProfile.bitrate
                )
                server.start()
                onvifServer = server
                onvif = server

                val ws = WsDiscoveryServer(
                    xAddrsProvider = { "http://${NetworkUtil.getLocalIpv4Address(context) ?: "0.0.0.0"}:8000/onvif/device_service" },
                    uuid = "urn:uuid:" + ConfigStore.deviceUuid(context)
                )
                ws.start()
                wsDiscovery = ws
            }

            val cam = CameraManager(context)
            onvif?.let { server -> cam.onZoomReady = { zc -> server.setZoomController(zc) } }
            cam.onError = { msg -> onError?.invoke(msg) }
            cam.onCameraState = { facings, facing -> onCameraState?.invoke(facings, facing) }
            cam.bind(outputs, lifecycleOwner, rotation = rotation, width = width, height = height)
            cameraManager = cam

            isStreaming = true
        } catch (e: Exception) {
            onError?.invoke(e.message ?: "start failed")
            stop()
        }
    }

    fun stop() {
        isStreaming = false
        rtmpPusher?.stop()
        wsDiscovery?.stop()
        onvifServer?.stop()
        cameraManager?.unbind()
        localRecorder?.stop()
        audioRecorder?.stop()
        audioEncoder?.stop()
        rtmpEncoder?.stop()
        subEncoder?.stop()
        encoder?.stop()
        rtspServer?.stop()
        subRtspServer?.stop()
        rtmpPusher = null
        wsDiscovery = null
        onvifServer = null
        cameraManager = null
        audioRecorder = null
        audioEncoder = null
        rtmpEncoder = null
        subEncoder = null
        encoder = null
        rtspServer = null
        subRtspServer = null
        localRecorder = null
    }

    fun getRtspUrl(host: String): String {
        val port = ConfigStore.rtspPort(context)
        val u = ConfigStore.username(context)
        val p = ConfigStore.password(context)
        return "rtsp://$u:$p@$host:$port/live"
    }

    fun clientCount(): Int = (rtspServer?.clientCount() ?: 0) + (subRtspServer?.clientCount() ?: 0)

    /** 子码流本次是否实际启动成功（编码器 + RTSP 服务端均可用）。 */
    val subStreamActive: Boolean get() = subRtspServer != null

    /** 本地录像本次是否实际启动。 */
    val recordingActive: Boolean get() = localRecorder?.isActive == true

    fun getSubRtspUrl(host: String): String {
        val port = ConfigStore.subRtspPort(context)
        val u = ConfigStore.username(context)
        val p = ConfigStore.password(context)
        return "rtsp://$u:$p@$host:$port/live_sub"
    }

    fun lastVideoFrameTime(): Long =
        maxOf(encoder?.lastFrameTime ?: 0L, rtmpEncoder?.lastFrameTime ?: 0L)

    fun switchCamera() {
        cameraManager?.switchCamera()
    }

    fun switchCameraTo(facing: Int) {
        cameraManager?.switchToFacing(facing)
    }

    fun refreshCamera() {
        cameraManager?.refresh()
    }

    companion object {
        private const val TAG = "StreamingController"
        private const val AUDIO_SAMPLE_RATE = 16_000
        private const val AUDIO_CHANNELS = 1
        private const val AUDIO_BITRATE = 64_000
    }
}
