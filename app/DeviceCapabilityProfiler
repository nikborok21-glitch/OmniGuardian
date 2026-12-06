package com.example.eyedistance

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.media.AudioManager
import android.media.MediaRecorder
import android.os.Build
import android.view.WindowManager

enum class PerformanceTier { ULTRA, BALANCED, LITE }

data class OmniConfig(
    val tier: PerformanceTier,
    val blurRadius: Int,
    val useAgslShader: Boolean,
    val radarFrequencies: FloatArray,
    val audioSource: Int,
    val targetCameraFps: Int
)

object DeviceCapabilityProfiler {

    fun buildConfig(context: Context): OmniConfig {
        val windowManager = context.getSystemService(WindowManager::class.java)
        val audioManager = context.getSystemService(AudioManager::class.java)
        val sensorManager = context.getSystemService(SensorManager::class.java)

        val isBlurSupported = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            windowManager?.isCrossWindowBlurEnabled == true
        } else false

        val supportsUnprocessedAudio = audioManager
            ?.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"

        val hasGyro = sensorManager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null

        val isHighEnd = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                isBlurSupported && supportsUnprocessedAudio && hasGyro

        return when {
            isHighEnd -> OmniConfig(
                tier = PerformanceTier.ULTRA,
                blurRadius = 64,
                useAgslShader = true,
                radarFrequencies = floatArrayOf(19200f, 19800f, 20400f, 21000f),
                audioSource = MediaRecorder.AudioSource.UNPROCESSED,
                targetCameraFps = 60
            )
            isBlurSupported && hasGyro -> OmniConfig(
                tier = PerformanceTier.BALANCED,
                blurRadius = 32,
                useAgslShader = false,
                radarFrequencies = floatArrayOf(18200f, 18700f, 19200f),
                audioSource = MediaRecorder.AudioSource.VOICE_RECOGNITION,
                targetCameraFps = 30
            )
            else -> OmniConfig(
                tier = PerformanceTier.LITE,
                blurRadius = 0,
                useAgslShader = false,
                radarFrequencies = floatArrayOf(17600f, 18100f),
                audioSource = MediaRecorder.AudioSource.MIC,
                targetCameraFps = 24
            )
        }
    }
}
