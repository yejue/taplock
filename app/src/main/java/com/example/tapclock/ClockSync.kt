package com.example.tapclock

import android.content.Context
import android.os.SystemClock
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.TimeZone

/**
 * 标准时间校准：NTP 优先（多次采样取最短 RTT），HTTP Date 头兜底。
 * 用「锚点（标准 UTC + 单调时钟）」保存，系统时间中途跳变不影响推算。
 */
class ClockSync(context: Context) {

    companion object {
        private const val NTP_EPOCH_OFFSET_MS = 2208988800000L
        private const val NTP_TIMEOUT_MS = 2000
        private const val HTTP_TIMEOUT_MS = 5000
        private const val TARGET_SAMPLES = 5

        private val NTP_HOSTS = listOf("ntp.aliyun.com", "ntp.ntsc.ac.cn", "time.apple.com")
        private val HTTP_URLS = listOf("https://www.qq.com/", "https://mp.weixin.qq.com/")

        private val BEIJING = ZoneId.of("Asia/Shanghai")
        private val HMS_MS = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")

        /** 以北京时间（UTC+8）格式化时间戳 */
        fun formatTime(epochMs: Long): String =
            Instant.ofEpochMilli(epochMs).atZone(BEIJING).toLocalTime().format(HMS_MS)
    }

    data class Result(val ok: Boolean, val source: String, val rttMs: Long, val message: String)

    private data class Sample(val anchorUtcMs: Long, val elapsedNs: Long, val rttNanos: Long)

    private val prefs = Prefs(context.applicationContext)

    val calibrated: Boolean
        get() = prefs.clockUtcMs > 0L && prefs.clockElapsedNs > 0L

    fun nowUtcMs(): Long {
        if (!calibrated) return System.currentTimeMillis()
        val delta = SystemClock.elapsedRealtimeNanos() - prefs.clockElapsedNs
        return prefs.clockUtcMs + delta / 1_000_000L
    }

    fun offsetMs(): Long = nowUtcMs() - System.currentTimeMillis()

    /** 目标时间按北京时间解释，取下一个不早于当前北京时间的时刻（UTC 毫秒） */
    fun nextOccurrenceUtcMs(target: LocalTime): Long {
        val nowZ = Instant.ofEpochMilli(nowUtcMs()).atZone(BEIJING)
        var candidate: ZonedDateTime = nowZ.with(target)
        if (!candidate.isAfter(nowZ)) candidate = candidate.plusDays(1)
        return candidate.toInstant().toEpochMilli()
    }

    /** 把标准 UTC 时刻换算成单调时钟 elapsedRealtimeNanos，用于无漂移等待 */
    fun elapsedNanosForUtc(utcMs: Long): Long {
        if (!calibrated) {
            val deltaNs = (utcMs - System.currentTimeMillis()) * 1_000_000L
            return SystemClock.elapsedRealtimeNanos() + deltaNs
        }
        return prefs.clockElapsedNs + (utcMs - prefs.clockUtcMs) * 1_000_000L
    }

    fun source(): String = if (calibrated) prefs.clockSource.ifEmpty { "NTP" } else "未校准"

    fun rttMs(): Long = prefs.clockRttMs

    fun calibratedAgoMs(): Long {
        val c = prefs.clockCalibElapsedNs
        if (c <= 0L) return Long.MAX_VALUE
        val d = (SystemClock.elapsedRealtimeNanos() - c) / 1_000_000L
        return if (d < 0L) 0L else d
    }

    @Synchronized
    fun calibrate(): Result {
        val bestNtp = collectNtpSamples().minByOrNull { it.rttNanos }
        if (bestNtp != null) {
            save(bestNtp, "NTP")
            return Result(true, "NTP", bestNtp.rttNanos / 1_000_000L, "已校准")
        }
        for (url in HTTP_URLS) {
            val sample = httpSample(url) ?: continue
            save(sample, "HTTP")
            return Result(true, "HTTP", sample.rttNanos / 1_000_000L, "已校准（HTTP 兜底）")
        }
        return Result(false, "", 0L, "校准失败，请检查网络后重试")
    }

    private fun save(sample: Sample, source: String) {
        prefs.saveClockAnchor(
            utcMs = sample.anchorUtcMs,
            elapsedNs = sample.elapsedNs,
            source = source,
            rttMs = sample.rttNanos / 1_000_000L,
            calibElapsedNs = SystemClock.elapsedRealtimeNanos()
        )
    }

    // ---------------- NTP ----------------

