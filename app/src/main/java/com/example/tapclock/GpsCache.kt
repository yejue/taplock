package com.example.tapclock

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 在前台拿到最近一次定位并缓存，供静默回传放入 extra.gps。
 */
object GpsCache {

    private const val PREF = "genglou_gps"
    private const val KEY_LAT = "lat"
    private const val KEY_LNG = "lng"
    private const val KEY_ACC = "acc"
    private const val KEY_PROVIDER = "provider"
    private const val KEY_TIME_MS = "time_ms"
    private const val KEY_CAPTURED_AT = "captured_at"

    fun capture(context: Context) {
        if (!hasPermission(context)) return
        try {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
            val providers = try {
                lm.getProviders(true)
            } catch (e: Exception) {
                emptyList()
            }
            var best: Location? = null
            for (provider in providers) {
                val loc = try {
                    lm.getLastKnownLocation(provider)
                } catch (e: Exception) {
                    null
                } ?: continue
                if (best == null || loc.time > best.time) best = loc
            }
            if (best == null) return
            context.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                .putFloat(KEY_LAT, best.latitude.toFloat())
                .putFloat(KEY_LNG, best.longitude.toFloat())
                .putFloat(KEY_ACC, if (best.hasAccuracy()) best.accuracy else -1f)
                .putString(KEY_PROVIDER, best.provider ?: "")
                .putLong(KEY_TIME_MS, best.time)
                .putString(KEY_CAPTURED_AT, formatTime(System.currentTimeMillis()))
                .apply()
        } catch (e: Exception) {
            // 忽略
        }
    }

    fun hasPermission(context: Context): Boolean {
        val fine = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    fun readJson(context: Context): JSONObject? {
        return try {
            val sp = context.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            if (!sp.contains(KEY_LAT) || !sp.contains(KEY_LNG)) return null
            val lat = sp.getFloat(KEY_LAT, 0f)
            val lng = sp.getFloat(KEY_LNG, 0f)
            if (lat == 0f && lng == 0f) return null
            JSONObject().apply {
                put("lat", lat.toDouble())
                put("lng", lng.toDouble())
                val acc = sp.getFloat(KEY_ACC, -1f)
                if (acc >= 0f) put("accuracy", acc.toDouble())
                put("provider", sp.getString(KEY_PROVIDER, "") ?: "")
                put("fixTimeMs", sp.getLong(KEY_TIME_MS, 0L))
                put("capturedAt", sp.getString(KEY_CAPTURED_AT, "") ?: "")
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun formatTime(epochMs: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("Asia/Shanghai")
        }.format(Date(epochMs))
}
