package com.example.tapclock

import android.content.Context
import android.os.Build
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 测试模式记录：每次执行后由用户在悬浮窗标记 √ / x，这里统一落盘保存，
 * 分享时把全 APP 的数据打包成一个 JSON 文件。
 */
object TestRecordStore {

    private const val LOG_FILE = "test_records.jsonl"
    private const val EXPORT_DIR = "exports"

    data class Record(
        val id: Int,
        val target: String,
        val delayMs: Long,
        val actualTimeMs: Long,
        val actualTime: String,
        val tempC: Float?,
        val networkSpeed: String?,
        val networkType: String?,
        val networkName: String?,
        val success: Boolean,
        val recordedAtMs: Long,
        val source: String = "normal",
        val groupId: String? = null,
        val round: Int? = null,
        val displayTime: String? = null
    )

    @Volatile
    var count: Int = 0
        private set

    @Volatile
    var lastRecord: Record? = null
        private set

    @Volatile
    private var loaded = false

    private val records = ArrayList<Record>()

    @Synchronized
    fun init(context: Context) {
        if (loaded) return
        loaded = true
        val app = context.applicationContext
        try {
            val file = File(app.filesDir, LOG_FILE)
            if (!file.exists()) return
            file.forEachLine { line ->
                val t = line.trim()
                if (t.isEmpty()) return@forEachLine
                try {
                    parseRecord(JSONObject(t))?.let { records.add(it) }
                } catch (ex: Exception) {
                    // 跳过损坏行
                }
            }
            count = records.size
            lastRecord = records.lastOrNull()
        } catch (ex: Exception) {
            // 忽略
        }
    }

    @Synchronized
    fun add(
        context: Context,
        target: String,
        delayMs: Long,
        actualTimeMs: Long,
        tempC: Float?,
        networkSpeed: String?,
        networkType: String?,
        networkName: String?,
        success: Boolean
    ) {
        init(context)
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        val record = Record(
            id = records.size + 1,
            target = target,
            delayMs = delayMs,
            actualTimeMs = actualTimeMs,
            actualTime = formatTime(actualTimeMs),
            tempC = tempC,
            networkSpeed = networkSpeed,
            networkType = networkType,
            networkName = networkName,
            success = success,
            recordedAtMs = now
        )
        records.add(record)
        count = records.size
        lastRecord = record
        try {
            val file = File(app.filesDir, LOG_FILE)
            file.appendText(recordToJson(record).toString() + "\n")
        } catch (ex: Exception) {
            // 忽略
        }
    }

    /** 回归采集记录：带组号、轮次与图5显示的转账时间，按组归集上传 */
    @Synchronized
    fun addRegression(
        context: Context,
        target: String,
        delayMs: Long,
        actualTimeMs: Long,
        tempC: Float?,
        networkSpeed: String?,
        networkType: String?,
        networkName: String?,
        success: Boolean,
        groupId: String,
        round: Int,
        displayTime: String
    ) {
        init(context)
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        val record = Record(
            id = records.size + 1,
            target = target,
            delayMs = delayMs,
            actualTimeMs = actualTimeMs,
            actualTime = formatTime(actualTimeMs),
            tempC = tempC,
            networkSpeed = networkSpeed,
            networkType = networkType,
            networkName = networkName,
            success = success,
            recordedAtMs = now,
            source = "regression",
            groupId = groupId,
            round = round,
            displayTime = displayTime
        )
        records.add(record)
        count = records.size
        lastRecord = record
        try {
            val file = File(app.filesDir, LOG_FILE)
            file.appendText(recordToJson(record).toString() + "\n")
        } catch (ex: Exception) {
            // 忽略
        }
    }

    @Synchronized
    fun clear(context: Context) {
        records.clear()
        count = 0
        lastRecord = null
        try {
            val file = File(context.applicationContext.filesDir, LOG_FILE)
            if (file.exists()) file.delete()
        } catch (ex: Exception) {
            // 忽略
        }
    }

    @Synchronized
    fun buildPayload(context: Context, extra: JSONObject? = null): JSONObject {
        init(context)
        val app = context.applicationContext
        val list = ArrayList(records)
        val arr = JSONArray()
        list.forEach { arr.put(recordToJson(it)) }
        return JSONObject().apply {
            put("app", "更漏")
            put("version", appVersion(app))
            put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
            put("android", Build.VERSION.RELEASE)
            put("deviceId", androidId(app))
            put("name", deviceName(app))
            put("exportedAt", formatTime(System.currentTimeMillis()))
            put("count", list.size)
            put("settings", settingsJson(app))
            put("clock", clockJson(app))
            put("records", arr)
            put("systemLog", AppLog.snapshotJson(app))
            if (extra != null) put("extra", extra)
        }
    }

