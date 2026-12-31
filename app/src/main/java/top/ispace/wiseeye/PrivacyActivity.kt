package top.ispace.wiseeye

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import top.ispace.wiseeye.util.UiUtil

/** 离线展示应用内的隐私政策 / 第三方 SDK 清单 / 开源代码说明。 */
class PrivacyActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        UiUtil.applyOrientation(this)
        setContentView(R.layout.activity_privacy)
        UiUtil.applyLightSystemBars(this)
        UiUtil.applyContentInsets(findViewById(R.id.root))

        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }

        val requestedPage = intent.getStringExtra(EXTRA_PAGE) ?: PAGE_PRIVACY
        val page = if (requestedPage in ALLOWED_PAGES) requestedPage else PAGE_PRIVACY
        val title = findViewById<TextView>(R.id.tvTitle)
        title.text = titleFor(page)

        val webView = findViewById<WebView>(R.id.webView)
        webView.settings.javaScriptEnabled = false
        webView.settings.domStorageEnabled = false
        webView.settings.allowFileAccess = true
        webView.settings.allowContentAccess = false
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                return handleUrl(url)
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                return handleUrl(request?.url?.toString())
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                title.text = titleFor(url ?: page)
            }
        }
        webView.loadUrl("file:///android_asset/$page")
    }

    private fun titleFor(url: String): String = when {
        url.endsWith(PAGE_SDK) -> "第三方 SDK 清单"
        url.endsWith(PAGE_OPENSOURCE) -> "开源代码说明"
        else -> "隐私政策"
    }

    private fun handleUrl(url: String?): Boolean {
        if (url == null) return true
        if (url.startsWith("file:///android_asset/")) return false
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Exception) {
        }
        return true
    }

    companion object {
        const val EXTRA_PAGE = "page"
        const val PAGE_PRIVACY = "privacy.html"
        const val PAGE_SDK = "sdk_list.html"
        const val PAGE_OPENSOURCE = "opensource.html"
        private val ALLOWED_PAGES = setOf(PAGE_PRIVACY, PAGE_SDK, PAGE_OPENSOURCE)

        fun open(activity: AppCompatActivity, page: String = PAGE_PRIVACY) {
            activity.startActivity(Intent(activity, PrivacyActivity::class.java).putExtra(EXTRA_PAGE, page))
        }
    }
}
