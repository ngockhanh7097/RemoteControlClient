package com.shop.remotecontrol

import android.content.Context
import android.content.pm.PackageManager
import android.util.DisplayMetrics
import android.view.WindowManager
import rikka.shizuku.Shizuku

object ShizukuShellHelper {

    fun isReady(): Boolean {
        return try {
            Shizuku.pingBinder() &&
                Shizuku.getVersion() >= 11 &&
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (_: Exception) {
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
        } catch (_: Exception) {}
    }

    fun exec(command: String): Boolean {
        if (!isReady()) return false
        return try {
            val process = Shizuku.newProcess(arrayOf("sh", "-c", command), null, null)
            process.waitFor() == 0
        } catch (e: Exception) {
            e.printStackTrace()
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

    // Bật sáng màn hình vật lý
    fun wakeUpScreen(): Boolean = exec("input keyevent 224")

    // Tắt hẳn màn hình vật lý (như bấm nút Nguồn)
    fun lockScreen(): Boolean = exec("input keyevent 223")

    // Các phím điều hướng cơ bản
    fun pressBack(): Boolean = exec("input keyevent 4")
    fun pressHome(): Boolean = exec("input keyevent 3")
    fun pressRecents(): Boolean = exec("input keyevent 187")

    // Chạm theo tọa độ chuẩn hóa (0.0 -> 1.0)
    fun performTap(context: Context, normX: Float, normY: Float): Boolean {
        val (w, h) = getScreenResolution(context)
        val px = (normX.coerceIn(0f, 1f) * w).toInt()
        val py = (normY.coerceIn(0f, 1f) * h).toInt()
        return exec("input tap $px $py")
    }

    // Vuốt theo tọa độ chuẩn hóa (0.0 -> 1.0)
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

    // Nhập chữ tiếng Anh/số không dấu qua shell
    fun inputText(text: String): Boolean {
        if (text.isEmpty()) return true
        val escaped = text.replace(" ", "%s").replace("\"", "\\\"")
        return exec("input text \"$escaped\"")
    }
}
