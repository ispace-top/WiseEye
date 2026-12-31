package top.ispace.wiseeye

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import top.ispace.wiseeye.util.UiUtil

/**
 * 启动闪屏：展示品牌与版本约 1 秒后进入主页。
 * 主页仍保留隐私同意门禁；首次启动会在主页弹出不可取消的隐私政策同意弹窗。
 */
class SplashActivity : AppCompatActivity() {

    private val handler = Handler(Looper.getMainLooper())
    private var navigated = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        UiUtil.applyOrientation(this)
        UiUtil.enableImmersive(this)
        setContentView(R.layout.activity_splash)
        UiUtil.applyContentInsets(findViewById(R.id.root))

        val version = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "1.0.0"
        } catch (_: Exception) {
            "1.0.0"
        }
        findViewById<TextView>(R.id.tvSplashVersion).text = "版本 $version"

        val density = resources.displayMetrics.density
        val content = findViewById<View>(R.id.splashContent)
        content.alpha = 0f
        content.translationY = 12f * density
        content.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(420L)
            .start()

        handler.postDelayed({ openMain() }, SPLASH_DURATION_MS)
    }

    private fun openMain() {
        if (navigated || isFinishing || isDestroyed) return
        navigated = true
        val intent = Intent(this, MainActivity::class.java)
        if (this.intent?.getBooleanExtra(MainActivity.EXTRA_AUTO_START, false) == true) {
            intent.putExtra(MainActivity.EXTRA_AUTO_START, true)
        }
        startActivity(intent)
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
        finish()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    companion object {
        private const val SPLASH_DURATION_MS = 1_000L
    }
}
