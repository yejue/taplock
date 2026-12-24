package com.example.tapclock

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.NumberPicker
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.time.LocalTime
import java.util.Locale
import kotlin.math.abs

class MainActivity : Activity() {

    companion object {
        const val EXTRA_CLOUD_ENTRY = "cloud_entry"
    }

    private lateinit var prefs: Prefs

    private lateinit var tvOverlayStatus: TextView
    private lateinit var tvA11yStatus: TextView
    private lateinit var tvBatteryStatus: TextView
    private lateinit var tvTarget: TextView
    private lateinit var tvAction: TextView
    private lateinit var tvCoord: TextView
    private lateinit var etDelay: EditText
    private lateinit var etSwipeDist: EditText
    private lateinit var etSwipeMs: EditText
    private lateinit var rowSwipe: View

    private lateinit var clockSync: ClockSync
    private lateinit var tvLocalClock: TextView
    private lateinit var tvBeijingClock: TextView
    private lateinit var tvClockOffset: TextView
    private lateinit var tvClockSource: TextView
    private lateinit var tvClockAge: TextView
    private lateinit var btnCalibrate: Button
    private lateinit var swTestMode: Switch
    private lateinit var swRegression: Switch
    private lateinit var tvRegressionStatus: TextView
    private lateinit var tvRecordCount: TextView
    private lateinit var tvLogCount: TextView
    private lateinit var tvRecordLast: TextView
    private lateinit var tvVersionCurrent: TextView
    private lateinit var tvVersionLatest: TextView
    private lateinit var tvUpdateStatus: TextView
    private lateinit var btnCheckUpdate: Button
    private lateinit var btnDoUpdate: Button

    private var pendingUpdate: AppUpdater.Info? = null
    private var checkingUpdate = false
    private var downloadingUpdate = false

    private var targetTime: LocalTime = LocalTime.of(12, 0)
    private var actionIndex = 0

    /** 无障碍开关已开但服务未真正绑定，需要用户关掉再打开 */
    private var a11yNeedsRetry = false
    private var a11yRetryPrompted = false

    private var calibrating = false
    private var lastAutoAttemptAt = 0L
    private var lastUploadRequestAt = 0L
    private var timeReceiverRegistered = false
    private var uploading = false
    private var suppressRegToggle = false

    private val main = Handler(Looper.getMainLooper())

    private val clockTicker = object : Runnable {
        override fun run() {
            updateClockViews()
            main.postDelayed(this, 100L)
        }
    }

    private val timeChangeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            updateClockViews()
            // 系统时间或时区被调整，立即重新校准
            calibrate(false)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLog.logOpenState(this)
        prefs = Prefs(this)
        if (!prefs.activated) {
            startActivity(Intent(this, ActivationActivity::class.java))
            finish()
            return
        }
        setContentView(R.layout.activity_main)

