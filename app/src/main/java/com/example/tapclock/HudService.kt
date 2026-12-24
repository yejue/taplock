package com.example.tapclock

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.NumberPicker
import android.widget.TextView
import android.widget.Toast
import java.time.LocalTime
import java.util.Locale
import kotlin.math.abs

/**
 * 前台服务：显示 iOS 风格悬浮卡片 + 坐标拾取 + 毫秒级定时调度 + 触发手势。
 * 卡片可直接改时间、开始/停止。
 */
class HudService : Service() {

    companion object {
        const val ACTION_START = "com.example.tapclock.START"
        const val ACTION_STOP = "com.example.tapclock.STOP"

        private const val CHANNEL_ID = "tapclock_hud"
        private const val NOTIF_ID = 1001
        private const val TAP_DURATION_MS = 30L
        private const val HUD_WIDTH_DP = 244

        fun start(ctx: Context, action: String) {
            val intent = Intent(ctx, HudService::class.java).setAction(action)
            ctx.startForegroundService(intent)
        }
    }

    private lateinit var wm: WindowManager
    private lateinit var prefs: Prefs
    private lateinit var clockSync: ClockSync
    private val main = Handler(Looper.getMainLooper())

    private var hud: LinearLayout? = null
    private var clockView: TextView? = null
    private var statusView: TextView? = null
    private var infoView: TextView? = null
    private var targetView: TextView? = null
    private var actionButton: Button? = null
    private var markerView: MarkerView? = null
    private var pickerView: View? = null
    private var timeEditor: View? = null
    private var verdictRow: View? = null
    private var regTestButton: Button? = null
    private var regStartButton: Button? = null
    private var regressionRunner: RegressionRunner? = null

    private data class TestAttempt(
        val target: String,
        val delayMs: Long,
        val actualTimeMs: Long,
        val tempC: Float?,
        val speedBaseline: NetSpeed.Sample? = null,
        val networkSpeed: String? = null,
        val networkType: String? = null,
        val networkName: String? = null
    )

    @Volatile
    private var pendingAttempt: TestAttempt? = null

    @Volatile
    private var fireAt = 0L

    @Volatile
    private var running = false

    @Volatile
    private var generation = 0

    @Volatile
    private var statusLine = "待启动"

    /** 点了开始但还没有坐标，拾取完成后自动续上 */
    @Volatile
    private var pendingStart = false

    private var worker: Thread? = null

