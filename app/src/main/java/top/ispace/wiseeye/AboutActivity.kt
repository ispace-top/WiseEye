package top.ispace.wiseeye

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import top.ispace.wiseeye.util.UiUtil

class AboutActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        UiUtil.applyOrientation(this)
        setContentView(R.layout.activity_about)
        UiUtil.applyLightSystemBars(this)
        UiUtil.applyContentInsets(findViewById(R.id.root))

        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }

        val version = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "1.0.0"
        } catch (e: Exception) {
            "1.0.0"
        }
        findViewById<TextView>(R.id.tvVersion).text = "版本 $version"

        findViewById<View>(R.id.rowGithub).setOnClickListener {
            openUrl("https://github.com/ispace-top")
        }
        findViewById<View>(R.id.rowHomepage).setOnClickListener {
            openUrl("https://ispace.top")
        }
        findViewById<View>(R.id.rowPrivacy).setOnClickListener {
            PrivacyActivity.open(this, PrivacyActivity.PAGE_PRIVACY)
        }
        findViewById<View>(R.id.rowSdk).setOnClickListener {
            PrivacyActivity.open(this, PrivacyActivity.PAGE_SDK)
        }
        findViewById<View>(R.id.rowOpenSource).setOnClickListener {
            PrivacyActivity.open(this, PrivacyActivity.PAGE_OPENSOURCE)
        }
    }

    private fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            // 无浏览器时忽略
        }
    }
}
