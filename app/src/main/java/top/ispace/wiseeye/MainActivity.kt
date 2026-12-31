package top.ispace.wiseeye

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalLensFacing
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import top.ispace.wiseeye.data.ConfigStore
import top.ispace.wiseeye.keepalive.ScreenOffHelper
import top.ispace.wiseeye.stream.CameraManager
import top.ispace.wiseeye.stream.PreviewViewProvider
import top.ispace.wiseeye.stream.StreamService
import top.ispace.wiseeye.util.NetworkUtil
import top.ispace.wiseeye.util.UiUtil
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(markerClass = [ExperimentalLensFacing::class])
class MainActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var infoPanel: View
    private lateinit var tvStatus: TextView
    private lateinit var tvFormat: TextView
    private lateinit var tvStreamInfo: TextView
    private lateinit var tvAddressPreview: TextView
    private lateinit var tvRecording: TextView
    private lateinit var ivRecordingOff: ImageView
    private lateinit var tvClockTime: TextView
    private lateinit var tvClockDate: TextView
    private lateinit var btnToggle: ImageButton
    private lateinit var tvToggleLabel: TextView
    private lateinit var btnSettings: ImageButton
    private lateinit var btnScreenOff: ImageButton
    private lateinit var btnSwitchCamera: ImageButton
    private lateinit var btnRotate: ImageButton
    private lateinit var tvSwitchCameraLabel: TextView

    private var streaming = false
    private var pendingAutoStart = false
    private var appliedRotation = 0
    private var privacyDialog: AlertDialog? = null
    private var recordingPulse: ObjectAnimator? = null

    /** 最近一次刷新的可用连接地址；连接信息弹窗与“复制全部”共用。 */
    private var currentMainUrl = ""
    private var currentSubUrl = ""
    private var currentRtmpUrl = ""

    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    private val dateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
    private val handler = Handler(Looper.getMainLooper())

    /** 服务异步启动/停止，定时刷新才能拿到真实的子码流与录像状态。 */
    private val uiRefresh = object : Runnable {
        override fun run() {
            updateUi()
            if (streaming) handler.postDelayed(this, 2_000L)
        }
    }

    private val clockTick = object : Runnable {
        override fun run() {
            updateClock()
            handler.postDelayed(this, 1_000L)
        }
    }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
            val cam = grants[Manifest.permission.CAMERA] == true
            val mic = grants[Manifest.permission.RECORD_AUDIO] == true
            if (cam && mic) {
                startStreaming()
            } else {
                Toast.makeText(this, "需要相机和麦克风权限", Toast.LENGTH_LONG).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingAutoStart = intent.getBooleanExtra(EXTRA_AUTO_START, false)
        UiUtil.enableImmersive(this)
        UiUtil.applyOrientation(this)
        appliedRotation = ConfigStore.rotation(this)
        setContentView(R.layout.activity_main)
        UiUtil.applyContentInsets(findViewById(R.id.root))

        previewView = findViewById(R.id.previewView)
        infoPanel = findViewById(R.id.infoPanel)
        tvStatus = findViewById(R.id.tvStatus)
        tvFormat = findViewById(R.id.tvFormat)
        tvStreamInfo = findViewById(R.id.tvStreamInfo)
        tvAddressPreview = findViewById(R.id.tvAddressPreview)
        tvRecording = findViewById(R.id.tvRecording)
        ivRecordingOff = findViewById(R.id.ivRecordingOff)
        tvClockTime = findViewById(R.id.tvClockTime)
        tvClockDate = findViewById(R.id.tvClockDate)
        btnToggle = findViewById(R.id.btnToggle)
        tvToggleLabel = findViewById(R.id.tvToggleLabel)
        btnSettings = findViewById(R.id.btnSettings)
        btnScreenOff = findViewById(R.id.btnScreenOff)
        btnSwitchCamera = findViewById(R.id.btnSwitchCamera)
        btnRotate = findViewById(R.id.btnRotate)
        tvSwitchCameraLabel = findViewById(R.id.tvSwitchCameraLabel)

        // 将 PreviewView 的 SurfaceProvider 交给服务端 CameraManager，用于本地预览
        PreviewViewProvider.surfaceProvider = previewView.surfaceProvider

        infoPanel.setOnClickListener { showConnectionDialog() }
        btnToggle.setOnClickListener {
            if (streaming) stopStreaming() else requestPermissionAndStart()
        }
        btnSettings.setOnClickListener { UiUtil.openSettings(this) }
        btnScreenOff.setOnClickListener { ScreenOffHelper.lockIfStreaming(this) }
        btnSwitchCamera.setOnClickListener { pickOrSwitchCamera() }
        btnRotate.setOnClickListener { rotateOutput() }

        updateClock()
        updateUi()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // 横/竖屏各有适配布局，旋转输出方向后重建界面以载入对应资源。
        recreate()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_AUTO_START, false)) {
            pendingAutoStart = true
            // 放回主线程队列，避免与即将发生的 onResume（会把 streaming 重新同步为 service 状态）抢时序。
            handler.post {
                if (pendingAutoStart) {
                    if (!ensurePrivacyAccepted()) return@post
                    pendingAutoStart = false
                    if (!StreamService.isRunning) requestPermissionAndStart()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        streaming = StreamService.isRunning
        if (!ensurePrivacyAccepted()) {
            updateUi()
            return
        }
        val rotation = ConfigStore.rotation(this)
        if (rotation != appliedRotation) {
            // 在设置页修改了输出方向：切到对应布局，并让正在运行的推流立即按新方向重启。
            appliedRotation = rotation
            UiUtil.applyOrientation(this)
            if (streaming) {
                startService(Intent(this, StreamService::class.java).apply { action = StreamService.ACTION_RESTART })
            }
        }
        PreviewViewProvider.surfaceProvider = previewView.surfaceProvider
        if (streaming) {
            // 重新绑定相机，恢复本地预览
            startService(Intent(this, StreamService::class.java).apply { action = StreamService.ACTION_REFRESH_PREVIEW })
        }
        updateClock()
        updateUi()
        handler.removeCallbacks(clockTick)
        handler.post(clockTick)
        handler.removeCallbacks(uiRefresh)
        if (streaming) handler.postDelayed(uiRefresh, 1_000L)
        if (pendingAutoStart) {
            pendingAutoStart = false
            if (!streaming) requestPermissionAndStart()
        }
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(uiRefresh)
        handler.removeCallbacks(clockTick)
        stopRecordingPulse()
        // 熄屏/后台时移除显示预览，仅保留编码器推流，避免相机帧率下降
        PreviewViewProvider.surfaceProvider = null
        if (streaming) {
            startService(Intent(this, StreamService::class.java).apply { action = StreamService.ACTION_REFRESH_PREVIEW })
        }
    }

    override fun onDestroy() {
        PreviewViewProvider.surfaceProvider = null
        handler.removeCallbacks(uiRefresh)
        handler.removeCallbacks(clockTick)
        handler.removeCallbacksAndMessages(null)
        stopRecordingPulse()
        super.onDestroy()
    }

    /** 未同意隐私政策时展示不可取消的同意弹窗，并阻止权限申请/开播/自动恢复。 */
    private fun ensurePrivacyAccepted(): Boolean {
        if (ConfigStore.isPrivacyAccepted(this)) return true
        showPrivacyConsentDialog()
        return false
    }

    private fun showPrivacyConsentDialog() {
        if (isFinishing || isDestroyed) return
        if (privacyDialog?.isShowing == true) return
        privacyDialog = AlertDialog.Builder(this)
            .setTitle("欢迎使用慧眼 WiseEye")
            .setMessage(
                "我们重视你的隐私。请先阅读《隐私政策》和《第三方 SDK 清单》。\n\n" +
                    "本版本仅在本地处理相机与麦克风画面，未接入广告、统计或推送类第三方 SDK。" +
                    "相机、麦克风权限会在你点击“开始推流”时申请。\n\n" +
                    "点击“同意并继续”即表示你已阅读并同意上述条款。"
            )
            .setCancelable(false)
            .setPositiveButton("同意并继续") { _, _ ->
                ConfigStore.acceptPrivacyPolicy(this)
                if (StreamService.isRunning) {
                    startService(Intent(this, StreamService::class.java).apply {
                        action = StreamService.ACTION_REFRESH_PREVIEW
                    })
                }
                if (pendingAutoStart && !StreamService.isRunning) {
                    pendingAutoStart = false
                    requestPermissionAndStart()
                }
            }
            .setNegativeButton("不同意并退出") { _, _ ->
                finishAndRemoveTask()
            }
            .setNeutralButton("隐私政策") { _, _ ->
                PrivacyActivity.open(this, PrivacyActivity.PAGE_PRIVACY)
            }
            .setOnDismissListener { privacyDialog = null }
            .show()
    }

    private fun requestPermissionAndStart() {
        if (!ensurePrivacyAccepted()) return
        val need = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.CAMERA)
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (need.isEmpty()) startStreaming() else permissionLauncher.launch(need.toTypedArray())
    }

    private fun startStreaming() {
        val intent = Intent(this, StreamService::class.java).apply { action = StreamService.ACTION_START }
        ContextCompat.startForegroundService(this, intent)
        streaming = true
        updateUi()
        handler.removeCallbacks(uiRefresh)
        handler.postDelayed(uiRefresh, 1_000L)
    }

    private fun stopStreaming() {
        val intent = Intent(this, StreamService::class.java).apply { action = StreamService.ACTION_STOP }
        startService(intent)
        streaming = false
        handler.removeCallbacks(uiRefresh)
        updateUi()
    }

    /** 首页旋转按钮：与切换镜头同级；立即切换输出方向，推流中则按新方向重启。 */
    private fun rotateOutput() {
        val newRotation = if (ConfigStore.rotation(this) == 90) 0 else 90
        ConfigStore.setRotation(this, newRotation)
        appliedRotation = newRotation
        UiUtil.applyOrientation(this)
        if (streaming) {
            startService(Intent(this, StreamService::class.java).apply { action = StreamService.ACTION_RESTART })
        }
        Toast.makeText(
            this,
            if (newRotation == 90) "已切换为竖屏输出" else "已切换为横屏输出",
            Toast.LENGTH_SHORT
        ).show()
    }

    /** 状态/格式/分辨率信息卡：点击弹窗显示主码流、子码流与 RTMP 地址。 */
    private fun showConnectionDialog() {
        val view = layoutInflater.inflate(R.layout.dialog_connection_info, null)
        val main = currentMainUrl
        val sub = currentSubUrl
        val rtmp = currentRtmpUrl

        val sectionMain = view.findViewById<View>(R.id.sectionMain)
        val sectionSub = view.findViewById<View>(R.id.sectionSub)
        val sectionRtmp = view.findViewById<View>(R.id.sectionRtmp)
        val empty = view.findViewById<View>(R.id.tvDialogEmpty)

        sectionMain.visibility = if (main.isEmpty()) View.GONE else View.VISIBLE
        sectionSub.visibility = if (sub.isEmpty()) View.GONE else View.VISIBLE
        sectionRtmp.visibility = if (rtmp.isEmpty()) View.GONE else View.VISIBLE
        if (main.isNotEmpty()) {
            view.findViewById<TextView>(R.id.tvDialogMainUrl).text = main
            view.findViewById<View>(R.id.tvCopyMain).setOnClickListener { copyToClipboard(main, "主码流地址") }
        }
        if (sub.isNotEmpty()) {
            view.findViewById<TextView>(R.id.tvDialogSubUrl).text = sub
            view.findViewById<View>(R.id.tvCopySub).setOnClickListener { copyToClipboard(sub, "子码流地址") }
        }
        if (rtmp.isNotEmpty()) {
            view.findViewById<TextView>(R.id.tvDialogRtmpUrl).text = rtmp
            view.findViewById<View>(R.id.tvCopyRtmp).setOnClickListener { copyToClipboard(rtmp, "RTMP 地址") }
        }
        val all = listOf(main, sub, rtmp).filter { it.isNotEmpty() }
        empty.visibility = if (all.isEmpty()) View.VISIBLE else View.GONE

        val builder = AlertDialog.Builder(this)
            .setTitle("连接信息")
            .setView(view)
            .setNegativeButton("关闭", null)
        if (all.isNotEmpty()) {
            builder.setPositiveButton("复制全部") { _, _ ->
                copyToClipboard(all.joinToString("\n"), "全部连接地址")
            }
        }
        builder.show()
    }

    private fun copyToClipboard(text: String, label: String) {
        if (text.isEmpty()) return
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(this, "${label}已复制", Toast.LENGTH_SHORT).show()
    }

    /** 只有两种摄像头时直接切换；超过两种（例如带 USB 外置）时弹出选择列表。 */
    private fun pickOrSwitchCamera() {
        if (!streaming) {
            Toast.makeText(this, "请先开始推流", Toast.LENGTH_SHORT).show()
            return
        }
        val facings = StreamService.cameraFacings
        if (CameraManager.shouldShowCameraPicker(facings)) {
            val labels = facings.map { cameraLabel(it) }.toTypedArray()
            val current = facings.indexOf(StreamService.currentCameraFacing)
            AlertDialog.Builder(this)
                .setTitle("选择摄像头")
                .setSingleChoiceItems(labels, current) { dialog, which ->
                    startService(Intent(this, StreamService::class.java).apply {
                        action = StreamService.ACTION_SWITCH_CAMERA
                        putExtra(StreamService.EXTRA_CAMERA_FACING, facings[which])
                    })
                    Toast.makeText(this, "已切换至${labels[which]}", Toast.LENGTH_SHORT).show()
                    dialog.dismiss()
                }
                .setNegativeButton("取消", null)
                .show()
        } else if (facings.size == 1) {
            Toast.makeText(this, "只有一个摄像头", Toast.LENGTH_SHORT).show()
        } else {
            startService(Intent(this, StreamService::class.java).apply { action = StreamService.ACTION_SWITCH_CAMERA })
            Toast.makeText(this, "已切换摄像头", Toast.LENGTH_SHORT).show()
        }
    }

    private fun cameraLabel(facing: Int): String = when (facing) {
        CameraSelector.LENS_FACING_BACK -> "后置摄像头"
        CameraSelector.LENS_FACING_FRONT -> "前置摄像头"
        CameraSelector.LENS_FACING_EXTERNAL -> "USB 外置摄像头"
        else -> "摄像头"
    }

    private fun updateClock() {
        val now = Date()
        tvClockTime.text = timeFormat.format(now)
        tvClockDate.text = dateFormat.format(now)
    }

    private fun stopRecordingPulse() {
        recordingPulse?.cancel()
        recordingPulse = null
        tvRecording.alpha = 1f
    }

    /** 录制中：闪烁的红色 REC；未录制：带斜线的 REC。 */
    private fun updateRecordingBadge(active: Boolean) {
        if (active) {
            tvRecording.visibility = View.VISIBLE
            ivRecordingOff.visibility = View.GONE
            tvRecording.text = "● REC"
            tvRecording.contentDescription = "正在录像"
            tvRecording.setTextColor(ContextCompat.getColor(this, R.color.ios_white))
            tvRecording.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.ios_red))
            if (recordingPulse == null) {
                recordingPulse = ObjectAnimator.ofFloat(tvRecording, View.ALPHA, 1f, 0.35f).apply {
                    duration = 650L
                    repeatMode = ValueAnimator.REVERSE
                    repeatCount = ValueAnimator.INFINITE
                    start()
                }
            }
        } else {
            stopRecordingPulse()
            tvRecording.visibility = View.GONE
            ivRecordingOff.visibility = View.VISIBLE
        }
    }

    private fun updateUi() {
        val mode = ConfigStore.pushMode(this)
        val showRtsp = ConfigStore.usesRtsp(mode)
        val rtmpUrl = ConfigStore.rtmpUrl(this)
        val showRtmp = ConfigStore.usesRtmp(mode) && rtmpUrl.isNotBlank()

        val ip = if (streaming) NetworkUtil.getLocalIpv4Address(this) ?: "0.0.0.0" else ""
        val u = ConfigStore.username(this)
        val p = ConfigStore.password(this)
        currentMainUrl = if (streaming && showRtsp) "rtsp://$u:$p@$ip:${ConfigStore.rtspPort(this)}/live" else ""
        // 只有本次会话实际启动成功（编码器 + 第二 RTSP 服务）才提供子码流地址。
        currentSubUrl = if (streaming && showRtsp && StreamService.subStreamActive) {
            "rtsp://$u:$p@$ip:${ConfigStore.subRtspPort(this)}/live_sub"
        } else {
            ""
        }
        currentRtmpUrl = if (streaming && showRtmp) rtmpUrl else ""

        tvStatus.text = if (streaming) "● 推流中" else "● 已停止"
        tvStatus.setTextColor(ContextCompat.getColor(this, if (streaming) R.color.ios_green else R.color.ios_white))

        val (modeText, modeColor) = when {
            showRtsp && showRtmp -> "RTSP + RTMP" to R.color.monitor_mode_both
            showRtmp -> "RTMP" to R.color.badge_rtmp
            showRtsp -> "RTSP" to R.color.ios_blue
            else -> "未配置" to R.color.monitor_tag_idle
        }
        tvFormat.text = modeText
        tvFormat.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, modeColor))

        val rotation = ConfigStore.rotation(this)
        val rawW = ConfigStore.width(this)
        val rawH = ConfigStore.height(this)
        val displayW = if (rotation == 90) rawH else rawW
        val displayH = if (rotation == 90) rawW else rawH
        tvStreamInfo.text = "主码流 ${displayW}×${displayH} · ${ConfigStore.fps(this)}fps"

        val firstUrl = listOf(currentMainUrl, currentSubUrl, currentRtmpUrl).firstOrNull { it.isNotEmpty() }
        tvAddressPreview.text = firstUrl ?: if (streaming) "暂无可用地址" else "开始推流后显示地址"
        tvAddressPreview.setTextColor(
            ContextCompat.getColor(this, if (firstUrl != null) R.color.ios_white else R.color.monitor_text_secondary)
        )

        // 停止推流后服务会异步销毁，界面应立即回到“带斜线的 REC”，不再等待服务回调。
        updateRecordingBadge(streaming && StreamService.recordingActive)

        if (streaming) {
            btnToggle.setImageResource(R.drawable.ic_stop)
            btnToggle.contentDescription = "停止推流"
            tvToggleLabel.text = "停止推流"
            btnToggle.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.ios_red))
        } else {
            btnToggle.setImageResource(R.drawable.ic_play)
            btnToggle.contentDescription = "开始推流"
            tvToggleLabel.text = "开始推流"
            btnToggle.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.ios_blue))
        }
        val cameraAlpha = if (streaming) 1f else 0.45f
        btnSwitchCamera.alpha = cameraAlpha
        tvSwitchCameraLabel.alpha = cameraAlpha
        btnScreenOff.alpha = if (streaming) 1f else 0.35f
        btnRotate.contentDescription =
            if (rotation == 90) "切换为横屏输出" else "切换为竖屏输出"

        if (streaming && ConfigStore.keepScreenOn(this)) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    companion object {
        const val EXTRA_AUTO_START = "top.ispace.wiseeye.extra.AUTO_START"
    }
}
