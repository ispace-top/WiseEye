package top.ispace.wiseeye

import android.Manifest
import android.content.ClipData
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
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import top.ispace.wiseeye.data.ConfigStore
import top.ispace.wiseeye.stream.PreviewViewProvider
import top.ispace.wiseeye.stream.StreamService
import top.ispace.wiseeye.util.NetworkUtil
import top.ispace.wiseeye.util.UiUtil

class MainActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var topBar: View
    private lateinit var bottomPanel: View
    private lateinit var tvStatus: TextView
    private lateinit var tvUrl: TextView
    private lateinit var tvCopy: TextView
    private lateinit var btnToggle: MaterialButton
    private lateinit var btnSettings: ImageButton
    private lateinit var btnAbout: ImageButton
    private lateinit var btnSwitchCamera: MaterialButton
    private lateinit var btnRotate: MaterialButton

    private var streaming = false
    private var pendingAutoStart = false
    private var controlsHidden = false
    private var hideHintShown = false
    private val handler = Handler(Looper.getMainLooper())

    private val hideControlsRunnable = Runnable { hideControlsNow() }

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
        topBar = findViewById(R.id.topBar)
        bottomPanel = findViewById(R.id.bottomPanel)
        tvStatus = findViewById(R.id.tvStatus)
        tvUrl = findViewById(R.id.tvUrl)
        tvCopy = findViewById(R.id.tvCopy)
        btnToggle = findViewById(R.id.btnToggle)
        btnSettings = findViewById(R.id.btnSettings)
        btnAbout = findViewById(R.id.btnAbout)
        btnSwitchCamera = findViewById(R.id.btnSwitchCamera)
        btnRotate = findViewById(R.id.btnRotate)

        // 将 PreviewView 的 SurfaceProvider 交给服务端 CameraManager，用于本地预览
        PreviewViewProvider.surfaceProvider = previewView.surfaceProvider

        // 推流时 4.5 秒无操作自动隐藏控制层；轻点画面可显示/隐藏。
        previewView.setOnClickListener { if (streaming) toggleControls() }

        btnToggle.setOnClickListener {
            if (streaming) stopStreaming() else requestPermissionAndStart()
        }
        btnSettings.setOnClickListener { startActivity(Intent(this, ConfigActivity::class.java)) }
        btnAbout.setOnClickListener { startActivity(Intent(this, AboutActivity::class.java)) }
        tvUrl.setOnClickListener { copyUrl() }
        tvCopy.setOnClickListener { copyUrl() }

        btnSwitchCamera.setOnClickListener {
            if (streaming) {
                startService(Intent(this, StreamService::class.java).apply { action = StreamService.ACTION_SWITCH_CAMERA })
                Toast.makeText(this, "已切换摄像头", Toast.LENGTH_SHORT).show()
                showControls()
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
        handler.removeCallbacks(hideControlsRunnable)
        // 熄屏/后台时移除显示预览，仅保留编码器推流，避免相机帧率下降
        PreviewViewProvider.surfaceProvider = null
        if (streaming) {
            startService(Intent(this, StreamService::class.java).apply { action = StreamService.ACTION_REFRESH_PREVIEW })
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(hideControlsRunnable)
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

    private fun copyUrl() {
        val text = tvUrl.text.toString()
        if (text.isEmpty() || text.contains("将显示")) return
        val clipboard = getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText("RTSP URL", text))
        Toast.makeText(this, "RTSP 地址已复制", Toast.LENGTH_SHORT).show()
        showControls()
    }

    private fun updateUi() {
        val portrait = ConfigStore.rotation(this) == 90
        btnRotate.text = if (portrait) "转为横屏" else "转为竖屏"
        if (streaming) {
            val ip = NetworkUtil.getLocalIpv4Address(this) ?: "0.0.0.0"
            val port = ConfigStore.rtspPort(this)
            val u = ConfigStore.username(this)
            val p = ConfigStore.password(this)
            tvStatus.text = "● 推流中"
            tvStatus.setTextColor(ContextCompat.getColor(this, R.color.ios_green))
            tvUrl.text = "rtsp://$u:$p@$ip:$port/live"
            btnToggle.text = "停止推流"
            btnToggle.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.ios_red))
            tvCopy.alpha = 1f
        } else {
            tvStatus.text = "● 已停止"
            tvStatus.setTextColor(ContextCompat.getColor(this, R.color.ios_white))
            tvUrl.text = "RTSP 地址将显示在这里"
            btnToggle.text = "开始推流"
            btnToggle.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.ios_blue))
            tvCopy.alpha = 0.35f
        }
        showControls()
    }

    private fun showControls() {
        controlsHidden = false
        handler.removeCallbacks(hideControlsRunnable)
        topBar.animate().cancel()
        bottomPanel.animate().cancel()
        topBar.visibility = View.VISIBLE
        bottomPanel.visibility = View.VISIBLE
        topBar.alpha = 1f
        bottomPanel.alpha = 1f
        if (streaming) handler.postDelayed(hideControlsRunnable, 4500L)
    }

    private fun hideControlsNow() {
        if (!streaming || controlsHidden) return
        controlsHidden = true
        topBar.animate().alpha(0f).setDuration(180L).withEndAction { topBar.visibility = View.INVISIBLE }.start()
        bottomPanel.animate().alpha(0f).setDuration(180L).withEndAction { bottomPanel.visibility = View.INVISIBLE }.start()
        if (!hideHintShown) {
            hideHintShown = true
            Toast.makeText(this, "轻点画面可显示控制", Toast.LENGTH_SHORT).show()
        }
    }

    private fun toggleControls() {
        if (controlsHidden) {
            showControls()
        } else {
            handler.removeCallbacks(hideControlsRunnable)
            hideControlsNow()
        }
    }

    companion object {
        const val EXTRA_AUTO_START = "top.ispace.wiseeye.extra.AUTO_START"
    }

}
