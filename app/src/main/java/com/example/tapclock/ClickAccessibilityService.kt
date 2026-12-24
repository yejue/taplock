package com.example.tapclock

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * 无障碍服务：
 * - 注入手势（tap / swipe）；
 * - 为回归采集读取当前窗口节点（微信聊天页/转账页/详情页等可读页面）。
 * 悬浮窗服务与回归采集通过 [instance] 调用。
 */
class ClickAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: ClickAccessibilityService? = null
            private set

        /** 最近一次窗口切换的类名（安全页 root 为空时用于判断页面是否切换） */
        @Volatile
        var lastWindowClass: String? = null
            private set

        @Volatile
        var lastWindowEventAt: Long = 0L
            private set

        /** 截屏前/后回调：用于暂时隐藏悬浮窗，避免自身遮挡截图（识别/OCR） */
        @Volatile
        var beforeScreenshot: (() -> Unit)? = null

        @Volatile
        var afterScreenshot: (() -> Unit)? = null
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        AppLog.log(this, "A11Y", "service connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val cls = event.className?.toString()
            if (!cls.isNullOrBlank()) {
                lastWindowClass = cls
                lastWindowEventAt = android.os.SystemClock.elapsedRealtime()
            }
        }
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        AppLog.log(this, "A11Y", "service unbound")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    fun tap(x: Float, y: Float, durationMs: Long): Boolean {
        val path = Path()
        path.moveTo(x, y)
        return dispatch(path, durationMs)
    }

    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): Boolean {
        val path = Path()
        path.moveTo(x1, y1)
        path.lineTo(x2, y2)
        return dispatch(path, durationMs)
    }

    private fun dispatch(path: Path, durationMs: Long): Boolean {
        val duration = if (durationMs < 1L) 1L else durationMs
        val stroke = GestureDescription.StrokeDescription(path, 0L, duration)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, null)
    }

    // ---------------- 回归采集：窗口读取与点击辅助 ----------------

    fun activeRoot(): AccessibilityNodeInfo? = try {
        rootInActiveWindow
    } catch (e: Exception) {
        null
    }

    fun activePackage(): String? = try {
        activeRoot()?.packageName?.toString()
    } catch (e: Exception) {
        null
    }

    fun screenSize(): Pair<Int, Int> {
        return try {
            if (Build.VERSION.SDK_INT >= 30) {
                val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
                val b = wm.currentWindowMetrics.bounds
                b.width() to b.height()
            } else {
                val dm = resources.displayMetrics
                dm.widthPixels to dm.heightPixels
            }
        } catch (e: Exception) {
            val dm = resources.displayMetrics
            dm.widthPixels to dm.heightPixels
        }
    }

    /** 深度优先遍历当前窗口所有节点（带数量保护） */
    fun findAll(predicate: (AccessibilityNodeInfo) -> Boolean): List<AccessibilityNodeInfo> {
        val root = activeRoot() ?: return emptyList()
        val out = ArrayList<AccessibilityNodeInfo>()
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        var guard = 0
        while (stack.isNotEmpty() && guard < 4000) {
            guard++
            val node = stack.removeLast()
            try {
                if (predicate(node)) out.add(node)
            } catch (e: Exception) {
                // 忽略单个节点异常
            }
            val count = try {
                node.childCount
            } catch (e: Exception) {
                0
            }
            for (i in count - 1 downTo 0) {
                val child = try {
                    node.getChild(i)
                } catch (e: Exception) {
                    null
                }
                if (child != null) stack.addLast(child)
            }
        }
        return out
    }

    fun findNode(predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? =
        findAll(predicate).firstOrNull()

    fun nodeBounds(node: AccessibilityNodeInfo): Rect {
        val r = Rect()
        try {
            node.getBoundsInScreen(r)
        } catch (e: Exception) {
            // 忽略
        }
        return r
    }

    fun tapNode(node: AccessibilityNodeInfo, durationMs: Long): Boolean {
        val r = nodeBounds(node)
        return tap(r.exactCenterX(), r.exactCenterY(), durationMs)
    }

    /** 用归一化(0..1)坐标点击当前屏幕 */
    fun tapNormalized(nx: Float, ny: Float, durationMs: Long): Boolean {
        val (w, h) = screenSize()
        return tap(nx * w, ny * h, durationMs)
    }

    /** 对输入框设置文本 */
    fun setNodeText(node: AccessibilityNodeInfo, text: String): Boolean {
        return try {
            val args = Bundle()
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        } catch (e: Exception) {
            false
        }
    }

    fun globalBack(): Boolean = try {
        performGlobalAction(GLOBAL_ACTION_BACK)
    } catch (e: Exception) {
        false
    }

    /** 截取当前屏幕（Android 11+）；安全页会得到黑屏，可据此判断当前页面 */
    fun captureScreen(): Bitmap? {
        if (Build.VERSION.SDK_INT < 30) return null
        val latch = java.util.concurrent.CountDownLatch(1)
        var out: Bitmap? = null
        val task = Runnable {
            try {
                takeScreenshot(
                    android.view.Display.DEFAULT_DISPLAY,
                    mainExecutor,
                    object : TakeScreenshotCallback {
                        override fun onSuccess(result: ScreenshotResult) {
                            try {
                                val hb = result.hardwareBuffer
                                val wrapped = Bitmap.wrapHardwareBuffer(hb, result.colorSpace)
                                out = wrapped?.copy(Bitmap.Config.ARGB_8888, false)
                                hb.close()
                            } catch (e: Exception) {
                                out = null
                            } finally {
                                latch.countDown()
                            }
                        }

                        override fun onFailure(errorCode: Int) {
                            latch.countDown()
                        }
                    }
                )
            } catch (e: Exception) {
                latch.countDown()
            }
        }
        try {
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                task.run()
            } else {
                val before = beforeScreenshot
                val after = afterScreenshot
                if (before != null) {
                    try {
                        before.invoke()
                        Thread.sleep(90)
                    } catch (e: Exception) {
                        // 忽略
                    }
                }
                android.os.Handler(android.os.Looper.getMainLooper()).post(task)
                latch.await(2, java.util.concurrent.TimeUnit.SECONDS)
                if (after != null) {
                    try {
                        after.invoke()
                    } catch (e: Exception) {
                        // 忽略
                    }
                }
                return out
            }
            latch.await(2, java.util.concurrent.TimeUnit.SECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        return out
    }
}
