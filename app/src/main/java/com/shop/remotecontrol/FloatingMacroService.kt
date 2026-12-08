package com.shop.remotecontrol

import android.app.*
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.text.InputType
import android.view.*
import android.widget.*
import androidx.core.app.NotificationCompat

class FloatingMacroService : Service() {

    companion object {
        var isRunning = false
        const val CHANNEL_ID = "FloatingMacroChannel"
        const val ACTION_SHOW = "ACTION_SHOW_OVERLAY"
        const val ACTION_HIDE = "ACTION_HIDE_OVERLAY"
    }

    private lateinit var windowManager: WindowManager
    private var controlBarView: View? = null
    private lateinit var barParams: WindowManager.LayoutParams

    private val targetViews = mutableListOf<View>()
    private val targetParams = mutableListOf<WindowManager.LayoutParams>()
    private val draftSteps = mutableListOf<MacroStep>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_HIDE) {
            stopOverlay()
            return START_NOT_STICKY
        }

        if (!isRunning) {
            startForeground(102, buildNotification())
            showFloatingBar()
            isRunning = true
        }
        return START_STICKY
    }

    private fun getOverlayWindowType(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
    }

    private fun dpToPx(dp: Int): Int = (dp * resources.displayMetrics.density).toInt()

    private fun showFloatingBar() {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpToPx(8), dpToPx(8), dpToPx(8), dpToPx(8))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E60F172A"))
                cornerRadius = dpToPx(14).toFloat()
                setStroke(dpToPx(1), Color.parseColor("#3B82F6"))
            }
        }

        val dragHandle = TextView(this).apply {
            text = "✥ Kéo thanh này"
            textSize = 11f
            setTextColor(Color.parseColor("#94A3B8"))
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dpToPx(6))
        }
        bar.addView(dragHandle)

        fun makeBtn(label: String, bgHex: String, onClick: () -> Unit): TextView {
            return TextView(this).apply {
                text = label
                textSize = 12f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                setPadding(dpToPx(10), dpToPx(8), dpToPx(10), dpToPx(8))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor(bgHex))
                    cornerRadius = dpToPx(8).toFloat()
                }
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dpToPx(6) }
                layoutParams = lp
                setOnClickListener { onClick() }
            }
        }

        bar.addView(makeBtn("▶ Chạy thử", "#059669") {
            if (draftSteps.isEmpty()) {
                Toast.makeText(this, "Hãy bấm '+ Điểm' để thêm vị trí chạm trước!", Toast.LENGTH_SHORT).show()
            } else {
                val tempScript = MacroScript(name = "Chạy thử", loopCount = 1, steps = draftSteps.toMutableList())
                RemoteAccessibilityService.instance?.runMacroScript(tempScript)
            }
        })

        bar.addView(makeBtn("⏹ Dừng chạy", "#DC2626") {
            RemoteAccessibilityService.instance?.stopMacroScript()
            Toast.makeText(this, "Đã dừng Auto Click", Toast.LENGTH_SHORT).show()
        })

        bar.addView(makeBtn("+ Điểm chạm", "#2563EB") {
            addTapTargetMarker()
        })

        bar.addView(makeBtn("+ Vuốt lên", "#0284C7") {
            addSwipeUpStep()
        })

        bar.addView(makeBtn("💾 Lưu lại", "#D97706") {
            showSaveDialog()
        })

        bar.addView(makeBtn("↩ Xóa bước cuối", "#475569") {
            removeLastMarker()
        })

        bar.addView(makeBtn("✖ Đóng thanh", "#334155") {
            stopOverlay()
        })

        barParams = WindowManager.LayoutParams(
            dpToPx(118),
            WindowManager.LayoutParams.WRAP_CONTENT,
            getOverlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dpToPx(12)
            y = dpToPx(160)
        }

        // Kéo thả thanh công cụ
        dragHandle.setOnTouchListener(object : View.OnTouchListener {
            private var initX = 0
            private var initY = 0
            private var touchX = 0f
            private var touchY = 0f

            override fun onTouch(v: View?, event: MotionEvent): Boolean {
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        initX = barParams.x
                        initY = barParams.y
                        touchX = event.rawX
                        touchY = event.rawY
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        barParams.x = initX + (event.rawX - touchX).toInt()
                        barParams.y = initY + (event.rawY - touchY).toInt()
                        windowManager.updateViewLayout(bar, barParams)
                        return true
                    }
                }
                return false
            }
        })

        controlBarView = bar
        windowManager.addView(bar, barParams)
    }

    private fun addTapTargetMarker() {
        val index = draftSteps.size
        val dm = resources.displayMetrics
        val defaultX = dm.widthPixels / 2f
        val defaultY = dm.heightPixels / 2f + dpToPx(index * 16)

        val step = MacroStep(
            type = "TAP",
            x1 = defaultX,
            y1 = defaultY,
            durationMs = 80L,
            delayAfterMs = 1000L
        )
        draftSteps.add(step)

        val size = dpToPx(42)
        val marker = TextView(this).apply {
            text = "${index + 1}"
            textSize = 15f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#CC2563EB"))
                setStroke(dpToPx(2), Color.WHITE)
            }
        }

        val params = WindowManager.LayoutParams(
            size,
            size,
            getOverlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (defaultX - size / 2f).toInt()
            y = (defaultY - size / 2f).toInt()
        }

        marker.setOnTouchListener(object : View.OnTouchListener {
            private var initX = 0
            private var initY = 0
            private var touchX = 0f
            private var touchY = 0f
            private var moved = false

            override fun onTouch(v: View?, event: MotionEvent): Boolean {
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        initX = params.x
                        initY = params.y
                        touchX = event.rawX
                        touchY = event.rawY
                        moved = false
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - touchX).toInt()
                        val dy = (event.rawY - touchY).toInt()
                        if (kotlin.math.abs(dx) > 6 || kotlin.math.abs(dy) > 6) moved = true
                        params.x = initX + dx
                        params.y = initY + dy
                        windowManager.updateViewLayout(marker, params)

                        val posIdx = targetViews.indexOf(marker)
                        if (posIdx in draftSteps.indices) {
                            val old = draftSteps[posIdx]
                            draftSteps[posIdx] = old.copy(
                                x1 = params.x + size / 2f,
                                y1 = params.y + size / 2f
                            )
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!moved) {
                            val posIdx = targetViews.indexOf(marker)
                            if (posIdx in draftSteps.indices) {
                                showStepDelayDialog(posIdx)
                            }
                        }
                        return true
                    }
                }
                return false
            }
        })

        targetViews.add(marker)
        targetParams.add(params)
        windowManager.addView(marker, params)
    }

    private fun addSwipeUpStep() {
        val dm = resources.displayMetrics
        val step = MacroStep(
            type = "SWIPE",
            x1 = dm.widthPixels * 0.5f,
            y1 = dm.heightPixels * 0.78f,
            x2 = dm.widthPixels * 0.5f,
            y2 = dm.heightPixels * 0.25f,
            durationMs = 300L,
            delayAfterMs = 1200L
        )
        draftSteps.add(step)
        Toast.makeText(this, "Đã thêm bước ${draftSteps.size}: Vuốt lên", Toast.LENGTH_SHORT).show()
    }

    private fun removeLastMarker() {
        if (draftSteps.isEmpty()) return
        val lastIdx = draftSteps.lastIndex
        val removed = draftSteps.removeAt(lastIdx)
        if (removed.type == "TAP" && targetViews.isNotEmpty()) {
            val v = targetViews.removeAt(targetViews.lastIndex)
            targetParams.removeAt(targetParams.lastIndex)
            try { windowManager.removeView(v) } catch (_: Exception) {}
        }
        Toast.makeText(this, "Đã xóa bước cuối (còn ${draftSteps.size} bước)", Toast.LENGTH_SHORT).show()
    }

    private fun showStepDelayDialog(stepIndex: Int) {
        val step = draftSteps[stepIndex]
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(step.delayAfterMs.toString())
            hint = "Thời gian nghỉ sau khi bấm (ms)"
        }

        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Bước #${stepIndex + 1} - Thời gian chờ (ms)")
            .setMessage("1000 ms = 1 giây chờ trước khi bấm bước tiếp theo:")
            .setView(input)
            .setPositiveButton("Xong") { _, _ ->
                val delayVal = input.text.toString().toLongOrNull() ?: 1000L
                draftSteps[stepIndex] = step.copy(delayAfterMs = delayVal.coerceAtLeast(100L))
            }
            .setNegativeButton("Hủy", null)
            .create()

        dialog.window?.setType(getOverlayWindowType())
        dialog.show()
    }

    private fun showSaveDialog() {
        if (draftSteps.isEmpty()) {
            Toast.makeText(this, "Chưa có thao tác nào để lưu!", Toast.LENGTH_SHORT).show()
            return
        }

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpToPx(18), dpToPx(12), dpToPx(18), dpToPx(6))
        }

        val nameInput = EditText(this).apply {
            hint = "Tên kịch bản (VD: Điểm danh sáng)"
            setText("Kịch bản ${MacroStorage.getAllScripts(this@FloatingMacroService).size + 1}")
        }

        val loopInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = "Số vòng lặp (0 = chạy vô hạn)"
            setText("1")
        }

        layout.addView(TextView(this).apply { text = "Tên kịch bản:" })
        layout.addView(nameInput)
        layout.addView(TextView(this).apply {
            text = "Số lần lặp lại (nhập 0 nếu muốn lặp vô hạn):"
            setPadding(0, dpToPx(8), 0, 0)
        })
        layout.addView(loopInput)

        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Lưu Kịch Bản Auto Click")
            .setView(layout)
            .setPositiveButton("Lưu vào danh sách") { _, _ ->
                val title = nameInput.text.toString().trim().ifEmpty { "Kịch bản mới" }
                val loops = loopInput.text.toString().toIntOrNull() ?: 1
                val script = MacroScript(
                    name = title,
                    loopCount = loops.coerceAtLeast(0),
                    steps = draftSteps.toMutableList()
                )
                MacroStorage.saveOrUpdateScript(this, script)
                Toast.makeText(this, "Đã lưu '$title' (${script.steps.size} bước)", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Hủy", null)
            .create()

        dialog.window?.setType(getOverlayWindowType())
        dialog.show()
    }

    private fun stopOverlay() {
        isRunning = false
        for (v in targetViews) {
            try { windowManager.removeView(v) } catch (_: Exception) {}
        }
        targetViews.clear()
        targetParams.clear()
        draftSteps.clear()

        controlBarView?.let {
            try { windowManager.removeView(it) } catch (_: Exception) {}
        }
        controlBarView = null

        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isRunning) stopOverlay()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL_ID, "Auto Click Overlay", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    private fun buildNotification(): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Thanh công cụ Auto Click đang bật")
            .setContentText("Chạm dấu X trên thanh nổi để tắt")
            .setSmallIcon(android.R.drawable.ic_menu_edit)
            .build()
    }
}
