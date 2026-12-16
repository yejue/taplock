package com.example.tapclock

import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

object TimeUtils {

    private val F_HMS_MS = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")
    private val PATTERN = Regex("""^(\d{1,2}):(\d{1,2})(?::(\d{1,2})(?:\.(\d{1,3}))?)?$""")

    /** 解析 "HH:mm" / "HH:mm:ss" / "HH:mm:ss.SSS"，失败返回 null */
    fun parse(input: String): LocalTime? {
        val s = input.trim().replace('：', ':')
        val m = PATTERN.find(s) ?: return null
        val h = m.groupValues[1].toInt()
        val mi = m.groupValues[2].toInt()
        val se = m.groupValues[3].ifEmpty { "0" }.toInt()
        val frac = m.groupValues[4]
        val ms = if (frac.isEmpty()) 0 else frac.padEnd(3, '0').toInt()
        if (h > 23 || mi > 59 || se > 59) return null
        return LocalTime.of(h, mi, se, ms * 1_000_000)
    }

    fun normalize(t: LocalTime): String = t.format(F_HMS_MS)

    /** 下一个不早于当前时刻的目标时间（已过则顺延到明天） */
    fun nextOccurrence(t: LocalTime): ZonedDateTime {
        val now = ZonedDateTime.now()
        var candidate = now.with(t)
        if (!candidate.isAfter(now)) candidate = candidate.plusDays(1)
        return candidate
    }

    fun text(epochMs: Long): String =
        Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()).toLocalTime().format(F_HMS_MS)
}
