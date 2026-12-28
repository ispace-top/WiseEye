package top.ispace.wiseeye.ads

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import top.ispace.wiseeye.BuildConfig
import top.ispace.wiseeye.R

/**
 * 原生广告位入口。
 *
 * 当前还没有接入广告平台账号：商店渠道的 debug 构建显示占位预览，release 保持隐藏。
 * 后续接入 SDK 时替换本对象即可；只有广告填充成功后才把容器设为可见，避免留白。
 */
object AdSlot {
    fun bind(activity: AppCompatActivity, container: ViewGroup) {
        container.removeAllViews()
        container.visibility = View.GONE
        if (!BuildConfig.ADS_ENABLED) return
        if (BuildConfig.DEBUG) {
            LayoutInflater.from(activity).inflate(R.layout.view_ad_placeholder, container, true)
            container.visibility = View.VISIBLE
        }
    }
}
