package com.example.eyedistance

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Matrix
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Surface
import android.view.WindowManager
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import org.json.JSONObject
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

class BioShieldService : Service(), LifecycleOwner {

    companion object {
        const val CHANNEL_ID = "omni_bioshield_foreground_v24"
        const val NOTIFICATION_ID = 1001
        const val ACTION_START_SHIELD = "com.example.eyedistance.ACTION_START_SHIELD"
        const val ACTION_STOP_SHIELD = "com.example.eyedistance.ACTION_STOP_SHIELD"
        const val ACTION_TEST_FOG = "com.example.eyedistance.ACTION_TEST_FOG"
        const val ACTION_SCREEN_UNLOCKED = "com.example.eyedistance.ACTION_SCREEN_UNLOCKED"
        const val ACTION_GAME_MODE_CHANGED = "com.example.eyedistance.ACTION_GAME_MODE_CHANGED"
        const val EXTRA_IS_GAME_ACTIVE = "extra_is_game_active"
        const val EXTRA_TARGET_DISTANCE_CM = "extra_target_distance_cm"
   @Volatile var liveUiOpticalDistanceCm: Float? = null
@Volatile var liveUiOpticalTimestampMs: Long = 0L
@Volatile var enableUltrasonicSonar: Boolean = true
 }

    private val lifecycleRegistry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry

    private lateinit var chaosProfile: DeviceChaosProfile
    private var zeroPermissionGuardian: ZeroPermissionFallbackGuardian? = null
    private var predictiveGuard: PredictiveApproachGuardV23? = null
    private var sensorFusionBridge: DistanceSensorFusionBridge? = null
    private var omniConfig: OmniConfig? = null


    private var opticalEngine: OmniIpdAndDistanceEngine? = null
    private var calibrationEngine: Camera2OpticalCalibrationEngine? = null
    private var fhssSonar: FhssUltrasonicSonar? = null
    private var overlayManager: DualLayerOverlayManager? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private val cameraExecutor = Executors.newSingleThreadExecutor()

    private val mainHandler = Handler(Looper.getMainLooper())
    private var activeFrontCameraId: String = "1"
    private var targetSafeDistanceCm: Float = 33.0f
    private var isMonitoringActive: Boolean = false
    private var lastAlertTimestampMs: Long = 0L
    private var lastTickTimestampMs: Long = 0L
    private var accumulatedDiopterHours: Float = 0.0f
    private var lastOpticalAnalyzeMs: Long = 0L
    private val isSonarBusy = java.util.concurrent.atomic.AtomicBoolean(false)
    private var smoothedBarrierStrength: Float = 0f
    private var safeHoldStartMs: Long = 0L

    @Volatile private var forceTestFogUntilMs: Long = 0L
    @Volatile private var cachedOpticalDistanceCm: Float? = null
    @Volatile private var cachedOpticalTimestampMs: Long = 0L
    @Volatile private var cachedSonarDistanceCm: Float? = null
    @Volatile private var cachedSonarTimestampMs: Long = 0L
    @Volatile private var latestHeadYawDeg: Float = 0f
    @Volatile private var latestHeadPitchDeg: Float = 0f
    @Volatile private var latestHeadRollDeg: Float = 0f
    @Volatile private var latestEyeCenterXNorm: Float = 0.5f
    @Volatile private var latestEyeCenterYNorm: Float = 0.5f

