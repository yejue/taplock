package com.example.tapclock

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.view.WindowInsets
import android.view.WindowManager
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/**
 * 回归采集的截图标定：坐标以 0..1 归一化保存，运行时按当前屏幕尺寸映射。
 * 密码页（图3）需要 0-9 九个数字键；完成页（图4）需要「完成」按钮。
 */
object RegressionCalibration {

    /** 坐标预估算法版本：升级后旧版预估会被自动按新版本重新生成 */
    const val POINTS_VERSION = 2

    data class Points(
        val digits: Map<Int, Pair<Float, Float>>,
        val finish: Pair<Float, Float>?
    )

    /** 自动识别失败时的兜底布局，供校准页手动拖动微调 */
    fun defaultPoints(): Points {
        val digits = HashMap<Int, Pair<Float, Float>>()
        val cols = floatArrayOf(0.167f, 0.5f, 0.833f)
        val rows = floatArrayOf(0.675f, 0.755f, 0.834f)
        for (r in 0 until 3) {
            for (c in 0 until 3) {
                digits[r * 3 + c + 1] = cols[c] to rows[r]
            }
        }
        digits[0] = 0.5f to 0.913f
        return Points(digits, 0.5f to 0.885f)
    }

    /**
     * 按屏幕尺寸预估微信支付密码页点击坐标（不依赖截图，依据安卓微信 1080x2400 实拍标定）：
     * 密码键盘 3 列 × 4 行，列中心在 1/6、1/2、5/6 屏宽；
     * 四行中心约在屏高 0.675 / 0.755 / 0.834 / 0.913 处；
     * 「完成」按钮居中，中心距可操作区底部约 90dp。
     */
    fun estimateFromScreen(
        widthPx: Int,
        heightPx: Int,
        density: Float,
        navBottomPx: Int
    ): Points {
        val w = widthPx.coerceAtLeast(1)
        val h = heightPx.coerceAtLeast(1)
        val usableBottom = (heightPx - navBottomPx).coerceAtLeast(1)
        val cols = floatArrayOf(w / 6f, w / 2f, 5f * w / 6f)
        val rowYs = floatArrayOf(0.675f, 0.755f, 0.834f, 0.913f)
        val digits = HashMap<Int, Pair<Float, Float>>()
        for (r in 0 until 3) {
            for (c in 0 until 3) {
                digits[r * 3 + c + 1] = clampNorm(cols[c] / w) to clampNorm(rowYs[r])
            }
        }
        digits[0] = clampNorm(cols[1] / w) to clampNorm(rowYs[3])
        val finishCy = usableBottom - 90f * density
        return Points(digits, clampNorm(0.5f) to clampNorm(finishCy / h))
    }

    private fun clampNorm(v: Float): Float = v.coerceIn(0.02f, 0.98f)

