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
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import top.ispace.wiseeye.data.ConfigStore
import top.ispace.wiseeye.keepalive.WiseEyeDeviceAdmin
import top.ispace.wiseeye.stream.PreviewViewProvider
import top.ispace.wiseeye.stream.StreamService
import top.ispace.wiseeye.util.NetworkUtil
import top.ispace.wiseeye.util.UiUtil

class MainActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var tvStatus: TextView
    private lateinit var tvUrl: TextView
    private lateinit var tvRtmpUrl: TextView
    private lateinit var tvCopy: TextView
    private lateinit var btnToggle: MaterialButton
    private lateinit var btnSettings: ImageButton
    private lateinit var btnAbout: ImageButton
    private lateinit var btnSwitchCamera: MaterialButton
    private lateinit var btnRotate: MaterialButton
    private lateinit var btnScreenOff: ImageButton

    private var streaming = false
    private var pendingAutoStart = false
    private var copyText = ""
    private val handler = Handler(Looper.getMainLooper())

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
        tvUrl = findViewById(R.id.tvUrl)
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
        tvRtmpUrl = findViewById(R.id.tvRtmpUrl)
        tvUrl.setOnClickListener { copyUrl() }
        tvRtmpUrl.setOnClickListener { copyUrl() }
        tvCopy.setOnClickListener { copyUrl() }

        btnSwitchCamera.setOnClickListener {
            if (streaming) {
                startService(Intent(this, StreamService::class.java).apply { action = StreamService.ACTION_SWITCH_CAMERA })
                Toast.makeText(this, "已切换摄像头", Toast.LENGTH_SHORT).show()
            }
        }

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
                    pendingAutoStart = false
                    if (!StreamService.isRunning) requestPermissionAndStart()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        streaming = StreamService.isRunning
        PreviewViewProvider.surfaceProvider = previewView.surfaceProvider
        if (streaming) {
            // 重新绑定相机，恢复本地预览
            startService(Intent(this, StreamService::class.java).apply { action = StreamService.ACTION_REFRESH_PREVIEW })
        }
        updateUi()
        if (pendingAutoStart) {
            pendingAutoStart = false
            if (!streaming) requestPermissionAndStart()
        }
    }

    override fun onPause() {
        super.onPause()
        // 熄屏/后台时移除显示预览，仅保留编码器推流，避免相机帧率下降
        PreviewViewProvider.surfaceProvider = null
        if (streaming) {
            startService(Intent(this, StreamService::class.java).apply { action = StreamService.ACTION_REFRESH_PREVIEW })
        }
    }

    override fun onDestroy() {
        PreviewViewProvider.surfaceProvider = null
        super.onDestroy()
    }

    private fun requestPermissionAndStart() {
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
    }

    private fun stopStreaming() {
        val intent = Intent(this, StreamService::class.java).apply { action = StreamService.ACTION_STOP }
        startService(intent)
        streaming = false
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

    private fun updateUi() {
        val portrait = ConfigStore.rotation(this) == 90
        btnRotate.text = if (portrait) "转为横屏" else "转为竖屏"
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
            val copies = mutableListOf<String>()
            if (showRtsp) copies.add(rtsp)
            if (showRtmp) copies.add(rtmpUrl)
            tvStatus.text = "● 推流中"
            tvStatus.setTextColor(ContextCompat.getColor(this, R.color.ios_green))
            tvUrl.text = when {
                showRtsp -> "RTSP  $rtsp"
                showRtmp -> "RTMP  $rtmpUrl"
                else -> "推流地址配置不完整"
            }
            if (showRtsp && showRtmp) {
                tvRtmpUrl.text = "RTMP  $rtmpUrl"
                tvRtmpUrl.visibility = View.VISIBLE
            } else {
                tvRtmpUrl.visibility = View.GONE
            }
            copyText = copies.joinToString("\n")
            btnToggle.text = "停止推流"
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
            tvUrl.text = "$what 地址将在开始推流后显示"
            tvRtmpUrl.visibility = View.GONE
            copyText = ""
            btnToggle.text = "开始推流"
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
