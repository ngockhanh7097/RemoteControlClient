package com.shop.remotecontrol

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.UUID

data class MacroStep(
    val type: String, // "TAP" hoặc "SWIPE"
    val x1: Float,
    val y1: Float,
    val x2: Float = 0f,
    val y2: Float = 0f,
    val durationMs: Long = 80L,
    val delayAfterMs: Long = 1000L
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("type", type)
        put("x1", x1.toDouble())
        put("y1", y1.toDouble())
        put("x2", x2.toDouble())
        put("y2", y2.toDouble())
        put("durationMs", durationMs)
        put("delayAfterMs", delayAfterMs)
    }

    companion object {
        fun fromJson(obj: JSONObject): MacroStep = MacroStep(
            type = obj.optString("type", "TAP"),
            x1 = obj.optDouble("x1", 500.0).toFloat(),
            y1 = obj.optDouble("y1", 500.0).toFloat(),
            x2 = obj.optDouble("x2", 0.0).toFloat(),
            y2 = obj.optDouble("y2", 0.0).toFloat(),
            durationMs = obj.optLong("durationMs", 80L),
            delayAfterMs = obj.optLong("delayAfterMs", 1000L)
        )
    }
}

data class MacroScript(
    val id: String = UUID.randomUUID().toString(),
    var name: String,
    var loopCount: Int = 1, // 0 = chạy vô hạn tới khi dừng
    var scheduleEnabled: Boolean = false,
    var scheduleHour: Int = 8,
    var scheduleMinute: Int = 0,
    var wakeBeforeRun: Boolean = true,      // Tùy chọn: Bật màn hình trước khi chạy
    var lockAfterFinish: Boolean = false,   // Tùy chọn: Tắt màn hình sau khi chạy xong
    val steps: MutableList<MacroStep> = mutableListOf()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("loopCount", loopCount)
        put("scheduleEnabled", scheduleEnabled)
        put("scheduleHour", scheduleHour)
        put("scheduleMinute", scheduleMinute)
        put("wakeBeforeRun", wakeBeforeRun)
        put("lockAfterFinish", lockAfterFinish)
        val arr = JSONArray()
        steps.forEach { arr.put(it.toJson()) }
        put("steps", arr)
    }

    companion object {
        fun fromJson(obj: JSONObject): MacroScript {
            val list = mutableListOf<MacroStep>()
            val arr = obj.optJSONArray("steps") ?: JSONArray()
            for (i in 0 until arr.length()) {
                list.add(MacroStep.fromJson(arr.getJSONObject(i)))
            }
            return MacroScript(
                id = obj.optString("id", UUID.randomUUID().toString()),
                name = obj.optString("name", "Kịch bản mới"),
                loopCount = obj.optInt("loopCount", 1),
                scheduleEnabled = obj.optBoolean("scheduleEnabled", false),
                scheduleHour = obj.optInt("scheduleHour", 8),
                scheduleMinute = obj.optInt("scheduleMinute", 0),
                wakeBeforeRun = obj.optBoolean("wakeBeforeRun", true),
                lockAfterFinish = obj.optBoolean("lockAfterFinish", false),
                steps = list
            )
        }
    }
}

object MacroStorage {
    private const val PREF_NAME = "AutoClickMacrosPref"
    private const val KEY_SCRIPTS = "saved_scripts_json"

    fun getAllScripts(context: Context): MutableList<MacroScript> {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_SCRIPTS, "[]") ?: "[]"
        val result = mutableListOf<MacroScript>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                result.add(MacroScript.fromJson(arr.getJSONObject(i)))
            }
        } catch (_: Exception) {}
        return result
    }

    fun getScriptById(context: Context, id: String): MacroScript? {
        return getAllScripts(context).firstOrNull { it.id == id }
    }

    fun saveOrUpdateScript(context: Context, script: MacroScript) {
        val list = getAllScripts(context)
        val idx = list.indexOfFirst { it.id == script.id }
        if (idx >= 0) {
            list[idx] = script
        } else {
            list.add(0, script)
        }
        persistList(context, list)
        syncScheduleAlarm(context, script)
    }

    fun renameScript(context: Context, id: String, newName: String) {
        val list = getAllScripts(context)
        val item = list.firstOrNull { it.id == id } ?: return
        item.name = newName.trim().ifEmpty { item.name }
        persistList(context, list)
    }

    fun deleteScript(context: Context, id: String) {
        val list = getAllScripts(context)
        val item = list.firstOrNull { it.id == id }
        if (item != null) {
            item.scheduleEnabled = false
            syncScheduleAlarm(context, item)
            list.removeAll { it.id == id }
            persistList(context, list)
        }
    }

    private fun persistList(context: Context, list: List<MacroScript>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SCRIPTS, arr.toString())
            .apply()
    }

    fun syncScheduleAlarm(context: Context, script: MacroScript) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(context, MacroAlarmReceiver::class.java).apply {
            action = "ACTION_RUN_SCHEDULED_MACRO"
            putExtra("SCRIPT_ID", script.id)
        }
        val reqCode = script.id.hashCode()
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            reqCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        alarmManager.cancel(pendingIntent)
        if (!script.scheduleEnabled) return

        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, script.scheduleHour)
            set(Calendar.MINUTE, script.scheduleMinute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= System.currentTimeMillis()) {
                add(Calendar.DAY_OF_YEAR, 1)
            }
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !alarmManager.canScheduleExactAlarms()) {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pendingIntent)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pendingIntent)
            } else {
                alarmManager.setExact(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pendingIntent)
            }
        } catch (_: Exception) {}
    }
}