    /** 按当前设备的屏幕尺寸预估坐标 */
    fun estimateForContext(context: Context): Points {
        val dm = context.resources.displayMetrics
        var w = dm.widthPixels
        var h = dm.heightPixels
        var nav = 0
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                val wm = context.getSystemService(WindowManager::class.java)
                val metrics = wm.currentWindowMetrics
                w = metrics.bounds.width()
                h = metrics.bounds.height()
                nav = metrics.windowInsets.getInsets(WindowInsets.Type.navigationBars()).bottom
            }
        } catch (e: Exception) {
            // 用 displayMetrics 兜底
        }
        return estimateFromScreen(w, h, dm.density, nav)
    }

    /** 读取已保存坐标及是否为当前版本 */
    fun peek(prefs: Prefs): Pair<Points?, Boolean> {
        val raw = prefs.regPointsJson
        if (raw.isBlank()) return null to false
        return try {
            val o = JSONObject(raw)
            val version = o.optInt("v", 0)
            val digits = HashMap<Int, Pair<Float, Float>>()
            for (d in 0..9) {
                val arr = o.optJSONArray("d$d") ?: continue
                digits[d] = arr.getDouble(0).toFloat() to arr.getDouble(1).toFloat()
            }
            val fa = o.optJSONArray("finish")
            val finish = if (fa != null && fa.length() >= 2) {
                fa.getDouble(0).toFloat() to fa.getDouble(1).toFloat()
            } else {
                null
            }
            if (digits.size == 10 && finish != null) {
                Points(digits, finish) to (version >= POINTS_VERSION)
            } else {
                null to false
            }
        } catch (e: Exception) {
            null to false
        }
    }

    /**
     * 读取当前坐标；若为空或旧版预估（版本低于 [POINTS_VERSION]），
     * 按当前屏幕尺寸重新预估并覆盖保存，保证升级后位置正确。
     */
    fun load(context: Context, prefs: Prefs): Points {
        val (saved, current) = peek(prefs)
        if (saved != null && current) return saved
        val est = estimateForContext(context)
        save(prefs, est.digits, est.finish)
        return est
    }

    fun save(prefs: Prefs, digits: Map<Int, Pair<Float, Float>>, finish: Pair<Float, Float>?) {
        val o = JSONObject()
        o.put("v", POINTS_VERSION)
        for (d in 0..9) {
            val p = digits[d]
            if (p != null) {
                o.put(
                    "d$d",
                    JSONArray().put(p.first.toDouble()).put(p.second.toDouble())
                )
            }
        }
        if (finish != null) {
            o.put("finish", JSONArray().put(finish.first.toDouble()).put(finish.second.toDouble()))
        }
        prefs.regPointsJson = o.toString()
    }
}

/**
 * 从手动上传的微信支付截图里自动识别点击坐标：
 * - 密码页（图3）：按深色字形投影找到 3×4 键盘的 0-9 键中心；
 * - 完成页（图4）：按底部浅灰按钮块找到「完成」按钮中心。
 */
object ScreenshotAnalyzer {

    private const val SW = 180
    private const val DARK = 110

    private class Grid(val w: Int, val h: Int, val px: IntArray) {
        fun lum(x: Int, y: Int): Int {
            val c = px[y * w + x]
            return (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000
        }
    }

    private fun load(bitmap: Bitmap): Grid {
        val sw = SW
        val sh = (bitmap.height.toFloat() * sw / bitmap.width).toInt().coerceAtLeast(1)
        val small = Bitmap.createScaledBitmap(bitmap, sw, sh, true)
        val px = IntArray(sw * sh)
        small.getPixels(px, 0, sw, 0, 0, sw, sh)
        if (small !== bitmap) small.recycle()
        return Grid(sw, sh, px)
    }