    override fun onCreate() {
        super.onCreate()
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
        createNotificationChannel()

        chaosProfile = SymbioticChaosReactorV22.analyzeDeviceChaosProfile(this)
        activeFrontCameraId = resolveFrontCameraId()

        val savedMetrics = SymbioticChaosReactorV22.loadAtomicState(this, "clinical_diopter_load.json")
        accumulatedDiopterHours = savedMetrics?.optDouble("totalDiopterHours", 0.0)?.toFloat() ?: 0.0f
        targetSafeDistanceCm = savedMetrics?.optDouble("targetSafeDistanceCm", 33.0)?.toFloat() ?: 33.0f
        omniConfig = DeviceCapabilityProfiler.buildConfig(this)
        opticalEngine = OmniIpdAndDistanceEngine(this).apply { initLandmarker() }
        calibrationEngine = Camera2OpticalCalibrationEngine(this)
        fhssSonar = FhssUltrasonicSonar(omniConfig).apply {
            onBlowDetected = {
                mainHandler.post { overlayManager?.climateFogView?.blowSteamClearWave() }
            }
        }


        if (Settings.canDrawOverlays(this)) {
            overlayManager = DualLayerOverlayManager(this).apply {
                onSnooze2MinClicked = {
                    lastAlertTimestampMs = System.currentTimeMillis() + 120_000L
                    forceTestFogUntilMs = 0L
                    updateUnifiedOptics(45f, 0f, ClimateBiome.CONTINENTAL_WINTER, 20f, true, false)
                }
                attachOverlays()
            }
        }
       
        sensorFusionBridge = DistanceSensorFusionBridge(
            context = this,
            mediaPipeProvider = { rotationDegrees -> latestMediaPipeDistanceCm(rotationDegrees) },
            fhssSonarProvider = { latestFhssSonarDistanceCm() }
        ).apply {
            startGyroGating()
        }


        predictiveGuard = PredictiveApproachGuardV23(
            context = this,
            targetSafeDistanceCm = targetSafeDistanceCm
        ) { verdict ->
            if (verdict.shouldTriggerBarrier) {
                handleCloseProximityTrigger(
                    source = verdict.triggerReason,
                    distanceCm = verdict.predictedDistanceCm
                )
            }
        }

        zeroPermissionGuardian = ZeroPermissionFallbackGuardian(this) {
            if (!OmniPerfectionAuditorV24.shouldPauseSensorsNow(this)) {
                handleCloseProximityTrigger(source = "ZERO_PERMISSION_FALLBACK", distanceCm = 24.0f)
            }
        }
    }

    fun onNewOpticalMeasurement(distanceCm: Float?) {
        cachedOpticalDistanceCm = distanceCm
        if (distanceCm != null) {
            cachedOpticalTimestampMs = System.currentTimeMillis()
        }
    }

