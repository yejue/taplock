package com.example.tapclock

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import org.json.JSONObject
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URL

/**
 * 静默数据回传：通过 JobScheduler 每 15 分钟上报一次，并在打开 App / 新增测试记录时立即补报。
 * 服务端接口：POST /tapclock/api/v1/upload
 */
object UploadManager {

    const val JOB_PERIODIC = 7101
    const val JOB_ONESHOT = 7102
    const val INTERVAL_MS = 15 * 60 * 1000L

    fun schedule(context: Context) {
        try {
            val js = context.applicationContext.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
            val job = JobInfo.Builder(
                JOB_PERIODIC,
                ComponentName(context.applicationContext, UploadJobService::class.java)
            )
                .setPeriodic(INTERVAL_MS)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .build()
            js.schedule(job)
        } catch (e: Exception) {
            AppLog.log(context, "UPLOAD", "schedule failed: ${e.message}")
        }
    }

    fun requestNow(context: Context) {
        try {
            val js = context.applicationContext.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
            val job = JobInfo.Builder(
                JOB_ONESHOT,
                ComponentName(context.applicationContext, UploadJobService::class.java)
            )
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setOverrideDeadline(10_000L)
                .build()
            js.schedule(job)
        } catch (e: Exception) {
            // 忽略
        }
    }

    /** 在后台线程执行一次同步回传 */
    fun doUpload(context: Context): Boolean {
        val app = context.applicationContext
        val prefs = Prefs(app)
        val urlStr = prefs.uploadUrl
        val token = prefs.uploadToken
        val result = try {
            val extra = JSONObject().apply {
                put("gps", GpsCache.readJson(app) ?: JSONObject.NULL)
                put("uploadSource", "silent")
            }
            val payload = TestRecordStore.buildPayload(app, extra)
            val bytes = payload.toString().toByteArray(Charsets.UTF_8)
            val conn = URL(urlStr).openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 8000
            conn.readTimeout = 10000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("User-Agent", "Genglou/${payload.optString("version")} Android")
            if (token.isNotEmpty()) conn.setRequestProperty("X-TapClock-Token", token)
            conn.outputStream.use { it.write(bytes) }
            val code = conn.responseCode
            val body = if (code in 200..299) {
                try {
                    conn.inputStream.bufferedReader().use(BufferedReader::readText)
                } catch (e: Exception) {
                    ""
                }
            } else {
                try {
                    conn.errorStream?.bufferedReader()?.use(BufferedReader::readText) ?: ""
                } catch (e: Exception) {
                    ""
                }
            }
            conn.disconnect()
            if (code in 200..299) {
                "成功 · HTTP $code"
            } else {
                "失败 · HTTP $code${if (body.isNotBlank()) " · " + body.take(120) else ""}"
            }
        } catch (e: Exception) {
            "失败 · ${e.javaClass.simpleName}: ${e.message ?: ""}"
        }
        prefs.lastUploadAtMs = System.currentTimeMillis()
        prefs.lastUploadResult = result
        AppLog.log(app, "UPLOAD", "url=$urlStr result=$result")
        return result.startsWith("成功")
    }
}
