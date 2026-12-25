package top.ispace.wiseeye.util

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import java.net.Inet4Address
import java.net.NetworkInterface

object NetworkUtil {

    /**
     * 获取当前活动网络的 IPv4 地址（优先用 ConnectivityManager 的 LinkProperties，
     * 避免在有 VPN / 蜂窝 / 虚拟网卡时拿到第一个非回环地址而得到错误地址）。
     * 无可用地址时返回 null。
     */
    fun getLocalIpv4Address(context: Context? = null): String? {
        if (context != null) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                    val props = cm?.getLinkProperties(cm.activeNetwork)
                    val address = props?.linkAddresses
                        ?.map { it.address }
                        ?.filterIsInstance<Inet4Address>()
                        ?.firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress }
                    if (address != null) return address.hostAddress
                }
            } catch (_: Exception) {
                // fall through to interface enumeration
            }
        }
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            while (interfaces.hasMoreElements()) {
                val ni = interfaces.nextElement()
                if (!ni.isUp || ni.isLoopback) continue
                val addrs = ni.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (!addr.isLoopbackAddress && !addr.isLinkLocalAddress && addr is Inet4Address) {
                        return addr.hostAddress
                    }
                }
            }
            null
        } catch (e: Exception) {
            null
        }
    }
}