    fun detectPasswordKeypad(bitmap: Bitmap): Map<Int, Pair<Float, Float>> {
        val g = load(bitmap)
        val w = g.w
        val h = g.h
        val topY = (h * 0.60f).toInt()
        val rowCnt = IntArray(h)
        for (y in topY until h) {
            var c = 0
            for (x in 0 until w) if (g.lum(x, y) < DARK) c++
            rowCnt[y] = c
        }
        val bands = ArrayList<IntArray>()
        var start = -1
        var last = -1
        for (y in topY until h) {
            if (rowCnt[y] >= 2) {
                if (start < 0) {
                    start = y
                    last = y
                } else if (y - last <= 3) {
                    last = y
                } else {
                    bands.add(intArrayOf(start, last))
                    start = y
                    last = y
                }
            }
        }
        if (start >= 0) bands.add(intArrayOf(start, last))
        val maxBandH = (h * 0.12f).toInt().coerceAtLeast(4)
        val good = bands.filter { it[1] - it[0] + 1 >= 3 && it[1] - it[0] + 1 <= maxBandH }
        if (good.size < 4) return emptyMap()
        val rows = good.takeLast(4)

        fun clusters(band: IntArray): List<Float> {
            val colCnt = IntArray(w)
            for (y in band[0]..band[1]) {
                for (x in 0 until w) if (g.lum(x, y) < DARK) colCnt[x]++
            }
            val res = ArrayList<Float>()
            var xs = -1
            var xl = -1
            fun flush() {
                if (xs < 0) return
                val width = xl - xs + 1
                if (width in 2..(w / 6)) {
                    var wx = 0f
                    var wt = 0f
                    for (x in xs..xl) {
                        val c = colCnt[x]
                        if (c > 0) {
                            wx += x * c
                            wt += c
                        }
                    }
                    if (wt > 0f) res.add(wx / wt / w)
                }
                xs = -1
                xl = -1
            }
            for (x in 0 until w) {
                if (colCnt[x] > 0) {
                    if (xs < 0) {
                        xs = x
                        xl = x
                    } else if (x - xl <= 2) {
                        xl = x
                    } else {
                        flush()
                        xs = x
                        xl = x
                    }
                }
            }
            flush()
            return res.sorted()
        }

        val out = HashMap<Int, Pair<Float, Float>>()
        for (r in 0 until 3) {
            val cs = clusters(rows[r])
            if (cs.size < 3) return emptyMap()
            val ny = ((rows[r][0] + rows[r][1]) / 2f) / h
            for (c in 0 until 3) {
                out[r * 3 + c + 1] = cs[c] to ny
            }
        }
        val lastCs = clusters(rows[3])
        if (lastCs.isEmpty()) return emptyMap()
        val zero = lastCs.minByOrNull { abs(it - 0.5f) } ?: return emptyMap()
        val ny = ((rows[3][0] + rows[3][1]) / 2f) / h
        out[0] = zero to ny
        return if (out.size == 10) out else emptyMap()
    }

    fun detectFinishButton(bitmap: Bitmap): Pair<Float, Float>? {
        val g = load(bitmap)
        val w = g.w
        val h = g.h
        val topY = (h * 0.65f).toInt()

        fun isGray(p: Int): Boolean {
            val r = Color.red(p)
            val gg = Color.green(p)
            val b = Color.blue(p)
            val mx = maxOf(r, gg, b)
            val mn = minOf(r, gg, b)
            val lum = (r * 299 + gg * 587 + b * 114) / 1000
            return mx - mn <= 14 && lum in 205..252
        }

        val rowCnt = IntArray(h)
        for (y in topY until h) {
            var c = 0
            for (x in 0 until w) if (isGray(g.px[y * w + x])) c++
            rowCnt[y] = c
        }
        var bestStart = -1
        var bestEnd = -1
        var bestScore = 0
        var s = -1
        var l = -1
        fun flush() {
            if (s >= 0) {
                val height = l - s + 1
                val minH = (h * 0.022f).toInt().coerceAtLeast(3)
                if (height in minH..(h * 0.18f).toInt()) {
                    var score = 0
                    for (yy in s..l) score = maxOf(score, rowCnt[yy])
                    if (score > bestScore) {
                        bestScore = score
                        bestStart = s
                        bestEnd = l
                    }
                }
            }
            s = -1
            l = -1
        }
        for (y in topY until h) {
            if (rowCnt[y] >= (w * 0.22f).toInt()) {
                if (s < 0) {
                    s = y
                    l = y
                } else if (y - l <= 4) {
                    l = y
                } else {
                    flush()
                    s = y
                    l = y
                }
            }
        }
        flush()
        if (bestStart < 0) return null

        val colCnt = IntArray(w)
        for (y in bestStart..bestEnd) {
            for (x in 0 until w) {
                if (isGray(g.px[y * w + x])) colCnt[x]++
            }
        }
        var xs = -1
        var xl = -1
        for (x in 0 until w) {
            if (colCnt[x] > 0) {
                if (xs < 0) xs = x
                xl = x
            }
        }
        if (xs < 0) return null
        val nx = ((xs + xl) / 2f) / w
        val ny = ((bestStart + bestEnd) / 2f) / h
        return nx to ny
    }
}
