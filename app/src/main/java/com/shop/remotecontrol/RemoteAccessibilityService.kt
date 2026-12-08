package com.shop.remotecontrol

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast

class RemoteAccessibilityService : AccessibilityService() {

    companion object {
        var instance: RemoteAccessibilityService? = null
    }

    private val macroHandler = Handler(Looper.getMainLooper())
    private var isMacroRunning = false
    private var macroToken = 0

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {
        stopMacroScript()
    }

    override fun onDestroy() {
        super.onDestroy()
        stopMacroScript()
        if (instance == this) instance = null
    }

    // Thực thi kịch bản Auto Click đã lưu theo số vòng lặp
    fun runMacroScript(script: MacroScript) {
        if (script.steps.isEmpty()) return
        stopMacroScript()

        isMacroRunning = true
        macroToken++
        val currentToken = macroToken

        Toast.makeText(this, "Bắt đầu chạy: ${script.name}", Toast.LENGTH_SHORT).show()
        executeStepRecursive(script, 0, 0, currentToken)
    }

    fun stopMacroScript() {
        isMacroRunning = false
        macroToken++
        macroHandler.removeCallbacksAndMessages(null)
    }

    private fun executeStepRecursive(
        script: MacroScript,
        stepIndex: Int,
        completedLoops: Int,
        token: Int
    ) {
        if (!isMacroRunning || token != macroToken) return

        // Kiểm tra hoàn thành 1 vòng lặp
        if (stepIndex >= script.steps.size) {
            val nextLoop = completedLoops + 1
            if (script.loopCount > 0 && nextLoop >= script.loopCount) {
                isMacroRunning = false
                Toast.makeText(this, "Hoàn thành: ${script.name}", Toast.LENGTH_SHORT).show()
                if (script.lockAfterFinish) {
                    macroHandler.postDelayed({ lockDeviceScreen() }, 600L)
                }
                return
            }
            // Tiếp tục vòng lặp kế tiếp
            executeStepRecursive(script, 0, nextLoop, token)
            return
        }

        val step = script.steps[stepIndex]
        if (step.type == "SWIPE") {
            performAbsoluteSwipe(step.x1, step.y1, step.x2, step.y2, step.durationMs)
        } else {
            performAbsoluteTap(step.x1, step.y1, step.durationMs)
        }

        val waitMs = (step.durationMs + step.delayAfterMs).coerceAtLeast(150L)
        macroHandler.postDelayed({
            executeStepRecursive(script, stepIndex + 1, completedLoops, token)
        }, waitMs)
    }

    fun performAbsoluteTap(x: Float, y: Float, durationMs: Long = 70L) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0, durationMs.coerceAtLeast(30L))
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        dispatchGesture(gesture, null, null)
    }

    fun performAbsoluteSwipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 250L) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, durationMs.coerceAtLeast(100L))
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        dispatchGesture(gesture, null, null)
    }

    // Các hàm điều khiển từ xa theo tọa độ tương đối (0.0 - 1.0)
    fun performTap(normX: Float, normY: Float, durationMs: Long = 60L) {
        val dm = resources.displayMetrics
        performAbsoluteTap(normX * dm.widthPixels, normY * dm.heightPixels, durationMs)
    }

    fun performSwipe(normX1: Float, normY1: Float, normX2: Float, normY2: Float, durationMs: Long = 250L) {
        val dm = resources.displayMetrics
        performAbsoluteSwipe(
            normX1 * dm.widthPixels,
            normY1 * dm.heightPixels,
            normX2 * dm.widthPixels,
            normY2 * dm.heightPixels,
            durationMs
        )
    }

    fun lockDeviceScreen() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
        }
    }

    fun inputText(text: String) {
        val rootNode = rootInActiveWindow ?: return
        val focusedNode = findFocusedInputNode(rootNode)
        if (focusedNode != null) {
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            focusedNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        }
    }

    private fun findFocusedInputNode(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isFocused && node.isEditable) return node
        for (i in 0 until node.childCount) {
            val res = findFocusedInputNode(node.getChild(i))
            if (res != null) return res
        }
        return null
    }
}
