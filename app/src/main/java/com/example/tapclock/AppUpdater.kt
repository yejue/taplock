package com.example.tapclock

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * 检查与服务端已发布版本对比，下载 APK 并拉起系统安装。
 */
object AppUpdater {

    data class Info(
        val versionCode: Long,
        val versionName: String,
        val fileName: String,
        val size: Long,
        val sha256: String,
        val notes: String,
        val publishedAt: String,
        val downloadUrl: String
    )

    data class CheckResult(val ok: Boolean, val info: Info?, val message: String)
    data class DownloadResult(val ok: Boolean, val file: File?, val message: String)

    fun currentVersionName(context: Context): String {
        return try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: ""
        } catch (e: Exception) {
            ""
        }
    }

    fun currentVersionCode(context: Context): Long {
        return try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            if (Build.VERSION.SDK_INT >= 28) {
                info.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                info.versionCode.toLong()
            }
        } catch (e: Exception) {
            0L
        }
    }

    /** 由回传地址推导服务根地址，例如 http://host:21000/tapclock */
    private fun serviceBase(context: Context): String {
        val uploadUrl = Prefs(context).uploadUrl.trim()
        val marker = "/api/v1/"
        val idx = uploadUrl.indexOf(marker)
        return if (idx >= 0) uploadUrl.substring(0, idx) else uploadUrl.trimEnd('/')
    }

    fun check(context: Context): CheckResult {
        val base = serviceBase(context)
        val urlStr = "$base/api/v1/app/latest"
        var conn: HttpURLConnection? = null
        return try {
            conn = URL(urlStr).openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 8000
            conn.readTimeout = 10000
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("User-Agent", "Genglou/${currentVersionName(context)} Android")
            val token = Prefs(context).uploadToken
            if (token.isNotEmpty()) conn.setRequestProperty("X-TapClock-Token", token)
            val code = conn.responseCode
            if (code == 404) {
                AppLog.log(context, "UPDATE", "check no release")
                return CheckResult(false, null, "暂未发布任何版本")
            }
            if (code !in 200..299) {
                AppLog.log(context, "UPDATE", "check failed HTTP $code")
                return CheckResult(false, null, "检查失败：HTTP $code")
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val o = JSONObject(body)
            val downloadPath = o.optString("downloadPath", "")
            val fileName = o.optString("fileName", "")
            val downloadUrl = when {
                downloadPath.startsWith("http", ignoreCase = true) -> downloadPath
                downloadPath.startsWith("/") -> base + downloadPath
                downloadPath.isNotEmpty() -> "$base/$downloadPath"
                else -> "$base/api/v1/app/download/$fileName"
            }
            val info = Info(
                versionCode = o.optLong("versionCode", 0L),
                versionName = o.optString("versionName", ""),
                fileName = fileName,
                size = o.optLong("size", 0L),
                sha256 = o.optString("sha256", ""),
                notes = o.optString("notes", ""),
                publishedAt = o.optString("publishedAt", ""),
                downloadUrl = downloadUrl
            )
            AppLog.log(context, "UPDATE", "check ok latest=${info.versionName} (${info.versionCode})")
            CheckResult(true, info, "已获取最新版本")
        } catch (e: Exception) {
            AppLog.log(context, "UPDATE", "check failed: ${e.javaClass.simpleName}: ${e.message}")
            CheckResult(false, null, "检查失败：${e.javaClass.simpleName}")
        } finally {
            conn?.disconnect()
        }
    }

    fun hasUpdate(context: Context, info: Info): Boolean = info.versionCode > currentVersionCode(context)

    fun download(context: Context, info: Info): DownloadResult {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val safeName = if (info.fileName.isNotBlank() && !info.fileName.contains("/") && !info.fileName.contains("..")) {
            info.fileName
        } else {
            "genglou-${info.versionName}.apk"
        }
        val target = File(dir, safeName)
        var conn: HttpURLConnection? = null
        return try {
            conn = URL(info.downloadUrl).openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 10000
            conn.readTimeout = 30000
            conn.setRequestProperty("Accept", "*/*")
            conn.setRequestProperty("User-Agent", "Genglou/${currentVersionName(context)} Android")
            val token = Prefs(context).uploadToken
            if (token.isNotEmpty()) conn.setRequestProperty("X-TapClock-Token", token)
            val code = conn.responseCode
            if (code !in 200..299) {
                AppLog.log(context, "UPDATE", "download failed HTTP $code")
                return DownloadResult(false, null, "下载失败：HTTP $code")
            }
            val tmp = File(dir, "$safeName.part")
            conn.inputStream.use { input ->
                FileOutputStream(tmp).use { out ->
                    input.copyTo(out)
                }
            }
            if (info.sha256.isNotBlank()) {
                val actual = sha256(tmp)
                if (!actual.equals(info.sha256, ignoreCase = true)) {
                    tmp.delete()
                    AppLog.log(context, "UPDATE", "download checksum mismatch")
                    return DownloadResult(false, null, "下载校验失败，请重试")
                }
            }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            AppLog.log(context, "UPDATE", "downloaded ${target.name} size=${target.length()}")
            DownloadResult(true, target, "下载完成")
        } catch (e: Exception) {
            AppLog.log(context, "UPDATE", "download failed: ${e.javaClass.simpleName}: ${e.message}")
            DownloadResult(false, null, "下载失败：${e.javaClass.simpleName}")
        } finally {
            conn?.disconnect()
        }
    }

    /** 返回 null 表示已拉起安装；否则返回提示原因 */
    fun install(context: Context, apk: File): String? {
        if (Build.VERSION.SDK_INT >= 26 && !context.packageManager.canRequestPackageInstalls()) {
            try {
                val intent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}")
                )
                if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
            } catch (e: Exception) {
                // 忽略
            }
            return "请先允许「安装未知应用」，返回后再点「立即更新」"
        }
        return try {
            val uri = ExportFileProvider.uriFor(apk)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            AppLog.log(context, "UPDATE", "install intent started ${apk.name}")
            null
        } catch (e: Exception) {
            "无法启动安装：${e.message}"
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
