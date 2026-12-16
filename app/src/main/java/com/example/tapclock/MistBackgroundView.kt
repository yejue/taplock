package com.example.tapclock

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Q 感上清 · 蜀山云岚动态背景：
 * 天光青白、远峰道宫剪影意象、多层圆润浮云与柔雾、山间灵动仙泉与荡漾涟漪。
 */
class MistBackgroundView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private data class MistSpec(
        val baseX: Float,
        val baseY: Float,
        val rx: Float,
        val ry: Float,
        val speed: Float,
        val driftY: Float,
        val phase: Float,
        val color: Int
    )

    private data class QCloudSpec(
        val baseX: Float,
        val baseY: Float,
        val sizeDp: Float,
        val driftX: Float,
        val phase: Float,
        val alpha: Int,
        val tint: Int
    )

    private data class MoteSpec(
        val x: Float,
        val startY: Float,
        val rise: Float,
        val radiusDp: Float,
        val cycles: Int,
        val phase: Float
    )

    private val mists = listOf(
        MistSpec(0.18f, 0.16f, 0.56f, 0.12f, 0.06f, 0.010f, 0.2f, 0x9EFFFFFF.toInt()),
        MistSpec(0.78f, 0.23f, 0.58f, 0.13f, -0.05f, 0.009f, 1.8f, 0x8CE3F5F8.toInt()),
        MistSpec(0.42f, 0.42f, 0.66f, 0.13f, 0.04f, 0.011f, 3.1f, 0x72FFFFFF.toInt()),
        MistSpec(0.84f, 0.62f, 0.58f, 0.14f, -0.06f, 0.010f, 4.4f, 0x80D5EFF4.toInt()),
        MistSpec(0.16f, 0.74f, 0.64f, 0.15f, 0.07f, 0.012f, 0.9f, 0x9EEAF7FA.toInt()),
        MistSpec(0.62f, 0.85f, 0.68f, 0.14f, -0.04f, 0.008f, 2.6f, 0x99F3FBFC.toInt()),
        MistSpec(0.28f, 0.94f, 0.70f, 0.13f, 0.05f, 0.007f, 5.1f, 0x8CFFFFFF.toInt())
    )

    // 几朵圆润可爱的 Q 感浮云，在不同深度缓缓游弋
    private val qClouds = listOf(
        QCloudSpec(0.18f, 0.11f, 34f, 0.045f, 0.4f, 190, 0xFFFFFFFF.toInt()),
        QCloudSpec(0.63f, 0.19f, 28f, -0.038f, 2.1f, 165, 0xFFF2FBFC.toInt()),
        QCloudSpec(0.88f, 0.36f, 30f, -0.042f, 3.9f, 145, 0xFFEBF7FA.toInt()),
        QCloudSpec(0.14f, 0.58f, 36f, 0.050f, 1.3f, 150, 0xFFF4FBFC.toInt()),
        QCloudSpec(0.82f, 0.77f, 40f, -0.046f, 4.8f, 175, 0xFFFFFFFF.toInt())
    )

    // 仙泉与云间缓缓升起的灵气微珠
    private val motes = listOf(
        MoteSpec(0.66f, 0.91f, 0.16f, 2.2f, 2, 0.05f),
        MoteSpec(0.71f, 0.88f, 0.18f, 1.7f, 2, 0.38f),
        MoteSpec(0.58f, 0.93f, 0.15f, 2.0f, 2, 0.68f),
        MoteSpec(0.36f, 0.94f, 0.14f, 1.8f, 2, 0.22f),
        MoteSpec(0.24f, 0.74f, 0.12f, 1.6f, 1, 0.45f),
        MoteSpec(0.79f, 0.24f, 0.10f, 1.5f, 1, 0.15f),
        MoteSpec(0.45f, 0.36f, 0.11f, 1.4f, 1, 0.75f)
    )

    private val skyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mountainPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val palacePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mistPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val qCloudPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val springPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val motePaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val palacePeak = Path()
    private val mountainFar = Path()
    private val mountainMid = Path()
    private val mountainNear = Path()
    private val springStream = Path()
    private val springHighlight = Path()
    private val tmpPath = Path()
    private val rippleRect = RectF()
    private val cloudRect = RectF()

    private var palacePeakShader: Shader? = null
    private var mountainFarShader: Shader? = null
    private var mountainMidShader: Shader? = null
    private var mountainNearShader: Shader? = null
    private var poolShader: Shader? = null
    private var poolGlowShader: Shader? = null
    private var streamShader: Shader? = null
    private val mistShaders = arrayOfNulls<Shader>(mists.size)

    private var t = 0f
    private var animator: ValueAnimator? = null

    init {
        mists.forEachIndexed { index, spec ->
            val midColor = (spec.color and 0x00FFFFFF) or (((spec.color ushr 24) / 2) shl 24)
            mistShaders[index] = RadialGradient(
                0f, 0f, 1f,
                intArrayOf(spec.color, midColor, 0x00FFFFFF),
                floatArrayOf(0f, 0.48f, 1f),
                Shader.TileMode.CLAMP
            )
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        val wf = w.toFloat()
        val hf = h.toFloat()

        skyPaint.shader = LinearGradient(
            0f, 0f, 0f, hf,
            intArrayOf(0xFFDDF1F6.toInt(), 0xFFF2FAFC.toInt(), 0xFFE3F3F7.toInt(), 0xFFCBE8F0.toInt()),
            floatArrayOf(0f, 0.38f, 0.76f, 1f),
            Shader.TileMode.CLAMP
        )

        haloPaint.shader = RadialGradient(
            wf * 0.78f, hf * 0.11f, wf * 0.56f,
            intArrayOf(0xCCFFFFFF.toInt(), 0x55DDF5FA.toInt(), 0x00DDF5FA),
            floatArrayOf(0f, 0.46f, 1f),
            Shader.TileMode.CLAMP
        )

        // 右上云端远峰（托起道宫暗示意象）
        palacePeak.reset()
        palacePeak.moveTo(wf * 0.52f, hf * 0.30f)
        palacePeak.cubicTo(wf * 0.62f, hf * 0.25f, wf * 0.70f, hf * 0.165f, wf * 0.79f, hf * 0.162f)
        palacePeak.cubicTo(wf * 0.87f, hf * 0.160f, wf * 0.93f, hf * 0.21f, wf, hf * 0.24f)
        palacePeak.lineTo(wf, hf * 0.32f)
        palacePeak.lineTo(wf * 0.52f, hf * 0.32f)
        palacePeak.close()
        palacePeakShader = LinearGradient(
            0f, hf * 0.15f, 0f, hf * 0.30f,
            intArrayOf(0x364D8296, 0x164D8296, 0x004D8296),
            floatArrayOf(0f, 0.58f, 1f),
            Shader.TileMode.CLAMP
        )

        // 远、中、近三叠柔和青黛山峦
        buildMountain(mountainFar, wf, hf, 0.68f, 0.57f, 0.64f, 0.55f, 0.66f)
        mountainFarShader = LinearGradient(
            0f, hf * 0.54f, 0f, hf * 0.84f,
            intArrayOf(0x28568FA1, 0x12568FA1, 0x00568FA1),
            floatArrayOf(0f, 0.58f, 1f),
            Shader.TileMode.CLAMP
        )

        buildMountain(mountainMid, wf, hf, 0.77f, 0.67f, 0.74f, 0.65f, 0.75f)
        mountainMidShader = LinearGradient(
            0f, hf * 0.65f, 0f, hf * 0.92f,
            intArrayOf(0x2E3B788B, 0x163B788B, 0x003B788B),
            floatArrayOf(0f, 0.60f, 1f),
            Shader.TileMode.CLAMP
        )

        // 近景左右圆润仙崖，中间留出仙泉玉池
        mountainNear.reset()
        mountainNear.moveTo(0f, hf)
        mountainNear.lineTo(0f, hf * 0.82f)
        mountainNear.cubicTo(wf * 0.12f, hf * 0.80f, wf * 0.22f, hf * 0.85f, wf * 0.34f, hf * 0.89f)
        mountainNear.cubicTo(wf * 0.48f, hf * 0.92f, wf * 0.66f, hf * 0.91f, wf * 0.80f, hf * 0.85f)
        mountainNear.cubicTo(wf * 0.89f, hf * 0.81f, wf * 0.95f, hf * 0.81f, wf, hf * 0.83f)
        mountainNear.lineTo(wf, hf)
        mountainNear.close()
        mountainNearShader = LinearGradient(
            0f, hf * 0.80f, 0f, hf,
            intArrayOf(0x2B2F6E82, 0x142F6E82, 0x082F6E82),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )

        // 仙泉溪瀑：自中景山崖曲折垂落汇入底部玉池
        springStream.reset()
        springStream.moveTo(wf * 0.72f, hf * 0.685f)
        springStream.cubicTo(wf * 0.68f, hf * 0.74f, wf * 0.73f, hf * 0.79f, wf * 0.65f, hf * 0.885f)
        springStream.lineTo(wf * 0.695f, hf * 0.885f)
        springStream.cubicTo(wf * 0.76f, hf * 0.795f, wf * 0.71f, hf * 0.74f, wf * 0.742f, hf * 0.685f)
        springStream.close()

        springHighlight.reset()
        springHighlight.moveTo(wf * 0.731f, hf * 0.69f)
        springHighlight.cubicTo(wf * 0.696f, hf * 0.74f, wf * 0.742f, hf * 0.79f, wf * 0.672f, hf * 0.885f)

        streamShader = LinearGradient(
            0f, hf * 0.68f, 0f, hf * 0.89f,
            intArrayOf(0x00FFFFFF, 0x88DFF9FC.toInt(), 0xB89EE7F0.toInt(), 0x667ADAE8),
            floatArrayOf(0f, 0.25f, 0.75f, 1f),
            Shader.TileMode.CLAMP
        )

        // 底部仙泉玉池底色与中央灵光
        poolShader = LinearGradient(
            0f, hf * 0.86f, 0f, hf,
            intArrayOf(0x008BDCE6, 0x487AD7E4, 0x7A66C9DA, 0x8F8EDEEB.toInt()),
            floatArrayOf(0f, 0.28f, 0.72f, 1f),
            Shader.TileMode.CLAMP
        )
        poolGlowShader = RadialGradient(
            wf * 0.67f, hf * 0.905f, wf * 0.44f,
            intArrayOf(0x88E5FCFF.toInt(), 0x4888E0EC, 0x0088E0EC),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    private fun buildMountain(
        path: Path,
        w: Float,
        h: Float,
        leftY: Float,
        peak1Y: Float,
        valleyY: Float,
        peak2Y: Float,
        rightY: Float
    ) {
        path.reset()
        path.moveTo(0f, h)
        path.lineTo(0f, h * leftY)
        path.cubicTo(w * 0.14f, h * (leftY - 0.03f), w * 0.24f, h * peak1Y, w * 0.36f, h * (peak1Y + 0.01f))
        path.cubicTo(w * 0.47f, h * (valleyY + 0.02f), w * 0.56f, h * valleyY, w * 0.70f, h * peak2Y)
        path.cubicTo(w * 0.82f, h * (peak2Y + 0.02f), w * 0.91f, h * (rightY - 0.02f), w, h * rightY)
        path.lineTo(w, h)
        path.close()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startDrift()
    }

    override fun onDetachedFromWindow() {
        stopDrift()
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) startDrift() else stopDrift()
    }

    private fun startDrift() {
        if (animator?.isRunning == true) return
        animator = ValueAnimator.ofFloat(0f, (2.0 * PI).toFloat()).apply {
            duration = 28000L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                t = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun stopDrift() {
        animator?.cancel()
        animator = null
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val d = resources.displayMetrics.density
        val u = (t / (2.0 * PI)).toFloat()

        // 1. 天光与清月微晕
        canvas.drawRect(0f, 0f, w, h, skyPaint)
        canvas.drawRect(0f, 0f, w, h, haloPaint)

        // 清月一轮（柔白微光，隐于右上天际）
        palacePaint.shader = null
        palacePaint.style = Paint.Style.FILL
        palacePaint.color = 0x70FFFFFF
        canvas.drawCircle(w * 0.81f, h * 0.095f, 22f * d, palacePaint)
        palacePaint.color = 0xB8FFFFFF.toInt()
        canvas.drawCircle(w * 0.81f, h * 0.095f, 15f * d, palacePaint)

        // 2. 远处仙峰 + 道宫暗示意象（重檐飞角剪影 + 一点微灯）
        mountainPaint.shader = palacePeakShader
        canvas.drawPath(palacePeak, mountainPaint)
        drawDistantPalace(canvas, w * 0.79f, h * 0.163f, d, 1.0f)

        // 轻雾缭绕道宫山脚
        drawMist(canvas, 0, w, h)
        drawQCloud(canvas, 0, w, h, d)
        drawMist(canvas, 1, w, h)
        drawQCloud(canvas, 1, w, h, d)

        // 3. 远山（左侧暗藏一处小亭意象）+ 中层流云
        mountainPaint.shader = mountainFarShader
        canvas.drawPath(mountainFar, mountainPaint)
        drawDistantPavilion(canvas, w * 0.34f, h * 0.585f, d)

        drawMist(canvas, 2, w, h)
        drawQCloud(canvas, 2, w, h, d)

        // 4. 中景山峦 + 仙泉飞流
        mountainPaint.shader = mountainMidShader
        canvas.drawPath(mountainMid, mountainPaint)

        springPaint.style = Paint.Style.FILL
        springPaint.shader = streamShader
        canvas.drawPath(springStream, springPaint)
        springPaint.shader = null
        springPaint.style = Paint.Style.STROKE
        springPaint.strokeWidth = 1.4f * d
        springPaint.color = 0xA8FFFFFF.toInt()
        canvas.drawPath(springHighlight, springPaint)

        drawMist(canvas, 3, w, h)
        drawQCloud(canvas, 3, w, h, d)
        drawMist(canvas, 4, w, h)

        // 5. 近景圆润山岸 + 底部仙泉玉池
        mountainPaint.shader = mountainNearShader
        canvas.drawPath(mountainNear, mountainPaint)

        springPaint.style = Paint.Style.FILL
        springPaint.shader = poolShader
        canvas.drawRect(0f, h * 0.86f, w, h, springPaint)
        springPaint.shader = poolGlowShader
        canvas.drawRect(0f, h * 0.82f, w, h, springPaint)
        springPaint.shader = null

        // 仙泉涟漪（两组同心椭圆柔波缓缓荡开）
        drawSpringRipples(canvas, w * 0.67f, h * 0.905f, w * 0.22f, h * 0.036f, u, 0.0f, d)
        drawSpringRipples(canvas, w * 0.30f, h * 0.935f, w * 0.17f, h * 0.028f, u, 0.45f, d)

        // 6. 前景游云低霭
        drawMist(canvas, 5, w, h)
        drawQCloud(canvas, 4, w, h, d)
        drawMist(canvas, 6, w, h)

        // 7. 泉雾与云间灵气微珠
        for (m in motes) {
            val p = (u * m.cycles + m.phase) % 1f
            val alpha = (sin(p * PI) * 150.0).toInt().coerceIn(0, 165)
            val mx = w * (m.x + sin((t + m.phase * 6.28f).toDouble()).toFloat() * 0.018f)
            val my = h * (m.startY - m.rise * p)
            motePaint.color = (alpha shl 24) or 0x008AE0EC
            canvas.drawCircle(mx, my, m.radiusDp * d * 2.2f, motePaint)
            motePaint.color = ((alpha + 65).coerceAtMost(235) shl 24) or 0x00FFFFFF
            canvas.drawCircle(mx, my, m.radiusDp * d * 0.72f, motePaint)
        }
    }

    /**
     * 远峰上的小道宫剪影：重檐翘角 + 宝顶 + 一点暖玉微灯，似隐似现。
     */
    private fun drawDistantPalace(canvas: Canvas, cx: Float, baseY: Float, d: Float, scale: Float) {
        val s = d * scale
        palacePaint.shader = null
        palacePaint.style = Paint.Style.FILL
        palacePaint.color = 0x5642758A

        // 底座石阶
        canvas.drawRoundRect(cx - 23f * s, baseY - 3f * s, cx + 23f * s, baseY + 3f * s, 2f * s, 2f * s, palacePaint)

        // 殿身
        canvas.drawRect(cx - 14f * s, baseY - 13f * s, cx + 14f * s, baseY - 2f * s, palacePaint)

        // 下层飞檐（优雅上翘）
        tmpPath.reset()
        tmpPath.moveTo(cx - 25f * s, baseY - 12f * s)
        tmpPath.quadTo(cx - 16f * s, baseY - 14f * s, cx - 12f * s, baseY - 19f * s)
        tmpPath.lineTo(cx + 12f * s, baseY - 19f * s)
        tmpPath.quadTo(cx + 16f * s, baseY - 14f * s, cx + 25f * s, baseY - 12f * s)
        tmpPath.quadTo(cx, baseY - 10.5f * s, cx - 25f * s, baseY - 12f * s)
        tmpPath.close()
        canvas.drawPath(tmpPath, palacePaint)

        // 上层重阁
        canvas.drawRect(cx - 8.5f * s, baseY - 25f * s, cx + 8.5f * s, baseY - 18.5f * s, palacePaint)

        // 上层翘檐与宝顶
        tmpPath.reset()
        tmpPath.moveTo(cx - 17f * s, baseY - 23.5f * s)
        tmpPath.quadTo(cx - 7f * s, baseY - 26f * s, cx, baseY - 33f * s)
        tmpPath.quadTo(cx + 7f * s, baseY - 26f * s, cx + 17f * s, baseY - 23.5f * s)
        tmpPath.quadTo(cx, baseY - 22.5f * s, cx - 17f * s, baseY - 23.5f * s)
        tmpPath.close()
        canvas.drawPath(tmpPath, palacePaint)
        canvas.drawCircle(cx, baseY - 34.5f * s, 1.5f * s, palacePaint)

        // 侧旁小配亭（增加道宫群落层次）
        palacePaint.color = 0x3E42758A
        val sideX = cx - 27f * s
        val sideY = baseY + 5f * s
        canvas.drawRect(sideX - 5f * s, sideY - 7f * s, sideX + 5f * s, sideY, palacePaint)
        tmpPath.reset()
        tmpPath.moveTo(sideX - 10f * s, sideY - 6.5f * s)
        tmpPath.quadTo(sideX - 3f * s, sideY - 9f * s, sideX, sideY - 13f * s)
        tmpPath.quadTo(sideX + 3f * s, sideY - 9f * s, sideX + 10f * s, sideY - 6.5f * s)
        tmpPath.close()
        canvas.drawPath(tmpPath, palacePaint)

        // 殿门一点柔和灵灯（微微呼吸）
        val breath = (0.65f + 0.35f * sin((t * 3f).toDouble()).toFloat())
        palacePaint.color = ((breath * 145f).toInt() shl 24) or 0x00FFF2C6
        canvas.drawCircle(cx, baseY - 6.8f * s, 4.2f * s, palacePaint)
        palacePaint.color = ((breath * 230f).toInt() shl 24) or 0x00FFFFFF
        canvas.drawCircle(cx, baseY - 6.8f * s, 1.5f * s, palacePaint)
    }

    /** 左侧远岫的一座微缩观云亭剪影 */
    private fun drawDistantPavilion(canvas: Canvas, cx: Float, baseY: Float, d: Float) {
        palacePaint.shader = null
        palacePaint.style = Paint.Style.FILL
        palacePaint.color = 0x34487C8F
        canvas.drawRect(cx - 5.5f * d, baseY - 7f * d, cx + 5.5f * d, baseY, palacePaint)
        tmpPath.reset()
        tmpPath.moveTo(cx - 11f * d, baseY - 6.5f * d)
        tmpPath.quadTo(cx - 3.5f * d, baseY - 9.5f * d, cx, baseY - 14.5f * d)
        tmpPath.quadTo(cx + 3.5f * d, baseY - 9.5f * d, cx + 11f * d, baseY - 6.5f * d)
        tmpPath.close()
        canvas.drawPath(tmpPath, palacePaint)
    }

    /** 仙泉玉池的同心涟漪 */
    private fun drawSpringRipples(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        maxRx: Float,
        maxRy: Float,
        u: Float,
        baseOffset: Float,
        d: Float
    ) {
        ripplePaint.strokeWidth = 1.25f * d
        for (k in 0 until 3) {
            val p = (u * 3f + baseOffset + k / 3f) % 1f
            val rx = maxRx * (0.14f + 0.86f * p)
            val ry = maxRy * (0.14f + 0.86f * p)
            val alpha = (sin(p * PI) * (1f - p * 0.45f) * 145.0).toInt().coerceIn(0, 150)
            ripplePaint.color = (alpha shl 24) or 0x00FFFFFF
            rippleRect.set(cx - rx, cy - ry, cx + rx, cy + ry)
            canvas.drawOval(rippleRect, ripplePaint)
        }
    }

    /** Q 感圆润浮云（多圆柔和叠合） */
    private fun drawQCloud(canvas: Canvas, index: Int, w: Float, h: Float, d: Float) {
        val c = qClouds[index]
        val cx = w * (c.baseX + sin((t + c.phase).toDouble()).toFloat() * c.driftX)
        val cy = h * (c.baseY + cos((t * 2f + c.phase).toDouble()).toFloat() * 0.005f)
        val s = c.sizeDp * d

        qCloudPaint.shader = null
        qCloudPaint.style = Paint.Style.FILL
        qCloudPaint.color = (c.alpha shl 24) or (c.tint and 0x00FFFFFF)

        // 圆润三瓣云 + 柔平云底
        cloudRect.set(cx - s * 0.85f, cy - s * 0.14f, cx + s * 0.85f, cy + s * 0.24f)
        canvas.drawRoundRect(cloudRect, s * 0.19f, s * 0.19f, qCloudPaint)
        canvas.drawCircle(cx - s * 0.38f, cy - s * 0.08f, s * 0.30f, qCloudPaint)
        canvas.drawCircle(cx + s * 0.02f, cy - s * 0.22f, s * 0.38f, qCloudPaint)
        canvas.drawCircle(cx + s * 0.44f, cy - s * 0.04f, s * 0.27f, qCloudPaint)
    }

    private fun drawMist(canvas: Canvas, index: Int, w: Float, h: Float) {
        val c = mists[index]
        val shader = mistShaders[index] ?: return
        val cx = w * (c.baseX + sin((t + c.phase).toDouble()).toFloat() * c.speed)
        val cy = h * (c.baseY + sin((t * 2f + c.phase).toDouble()).toFloat() * c.driftY)
        mistPaint.shader = shader
        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(w * c.rx, h * c.ry)
        canvas.drawCircle(0f, 0f, 1f, mistPaint)
        canvas.restore()
    }
}
