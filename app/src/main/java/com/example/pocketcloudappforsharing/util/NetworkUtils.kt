package com.example.pocketcloudappforsharing.util

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkAddress
import android.net.NetworkCapabilities
import android.os.Build
import java.net.Inet4Address
import java.net.NetworkInterface

object NetworkUtils {
    fun findP2pIpv4Address(context: Context): String? {
        // First try ConnectivityManager on newer Android
        if (Build.VERSION.SDK_INT >= 23) {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            cm.allNetworks.forEach { net ->
                val caps = cm.getNetworkCapabilities(net)
                if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) {
                    val linkProps = cm.getLinkProperties(net)
                    val ifaceName = linkProps?.interfaceName ?: ""
                    if (ifaceName.contains("p2p", ignoreCase = true)) {
                        val ip = linkProps?.linkAddresses
                            ?.mapNotNull { it.address?.hostAddress }
                            ?.firstOrNull { it.startsWith("192.168.49.") }
                        if (ip != null) return ip
                    }
                }
            }
        }
        // Fallback: enumerate interfaces
        return NetworkInterface.getNetworkInterfaces()?.toList()
            ?.firstOrNull { ni ->
                val name = ni.name.lowercase()
                name.contains("p2p") || name.contains("wifi") || name.contains("wlan")
            }
            ?.inetAddresses
            ?.toList()
            ?.filterIsInstance<Inet4Address>()
            ?.map { it.hostAddress }
            ?.firstOrNull { it.startsWith("192.168.49.") }
    }

    fun getWifiIpv4Address(context: Context): String? {
        if (Build.VERSION.SDK_INT >= 23) {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            cm.allNetworks.forEach { net ->
                val caps = cm.getNetworkCapabilities(net)
                if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) {
                    val linkProps = cm.getLinkProperties(net)
                    val ip = linkProps?.linkAddresses
                        ?.mapNotNull { it.address?.hostAddress }
                        ?.firstOrNull { it.count { ch -> ch == '.' } == 3 }
                    if (ip != null) return ip
                }
            }
        }
        return NetworkInterface.getNetworkInterfaces()?.toList()
            ?.firstOrNull { ni -> ni.inetAddresses.toList().any { it is Inet4Address } }
            ?.inetAddresses
            ?.toList()
            ?.filterIsInstance<Inet4Address>()
            ?.map { it.hostAddress }
            ?.firstOrNull()
    }
}


