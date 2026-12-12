package com.shop.remotecontrol

import android.content.Context
import android.content.pm.PackageManager
import android.util.DisplayMetrics
import android.view.WindowManager
import rikka.shizuku.Shizuku
import java.io.BufferedReader
import java.io.InputStreamReader

object ShizukuShellHelper {

    var lastError: String = ""

    fun isReady(): Boolean {
        return try {
            Shizuku.pingBinder() &&
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (t: Throwable) {
            lastError = "isReady: ${t.message}"
            false
        }
    }

    fun requestPermissionIfNeeded(requestCode: Int = 1001) {
        try {
            if (Shizuku.pingBinder() &&
                Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED
            ) {
                Shizuku.requestPermission(requestCode)
            }
        } catch (_: Throwable) {}
    }

    fun exec(command: String): Boolean {
        if (!isReady()) {
            lastError = "Shizuku chưa sẵn sàng (ping=${try { Shizuku.pingBinder() } catch (_: Throwable) { false }})"
            return false
        }
        return try {
            // Gọi qua reflection để tương thích tuyệt đối cả Shizuku v11 và v12
            val method = Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java
            )
            method.isAccessible = true
            val process = method.invoke(null, arrayOf("sh", "-c", command), null, null) as Process

            val errText = BufferedReader(InputStreamReader(process.errorStream)).readText().trim()
            val exitCode = process.waitFor()
            if (exitCode != 0 || errText.isNotEmpty()) {
                lastError = "Exit=$exitCode: $errText"
                false
            } else {
                lastError = "OK: $command"
                true
            }
        } catch (t: Throwable) {
            val cause = t.cause ?: t
            lastError = "${cause.javaClass.simpleName}: ${cause.message}"
            false
        }
    }

    @Suppress("DEPRECATION")
    private fun getScreenResolution(context: Context): Pair<Int, Int> {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val metrics = DisplayMetrics()
        wm.defaultDisplay.getRealMetrics(metrics)
        return Pair(metrics.widthPixels, metrics.heightPixels)
    }

    fun wakeUpScreen(): Boolean = exec("input keyevent 224")

    fun lockScreen(): Boolean = exec("input keyevent 223")

    fun pressBack(): Boolean = exec("input keyevent 4")
    fun pressHome(): Boolean = exec("input keyevent 3")
    fun pressRecents(): Boolean = exec("input keyevent 187")

    fun performTap(context: Context, normX: Float, normY: Float): Boolean {
        val (w, h) = getScreenResolution(context)
        val px = (normX.coerceIn(0f, 1f) * w).toInt()
        val py = (normY.coerceIn(0f, 1f) * h).toInt()
        return exec("input tap $px $py")
    }

    fun performSwipe(
        context: Context,
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long = 250L
    ): Boolean {
        val (w, h) = getScreenResolution(context)
        val x1 = (startX.coerceIn(0f, 1f) * w).toInt()
        val y1 = (startY.coerceIn(0f, 1f) * h).toInt()
        val x2 = (endX.coerceIn(0f, 1f) * w).toInt()
        val y2 = (endY.coerceIn(0f, 1f) * h).toInt()
        return exec("input swipe $x1 $y1 $x2 $y2 $durationMs")
    }

    fun inputText(text: String): Boolean {
        if (text.isEmpty()) return true
        val escaped = text.replace(" ", "%s").replace("\"", "\\\"")
        return exec("input text \"$escaped\"")
    }
}
