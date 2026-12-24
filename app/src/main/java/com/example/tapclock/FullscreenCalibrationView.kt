package com.example.tapclock

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot

/**
 * 全屏 1:1 校准视图：模拟微信支付键盘 / 「完成」按钮直接按整屏坐标绘制，
 * 拖动/缩放它，所见位置就是回归运行时的实际点击位置（归一化坐标相对整屏）。
 */
class FullscreenCalibrationView(
    context: Context,
    val mode: String
) : View(context) {

    companion object {
        const val MODE_KEYPAD = "keypad"
        const val MODE_FINISH = "finish"
    }

    /** 归一化外框（相对整屏 0..1） */
    var rect = RectF()
        set(v) {
            field = v
            invalidate()
        }

    private val density = resources.displayMetrics.density
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF8FAFD.toInt() }
    private val sheetPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val sheetStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFDDE3EA.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }
    private val panelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF2F4F8.toInt() }
    private val keyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val keyStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFE3E7ED.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }
    private val digitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF1F1F1F.toInt()
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        textSize = 22f * density
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF5F6368.toInt()
        textAlign = Paint.Align.CENTER
        textSize = 13f * density
    }
    private val finishBtnPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF2F3F5.toInt() }
    private val finishTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF1F1F1F.toInt()
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        textSize = 17f * density
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1A73E8.toInt() }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
    }
    private val handleTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        textSize = 12f * density
    }

    private var gesture = 0 // 0 none, 1 move, 2 resize
    private var lastX = 0f
    private var lastY = 0f

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawRect(0f, 0f, w, h, bgPaint)
        if (mode == MODE_KEYPAD) {
            // 仿微信支付密码页背景：白色底部面板从约 28% 屏高开始
            val sheetTop = h * 0.28f
            canvas.drawRoundRect(RectF(0f, sheetTop, w, h + 24f * density), 18f * density, 18f * density, sheetPaint)
            canvas.drawRoundRect(RectF(0f, sheetTop, w, h), 18f * density, 18f * density, sheetStroke)
            canvas.drawText("拖动键盘整体移动 · 拖右下角圆点缩放（1:1 贴屏）", w / 2f, 150f * density, hintPaint)
            drawKeypad(canvas, w, h)
        } else {
            canvas.drawText("拖动「完成」移动 · 拖右下角圆点缩放（1:1 贴屏）", w / 2f, 150f * density, hintPaint)
            drawFinish(canvas, w, h)
        }
        // 右下角缩放手柄
        val hx = rect.right * w
        val hy = rect.bottom * h
        canvas.drawCircle(hx, hy, 13f * density, dotPaint)
        canvas.drawCircle(hx, hy, 13f * density, ringPaint)
        canvas.drawText("↘", hx, hy + 4.5f * density, handleTextPaint)
    }

    private fun drawKeypad(canvas: Canvas, w: Float, h: Float) {
        val l = rect.left * w
        val t = rect.top * h
        val r = rect.right * w
        val b = rect.bottom * h
        val panel = RectF(l, t, r, b)
        canvas.drawRoundRect(panel, 10f * density, 10f * density, panelPaint)
        canvas.drawRoundRect(panel, 10f * density, 10f * density, keyStroke)
        val gw = panel.width()
        val gh = panel.height()
        val gap = 3f * density
        val cw = gw / 3f
        val ch = gh / 4f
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
                val cell = RectF(
                    panel.left + c * cw + gap,
                    panel.top + rw * ch + gap,
                    panel.left + (c + 1) * cw - gap,
                    panel.top + (rw + 1) * ch - gap
                )
                canvas.drawRoundRect(cell, 8f * density, 8f * density, keyPaint)
                canvas.drawRoundRect(cell, 8f * density, 8f * density, keyStroke)
                canvas.drawText(lab, cell.centerX(), cell.centerY() + 7.5f * density, digitPaint)
            }
        }
    }

    private fun drawFinish(canvas: Canvas, w: Float, h: Float) {
        val btn = RectF(rect.left * w, rect.top * h, rect.right * w, rect.bottom * h)
        canvas.drawRoundRect(btn, 12f * density, 12f * density, finishBtnPaint)
        canvas.drawRoundRect(btn, 12f * density, 12f * density, keyStroke)
        canvas.drawText("完成", btn.centerX(), btn.centerY() + 6f * density, finishTextPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return false
        val kr = rect
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val leftPx = kr.left * w
                val topPx = kr.top * h
                val rightPx = kr.right * w
                val bottomPx = kr.bottom * h
                val handleDist = hypot(
                    (event.x - rightPx).toDouble(),
                    (event.y - bottomPx).toDouble()
                ).toFloat()
                val inside = event.x >= leftPx - 8f * density && event.x <= rightPx + 22f * density &&
                    event.y >= topPx - 8f * density && event.y <= bottomPx + 22f * density
                gesture = when {
                    handleDist < 34f * density -> 2
                    inside -> 1
                    else -> 0
                }
                if (gesture != 0) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    lastX = event.x
                    lastY = event.y
                    invalidate()
                    return true
                }
                return false
            }

            MotionEvent.ACTION_MOVE -> {
                if (gesture == 0) return false
                if (gesture == 1) {
                    val dx = (event.x - lastX) / w
                    val dy = (event.y - lastY) / h
                    val rw = kr.width()
                    val rh = kr.height()
                    val nl = (kr.left + dx).coerceIn(0f, 1f - rw)
                    val nt = (kr.top + dy).coerceIn(0f, 1f - rh)
                    kr.set(nl, nt, nl + rw, nt + rh)
                    lastX = event.x
                    lastY = event.y
                } else {
                    val minW = if (mode == MODE_KEYPAD) 0.45f else 0.28f
                    val minH = if (mode == MODE_KEYPAD) 0.18f else 0.035f
                    kr.right = (event.x / w).coerceIn(kr.left + minW, 1f)
                    kr.bottom = (event.y / h).coerceIn(kr.top + minH, 1f)
                }
                invalidate()
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (gesture != 0) {
                    gesture = 0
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
