package top.ispace.wiseeye.stream

import android.content.Context
import android.util.Log
import android.view.Surface
import androidx.lifecycle.LifecycleOwner
import top.ispace.wiseeye.data.ConfigStore
import top.ispace.wiseeye.onvif.OnvifServer
import top.ispace.wiseeye.onvif.WsDiscoveryServer
import top.ispace.wiseeye.rtmp.RtmpPusher
import top.ispace.wiseeye.rtsp.RtspServer
import top.ispace.wiseeye.util.NetworkUtil

/**
 * 流控制中心：编排「相机采集 → 硬编 → RTSP 服务端」全链路。
 */
class StreamingController(private val context: Context) {

    private var encoder: VideoEncoder? = null
    private var audioEncoder: AudioEncoder? = null
    private var audioRecorder: AudioRecorder? = null
    private var rtspServer: RtspServer? = null
    private var cameraManager: CameraManager? = null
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
        if (!useRtsp && !useRtmp) {
            onError?.invoke("未配置推流地址，请先在设置中选择推流方式")
            return
        }
        // 竖屏时交换宽高
        val encW = if (rotation == 90) height else width
        val encH = if (rotation == 90) width else height
        try {
            val mux = StreamSinkMultiplexer()
            if (useRtsp) {
                val server = RtspServer(port, username, password)
                server.start()
                rtspServer = server // 立即赋值，异常时 stop() 能正确关闭
                mux.addVideo(server)
                mux.addAudio(server)
            }

            if (useRtmp) {
                val pusher = RtmpPusher()
                pusher.onError = { msg -> Log.e(TAG, "RTMP: $msg") }
                mux.addVideo(pusher)
                mux.addAudio(pusher)
                // start() 只解析 URL 并在独立线程连接，绝不在主线程做 Socket I/O。
                if (pusher.start(rtmpUrl)) {
                    rtmpPusher = pusher
                } else {
                    Log.e(TAG, "invalid RTMP URL (bad format)")
                }
            }

            val enc = VideoEncoder()
            enc.onError = { msg -> onError?.invoke(msg) }
            val surface = enc.start(encW, encH, fps, bitrate, mux)
            encoder = enc

            val audioEnc = AudioEncoder()
            audioEnc.start(16000, 1, 64_000, mux)
            audioEncoder = audioEnc
            val recorder = AudioRecorder()
            recorder.start(audioEnc)
            audioRecorder = recorder

            var onvif: OnvifServer? = null
            if (useRtsp) {
                val server = OnvifServer(
                    rtspPort = port, width = encW, height = encH, fps = fps,
                    username = username, password = password, context = context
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
            cam.bind(surface, lifecycleOwner, rotation = rotation, width = width, height = height)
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
        audioRecorder?.stop()
        audioEncoder?.stop()
        encoder?.stop()
        rtspServer?.stop()
        rtmpPusher = null
        wsDiscovery = null
        onvifServer = null
        cameraManager = null
        audioRecorder = null
        audioEncoder = null
        encoder = null
        rtspServer = null
    }

    fun getRtspUrl(host: String): String {
        val port = ConfigStore.rtspPort(context)
        val u = ConfigStore.username(context)
        val p = ConfigStore.password(context)
        return "rtsp://$u:$p@$host:$port/live"
    }

    fun clientCount(): Int = rtspServer?.clientCount() ?: 0

    fun lastVideoFrameTime(): Long = encoder?.lastFrameTime ?: 0L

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
    }
}