    private fun collectNtpSamples(): List<Sample> {
        val samples = ArrayList<Sample>()
        var firstGoodHost: String? = null
        for (host in NTP_HOSTS) {
            if (samples.size >= TARGET_SAMPLES) break
            val s = ntpSample(host)
            if (s != null) {
                samples.add(s)
                if (firstGoodHost == null) firstGoodHost = host
            }
        }
        if (samples.isNotEmpty() && samples.size < TARGET_SAMPLES) {
            val host = firstGoodHost ?: return samples
            var guard = 0
            while (samples.size < TARGET_SAMPLES && guard < 4) {
                guard++
                ntpSample(host)?.let { samples.add(it) }
            }
        }
        return samples
    }

    private fun ntpSample(host: String): Sample? {
        var socket: DatagramSocket? = null
        try {
            socket = DatagramSocket()
            socket.soTimeout = NTP_TIMEOUT_MS
            val address = InetAddress.getByName(host)

            val req = ByteArray(48)
            req[0] = 0x1B
            writeNtpTimestamp(req, 40, System.currentTimeMillis())

            val e0 = SystemClock.elapsedRealtimeNanos()
            socket.send(DatagramPacket(req, req.size, address, 123))

            val resp = ByteArray(48)
            socket.receive(DatagramPacket(resp, resp.size))
            val e1 = SystemClock.elapsedRealtimeNanos()

            val mode = resp[0].toInt() and 0x07
            val stratum = resp[1].toInt() and 0xFF
            if (mode != 4 || stratum == 0 || stratum > 15) return null

            val t2 = readNtpTimestamp(resp, 32)
            val t3 = readNtpTimestamp(resp, 40)
            if (t2 <= 0L || t3 <= 0L) return null

            val rttNanos = e1 - e0
            val rttMs = rttNanos / 1_000_000.0
            val t4 = System.currentTimeMillis().toDouble()
            val t1 = t4 - rttMs
            val offset = ((t2 - t1) + (t3 - t4)) / 2.0
            val anchor = Math.round(t4 + offset)
            return Sample(anchor, e1, rttNanos)
        } catch (e: Exception) {
            return null
        } finally {
            try {
                socket?.close()
            } catch (e: Exception) {
                // 忽略
            }
        }
    }

    private fun readNtpTimestamp(buf: ByteArray, off: Int): Long {
        val secs = readUInt32(buf, off)
        val frac = readUInt32(buf, off + 4)
        if (secs == 0L && frac == 0L) return -1L
        val ms = secs * 1000L + ((frac * 1000L) ushr 32)
        return ms - NTP_EPOCH_OFFSET_MS
    }

    private fun writeNtpTimestamp(buf: ByteArray, off: Int, epochMs: Long) {
        val ntpMs = epochMs + NTP_EPOCH_OFFSET_MS
        val secs = ntpMs / 1000L
        val ms = ntpMs % 1000L
        putUInt32(buf, off, secs)
        putUInt32(buf, off + 4, (ms shl 32) / 1000L)
    }

    private fun readUInt32(buf: ByteArray, off: Int): Long =
        ((buf[off].toLong() and 0xFF) shl 24) or
            ((buf[off + 1].toLong() and 0xFF) shl 16) or
            ((buf[off + 2].toLong() and 0xFF) shl 8) or
            (buf[off + 3].toLong() and 0xFF)

    private fun putUInt32(buf: ByteArray, off: Int, value: Long) {
        buf[off] = (value ushr 24).toByte()
        buf[off + 1] = (value ushr 16).toByte()
        buf[off + 2] = (value ushr 8).toByte()
        buf[off + 3] = value.toByte()
    }

    // ---------------- HTTP Date 兜底 ----------------

    private fun httpSample(urlStr: String): Sample? {
        var conn: HttpURLConnection? = null
        try {
            val url = URL(urlStr)
            conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = HTTP_TIMEOUT_MS
            conn.readTimeout = HTTP_TIMEOUT_MS
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "Genglou")

            val e0 = SystemClock.elapsedRealtimeNanos()
            val code = conn.responseCode
            val e1 = SystemClock.elapsedRealtimeNanos()
            if (code !in 200..399) return null

            val date = conn.getHeaderField("Date") ?: return null
            val fmt = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US)
            fmt.timeZone = TimeZone.getTimeZone("GMT")
            val serverMs = fmt.parse(date)?.time ?: return null

            val rttNanos = e1 - e0
            val anchor = serverMs + rttNanos / 2_000_000L
            return Sample(anchor, e1, rttNanos)
        } catch (e: Exception) {
            return null
        } finally {
            try {
                conn?.disconnect()
            } catch (e: Exception) {
                // 忽略
            }
        }
    }
}
