package com.example.eyedistance

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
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

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val cameraGranted = results[Manifest.permission.CAMERA] == true ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val audioGranted = results[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

        if (cameraGranted && audioGranted) {
            checkOverlayAndStartShield()
        } else {
            statusText.text = "Нужны разрешения на Камеру и Микрофон для работы защиты"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(64, 120, 64, 64)
            setBackgroundColor(0xFF0D1117.toInt())
        }

        val title = TextView(this).apply {
            text = "OMNI-GUARDIAN"
            textSize = 26f
            setTextColor(0xFF58A6FF.toInt())
        }

        statusText = TextView(this).apply {
            text = "Готов к запуску защиты зрения"
            textSize = 16f
            setTextColor(0xFFC9D1D9.toInt())
            setPadding(0, 32, 0, 48)
        }

        val startBtn = Button(this).apply {
            text = "ЗАПУСТИТЬ ЗАЩИТУ"
            setOnClickListener { requestAllPermissionsAndStart() }
        }

        val stopBtn = Button(this).apply {
            text = "ОСТАНОВИТЬ"
            setOnClickListener {
                stopService(Intent(this@OmniPremiumDashboardActivity, BioShieldService::class.java))
                statusText.text = "Защита остановлена"
            }
        }

        layout.addView(title)
        layout.addView(statusText)
        layout.addView(startBtn)
        layout.addView(stopBtn)
        setContentView(layout)
    }

    private fun requestAllPermissionsAndStart() {
        val perms = mutableListOf(
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        permissionLauncher.launch(perms.toTypedArray())
    }

    private fun checkOverlayAndStartShield() {
        if (!Settings.canDrawOverlays(this)) {
            statusText.text = "Разрешите показ поверх других окон в настройках"
            Toast.makeText(this, "Включите 'Поверх других окон' для Omni-Guardian", Toast.LENGTH_LONG).show()
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
            return
        }

        try {
            val serviceIntent = Intent(this, BioShieldService::class.java)
            ContextCompat.startForegroundService(this, serviceIntent)
            statusText.text = "Активен: Оптика + FHSS-сонар работают в фоне"
        } catch (e: Exception) {
            statusText.text = "Ошибка запуска сервиса: ${e.message}"
        }
    }
}
