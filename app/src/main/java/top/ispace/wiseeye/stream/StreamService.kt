package top.ispace.wiseeye.stream

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.lifecycle.LifecycleService
import top.ispace.wiseeye.MainActivity
import top.ispace.wiseeye.R
import top.ispace.wiseeye.data.ConfigStore
import top.ispace.wiseeye.keepalive.LockManager
import top.ispace.wiseeye.keepalive.ResumeNotifier

/**
 * 前台服务：承载推流全链路，屏幕关闭/应用退后台时持续运行。
 * 内置看门狗：检测编码帧心跳，异常时自动重启推流。
 */
class StreamService : LifecycleService() {

    private lateinit var controller: StreamingController
    private lateinit var lockManager: LockManager
    private val handler = Handler(Looper.getMainLooper())

    private var shouldStream = false
    private var inForeground = false
    private var streamStartedAt = 0L
    private var retryAttempt = 0

    override fun onCreate() {
        super.onCreate()
        controller = StreamingController(this)
        controller.onError = { msg -> handler.post { onStreamError(msg) } }
        controller.onCameraState = { facings, facing ->
            cameraFacings = facings
            currentCameraFacing = facing
        }
        lockManager = LockManager(this)
        createChannel()
        isRunning = true
        // 注意：不在这里 startForeground。Android 14+ 从后台（BOOT_COMPLETED / START_STICKY）
        // 创建 camera|microphone 前台服务会抛 SecurityException；改在真正开始推流时尝试并捕获。
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        // 未同意隐私政策前，任何入口（包括系统重拉 service）都不得开始相机/推流。
        if (intent?.action != ACTION_STOP && !ConfigStore.isPrivacyAccepted(this)) {
            Log.w(TAG, "privacy policy not accepted; ignoring stream action")
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_STOP -> {
                shouldStream = false
                handler.removeCallbacks(retryRunnable)
                subStreamActive = false
                recordingActive = false
                stopSelf()
            }
            ACTION_SWITCH_CAMERA -> {
                val chosen = intent.getIntExtra(EXTRA_CAMERA_FACING, Int.MIN_VALUE)
                if (chosen == Int.MIN_VALUE) controller.switchCamera() else controller.switchCameraTo(chosen)
            }
            ACTION_REFRESH_PREVIEW -> controller.refreshCamera()
            ACTION_RESTART -> restartStreaming()
            else -> startStreaming() // ACTION_START 或系统重启（intent == null）
        }
        return START_STICKY
    }