    fun onNewSonarMeasurement(distanceCm: Float?) {
        cachedSonarDistanceCm = distanceCm
        if (distanceCm != null) {
            cachedSonarTimestampMs = System.currentTimeMillis()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lifecycleRegistry.currentState = Lifecycle.State.STARTED
        when (intent?.action) {
            ACTION_STOP_SHIELD -> {
                stopShieldMonitoring()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_TEST_FOG -> {
                forceTestFogUntilMs = System.currentTimeMillis() + 7000L
                if (overlayManager == null && Settings.canDrawOverlays(this)) {
                    overlayManager = DualLayerOverlayManager(this).apply { attachOverlays() }
                }
            }
            ACTION_SCREEN_UNLOCKED -> restartMonitoringCycle()
            ACTION_GAME_MODE_CHANGED -> {
                val isGame = intent.getBooleanExtra(EXTRA_IS_GAME_ACTIVE, false)
                predictiveGuard?.setFullscreenGameMode(isGame)
            }
        }

        if (intent?.hasExtra(EXTRA_TARGET_DISTANCE_CM) == true) {
            targetSafeDistanceCm = intent.getFloatExtra(EXTRA_TARGET_DISTANCE_CM, 33.0f).coerceIn(25f, 55f)
        }

        startForegroundSafely()
        startShieldMonitoring()
        return START_STICKY
    }

    private fun startForegroundSafely() {
        val notification = buildForegroundNotification()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val hasCamera = hasCameraPermission()
                val serviceType = if (hasCamera && !chaosProfile.hasMotorizedFrontCamera) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
                } else {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                }
                startForeground(NOTIFICATION_ID, notification, serviceType)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (_: Exception) {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun startFrontCameraPipeline() {
        if (!hasCameraPermission() || chaosProfile.hasMotorizedFrontCamera) return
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
                        processCameraFrame(imageProxy)
                    }

                    provider.unbindAll()
                    provider.bindToLifecycle(
                        this,
                        CameraSelector.DEFAULT_FRONT_CAMERA,
                        analysis
                    )
                    lifecycleRegistry.currentState = Lifecycle.State.RESUMED
                } catch (_: Exception) {
                }
            }, ContextCompat.getMainExecutor(this))
        } catch (_: Exception) {
        }
    }

       private fun processCameraFrame(imageProxy: ImageProxy) {
        try {
            val now = System.currentTimeMillis()
            // Адаптивный интервал опроса камеры из профилировщика железа (от 120 до 350 мс)
            val minIntervalMs = if (omniConfig?.tier == PerformanceTier.ULTRA) 140L else 280L
            if (now - lastOpticalAnalyzeMs < minIntervalMs) return
            lastOpticalAnalyzeMs = now

            val rawBitmap = imageProxy.toBitmap()
            val rotDeg = imageProxy.imageInfo.rotationDegrees
            val bitmap = if (rotDeg != 0) {
                val matrix = Matrix().apply { postRotate(rotDeg.toFloat()) }
                Bitmap.createBitmap(rawBitmap, 0, 0, rawBitmap.width, rawBitmap.height, matrix, true)
            } else {
                rawBitmap
            }

            // Передаём реальную горизонтальную ширину кадра для точного FOV в вертикали и горизонтали
            val focalPx = calibrationEngine?.calibrateForFrontCamera(
                activeFrontCameraId,
                bitmap.width,
                bitmap.height
            ) ?: 680f

            // Корректируем фокусное расстояние под портретную ориентацию (устраняет занижение 18-25 см)
            val portraitRatioCorrection = if (bitmap.height > bitmap.width) {
                (bitmap.width.toFloat() / bitmap.height.toFloat()).coerceIn(0.68f, 1.0f)
            } else {
                1.0f
            }

            // Передаём rotationDegrees = 0, так как bitmap уже повёрнут матрицей выше
            val frame = opticalEngine?.analyzeFrame(bitmap, focalPx * portraitRatioCorrection, now, 0)
            if (frame != null) {
                latestHeadYawDeg = frame.yawDeg
                latestHeadPitchDeg = frame.pitchDeg
                latestHeadRollDeg = frame.rollDeg
                latestEyeCenterXNorm = (frame.leftEyeCenterNorm.first + frame.rightEyeCenterNorm.first) * 0.5f
                latestEyeCenterYNorm = (frame.leftEyeCenterNorm.second + frame.rightEyeCenterNorm.second) * 0.5f
                onNewOpticalMeasurement(frame.distanceCm)
            }
        } catch (_: Exception) {
        } finally {
            imageProxy.close()
        }
    }

    private val monitoringTickRunnable = object : Runnable {
        override fun run() {
            if (!isMonitoringActive) return
            val pm = getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
            val km = getSystemService(Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager
            val isScreenActive = (pm?.isInteractive == true) && (km?.isKeyguardLocked == false)

            if (!isScreenActive) {
                smoothedBarrierStrength = 0f
                overlayManager?.updateUnifiedOptics(
                    distanceCm = 40f,
                    barrierStrength = 0f,
                    biome = ClimateBiome.CONTINENTAL_WINTER,
                    outdoorTempC = 18f,
                    isChildMode = true,
                    isNightAmber = false
                )
                mainHandler.postDelayed(this, 1000L)
                return
            }

            val nowMs = System.currentTimeMillis()
            val dtSec = if (lastTickTimestampMs == 0L) {
                0.15f
            } else {
                ((nowMs - lastTickTimestampMs) / 1000f).coerceIn(0.05f, 5f)
            }
            lastTickTimestampMs = nowMs

            // Проверяем, свежая ли камера (в темноте камера перестаёт отдавать кадры через 1.2 сек)
            val hasFreshCamera = (nowMs - liveUiOpticalTimestampMs in 0L..1200L) ||
                    (nowMs - cachedOpticalTimestampMs in 0L..1200L)

            // Если камера ослепла (темнота или свёрнуто), автоматически запускаем УЗ-радар
            if (!hasFreshCamera &&
                ContextCompat.checkSelfPermission(this@BioShieldService, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED &&
                isSonarBusy.compareAndSet(false, true)
            ) {
                Thread {
                    try {
                        val sonarCm = fhssSonar?.measureProximityOnceCm()
                        if (sonarCm != null) onNewSonarMeasurement(sonarCm)
                    } finally {
                        isSonarBusy.set(false)
                    }
                }.start()
            }

            val displayRotation = getCurrentDisplayRotation()
            val rotationDegrees = SymbioticChaosReactorV22.computeMediaPipeRotation(
                context = this@BioShieldService,
                cameraId = activeFrontCameraId,
                displayRotation = displayRotation
            )

            val measuredDistanceCm = obtainCurrentSensorDistanceCm(rotationDegrees)
            val activeSensorSource = sensorFusionBridge?.getActiveSourceTag() ?: "INIT"
            val verdict = predictiveGuard?.onDistanceMeasured(measuredDistanceCm, nowMs)

            val isTestFog = nowMs < forceTestFogUntilMs
            val effectiveDist = if (isTestFog) (targetSafeDistanceCm - 5f).coerceAtLeast(12f) else measuredDistanceCm

            // Триггер Шмитта (гистерезис 4 см) — полностью убирает дёрганье тумана на границе порога
            val hysteresisOffCm = targetSafeDistanceCm + 4.0f
            val targetBarrier = when {
                isTestFog -> 0.88f
                effectiveDist <= targetSafeDistanceCm -> {
                    safeHoldStartMs = 0L
                    ((targetSafeDistanceCm - effectiveDist) / 9f).coerceIn(0.32f, 1.0f)
                }
                effectiveDist >= hysteresisOffCm -> {
                    if (safeHoldStartMs == 0L) safeHoldStartMs = nowMs
                    if (nowMs - safeHoldStartMs > 600L) 0f else smoothedBarrierStrength
                }
                else -> {
                    // В зоне гистерезиса (между targetSafeDistanceCm и +4 см) удерживаем текущее состояние без скачков
                    if (smoothedBarrierStrength > 0.15f) {
                        smoothedBarrierStrength
                    } else {
                        (verdict?.earlyFrostIntensity ?: 0f) * 0.5f
                    }
                }
            }

            // Плавная пружинная интерполяция (маслянистое появление/исчезновение тумана)
            val maxStep = 2.2f * dtSec
            val deltaBarrier = (targetBarrier - smoothedBarrierStrength).coerceIn(-maxStep, maxStep)
            smoothedBarrierStrength = (smoothedBarrierStrength + deltaBarrier).coerceIn(0f, 1f)
            if (smoothedBarrierStrength < 0.015f) smoothedBarrierStrength = 0f

            overlayManager?.updateUnifiedOptics(
                distanceCm = effectiveDist,
                barrierStrength = smoothedBarrierStrength,
                biome = ClimateBiome.CONTINENTAL_WINTER,
                outdoorTempC = 18f,
                isChildMode = true,
                isNightAmber = false,
                targetSafeCm = targetSafeDistanceCm,
                headYawDeg = latestHeadYawDeg,
                headPitchDeg = latestHeadPitchDeg,
                headRollDeg = latestHeadRollDeg,
                eyeCenterXNorm = latestEyeCenterXNorm,
                eyeCenterYNorm = latestEyeCenterYNorm
            )

            val clinicalLoad = OmniPerfectionAuditorV24.computeDiopterHourIncrement(
                distanceCm = effectiveDist,
                durationSec = dtSec
            )
            accumulatedDiopterHours += clinicalLoad.addedDiopterHours

            val snapshot = JSONObject().apply {
                put("updatedAtMs", nowMs)
                put("totalDiopterHours", accumulatedDiopterHours.toDouble())
                put("targetSafeDistanceCm", targetSafeDistanceCm.toDouble())
                put("lastDistanceCm", effectiveDist.toDouble())
                put("activeSensorSource", if (isTestFog) "TEST_FOG_DEMO" else activeSensorSource)
                put("riskLevel", clinicalLoad.riskLevel)
                put("earlyFrostIntensity", smoothedBarrierStrength.toDouble())
            }
            SymbioticChaosReactorV22.saveAtomicState(this@BioShieldService, "clinical_diopter_load.json", snapshot)
            
            // Частота обновления оверлея 150 мс (~7 Гц для плавного движения Люми и тумана)
            mainHandler.postDelayed(this, 150L)
        }
    }
    private fun obtainCurrentSensorDistanceCm(rotationDegrees: Int): Float {
        val allowCamera = hasCameraPermission() && !chaosProfile.hasMotorizedFrontCamera
        return sensorFusionBridge?.measureBestAvailableDistanceCm(
            rotationDegrees = rotationDegrees,
            allowCamera = allowCamera
        ) ?: 38.0f
    }

       private fun latestMediaPipeDistanceCm(rotationDegrees: Int): Float? {
        val now = System.currentTimeMillis()
        if (now - liveUiOpticalTimestampMs in 0L..2500L && liveUiOpticalDistanceCm != null) {
            return liveUiOpticalDistanceCm
        }
        return if (now - cachedOpticalTimestampMs in 0L..2500L) cachedOpticalDistanceCm else null
    }

    private fun latestFhssSonarDistanceCm(): Float? {
        val ageMs = System.currentTimeMillis() - cachedSonarTimestampMs
        return if (ageMs in 0L..3000L) cachedSonarDistanceCm else null
    }

    private fun startShieldMonitoring() {
        if (isMonitoringActive) return
        isMonitoringActive = true
        lastTickTimestampMs = System.currentTimeMillis()

        startFrontCameraPipeline()
        predictiveGuard?.start()

        if (!hasCameraPermission() || chaosProfile.hasMotorizedFrontCamera) {
            zeroPermissionGuardian?.start()
        } else {
            zeroPermissionGuardian?.stop()
        }

        mainHandler.removeCallbacks(monitoringTickRunnable)
        mainHandler.post(monitoringTickRunnable)
    }

    private fun restartMonitoringCycle() {
        stopShieldMonitoring()
        startShieldMonitoring()
    }

    private fun stopShieldMonitoring() {
        isMonitoringActive = false
        mainHandler.removeCallbacks(monitoringTickRunnable)
        try {
            cameraProvider?.unbindAll()
        } catch (_: Exception) {
        }
        predictiveGuard?.stop()
        zeroPermissionGuardian?.stop()
    }

    private fun handleCloseProximityTrigger(source: String, distanceCm: Float) {
        val now = System.currentTimeMillis()
        if (now - lastAlertTimestampMs < 6000L) return
        lastAlertTimestampMs = now

        SymbioticChaosReactorV22.showZeroPermissionFallbackAlert(
            context = this,
            title = "Люми рядом: экран близко (${distanceCm.toInt()} см)",
            message = "Отодвиньте телефон на ${targetSafeDistanceCm.toInt()} см"
        )
    }

    private fun hasCameraPermission(): Boolean {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    }

    private fun resolveFrontCameraId(): String {
        return try {
            val manager = getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return "1"
            manager.cameraIdList.firstOrNull { id ->
                manager.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
            } ?: "1"
        } catch (_: Exception) {
            "1"
        }
    }

    @Suppress("DEPRECATION")
    private fun getCurrentDisplayRotation(): Int {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                display?.rotation ?: Surface.ROTATION_0
            } else {
                (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.rotation
            }
        } catch (_: Exception) {
            Surface.ROTATION_0
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Omni-Guardian Космо-Щит",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
    }

    private fun buildForegroundNotification(): Notification {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        val pendingIntent = if (launchIntent != null) {
            PendingIntent.getActivity(
                this, 0, launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        } else null

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("Omni-Guardian активен")
            .setContentText("Оптика + FHSS-сонар + Туман Люми работают")
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .apply { if (pendingIntent != null) setContentIntent(pendingIntent) }
            .build()
    }

    override fun onDestroy() {
        lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
        stopShieldMonitoring()
        overlayManager?.detachOverlays()
        overlayManager = null
        opticalEngine?.close()
        opticalEngine = null
        fhssSonar = null
        cameraExecutor.shutdown()
        predictiveGuard = null
        zeroPermissionGuardian = null
        sensorFusionBridge?.stopGyroGating()
        sensorFusionBridge = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}

data class PredictionVerdict(
    val shouldTriggerBarrier: Boolean,
    val earlyFrostIntensity: Float,   // 0.0f .. 1.0f (плавное нарастание инея)
    val predictedDistanceCm: Float,
    val triggerReason: String
)

class PredictiveApproachGuardV23(
    context: Context,
    private val targetSafeDistanceCm: Float = 33.0f,
    private val onEarlyWarning: (PredictionVerdict) -> Unit
) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val gyroSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val accelSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    // Состояние фильтра Калмана (позиция + скорость сближения)
    private var estDistanceCm = 42.0f
    private var estVelocityCmPerSec = 0.0f
    private var lastDistanceUpdateMs = 0L

    // Кинематика и анти-джиттер (транспорт / ходьба)
    private var angularPitchRateRad = 0.0f
    private var accelJitterEma = 0.0f
    private var lastAccelMag = 9.81f
    private var isHighFrequencyMode = false

    // Игровой гистерезис подтверждения (320 мс)
    private var gameConfirmStartMs = 0L
    private var isFullscreenGameActive = false

    fun setFullscreenGameMode(active: Boolean) {
        isFullscreenGameActive = active
        if (!active) gameConfirmStartMs = 0L
    }

    fun start() {
        switchSensorRate(highFreq = false)
    }

    fun stop() {
        sensorManager?.unregisterListener(this)
        isHighFrequencyMode = false
    }

    private fun switchSensorRate(highFreq: Boolean) {
        if (isHighFrequencyMode == highFreq && highFreq) return
        sensorManager?.unregisterListener(this)
        val delay = if (highFreq) SensorManager.SENSOR_DELAY_GAME else SensorManager.SENSOR_DELAY_NORMAL
        gyroSensor?.let { sensorManager?.registerListener(this, it, delay) }
        accelSensor?.let { sensorManager?.registerListener(this, it, delay) }
        isHighFrequencyMode = highFreq
    }

    /**
     * Вызывается при каждом новом замере дистанции от MediaPipe или FHSS-сонара
     */
    fun onDistanceMeasured(rawDistanceCm: Float, nowMs: Long = System.currentTimeMillis()): PredictionVerdict {
        val dtSec = if (lastDistanceUpdateMs == 0L) {
            0.25f
        } else {
            ((nowMs - lastDistanceUpdateMs) / 1000.0f).coerceIn(0.05f, 2.0f)
        }
        lastDistanceUpdateMs = nowMs

        // Шаг предсказания Калмана
        val predDist = estDistanceCm + estVelocityCmPerSec * dtSec
        val residual = rawDistanceCm - predDist

        // Адаптивный коэффициент усиления (ниже при тряске в транспорте)
        val isBumpyTransport = accelJitterEma > 1.35f
        val alpha = if (isBumpyTransport) 0.35f else 0.62f
        val beta = if (isBumpyTransport) 0.12f else 0.38f

        estDistanceCm = (predDist + alpha * residual).coerceIn(10f, 120f)
        estVelocityCmPerSec = (estVelocityCmPerSec + (beta / dtSec) * residual).coerceIn(-60f, 60f)

        // Управляем частотой опроса датчиков для экономии батареи (0.18%/ч)
        val needHighFreq = estDistanceCm < 46.0f && estVelocityCmPerSec < -2.0f
        if (needHighFreq != isHighFrequencyMode) {
            switchSensorRate(needHighFreq)
        }

        // 1. Барьер «Диван / Подушка»: если дистанция > 43 см — не мешаем переворачиваться
        if (estDistanceCm > 43.0f) {
            gameConfirmStartMs = 0L
            return PredictionVerdict(false, 0f, estDistanceCm, "SAFE_ZONE_SOFA_IMMUNE")
        }

        // 2. Горизонт прогноза: сжимаем до 0.30 сек в транспорте, иначе 1.15 сек
        val horizonSec = if (isBumpyTransport) 0.30f else 1.15f
        val effectiveVelocity = min(0f, estVelocityCmPerSec - abs(angularPitchRateRad) * 3.5f)
        val predictedDist = estDistanceCm + effectiveVelocity * horizonSec

        // 3. Проверка быстрого наклона (предиктивный перехват)
        val fastApproach = (estDistanceCm < 42.0f) &&
            (effectiveVelocity < -6.5f) &&
            (predictedDist < targetSafeDistanceCm)

        // 4. Проверка медленного «сползания» за столом (34 см -> порог)
        val slowCreepRatio = ((targetSafeDistanceCm + 2.5f - estDistanceCm) / 8.0f).coerceIn(0f, 1f)
        val alreadyTooClose = estDistanceCm < targetSafeDistanceCm

        var shouldTrigger = fastApproach || alreadyTooClose
        var reason = when {
            alreadyTooClose -> "DIRECT_THRESHOLD_BREACH"
            fastApproach -> "PREDICTIVE_1_15S_INTERCEPT"
            slowCreepRatio > 0.15f -> "SLOW_CREEP_EARLY_FROST"
            else -> "NOMINAL"
        }

        // 5. Игровой гистерезис 320 мс против резких поворотов в гонках/шутерах
        if (shouldTrigger && isFullscreenGameActive && !alreadyTooClose) {
            if (gameConfirmStartMs == 0L) {
                gameConfirmStartMs = nowMs
                shouldTrigger = false
                reason = "GAME_HYSTERESIS_CONFIRMING"
            } else if (nowMs - gameConfirmStartMs < 320L) {
                shouldTrigger = false
                reason = "GAME_HYSTERESIS_CONFIRMING"
            }
        } else if (!shouldTrigger) {
            gameConfirmStartMs = 0L
        }

        val frostAlpha = max(
            if (shouldTrigger) 1.0f else 0.0f,
            slowCreepRatio * 0.65f
        ).coerceIn(0f, 1f)

        val verdict = PredictionVerdict(
            shouldTriggerBarrier = shouldTrigger,
            earlyFrostIntensity = frostAlpha,
            predictedDistanceCm = predictedDist,
            triggerReason = reason
        )

        if (shouldTrigger || frostAlpha > 0.25f) {
            onEarlyWarning(verdict)
        }
        return verdict
    }

    override fun onSensorChanged(event: SensorEvent?) {
        event ?: return
        when (event.sensor.type) {
            Sensor.TYPE_GYROSCOPE -> {
                // Скорость наклона экрана к лицу (ось X)
                angularPitchRateRad = event.values.getOrElse(0) { 0f }
            }
            Sensor.TYPE_ACCELEROMETER -> {
                val x = event.values.getOrElse(0) { 0f }
                val y = event.values.getOrElse(1) { 0f }
                val z = event.values.getOrElse(2) { 9.81f }
                val mag = sqrt(x * x + y * y + z * z)
                val delta = abs(mag - lastAccelMag)
                lastAccelMag = mag
                accelJitterEma = accelJitterEma * 0.85f + delta * 0.15f
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
