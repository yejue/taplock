package com.example.tapclock

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream

/**
 * 回归采集配置页：
 * - 支付密码页/完成页是安全页，安卓通常无法截屏，因此支持「按屏幕尺寸预估」坐标，
 *   在按本机屏幕比例绘制的示意预览里拖动圆点微调；
 * - 仍保留截图上传通道（若能拿到截图则自动识别；纯色截图自动回退到尺寸预估）；
 * - 设置支付密码、起始延迟与步进。
 */
class RegressionSetupActivity : Activity() {

    companion object {
        private const val REQ_PASSWORD_SHOT = 201
        private const val REQ_FINISH_SHOT = 202
        private const val REQ_FULL_PWD = 203
        private const val REQ_FULL_FINISH = 204
        private const val PREVIEW_MAX_WIDTH = 720
    }

    private data class ScreenMetrics(val w: Int, val h: Int, val density: Float, val navBottom: Int)

    private lateinit var prefs: Prefs
    private lateinit var cvPassword: CalibrationView
    private lateinit var cvFinish: CalibrationView
    private lateinit var tvPasswordShotStatus: TextView
    private lateinit var tvFinishShotStatus: TextView
    private lateinit var tvEstimateStatus: TextView
    private lateinit var etPassword: EditText
    private lateinit var etStartDelay: EditText
    private lateinit var etStep: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        setContentView(R.layout.activity_regression_setup)

        cvPassword = findViewById(R.id.cvPassword)
        cvFinish = findViewById(R.id.cvFinish)
        cvPassword.showDigits = true
        cvFinish.showDigits = false
        tvPasswordShotStatus = findViewById(R.id.tvPasswordShotStatus)
        tvFinishShotStatus = findViewById(R.id.tvFinishShotStatus)
        tvEstimateStatus = findViewById(R.id.tvEstimateStatus)
        etPassword = findViewById(R.id.etRegPassword)
        etStartDelay = findViewById(R.id.etRegStartDelay)
        etStep = findViewById(R.id.etRegStep)

        findViewById<Button>(R.id.btnFullCalPassword).setOnClickListener {
            openFullscreenCal(FullscreenCalibrationView.MODE_KEYPAD, REQ_FULL_PWD)
        }
        findViewById<Button>(R.id.btnFullCalFinish).setOnClickListener {
            openFullscreenCal(FullscreenCalibrationView.MODE_FINISH, REQ_FULL_FINISH)
        }
        findViewById<Button>(R.id.btnPickPasswordShot).setOnClickListener { pickImage(REQ_PASSWORD_SHOT) }
        findViewById<Button>(R.id.btnPickFinishShot).setOnClickListener { pickImage(REQ_FINISH_SHOT) }
        findViewById<Button>(R.id.btnEstimateRegression).setOnClickListener { applyEstimate(true) }
        findViewById<Button>(R.id.btnSaveRegression).setOnClickListener { saveAndEnable() }

        etPassword.setText(prefs.regPassword)
        etStartDelay.setText(prefs.regStartDelayMs.toString())
        etStep.setText(prefs.regStepMs.toString())

