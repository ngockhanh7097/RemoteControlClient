package com.shop.remotecontrol

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.text.TextUtils
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.util.UUID

class MainActivity : AppCompatActivity() {

    private lateinit var etDeviceName: EditText
    private lateinit var etSecretToken: EditText
    private lateinit var btnAccessibility: Button
    private lateinit var btnToggleService: Button
    private lateinit var tvStatus: TextView
    private lateinit var btnOpenFloatingMacro: Button
    private lateinit var btnStopAllMacro: Button
    private lateinit var layoutSavedMacros: LinearLayout

    private lateinit var projectionManager: MediaProjectionManager

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            startRemoteService(result.resultCode, result.data!!)
        } else {
            Toast.makeText(this, "Bạn cần cấp quyền quay màn hình để hoạt động!", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        etDeviceName = findViewById(R.id.etDeviceName)
        etSecretToken = findViewById(R.id.etSecretToken)
        btnAccessibility = findViewById(R.id.btnAccessibility)
        btnToggleService = findViewById(R.id.btnToggleService)
        tvStatus = findViewById(R.id.tvStatus)
        btnOpenFloatingMacro = findViewById(R.id.btnOpenFloatingMacro)
        btnStopAllMacro = findViewById(R.id.btnStopAllMacro)
        layoutSavedMacros = findViewById(R.id.layoutSavedMacros)

        projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager

        val prefs = getSharedPreferences("RemotePrefs", Context.MODE_PRIVATE)
        if (!prefs.contains("device_id")) {
            prefs.edit().putString("device_id", "phone_" + UUID.randomUUID().toString().substring(0, 6)).apply()
        }
        etDeviceName.setText(prefs.getString("device_name", Build.MODEL))
        etSecretToken.setText(prefs.getString("secret_token", "MAT_KHAU_BI_MAT_CUA_BAN_123"))

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 100)
            }
        }

        btnAccessibility.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            Toast.makeText(this, "Tìm 'Điều Khiển Từ Xa' và gạt Bật!", Toast.LENGTH_LONG).show()
        }

        btnToggleService.setOnClickListener {
            if (RemoteControlService.isRunning) {
                val stopIntent = Intent(this, RemoteControlService::class.java).apply {
                    action = RemoteControlService.ACTION_STOP
                }
                startService(stopIntent)
                updateUIState(false)
            } else {
                if (!isAccessibilityServiceEnabled()) {
                    Toast.makeText(this, "Vui lòng bật Quyền Trợ Năng trước!", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val token = etSecretToken.text.toString().trim()
                val name = etDeviceName.text.toString().trim().ifEmpty { Build.MODEL }
                if (token.isEmpty()) {
                    Toast.makeText(this, "Vui lòng nhập Mã PIN / Token!", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }

                prefs.edit()
                    .putString("device_name", name)
                    .putString("secret_token", token)
                    .apply()

                screenCaptureLauncher.launch(projectionManager.createScreenCaptureIntent())
            }
        }

        btnOpenFloatingMacro.setOnClickListener {
            if (!isAccessibilityServiceEnabled()) {
                Toast.makeText(this, "Vui lòng bật Quyền Trợ Năng trước!", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
                Toast.makeText(this, "Cấp quyền 'Hiển thị trên ứng dụng khác' rồi bấm lại!", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }

            val showIntent = Intent(this, FloatingMacroService::class.java).apply {
                action = FloatingMacroService.ACTION_SHOW
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(showIntent)
            } else {
                startService(showIntent)
            }
            Toast.makeText(this, "Đã mở thanh Auto Click nổi trên màn hình!", Toast.LENGTH_SHORT).show()
        }

        btnStopAllMacro.setOnClickListener {
            RemoteAccessibilityService.instance?.stopMacroScript()
            Toast.makeText(this, "Đã dừng chạy Auto Click", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onResume() {
        super.onResume()
        updateUIState(RemoteControlService.isRunning)
        renderSavedMacrosList()
    }

    private fun renderSavedMacrosList() {
        layoutSavedMacros.removeAllViews()
        val scripts = MacroStorage.getAllScripts(this)

        if (scripts.isEmpty()) {
            val emptyTv = TextView(this).apply {
                text = "Chưa có kịch bản nào. Bấm 'Mở Thanh Auto Click' ở trên để tạo và lưu."
                setTextColor(Color.parseColor("#64748B"))
                textSize = 13f
                setPadding(12, 16, 12, 16)
            }
            layoutSavedMacros.addView(emptyTv)
            return
        }

        val density = resources.displayMetrics.density
        for (script in scripts) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((14 * density).toInt(), (12 * density).toInt(), (14 * density).toInt(), (12 * density).toInt())
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#1E293B"))
                    cornerRadius = 12 * density
                    setStroke((1 * density).toInt(), Color.parseColor("#334155"))
                }
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (10 * density).toInt() }
                layoutParams = lp
            }

            val loopText = if (script.loopCount == 0) "Vô hạn" else "${script.loopCount} lần"
            val timeStr = String.format("%02d:%02d", script.scheduleHour, script.scheduleMinute)
            val schedText = if (script.scheduleEnabled) "⏰ Hẹn $timeStr" else "Tắt hẹn giờ"

            val titleTv = TextView(this).apply {
                text = script.name
                setTextColor(Color.WHITE)
                textSize = 15f
                setTypeface(null, android.graphics.Typeface.BOLD)
            }

            val infoTv = TextView(this).apply {
                text = "${script.steps.size} bước  •  Lặp: $loopText  •  $schedText"
                setTextColor(Color.parseColor("#94A3B8"))
                textSize = 12f
                setPadding(0, (4 * density).toInt(), 0, (10 * density).toInt())
            }

            val rowBtns = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }

            fun makeSmallBtn(label: String, bgHex: String, weight: Float, onClick: () -> Unit): Button {
                return Button(this).apply {
                    text = label
                    textSize = 11f
                    setTextColor(Color.WHITE)
                    backgroundTintList = android.content.res.ColorStateList.valueOf(Color.parseColor(bgHex))
                    layoutParams = LinearLayout.LayoutParams(0, (38 * density).toInt(), weight).apply {
                        marginEnd = (4 * density).toInt()
                    }
                    setPadding(4, 0, 4, 0)
                    setOnClickListener { onClick() }
                }
            }

            rowBtns.addView(makeSmallBtn("▶ Chạy", "#059669", 1.1f) {
                if (!isAccessibilityServiceEnabled()) {
                    Toast.makeText(this, "Hãy bật Quyền Trợ Năng trước!", Toast.LENGTH_SHORT).show()
                } else {
                    RemoteAccessibilityService.instance?.runMacroScript(script)
                }
            })

            rowBtns.addView(makeSmallBtn("⏰ Lịch", "#2563EB", 1.1f) {
                showScheduleAndLoopDialog(script)
            })

            rowBtns.addView(makeSmallBtn("✏️ Tên", "#475569", 1.0f) {
                showRenameDialog(script)
            })

            rowBtns.addView(makeSmallBtn("🗑", "#DC2626", 0.7f) {
                AlertDialog.Builder(this)
                    .setTitle("Xóa kịch bản?")
                    .setMessage("Xóa '${script.name}' khỏi danh sách?")
                    .setPositiveButton("Xóa") { _, _ ->
                        MacroStorage.deleteScript(this, script.id)
                        renderSavedMacrosList()
                    }
                    .setNegativeButton("Hủy", null)
                    .show()
            })

            card.addView(titleTv)
            card.addView(infoTv)
            card.addView(rowBtns)
            layoutSavedMacros.addView(card)
        }
    }

    private fun showRenameDialog(script: MacroScript) {
        val input = EditText(this).apply {
            setText(script.name)
            setSelection(script.name.length)
        }
        AlertDialog.Builder(this)
            .setTitle("Đổi tên kịch bản")
            .setView(input)
            .setPositiveButton("Lưu tên") { _, _ ->
                MacroStorage.renameScript(this, script.id, input.text.toString())
                renderSavedMacrosList()
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun showScheduleAndLoopDialog(script: MacroScript) {
        val density = resources.displayMetrics.density
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18 * density).toInt(), (12 * density).toInt(), (18 * density).toInt(), (6 * density).toInt())
        }

        val loopEt = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(script.loopCount.toString())
            hint = "0 = vô hạn"
        }

        val cbSchedule = CheckBox(this).apply {
            text = "Bật tự động chạy đúng giờ hẹn"
            isChecked = script.scheduleEnabled
        }

        var pickedHour = script.scheduleHour
        var pickedMinute = script.scheduleMinute

        val btnPickTime = Button(this).apply {
            text = String.format("Chọn giờ chạy: %02d:%02d", pickedHour, pickedMinute)
            setOnClickListener {
                TimePickerDialog(this@MainActivity, { _, h, m ->
                    pickedHour = h
                    pickedMinute = m
                    text = String.format("Chọn giờ chạy: %02d:%02d", pickedHour, pickedMinute)
                }, pickedHour, pickedMinute, true).show()
            }
        }

        val cbWakeBefore = CheckBox(this).apply {
            text = "Bật sáng màn hình trước khi thao tác"
            isChecked = script.wakeBeforeRun
        }

        val cbLockAfter = CheckBox(this).apply {
            text = "Tắt màn hình sau khi thao tác xong"
            isChecked = script.lockAfterFinish
        }

        box.addView(TextView(this).apply { text = "Số vòng lặp (nhập 0 = lặp vô hạn):" })
        box.addView(loopEt)
        box.addView(cbSchedule)
        box.addView(btnPickTime)
        box.addView(cbWakeBefore)
        box.addView(cbLockAfter)

        AlertDialog.Builder(this)
            .setTitle("Cài đặt: ${script.name}")
            .setView(box)
            .setPositiveButton("Lưu cài đặt") { _, _ ->
                script.loopCount = (loopEt.text.toString().toIntOrNull() ?: 1).coerceAtLeast(0)
                script.scheduleEnabled = cbSchedule.isChecked
                script.scheduleHour = pickedHour
                script.scheduleMinute = pickedMinute
                script.wakeBeforeRun = cbWakeBefore.isChecked
                script.lockAfterFinish = cbLockAfter.isChecked
                MacroStorage.saveOrUpdateScript(this, script)
                renderSavedMacrosList()
                Toast.makeText(this, "Đã lưu cấu hình Auto Click!", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun startRemoteService(resultCode: Int, data: Intent) {
        val prefs = getSharedPreferences("RemotePrefs", Context.MODE_PRIVATE)
        val deviceId = prefs.getString("device_id", "android_1")!!
        val deviceName = prefs.getString("device_name", Build.MODEL)!!
        val token = prefs.getString("secret_token", "")!!

        val serviceIntent = Intent(this, RemoteControlService::class.java).apply {
            action = RemoteControlService.ACTION_START
            putExtra("RESULT_CODE", resultCode)
            putExtra("DATA", data)
            putExtra("DEVICE_ID", deviceId)
            putExtra("DEVICE_NAME", deviceName)
            putExtra("TOKEN", token)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(serviceIntent)
        } else {
            startService(serviceIntent)
        }
        updateUIState(true)
    }

    private fun updateUIState(running: Boolean) {
        if (running) {
            btnToggleService.text = "⏹ TẮT ĐIỀU KHIỂN TỪ XA"
            btnToggleService.setBackgroundColor(0xFFDC2626.toInt())
            tvStatus.text = "Trạng thái: ĐANG CHẠY NGẦM (Sẵn sàng nhận lệnh)"
            tvStatus.setTextColor(0xFF10B981.toInt())
        } else {
            btnToggleService.text = "▶ BẬT ĐIỀU KHIỂN TỪ XA"
            btnToggleService.setBackgroundColor(0xFF059669.toInt())
            tvStatus.text = "Trạng thái: Đang tắt"
            tvStatus.setTextColor(0xFF94A3B8.toInt())
        }
    }

    private fun isAccessibilityServiceEnabled(): Boolean {
        val expectedComponent = "$packageName/${RemoteAccessibilityService::class.java.canonicalName}"
        val enabledServices = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val colonSplitter = TextUtils.SimpleStringSplitter(':')
        colonSplitter.setString(enabledServices)
        while (colonSplitter.hasNext()) {
            if (colonSplitter.next().equals(expectedComponent, ignoreCase = true)) return true
        }
        return false
    }
}
