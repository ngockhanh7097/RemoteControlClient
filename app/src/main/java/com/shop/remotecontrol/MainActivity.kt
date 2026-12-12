package com.shop.remotecontrol

import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.shop.remotecontrol.databinding.ActivityMainBinding
import rikka.shizuku.Shizuku

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var projectionManager: MediaProjectionManager

    private val shizukuPermissionListener = Shizuku.OnRequestPermissionResultListener { _, _ ->
        updateUI()
    }

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            startRemoteService(result.resultCode, result.data!!)
        } else {
            Toast.makeText(this, "Bạn cần cấp quyền chia sẻ màn hình để bật!", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)
            ShizukuShellHelper.requestPermissionIfNeeded()
        }

        projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager

        val prefs = getSharedPreferences("RemotePrefs", Context.MODE_PRIVATE)
        binding.edtDeviceName.setText(prefs.getString("device_name", Build.MODEL.replace(" ", "_")))
        binding.edtSecretToken.setText(prefs.getString("secret_token", "MAT_KHAU_BI_MAT_CUA_BAN_123"))

        binding.btnAccessibility.setOnClickListener {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N && !ShizukuShellHelper.isReady()) {
                ShizukuShellHelper.requestPermissionIfNeeded()
                Toast.makeText(this, "Đang yêu cầu quyền Shizuku cho Android 6...", Toast.LENGTH_SHORT).show()
            } else {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }

        binding.btnToggleService.setOnClickListener {
            if (RemoteControlService.isRunning) {
                val stopIntent = Intent(this, RemoteControlService::class.java).apply {
                    action = RemoteControlService.ACTION_STOP
                }
                startService(stopIntent)
                binding.root.postDelayed({ updateUI() }, 300)
            } else {
                val isAndroid6 = Build.VERSION.SDK_INT < Build.VERSION_CODES.N

                if (isAndroid6) {
                    // Trên Android 6.0.1 (Vivo Y66): ưu tiên kiểm tra quyền Shizuku
                    if (!ShizukuShellHelper.isReady()) {
                        ShizukuShellHelper.requestPermissionIfNeeded()
                        Toast.makeText(
                            this,
                            "Vui lòng cấp quyền Shizuku (hoặc bật dịch vụ Shizuku) trước!",
                            Toast.LENGTH_LONG
                        ).show()
                        return@setOnClickListener
                    }
                } else {
                    // Trên Android 7.0+: giữ nguyên kiểm tra Trợ Năng & Device Admin
                    if (RemoteAccessibilityService.instance == null) {
                        Toast.makeText(this, "Vui lòng bật quyền Trợ Năng (Accessibility) trước!", Toast.LENGTH_LONG).show()
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        return@setOnClickListener
                    }

                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
                        val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
                        val adminComponent = ComponentName(this, AdminReceiver::class.java)
                        if (!dpm.isAdminActive(adminComponent)) {
                            Toast.makeText(this, "Vui lòng kích hoạt quyền Tắt màn hình từ xa!", Toast.LENGTH_LONG).show()
                            val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
                                putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, adminComponent)
                                putExtra(
                                    DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                                    "Cần quyền này để tắt/khóa màn hình từ xa trên Android 7-8."
                                )
                            }
                            startActivity(intent)
                            return@setOnClickListener
                        }
                    }
                }

                val name = binding.edtDeviceName.text.toString().trim()
                val token = binding.edtSecretToken.text.toString().trim()
                if (name.isEmpty() || token.isEmpty()) {
                    Toast.makeText(this, "Không được để trống Tên máy và Mã PIN!", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }

                prefs.edit().putString("device_name", name).putString("secret_token", token).apply()
                screenCaptureLauncher.launch(projectionManager.createScreenCaptureIntent())
            }
        }
    }

    override fun onResume() {
        super.onResume()
        updateUI()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
        }
    }

    private fun startRemoteService(resultCode: Int, data: Intent) {
        val rawName = binding.edtDeviceName.text.toString().trim()
        val safeDeviceId = rawName.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        val token = binding.edtSecretToken.text.toString().trim()

        val intent = Intent(this, RemoteControlService::class.java).apply {
            action = RemoteControlService.ACTION_START
            putExtra("RESULT_CODE", resultCode)
            putExtra("DATA", data)
            putExtra("DEVICE_ID", safeDeviceId)
            putExtra("DEVICE_NAME", rawName)
            putExtra("TOKEN", token)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }

        binding.root.postDelayed({ updateUI() }, 300)
    }

    private fun updateUI() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            val isShizukuOk = ShizukuShellHelper.isReady()
            binding.btnAccessibility.text = if (isShizukuOk) {
                "✅ Quyền Shizuku (Android 6): ĐÃ BẬT"
            } else {
                "⚠️ Quyền Shizuku: CHƯA CẤP (Bấm để cấp)"
            }
            binding.btnAccessibility.setBackgroundColor(
                Color.parseColor(if (isShizukuOk) "#065F46" else "#B45309")
            )
        } else {
            val isAccEnabled = RemoteAccessibilityService.instance != null
            binding.btnAccessibility.text = if (isAccEnabled) {
                "✅ Quyền Trợ Năng: ĐÃ BẬT"
            } else {
                "⚠️ Quyền Trợ Năng: CHƯA BẬT (Bấm để bật)"
            }
            binding.btnAccessibility.setBackgroundColor(
                Color.parseColor(if (isAccEnabled) "#065F46" else "#B45309")
            )
        }

        if (RemoteControlService.isRunning) {
            binding.btnToggleService.text = "⏹ TẮT ĐIỀU KHIỂN TỪ XA"
            binding.btnToggleService.setBackgroundColor(Color.parseColor("#DC2626"))
            binding.tvStatus.text = "Trạng thái: ĐANG CHẠY NGẦM (Sẵn sàng nhận lệnh)"
            binding.tvStatus.setTextColor(Color.parseColor("#34D399"))
        } else {
            binding.btnToggleService.text = "▶ BẬT ĐIỀU KHIỂN TỪ XA"
            binding.btnToggleService.setBackgroundColor(Color.parseColor("#059669"))
            binding.tvStatus.text = "Trạng thái: Đang tắt"
            binding.tvStatus.setTextColor(Color.parseColor("#94A3B8"))
        }
    }
}
