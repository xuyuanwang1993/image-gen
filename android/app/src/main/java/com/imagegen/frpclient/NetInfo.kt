package com.imagegen.frpclient

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.Inet4Address
import java.net.NetworkInterface

/** 读取当前网络的 IPv4 地址（优先 Wi-Fi），用于展示局域网访问地址 */
object NetInfo {

    data class LocalIp(val ip: String, val isWifi: Boolean)

    fun current(context: Context): LocalIp? {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cm != null) {
            val network = cm.activeNetwork
            if (network != null) {
                val caps = cm.getNetworkCapabilities(network)
                val props = cm.getLinkProperties(network)
                val ip = props?.linkAddresses
                    ?.map { it.address }
                    ?.filterIsInstance<Inet4Address>()
                    ?.firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress }
                    ?.hostAddress
                if (ip != null) {
                    return LocalIp(ip, caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true)
                }
            }
        }
        return fallback()
    }

    /** ConnectivityManager 拿不到时枚举网卡（跳过 loopback / 链路本地） */
    private fun fallback(): LocalIp? = runCatching {
        for (nif in NetworkInterface.getNetworkInterfaces()) {
            if (!nif.isUp || nif.isLoopback) continue
            val ip = nif.inetAddresses.toList()
                .filterIsInstance<Inet4Address>()
                .firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress }
            if (ip != null) {
                return LocalIp(ip.hostAddress ?: continue, nif.name.startsWith("wlan"))
            }
        }
        null
    }.getOrNull()
}
