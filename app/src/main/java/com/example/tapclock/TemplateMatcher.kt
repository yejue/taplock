package com.example.tapclock

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import kotlin.math.sqrt

/**
 * 轻量模板匹配（归一化互相关 NCC）：
 * - 模板图片放在 app/src/main/assets/reg/ 下的 png 文件（取自本机安卓微信截图裁剪）；
 * - 在截屏里滑动匹配，返回最佳位置（0..1 归一化坐标）与置信度；
 * - 不依赖固定坐标，页面内位置变化也能命中；没有模板时调用方回退到比例坐标。
 */
object TemplateMatcher {

    private const val SEARCH_WIDTH = 360
    private const val DEFAULT_THRESHOLD = 0.62f

    data class Match(val nx: Float, val ny: Float, val score: Float)

    fun loadTemplate(context: Context, name: String): Bitmap? {
        return try {
            context.assets.open("reg/$name.png").use { input ->
                BitmapFactory.decodeStream(input)
            }
        } catch (e: Exception) {
            null
        }
    }

    /**
     * 在 [bmp] 的指定区域（0..1 比例）内搜索 [tpl]。
     * 返回模板中心在屏幕上的归一化坐标。
     */
    fun find(
        bmp: Bitmap,
        tpl: Bitmap,
        x0: Float = 0f,
        y0: Float = 0f,
        x1: Float = 1f,
        y1: Float = 1f,
        threshold: Float = DEFAULT_THRESHOLD
    ): Match? {
        if (bmp.width <= 0 || bmp.height <= 0 || tpl.width <= 0 || tpl.height <= 0) return null
        val sw = if (bmp.width > SEARCH_WIDTH) SEARCH_WIDTH else bmp.width
        val scale = sw.toFloat() / bmp.width
        val sh = (bmp.height * scale).toInt().coerceAtLeast(1)
        val tw = (tpl.width * scale).toInt().coerceAtLeast(3)
        val th = (tpl.height * scale).toInt().coerceAtLeast(3)
        if (tw > sw || th > sh) return null

        val smallBmp = Bitmap.createScaledBitmap(bmp, sw, sh, true)
        val smallTpl = Bitmap.createScaledBitmap(tpl, tw, th, true)
        val sPx = IntArray(sw * sh)
        val tPx = IntArray(tw * th)
        smallBmp.getPixels(sPx, 0, sw, 0, 0, sw, sh)
        smallTpl.getPixels(tPx, 0, tw, 0, 0, tw, th)
        if (smallBmp !== bmp) smallBmp.recycle()
        if (smallTpl !== tpl) smallTpl.recycle()

        val sGray = IntArray(sw * sh)
        for (i in sPx.indices) sGray[i] = lum(sPx[i])
        val tGray = IntArray(tw * th)
        var tSum = 0.0
        for (i in tPx.indices) {
            val g = lum(tPx[i])
            tGray[i] = g
            tSum += g
        }
        val tMean = tSum / tGray.size
        var tVar = 0.0
        for (g in tGray) {
            val d = g - tMean
            tVar += d * d
        }
        val tNorm = sqrt(tVar)
        if (tNorm < 1e-3) return null

        val startX = (sw * x0).toInt().coerceIn(0, (sw - tw).coerceAtLeast(0))
        val endX = (sw * x1).toInt().coerceIn(0, sw)
        val startY = (sh * y0).toInt().coerceIn(0, (sh - th).coerceAtLeast(0))
        val endY = (sh * y1).toInt().coerceIn(0, sh)

        var bestScore = -1f
        var bestX = 0
        var bestY = 0
        // 先粗步进 3 像素搜索，再在最佳点附近细化 1 像素
        for (step in intArrayOf(3, 1)) {
            val sx0 = if (step == 1) (bestX - 3).coerceAtLeast(startX) else startX
            val sx1 = if (step == 1) (bestX + 3).coerceAtMost(endX - tw) else endX - tw
            val sy0 = if (step == 1) (bestY - 3).coerceAtLeast(startY) else startY
            val sy1 = if (step == 1) (bestY + 3).coerceAtMost(endY - th) else endY - th
            if (sx1 < sx0 || sy1 < sy0) break
            var y = sy0
            while (y <= sy1) {
                var x = sx0
                while (x <= sx1) {
                    var winSum = 0.0
                    var winVar = 0.0
                    var dot = 0.0
                    var ti = 0
                    for (ty in 0 until th) {
                        val rowBase = (y + ty) * sw + x
                        for (tx in 0 until tw) {
                            val g = sGray[rowBase + tx].toDouble()
                            winSum += g
                            winVar += g * g
                            dot += g * tGray[ti]
                            ti++
                        }
                    }
                    val n = tGray.size.toDouble()
                    val winMean = winSum / n
                    val winVarC = winVar - n * winMean * winMean
                    val winNorm = if (winVarC > 1e-6) sqrt(winVarC) else 0.0
                    if (winNorm > 1e-6) {
                        val cov = dot - n * winMean * tMean
                        val score = (cov / (winNorm * tNorm)).toFloat()
                        if (score > bestScore) {
                            bestScore = score
                            bestX = x
                            bestY = y
                        }
                    }
                    x += step
                }
                y += step
            }
            if (bestScore < 0f) break
        }
        if (bestScore < threshold) return null
        val nx = (bestX + tw / 2f) / sw
        val ny = (bestY + th / 2f) / sh
        return Match(nx, ny, bestScore)
    }

    private fun lum(c: Int): Int =
        (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000
}
