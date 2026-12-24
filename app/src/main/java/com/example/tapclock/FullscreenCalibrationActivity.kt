package com.example.tapclock

import android.app.Activity
import android.graphics.Color
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * 全屏 1:1 校准页：直接把模拟微信支付键盘或「完成」按钮贴在整屏上，
 * 拖动整体移动、拖右下角手柄缩放，保存后即成为回归采集的真实点击坐标。
 */
class FullscreenCalibrationActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var calView: FullscreenCalibrationView
    private var mode = FullscreenCalibrationView.MODE_KEYPAD

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        mode = intent.getStringExtra(EXTRA_MODE) ?: FullscreenCalibrationView.MODE_KEYPAD
        setupFullscreen()

        val root = FrameLayout(this)
        calView = FullscreenCalibrationView(this, mode)
        root.addView(
            calView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        // 顶部操作条（悬浮在整屏校准层之上）
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val btnBack = makePillButton("‹ 返回", 0xFFFFFFFF.toInt(), 0xFF1F1F1F.toInt())
        btnBack.setOnClickListener { finish() }
        val tvTitle = TextView(this).apply {
            text = if (mode == FullscreenCalibrationView.MODE_KEYPAD) "校准支付密码键盘" else "校准「完成」按钮"
            textSize = 15f
            setTextColor(0xFF1F1F1F.toInt())
            gravity = Gravity.CENTER
        }
        val btnSave = makePillButton("保存", 0xFF1A73E8.toInt(), Color.WHITE)
        btnSave.setOnClickListener { saveCalibration() }
        bar.addView(btnBack)
        bar.addView(
            tvTitle,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(8)
                marginEnd = dp(8)
            }
        )
        bar.addView(btnSave)
        root.addView(
            bar,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            ).apply {
                marginStart = dp(12)
                marginEnd = dp(12)
                topMargin = dp(38)
            }
        )
        setContentView(root)
        initRect()
    }

    private fun setupFullscreen() {
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or
                View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }

    private fun makePillButton(text: String, bg: Int, fg: Int): TextView {
        val tv = TextView(this)
        tv.text = text
        tv.textSize = 14f
        tv.setTextColor(fg)
        tv.gravity = Gravity.CENTER
        tv.setPadding(dp(14), dp(7), dp(14), dp(7))
        val d = GradientDrawable()
        d.shape = GradientDrawable.RECTANGLE
        d.cornerRadius = dp(20).toFloat()
        d.setColor(bg)
        d.setStroke(dp(1), 0xFFDDE3EA.toInt())
        tv.background = d
        return tv
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    /** 按当前保存/预估的点反推模拟外框，画在整屏对应位置 */
    private fun initRect() {
        val pts = RegressionCalibration.load(this, prefs)
        if (mode == FullscreenCalibrationView.MODE_KEYPAD) {
            var minX = 2f
            var maxX = -1f
            var minY = 2f
            var maxY = -1f
            for (p in pts.digits.values) {
                if (p.first < minX) minX = p.first
                if (p.first > maxX) maxX = p.first
                if (p.second < minY) minY = p.second
                if (p.second > maxY) maxY = p.second
            }
            val cw = (maxX - minX) / 2f
            val ch = (maxY - minY) / 3f
            var l = minX - cw / 2f
            var t = minY - ch / 2f
            var r = maxX + cw / 2f
            var b = maxY + ch / 2f
            l = l.coerceIn(0f, 1f)
            t = t.coerceIn(0f, 1f)
            r = r.coerceIn(l + 0.3f, 1f)
            b = b.coerceIn(t + 0.1f, 1f)
            calView.rect = RectF(l, t, r, b)
        } else {
            val f = pts.finish ?: (0.5f to 0.885f)
            val rw = 0.5f
            val rh = 0.06f
            val l = (f.first - rw / 2f).coerceIn(0f, 1f - rw)
            val t = (f.second - rh / 2f).coerceIn(0f, 1f - rh)
            calView.rect = RectF(l, t, l + rw, t + rh)
        }
    }

    private fun saveCalibration() {
        val kr = calView.rect
        val pts = RegressionCalibration.load(this, prefs)
        val digits = HashMap<Int, Pair<Float, Float>>(pts.digits)
        var finish = pts.finish ?: (0.5f to 0.885f)
        if (mode == FullscreenCalibrationView.MODE_KEYPAD) {
            val w = kr.width()
            val h = kr.height()
            if (w <= 0f || h <= 0f) {
                toast("键盘区域无效，请重新调整")
                return
            }
            val cols = floatArrayOf(
                (kr.left + w / 6f).coerceIn(0.01f, 0.99f),
                (kr.left + w / 2f).coerceIn(0.01f, 0.99f),
                (kr.left + 5f * w / 6f).coerceIn(0.01f, 0.99f)
            )
            val rows = floatArrayOf(
                (kr.top + h / 8f).coerceIn(0.01f, 0.99f),
                (kr.top + 3f * h / 8f).coerceIn(0.01f, 0.99f),
                (kr.top + 5f * h / 8f).coerceIn(0.01f, 0.99f),
                (kr.top + 7f * h / 8f).coerceIn(0.01f, 0.99f)
            )
            for (r in 0 until 3) {
                for (c in 0 until 3) {
                    digits[r * 3 + c + 1] = cols[c] to rows[r]
                }
            }
            digits[0] = cols[1] to rows[3]
            RegressionCalibration.save(prefs, digits, finish)
            prefs.regPasswordShot = ""
            AppLog.log(this, "REG_CONFIG", "fullscreen keypad saved")
        } else {
            finish = kr.centerX().coerceIn(0.01f, 0.99f) to kr.centerY().coerceIn(0.01f, 0.99f)
            RegressionCalibration.save(prefs, digits, finish)
            prefs.regFinishShot = ""
            AppLog.log(this, "REG_CONFIG", "fullscreen finish saved")
        }
        toast("已保存全屏校准")
        setResult(RESULT_OK)
        finish()
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    companion object {
        const val EXTRA_MODE = "mode"
    }
}
