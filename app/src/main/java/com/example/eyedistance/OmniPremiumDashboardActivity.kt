package com.example.eyedistance

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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
    private lateinit var liveMetricsText: TextView
    private val uiHandler = Handler(Looper.getMainLooper())

    private val metricsUpdater = object : Runnable {
        override fun run() {
            val state = SymbioticChaosReactorV22.loadAtomicState(
                this@OmniPremiumDashboardActivity,
                "clinical_diopter_load.json"
            )
            if (state != null) {
                val dist = state.optDouble("lastDistanceCm", 38.0)
                val source = state.optString("activeSensorSource", "ОЖИДАНИЕ")
                val frost = state.optDouble("earlyFrostIntensity", 0.0)
                liveMetricsText.text = buildString {
                    appendLine("Дистанция до глаз: ${"%.1f".format(dist)} см")
                    appendLine("Активный датчик: $source")
                    appendLine("Плотность инея/тумана: ${(frost * 100).toInt()}%")
                }
            }
            uiHandler.postDelayed(this, 600L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        Thread.setDefaultUncaughtExceptionHandler { _, throwable ->
            val stackTrace = throwable.stackTraceToString()
            runOnUiThread {
                setContentView(ScrollView(this).apply {
                    setBackgroundColor(0xFF1A0000.toInt())
                    addView(TextView(this@OmniPremiumDashboardActivity).apply {
                        text = "ОШИБКА:\n\n$stackTrace"
                        textSize = 12f
                        setTextColor(0xFFFF8888.toInt())
                        setPadding(32, 64, 32, 64)
                    })
                })
            }
        }

        setTheme(android.R.style.Theme_DeviceDefault_NoActionBar)
        super.onCreate(savedInstanceState)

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
            text = "Статус: Готов к запуску"
            textSize = 16f
            setTextColor(0xFFC9D1D9.toInt())
            setPadding(0, 24, 0, 16)
        }

        liveMetricsText = TextView(this).apply {
            text = "Дистанция: -- см\nАктивный датчик: --\nПлотность тумана: 0%"
            textSize = 15f
            setTextColor(0xFF7EE787.toInt())
            setPadding(0, 8, 0, 36)
        }

        val startBtn = Button(this).apply {
            text = "ЗАПУСТИТЬ ЗАЩИТУ"
            setOnClickListener { requestPermissionsAndStart() }
        }

        val testFogBtn = Button(this).apply {
            text = "ТЕСТ ТУМАНА И ЛЮМИ (7 СЕК)"
            setOnClickListener {
                if (!Settings.canDrawOverlays(this@OmniPremiumDashboardActivity)) {
                    Toast.makeText(this@OmniPremiumDashboardActivity, "Сначала разрешите 'Поверх других окон'", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                val intent = Intent(this@OmniPremiumDashboardActivity, BioShieldService::class.java).apply {
                    action = BioShieldService.ACTION_TEST_FOG
                }
                ContextCompat.startForegroundService(this@OmniPremiumDashboardActivity, intent)
                statusText.text = "Статус: ТЕСТ ТУМАНА И ЛЮМИ (протрите экран пальцем!)"
            }
        }

        val stopBtn = Button(this).apply {
            text = "ОСТАНОВИТЬ"
            setOnClickListener {
                stopService(Intent(this@OmniPremiumDashboardActivity, BioShieldService::class.java))
                statusText.text = "Статус: Остановлено"
            }
        }

        layout.addView(title)
        layout.addView(statusText)
        layout.addView(liveMetricsText)
        layout.addView(startBtn)
        layout.addView(testFogBtn)
        layout.addView(stopBtn)
        setContentView(layout)
    }

    override fun onResume() {
        super.onResume()
        uiHandler.post(metricsUpdater)
    }

    override fun onPause() {
        super.onPause()
        uiHandler.removeCallbacks(metricsUpdater)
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
            statusText.text = "Статус: ЩИТ АКТИВЕН (Оптика + Сонар + Люми)"
        } catch (e: Exception) {
            statusText.text = "Ошибка: ${e.message}"
        }
    }
}
