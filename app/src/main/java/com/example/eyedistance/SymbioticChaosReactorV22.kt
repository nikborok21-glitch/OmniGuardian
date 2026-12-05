package com.example.eyedistance

import android.app.ActivityManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.Surface
import android.view.View
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.nio.charset.StandardCharsets
import kotlin.math.abs
import kotlin.math.sqrt

data class DeviceChaosProfile(
    val isLowRamDevice: Boolean,
    val totalRamMb: Long,
    val hasMotorizedFrontCamera: Boolean,
    val targetFrameIntervalMs: Long,
    val enableHeavyCaustics: Boolean
)

object SymbioticChaosReactorV22 {

    private const val FALLBACK_CHANNEL_ID = "omni_v22_zero_perm_channel"

    fun analyzeDeviceChaosProfile(context: Context): DeviceChaosProfile {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        activityManager?.getMemoryInfo(memInfo)

        val totalRamMb = memInfo.totalMem / (1024L * 1024L)
        val isLowRam = (activityManager?.isLowRamDevice == true) || (totalRamMb in 1L..3584L)
        val motorized = hasMotorizedFrontCamera(context)

        val frameInterval = when {
            isLowRam && motorized -> 4000L
            isLowRam -> 3500L
            motorized -> 2500L
            else -> 1000L
        }

        return DeviceChaosProfile(
            isLowRamDevice = isLowRam,
            totalRamMb = totalRamMb,
            hasMotorizedFrontCamera = motorized,
            targetFrameIntervalMs = frameInterval,
            enableHeavyCaustics = !isLowRam
        )
    }

    private fun hasMotorizedFrontCamera(context: Context): Boolean {
        return try {
            val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return false
            for (id in cameraManager.cameraIdList) {
                val chars = cameraManager.getCameraCharacteristics(id)
                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                if (facing == CameraCharacteristics.LENS_FACING_FRONT) {
                    val capabilities = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
                    if (capabilities != null && capabilities.isEmpty()) {
                        return true
                    }
                }
            }
            false
        } catch (_: Exception) {
            false
        }
    }

    fun computeMediaPipeRotation(
        context: Context,
        cameraId: String,
        displayRotation: Int
    ): Int {
        return try {
            val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return 0
            val chars = cameraManager.getCameraCharacteristics(cameraId)
            val sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
            val facing = chars.get(CameraCharacteristics.LENS_FACING) ?: CameraCharacteristics.LENS_FACING_FRONT

            val deviceDegrees = when (displayRotation) {
                Surface.ROTATION_0 -> 0
                Surface.ROTATION_90 -> 90
                Surface.ROTATION_180 -> 180
                Surface.ROTATION_270 -> 270
                else -> 0
            }

            val rawAngle = if (facing == CameraCharacteristics.LENS_FACING_FRONT) {
                (sensorOrientation + deviceDegrees) % 360
            } else {
                (sensorOrientation - deviceDegrees + 360) % 360
            }
            ((rawAngle % 360) + 360) % 360
        } catch (_: Exception) {
            0
        }
    }
    fun safeAttachOrUpdateOverlay(
        windowManager: WindowManager,
        view: View,
        params: WindowManager.LayoutParams,
        onTokenInvalidated: (() -> View)? = null
    ): Boolean {
        return try {
            if (view.isAttachedToWindow) {
                windowManager.updateViewLayout(view, params)
            } else {
                windowManager.addView(view, params)
            }
            true
        } catch (_: WindowManager.BadTokenException) {
            val recreated = onTokenInvalidated?.invoke() ?: return false
            return try {
                windowManager.addView(recreated, params)
                true
            } catch (_: Exception) {
                false
            }
        } catch (_: Exception) {
            false
        }
    }

