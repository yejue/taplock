package com.example.tapclock

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot

/**
 * 截图标定预览：展示上传的截图与自动识别的点击点，拖动圆点可手动微调。
 * 坐标以 0..1 归一化保存。
 */
class CalibrationView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    /** true 显示 0-9 数字键；false 只显示「完成」按钮 */
    var showDigits: Boolean = true
        set(v) {
            field = v
            invalidate()
        }

    var bitmap: Bitmap? = null
        private set

    /** true：显示「模拟微信支付键盘」，可整体拖动移动、拖右下角圆点缩放（仅数字页） */
    var keypadMode: Boolean = false
        set(v) {
            field = v
            if (v) syncKeypadRectFromDigits()
            invalidate()
        }

    /** 没有截图时按手机屏幕宽高比绘制示意预览 */
    var aspectRatio: Float = 2.15f
        set(v) {
            field = if (v > 0.5f && v < 3.5f) v else 2.15f
            requestLayout()
            invalidate()
        }

    private val digits = HashMap<Int, Pair<Float, Float>>()
    private var finish: Pair<Float, Float>? = null
    private var dragging: String? = null
    /** 模拟键盘归一化外框（相对屏幕示意区域 0..1） */
    private var keypadRect: RectF? = null
    /** 0 无手势；1 移动键盘；2 缩放键盘 */
    private var keypadGesture = 0
    private var lastTouchX = 0f
    private var lastTouchY = 0f

    var onChange: (() -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCC1A73E8.toInt() }
    private val schematicFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFF4F7FB.toInt()
        style = Paint.Style.FILL
    }
    private val schematicStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFC4C7C5.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
    }
    private val keypadFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        style = Paint.Style.FILL
    }
    private val keypadStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFDDE3EA.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        color = 0xFF1A73E8.toInt()
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        textSize = 11f * density
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF5F6368.toInt()
        textAlign = Paint.Align.CENTER
        textSize = 13f * density
    }
    private val keyLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF1A73E8.toInt()
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        textSize = 15f * density
    }
    private val handleTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        textSize = 12f * density
    }

    fun setBitmap(bmp: Bitmap?) {
        bitmap = bmp
        requestLayout()
        invalidate()
    }

    fun setDigits(map: Map<Int, Pair<Float, Float>>) {
        digits.clear()
        digits.putAll(map)
        if (keypadMode) syncKeypadRectFromDigits()
        invalidate()
        onChange?.invoke()
    }

    /** 由 0-9 点反推模拟键盘外框（列宽 = 相邻列间距，行高 = 相邻行间距） */
    private fun syncKeypadRectFromDigits() {
        if (digits.size < 10) {
            keypadRect = null
            return
        }
        var minX = 2f
        var maxX = -1f
        var minY = 2f
        var maxY = -1f
        for (p in digits.values) {
            if (p.first < minX) minX = p.first
            if (p.first > maxX) maxX = p.first
            if (p.second < minY) minY = p.second
            if (p.second > maxY) maxY = p.second
        }
        val cw = (maxX - minX) / 2f
        val ch = (maxY - minY) / 3f
        if (cw <= 0f || ch <= 0f) {
            keypadRect = null
            return
        }
        keypadRect = RectF(minX - cw / 2f, minY - ch / 2f, maxX + cw / 2f, maxY + ch / 2f)
    }

    /** 由模拟键盘外框重算 0-9 点击点：3 列 × 4 行等分，点取每格中心 */
    private fun applyKeypadRectToDigits() {
        val kr = keypadRect ?: return
        val w = kr.width()
        val h = kr.height()
        if (w <= 0f || h <= 0f) return
        val cols = floatArrayOf(
            (kr.left + w / 6f).coerceIn(0.02f, 0.98f),
            (kr.left + w / 2f).coerceIn(0.02f, 0.98f),
            (kr.left + 5f * w / 6f).coerceIn(0.02f, 0.98f)
        )
        val rows = floatArrayOf(
            (kr.top + h / 8f).coerceIn(0.02f, 0.98f),
            (kr.top + 3f * h / 8f).coerceIn(0.02f, 0.98f),
            (kr.top + 5f * h / 8f).coerceIn(0.02f, 0.98f),
            (kr.top + 7f * h / 8f).coerceIn(0.02f, 0.98f)
        )
        for (r in 0 until 3) {
            for (c in 0 until 3) {
                digits[r * 3 + c + 1] = cols[c] to rows[r]
            }
        }
        digits[0] = cols[1] to rows[3]
    }

    fun setFinish(p: Pair<Float, Float>?) {
        finish = p
        invalidate()
        onChange?.invoke()
    }

    fun digitsSnapshot(): Map<Int, Pair<Float, Float>> = HashMap(digits)

    fun finishSnapshot(): Pair<Float, Float>? = finish

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val bmp = bitmap
        val aspect = if (bmp != null && bmp.width > 0) {
            bmp.height.toFloat() / bmp.width
        } else {
            aspectRatio
        }
        val h = if (w > 0) {
            (w.toFloat() * aspect).toInt()
                .coerceAtMost((460 * density).toInt())
                .coerceAtLeast((160 * density).toInt())
        } else {
            (160 * density).toInt()
        }
        setMeasuredDimension(w, h)
    }

    private fun imageRect(): RectF {
        val bmp = bitmap
        val aspect = if (bmp != null && bmp.width > 0) {
            bmp.height.toFloat() / bmp.width
        } else {
            aspectRatio
        }
        val vw = width.toFloat()
        val vh = height.toFloat()
        val dw = minOf(vw, vh / aspect)
        val dh = dw * aspect
        val left = (vw - dw) / 2f
        val top = (vh - dh) / 2f
        return RectF(left, top, left + dw, top + dh)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bmp = bitmap
        val r = imageRect()
        if (bmp != null) {
            canvas.drawBitmap(bmp, null, r, bmpPaint)
        } else {
            // 无截图时的示意预览：按屏幕比例画一个线框
            canvas.drawRoundRect(r, 14f * density, 14f * density, schematicFill)
            canvas.drawRoundRect(r, 14f * density, 14f * density, schematicStroke)
        }
        if (showDigits && keypadMode) {
            drawMockKeypad(canvas, r)
            return
        }
        if (bmp == null) {
            if (showDigits) {
                canvas.drawText("示意预览 · 按屏幕尺寸预估 · 可拖动圆点微调", r.centerX(), r.top + 18f * density, hintPaint)
                val pad = r.width() * 0.04f
                val top = r.top + r.height() * 0.63f
                val zone = RectF(r.left + pad, top, r.right - pad, r.bottom - pad)
                canvas.drawRoundRect(zone, 8f * density, 8f * density, keypadFill)
                canvas.drawRoundRect(zone, 8f * density, 8f * density, keypadStroke)
            } else {
                canvas.drawText("示意预览 · 拖动「完」圆点微调", r.centerX(), r.top + 18f * density, hintPaint)
                val cy = finish?.let { r.top + it.second * r.height() } ?: (r.top + r.height() * 0.88f)
                val btn = RectF(
                    r.centerX() - r.width() * 0.26f,
                    cy - r.height() * 0.025f,
                    r.centerX() + r.width() * 0.26f,
                    cy + r.height() * 0.025f
                )
                canvas.drawRoundRect(btn, 10f * density, 10f * density, keypadFill)
                canvas.drawRoundRect(btn, 10f * density, 10f * density, keypadStroke)
            }
        }
        val radius = 9f * density

        fun drawPoint(label: String, p: Pair<Float, Float>, isDragging: Boolean) {
            val x = r.left + p.first * r.width()
            val y = r.top + p.second * r.height()
            canvas.drawCircle(x, y, radius + 2f * density, ringPaint)
            canvas.drawCircle(x, y, radius, dotPaint)
            canvas.drawText(label, x, y + 3.6f * density, textPaint)
            if (isDragging) canvas.drawCircle(x, y, radius + 7f * density, ringPaint)
        }

        if (showDigits) {
            for (d in 0..9) {
                val p = digits[d] ?: continue
                drawPoint(d.toString(), p, dragging == "d$d")
            }
        } else {
            finish?.let { drawPoint("完", it, dragging == "finish") }
        }
    }

    /** 画模拟微信支付键盘（3×4 网格 + 右下角缩放手柄） */
    private fun drawMockKeypad(canvas: Canvas, r: RectF) {
        val kr = keypadRect
        if (kr == null) {
            canvas.drawText("示意预览 · 可拖动圆点微调", r.centerX(), r.top + 18f * density, hintPaint)
            return
        }
        canvas.drawText("拖动键盘整体移动 · 拖右下角圆点缩放", r.centerX(), r.top + 18f * density, hintPaint)
        val panel = RectF(
            r.left + kr.left * r.width(),
            r.top + kr.top * r.height(),
            r.left + kr.right * r.width(),
            r.top + kr.bottom * r.height()
        )
        canvas.drawRoundRect(panel, 10f * density, 10f * density, keypadFill)
        canvas.drawRoundRect(panel, 10f * density, 10f * density, keypadStroke)
        val gw = panel.width()
        val gh = panel.height()
        for (i in 1..2) {
            val x = panel.left + gw * i / 3f
            canvas.drawLine(x, panel.top, x, panel.bottom, keypadStroke)
        }
        for (i in 1..3) {
            val y = panel.top + gh * i / 4f
            canvas.drawLine(panel.left, y, panel.right, y, keypadStroke)
        }
        val labels = arrayOf(
            arrayOf("1", "2", "3"),
            arrayOf("4", "5", "6"),
            arrayOf("7", "8", "9"),
            arrayOf("", "0", "⌫")
        )
        for (rw in 0..3) {
            for (c in 0..2) {
                val lab = labels[rw][c]
                if (lab.isEmpty()) continue
                val cx = panel.left + gw * (c + 0.5f) / 3f
                val cy = panel.top + gh * (rw + 0.5f) / 4f + 5f * density
                canvas.drawText(lab, cx, cy, keyLabelPaint)
            }
        }
        // 右下角缩放手柄
        val hx = panel.right
        val hy = panel.bottom
        canvas.drawCircle(hx, hy, 12f * density, dotPaint)
        canvas.drawCircle(hx, hy, 14f * density, ringPaint)
        canvas.drawText("↘", hx, hy + 4f * density, handleTextPaint)
    }

    private fun nearestKey(x: Float, y: Float): String? {
        val r = imageRect()
        var best: String? = null
        var bestDist = 30f * density
        fun consider(key: String, p: Pair<Float, Float>) {
            val px = r.left + p.first * r.width()
            val py = r.top + p.second * r.height()
            val d = hypot((x - px).toDouble(), (y - py).toDouble()).toFloat()
            if (d < bestDist) {
                bestDist = d
                best = key
            }
        }
        if (showDigits) {
            for (d in 0..9) digits[d]?.let { consider("d$d", it) }
        } else {
            finish?.let { consider("finish", it) }
        }
        return best
    }

    private fun setPosition(key: String, x: Float, y: Float) {
        val r = imageRect()
        if (r.width() <= 0f || r.height() <= 0f) return
        val nx = ((x - r.left) / r.width()).coerceIn(0.02f, 0.98f)
        val ny = ((y - r.top) / r.height()).coerceIn(0.02f, 0.98f)
        if (key == "finish") {
            finish = nx to ny
        } else {
            val d = key.removePrefix("d").toIntOrNull() ?: return
            digits[d] = nx to ny
        }
        onChange?.invoke()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (showDigits && keypadMode) {
            return handleKeypadTouch(event)
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragging = nearestKey(event.x, event.y)
                if (dragging != null) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    invalidate()
                }
                return dragging != null
            }

            MotionEvent.ACTION_MOVE -> {
                val key = dragging ?: return false
                setPosition(key, event.x, event.y)
                invalidate()
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging != null) {
                    dragging = null
                    parent?.requestDisallowInterceptTouchEvent(false)
                    invalidate()
                    return true
                }
            }
        }
        return super.onTouchEvent(event)
    }

    /** 模拟键盘手势：框内拖动整体移动；右下角手柄拖动缩放 */
    private fun handleKeypadTouch(event: MotionEvent): Boolean {
        val kr = keypadRect ?: return false
        val r = imageRect()
        if (r.width() <= 0f || r.height() <= 0f) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val leftPx = r.left + kr.left * r.width()
                val topPx = r.top + kr.top * r.height()
                val rightPx = r.left + kr.right * r.width()
                val bottomPx = r.top + kr.bottom * r.height()
                val handleDist = hypot(
                    (event.x - rightPx).toDouble(),
                    (event.y - bottomPx).toDouble()
                ).toFloat()
                val inside = event.x >= leftPx - 10f * density && event.x <= rightPx + 18f * density &&
                    event.y >= topPx - 10f * density && event.y <= bottomPx + 18f * density
                keypadGesture = when {
                    handleDist < 30f * density -> 2
                    inside -> 1
                    else -> 0
                }
                if (keypadGesture != 0) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    lastTouchX = event.x
                    lastTouchY = event.y
                    invalidate()
                    return true
                }
                return false
            }

            MotionEvent.ACTION_MOVE -> {
                if (keypadGesture == 0) return false
                if (keypadGesture == 1) {
                    val dx = (event.x - lastTouchX) / r.width()
                    val dy = (event.y - lastTouchY) / r.height()
                    val w = kr.width()
                    val h = kr.height()
                    val nl = (kr.left + dx).coerceIn(0f, 1f - w)
                    val nt = (kr.top + dy).coerceIn(0f, 1f - h)
                    kr.set(nl, nt, nl + w, nt + h)
                    lastTouchX = event.x
                    lastTouchY = event.y
                } else {
                    val nr = ((event.x - r.left) / r.width()).coerceIn(kr.left + 0.45f, 1f)
                    val nb = ((event.y - r.top) / r.height()).coerceIn(kr.top + 0.18f, 1f)
                    kr.right = nr
                    kr.bottom = nb
                }
                applyKeypadRectToDigits()
                onChange?.invoke()
                invalidate()
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (keypadGesture != 0) {
                    keypadGesture = 0
                    parent?.requestDisallowInterceptTouchEvent(false)
                    invalidate()
                    return true
                }
                return false
            }
        }
        return false
    }
}
