package com.example.tapclock

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * 「云雾缭绕 · 云开见境」入场过渡动画：
 * - [Mode.GATHER]：激活页验证通过后，多层仙雾自四方涌入缭绕并渐显「更 漏」；
 * - [Mode.DISPERSE]：主界面承接满屏云雾，稍作流转后向左右缓缓散开，露出下方界面。
 */
class GateView(context: Context) : View(context) {

    enum class Mode { GATHER, DISPERSE }

    private data class Bank(
        val restX: Float,
        val restY: Float,
        val outDx: Float,
        val outDy: Float,
        val rx: Float,
        val ry: Float,
        val swirlAmp: Float,
        val phase: Float,
        val color: Int
    )

    private val banks = listOf(
        // 底层大团云海
        Bank(0.22f, 0.20f, -0.75f, -0.18f, 0.72f, 0.24f, 0.05f, 0.2f, 0xF2EEF6F9.toInt()),
        Bank(0.78f, 0.24f, 0.75f, -0.14f, 0.74f, 0.25f, 0.05f, 1.5f, 0xF2E5F2F7.toInt()),
        Bank(0.20f, 0.50f, -0.82f, -0.04f, 0.76f, 0.28f, 0.06f, 2.7f, 0xF5FFFFFF.toInt()),
        Bank(0.80f, 0.52f, 0.82f, 0.05f, 0.76f, 0.28f, 0.06f, 4.0f, 0xF5F4FAFC.toInt()),
        Bank(0.26f, 0.80f, -0.72f, 0.20f, 0.74f, 0.26f, 0.05f, 0.9f, 0xF0E6F3F8.toInt()),
        Bank(0.76f, 0.82f, 0.72f, 0.22f, 0.74f, 0.26f, 0.05f, 3.3f, 0xF0EDF6FA.toInt()),
        // 中层青岚流云
        Bank(0.46f, 0.34f, -0.58f, -0.22f, 0.68f, 0.22f, 0.07f, 1.1f, 0xD8D4EAF2.toInt()),
        Bank(0.56f, 0.64f, 0.60f, 0.18f, 0.68f, 0.22f, 0.07f, 2.3f, 0xD8CFE8F1.toInt()),
        Bank(0.36f, 0.48f, -0.68f, 0.06f, 0.62f, 0.20f, 0.06f, 4.8f, 0xE6FFFFFF.toInt()),
        Bank(0.64f, 0.46f, 0.68f, -0.08f, 0.62f, 0.20f, 0.06f, 5.4f, 0xE6FFFFFF.toInt()),
        // 近景细长游雾
        Bank(0.50f, 0.16f, -0.45f, -0.32f, 0.78f, 0.16f, 0.05f, 0.6f, 0xCCFFFFFF.toInt()),
        Bank(0.50f, 0.50f, 0.52f, -0.10f, 0.72f, 0.18f, 0.08f, 3.8f, 0xD9EBF6FA.toInt()),
        Bank(0.48f, 0.88f, 0.46f, 0.30f, 0.78f, 0.18f, 0.05f, 2.0f, 0xCCFFFFFF.toInt())
    )

    private val veilPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cloudPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val motePaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val serifBold = Typeface.create(Typeface.SERIF, Typeface.BOLD)
    private val serifNormal = Typeface.create(Typeface.SERIF, Typeface.NORMAL)

    private val bankShaders = arrayOfNulls<Shader>(banks.size)
    private var veilShader: Shader? = null
    private var glowShader: Shader? = null

    private var mode = Mode.GATHER
    private var progress = 0f
    private var animator: ValueAnimator? = null

