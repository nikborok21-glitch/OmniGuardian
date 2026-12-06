package com.example.eyedistance

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Единый мост слияния и взаимной калибровки датчиков (OS-Symbiosis Core + Gyro-Acoustic Radar):
 * 1. Приоритет №1 — MediaPipe FaceLandmarker 3D (эталонный замер, калибрует сонар в статике).
 * 2. Приоритет №2 — Бесшумный гиро-акустический FHSS-сонар (с подавлением ложных срабатываний от движения руки).
 * 3. Приоритет №3 — Инерциальное удержание с временем-независимым возвратом к безопасной норме.
 */
class DistanceSensorFusionBridge(
    private val context: Context,
    private val mediaPipeProvider: (rotationDegrees: Int) -> Float?,
    private val fhssSonarProvider: () -> Float?
) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val gyroscope = sensorManager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

    // Сглаживающий фильтр для бесшовного перехода между камерой и сонаром
    private val outputFilter = OneEuroFilter(minCutoff = 1.4f, beta = 0.06f)

    private var lastValidDistanceCm: Float = 38.0f
    private var lastValidTimestampMs: Long = 0L
    private var lastDecayTimestampMs: Long = 0L
    private var consecutiveCameraMisses: Int = 0
    private var activeSourceTag: String = "INIT"

    // Поправка взаимной калибровки между оптикой и акустикой для конкретного корпуса смартфона
    private var acousticBiasCm: Float = 0.0f

    // Модуль угловой скорости телефона (рад/с) для отсечения паразитного Доплера от руки
    @Volatile
    var currentGyroMagnitude: Float = 0f
        private set

    private var sensorsActive = false

    fun startGyroGating() {
        if (sensorsActive || gyroscope == null) return
        sensorManager?.registerListener(this, gyroscope, SensorManager.SENSOR_DELAY_GAME)
        sensorsActive = true
    }

    fun stopGyroGating() {
        if (!sensorsActive) return
        sensorManager?.unregisterListener(this)
        sensorsActive = false
        currentGyroMagnitude = 0f
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type == Sensor.TYPE_GYROSCOPE) {
            val wx = event.values[0]
            val wy = event.values[1]
            val wz = event.values[2]
            currentGyroMagnitude = sqrt(wx * wx + wy * wy + wz * wz)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    fun measureBestAvailableDistanceCm(
        rotationDegrees: Int,
        allowCamera: Boolean
    ): Float {
        val nowMs = System.currentTimeMillis()
        val nowNs = System.nanoTime()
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
            lastValidTimestampMs = nowMs
            lastDecayTimestampMs = nowMs
            activeSourceTag = "MEDIAPIPE_3D"

            // Калибруем сонар ТОЛЬКО когда телефон держится спокойно (гироскоп < 0.28 рад/с),
            // иначе движение руки испортит acousticBiasCm
            if (currentGyroMagnitude < 0.28f) {
                val rawSonar = try { fhssSonarProvider() } catch (_: Exception) { null }
                if (rawSonar != null && rawSonar in 12.0f..90.0f) {
                    val delta = (opticalDist - rawSonar).coerceIn(-12.0f, 12.0f)
                    acousticBiasCm = acousticBiasCm * 0.85f + delta * 0.15f
                }
            }
            return outputFilter.filter(opticalDist, nowNs)
        } else {
            consecutiveCameraMisses++
        }

        // 2. Бесшумный гиро-акустический FHSS-сонар (работает в темноте и в фоне)
        if (consecutiveCameraMisses >= 1 && hasPermission(Manifest.permission.RECORD_AUDIO)) {
            val rawSonarDist = try {
                fhssSonarProvider()
            } catch (_: Exception) {
                null
            }

            if (rawSonarDist != null && rawSonarDist in 10.0f..110.0f) {
                val calibratedSonar = (rawSonarDist + acousticBiasCm).coerceIn(12.0f, 110.0f)

                // Гиро-гейтинг: если телефон резко крутят в руке (> 0.35 рад/с),
                // игнорируем резкие скачки сонара (более 8 см за кадр), вызванные паразитным Доплером
                val isHighMotion = currentGyroMagnitude > 0.35f
                val jumpCm = abs(calibratedSonar - lastValidDistanceCm)

                if (!isHighMotion || jumpCm < 8.0f) {
                    lastValidDistanceCm = calibratedSonar
                    lastValidTimestampMs = nowMs
                    lastDecayTimestampMs = nowMs
                    activeSourceTag = if (isHighMotion) "FHSS_GYRO_DAMPED" else "FHSS_SONAR_FUSED"
                    return outputFilter.filter(calibratedSonar, nowNs)
                }
            }
        }

        // 3. Время-независимое инерциальное удержание (одинаковая скорость на 30, 60 и 120 Гц)
        if (nowMs - lastValidTimestampMs > 4000L) {
            val dtSec = ((nowMs - lastDecayTimestampMs).coerceIn(1L, 500L)) / 1000f
            lastDecayTimestampMs = nowMs
            // Плавный возврат к безопасным 38 см за ~2 секунды
            val alpha = (1.5f * dtSec).coerceIn(0f, 1f)
            lastValidDistanceCm += alpha * (38.0f - lastValidDistanceCm)
        } else {
            lastDecayTimestampMs = nowMs
        }

        activeSourceTag = "INERTIAL_HOLD"
        return outputFilter.filter(lastValidDistanceCm, nowNs)
    }

    fun getActiveSourceTag(): String = activeSourceTag

    private fun hasPermission(permission: String): Boolean {
        return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }
}
