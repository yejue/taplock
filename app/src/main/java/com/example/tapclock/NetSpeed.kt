package com.example.tapclock

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.os.SystemClock
import java.util.Locale

/**
 * 网速采样：用 TrafficStats 被动统计一段时间内的收发字节并换算成速率文本，
 * 不发起额外流量，避免干扰定时触发。字段名与服务端 networkSpeed 对齐。
 */
object NetSpeed {

    /** 执行后采样窗口（毫秒） */
    const val WINDOW_MS = 500L

    data class Sample(
        val elapsedNanos: Long,
        val rxBytes: Long,
        val txBytes: Long
    )

    fun capture(): Sample = Sample(
        elapsedNanos = SystemClock.elapsedRealtimeNanos(),
        rxBytes = safeRx(),
        txBytes = safeTx()
    )

    /** 返回类似「WIFI ↓12.3 KB/s ↑1.2 KB/s」的描述；无法统计时返回 null */
    fun read(context: Context, baseline: Sample): String? {
        val rx = safeRx()
        val tx = safeTx()
        if (rx < 0 || tx < 0 || rx < baseline.rxBytes || tx < baseline.txBytes) return null
        val seconds = (SystemClock.elapsedRealtimeNanos() - baseline.elapsedNanos) / 1_000_000_000.0
        if (seconds < 0.05) return null
        val rxSpeed = (rx - baseline.rxBytes) / seconds
        val txSpeed = (tx - baseline.txBytes) / seconds
        val type = networkType(context)
        return buildString {
            if (type != null) append(type).append(' ')
            append("↓").append(formatSpeed(rxSpeed)).append(" ↑").append(formatSpeed(txSpeed))
        }
    }

    private fun safeRx(): Long = try {
        TrafficStats.getTotalRxBytes()
    } catch (e: Exception) {
        -1L
    }

    private fun safeTx(): Long = try {
        TrafficStats.getTotalTxBytes()
    } catch (e: Exception) {
        -1L
    }

    private fun formatSpeed(bytesPerSec: Double): String = when {
        bytesPerSec >= 1024 * 1024 -> String.format(Locale.US, "%.1f MB/s", bytesPerSec / (1024 * 1024))
        bytesPerSec >= 1024 -> String.format(Locale.US, "%.1f KB/s", bytesPerSec / 1024)
        else -> String.format(Locale.US, "%.0f B/s", bytesPerSec)
    }

    private fun networkType(context: Context): String? {
        return try {
            val cm = context.applicationContext
                .getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
            val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return null
            when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "WIFI"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "移动"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "有线"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
                else -> null
            }
        } catch (e: Exception) {
            null
        }
    }
}
