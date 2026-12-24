package com.example.tapclock

import android.graphics.Bitmap
import android.graphics.Color
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 视觉识别辅助：微信 8.0.81 起无障碍节点被清空，改为截屏 + 像素/OCR 识别。
 * 所有坐标返回 0..1 归一化值，按当前屏幕尺寸换算。
 */
object ScreenVision {

    /** 是否为安全页黑屏（或几乎全黑） */
    fun isBlackFrame(bmp: Bitmap): Boolean {
        val w = bmp.width
        val h = bmp.height
        if (w <= 0 || h <= 0) return true
        var maxL = 0
        val stepX = (w / 12).coerceAtLeast(1)
        val stepY = (h / 20).coerceAtLeast(1)
        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                val c = bmp.getPixel(x, y)
                val l = (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000
                if (l > maxL) maxL = l
                x += stepX
            }
            y += stepY
        }
        return maxL < 24
    }

    /** 归一化矩形（0..1） */
    data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val cx: Float get() = (left + right) / 2f
        val cy: Float get() = (top + bottom) / 2f
        val width: Float get() = right - left
        val height: Float get() = bottom - top
    }

    /** 找转账金额页右下角的微信绿「转账」按钮，返回其归一化外接框；找不到返回 null */
    fun findGreenPayButton(bmp: Bitmap): Box? {
        val w = bmp.width
        val h = bmp.height
        if (w <= 0 || h <= 0) return null
        val sw = 120
        val scale = sw.toFloat() / w
        val sh = (h * scale).toInt().coerceAtLeast(1)
        val small = Bitmap.createScaledBitmap(bmp, sw, sh, true)
        val px = IntArray(sw * sh)
        small.getPixels(px, 0, sw, 0, 0, sw, sh)
        if (small !== bmp) small.recycle()
        val mask = BooleanArray(sw * sh)
        for (i in px.indices) {
            val c = px[i]
            val r = Color.red(c)
            val g = Color.green(c)
            val b = Color.blue(c)
            if (g > 140 && g > r * 1.6f && g > b * 1.4f) mask[i] = true
        }
        val visited = BooleanArray(sw * sh)
        val queue = ArrayDeque<Int>()
        var best: Box? = null
        var bestArea = 0
        val minArea = (sw * sh * 0.012f).toInt()
        for (i in mask.indices) {
            if (!mask[i] || visited[i]) continue
            queue.addLast(i)
            visited[i] = true
            var area = 0
            var minX = sw
            var maxX = 0
            var minY = sh
            var maxY = 0
            while (queue.isNotEmpty()) {
                val cur = queue.removeLast()
                val cx = cur % sw
                val cy = cur / sw
                area++
                if (cx < minX) minX = cx
                if (cx > maxX) maxX = cx
                if (cy < minY) minY = cy
                if (cy > maxY) maxY = cy
                if (cx > 0) {
                    val ni = cy * sw + cx - 1
                    if (mask[ni] && !visited[ni]) { visited[ni] = true; queue.addLast(ni) }
                }
                if (cx < sw - 1) {
                    val ni = cy * sw + cx + 1
                    if (mask[ni] && !visited[ni]) { visited[ni] = true; queue.addLast(ni) }
                }
                if (cy > 0) {
                    val ni = (cy - 1) * sw + cx
                    if (mask[ni] && !visited[ni]) { visited[ni] = true; queue.addLast(ni) }
                }
                if (cy < sh - 1) {
                    val ni = (cy + 1) * sw + cx
                    if (mask[ni] && !visited[ni]) { visited[ni] = true; queue.addLast(ni) }
                }
            }
            if (area < minArea) continue
            // 只在右半屏、下半屏寻找
            if (minX < sw * 0.55f || minY < sh * 0.45f) continue
            if (area > bestArea) {
                bestArea = area
                best = Box(
                    minX.toFloat() / sw,
                    minY.toFloat() / sh,
                    (maxX + 1).toFloat() / sw,
                    (maxY + 1).toFloat() / sh
                )
            }
        }
        return best
    }

    /** 转账金额页特征：存在大片微信绿「转账」按钮 */
    fun hasGreenPayButton(bmp: Bitmap): Boolean = findGreenPayButton(bmp) != null

    /** 底部是否有深色提示条（如系统相册访问提示/Toast），会挡住键盘最下一行 */
    fun hasBottomOverlay(bmp: Bitmap): Boolean {
        val w = bmp.width
        val h = bmp.height
        if (w <= 0 || h <= 0) return false
        val y0 = (h * 0.87f).toInt()
        val y1 = (h * 0.945f).toInt()
        var dark = 0
        var total = 0
        var y = y0
        while (y < y1) {
            var x = (w * 0.06f).toInt()
            val xe = (w * 0.94f).toInt()
            while (x < xe) {
                val c = bmp.getPixel(x, y)
                val l = (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000
                if (l < 150) dark++
                total++
                x += 6
            }
            y += 4
        }
        return total > 0 && dark * 100 / total >= 18
    }

    /** 点开「+」面板后的特征：中下部出现大片纯白面板 */
    fun isPlusPanelOpen(bmp: Bitmap): Boolean {
        val w = bmp.width
        val h = bmp.height
        val y0 = (h * 0.78f).toInt()
        val y1 = (h * 0.86f).toInt()
        var white = 0
        var total = 0
        val stepX = (w / 60).coerceAtLeast(2)
        val stepY = ((y1 - y0) / 12).coerceAtLeast(2)
        var y = y0
        while (y < y1) {
            var x = (w * 0.08f).toInt()
            val xEnd = (w * 0.92f).toInt()
            while (x < xEnd) {
                val c = bmp.getPixel(x, y)
                val l = (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000
                if (l >= 250) white++
                total++
                x += stepX
            }
            y += stepY
        }
        return total > 0 && white * 100 / total >= 72
    }

    /** 找到聊天页里最靠下的一枚橙色转账气泡中心（归一化坐标）；找不到返回 null */
    fun findLatestOrangeBubble(bmp: Bitmap): Pair<Float, Float>? {
        val w = bmp.width
        val h = bmp.height
        if (w <= 0 || h <= 0) return null
        val sw = 120
        val scale = sw.toFloat() / w
        val sh = (h * scale).toInt().coerceAtLeast(1)
        val small = Bitmap.createScaledBitmap(bmp, sw, sh, true)
        val px = IntArray(sw * sh)
        small.getPixels(px, 0, sw, 0, 0, sw, sh)
        if (small !== bmp) small.recycle()
        val mask = BooleanArray(sw * sh)
        for (i in px.indices) {
            val c = px[i]
            val r = Color.red(c)
            val g = Color.green(c)
            val b = Color.blue(c)
            // 微信转账气泡橙（#FA9D3B 附近）
            if (r >= 215 && g in 120..200 && b <= 110) mask[i] = true
        }
        val visited = BooleanArray(sw * sh)
        var best: FloatArray? = null
        val queue = ArrayDeque<Int>()
        for (i in mask.indices) {
            if (!mask[i] || visited[i]) continue
            queue.addLast(i)
            visited[i] = true
            var area = 0
            var minX = sw
            var maxX = 0
            var minY = sh
            var maxY = 0
            while (queue.isNotEmpty()) {
                val cur = queue.removeLast()
                val cx = cur % sw
                val cy = cur / sw
                area++
                if (cx < minX) minX = cx
                if (cx > maxX) maxX = cx
                if (cy < minY) minY = cy
                if (cy > maxY) maxY = cy
                if (cx > 0) {
                    val ni = cy * sw + cx - 1
                    if (mask[ni] && !visited[ni]) { visited[ni] = true; queue.addLast(ni) }
                }
                if (cx < sw - 1) {
                    val ni = cy * sw + cx + 1
                    if (mask[ni] && !visited[ni]) { visited[ni] = true; queue.addLast(ni) }
                }
                if (cy > 0) {
                    val ni = (cy - 1) * sw + cx
                    if (mask[ni] && !visited[ni]) { visited[ni] = true; queue.addLast(ni) }
                }
                if (cy < sh - 1) {
                    val ni = (cy + 1) * sw + cx
                    if (mask[ni] && !visited[ni]) { visited[ni] = true; queue.addLast(ni) }
                }
            }
            val bw = maxX - minX + 1
            val bh = maxY - minY + 1
            if (bw >= sw * 0.22f && bh >= sh * 0.045f && area >= 40) {
                val ncx = (minX + maxX) / 2f / sw
                val ncy = (minY + maxY) / 2f / sh
                if (best == null || ncy > best!![1]) {
                    best = floatArrayOf(ncx, ncy, area.toFloat())
                }
            }
        }
        val b = best ?: return null
        return b[0] to b[1]
    }
}

/** 离线中文 OCR（ML Kit 打包模型），用于读取转账详情页的时间文本 */
object ScreenOcr {

    private val recognizer by lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }

    fun recognize(bitmap: Bitmap): String {
        val latch = CountDownLatch(1)
        var text = ""
        try {
            recognizer.process(InputImage.fromBitmap(bitmap, 0))
                .addOnSuccessListener { text = it.text }
                .addOnCompleteListener { latch.countDown() }
        } catch (e: Exception) {
            latch.countDown()
        }
        try {
            latch.await(4, TimeUnit.SECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        return text
    }
}