        tvOverlayStatus = findViewById(R.id.tvOverlayStatus)
        tvA11yStatus = findViewById(R.id.tvA11yStatus)
        tvBatteryStatus = findViewById(R.id.tvBatteryStatus)
        tvTarget = findViewById(R.id.tvTarget)
        tvAction = findViewById(R.id.tvAction)
        tvCoord = findViewById(R.id.tvCoord)
        etDelay = findViewById(R.id.etDelay)
        etSwipeDist = findViewById(R.id.etSwipeDist)
        etSwipeMs = findViewById(R.id.etSwipeMs)
        rowSwipe = findViewById(R.id.rowSwipe)
        tvLocalClock = findViewById(R.id.tvLocalClock)
        tvBeijingClock = findViewById(R.id.tvBeijingClock)
        tvClockOffset = findViewById(R.id.tvClockOffset)
        tvClockSource = findViewById(R.id.tvClockSource)
        tvClockAge = findViewById(R.id.tvClockAge)
        btnCalibrate = findViewById(R.id.btnCalibrate)
        clockSync = ClockSync(this)
        swTestMode = findViewById(R.id.swTestMode)
        tvRecordCount = findViewById(R.id.tvRecordCount)
        tvLogCount = findViewById(R.id.tvLogCount)
        tvRecordLast = findViewById(R.id.tvRecordLast)
        TestRecordStore.init(this)
        UploadManager.schedule(this)
        tvVersionCurrent = findViewById(R.id.tvVersionCurrent)
        tvVersionLatest = findViewById(R.id.tvVersionLatest)
        tvUpdateStatus = findViewById(R.id.tvUpdateStatus)
        btnCheckUpdate = findViewById(R.id.btnCheckUpdate)
        btnDoUpdate = findViewById(R.id.btnDoUpdate)
        tvVersionCurrent.text = "${AppUpdater.currentVersionName(this)} (${AppUpdater.currentVersionCode(this)})"
        btnDoUpdate.isEnabled = false
        btnCheckUpdate.setOnClickListener { checkUpdate() }
        btnDoUpdate.setOnClickListener { startUpdate() }
        swTestMode.isChecked = prefs.testMode
        swTestMode.setOnCheckedChangeListener { _, checked ->
            prefs.testMode = checked
            AppLog.log(this, "TEST_MODE", if (checked) "on" else "off")
            toast(if (checked) "测试模式已开启" else "测试模式已关闭")
        }
        swRegression = findViewById(R.id.swRegression)
        tvRegressionStatus = findViewById(R.id.tvRegressionStatus)
        swRegression.isChecked = prefs.regressionEnabled
        swRegression.setOnCheckedChangeListener { _, checked ->
            if (suppressRegToggle) return@setOnCheckedChangeListener
            if (checked && !isRegressionConfigured()) {
                suppressRegToggle = true
                swRegression.isChecked = false
                suppressRegToggle = false
                toast("请先完成截图标定与密码设置")
                startActivity(Intent(this, RegressionSetupActivity::class.java))
            } else {
                prefs.regressionEnabled = checked
                AppLog.log(this, "REG_CONFIG", if (checked) "enabled" else "disabled")
                toast(if (checked) "回归采集模式已开启" else "回归采集模式已关闭")
                refreshRegressionStatus()
            }
        }
        findViewById<View>(R.id.rowRegression).setOnClickListener {
            startActivity(Intent(this, RegressionSetupActivity::class.java))
        }
        findViewById<Button>(R.id.btnUploadData).setOnClickListener { uploadData() }

        findViewById<View>(R.id.rowOverlay).setOnClickListener { openOverlaySettings() }
        findViewById<View>(R.id.rowA11y).setOnClickListener { openA11ySettings() }
        tvA11yStatus.setOnClickListener { retryA11y() }
        findViewById<View>(R.id.rowBattery).setOnClickListener { requestIgnoreBattery() }
        findViewById<View>(R.id.rowTime).setOnClickListener { showTimePicker() }
        findViewById<View>(R.id.rowAction).setOnClickListener { showActionPicker() }
        btnCalibrate.setOnClickListener { calibrate(true) }
        findViewById<Button>(R.id.btnStart).setOnClickListener { saveAndStart() }
        findViewById<Button>(R.id.btnStop).setOnClickListener {
            HudService.start(this, HudService.ACTION_STOP)
            toast("已请求停止")
        }

        loadPrefs()
        refreshTestRecords()
        refreshRegressionStatus()
        requestNotificationPermissionIfNeeded()
        requestLocationPermissionIfNeeded()

