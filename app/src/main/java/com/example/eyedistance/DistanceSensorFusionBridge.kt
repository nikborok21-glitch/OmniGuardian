package com.example.eyedistance

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat

/**
 * Единый мост слияния данных:
 * 1. Приоритет №1 — MediaPipe FaceLandmarker (478 точек, точность ±1.2 см).
 * 2. Приоритет №2 — FHSS-ультразвуковой сонар 18.8–20.2 кГц (при заклеенной камере или в темноте).
 * 3. Приоритет №3 — Последнее достоверное значение или безопасный фоллбэк.
 */
class DistanceSensorFusionBridge(
    private val context: Context,
    private val mediaPipeProvider: (rotationDegrees: Int) -> Float?,
    private val fhssSonarProvider: () -> Float?
) {
    private var lastValidDistanceCm: Float = 38.0f
    private var consecutiveCameraMisses: Int = 0
    private var activeSourceTag: String = "INIT"

    fun measureBestAvailableDistanceCm(
        rotationDegrees: Int,
        allowCamera: Boolean
    ): Float {
        // 1. Пробуем оптический канал MediaPipe, если камера разрешена и не выдвижная
        if (allowCamera && hasPermission(Manifest.permission.CAMERA)) {
            val opticalDist = try {
                mediaPipeProvider(rotationDegrees)
            } catch (_: Exception) {
                null
            }

            if (opticalDist != null && opticalDist in 10.0f..140.0f) {
                consecutiveCameraMisses = 0
                lastValidDistanceCm = opticalDist
                activeSourceTag = "MEDIAPIPE_3D"
                return opticalDist
            } else {
                consecutiveCameraMisses++
            }
        } else {
            consecutiveCameraMisses++
        }

        // 2. Если камера дала 2+ пустых/чёрных кадра подряд, заклеена или отключена — включаем FHSS-сонар
        if (consecutiveCameraMisses >= 2 && hasPermission(Manifest.permission.RECORD_AUDIO)) {
            val sonarDist = try {
                fhssSonarProvider()
            } catch (_: Exception) {
                null
            }

            if (sonarDist != null && sonarDist in 10.0f..110.0f) {
                lastValidDistanceCm = sonarDist
                activeSourceTag = "FHSS_ULTRASONIC_SONAR"
                return sonarDist
            }
        }

        // 3. Мягкий возврат к последнему валидному замеру (фильтр Калмана в V23 сгладит паузу)
        activeSourceTag = "HOLD_LAST_VALID"
        return lastValidDistanceCm
    }

    fun getActiveSourceTag(): String = activeSourceTag

    private fun hasPermission(permission: String): Boolean {
        return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }
}
