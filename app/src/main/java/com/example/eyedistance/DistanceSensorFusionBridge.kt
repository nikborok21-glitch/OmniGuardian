package com.example.eyedistance

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat

/**
 * Единый мост слияния и взаимной калибровки датчиков (OS-Symbiosis Core):
 * 1. Приоритет №1 — MediaPipe FaceLandmarker 3D (эталонный замер, калибрует сонар).
 * 2. Приоритет №2 — Бесшумный FHSS-сонар (подхватывает при сворачивании приложения или в темноте).
 * 3. Приоритет №3 — Инерциальное удержание последнего достоверного замера с плавным возвратом к норме.
 */
class DistanceSensorFusionBridge(
    private val context: Context,
    private val mediaPipeProvider: (rotationDegrees: Int) -> Float?,
    private val fhssSonarProvider: () -> Float?
) {
    private var lastValidDistanceCm: Float = 38.0f
    private var lastValidTimestampMs: Long = 0L
    private var consecutiveCameraMisses: Int = 0
    private var activeSourceTag: String = "INIT"

    // Поправка взаимной калибровки между оптикой и акустикой для конкретного корпуса смартфона
    private var acousticBiasCm: Float = 0.0f

    fun measureBestAvailableDistanceCm(
        rotationDegrees: Int,
        allowCamera: Boolean
    ): Float {
        val now = System.currentTimeMillis()
        var opticalDist: Float? = null

        if (allowCamera && hasPermission(Manifest.permission.CAMERA)) {
            opticalDist = try {
                mediaPipeProvider(rotationDegrees)
            } catch (_: Exception) {
                null
            }
        }

        // 1. Оптический эталон (MediaPipe 3D + Пуркинье)
        if (opticalDist != null && opticalDist in 10.0f..140.0f) {
            consecutiveCameraMisses = 0
            lastValidDistanceCm = opticalDist
            lastValidTimestampMs = now
            activeSourceTag = "MEDIAPIPE_3D"

            // Если параллельно доступен сонар — плавно калибруем его смещение под акустику комнаты
            val rawSonar = try { fhssSonarProvider() } catch (_: Exception) { null }
            if (rawSonar != null && rawSonar in 12.0f..90.0f) {
                val delta = (opticalDist - rawSonar).coerceIn(-12.0f, 12.0f)
                acousticBiasCm = acousticBiasCm * 0.8f + delta * 0.2f
            }
            return opticalDist
        } else {
            consecutiveCameraMisses++
        }

        // 2. Акустический FHSS-сонар (работает в темноте и в фоне при свёрнутом приложении)
        if (consecutiveCameraMisses >= 1 && hasPermission(Manifest.permission.RECORD_AUDIO)) {
            val rawSonarDist = try {
                fhssSonarProvider()
            } catch (_: Exception) {
                null
            }

            if (rawSonarDist != null && rawSonarDist in 10.0f..110.0f) {
                val calibratedSonar = (rawSonarDist + acousticBiasCm).coerceIn(12.0f, 110.0f)
                lastValidDistanceCm = calibratedSonar
                lastValidTimestampMs = now
                activeSourceTag = "FHSS_SONAR_FUSED"
                return calibratedSonar
            }
        }

        // 3. Если оба датчика временно недоступны дольше 4 сек — плавно возвращаем к 38 см, чтобы не застревать в тумане
        if (now - lastValidTimestampMs > 4000L) {
            lastValidDistanceCm += 0.15f * (38.0f - lastValidDistanceCm)
        }
        activeSourceTag = "INERTIAL_HOLD"
        return lastValidDistanceCm
    }

    fun getActiveSourceTag(): String = activeSourceTag

    private fun hasPermission(permission: String): Boolean {
        return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }
}
