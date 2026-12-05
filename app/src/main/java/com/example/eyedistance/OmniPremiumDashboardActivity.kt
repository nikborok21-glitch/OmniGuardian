package com.example.eyedistance

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors

class OmniPremiumDashboardActivity : ComponentActivity() {

    private lateinit var statusText: TextView
    private lateinit var liveMetricsText: TextView
    private lateinit var thresholdLabel: TextView

    private val uiHandler = Handler(Looper.getMainLooper())
    private val cameraExecutor = Executors.newSingleThreadExecutor()
    private var cameraProvider: ProcessCameraProvider? = null
    private var opticalEngine: OmniIpdAndDistanceEngine? = null
    private var calibrationEngine: Camera2OpticalCalibrationEngine? = null
    private var lastFrameMs = 0L
    private var currentThresholdCm = 33

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        startCameraAndService()
    }

    private val metricsUpdater = object : Runnable {
        override fun run() {
            val state = SymbioticChaosReactorV22.loadAtomicState(
                this@OmniPremiumDashboardActivity,
                "clinical_diopter_load.json"
            )
            val uiCamDist = BioShieldService.liveUiOpticalDistanceCm
            val isFreshUiCam = uiCamDist != null &&
                (System.currentTimeMillis() - BioShieldService.liveUiOpticalTimestampMs) < 2000L

            val dist = if (isFreshUiCam) {
                uiCamDist!!.toDouble()
            } else {
                state?.optDouble("lastDistanceCm", 38.0) ?: 38.0
            }

            val source = if (isFreshUiCam) {
                "КАМЕРА 3D (MediaPipe + Пуркинье)"
            } else {
                state?.optString("activeSensorSource", "ОЖИДАНИЕ") ?: "ОЖИДАНИЕ"
            }

            val frost = state?.optDouble("earlyFrostIntensity", 0.0) ?: 0.0

            liveMetricsText.text = buildString {
                appendLine("Дистанция до глаз: ${"%.1f".format(dist)} см")
                appendLine("Активный датчик: $source")
                appendLine("Плотность тумана/инея: ${(frost * 100).toInt()}%")
            }
            uiHandler.postDelayed(this, 400L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(android.R.style.Theme_DeviceDefault_NoActionBar)
        super.onCreate(savedInstanceState)

        opticalEngine = OmniIpdAndDistanceEngine(this).apply { initLandmarker() }
        calibrationEngine = Camera2OpticalCalibrationEngine(this)

        val scroll = ScrollView(this).apply {
            setBackgroundColor(0xFF0D1117.toInt())
        }

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 80, 48, 80)
        }

        val title = TextView(this).apply {
            text = "OMNI-GUARDIAN // OS-SYMBIOSIS"
            textSize = 21f
            setTextColor(0xFF58A6FF.toInt())
        }

        statusText = TextView(this).apply {
            text = "Статус: Готов к запуску"
            textSize = 15f
            setTextColor(0xFFC9D1D9.toInt())
            setPadding(0, 16, 0, 12)
        }

        liveMetricsText = TextView(this).apply {
            text = "Дистанция: -- см\nАктивный датчик: --\nПлотность тумана: 0%"
            textSize = 15f
            setTextColor(0xFF7EE787.toInt())
            setPadding(0, 8, 0, 24)
        }

        val startBtn = Button(this).apply {
            text = "ЗАПУСТИТЬ ЗАЩИТУ"
            setOnClickListener { requestAllPermissions() }
        }

        val calibrateBtn = Button(this).apply {
            text = "КАЛИБРОВАТЬ НА 30 СМ"
            setOnClickListener {
                val cur = BioShieldService.liveUiOpticalDistanceCm
                if (cur != null) {
                    opticalEngine?.calibrateAt30Cm(cur)
                    Toast.makeText(
                        this@OmniPremiumDashboardActivity,
                        "Оптика откалибрована под 30 см!",
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    Toast.makeText(
                        this@OmniPremiumDashboardActivity,
                        "Сначала запустите защиту и посмотрите в камеру",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }

        val testFogBtn = Button(this).apply {
            text = "ТЕСТ ТУМАНА И ЛЮМИ (7 СЕК)"
            setOnClickListener {
                if (!Settings.canDrawOverlays(this@OmniPremiumDashboardActivity)) {
                    Toast.makeText(
                        this@OmniPremiumDashboardActivity,
                        "Сначала разрешите 'Поверх других окон'",
                        Toast.LENGTH_LONG
                    ).show()
                    return@setOnClickListener
                }
                val intent = Intent(this@OmniPremiumDashboardActivity, BioShieldService::class.java).apply {
                    action = BioShieldService.ACTION_TEST_FOG
                }
                ContextCompat.startForegroundService(this@OmniPremiumDashboardActivity, intent)
            }
        }
        thresholdLabel = TextView(this).apply {
            text = "Порог срабатывания тумана: $currentThresholdCm см"
            textSize = 14f
            setTextColor(0xFFC9D1D9.toInt())
            setPadding(0, 24, 0, 8)
        }

        val thresholdSeek = SeekBar(this).apply {
            max = 25
            progress = 8
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    currentThresholdCm = 25 + progress
                    thresholdLabel.text = "Порог срабатывания тумана: $currentThresholdCm см"
                    val intent = Intent(this@OmniPremiumDashboardActivity, BioShieldService::class.java).apply {
                        putExtra(BioShieldService.EXTRA_TARGET_DISTANCE_CM, currentThresholdCm.toFloat())
                    }
                    try {
                        ContextCompat.startForegroundService(this@OmniPremiumDashboardActivity, intent)
                    } catch (_: Exception) {
                    }
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }

        val sonarSwitch = Switch(this).apply {
            text = "Фоновый УЗ-сонар (работает в темноте и в фоне)"
            setTextColor(0xFFC9D1D9.toInt())
            isChecked = true
            setPadding(0, 20, 0, 20)
            setOnCheckedChangeListener { _, isChecked ->
                BioShieldService.enableUltrasonicSonar = isChecked
            }
        }

        val stopBtn = Button(this).apply {
            text = "ОСТАНОВИТЬ ВСЁ"
            setOnClickListener {
                cameraProvider?.unbindAll()
                stopService(Intent(this@OmniPremiumDashboardActivity, BioShieldService::class.java))
                statusText.text = "Статус: Остановлено"
            }
        }

        layout.addView(title)
        layout.addView(statusText)
        layout.addView(liveMetricsText)
        layout.addView(startBtn)
        layout.addView(calibrateBtn)
        layout.addView(testFogBtn)
        layout.addView(thresholdLabel)
        layout.addView(thresholdSeek)
        layout.addView(sonarSwitch)
        layout.addView(stopBtn)

        scroll.addView(layout)
        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        uiHandler.post(metricsUpdater)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            bindFrontCamera()
        }
    }

    override fun onPause() {
        super.onPause()
        uiHandler.removeCallbacks(metricsUpdater)
    }

    override fun onDestroy() {
        cameraProvider?.unbindAll()
        opticalEngine?.close()
        cameraExecutor.shutdown()
        super.onDestroy()
    }

    private fun requestAllPermissions() {
        val perms = mutableListOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        permissionLauncher.launch(perms.toTypedArray())
    }

    private fun startCameraAndService() {
        if (!Settings.canDrawOverlays(this)) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        bindFrontCamera()
        val serviceIntent = Intent(this, BioShieldService::class.java)
        ContextCompat.startForegroundService(this, serviceIntent)
        statusText.text = "Статус: АКТИВЕН (3D-камера + УЗ-сонар + Туман)"
    }

    private fun bindFrontCamera() {
        try {
            val future = ProcessCameraProvider.getInstance(this)
            future.addListener({
                try {
                    val provider = future.get()
                    cameraProvider = provider
                    val analysis = ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()

                    analysis.setAnalyzer(cameraExecutor) { imageProxy ->
                        processFrame(imageProxy)
                    }

                    provider.unbindAll()
                    provider.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, analysis)
                } catch (_: Exception) {
                }
            }, ContextCompat.getMainExecutor(this))
        } catch (_: Exception) {
        }
    }

    private fun processFrame(imageProxy: ImageProxy) {
        try {
            val now = System.currentTimeMillis()
            if (now - lastFrameMs < 250L) return
            lastFrameMs = now

            val raw = imageProxy.toBitmap()
            val rot = imageProxy.imageInfo.rotationDegrees
            val bmp = if (rot != 0) {
                val m = Matrix().apply { postRotate(rot.toFloat()) }
                Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true)
            } else {
                raw
            }

            val focal = calibrationEngine?.calibrateForFrontCamera("1", bmp.width, bmp.height) ?: 680f
            val res = opticalEngine?.analyzeFrame(bmp, focal, now)
            if (res != null) {
                BioShieldService.liveUiOpticalDistanceCm = res.distanceCm
                BioShieldService.liveUiOpticalTimestampMs = now
            }
        } catch (_: Exception) {
        } finally {
            imageProxy.close()
        }
    }
}
