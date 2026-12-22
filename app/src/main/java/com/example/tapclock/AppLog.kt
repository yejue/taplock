package com.example.tapclock

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 系统日志：记录 App 打开时的权限状态及关键运行事件，随分享数据一起导出。
 */
object AppLog {

    private const val FILE = "system_log.jsonl"
    private const val MAX_LINES = 300
    private const val ROTATE_KEEP_LINES = 200

    private val lock = Any()
    private var lastPermissionState: String? = null

    fun log(context: Context, tag: String, message: String) {
        val app = context.applicationContext
        val entry = JSONObject().apply {
            put("time", formatTime(System.currentTimeMillis()))
            put("tag", tag)
            put("msg", message.replace('\n', ' '))
        }
        synchronized(lock) {
            try {
                val file = File(app.filesDir, FILE)
                if (file.exists()) {
                    val lines = file.readLines()
                    if (lines.size > MAX_LINES) {
                        file.writeText(lines.takeLast(ROTATE_KEEP_LINES).joinToString("\n", postfix = "\n"))
                    }
                }
                file.appendText(entry.toString() + "\n")
            } catch (e: Exception) {
                // 忽略
            }
        }
    }

    /** 打开 App 时记录一次完整权限状态 */
    fun logOpenState(context: Context) {
        val state = permissionState(context)
        lastPermissionState = state
        log(context, "OPEN", state)
    }

    /** 权限状态发生变化时补记一条 */
    fun logPermissionStateIfChanged(context: Context) {
        val state = permissionState(context)
        if (state != lastPermissionState) {
            lastPermissionState = state
            log(context, "PERM", state)
        }
    }

    fun permissionState(context: Context): String {
        val overlay = Settings.canDrawOverlays(context)
        val a11yEnabled = isAccessibilityEnabled(context)
        val a11yConnected = ClickAccessibilityService.instance != null
        val batteryWhitelisted = try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            pm.isIgnoringBatteryOptimizations(context.packageName)
        } catch (e: Exception) {
            false
        }
        val notification = if (Build.VERSION.SDK_INT >= 33) {
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        return "overlay=$overlay a11yEnabled=$a11yEnabled a11yConnected=$a11yConnected " +
            "batteryWhitelist=$batteryWhitelisted notification=$notification"
    }

    private fun isAccessibilityEnabled(context: Context): Boolean {
        val expected = ComponentName(context, ClickAccessibilityService::class.java)
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return enabled.split(':').any { ComponentName.unflattenFromString(it) == expected }
    }

    fun snapshotJson(context: Context): JSONArray {
        val arr = JSONArray()
        try {
            val file = File(context.applicationContext.filesDir, FILE)
            if (!file.exists()) return arr
            file.forEachLine { line ->
                val t = line.trim()
                if (t.isEmpty()) return@forEachLine
                try {
                    arr.put(JSONObject(t))
                } catch (e: Exception) {
                    // 忽略损坏行
                }
            }
        } catch (e: Exception) {
            // 忽略
        }
        return arr
    }

    fun count(context: Context): Int {
        return try {
            val file = File(context.applicationContext.filesDir, FILE)
            if (!file.exists()) 0 else file.readLines().count { it.isNotBlank() }
        } catch (e: Exception) {
            0
        }
    }

    fun clear(context: Context) {
        synchronized(lock) {
            lastPermissionState = null
            try {
                val file = File(context.applicationContext.filesDir, FILE)
                if (file.exists()) file.delete()
            } catch (e: Exception) {
                // 忽略
            }
        }
    }

    private fun formatTime(epochMs: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("Asia/Shanghai")
        }.format(Date(epochMs))
}