    init {
        isClickable = true
        isFocusable = true
        banks.forEachIndexed { i, b ->
            val a = b.color ushr 24
            val rgb = b.color and 0x00FFFFFF
            val mid = ((a * 55 / 100) shl 24) or rgb
            bankShaders[i] = RadialGradient(
                0f, 0f, 1f,
                intArrayOf(b.color, mid, rgb),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        val wf = w.toFloat()
        val hf = h.toFloat()
        veilShader = LinearGradient(
            0f, 0f, 0f, hf,
            intArrayOf(0xFFDFEDF2.toInt(), 0xFFF2F8FA.toInt(), 0xFFD9E9F0.toInt()),
            floatArrayOf(0f, 0.48f, 1f),
            Shader.TileMode.CLAMP
        )
        glowShader = RadialGradient(
            wf * 0.5f, hf * 0.46f, wf * 0.58f,
            intArrayOf(0xB8FFFFFF.toInt(), 0x66C7E8F2.toInt(), 0x00C7E8F2),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    fun start(mode: Mode, onDone: () -> Unit) {
        this.mode = mode
        this.progress = 0f
        animator?.cancel()
        val durationMs = if (mode == Mode.GATHER) 1050L else 1850L
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = LinearInterpolator()
            addUpdateListener {
                progress = it.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false

                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (!cancelled) onDone()
                }
            })
            start()
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }

    private fun smooth(x: Float): Float {
        val c = x.coerceIn(0f, 1f)
        return c * c * (3f - 2f * c)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val veilAlpha: Float
        val spread: Float
        val cloudAlpha: Float
        val textAlpha: Float
        val textLiftDp: Float
        val swirlAngle: Float

        if (mode == Mode.GATHER) {
            val e = smooth(progress)
            veilAlpha = smooth(progress * 1.12f) * 0.96f
            spread = 1f - e
            cloudAlpha = smooth(progress * 1.25f)
            textAlpha = smooth((progress - 0.48f) / 0.52f)
            textLiftDp = (1f - textAlpha) * 14f
            swirlAngle = progress * (PI.toFloat() * 0.65f)
        } else {
            // 0.00..0.22 满雾轻拂；0.22..1.00 云开雾散
            val part = smooth((progress - 0.20f) / 0.80f)
            veilAlpha = (1f - smooth((progress - 0.22f) / 0.62f)) * 0.96f
            spread = part * 1.18f
            cloudAlpha = 1f - smooth((progress - 0.34f) / 0.66f)
            textAlpha = 1f - smooth((progress - 0.18f) / 0.40f)
            textLiftDp = -smooth((progress - 0.18f) / 0.45f) * 18f
            swirlAngle = (PI.toFloat() * 0.65f) + progress * (PI.toFloat() * 0.95f)
        }

        // 1. 柔雾底幕
        if (veilAlpha > 0.005f) {
            veilPaint.shader = veilShader
            veilPaint.alpha = (veilAlpha * 255f).toInt().coerceIn(0, 255)
            canvas.drawRect(0f, 0f, w, h, veilPaint)

            glowPaint.shader = glowShader
            glowPaint.alpha = (veilAlpha * 255f).toInt().coerceIn(0, 255)
            canvas.drawRect(0f, 0f, w, h, glowPaint)
        }

        // 2. 多层流云
        if (cloudAlpha > 0.005f) {
            val scaleBoost = if (mode == Mode.DISPERSE) 1f + spread * 0.18f else 1f
            for (i in banks.indices) {
                val b = banks[i]
                val shader = bankShaders[i] ?: continue
                val swirlX = sin((swirlAngle + b.phase).toDouble()).toFloat() * b.swirlAmp
                val swirlY = cos((swirlAngle * 0.8f + b.phase).toDouble()).toFloat() * (b.swirlAmp * 0.45f)
                val cx = w * (b.restX + b.outDx * spread + swirlX)
                val cy = h * (b.restY + b.outDy * spread + swirlY)
                cloudPaint.shader = shader
                cloudPaint.alpha = (cloudAlpha * 255f).toInt().coerceIn(0, 255)
                canvas.save()
                canvas.translate(cx, cy)
                canvas.scale(w * b.rx * scaleBoost, h * b.ry * scaleBoost)
                canvas.drawCircle(0f, 0f, 1f, cloudPaint)
                canvas.restore()
            }
        }

        // 3. 几缕云间流萤微光
        val moteAlpha = cloudAlpha * 0.7f
        if (moteAlpha > 0.02f) {
            val d = resources.displayMetrics.density
            for (k in 0 until 8) {
                val angle = swirlAngle * 1.1f + k * 0.85f
                val mx = w * (0.18f + 0.64f * ((k * 37 % 10) / 10f) + sin(angle.toDouble()).toFloat() * 0.05f)
                val my = h * (0.24f + 0.52f * ((k * 53 % 10) / 10f) - spread * 0.08f)
                val a = ((0.5f + 0.5f * sin((angle * 1.7f).toDouble()).toFloat()) * moteAlpha * 180f).toInt()
                motePaint.color = (a.coerceIn(0, 200) shl 24) or 0x008FD8E8
                canvas.drawCircle(mx, my, 3.6f * d, motePaint)
                motePaint.color = (a.coerceIn(0, 220) shl 24) or 0x00FFFFFF
                canvas.drawCircle(mx, my, 1.3f * d, motePaint)
            }
        }

        // 4. 云中显字：「更 漏」
        if (textAlpha > 0.01f) {
            val sd = resources.displayMetrics.scaledDensity
            val d = resources.displayMetrics.density
            val cx = w / 2f
            val baseY = h * 0.45f + textLiftDp * d

            textPaint.shader = null
            textPaint.textAlign = Paint.Align.CENTER
            textPaint.typeface = serifBold
            textPaint.textSize = 36f * sd
            textPaint.letterSpacing = 0.45f
            textPaint.color = 0xFF1F3B49.toInt()
            textPaint.alpha = (textAlpha * 235f).toInt().coerceIn(0, 235)
            canvas.drawText("更 漏", cx, baseY, textPaint)

            textPaint.typeface = serifNormal
            textPaint.textSize = 13f * sd
            textPaint.letterSpacing = 0.35f
            textPaint.color = 0xFF537587.toInt()
            textPaint.alpha = (textAlpha * 200f).toInt().coerceIn(0, 200)
            canvas.drawText("云 开 见 境", cx, baseY + 34f * d, textPaint)
        }
    }
}
