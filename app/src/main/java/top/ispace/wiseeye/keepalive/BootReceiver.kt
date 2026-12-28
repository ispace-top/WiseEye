package top.ispace.wiseeye.keepalive

import android.content.BroadcastReceiver
import android.os.Build
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat
import top.ispace.wiseeye.data.ConfigStore
import top.ispace.wiseeye.stream.StreamService

/**
 * 开机自启：设备重启后，若开启自启开关，则拉起推流前台服务。
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != Intent.ACTION_MY_PACKAGE_REPLACED &&
            intent.action != "android.intent.action.QUICKBOOT_POWERON" &&
            intent.action != "com.htc.intent.action.QUICKBOOT_POWERON"
        ) return
        if (!ConfigStore.isAutoStart(context)) return
        if (!ConfigStore.isPrivacyAccepted(context)) {
            Log.i(TAG, "privacy policy not accepted; skip boot auto-start")
            return
        }
        // 开机自启（以及应用覆盖安装后）恢复无人值守推流。
        if (Build.VERSION.SDK_INT >= 34) {
            // Android 14+ 禁止从后台（包括 BOOT_COMPLETED）创建 camera/microphone 前台服务。
            // 改为通知用户点击后，在可见的 Activity 中恢复推流。
            Log.i(TAG, "boot completed: camera/mic FGS is not allowed from background on Android 14+")
            ResumeNotifier.notify(
                context,
                "WiseEye 推流待恢复",
                "系统限制开机后台启动相机。点击此通知打开慧眼并恢复推流。"
            )
            return
        }
        Log.i(TAG, "boot/package-replaced: auto-starting stream service")
        val svc = Intent(context, StreamService::class.java).apply {
            action = StreamService.ACTION_START
        }
        try {
            ContextCompat.startForegroundService(context, svc)
        } catch (e: Exception) {
            Log.e(TAG, "failed to start stream service on boot", e)
            ResumeNotifier.notify(context, "WiseEye 推流待恢复", "点击打开慧眼并恢复推流。")
        }
    }

    companion object {
        private const val TAG = "BootReceiver"
    }
}
