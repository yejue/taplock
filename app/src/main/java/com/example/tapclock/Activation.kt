package com.example.tapclock

import java.net.HttpURLConnection
import java.net.URL

/**
 * 玄契（激活码）校验。
 * 列表放在仓库 yejue/code 的 codes.txt，一行一个；靠不靠得住由仓库内容决定。
 * 超级玄契写死在本地，断网也能用。
 */
object Activation {

    enum class Result { OK, INVALID, UNREACHABLE }

    private const val SUPER_CODE = "清都云深，坐忘一庭，虚白自明，灵契归真"

    private const val API_URL = "https://api.github.com/repos/yejue/code/contents/codes.txt?ref=main"
    private const val RAW_URL = "https://raw.githubusercontent.com/yejue/code/main/codes.txt"
    private const val CDN_URL = "https://cdn.jsdelivr.net/gh/yejue/code@main/codes.txt"

    /** 去掉空格、中文逗号等所有标点，只留文字和数字 */
    fun normalize(s: String): String = s.filter { it.isLetterOrDigit() }

    fun isSuper(raw: String): Boolean = normalize(raw) == normalize(SUPER_CODE)

    fun validate(raw: String): Result {
        val target = normalize(raw)
        if (target.isEmpty()) return Result.INVALID
        if (isSuper(raw)) return Result.OK

        for (url in listOf(API_URL, RAW_URL, CDN_URL)) {
            val text = fetch(url) ?: continue
            val codes = text.lineSequence()
                .map { normalize(it) }
                .filter { it.isNotEmpty() }
                .toSet()
            return if (codes.contains(target)) Result.OK else Result.INVALID
        }
        return Result.UNREACHABLE
    }

    private fun fetch(url: String): String? {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6000
                readTimeout = 6000
                setRequestProperty("Accept", "application/vnd.github.raw")
                setRequestProperty("User-Agent", "Genglou")
            }
            if (conn.responseCode != 200) return null
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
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