    /** 进入前台；Android 14+ 后台创建 camera/mic 前台服务会失败，此时通知用户点击恢复。 */
    private fun promoteToForeground(): Boolean {
        if (inForeground) return true
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    buildNotification(0),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
            } else {
                startForeground(NOTIFICATION_ID, buildNotification(0))
            }
            inForeground = true
            true
        } catch (e: SecurityException) {
            Log.e(TAG, "cannot start camera/microphone foreground service from background", e)
            inForeground = false
            shouldStream = false
            ResumeNotifier.notify(
                this,
                "WiseEye 推流已中断",
                "系统限制了后台启动相机。点击此通知打开慧眼并恢复推流。"
            )
            stopSelf()
            false
        } catch (e: Exception) {
            Log.e(TAG, "startForeground failed", e)
            inForeground = false
            shouldStream = false
            ResumeNotifier.notify(
                this,
                "WiseEye 推流已中断",
                "系统限制了后台启动相机。点击此通知打开慧眼并恢复推流。"
            )
            stopSelf()
            false
        }
    }

    private fun startStreaming() {
        shouldStream = true
        if (controller.isStreaming) return
        if (!promoteToForeground()) return
        lockManager.acquire()
        streamStartedAt = System.currentTimeMillis()
        controller.start(this)
        subStreamActive = controller.subStreamActive
        recordingActive = controller.recordingActive
        handler.removeCallbacks(watchdog)
        handler.postDelayed(watchdog, WATCHDOG_INTERVAL)
        Log.i(TAG, "streaming started")
    }

    private fun restartStreaming() {
        shouldStream = true
        handler.removeCallbacks(retryRunnable)
        controller.stop()
        streamStartedAt = System.currentTimeMillis()
        controller.start(this)
        subStreamActive = controller.subStreamActive
        recordingActive = controller.recordingActive
        Log.i(TAG, "streaming restarted")
    }

    /** 处理 controller 上报的启动/编码/相机错误：重试（带退避），到上限后提示用户。 */
    private fun onStreamError(msg: String) {
        if (!shouldStream) return
        Log.e(TAG, "streaming error: $msg")
        retryAttempt++
        if (retryAttempt > MAX_RETRY_ATTEMPTS) {
            showResumeAfterFailure()
            shouldStream = false
            controller.stop()
            stopSelf()
            return
        }
        val delay = RETRY_BASE_MS shl (retryAttempt - 1).coerceAtMost(4)
        handler.removeCallbacks(retryRunnable)
        handler.postDelayed(retryRunnable, delay)
        updateNotification()
    }

    private val retryRunnable = Runnable {
        if (!shouldStream) return@Runnable
        if (controller.isStreaming) controller.stop()
        streamStartedAt = System.currentTimeMillis()
        controller.start(this)
        subStreamActive = controller.subStreamActive
        recordingActive = controller.recordingActive
        Log.i(TAG, "streaming retry #$retryAttempt")
    }

    private fun showResumeAfterFailure() {
        inForeground = false
        ResumeNotifier.notify(
            this,
            "WiseEye 推流失败",
            "已重试多次仍未恢复。点击此通知打开慧眼后重试。"
        )
    }

    private val watchdog = object : Runnable {
        override fun run() {
            if (shouldStream && controller.isStreaming) {
                val last = controller.lastVideoFrameTime()
                val reference = if (last > 0) last else streamStartedAt
                if (reference > 0 && System.currentTimeMillis() - reference > WATCHDOG_STALL_MS) {
                    Log.w(TAG, "看门狗：${WATCHDOG_STALL_MS / 1000}s 无视频帧，重启推流")
                    controller.stop()
                    lockManager.acquire()
                    streamStartedAt = System.currentTimeMillis()
                    controller.start(this@StreamService)
                    subStreamActive = controller.subStreamActive
                    recordingActive = controller.recordingActive
                } else if (last > 0) {
                    retryAttempt = 0
                }
                updateNotification()
            }
            handler.postDelayed(this, WATCHDOG_INTERVAL)
        }
    }

    override fun onDestroy() {
        shouldStream = false
        handler.removeCallbacksAndMessages(null)
        isRunning = false
        controller.stop()
        subStreamActive = false
        recordingActive = false
        cameraFacings = emptyList()
        currentCameraFacing = -1
        lockManager.release()
        super.onDestroy()
    }

    override fun onBind(intent: Intent): IBinder? {
        super.onBind(intent)
        return null
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "推流服务", NotificationManager.IMPORTANCE_LOW)
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
        }
    }

    private fun updateNotification() {
        if (!inForeground) return
        val notif = buildNotification(controller.clientCount())
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIFICATION_ID, notif)
    }

    private fun buildNotification(clientCount: Int): Notification {
        val stopPi = PendingIntent.getService(
            this, 0,
            Intent(this, StreamService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE
        )
        val contentPi = PendingIntent.getActivity(
            this, 1,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val mode = ConfigStore.pushMode(this)
        val modeText = when (mode) {
            ConfigStore.MODE_RTMP -> "RTMP 推流中"
            ConfigStore.MODE_BOTH -> "RTSP + RTMP 推流中"
            else -> "RTSP 服务运行中"
        }
        val text = if (retryAttempt > 0) {
            "推流异常，正在重试（第 $retryAttempt 次）"
        } else if (clientCount > 0) {
            "$modeText · $clientCount 路连接"
        } else {
            modeText
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("${getString(R.string.app_name)} 推流中")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_notification)
            .setOngoing(true)
            .setContentIntent(contentPi)
            .addAction(0, "停止", stopPi)
            .build()
    }

    companion object {
        private const val TAG = "StreamService"
        private const val CHANNEL_ID = "ipcam_stream"
        private const val NOTIFICATION_ID = 1
        private const val WATCHDOG_INTERVAL = 10_000L
        const val EXTRA_CAMERA_FACING = "top.ispace.wiseeye.extra.CAMERA_FACING"
        @Volatile var cameraFacings: List<Int> = emptyList()
        @Volatile var currentCameraFacing: Int = -1
        /** 当前推流会话里子码流是否实际可用（编码器 + 第二 RTSP 服务启动成功）。 */
        @Volatile var subStreamActive: Boolean = false
            private set
        /** 当前推流会话里本地录像是否实际启动。 */
        @Volatile var recordingActive: Boolean = false
            private set
        private const val WATCHDOG_STALL_MS = 15_000L
        private const val RETRY_BASE_MS = 3_000L
        private const val MAX_RETRY_ATTEMPTS = 5

        const val ACTION_START = "top.ispace.wiseeye.action.START"
        const val ACTION_STOP = "top.ispace.wiseeye.action.STOP"
        const val ACTION_SWITCH_CAMERA = "top.ispace.wiseeye.action.SWITCH_CAMERA"
        const val ACTION_RESTART = "top.ispace.wiseeye.action.RESTART"
        const val ACTION_REFRESH_PREVIEW = "top.ispace.wiseeye.action.REFRESH_PREVIEW"

        @Volatile
        var isRunning = false
            private set
    }
}