    private val ticker = object : Runnable {
        override fun run() {
            updateHud()
            main.postDelayed(this, 40L)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        prefs = Prefs(this)
        clockSync = ClockSync(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundCompat()

        when (intent?.action) {
            ACTION_STOP -> {
                stopEverything()
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_START -> {
                showHud()
                if (!prefs.regressionEnabled) startScheduling()
            }

            else -> {
                if (hud == null) {
                    showHud()
                    if (!prefs.regressionEnabled) startScheduling()
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        stopEverything()
        super.onDestroy()
    }

    // ---------------- 前台通知 ----------------

    private fun startForegroundCompat() {
        ensureChannel()
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun ensureChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(CHANNEL_ID, "更漏悬浮窗", NotificationManager.IMPORTANCE_LOW)
            channel.setShowBadge(false)
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val pi = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("更漏")
            .setContentText("观时运行中")
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    // ---------------- 悬浮卡片 ----------------

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun openMainApp() {
        try {
            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                )
            }
            startActivity(intent)
            AppLog.log(this, "HUD", "open main app")
        } catch (e: Exception) {
            Toast.makeText(this, "无法打开更漏：${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showHud() {
        val existing = hud
        if (existing != null) {
            existing.visibility = View.VISIBLE
            addMarker()
            main.removeCallbacks(ticker)
            main.post(ticker)
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            statusLine = "缺少悬浮窗权限"
            return
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_hud_card)
            setPadding(dp(15), dp(11), dp(15), dp(12))
        }

        val clock = TextView(this).apply {
            text = "--:--:--.---"
            setTextColor(0xFF1F1F1F.toInt())
            textSize = 19f
            typeface = Typeface.create("monospace", Typeface.NORMAL)
        }
        val close = TextView(this).apply {
            text = "✕"
            setTextColor(0xFF5F6368.toInt())
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(4), dp(2), dp(4))
            setOnClickListener {
                stopEverything()
                stopSelf()
            }
        }
        val openApp = TextView(this).apply {
            text = "↩"
            contentDescription = "返回更漏"
            setTextColor(0xFF5F6368.toInt())
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(4), dp(6), dp(4))
            setOnClickListener { openMainApp() }
        }
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topRow.addView(clock, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        topRow.addView(openApp, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        topRow.addView(close, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val status = TextView(this).apply {
            setTextColor(0xFF5F6368.toInt())
            textSize = 11f
        }
        val info = TextView(this).apply {
            setTextColor(0xFF5F6368.toInt())
            textSize = 11f
            setLineSpacing(dp(2).toFloat(), 1f)
        }
        val target = TextView(this).apply {
            setTextColor(0xFF1F1F1F.toInt())
            textSize = 11f
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(0, dp(6), 0, 0)
            isClickable = true
            isFocusable = false
            setOnClickListener { if (!prefs.regressionEnabled) showTimeEditor() }
        }
        clockView = clock
        statusView = status
        infoView = info
        targetView = target

        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        if (prefs.regressionEnabled) {
            val testBtn = hudButton("测试", false) { startRegression(true) }
            val startBtn = hudButton("开始", true) { onRegressionPrimary() }
            regTestButton = testBtn
            regStartButton = startBtn
            buttons.addView(
                testBtn,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(5) }
            )
            buttons.addView(
                startBtn,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(5) }
            )
        } else {
            val pickButton = hudButton("拾取", false) { startPicking() }
            val action = hudButton("开始", true) { toggleAction() }
            actionButton = action
            buttons.addView(
                pickButton,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(5) }
            )
            buttons.addView(
                action,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(5) }
            )
        }

        val verdict = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
        }
        val okBtn = hudButton("√", true) { markTestResult(true) }
        val failBtn = hudButton("x", false) { markTestResult(false) }
        verdict.addView(
            okBtn,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(5) }
        )
        verdict.addView(
            failBtn,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(5) }
        )
        verdictRow = verdict

        card.addView(topRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        card.addView(status, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(1) })
        card.addView(info, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        card.addView(target, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        card.addView(buttons, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        card.addView(verdict, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })

        val lp = WindowManager.LayoutParams(
            dp(HUD_WIDTH_DP),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(14)
            y = dp(110)
        }

        card.setOnTouchListener(makeDragListener(card, lp) {
            if (!prefs.regressionEnabled) showTimeEditor()
        })

        try {
            wm.addView(card, lp)
        } catch (e: Exception) {
            statusLine = "悬浮窗添加失败：${e.message}"
            return
        }
        hud = card
        addMarker()
        updateActionButton()
        main.removeCallbacks(ticker)
        main.post(ticker)
    }

    /** 卡片可拖动；没拖动就是点了一下，用来改时间。按钮 / ✕ 仍然正常点击 */
    private fun makeDragListener(
        view: View,
        lp: WindowManager.LayoutParams,
        onTap: () -> Unit
    ): View.OnTouchListener {
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        var maxX = 0
        var maxY = 0

        return View.OnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = lp.x
                    startY = lp.y
                    dragging = false
                    val bounds = screenBounds()
                    maxX = bounds.width() - dp(56)
                    maxY = bounds.height() - dp(96)
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop)) dragging = true
                    if (dragging) {
                        lp.x = (startX + dx.toInt()).coerceIn(-dp(170), maxX)
                        lp.y = (startY + dy.toInt()).coerceIn(0, maxY)
                        try {
                            wm.updateViewLayout(view, lp)
                        } catch (e: Exception) {
                            // 忽略
                        }
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (!dragging) onTap()
                    true
                }

                else -> true
            }
        }
    }

    private fun hudButton(label: String, primary: Boolean, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            letterSpacing = 0.02f
            isAllCaps = false
            setTextColor(if (primary) 0xFFFFFFFF.toInt() else 0xFF1F1F1F.toInt())
            setBackgroundResource(if (primary) R.drawable.bg_hud_btn_primary else R.drawable.bg_hud_btn_secondary)
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setPadding(0, dp(8), 0, dp(8))
            stateListAnimator = null
            setOnClickListener { onClick() }
        }

    private fun addMarker() {
        if (markerView != null) return
        if (!Settings.canDrawOverlays(this)) return
        val mv = MarkerView(this)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START }
        try {
            wm.addView(mv, lp)
            markerView = mv
        } catch (e: Exception) {
            // 忽略：标记只是辅助显示
        }
    }

    private fun setHudTouchable(touchable: Boolean) {
        val v = hud ?: return
        val lp = v.layoutParams as? WindowManager.LayoutParams ?: return
        lp.flags = if (touchable) {
            lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        } else {
            lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        try {
            wm.updateViewLayout(v, lp)
        } catch (e: Exception) {
            // 忽略
        }
    }

    private fun updateHud() {
        val now = clockSync.nowUtcMs()
        clockView?.text = ClockSync.formatTime(now)
        statusView?.let {
            it.text = "● $statusLine"
            it.setTextColor(statusColor())
        }
        infoView?.text = buildInfo()
        targetView?.text = buildTarget(now)
        if (!prefs.testMode) pendingAttempt = null
        verdictRow?.visibility =
            if (!prefs.regressionEnabled && prefs.testMode && pendingAttempt != null) View.VISIBLE else View.GONE
        updateActionButton()
        updateRegressionButtons()
        markerView?.invalidate()
    }

    private fun updateRegressionButtons() {
        if (!prefs.regressionEnabled) return
        val runner = regressionRunner
        val isRunning = runner?.running == true
        regTestButton?.isEnabled = !isRunning
        regTestButton?.alpha = if (isRunning) 0.45f else 1f
        val b = regStartButton ?: return
        val label = if (isRunning) "停止" else "开始"
        if (b.text.toString() != label) {
            b.text = label
            b.setBackgroundResource(if (isRunning) R.drawable.bg_hud_btn_secondary else R.drawable.bg_hud_btn_primary)
        }
    }

    private fun onRegressionPrimary() {
        val runner = regressionRunner
        if (runner != null && runner.running) {
            runner.stop()
            statusLine = "正在停止…"
            updateHud()
            return
        }
        startRegression(false)
    }

    private fun startRegression(test: Boolean) {
        if (ClickAccessibilityService.instance == null) {
            statusLine = "无障碍服务未连接"
            updateHud()
            return
        }
        if (!clockSync.calibrated) {
            statusLine = "时钟未校准"
            updateHud()
            return
        }
        if (regressionRunner == null) {
            regressionRunner = RegressionRunner(this, prefs, clockSync) { msg ->
                main.post {
                    statusLine = msg
                    updateHud()
                }
            }
        }
        // 回归运行时把悬浮窗停靠到左上角，避免遮挡聊天内容、金额与详情页文字（否则会干扰截图识别/OCR）
        hud?.let { v ->
            val lp = v.layoutParams as? WindowManager.LayoutParams
            if (lp != null) {
                lp.x = dp(6)
                lp.y = dp(36)
                try {
                    wm.updateViewLayout(v, lp)
                } catch (e: Exception) {
                    // 忽略
                }
            }
        }
        regressionRunner?.start(test)
        updateHud()
    }

    private fun updateActionButton() {
        val b = actionButton ?: return
        val label = if (running) "停止" else "开始"
        if (b.text.toString() != label) {
            b.text = label
            b.setBackgroundResource(if (running) R.drawable.bg_hud_btn_secondary else R.drawable.bg_hud_btn_primary)
        }
    }

    private fun statusColor(): Int = when {
        running || regressionRunner?.running == true || statusLine.startsWith("第 ") ->
            0xFF1A73E8.toInt()
        statusLine.startsWith("已执行") || statusLine.contains("√") -> 0xFF1E8E3E.toInt()
        statusLine.contains("失败") ||
            statusLine.contains("拒绝") ||
            statusLine.contains("未连接") ||
            statusLine.contains("错误") ||
            statusLine.contains("缺少") ||
            statusLine.contains("中断") ||
            statusLine.contains("未校准") ||
            statusLine.contains("未完成") -> 0xFFD93025.toInt()
        else -> 0xFF5F6368.toInt()
    }

    private fun buildInfo(): String {
        if (prefs.regressionEnabled) {
            val runner = regressionRunner
            val delay = runner?.currentDelayMs ?: prefs.regStartDelayMs
            val sb = StringBuilder("回归采集 · 提前 ").append(delay).append("ms")
            if (runner != null && runner.currentRound > 0) {
                sb.append(" · 第 ").append(runner.currentRound).append(" 轮")
            }
            return sb.toString()
        }
        val sb = StringBuilder()
        val action = prefs.action
        sb.append(action.label)
        if (action == ActionType.TAP) {
            if (prefs.hasCoord) {
                sb.append(" (").append(prefs.x.toInt()).append(", ").append(prefs.y.toInt()).append(")")
            }
        } else {
            sb.append(" ").append(prefs.swipeDist).append("px / ").append(prefs.swipeMs).append("ms")
        }
        sb.append("  ·  提前 ").append(prefs.delayMs).append("ms")
        return sb.toString()
    }

    private fun buildTarget(now: Long): String {
        if (prefs.regressionEnabled) {
            val t = regressionRunner?.currentTargetText.orEmpty()
            return if (t.isNotEmpty()) "目标 $t" else "目标 进入密码页后自动设定"
        }
        val t = TimeUtils.parse(prefs.target)
        val timeText = if (t != null) {
            String.format(Locale.US, "%02d:%02d:%02d", t.hour, t.minute, t.second)
        } else {
            prefs.target
        }
        val sb = StringBuilder("目标 ").append(timeText).append("  ›")
        if (running && fireAt > 0L) {
            val remain = (fireAt - now) / 1000.0
            sb.append("\n剩余 ").append(String.format(Locale.US, "%.2f", remain)).append("s")
        }
        return sb.toString()
    }

    // ---------------- 悬浮窗内改时间 ----------------

    private fun showTimeEditor() {
        if (timeEditor != null) return
        if (!Settings.canDrawOverlays(this)) return

        val current = TimeUtils.parse(prefs.target) ?: LocalTime.of(12, 0)

        val scrim = FrameLayout(this).apply {
            setBackgroundColor(0x66000000.toInt())
            isClickable = true
            isFocusable = true
            isFocusableInTouchMode = true
            setOnClickListener { removeTimeEditor() }
        }

        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_sheet)
            setPadding(dp(16), dp(16), dp(16), dp(4))
            isClickable = true
        }

        val title = TextView(this).apply {
            text = "时间与延时"
            textSize = 16f
            setTextColor(0xFF1F1F1F.toInt())
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }

        fun unit(label: String): TextView = TextView(this).apply {
            text = label
            textSize = 12f
            setTextColor(0xFF5F6368.toInt())
            gravity = Gravity.CENTER
            setPadding(dp(5), 0, dp(5), 0)
        }

        fun picker(max: Int, value: Int): NumberPicker = NumberPicker(this).apply {
            minValue = 0
            maxValue = max
            this.value = value
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            layoutParams = LinearLayout.LayoutParams(dp(66), LinearLayout.LayoutParams.WRAP_CONTENT)
        }

        val hourPicker = picker(23, current.hour)
        val minutePicker = picker(59, current.minute)
        val secondPicker = picker(59, current.second)

        val pickerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        pickerRow.addView(hourPicker)
        pickerRow.addView(unit("时"))
        pickerRow.addView(minutePicker)
        pickerRow.addView(unit("分"))
        pickerRow.addView(secondPicker)
        pickerRow.addView(unit("秒"))

        val divider = View(this).apply {
            setBackgroundColor(0xFFDDE3EA.toInt())
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply {
                topMargin = dp(6)
            }
        }

        val delayInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            textSize = 16f
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(0xFF1F1F1F.toInt())
            setBackgroundResource(R.drawable.bg_pill)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            maxLines = 1
            imeOptions = EditorInfo.IME_ACTION_DONE
            setText(prefs.delayMs.toString())
            setSelection(text.length)
        }
        val delayLabel = TextView(this).apply {
            text = "延时"
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(0xFF1F1F1F.toInt())
        }
        val msLabel = TextView(this).apply {
            text = "ms"
            textSize = 13f
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            setTextColor(0xFF5F6368.toInt())
            setPadding(dp(6), 0, 0, 0)
        }
        val delayRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, dp(12))
        }
        delayRow.addView(delayLabel, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        delayRow.addView(delayInput, LinearLayout.LayoutParams(dp(90), dp(36)))
        delayRow.addView(msLabel, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val buttonRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val cancelButton = sheetButton("取消", false) { removeTimeEditor() }
        val okButton = sheetButton("完成", true) {
            val ms = delayInput.text.toString().trim().toLongOrNull()
            if (ms != null && ms >= 0L) {
                prefs.delayMs = ms
            }
            prefs.target = TimeUtils.normalize(
                LocalTime.of(hourPicker.value, minutePicker.value, secondPicker.value)
            )
            removeTimeEditor()
            startScheduling()
        }
        buttonRow.addView(cancelButton, LinearLayout.LayoutParams(0, dp(46), 1f))
        buttonRow.addView(okButton, LinearLayout.LayoutParams(0, dp(46), 1f))

        sheet.addView(title, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        sheet.addView(pickerRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        sheet.addView(delayRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        sheet.addView(divider)
        sheet.addView(buttonRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        scrim.addView(
            sheet,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply { gravity = Gravity.CENTER }
        )
        scrim.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                removeTimeEditor()
                true
            } else {
                false
            }
        }

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START }

        try {
            wm.addView(scrim, lp)
            timeEditor = scrim
            scrim.requestFocus()
        } catch (e: Exception) {
            // 忽略
        }
    }

    private fun removeTimeEditor() {
        val v = timeEditor ?: return
        timeEditor = null
        try {
            wm.removeView(v)
        } catch (e: Exception) {
            // 忽略
        }
    }

    private fun sheetButton(label: String, primary: Boolean, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            textSize = 15f
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(if (primary) 0xFF1A73E8.toInt() else 0xFF5F6368.toInt())
            isClickable = true
            setOnClickListener { onClick() }
        }

    // ---------------- 坐标拾取 ----------------

    private fun startPicking() {
        if (pickerView != null) return
        if (!Settings.canDrawOverlays(this)) return

        hud?.visibility = View.GONE

        val root = FrameLayout(this)
        val hint = TextView(this).apply {
            text = "轻点目标位置以拾取坐标\n按返回键取消"
            setTextColor(Color.WHITE)
            textSize = 14f
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_hint_pill)
            setPadding(dp(22), dp(12), dp(22), dp(12))
            setLineSpacing(dp(4).toFloat(), 1f)
        }
        root.addView(
            hint,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                topMargin = dp(84)
            }
        )
        root.isClickable = true
        root.isFocusable = true
        root.isFocusableInTouchMode = true
        root.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_UP) {
                prefs.x = event.rawX
                prefs.y = event.rawY
                finishPicking()
            }
            true
        }
        root.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                finishPicking()
                true
            } else {
                false
            }
        }

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START }

        try {
            wm.addView(root, lp)
            pickerView = root
            root.requestFocus()
        } catch (e: Exception) {
            hud?.visibility = View.VISIBLE
        }
    }

    private fun finishPicking() {
        val v = pickerView ?: return
        pickerView = null
        try {
            wm.removeView(v)
        } catch (e: Exception) {
            // 忽略
        }
        hud?.visibility = View.VISIBLE
        markerView?.invalidate()
        updateHud()

        // 点了开始但没坐标的情况，拾取完自动续上
        if (pendingStart) {
            startScheduling()
        }
    }

    // ---------------- 开始 / 停止 ----------------

    private fun toggleAction() {
        if (running) {
            stopScheduling()
            pendingStart = false
            fireAt = 0L
            statusLine = "已停止"
            updateHud()
        } else {
            startScheduling()
        }
    }

    private fun startScheduling() {
        stopScheduling()

        if (!prefs.hasCoord) {
            pendingStart = true
            fireAt = 0L
            statusLine = "请先点【拾取】选坐标"
            updateHud()
            return
        }

        val target = TimeUtils.parse(prefs.target)
        if (target == null) {
            pendingStart = false
            fireAt = 0L
            statusLine = "时间格式错误：${prefs.target}"
            updateHud()
            return
        }

        pendingStart = false
        pendingAttempt = null
        fireAt = clockSync.nextOccurrenceUtcMs(target) - prefs.delayMs
        AppLog.log(this, "SCHEDULE", "target=${prefs.target} delay=${prefs.delayMs} fireAt=${ClockSync.formatTime(fireAt)}")
        val deadlineNanos = clockSync.elapsedNanosForUtc(fireAt)
        generation += 1
        val gen = generation
        running = true
        statusLine = "等待执行"

        main.removeCallbacks(ticker)
        main.post(ticker)
        markerView?.invalidate()

        val runnable = Runnable { runScheduler(gen, deadlineNanos) }
        val thread = Thread(runnable, "tapclock-scheduler")
        thread.priority = Thread.MAX_PRIORITY
        worker = thread
        thread.start()
    }

    private fun stopScheduling() {
        running = false
        val t = worker
        worker = null
        t?.interrupt()
    }

    /**
     * 先粗睡，最后 40ms 自旋等待，尽量减少唤醒误差。
     * deadlineNanos 基于单调时钟，不受系统时钟跳变影响。
     */
    private fun runScheduler(gen: Int, deadlineNanos: Long) {
        while (running && gen == generation) {
            val remain = deadlineNanos - SystemClock.elapsedRealtimeNanos()
            if (remain <= 0L) break
            if (remain > 40_000_000L) {
                val sleepMs = (remain / 1_000_000L) - 25L
                val realSleep = when {
                    sleepMs < 1L -> 1L
                    sleepMs > 250L -> 250L
                    else -> sleepMs
                }
                try {
                    Thread.sleep(realSleep)
                } catch (e: InterruptedException) {
                    return
                }
            }
        }
        if (!running || gen != generation) return
        fireAction()
    }

    private fun fireAction() {
        running = false

        val svc = ClickAccessibilityService.instance
        if (svc == null) {
            fireAt = 0L
            statusLine = "无障碍服务未连接"
            main.post { updateHud() }
            return
        }

        // 触发瞬间让卡片不拦截触摸，避免恰好点在卡片上被吃掉
        setHudTouchable(false)

        val testMode = prefs.testMode
        val attemptTarget = prefs.target
        val attemptDelay = prefs.delayMs
        val attemptTemp = if (testMode) batteryTempC() else null
        val execUtcMs = clockSync.nowUtcMs()

        val action = prefs.action
        val ok: Boolean
        if (action == ActionType.TAP) {
            ok = svc.tap(prefs.x, prefs.y, TAP_DURATION_MS)
        } else {
            val bounds = screenBounds()
            var ex = prefs.x
            var ey = prefs.y
            when (action) {
                ActionType.SWIPE_LEFT -> ex -= prefs.swipeDist
                ActionType.SWIPE_RIGHT -> ex += prefs.swipeDist
                ActionType.SWIPE_UP -> ey -= prefs.swipeDist
                ActionType.SWIPE_DOWN -> ey += prefs.swipeDist
                else -> Unit
            }
            val maxX = bounds.width() - 2f
            val maxY = bounds.height() - 2f
            if (ex < 1f) ex = 1f
            if (ey < 1f) ey = 1f
            if (ex > maxX) ex = maxX
            if (ey > maxY) ey = maxY
            ok = svc.swipe(prefs.x, prefs.y, ex, ey, prefs.swipeMs.toLong())
        }

        // 执行完就不再倒计时
        fireAt = 0L
        statusLine = if (ok) {
            "已执行 " + ClockSync.formatTime(execUtcMs)
        } else {
            "手势被系统拒绝"
        }
        if (testMode) {
            // 手势已派发后再采集网络环境，避免影响触发时机
            val netInfo = NetworkInfo.current(this)
            pendingAttempt = TestAttempt(
                attemptTarget,
                attemptDelay,
                execUtcMs,
                attemptTemp,
                speedBaseline = NetSpeed.capture(),
                networkType = netInfo.type,
                networkName = netInfo.name
            )
            sampleNetSpeed(execUtcMs)
        }
        AppLog.log(
            this,
            "FIRE",
            "ok=$ok target=$attemptTarget delay=${attemptDelay}ms time=${ClockSync.formatTime(execUtcMs)}"
        )

        main.post {
            updateHud()
            main.postDelayed({ setHudTouchable(true) }, 600L)
        }
    }

    /** 执行后 0.5 秒被动采样网速并回填到本次测试记录（不额外发起流量） */
    private fun sampleNetSpeed(attemptTimeMs: Long) {
        main.postDelayed({
            val current = pendingAttempt ?: return@postDelayed
            val baseline = current.speedBaseline ?: return@postDelayed
            if (current.actualTimeMs != attemptTimeMs) return@postDelayed
            pendingAttempt = current.copy(networkSpeed = NetSpeed.read(baseline))
        }, NetSpeed.WINDOW_MS)
    }

    /** 测试模式：用户在悬浮窗点 √ / x 标记本次是否成功 */
    private fun markTestResult(success: Boolean) {
        val attempt = pendingAttempt ?: return
        pendingAttempt = null
        // 采样尚未回填时，用执行时的基线补算一次
        val netSpeed = attempt.networkSpeed ?: attempt.speedBaseline?.let { NetSpeed.read(it) }
        TestRecordStore.add(
            this,
            attempt.target,
            attempt.delayMs,
            attempt.actualTimeMs,
            attempt.tempC,
            netSpeed,
            attempt.networkType,
            attempt.networkName,
            success
        )
        val netLabel = NetworkInfo.label(attempt.networkType, attempt.networkName)
        AppLog.log(
            this,
            "TEST_RESULT",
            "success=$success target=${attempt.target} delay=${attempt.delayMs}ms " +
                "time=${ClockSync.formatTime(attempt.actualTimeMs)} temp=${attempt.tempC ?: "NA"}C " +
                "net=${netLabel ?: "NA"} speed=${netSpeed ?: "NA"}"
        )
        UploadManager.requestNow(this)
        statusLine = "已执行 " + ClockSync.formatTime(attempt.actualTimeMs) + if (success) " · √" else " · x"
        verdictRow?.visibility = View.GONE
        updateHud()
        Toast.makeText(this, if (success) "已记录 √" else "已记录 x", Toast.LENGTH_SHORT).show()
    }

    private fun batteryTempC(): Float? {
        return try {
            val intent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val raw = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
            if (raw == Int.MIN_VALUE) null else raw / 10f
        } catch (e: Exception) {
            null
        }
    }

    private fun screenBounds(): Rect =
        if (Build.VERSION.SDK_INT >= 30) {
            wm.currentWindowMetrics.bounds
        } else {
            Rect(0, 0, resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
        }

    // ---------------- 清理 ----------------

    private fun stopEverything() {
        regressionRunner?.stop()
        stopScheduling()
        pendingStart = false
        pendingAttempt = null
        fireAt = 0L
        statusLine = "已停止"
        main.removeCallbacks(ticker)

        removeTimeEditor()

        pickerView?.let {
            try {
                wm.removeView(it)
            } catch (e: Exception) {
                // 忽略
            }
        }
        pickerView = null

        markerView?.let {
            try {
                wm.removeView(it)
            } catch (e: Exception) {
                // 忽略
            }
        }
        markerView = null

        hud?.let {
            try {
                wm.removeView(it)
            } catch (e: Exception) {
                // 忽略
            }
        }
        hud = null
        clockView = null
        statusView = null
        infoView = null
        targetView = null
        actionButton = null
        verdictRow = null
        regTestButton = null
        regStartButton = null
    }

    /** 拾取到的坐标上画一枚霜青灵环，明暗背景下皆清晰可见 */
    private inner class MarkerView(context: Context) : View(context) {
        private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x33000000
            style = Paint.Style.STROKE
            strokeWidth = 3.2f * resources.displayMetrics.density
        }
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF1A73E8.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 1.6f * resources.displayMetrics.density
        }
        private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFEBFBFF.toInt()
            style = Paint.Style.FILL
        }

        override fun onDraw(canvas: Canvas) {
            if (!prefs.hasCoord) return
            val cx = prefs.x
            val cy = prefs.y
            val r = 18f * resources.displayMetrics.density
            canvas.drawCircle(cx, cy, r, shadow)
            canvas.drawLine(cx - r * 1.45f, cy, cx + r * 1.45f, cy, shadow)
            canvas.drawLine(cx, cy - r * 1.45f, cx, cy + r * 1.45f, shadow)
            canvas.drawCircle(cx, cy, r, stroke)
            canvas.drawLine(cx - r * 1.45f, cy, cx + r * 1.45f, cy, stroke)
            canvas.drawLine(cx, cy - r * 1.45f, cx, cy + r * 1.45f, stroke)
            canvas.drawCircle(cx, cy, 2.6f * resources.displayMetrics.density, dot)
        }
    }
}
