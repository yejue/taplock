package com.example.tapclock

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.NumberPicker
import android.widget.TextView
import android.widget.Toast
import java.time.LocalTime
import java.util.Locale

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

    private var targetTime: LocalTime = LocalTime.of(12, 0)
    private var actionIndex = 0

    /** 无障碍开关已开但服务未真正绑定，需要用户关掉再打开 */
    private var a11yNeedsRetry = false
    private var a11yRetryPrompted = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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

        findViewById<View>(R.id.rowOverlay).setOnClickListener { openOverlaySettings() }
        findViewById<View>(R.id.rowA11y).setOnClickListener { openA11ySettings() }
        tvA11yStatus.setOnClickListener { retryA11y() }
        findViewById<View>(R.id.rowBattery).setOnClickListener { requestIgnoreBattery() }
        findViewById<View>(R.id.rowTime).setOnClickListener { showTimePicker() }
        findViewById<View>(R.id.rowAction).setOnClickListener { showActionPicker() }
        findViewById<Button>(R.id.btnStart).setOnClickListener { saveAndStart() }
        findViewById<Button>(R.id.btnStop).setOnClickListener {
            HudService.start(this, HudService.ACTION_STOP)
            toast("已请求停止")
        }

        loadPrefs()
        requestNotificationPermissionIfNeeded()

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
        tvOverlayStatus.setTextColor(if (Settings.canDrawOverlays(this)) getColor(R.color.ios_secondary) else getColor(R.color.ios_red))

        val a11yEnabled = isAccessibilityEnabled()
        val a11yConnected = ClickAccessibilityService.instance != null
        val needRetry = a11yEnabled && !a11yConnected
        a11yNeedsRetry = needRetry
        when {
            a11yConnected -> {
                tvA11yStatus.text = "已开启"
                tvA11yStatus.setTextColor(getColor(R.color.ios_secondary))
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
        tvBatteryStatus.setTextColor(getColor(R.color.ios_secondary))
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

    private fun saveAndStart() {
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

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