        if (intent.getBooleanExtra(EXTRA_CLOUD_ENTRY, false)) {
            intent.removeExtra(EXTRA_CLOUD_ENTRY)
            playCloudDisperse()
        }
    }

    private fun playCloudDisperse() {
        val root = findViewById<ViewGroup>(android.R.id.content)
        val gate = GateView(this)
        root.addView(
            gate,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        gate.start(GateView.Mode.DISPERSE) {
            root.removeView(gate)
        }
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        refreshCoord()
        // 悬浮窗里改过时间 / 延时，回到 App 时要保持一致
        loadPrefs()
        refreshTestRecords()
        refreshRegressionStatus()
        AppLog.logPermissionStateIfChanged(this)
        GpsCache.capture(this)
        if (SystemClock.elapsedRealtime() - lastUploadRequestAt > 5_000L) {
            lastUploadRequestAt = SystemClock.elapsedRealtime()
            UploadManager.requestNow(this)
        }

        updateClockViews()
        main.removeCallbacks(clockTicker)
        main.post(clockTicker)
        registerTimeReceiver()
        autoCalibrateIfNeeded()
    }

    override fun onPause() {
        main.removeCallbacks(clockTicker)
        unregisterTimeReceiver()
        super.onPause()
    }

    // ---------------- 时间校准 ----------------

    private fun registerTimeReceiver() {
        if (timeReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(timeChangeReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(timeChangeReceiver, filter)
        }
        timeReceiverRegistered = true
    }

    private fun unregisterTimeReceiver() {
        if (!timeReceiverRegistered) return
        try {
            unregisterReceiver(timeChangeReceiver)
        } catch (e: Exception) {
            // 忽略
        }
        timeReceiverRegistered = false
    }

    private fun autoCalibrateIfNeeded() {
        if (calibrating) return
        val stale = !clockSync.calibrated || clockSync.calibratedAgoMs() > 10 * 60_000L
        if (!stale) return
        val sinceLast = SystemClock.elapsedRealtime() - lastAutoAttemptAt
        if (sinceLast < 5_000L) return
        lastAutoAttemptAt = SystemClock.elapsedRealtime()
        calibrate(false)
    }

    private fun calibrate(manual: Boolean) {
        if (calibrating) return
        calibrating = true
        btnCalibrate.isEnabled = false
        btnCalibrate.text = "校准中…"

        Thread({
            val result = clockSync.calibrate()
            main.post {
                calibrating = false
                btnCalibrate.isEnabled = true
                btnCalibrate.text = "立即校准"
                updateClockViews()
                AppLog.log(
                    this@MainActivity,
                    "CALIBRATE",
                    "manual=$manual ok=${result.ok} source=${result.source} rtt=${result.rttMs}ms " +
                        "offset=${clockSync.offsetMs()}ms msg=${result.message}"
                )
                if (manual) {
                    if (result.ok) {
                        toast("已校准：${result.source}，往返 ${result.rttMs}ms")
                    } else {
                        toast(result.message)
                    }
                }
            }
        }, "clock-sync").start()
    }

    private fun updateClockViews() {
        val localNow = System.currentTimeMillis()
        tvLocalClock.text = ClockSync.formatTime(localNow)

        if (clockSync.calibrated) {
            val beijingNow = clockSync.nowUtcMs()
            val offset = beijingNow - localNow
            tvBeijingClock.text = ClockSync.formatTime(beijingNow)
            tvClockOffset.text = String.format(Locale.US, "%+d ms", offset)
            tvClockOffset.setTextColor(
                if (abs(offset) >= 100L) getColor(R.color.ios_yellow) else getColor(R.color.ios_green)
            )
            tvClockSource.text = "${clockSync.source()} · ${clockSync.rttMs()}ms"
            tvClockAge.text = formatAgo(clockSync.calibratedAgoMs())
        } else {
            tvBeijingClock.text = "未校准"
            tvClockOffset.text = "—"
            tvClockOffset.setTextColor(getColor(R.color.ios_secondary))
            tvClockSource.text = "未校准"
            tvClockAge.text = "—"
        }
    }

    private fun formatAgo(ms: Long): String {
        val s = ms / 1000L
        return when {
            s < 1L -> "刚刚"
            s < 60L -> "${s} 秒前"
            s < 3600L -> "${s / 60L} 分钟前"
            else -> "${s / 3600L} 小时前"
        }
    }

    private fun checkUpdate() {
        if (checkingUpdate || downloadingUpdate) return
        checkingUpdate = true
        btnCheckUpdate.isEnabled = false
        btnDoUpdate.isEnabled = false
        tvUpdateStatus.text = "正在检查更新…"
        Thread({
            val result = AppUpdater.check(this)
            main.post {
                checkingUpdate = false
                btnCheckUpdate.isEnabled = true
                val info = result.info
                if (!result.ok || info == null) {
                    pendingUpdate = null
                    tvVersionLatest.text = "—"
                    tvUpdateStatus.text = result.message
                    btnDoUpdate.isEnabled = false
                    toast(result.message)
                    return@post
                }
                tvVersionLatest.text = "${info.versionName} (${info.versionCode})"
                if (AppUpdater.hasUpdate(this, info)) {
                    pendingUpdate = info
                    btnDoUpdate.isEnabled = true
                    val size = if (info.size > 0) String.format(Locale.US, "%.1f MB", info.size / 1024.0 / 1024.0) else ""
                    val notes = info.notes.ifBlank { "无更新说明" }
                    tvUpdateStatus.text = "发现新版本 ${info.versionName}${if (size.isNotEmpty()) " · $size" else ""}\n$notes"
                    toast("发现新版本 ${info.versionName}")
                } else {
                    pendingUpdate = null
                    btnDoUpdate.isEnabled = false
                    tvUpdateStatus.text = "已是最新版本"
                    toast("已是最新版本")
                }
            }
        }, "genglou-check-update").start()
    }

    private fun startUpdate() {
        val info = pendingUpdate
        if (info == null) {
            toast("请先检查更新")
            return
        }
        if (downloadingUpdate || checkingUpdate) return
        downloadingUpdate = true
        btnCheckUpdate.isEnabled = false
        btnDoUpdate.isEnabled = false
        tvUpdateStatus.text = "正在下载 ${info.versionName}…"
        Thread({
            val result = AppUpdater.download(this, info)
            main.post {
                downloadingUpdate = false
                btnCheckUpdate.isEnabled = true
                if (!result.ok || result.file == null) {
                    tvUpdateStatus.text = result.message
                    btnDoUpdate.isEnabled = true
                    toast(result.message)
                    return@post
                }
                tvUpdateStatus.text = "下载完成，准备安装…"
                val err = AppUpdater.install(this, result.file)
                if (err != null) {
                    tvUpdateStatus.text = err
                    btnDoUpdate.isEnabled = true
                    toast(err)
                } else {
                    tvUpdateStatus.text = "已拉起安装，请按系统提示完成更新"
                }
            }
        }, "genglou-download-update").start()
    }

    private fun refreshTestRecords() {
        tvRecordCount.text = TestRecordStore.count.toString()
        tvLogCount.text = "${AppLog.count(this)} 条"
        val r = TestRecordStore.lastRecord
        if (r == null) {
            tvRecordLast.text = "暂无记录"
            return
        }
        if (r.source == "regression") {
            val netParts = listOfNotNull(
                NetworkInfo.label(r.networkType, r.networkName),
                r.networkSpeed
            )
            val net = if (netParts.isEmpty()) "" else " · " + netParts.joinToString(" · ")
            tvRecordLast.text = "回归 ${r.groupId ?: "-"} · 第 ${r.round ?: "-"} 轮\n" +
                "目标 ${r.target} · 提前 ${r.delayMs}ms · 图5 ${r.displayTime ?: "-"}$net · ${if (r.success) "√" else "x"}"
            return
        }
        val temp = r.tempC?.let { String.format(Locale.US, "%.1f℃", it) } ?: "温度未知"
        val netParts = listOfNotNull(
            NetworkInfo.label(r.networkType, r.networkName),
            r.networkSpeed
        )
        val net = if (netParts.isEmpty()) "" else " · " + netParts.joinToString(" · ")
        tvRecordLast.text = "最近：目标 ${r.target} · 延时 ${r.delayMs}ms\n" +
            "执行 ${r.actualTime.substringAfter(' ')} · ${temp}$net · ${if (r.success) "√" else "x"}"
    }

    /** 手动触发一次数据回传 */
    private fun uploadData() {
        if (uploading) return
        uploading = true
        val btn = findViewById<Button>(R.id.btnUploadData)
        btn.isEnabled = false
        btn.text = "上传中…"
        Thread({
            val ok = UploadManager.doUpload(this)
            main.post {
                uploading = false
                btn.isEnabled = true
                btn.text = "上传数据"
                refreshTestRecords()
                toast(if (ok) "上传成功" else "上传失败，请查看系统日志")
            }
        }, "genglou-manual-upload").start()
    }

    private fun loadPrefs() {
        targetTime = TimeUtils.parse(prefs.target) ?: LocalTime.of(12, 0)
        updateTargetText()

        etDelay.setText(prefs.delayMs.toString())
        etSwipeDist.setText(prefs.swipeDist.toString())
        etSwipeMs.setText(prefs.swipeMs.toString())

        actionIndex = prefs.action.ordinal
        updateActionView()
    }

    private fun updateTargetText() {
        tvTarget.text = String.format(
            Locale.US,
            "%02d:%02d:%02d",
            targetTime.hour,
            targetTime.minute,
            targetTime.second
        )
    }

    private fun updateActionView() {
        tvAction.text = ActionType.values()[actionIndex].label
        rowSwipe.visibility = if (ActionType.values()[actionIndex] == ActionType.TAP) View.GONE else View.VISIBLE
    }

    private fun refreshCoord() {
        tvCoord.text = if (prefs.hasCoord) {
            "(${prefs.x.toInt()}, ${prefs.y.toInt()})"
        } else {
            "未拾取"
        }
    }

    private fun refreshStatus() {
        tvOverlayStatus.text = if (Settings.canDrawOverlays(this)) "已开启" else "未开启"
        tvOverlayStatus.setTextColor(if (Settings.canDrawOverlays(this)) getColor(R.color.ios_green) else getColor(R.color.ios_red))

        val a11yEnabled = isAccessibilityEnabled()
        val a11yConnected = ClickAccessibilityService.instance != null
        val needRetry = a11yEnabled && !a11yConnected
        a11yNeedsRetry = needRetry
        when {
            a11yConnected -> {
                tvA11yStatus.text = "已开启"
                tvA11yStatus.setTextColor(getColor(R.color.ios_green))
            }
            needRetry -> {
                tvA11yStatus.text = "重试"
                tvA11yStatus.setTextColor(getColor(R.color.ios_red))
            }
            else -> {
                tvA11yStatus.text = "未开启"
                tvA11yStatus.setTextColor(getColor(R.color.ios_red))
            }
        }
        tvA11yStatus.isClickable = needRetry
        if (needRetry) {
            if (!a11yRetryPrompted) {
                a11yRetryPrompted = true
                toast("无障碍未连接，请到系统设置把更漏的无障碍关掉再打开，完成后点【重试】")
            }
        } else {
            a11yRetryPrompted = false
        }

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val whitelisted = pm.isIgnoringBatteryOptimizations(packageName)
        tvBatteryStatus.text = if (whitelisted) "已允许" else "可能被清理"
        tvBatteryStatus.setTextColor(getColor(if (whitelisted) R.color.ios_green else R.color.ios_yellow))
    }

    private fun retryA11y() {
        refreshStatus()
        if (a11yNeedsRetry) {
            toast("请到系统设置把更漏的无障碍关掉再打开，完成后点【重试】")
        } else if (isAccessibilityEnabled()) {
            toast("无障碍已连接")
        }
    }

    private fun openA11ySettings() {
        try {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } catch (e: Exception) {
            toast("无法打开无障碍设置")
        }
    }

    private fun showTimePicker() {
        val density = resources.displayMetrics.density
        val pad = (16 * density).toInt()

        fun makePicker(max: Int, current: Int): NumberPicker = NumberPicker(this).apply {
            minValue = 0
            maxValue = max
            value = current
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }

        fun makeUnit(label: String): TextView = TextView(this).apply {
            text = label
            textSize = 13f
            setTextColor(getColor(R.color.ios_secondary))
            setPadding((6 * density).toInt(), 0, (6 * density).toInt(), 0)
            gravity = Gravity.CENTER
        }

        val hourPicker = makePicker(23, targetTime.hour)
        val minutePicker = makePicker(59, targetTime.minute)
        val secondPicker = makePicker(59, targetTime.second)

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(pad, pad, pad, pad)
        }
        row.addView(hourPicker)
        row.addView(makeUnit("时"))
        row.addView(minutePicker)
        row.addView(makeUnit("分"))
        row.addView(secondPicker)
        row.addView(makeUnit("秒"))

        AlertDialog.Builder(this)
            .setTitle("选择目标时间")
            .setView(row)
            .setPositiveButton("完成") { _, _ ->
                targetTime = LocalTime.of(hourPicker.value, minutePicker.value, secondPicker.value)
                updateTargetText()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showActionPicker() {
        val labels = ActionType.values().map { it.label }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("动作类型")
            .setSingleChoiceItems(labels, actionIndex) { dialog, which ->
                dialog.dismiss()
                actionIndex = which
                updateActionView()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun isRegressionConfigured(): Boolean {
        return prefs.regPassword.length == 6
    }

    private fun refreshRegressionStatus() {
        if (!::tvRegressionStatus.isInitialized) return
        val pwdOk = prefs.regPassword.length == 6
        if (pwdOk) RegressionCalibration.load(this, prefs)
        tvRegressionStatus.text = if (pwdOk) {
            "已就绪 · ${prefs.regStartDelayMs}ms 起，步进 ${prefs.regStepMs}ms"
        } else {
            "未配置"
        }
        if (::swRegression.isInitialized && swRegression.isChecked != prefs.regressionEnabled) {
            suppressRegToggle = true
            swRegression.isChecked = prefs.regressionEnabled
            suppressRegToggle = false
        }
    }

    private fun saveAndStart() {
        if (prefs.regressionEnabled) {
            if (!isRegressionConfigured()) {
                toast("回归校准未完成，请先配置截图与密码")
                return
            }
            if (!Settings.canDrawOverlays(this)) {
                toast("请先授予悬浮窗权限")
                return
            }
            if (!isAccessibilityEnabled()) {
                toast("请先开启更漏的无障碍服务")
                return
            }
            if (ClickAccessibilityService.instance == null) {
                refreshStatus()
                toast("无障碍未连接，请把更漏的无障碍关掉再打开，再点【重试】")
                return
            }
            if (!clockSync.calibrated) {
                calibrate(true)
                toast("请等待北京时间校准完成后再点开启")
                return
            }
            HudService.start(this, HudService.ACTION_START)
            AppLog.log(this, "START", "regression mode")
            toast("已启动回归悬浮窗，请切到微信聊天页")
            moveTaskToBack(true)
            return
        }
        val delay = etDelay.text.toString().trim().toLongOrNull()
        if (delay == null || delay < 0L) {
            toast("综合延时请填不小于 0 的毫秒数")
            return
        }
        val dist = etSwipeDist.text.toString().trim().toIntOrNull() ?: 300
        val duration = etSwipeMs.text.toString().trim().toIntOrNull() ?: 200

        prefs.target = TimeUtils.normalize(targetTime)
        prefs.delayMs = delay
        prefs.action = ActionType.values()[actionIndex]
        prefs.swipeDist = if (dist < 1) 1 else dist
        prefs.swipeMs = if (duration < 1) 1 else duration

        if (!Settings.canDrawOverlays(this)) {
            toast("请先授予悬浮窗权限")
            return
        }
        if (!isAccessibilityEnabled()) {
            toast("请先开启更漏的无障碍服务")
            return
        }
        if (ClickAccessibilityService.instance == null) {
            refreshStatus()
            toast("无障碍未连接，请把更漏的无障碍关掉再打开，再点【重试】")
            return
        }

        HudService.start(this, HudService.ACTION_START)
        AppLog.log(
            this,
            "START",
            "target=${prefs.target} delay=${prefs.delayMs}ms action=${prefs.action.name}"
        )
        if (prefs.hasCoord) {
            toast("已启动，请切换到目标应用")
        } else {
            toast("已启动，请在悬浮卡片上点【拾取】选择坐标")
        }
        moveTaskToBack(true)
    }

    private fun isAccessibilityEnabled(): Boolean {
        val expected = ComponentName(this, ClickAccessibilityService::class.java)
        val enabled = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return enabled.split(':').any { ComponentName.unflattenFromString(it) == expected }
    }

    private fun openOverlaySettings() {
        val withPackage = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        try {
            startActivity(withPackage)
        } catch (e: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
            } catch (e2: Exception) {
                toast("请在系统设置中手动开启悬浮窗权限")
            }
        }
    }

    private fun requestIgnoreBattery() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            toast("已在后台白名单中")
            return
        }
        val intent = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:$packageName")
        )
        try {
            startActivity(intent)
        } catch (e: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (e2: Exception) {
                toast("请在系统设置中手动允许后台运行")
            }
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 100)
        }
    }

    private fun requestLocationPermissionIfNeeded() {
        if (GpsCache.hasPermission(this)) return
        requestPermissions(
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            ),
            101
        )
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 101) {
            GpsCache.capture(this)
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
