package top.ispace.wiseeye.util

import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.ViewCompat
import android.graphics.Color
import android.os.Build
import android.view.Window
import android.view.WindowManager
import android.view.View
import androidx.core.content.ContextCompat
import top.ispace.wiseeye.R
import top.ispace.wiseeye.data.ConfigStore

/**
 * UI 通用工具：沉浸式全屏 + 输出方向关联。
 */
object UiUtil {

    private fun allowCutoutContent(window: Window) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val attrs = window.attributes
            attrs.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            window.attributes = attrs
        }
    }

    /** 沉浸式全屏：隐藏状态栏与导航栏，滑动临时显示 */
    fun enableImmersive(activity: Activity) {
        allowCutoutContent(activity.window)
        WindowCompat.setDecorFitsSystemWindows(activity.window, false)
        val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    /** 浅色设置 / 关于页：状态栏和导航栏与 iOS systemGroupedBackground 对齐。 */
    fun applyLightSystemBars(activity: Activity) {
        allowCutoutContent(activity.window)
        WindowCompat.setDecorFitsSystemWindows(activity.window, false)
        val window = activity.window
        // API 21/22 不支持浅色状态栏图标，深色栏底 + 白色图标保证可读；
        // API 23+ 使用浅色图标配 transparent + 页面底色；导航栏浅色图标从 API 26 起支持。
        window.statusBarColor = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Color.TRANSPARENT
        } else {
            ContextCompat.getColor(activity, R.color.ios_label)
        }
        window.navigationBarColor = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Color.TRANSPARENT
        } else {
            ContextCompat.getColor(activity, R.color.ios_label)
        }
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) controller.isAppearanceLightStatusBars = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) controller.isAppearanceLightNavigationBars = true
    }

    /**
     * edge-to-edge 后，把状态栏 / 导航栏 / 挖孔安全区做 padding 加在根布局上。
     * 根布局自身的背景色会继续铺满这些区域，避免横屏时挖孔处出现黑条。
     */
    fun applyContentInsets(root: View) {
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val safe = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            WindowInsetsCompat.CONSUMED
        }
        ViewCompat.requestApplyInsets(root)
    }

    /**
     * 设置 / 关于页面有横竖两套布局。启动时按当前输出方向直接落到对应
     * screenOrientation 的 activity-alias 上，避免先以竖屏创建再闪切横屏。
     */
    fun openSettings(activity: Activity) = openOriented(activity, "ConfigActivity")

    fun openAbout(activity: Activity) = openOriented(activity, "AboutActivity")

    private fun openOriented(activity: Activity, base: String) {
        val suffix = if (ConfigStore.rotation(activity) == 90) "Portrait" else "Landscape"
        val intent = Intent().setClassName(activity.packageName, activity.packageName + "." + base + suffix)
        activity.startActivity(intent)
    }

    /** 界面方向跟随旋转设置（横屏/竖屏） */
    fun applyOrientation(activity: Activity) {
        val rotation = ConfigStore.rotation(activity)
        activity.requestedOrientation = if (rotation == 90) {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        } else {
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        }
    }
}
