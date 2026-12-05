package com.example.eyedistance

import kotlin.math.abs

data class OcularBiometricsState(
    val blinksPerMinute: Float,
    val incompleteBlinkRatio: Float,
    val perclosFatigueIndex: Float,
    val isEyesClosedForPalming: Boolean,
    val isSquinting: Boolean,
    val dryEyeAlertNeeded: Boolean,
    val lastFullBlinkTimestampMs: Long
)

class AutonomicOcularAndBlinkEngine {
    private val fullBlinkTimestamps = ArrayDeque<Long>()
    private val incompleteBlinkTimestamps = ArrayDeque<Long>()
    private val earHistory = ArrayDeque<Pair<Long, Float>>()

    private var openBaselineEar = 0.30f
    private var minDipEar = 1.0f
    private var inBlinkDip = false
    private var dipStartMs = 0L
    private var lastFullBlinkMs = System.currentTimeMillis()

    fun update(leftEar: Float, rightEar: Float, timestampMs: Long): OcularBiometricsState {
        val avgEar = (leftEar + rightEar) * 0.5f

        // Плавная адаптация базового раскрытия век конкретного пользователя
        if (avgEar > openBaselineEar * 0.85f && avgEar in 0.21f..0.42f) {
            openBaselineEar = 0.94f * openBaselineEar + 0.06f * avgEar
        }

        val closeThreshold = openBaselineEar * 0.58f
        val incompleteThreshold = openBaselineEar * 0.74f

        earHistory.addLast(Pair(timestampMs, avgEar))
        while (earHistory.isNotEmpty() && timestampMs - earHistory.first().first > 60_000L) {
            earHistory.removeFirst()
        }

        // Детекция полного и неполного моргания (NIBUT)
        if (avgEar < incompleteThreshold) {
            if (!inBlinkDip) {
                inBlinkDip = true
                dipStartMs = timestampMs
                minDipEar = avgEar
            } else if (avgEar < minDipEar) {
                minDipEar = avgEar
            }
        } else if (inBlinkDip) {
            val dipDuration = timestampMs - dipStartMs
            if (dipDuration in 50L..650L) {
                if (minDipEar <= closeThreshold) {
                    fullBlinkTimestamps.addLast(timestampMs)
                    lastFullBlinkMs = timestampMs
                } else {
                    incompleteBlinkTimestamps.addLast(timestampMs)
                }
            }
            inBlinkDip = false
            minDipEar = 1.0f
        }

        // Очистка событий старше 60 секунд
        while (fullBlinkTimestamps.isNotEmpty() && timestampMs - fullBlinkTimestamps.first() > 60_000L) {
            fullBlinkTimestamps.removeFirst()
        }
        while (incompleteBlinkTimestamps.isNotEmpty() && timestampMs - incompleteBlinkTimestamps.first() > 60_000L) {
            incompleteBlinkTimestamps.removeFirst()
        }

        val fullCount = fullBlinkTimestamps.size.toFloat()
        val incCount = incompleteBlinkTimestamps.size.toFloat()
        val totalBlinks = fullCount + incCount
        val incRatio = if (totalBlinks > 0f) incCount / totalBlinks else 0f

        // PERCLOS: доля кадров за последнюю минуту с полузакрытыми глазами (сонливость)
        var drowsyFrames = 0
        for (entry in earHistory) {
            if (entry.second < openBaselineEar * 0.68f) drowsyFrames++
        }
        val perclos = if (earHistory.isNotEmpty()) drowsyFrames.toFloat() / earHistory.size else 0f

        // Закрытые глаза для пальминга / аудио-экспедиций (> 1.1 сек подряд)
        val closedForPalming = inBlinkDip && (timestampMs - dipStartMs > 1100L)

        // Прищур (устойчивое сужение век без полного моргания)
        val isSquinting = !inBlinkDip && avgEar in (closeThreshold * 1.02f)..(openBaselineEar * 0.76f)

        val dryEyeNeeded = (fullCount < 9f && (timestampMs - lastFullBlinkMs > 12_000L)) || incRatio > 0.45f

        return OcularBiometricsState(
            blinksPerMinute = fullCount,
            incompleteBlinkRatio = incRatio,
            perclosFatigueIndex = perclos,
            isEyesClosedForPalming = closedForPalming,
            isSquinting = isSquinting,
            dryEyeAlertNeeded = dryEyeNeeded,
            lastFullBlinkTimestampMs = lastFullBlinkMs
        )
    }
}
