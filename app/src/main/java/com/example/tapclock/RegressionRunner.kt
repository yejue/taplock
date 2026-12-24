package com.example.tapclock

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.SystemClock
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 回归模型采集编排（截图视觉版）：
 * 微信 8.0.81 起无障碍节点被服务端清空，无法读控件文字，因此改用：
 * - AccessibilityService.takeScreenshot() 截屏 + 像素识别（安全页黑屏、金额页绿按钮、+ 面板白底、橙色转账气泡）；
 * - ML Kit 离线 OCR 读取转账详情页（图5）的转账时间；
 * - 图3（支付密码页）与图4（完成页）继续用回归校准坐标（屏幕尺寸预估 + 拖动微调）。
 *
 * 流程：聊天页 → + 面板 → 转账 → 金额页输入 0.01 → 密码前 5 位 + 到点第 6 位 → 完成
 * → 回聊天页点最新橙色气泡 → 图5 OCR 读时间对比目标 → 成功 +步进，失败结束本组。
 * 测试与正式开始流程一致；测试不落盘、不上传。
 */
class RegressionRunner(
    private val context: Context,
    private val prefs: Prefs,
    private val clockSync: ClockSync,
    private val onStatus: (String) -> Unit
) {

    companion object {
        private const val SPIN_NS = 40_000_000L
        private const val TAP_DURATION_MS = 30L
        private const val TARGET_MINUTE_OFFSET = 2L
        private val BEIJING: ZoneId = ZoneId.of("Asia/Shanghai")
        private val GROUP_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
        private val TIME_REGEX =
            Regex("""(\d{4})年\s*(\d{1,2})月\s*(\d{1,2})日\s*(\d{1,2}):(\d{2}):(\d{2})""")

        // ---- 微信各页面点击坐标（0..1 归一化，按本机 Android 微信 1080x2400 标定，可微调） ----
        /** 聊天页右下角「+」（面板收起时，安卓实测 1080x2400 中心 (1014.5,2248.5)） */
        private const val PLUS_X = 0.9394f
        private const val PLUS_Y = 0.9369f
        /** 「+」面板里的「转账」图标入口（安卓实测中心 (662,2005)） */
        private const val TRANSFER_ENTRY_X = 0.613f
        private const val TRANSFER_ENTRY_Y = 0.8354f
        /** 转账金额页键盘：0、.、1 与右下角「转账」按钮 */
        private const val AMOUNT_ZERO_X = 0.25f
        private const val AMOUNT_ZERO_Y = 0.955f
        private const val AMOUNT_DOT_X = 0.625f
        private const val AMOUNT_DOT_Y = 0.955f
        private const val AMOUNT_ONE_X = 0.125f
        private const val AMOUNT_ONE_Y = 0.7375f
        private const val AMOUNT_PAY_X = 0.875f
        private const val AMOUNT_PAY_Y = 0.885f

        private sealed class RoundResult {
            object SUCCESS : RoundResult()
            object FAIL : RoundResult()
            object STOPPED : RoundResult()
            data class ABORT(val reason: String) : RoundResult()
        }
    }

    @Volatile
    var running: Boolean = false
        private set

    @Volatile
    var currentDelayMs: Long = 0L
        private set

    @Volatile
    var currentRound: Int = 0
        private set

    @Volatile
    var currentTargetText: String = ""
        private set

    @Volatile
    var groupId: String = ""
        private set

    @Volatile
    private var stopRequested = false

    private var worker: Thread? = null

    /** 视觉模板（assets/reg 目录）；缺失时回退到比例坐标 */
    private var plusTemplate: Bitmap? = null
    private var transferTemplate: Bitmap? = null

    fun start(test: Boolean) {
        if (running) return
        val svc = ClickAccessibilityService.instance
        if (svc == null) {
            onStatus("无障碍服务未连接")
            return
        }
        val points = RegressionCalibration.load(context, prefs)
        if (points.digits.size < 10 || points.finish == null) {
            onStatus("回归校准未完成，请先配置坐标")
            return
        }
        val password = prefs.regPassword
        if (password.length != 6 || password.any { !it.isDigit() }) {
            onStatus("支付密码需为 6 位数字")
            return
        }
        if (!clockSync.calibrated) {
            onStatus("时钟未校准，请先在主界面校准")
            return
        }
        stopRequested = false
        running = true
        groupId = "reg-" + GROUP_FMT.format(Instant.ofEpochMilli(clockSync.nowUtcMs()).atZone(BEIJING))
        currentRound = 0
        currentDelayMs = prefs.regStartDelayMs
        currentTargetText = ""
        plusTemplate = TemplateMatcher.loadTemplate(context, "plus")
        transferTemplate = TemplateMatcher.loadTemplate(context, "transfer_entry")
        worker = Thread({ runLoop(test, points, password) }, "regression-worker").also { it.start() }
    }

    fun stop() {
        stopRequested = true
        worker?.interrupt()
    }

    private fun runLoop(test: Boolean, points: RegressionCalibration.Points, password: String) {
        var delay = prefs.regStartDelayMs.coerceAtLeast(0L)
        val step = prefs.regStepMs.coerceAtLeast(1L)
        currentDelayMs = delay
        var round = 0
        var fatal: String? = null
        var threshold: Long? = null
        AppLog.log(
            context,
            "REG",
            "group=$groupId start(test=$test) startDelay=${delay}ms step=${step}ms vision=true"
        )
        try {
            while (!stopRequested) {
                round += 1
                currentRound = round
                currentDelayMs = delay
                when (val result = runRound(round, delay, test, points, password)) {
                    RoundResult.SUCCESS -> delay += step
                    RoundResult.FAIL -> {
                        threshold = delay
                        break
                    }
                    RoundResult.STOPPED -> break
                    is RoundResult.ABORT -> {
                        fatal = result.reason
                        break
                    }
                }
            }
        } catch (e: InterruptedException) {
            // 停止
        } catch (e: Exception) {
            fatal = "${e.javaClass.simpleName}: ${e.message ?: ""}"
            AppLog.log(context, "REG", "group=$groupId error=$fatal")
        }
        running = false
        val msg = when {
            fatal != null -> "采集中断：$fatal"
            stopRequested -> "已停止"
            threshold != null -> "本组结束：临界点疑似 $threshold ms"
            else -> "已结束"
        }
        AppLog.log(context, "REG", "group=$groupId finished rounds=$round msg=$msg test=$test")
        onStatus(msg)
    }

    // ---------------- 单轮编排 ----------------

    private fun runRound(
        round: Int,
        delayMs: Long,
        test: Boolean,
        points: RegressionCalibration.Points,
        password: String
    ): RoundResult {
        val svc = ClickAccessibilityService.instance ?: return RoundResult.ABORT("无障碍未连接")

        // 0. 确认当前是可截屏的微信聊天页（非安全页黑屏、非金额页）
        status("第 $round 轮 · 定位聊天页")
        val chatShot = captureChatScreen(svc, 2500)
            ?: return RoundResult.ABORT("未在微信聊天页（黑屏或截屏失败）")

        // 1. 找「转账」入口：优先模板匹配；没找到就点 + 展开面板再找（已展开就不重复点 +）
        var entry = findTransferEntry(svc)
        if (entry == null && transferTemplate == null && ScreenVision.isPlusPanelOpen(chatShot)) {
            // 无模板时的兜底：面板已展开则用比例坐标
            entry = TemplateMatcher.Match(TRANSFER_ENTRY_X, TRANSFER_ENTRY_Y, 1f)
        }
        var tries = 0
        while (entry == null && tries < 4 && !stopRequested) {
            tries++
            val plus = plusTemplate?.let { findTemplate(svc, it, 0.80f, 0.86f, 1f, 1f) }
            svc.tapNormalized(plus?.nx ?: PLUS_X, plus?.ny ?: PLUS_Y, TAP_DURATION_MS)
            // 点 + 后常会弹出系统提示条（如相册访问提示），等 1s 让面板/提示稳定
            sleep(1000)
            entry = findTransferEntry(svc)
            if (entry == null && transferTemplate == null) {
                val s = svc.captureScreen()
                if (s != null && !ScreenVision.isBlackFrame(s) && ScreenVision.isPlusPanelOpen(s)) {
                    entry = TemplateMatcher.Match(TRANSFER_ENTRY_X, TRANSFER_ENTRY_Y, 1f)
                }
            }
        }
        if (entry == null) return RoundResult.ABORT("未找到转账入口（+ 面板未展开）")

        // 2. 转账金额页：先定位右下角绿色「转账」按钮；其位置与高度同时用来推算键盘坐标（自适应）
        status("第 $round 轮 · 输入 0.01")
        var payBox: ScreenVision.Box? = null
        for (attempt in 1..3) {
            if (stopRequested) return RoundResult.STOPPED
            sleep(200)
            svc.tapNormalized(entry!!.nx, entry!!.ny, TAP_DURATION_MS)
            val deadline = SystemClock.elapsedRealtime() + 2500
            while (SystemClock.elapsedRealtime() < deadline && !stopRequested) {
                val s = svc.captureScreen()
                if (s != null && !ScreenVision.isBlackFrame(s)) {
                    val box = ScreenVision.findGreenPayButton(s)
                    if (box != null) {
                        payBox = box
                        break
                    }
                }
                sleep(180)
            }
            if (payBox != null) break
            // 重试前：若面板已收起则重新展开，并重新匹配入口位置
            val s = svc.captureScreen()
            if (s != null && !ScreenVision.isBlackFrame(s)) {
                val stillPanel = if (transferTemplate != null) {
                    TemplateMatcher.find(s, transferTemplate!!, 0.35f, 0.70f, 0.85f, 0.94f) != null
                } else {
                    ScreenVision.isPlusPanelOpen(s)
                }
                if (!stillPanel) {
                    val plus = plusTemplate?.let { findTemplate(svc, it, 0.80f, 0.86f, 1f, 1f) }
                    svc.tapNormalized(plus?.nx ?: PLUS_X, plus?.ny ?: PLUS_Y, TAP_DURATION_MS)
                    sleep(1000)
                    entry = findTransferEntry(svc) ?: entry
                }
            }
        }
        val box = payBox ?: return RoundResult.ABORT("未进入转账金额页")
        sleep(250)

        // 由绿色「转账」按钮位置/高度推算键盘：它位于右侧并跨第 2~4 行
        val gLeft = box.left
        val rowH = box.height / 3f
        val row1Y = box.top - rowH / 2f
        val row4Y = box.top + rowH * 2.5f
        val col1X = gLeft / 6f
        val key0X = gLeft / 3f
        val dotX = gLeft * 5f / 6f
        // 输入 0.01：先等底部系统提示条消失，输入后用 OCR 校验金额
        if (!inputAmountAndVerify(svc, box, col1X, key0X, dotX, row1Y, row4Y)) {
            return RoundResult.ABORT("金额输入校验失败（未得到 0.01）")
        }
        sleep(160)
        svc.tapNormalized(box.cx, box.cy, TAP_DURATION_MS)

        // 3. 进入密码页：截屏变成黑屏（FLAG_SECURE）
        if (!waitFor(4000) {
                val s = svc.captureScreen()
                s != null && ScreenVision.isBlackFrame(s)
            }) return RoundResult.ABORT("未进入支付密码页")
        // 截屏变黑只说明安全窗口开始出现，再等 1s 让支付密码弹框完全弹出，避免点空
        sleep(1000)
        val passwordClass = ClickAccessibilityService.lastWindowClass

        // 目标时刻：当前分钟的下下一个整分（如 09:30:xx → 09:32:00）
        val targetUtcMs = regressionTargetUtcMs(clockSync.nowUtcMs())
        val targetText = ClockSync.formatTime(targetUtcMs).take(8)
        currentTargetText = targetText
        status("第 $round 轮 · 目标 $targetText · 提前 ${delayMs}ms")

        // 前 5 位立即输入
        for (i in 0 until 5) {
            if (stopRequested) return RoundResult.STOPPED
            tapDigit(svc, points, password[i] - '0')
            sleep(120)
        }

        // 等到目标时刻 - delayMs 再输入最后一位
        val fireAtUtc = targetUtcMs - delayMs
        val deadlineNanos = clockSync.elapsedNanosForUtc(fireAtUtc)
        status("第 $round 轮 · 等待 $targetText")
        if (!spinUntil(deadlineNanos)) return RoundResult.STOPPED

        val baseline = NetSpeed.capture()
        val temp = batteryTempC()
        val netInfo = NetworkInfo.current(context)
        val actualUtcMs = clockSync.nowUtcMs()
        tapDigit(svc, points, password[5] - '0')

        // 4. 等支付响应页后点「完成」
        status("第 $round 轮 · 等待支付响应")
        val changed = waitFor(1800) {
            val cls = ClickAccessibilityService.lastWindowClass
            cls != null && cls != passwordClass
        }
        if (!changed) sleep(1100)
        sleep(300)
        val finish = points.finish ?: return RoundResult.ABORT("完成按钮坐标缺失")
        svc.tapNormalized(finish.first, finish.second, TAP_DURATION_MS)
        val netSpeed = NetSpeed.read(baseline)

        // 5. 等回到聊天页（非黑屏且找到橙色转账气泡）
        var bubble: Pair<Float, Float>? = null
        val checkBack = {
            val s = svc.captureScreen()
            if (s != null && !ScreenVision.isBlackFrame(s)) {
                bubble = ScreenVision.findLatestOrangeBubble(s)
            }
            bubble != null
        }
        var returned = waitFor(2200) { checkBack() }
        if (!returned) {
            svc.tapNormalized(finish.first, finish.second, TAP_DURATION_MS)
            returned = waitFor(4000) { checkBack() }
        }
        if (!returned) return RoundResult.ABORT("支付后未返回聊天页")
        val bubblePoint = bubble ?: return RoundResult.ABORT("找不到最新的转账气泡")

        // 6. 点最新转账气泡进详情页，OCR 读转账时间
        status("第 $round 轮 · 核对转账时间")
        svc.tapNormalized(bubblePoint.first, bubblePoint.second, TAP_DURATION_MS)
        val displayTime = readDetailTime(svc, 5000)
        if (displayTime == null) return RoundResult.ABORT("读取转账时间失败")
        val displayHms = displayTime.substringAfterLast(' ').take(8)
        val success = displayHms == targetText

        // 7. 返回聊天页
        svc.globalBack()
        sleep(450)
        val backOk = waitFor(2500) {
            val s = svc.captureScreen()
            s != null && !ScreenVision.isBlackFrame(s) && ScreenVision.findLatestOrangeBubble(s) != null
        }
        if (!backOk) {
            svc.globalBack()
            sleep(500)
        }

        AppLog.log(
            context,
            "REG",
            "group=$groupId round=$round delay=${delayMs}ms target=$targetText " +
                "actual=${ClockSync.formatTime(actualUtcMs)} display=$displayTime success=$success test=$test"
        )
        if (!test) {
            TestRecordStore.addRegression(
                context = context,
                target = targetText,
                delayMs = delayMs,
                actualTimeMs = actualUtcMs,
                tempC = temp,
                networkSpeed = netSpeed,
                networkType = netInfo.type,
                networkName = netInfo.name,
                success = success,
                groupId = groupId,
                round = round,
                displayTime = displayTime
            )
            UploadManager.requestNow(context)
        }
        status("第 $round 轮 · $targetText · ${if (success) "√" else "x"} (${delayMs}ms)")
        return if (success) RoundResult.SUCCESS else RoundResult.FAIL
    }

    // ---------------- 视觉辅助 ----------------

    /** 等到可截屏的微信聊天页：非黑屏、且不是金额页 */
    private fun captureChatScreen(svc: ClickAccessibilityService, timeoutMs: Long): android.graphics.Bitmap? {
        var found: android.graphics.Bitmap? = null
        waitFor(timeoutMs) {
            val s = svc.captureScreen() ?: return@waitFor false
            if (ScreenVision.isBlackFrame(s)) return@waitFor false
            if (ScreenVision.hasGreenPayButton(s)) return@waitFor false
            found = s
            true
        }
        return found
    }

    private fun tapAt(svc: ClickAccessibilityService, nx: Float, ny: Float) {
        svc.tapNormalized(nx, ny, TAP_DURATION_MS)
        sleep(130)
    }

    /** 输入 0.01 并用 OCR 校验；被底部提示条挡住或金额不对时清空重试 */
    private fun inputAmountAndVerify(
        svc: ClickAccessibilityService,
        box: ScreenVision.Box,
        col1X: Float,
        key0X: Float,
        dotX: Float,
        row1Y: Float,
        row4Y: Float
    ): Boolean {
        var lastText = ""
        for (attempt in 1..3) {
            if (stopRequested) return false
            // 等底部系统提示条（如相册访问提示/Toast）消失，它会吃掉 0 与 . 的点击
            waitFor(12000) {
                val s = svc.captureScreen()
                s == null || ScreenVision.isBlackFrame(s) || !ScreenVision.hasBottomOverlay(s)
            }
            sleep(150)
            tapAt(svc, key0X, row4Y)
            tapAt(svc, dotX, row4Y)
            tapAt(svc, key0X, row4Y)
            tapAt(svc, col1X, row1Y)
            sleep(260)
            val shot = svc.captureScreen()
            if (shot != null && !ScreenVision.isBlackFrame(shot)) {
                val crop = cropVertical(shot, 0f, 0.52f)
                lastText = ScreenOcr.recognize(crop)
                if (lastText.contains("0.01")) return true
            }
            // 金额不对：点右上角退格清空后重试
            repeat(6) {
                svc.tapNormalized(box.cx, row1Y, TAP_DURATION_MS)
                sleep(90)
            }
        }
        AppLog.log(context, "REG", "amount verify failed text=${lastText.replace("\n", " ").take(120)}")
        return lastText.isBlank()
    }

    private fun cropVertical(
        src: Bitmap,
        topFrac: Float,
        bottomFrac: Float
    ): Bitmap {
        val y0 = (src.height * topFrac).toInt().coerceIn(0, src.height - 1)
        val y1 = (src.height * bottomFrac).toInt().coerceIn(y0 + 1, src.height)
        return Bitmap.createBitmap(src, 0, y0, src.width, y1 - y0)
    }

    private fun findTemplate(
        svc: ClickAccessibilityService,
        tpl: Bitmap,
        x0: Float,
        y0: Float,
        x1: Float,
        y1: Float
    ): TemplateMatcher.Match? {
        val s = svc.captureScreen() ?: return null
        if (ScreenVision.isBlackFrame(s)) return null
        return TemplateMatcher.find(s, tpl, x0, y0, x1, y1)
    }

    /** 在截屏里用模板找「转账」入口；没有模板时返回 null */
    private fun findTransferEntry(svc: ClickAccessibilityService): TemplateMatcher.Match? {
        val tpl = transferTemplate ?: return null
        return findTemplate(svc, tpl, 0.35f, 0.70f, 0.85f, 0.94f)
    }

    /** 对当前详情页截图做 OCR，匹配「yyyy年M月d日 HH:mm:ss」转账时间 */
    private fun readDetailTime(svc: ClickAccessibilityService, timeoutMs: Long): String? {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        var result: String? = null
        while (SystemClock.elapsedRealtime() < deadline && !stopRequested) {
            val bmp = svc.captureScreen()
            if (bmp != null && !ScreenVision.isBlackFrame(bmp)) {
                // 裁掉顶部（悬浮窗停靠在左上角，且顶部无关信息较多），只 OCR 中下部
                val crop = cropVertical(bmp, 0.28f, 0.95f)
                val text = ScreenOcr.recognize(crop)
                val m = TIME_REGEX.find(text)
                if (m != null) {
                    result = String.format(
                        Locale.US,
                        "%04d-%02d-%02d %02d:%02d:%02d",
                        m.groupValues[1].toInt(),
                        m.groupValues[2].toInt(),
                        m.groupValues[3].toInt(),
                        m.groupValues[4].toInt(),
                        m.groupValues[5].toInt(),
                        m.groupValues[6].toInt()
                    )
                    break
                }
            }
            sleep(400)
        }
        return result
    }

    // ---------------- 时间与工具 ----------------

    /** 当前时刻所在分钟的下下一个整分（09:30:xx → 09:32:00，北京时间） */
    private fun regressionTargetUtcMs(nowUtcMs: Long): Long {
        return Instant.ofEpochMilli(nowUtcMs)
            .atZone(BEIJING)
            .withSecond(0)
            .withNano(0)
            .plusMinutes(TARGET_MINUTE_OFFSET)
            .toInstant()
            .toEpochMilli()
    }

    private fun tapDigit(svc: ClickAccessibilityService, points: RegressionCalibration.Points, digit: Int) {
        val p = points.digits[digit] ?: return
        svc.tapNormalized(p.first, p.second, TAP_DURATION_MS)
    }

    private fun batteryTempC(): Float? {
        return try {
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val raw = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
            if (raw == Int.MIN_VALUE) null else raw / 10f
        } catch (e: Exception) {
            null
        }
    }

    private fun status(msg: String) {
        onStatus(msg)
    }

    private fun sleep(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private fun waitFor(timeoutMs: Long, cond: () -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (true) {
            if (stopRequested) return false
            try {
                if (cond()) return true
            } catch (e: Exception) {
                // 忽略瞬时异常，继续等待
            }
            if (SystemClock.elapsedRealtime() >= deadline) return false
            sleep(150)
        }
    }

    /** 粗睡 + 最后 40ms 自旋，保证最后一位密码的输入精度 */
    private fun spinUntil(deadlineNanos: Long): Boolean {
        while (true) {
            if (stopRequested) return false
            val remain = deadlineNanos - SystemClock.elapsedRealtimeNanos()
            if (remain <= 0L) return true
            if (remain > SPIN_NS) {
                val sleepMs = (remain / 1_000_000L) - 25L
                val realSleep = when {
                    sleepMs < 1L -> 1L
                    sleepMs > 250L -> 250L
                    else -> sleepMs
                }
                sleep(realSleep)
            }
        }
    }
}
