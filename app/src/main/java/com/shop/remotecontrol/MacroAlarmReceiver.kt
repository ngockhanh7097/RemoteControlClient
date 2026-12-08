package com.shop.remotecontrol

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.PowerManager

class MacroAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val scriptId = intent?.getStringExtra("SCRIPT_ID") ?: return
        val script = MacroStorage.getScriptById(context, scriptId) ?: return

        // Đặt lại lịch cho ngày hôm sau
        if (script.scheduleEnabled) {
            MacroStorage.syncScheduleAlarm(context, script)
        }

        if (script.wakeBeforeRun) {
            // Tùy chọn Bật màn hình trước khi thao tác được tích chọn
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            @Suppress("DEPRECATION")
            val wakeLock = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "RemoteControl:MacroScheduleWake"
            )
            wakeLock.acquire(15000L)

            Handler(Looper.getMainLooper()).postDelayed({
                RemoteAccessibilityService.instance?.runMacroScript(script)
            }, 1800L)
        } else {
            // Chạy ngay không cần đánh thức màn hình
            RemoteAccessibilityService.instance?.runMacroScript(script)
        }
    }
}