        loadExisting()
    }

    private fun screenMetrics(): ScreenMetrics {
        val dm = resources.displayMetrics
        return try {
            if (Build.VERSION.SDK_INT >= 30) {
                val wm = getSystemService(WindowManager::class.java)
                val metrics = wm.currentWindowMetrics
                val b = metrics.bounds
                val nav = metrics.windowInsets.getInsets(WindowInsets.Type.navigationBars()).bottom
                ScreenMetrics(b.width(), b.height(), dm.density, nav)
            } else {
                ScreenMetrics(dm.widthPixels, dm.heightPixels, dm.density, 0)
            }
        } catch (e: Exception) {
            ScreenMetrics(dm.widthPixels, dm.heightPixels, dm.density, 0)
        }
    }

    private fun applyScreenAspect() {
        val m = screenMetrics()
        val aspect = m.h.toFloat() / m.w
        cvPassword.aspectRatio = aspect
        cvFinish.aspectRatio = aspect
    }

    /** 按当前屏幕尺寸预估坐标，并切到示意预览（清除截图绑定） */
    private fun applyEstimate(showToast: Boolean) {
        val m = screenMetrics()
        applyScreenAspect()
        val est = RegressionCalibration.estimateFromScreen(m.w, m.h, m.density, m.navBottom)
        prefs.regPasswordShot = ""
        prefs.regFinishShot = ""
        cvPassword.setBitmap(null)
        cvFinish.setBitmap(null)
        cvPassword.setDigits(est.digits)
        cvPassword.keypadMode = true
        cvFinish.setFinish(est.finish)
        tvPasswordShotStatus.text = "当前使用模拟键盘：拖动整体移动，拖右下角圆点缩放"
        tvFinishShotStatus.text = "当前使用屏幕尺寸预估（示意图），可拖动「完」圆点微调"
        tvEstimateStatus.text = "已按 ${m.w}×${m.h}（导航栏 ${m.navBottom}px）预估，调整下方模拟键盘后保存"
        if (showToast) toast("已按屏幕尺寸生成坐标")
    }

    private fun loadExisting() {
        applyScreenAspect()
        val (peekedPoints, peekedCurrent) = RegressionCalibration.peek(prefs)
        val savedPoints = if (peekedCurrent) peekedPoints else null

        val pwdBmp = prefs.regPasswordShot.takeIf { it.isNotBlank() }?.let { decodeSampled(it) }
        val finishBmp = prefs.regFinishShot.takeIf { it.isNotBlank() }?.let { decodeSampled(it) }
        if (pwdBmp != null) cvPassword.setBitmap(pwdBmp)
        if (finishBmp != null) cvFinish.setBitmap(finishBmp)

        if (savedPoints != null) {
            cvPassword.setDigits(savedPoints.digits)
            cvPassword.keypadMode = (pwdBmp == null)
            cvFinish.setFinish(savedPoints.finish)
            tvPasswordShotStatus.text =
                if (pwdBmp != null) "已载入上次校准；可拖动圆点微调"
                else "已载入上次校准：拖动模拟键盘整体移动，拖右下角圆点缩放"
            tvFinishShotStatus.text =
                if (finishBmp != null) "已载入上次校准；可拖动圆点微调" else "已载入上次校准（屏幕尺寸预估示意），可拖动「完」圆点微调"
            return
        }

        // 首次打开：能识别截图就用截图，否则直接按屏幕尺寸预估填好
        var digits = if (pwdBmp != null) ScreenshotAnalyzer.detectPasswordKeypad(pwdBmp) else emptyMap()
        if (digits.size != 10) {
            val est = RegressionCalibration.estimateFromScreen(
                screenMetrics().w,
                screenMetrics().h,
                screenMetrics().density,
                screenMetrics().navBottom
            )
            digits = est.digits
        }
        var finish = if (finishBmp != null) ScreenshotAnalyzer.detectFinishButton(finishBmp) else null
        if (finish == null) {
            finish = RegressionCalibration.estimateFromScreen(
                screenMetrics().w,
                screenMetrics().h,
                screenMetrics().density,
                screenMetrics().navBottom
            ).finish
        }
        cvPassword.setDigits(digits)
        cvPassword.keypadMode = (pwdBmp == null)
        cvFinish.setFinish(finish)
        tvPasswordShotStatus.text =
            if (pwdBmp != null) "已上传截图；可拖动圆点微调" else "未上传截图：拖动模拟键盘整体移动，拖右下角圆点缩放"
        tvFinishShotStatus.text =
            if (finishBmp != null) "已上传截图；可拖动圆点微调" else "未上传截图，拖动「完」圆点微调到完成按钮位置"
        tvEstimateStatus.text = "已按本机屏幕尺寸预填；拖动下方模拟键盘/圆点微调后保存"
    }

    private fun openFullscreenCal(mode: String, req: Int) {
        val i = Intent(this, FullscreenCalibrationActivity::class.java)
            .putExtra(FullscreenCalibrationActivity.EXTRA_MODE, mode)
        startActivityForResult(i, req)
    }

    private fun pickImage(requestCode: Int) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
        }
        try {
            startActivityForResult(intent, requestCode)
        } catch (e: Exception) {
            toast("无法打开图片选择器")
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode == RESULT_OK && (requestCode == REQ_FULL_PWD || requestCode == REQ_FULL_FINISH)) {
            loadExisting()
            toast("全屏校准已保存，可继续调整或直接保存并启用")
            return
        }
        if (resultCode != RESULT_OK) return
        val uri: Uri = data?.data ?: return
        if (requestCode == REQ_PASSWORD_SHOT) {
            val file = copyToFiles(uri, "regression_password.png") ?: run {
                toast("读取图片失败")
                return
            }
            val bmp = decodeSampled(file.absolutePath) ?: run {
                toast("解析图片失败")
                return
            }
            if (isBlankBitmap(bmp)) {
                toast("截图是纯色（安全页被系统拦截），已改用屏幕尺寸预估")
                applyEstimate(false)
                return
            }
            prefs.regPasswordShot = file.absolutePath
            cvPassword.keypadMode = false
            cvPassword.setBitmap(bmp)
            val detected = ScreenshotAnalyzer.detectPasswordKeypad(bmp)
            if (detected.size == 10) {
                cvPassword.setDigits(detected)
                tvPasswordShotStatus.text = "已上传 · 自动识别 10 键成功，可拖动圆点微调"
            } else {
                cvPassword.setDigits(RegressionCalibration.defaultPoints().digits)
                tvPasswordShotStatus.text = "已上传 · 自动识别未命中，请按实际键位拖动圆点"
            }
            toast("密码页截图已更新")
        } else if (requestCode == REQ_FINISH_SHOT) {
            val file = copyToFiles(uri, "regression_finish.png") ?: run {
                toast("读取图片失败")
                return
            }
            val bmp = decodeSampled(file.absolutePath) ?: run {
                toast("解析图片失败")
                return
            }
            if (isBlankBitmap(bmp)) {
                toast("截图是纯色（安全页被系统拦截），已改用屏幕尺寸预估")
                applyEstimate(false)
                return
            }
            prefs.regFinishShot = file.absolutePath
            cvFinish.setBitmap(bmp)
            val detected = ScreenshotAnalyzer.detectFinishButton(bmp)
            if (detected != null) {
                cvFinish.setFinish(detected)
                tvFinishShotStatus.text = "已上传 · 自动识别「完成」按钮成功，可拖动圆点微调"
            } else {
                cvFinish.setFinish(RegressionCalibration.defaultPoints().finish)
                tvFinishShotStatus.text = "已上传 · 自动识别未命中，请拖动圆点到「完成」按钮"
            }
            toast("完成页截图已更新")
        }
    }

    /** 安全页截屏可能得到纯黑/纯白图，采样判断是否几乎没有亮度变化 */
    private fun isBlankBitmap(bmp: Bitmap): Boolean {
        if (bmp.width <= 0 || bmp.height <= 0) return true
        var minL = 255
        var maxL = 0
        val stepX = (bmp.width / 16).coerceAtLeast(1)
        val stepY = (bmp.height / 16).coerceAtLeast(1)
        var y = 0
        while (y < bmp.height) {
            var x = 0
            while (x < bmp.width) {
                val c = bmp.getPixel(x, y)
                val l = (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000
                if (l < minL) minL = l
                if (l > maxL) maxL = l
                x += stepX
            }
            y += stepY
        }
        return maxL - minL < 12
    }

    private fun copyToFiles(uri: Uri, name: String): File? {
        return try {
            val dir = File(filesDir, "regression").apply { mkdirs() }
            val dest = File(dir, name)
            contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(dest).use { output -> input.copyTo(output) }
            } ?: return null
            dest
        } catch (e: Exception) {
            null
        }
    }

    private fun decodeSampled(path: String): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / sample > PREVIEW_MAX_WIDTH) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            BitmapFactory.decodeFile(path, opts)
        } catch (e: Exception) {
            null
        }
    }

    private fun saveAndEnable() {
        val pwd = etPassword.text.toString().trim()
        if (pwd.length != 6 || pwd.any { !it.isDigit() }) {
            toast("支付密码需为 6 位数字")
            return
        }
        val startDelay = etStartDelay.text.toString().trim().toLongOrNull()
        if (startDelay == null || startDelay < 0L) {
            toast("起始延迟请填不小于 0 的毫秒数")
            return
        }
        val step = etStep.text.toString().trim().toLongOrNull()
        if (step == null || step <= 0L) {
            toast("成功步进请填大于 0 的毫秒数")
            return
        }
        val digits = cvPassword.digitsSnapshot()
        if (digits.size < 10) {
            toast("密码页数字键坐标不完整")
            return
        }
        val finishPoint = cvFinish.finishSnapshot()
        if (finishPoint == null) {
            toast("完成按钮坐标缺失")
            return
        }
        RegressionCalibration.save(prefs, digits, finishPoint)
        prefs.regPassword = pwd
        prefs.regStartDelayMs = startDelay
        prefs.regStepMs = step
        prefs.regressionEnabled = true
        AppLog.log(this, "REG_CONFIG", "saved startDelay=${startDelay}ms step=${step}ms")
        toast("已保存并启用回归采集")
        finish()
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
