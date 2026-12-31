package top.ispace.wiseeye

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.ClipboardManager
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.LinearLayout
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
import top.ispace.wiseeye.keepalive.WiseEyeDeviceAdmin
import top.ispace.wiseeye.stream.CameraManager
import top.ispace.wiseeye.stream.PreviewViewProvider
import top.ispace.wiseeye.stream.StreamService
import top.ispace.wiseeye.util.NetworkUtil
import top.ispace.wiseeye.util.UiUtil

@OptIn(markerClass = [ExperimentalLensFacing::class])
class MainActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var tvStatus: TextView
    private lateinit var tvPlaceholder: TextView
    private lateinit var tvUrl: TextView
    private lateinit var tvRtmpUrl: TextView
    private lateinit var tvSubUrl: TextView
    private lateinit var rowRtspUrl: LinearLayout
    private lateinit var rowRtmpUrl: LinearLayout
    private lateinit var rowSubRtspUrl: LinearLayout
    private lateinit var tvCopy: TextView
    private lateinit var btnToggle: ImageButton
    private lateinit var btnSettings: ImageButton
    private lateinit var btnAbout: ImageButton
    private lateinit var btnSwitchCamera: ImageButton
    private lateinit var btnRotate: ImageButton
    private lateinit var btnScreenOff: ImageButton

    private var streaming = false
    private var pendingAutoStart = false
    private var copyText = ""
    private var privacyDialog: AlertDialog? = null
    private val handler = Handler(Looper.getMainLooper())
    /** 推流启动后服务是异步的，定期刷新以显示实际可用的子码流地址（启动失败则不显示）。 */
    private val uiRefresh = object : Runnable {
        override fun run() {
            updateUi()
            if (streaming) handler.postDelayed(this, 2_000L)
        }
    }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
            val cam = grants[Manifest.permission.CAMERA] == true
            val mic = grants[Manifest.permission.RECORD_AUDIO] == true
            if (cam && mic) startStreaming() else tvStatus.text = "需要相机和麦克风权限"
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingAutoStart = intent.getBooleanExtra(EXTRA_AUTO_START, false)
        UiUtil.enableImmersive(this)
        UiUtil.applyOrientation(this)
        setContentView(R.layout.activity_main)
        UiUtil.applyContentInsets(findViewById(R.id.root))

        previewView = findViewById(R.id.previewView)
        tvStatus = findViewById(R.id.tvStatus)
        tvPlaceholder = findViewById(R.id.tvPlaceholder)
        tvUrl = findViewById(R.id.tvUrl)
        tvRtmpUrl = findViewById(R.id.tvRtmpUrl)
        tvSubUrl = findViewById(R.id.tvSubUrl)
        rowRtspUrl = findViewById(R.id.rowRtspUrl)
        rowRtmpUrl = findViewById(R.id.rowRtmpUrl)
        rowSubRtspUrl = findViewById(R.id.rowSubRtspUrl)
        tvCopy = findViewById(R.id.tvCopy)
        btnToggle = findViewById(R.id.btnToggle)
        btnSettings = findViewById(R.id.btnSettings)
        btnAbout = findViewById(R.id.btnAbout)
        btnScreenOff = findViewById(R.id.btnScreenOff)
        btnSwitchCamera = findViewById(R.id.btnSwitchCamera)
        btnRotate = findViewById(R.id.btnRotate)

        // 将 PreviewView 的 SurfaceProvider 交给服务端 CameraManager，用于本地预览
        PreviewViewProvider.surfaceProvider = previewView.surfaceProvider

        btnToggle.setOnClickListener {
            if (streaming) stopStreaming() else requestPermissionAndStart()
        }
        btnSettings.setOnClickListener { UiUtil.openSettings(this) }
        btnAbout.setOnClickListener { UiUtil.openAbout(this) }
        btnScreenOff.setOnClickListener { lockScreenForStreaming() }
        rowRtspUrl.setOnClickListener { copyUrl() }
        rowRtmpUrl.setOnClickListener { copyUrl() }
        rowSubRtspUrl.setOnClickListener { copyUrl() }
        tvUrl.setOnClickListener { copyUrl() }
        tvRtmpUrl.setOnClickListener { copyUrl() }
        tvSubUrl.setOnClickListener { copyUrl() }
        tvCopy.setOnClickListener { copyUrl() }

        btnSwitchCamera.setOnClickListener { pickOrSwitchCamera() }

        btnRotate.setOnClickListener {
            val cur = ConfigStore.rotation(this)
            val newRot = if (cur == 90) 0 else 90
            ConfigStore.setRotation(this, newRot)
            UiUtil.applyOrientation(this)
            if (streaming) {
                startService(Intent(this, StreamService::class.java).apply { action = StreamService.ACTION_RESTART })
            }
            Toast.makeText(this, if (newRot == 90) "已切换为竖屏输出" else "已切换为横屏输出", Toast.LENGTH_SHORT).show()
        }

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
        PreviewViewProvider.surfaceProvider = previewView.surfaceProvider
        if (streaming) {
            // 重新绑定相机，恢复本地预览
            startService(Intent(this, StreamService::class.java).apply { action = StreamService.ACTION_REFRESH_PREVIEW })
        }
        updateUi()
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
        // 熄屏/后台时移除显示预览，仅保留编码器推流，避免相机帧率下降
        PreviewViewProvider.surfaceProvider = null
        if (streaming) {
            startService(Intent(this, StreamService::class.java).apply { action = StreamService.ACTION_REFRESH_PREVIEW })
        }
    }

    override fun onDestroy() {
        PreviewViewProvider.surfaceProvider = null
        handler.removeCallbacks(uiRefresh)
        handler.removeCallbacksAndMessages(null)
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

    /** 推流时通过设备管理员权限一键熄屏；前台服务/三锁/看门狗不受影响。 */
    private fun lockScreenForStreaming() {
        if (!streaming) {
            Toast.makeText(this, "请先开始推流，再使用熄屏推流", Toast.LENGTH_SHORT).show()
            return
        }
        val admin = ComponentName(this, WiseEyeDeviceAdmin::class.java)
        val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        if (!dpm.isAdminActive(admin)) {
            Toast.makeText(this, "首次使用请在系统页面启用「设备管理员」权限（仅用于熄屏）", Toast.LENGTH_LONG).show()
            try {
                startActivity(Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
                    putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, admin)
                    putExtra(
                        DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                        "慧眼仅用此权限在推流时一键熄屏；熄屏后前台推流服务会继续运行。可随时在系统设置中撤销。"
                    )
                })
            } catch (e: Exception) {
                Toast.makeText(this, "无法打开设备管理员页面：${e.message}", Toast.LENGTH_LONG).show()
            }
            return
        }
        try {
            // FLAG_KEEP_SCREEN_ON 会让 lockNow() 之后屏幕立刻又亮回来，锁屏前必须先清掉。
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            dpm.lockNow()
        } catch (e: Exception) {
            updateUi()
            Toast.makeText(this, "熄屏失败：${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun copyUrl() {
        if (copyText.isEmpty()) return
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("WiseEye 推流地址", copyText))
        Toast.makeText(this, "推流地址已复制", Toast.LENGTH_SHORT).show()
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

    private fun updateUi() {
        val portrait = ConfigStore.rotation(this) == 90
        btnRotate.contentDescription = if (portrait) "转为横屏" else "转为竖屏"
        val mode = ConfigStore.pushMode(this)
        val showRtsp = ConfigStore.usesRtsp(mode)
        val rtmpUrl = ConfigStore.rtmpUrl(this)
        val showRtmp = ConfigStore.usesRtmp(mode) && rtmpUrl.isNotBlank()
        if (streaming) {
            val ip = NetworkUtil.getLocalIpv4Address(this) ?: "0.0.0.0"
            val port = ConfigStore.rtspPort(this)
            val u = ConfigStore.username(this)
            val p = ConfigStore.password(this)
            val rtsp = "rtsp://$u:$p@$ip:$port/live"
            // 只有本次会话实际启动成功（编码器 + 第二 RTSP 服务）才显示子码流地址。
            val subRtsp = if (showRtsp && StreamService.subStreamActive) {
                "rtsp://$u:$p@$ip:${ConfigStore.subRtspPort(this)}/live_sub"
            } else {
                null
            }
            val copies = mutableListOf<String>()
            if (showRtsp) copies.add(rtsp)
            if (subRtsp != null) copies.add(subRtsp)
            if (showRtmp) copies.add(rtmpUrl)
            tvStatus.text = "● 推流中"
            tvStatus.setTextColor(ContextCompat.getColor(this, R.color.ios_green))
            if (showRtsp) tvUrl.text = rtsp
            if (subRtsp != null) tvSubUrl.text = subRtsp
            if (showRtmp) tvRtmpUrl.text = rtmpUrl
            rowRtspUrl.visibility = if (showRtsp) View.VISIBLE else View.GONE
            rowSubRtspUrl.visibility = if (subRtsp != null) View.VISIBLE else View.GONE
            rowRtmpUrl.visibility = if (showRtmp) View.VISIBLE else View.GONE
            if (!showRtsp && !showRtmp) {
                tvPlaceholder.text = "推流地址配置不完整"
                tvPlaceholder.visibility = View.VISIBLE
            } else {
                tvPlaceholder.visibility = View.GONE
            }
            copyText = copies.joinToString("\n")
            btnToggle.setImageResource(R.drawable.ic_stop)
            btnToggle.contentDescription = "停止推流"
            btnToggle.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.ios_red))
            tvCopy.alpha = 1f
        } else {
            tvStatus.text = "● 已停止"
            tvStatus.setTextColor(ContextCompat.getColor(this, R.color.ios_white))
            val what = when {
                showRtsp && showRtmp -> "RTSP / RTMP"
                showRtmp -> "RTMP"
                else -> "RTSP"
            }
            tvPlaceholder.text = "$what 地址将在开始推流后显示"
            tvPlaceholder.visibility = View.VISIBLE
            rowRtspUrl.visibility = View.GONE
            rowSubRtspUrl.visibility = View.GONE
            rowRtmpUrl.visibility = View.GONE
            copyText = ""
            btnToggle.setImageResource(R.drawable.ic_play)
            btnToggle.contentDescription = "开始推流"
            btnToggle.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.ios_blue))
            tvCopy.alpha = 0.35f
        }
        btnScreenOff.alpha = if (streaming) 1f else 0.4f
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
