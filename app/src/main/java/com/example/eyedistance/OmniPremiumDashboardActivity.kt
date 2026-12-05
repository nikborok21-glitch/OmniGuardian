package com.example.eyedistance

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat

class OmniPremiumDashboardActivity : ComponentActivity() {

    private lateinit var statusText: TextView
    private lateinit var telemetryText: TextView
    private lateinit var deviceProfileText: TextView

    private val uiHandler = Handler(Looper.getMainLooper())
    private var isMonitoring = false
    private var fallbackGuardian: ZeroPermissionFallbackGuardian? = null

    private val telemetryRunnable = object : Runnable {
        override fun run() {
            if (isMonitoring) {
                val camOk = hasPermission(Manifest.permission.CAMERA)
                val micOk = hasPermission(Manifest.permission.RECORD_AUDIO)
                val overlayOk = canDrawOverlaysSafe()

                telemetryText.text = buildString {
                    appendLine("• Оптика (MediaPipe + Пуркинье): ${if (camOk) "АКТИВНА" else "ОЖИДАЕТ ПРАВ"}")
                    appendLine("• Акустика (FHSS-сонар): ${if (micOk) "АКТИВНА" else "ОЖИДАЕТ ПРАВ"}")
                    appendLine("• Защитный оверлей: ${if (overlayOk) "РАЗРЕШЁН" else "РЕЗЕРВНЫЙ ВИБРО-ЩИТ"}")
                }
            }
            uiHandler.postDelayed(this, 1000L)
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        evaluateAndStartProtection()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val profile = SymbioticChaosReactorV22.analyzeDeviceChaosProfile(this)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(56, 96, 56, 56)
            setBackgroundColor(0xFF0D1117.toInt())
        }

        val title = TextView(this).apply {
            text = "OMNI-GUARDIAN // UNIVERSAL CORE"
            textSize = 21f
            setTextColor(0xFF58A6FF.toInt())
        }

        deviceProfileText = TextView(this).apply {
            text = "Устройство: ${Build.MANUFACTURER.uppercase()} ${Build.MODEL} | ОЗУ: ${profile.totalRamMb} МБ | Интервал: ${profile.targetFrameIntervalMs} мс"
            textSize = 12f
            setTextColor(0xFF79C0FF.toInt())
            setPadding(0, 12, 0, 24)
        }

        statusText = TextView(this).apply {
            text = "Статус: Готов к запуску"
            textSize = 16f
            setTextColor(0xFFC9D1D9.toInt())
            setPadding(0, 8, 0, 20)
        }

        telemetryText = TextView(this).apply {
            text = "Нажмите «ЗАПУСТИТЬ ЗАЩИТУ» для калибровки контуров"
            textSize = 14f
            setTextColor(0xFF8B949E.toInt())
            setPadding(0, 0, 0, 36)
        }

        val startBtn = Button(this).apply {
            text = "ЗАПУСТИТЬ ЗАЩИТУ"
            setOnClickListener { requestAllPermissions() }
        }

        val testFogBtn = Button(this).apply {
            text = "ТЕСТ ВИБРО-ЩИТА"
            setOnClickListener {
                SymbioticChaosReactorV22.pulseLumiHapticKnock(this@OmniPremiumDashboardActivity)
                Toast.makeText(
                    this@OmniPremiumDashboardActivity,
                    "Тактильный импульс щита проверен",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        val stopBtn = Button(this).apply {
            text = "ОСТАНОВИТЬ"
            setOnClickListener { stopAllProtection() }
        }

        layout.addView(title)
        layout.addView(deviceProfileText)
        layout.addView(statusText)
        layout.addView(telemetryText)
        layout.addView(startBtn)
        layout.addView(testFogBtn)
        layout.addView(stopBtn)
        setContentView(layout)
    }

    override fun onResume() {
        super.onResume()
        uiHandler.post(telemetryRunnable)
    }

    override fun onPause() {
        super.onPause()
        uiHandler.removeCallbacks(telemetryRunnable)
    }

    override fun onDestroy() {
        fallbackGuardian?.stop()
        super.onDestroy()
    }

    private fun requestAllPermissions() {
        val perms = mutableListOf(
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            perms.add(Manifest.permission.ACTIVITY_RECOGNITION)
        }
        permissionLauncher.launch(perms.toTypedArray())
    }

    private fun evaluateAndStartProtection() {
        val camOk = hasPermission(Manifest.permission.CAMERA)
        val micOk = hasPermission(Manifest.permission.RECORD_AUDIO)

        if (!canDrawOverlaysSafe()) {
            openOverlaySettingsSafe()
        }

        // Контур 1: Полный гибридный режим (требует оба разрешения для стабильного FGS на Android 14-16)
        if (camOk && micOk) {
            try {
                val serviceIntent = Intent(this, BioShieldService::class.java)
                ContextCompat.startForegroundService(this, serviceIntent)
                fallbackGuardian?.stop()
                isMonitoring = true
                statusText.text = "Статус: ПОЛНЫЙ ГИБРИДНЫЙ ЩИТ АКТИВЕН"
                return
            } catch (_: Exception) {
                // Плавный переход на резервный контур при запрете OEM-прошивки
            }
        }

        // Контур 2: Гарантированный резервный контур (работает без единого отказа на любом Android)
        startZeroPermissionFallback(
            reason = if (!camOk || !micOk) {
                "Активен резервный инерциально-ближний щит (дайте права на камеру и микрофон для 3D-замера)"
            } else {
                "Активен резервный щит (фоновый сервис ограничен системой)"
            }
        )
    }

    private fun startZeroPermissionFallback(reason: String) {
        if (fallbackGuardian == null) {
            fallbackGuardian = ZeroPermissionFallbackGuardian(this) {
                SymbioticChaosReactorV22.showZeroPermissionFallbackAlert(
                    this,
                    "Слишком близко к экрану",
                    "Отодвиньте смартфон на безопасное расстояние (35–40 см)"
                )
            }
        }
        fallbackGuardian?.start()
        isMonitoring = true
        statusText.text = "Статус: РЕЗЕРВНЫЙ КОНТУР АКТИВЕН"
        Toast.makeText(this, reason, Toast.LENGTH_LONG).show()
    }

    private fun stopAllProtection() {
        isMonitoring = false
        fallbackGuardian?.stop()
        try {
            stopService(Intent(this, BioShieldService::class.java))
        } catch (_: Exception) {
        }
        statusText.text = "Статус: Остановлено"
        telemetryText.text = "Все датчики переведены в спящий режим"
    }

    private fun hasPermission(permission: String): Boolean {
        return ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun canDrawOverlaysSafe(): Boolean {
        return try {
            Settings.canDrawOverlays(this)
        } catch (_: Exception) {
            false
        }
    }

    private fun openOverlaySettingsSafe() {
        Toast.makeText(this, "Включите «Поверх других окон» для визуального тумана", Toast.LENGTH_LONG).show()
        try {
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
        } catch (_: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
            } catch (_: Exception) {
                // Устройство не поддерживает системный экран оверлеев (например, Android Go) — сработает вибро-щит
            }
        }
    }
}
