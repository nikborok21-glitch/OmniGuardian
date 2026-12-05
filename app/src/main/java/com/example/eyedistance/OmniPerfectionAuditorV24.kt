package com.example.eyedistance

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.BatteryManager
import kotlin.math.max

data class ClinicalMyopiaLoad(
    val distanceCm: Float,
    val accommodationDemandDiopters: Float,
    val addedDiopterHours: Float,
    val riskLevel: String
)

data class ThermalAndCallStatus(
    val isCallOrVoiceActive: Boolean,
    val batteryTempCelsius: Float,
    val isThermalThrottleNeeded: Boolean,
    val recommendedIntervalMultiplier: Float
)

object OmniPerfectionAuditorV24 {

    /**
     * 1. Расчёт нагрузки в Диоптрий-Часах (мировой стандарт Myopia Control 3.0)
     * Формула: D = 100 / distanceCm; DiopterHours = D * (durationSec / 3600)
     */
    fun computeDiopterHourIncrement(distanceCm: Float, durationSec: Float): ClinicalMyopiaLoad {
        val safeDistCm = distanceCm.coerceIn(10f, 150f)
        val demandDiopters = 100f / safeDistCm
        val hours = max(0f, durationSec) / 3600f
        val diopterHours = demandDiopters * hours

        val risk = when {
            safeDistCm < 25f -> "HIGH_SPASM_RISK"
            safeDistCm < 35f -> "MODERATE_LOAD"
            else -> "SAFE_ERGONOMIC"
        }

        return ClinicalMyopiaLoad(
            distanceCm = safeDistCm,
            accommodationDemandDiopters = demandDiopters,
            addedDiopterHours = diopterHours,
            riskLevel = risk
        )
    }

    /**
     * 2. Проверка активного звонка / записи голосового и температуры батареи (защита от троттлинга на Xiaomi/Tecno)
     */
    fun inspectCallAndThermalState(context: Context): ThermalAndCallStatus {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val audioMode = audioManager?.mode ?: AudioManager.MODE_NORMAL
        val isCallActive = audioMode == AudioManager.MODE_IN_CALL ||
            audioMode == AudioManager.MODE_IN_COMMUNICATION ||
            audioMode == AudioManager.MODE_RINGTONE

        val batteryIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val rawTemp = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 300) ?: 300
        val tempCelsius = rawTemp / 10.0f

        val thermalThrottle = tempCelsius >= 39.5f
        val multiplier = when {
            tempCelsius >= 42.0f -> 3.0f
            tempCelsius >= 39.5f -> 2.0f
            else -> 1.0f
        }

        return ThermalAndCallStatus(
            isCallOrVoiceActive = isCallActive,
            batteryTempCelsius = tempCelsius,
            isThermalThrottleNeeded = thermalThrottle,
            recommendedIntervalMultiplier = multiplier
        )
    }

    /**
     * 3. Единый арбитр цикла: решает, можно ли сейчас запускать камеру/сонар или нужна пауза
     */
    fun shouldPauseSensorsNow(context: Context): Boolean {
        val state = inspectCallAndThermalState(context)
        return state.isCallOrVoiceActive
    }
}
