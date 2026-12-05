package com.example.eyedistance

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class OmniPremiumDashboardActivity : Activity() {

    private lateinit var statusText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        // Глобальный перехватчик: любая ошибка выведется текстом на экран вместо вылета
        Thread.setDefaultUncaughtExceptionHandler { _, throwable ->
            val stackTrace = throwable.stackTraceToString()
            runOnUiThread {
                setContentView(ScrollView(this).apply {
                    setBackgroundColor(0xFF1A0000.toInt())
                    addView(TextView(this@OmniPremiumDashboardActivity).apply {
                        text = "ОШИБКА ЗАПУСКА:\n\n$stackTrace"
                        textSize = 12f
                        setTextColor(0xFFFF8888.toInt())
                        setPadding(32, 64, 32, 64)
                    })
                })
            }
        }

        setTheme(android.R.style.Theme_DeviceDefault_NoActionBar)
        super.onCreate(savedInstanceState)

        try {
            val layout = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(56, 100, 56, 56)
                setBackgroundColor(0xFF0D1117.toInt())
            }

            val title = TextView(this).apply {
                text = "OMNI-GUARDIAN // S26 ULTRA"
                textSize = 22f
                setTextColor(0xFF58A6FF.toInt())
            }

            statusText = TextView(this).apply {
                text = "Статус: Экран успешно загружен"
                textSize = 16f
                setTextColor(0xFFC9D1D9.toInt())
                setPadding(0, 32, 0, 48)
            }

            val startBtn = Button(this).apply {
                text = "ЗАПУСТИТЬ ЗАЩИТУ"
                setOnClickListener { requestPermissionsAndStart() }
            }

            val stopBtn = Button(this).apply {
                text = "ОСТАНОВИТЬ"
                setOnClickListener {
                    try {
                        stopService(Intent(this@OmniPremiumDashboardActivity, BioShieldService::class.java))
                        statusText.text = "Статус: Остановлено"
                    } catch (e: Exception) {
                        statusText.text = "Ошибка остановки: ${e.message}"
                    }
                }
            }

            layout.addView(title)
            layout.addView(statusText)
            layout.addView(startBtn)
            layout.addView(stopBtn)
            setContentView(layout)
        } catch (e: Exception) {
            setContentView(TextView(this).apply {
                text = "Ошибка UI: ${e.stackTraceToString()}"
                setTextColor(0xFFFF5555.toInt())
                setPadding(32, 64, 32, 32)
            })
        }
    }

    private fun requestPermissionsAndStart() {
        val perms = mutableListOf(
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        ActivityCompat.requestPermissions(this, perms.toTypedArray(), 101)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 101) {
            startShieldServiceSafe()
        }
    }

    private fun startShieldServiceSafe() {
        if (!Settings.canDrawOverlays(this)) {
            statusText.text = "Разрешите «Поверх других окон» в настройках"
            Toast.makeText(this, "Включите «Поверх других окон»", Toast.LENGTH_LONG).show()
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
            }
            return
        }

        try {
            val serviceIntent = Intent(this, BioShieldService::class.java)
            ContextCompat.startForegroundService(this, serviceIntent)
            statusText.text = "Статус: ЩИТ АКТИВЕН (Оптика + Сонар)"
        } catch (e: Exception) {
            statusText.text = "Ошибка запуска сервиса:\n${e.stackTraceToString()}"
        }
    }
}