    @Synchronized
    fun export(context: Context): File? {
        init(context)
        val list = ArrayList(records)
        val logArr = AppLog.snapshotJson(context)
        if (list.isEmpty() && logArr.length() == 0) return null
        val app = context.applicationContext
        return try {
            val dir = File(context.cacheDir, EXPORT_DIR).apply { mkdirs() }
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val file = File(dir, "genglou-data-$stamp.json")

            val arr = JSONArray()
            list.forEach { arr.put(recordToJson(it)) }

            val root = JSONObject().apply {
                put("app", "更漏")
                put("version", appVersion(app))
                put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
                put("android", Build.VERSION.RELEASE)
                put("exportedAt", formatTime(System.currentTimeMillis()))
                put("count", list.size)
                put("settings", settingsJson(app))
                put("clock", clockJson(app))
                put("records", arr)
                put("systemLog", logArr)
            }
            file.writeText(root.toString(2))
            file
        } catch (e: Exception) {
            null
        }
    }

    private fun androidId(context: Context): String {
        return try {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID) ?: ""
        } catch (e: Exception) {
            ""
        }
    }

    private fun deviceName(context: Context): String {
        return try {
            val globalName = Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
            if (!globalName.isNullOrBlank()) globalName else Build.MODEL
        } catch (e: Exception) {
            Build.MODEL
        }
    }

    private fun recordToJson(r: Record): JSONObject = JSONObject().apply {
        put("id", r.id)
        put("target", r.target)
        put("delayMs", r.delayMs)
        put("actualTime", r.actualTime)
        put("actualTimeMs", r.actualTimeMs)
        put("tempC", r.tempC?.toDouble() ?: JSONObject.NULL)
        put("networkSpeed", r.networkSpeed ?: JSONObject.NULL)
        put("networkType", r.networkType ?: JSONObject.NULL)
        put("networkName", r.networkName ?: JSONObject.NULL)
        put("success", r.success)
        put("recordedAt", formatTime(r.recordedAtMs))
        put("source", r.source)
        put("groupId", r.groupId ?: JSONObject.NULL)
        put("round", r.round ?: JSONObject.NULL)
        put("displayTime", r.displayTime ?: JSONObject.NULL)
    }

    private fun parseRecord(o: JSONObject): Record? {
        val id = o.optInt("id", 0)
        val actualTimeMs = o.optLong("actualTimeMs", 0L)
        if (id <= 0 || actualTimeMs <= 0L) return null
        val temp = if (o.has("tempC") && !o.isNull("tempC")) o.optDouble("tempC").toFloat() else null
        val netSpeed = if (o.has("networkSpeed") && !o.isNull("networkSpeed")) {
            o.optString("networkSpeed").takeIf { it.isNotBlank() }
        } else {
            null
        }
        val netType = if (o.has("networkType") && !o.isNull("networkType")) {
            o.optString("networkType").takeIf { it.isNotBlank() }
        } else {
            null
        }
        val netName = if (o.has("networkName") && !o.isNull("networkName")) {
            o.optString("networkName").takeIf { it.isNotBlank() }
        } else {
            null
        }
        return Record(
            id = id,
            target = o.optString("target", ""),
            delayMs = o.optLong("delayMs", 0L),
            actualTimeMs = actualTimeMs,
            actualTime = o.optString("actualTime", formatTime(actualTimeMs)),
            tempC = temp,
            networkSpeed = netSpeed,
            networkType = netType,
            networkName = netName,
            success = o.optBoolean("success", false),
            recordedAtMs = 0L,
            source = o.optString("source", "normal").ifBlank { "normal" },
            groupId = if (o.has("groupId") && !o.isNull("groupId")) o.optString("groupId").takeIf { it.isNotBlank() } else null,
            round = if (o.has("round") && !o.isNull("round")) o.optInt("round", 0).takeIf { it > 0 } else null,
            displayTime = if (o.has("displayTime") && !o.isNull("displayTime")) o.optString("displayTime").takeIf { it.isNotBlank() } else null
        )
    }

    private fun settingsJson(context: Context): JSONObject {
        val p = Prefs(context)
        return JSONObject().apply {
            put("target", p.target)
            put("delayMs", p.delayMs)
            put("action", p.action.name)
            put("swipeDist", p.swipeDist)
            put("swipeMs", p.swipeMs)
            put("testMode", p.testMode)
            if (p.hasCoord) {
                put("x", p.x.toDouble())
                put("y", p.y.toDouble())
            }
        }
    }

    private fun clockJson(context: Context): JSONObject {
        val c = ClockSync(context)
        return JSONObject().apply {
            put("calibrated", c.calibrated)
            put("source", c.source())
            put("localOffsetMs", c.offsetMs())
            put("ntpRttMs", c.rttMs())
        }
    }

    private fun appVersion(context: Context): String {
        return try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            info.versionName ?: ""
        } catch (e: Exception) {
            ""
        }
    }

    private fun formatTime(epochMs: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("Asia/Shanghai")
        }.format(Date(epochMs))
}
