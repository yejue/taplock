package com.example.tapclock

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.telephony.TelephonyManager

/**
 * 采集执行时刻的网络环境：网络类型 + 名称（WIFI 名称 / 运营商）。
 * 字段名与服务端 networkType / networkName 对齐。
 */
object NetworkInfo {

    const val TYPE_WIFI = "WIFI"
    const val TYPE_CELLULAR = "CELLULAR"
    const val TYPE_NONE = "NONE"

    data class Info(val type: String, val name: String?)

    fun current(context: Context): Info {
        return try {
            val cm = context.applicationContext
                .getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val caps = cm?.let { c -> c.activeNetwork?.let { c.getNetworkCapabilities(it) } }
            when {
                caps == null -> Info(TYPE_NONE, null)
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ->
                    Info(TYPE_WIFI, wifiSsid(context))
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ->
                    Info(TYPE_CELLULAR, operatorName(context))
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> Info("ETHERNET", null)
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> Info("VPN", null)
                else -> Info("OTHER", null)
            }
        } catch (e: Exception) {
            Info("UNKNOWN", null)
        }
    }

    /** 拼出可读的展示名，例如「WIFI · Home」「中国联通」「无网络」 */
    fun label(type: String?, name: String?): String? {
        val t = type?.trim()?.uppercase().orEmpty()
        val n = name?.trim().orEmpty()
        return when {
            t == TYPE_WIFI -> if (n.isNotEmpty()) "WIFI · $n" else "WIFI"
            t == TYPE_CELLULAR -> n.ifEmpty { "移动网络" }
            t == TYPE_NONE -> "无网络"
            t == "ETHERNET" -> "有线"
            t == "VPN" -> "VPN"
            t == "OTHER" -> "其他网络"
            t == "UNKNOWN" -> "未知网络"
            t.isNotEmpty() -> if (n.isNotEmpty()) "$t · $n" else t
            else -> null
        }
    }

    @Suppress("DEPRECATION")
    private fun wifiSsid(context: Context): String? {
        return try {
            val wm = context.applicationContext
                .getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return null
            val raw = wm.connectionInfo?.ssid?.trim()?.trim('"').orEmpty()
            if (raw.isEmpty() || raw == "<unknown ssid>" || raw.startsWith("0x")) null else raw
        } catch (e: Exception) {
            null
        }
    }

    private fun operatorName(context: Context): String? {
        return try {
            val tm = context.applicationContext
                .getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager ?: return null
            val raw = tm.networkOperatorName?.trim().orEmpty()
            if (raw.isEmpty()) null else normalizeOperator(raw)
        } catch (e: Exception) {
            null
        }
    }

    private fun normalizeOperator(raw: String): String {
        val u = raw.uppercase()
        return when {
            u.contains("UNICOM") || raw.contains("联通") -> "中国联通"
            u.contains("MOBILE") || raw.contains("移动") -> "中国移动"
            u.contains("TELECOM") || u.contains("CTCC") || raw.contains("电信") -> "中国电信"
            u.contains("BROADNET") || u.contains("CBN") || raw.contains("广电") -> "中国广电"
            else -> raw
        }
    }
}
