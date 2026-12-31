package top.ispace.wiseeye.keepalive

import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.WindowManager
import android.widget.Toast
import top.ispace.wiseeye.stream.StreamService

/**
 * 推流时通过设备管理员权限一键熄屏；前台服务/三锁/看门狗不受影响。
 * 首页精简为三个常用按钮后，该动作放在设置页“系统”卡片中。
 */
object ScreenOffHelper {

    fun lockIfStreaming(activity: Activity) {
        if (!StreamService.isRunning) {
            Toast.makeText(activity, "请先开始推流，再使用熄屏推流", Toast.LENGTH_SHORT).show()
            return
        }
        val admin = ComponentName(activity, WiseEyeDeviceAdmin::class.java)
        val dpm = activity.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        if (!dpm.isAdminActive(admin)) {
            Toast.makeText(activity, "首次使用请在系统页面启用「设备管理员」权限（仅用于熄屏）", Toast.LENGTH_LONG).show()
            try {
                activity.startActivity(Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
                    putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, admin)
                    putExtra(
                        DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                        "慧眼仅用此权限在推流时一键熄屏；熄屏后前台推流服务会继续运行。可随时在系统设置中撤销。"
                    )
                })
            } catch (e: Exception) {
                Toast.makeText(activity, "无法打开设备管理员页面：${e.message}", Toast.LENGTH_LONG).show()
            }
            return
        }
        try {
            // FLAG_KEEP_SCREEN_ON 会让 lockNow() 之后屏幕立刻又亮回来，锁屏前必须先清掉。
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            dpm.lockNow()
        } catch (e: Exception) {
            Toast.makeText(activity, "熄屏失败：${e.message}", Toast.LENGTH_LONG).show()
        }
    }
}