    fun saveAtomicState(context: Context, fileName: String, payload: JSONObject): Boolean {
        return try {
            val dir = File(context.filesDir, "omni_atomic").apply { mkdirs() }
            val primaryFile = File(dir, fileName)
            val backupFile = File(dir, "$fileName.bak")
            val bytes = payload.toString(2).toByteArray(StandardCharsets.UTF_8)

            val atomicPrimary = AtomicFile(primaryFile)
            val fos1 = atomicPrimary.startWrite()
            try {
                fos1.write(bytes)
                atomicPrimary.finishWrite(fos1)
            } catch (e: Exception) {
                atomicPrimary.failWrite(fos1)
                throw e
            }

            val atomicBackup = AtomicFile(backupFile)
            val fos2 = atomicBackup.startWrite()
            try {
                fos2.write(bytes)
                atomicBackup.finishWrite(fos2)
            } catch (e: Exception) {
                atomicBackup.failWrite(fos2)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun loadAtomicState(context: Context, fileName: String): JSONObject? {
        val dir = File(context.filesDir, "omni_atomic")
        val primaryFile = File(dir, fileName)
        val backupFile = File(dir, "$fileName.bak")

        for (candidate in listOf(primaryFile, backupFile)) {
            if (!candidate.exists()) continue
            try {
                val content = AtomicFile(candidate).readFully().toString(StandardCharsets.UTF_8)
                return JSONObject(content)
            } catch (_: Exception) {
                continue
            }
        }
        return null
    }

    fun pulseLumiHapticKnock(context: Context) {
        try {
            val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            if (vibrator?.hasVibrator() != true) return

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val timings = longArrayOf(0L, 45L, 90L, 45L)
                val amplitudes = intArrayOf(0, 95, 0, 130)
                vibrator.vibrate(VibrationEffect.createWaveform(timings, amplitudes, -1))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(longArrayOf(0L, 45L, 90L, 45L), -1)
            }
        } catch (_: Exception) {
        }
    }

    fun showZeroPermissionFallbackAlert(context: Context, title: String, message: String) {
        try {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    FALLBACK_CHANNEL_ID,
                    "Omni-Guardian Тактильный Щит",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Резервное напоминание о дистанции без лишних разрешений"
                    enableVibration(true)
                }
                manager.createNotificationChannel(channel)
            }

            val notification = NotificationCompat.Builder(context, FALLBACK_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(title)
                .setContentText(message)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .build()

            manager.notify(2201, notification)
            pulseLumiHapticKnock(context)
        } catch (_: Exception) {
        }
    }
}
class ZeroPermissionFallbackGuardian(
    private val context: Context,
    private val onCloseProximityDetected: () -> Unit
) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val proximitySensor = sensorManager?.getDefaultSensor(Sensor.TYPE_PROXIMITY)
    private val accelSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    private var lastTriggerMs = 0L
    private var nearProximity = false
    private var steepTiltDetected = false

    fun start() {
        proximitySensor?.let {
            sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL)
        }
        accelSensor?.let {
            sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
    }

    fun stop() {
        sensorManager?.unregisterListener(this)
    }

    override fun onSensorChanged(event: SensorEvent?) {
        event ?: return
        when (event.sensor.type) {
            Sensor.TYPE_PROXIMITY -> {
                val maxRange = event.sensor.maximumRange
                nearProximity = event.values.firstOrNull()?.let { it < maxRange && it < 5.0f } ?: false
            }
            Sensor.TYPE_ACCELEROMETER -> {
                val x = event.values.getOrElse(0) { 0f }
                val y = event.values.getOrElse(1) { 0f }
                val z = event.values.getOrElse(2) { 9.81f }
                val norm = sqrt(x * x + y * y + z * z).coerceAtLeast(0.001f)
                val flatFactor = abs(z) / norm
                steepTiltDetected = flatFactor > 0.88f
            }
        }

        val now = System.currentTimeMillis()
        if (nearProximity && steepTiltDetected && now - lastTriggerMs > 8000L) {
            lastTriggerMs = now
            SymbioticChaosReactorV22.pulseLumiHapticKnock(context)
            onCloseProximityDetected()
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
