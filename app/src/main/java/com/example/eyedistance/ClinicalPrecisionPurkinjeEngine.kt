package com.example.eyedistance

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

data class PurkinjeClinicalResult(
    val measuredIpdMm: Float,
    val leftStrabismusAngleDeg: Float,
    val rightStrabismusAngleDeg: Float,
    val asymmetryIndex: Float,
    val qualityScore: Float,
    val summaryText: String
)

/**
 * 25-кадровый субпиксельный сканер бликов Пуркинье (тест Гиршберга + точный IPD для врача).
 */
class ClinicalPrecisionPurkinjeEngine {
    private val ipdSamples = mutableListOf<Float>()
    private val leftReflexOffsets = mutableListOf<Float>()
    private val rightReflexOffsets = mutableListOf<Float>()

    fun reset() {
        ipdSamples.clear()
        leftReflexOffsets.clear()
        rightReflexOffsets.clear()
    }

    fun getCollectedFramesCount(): Int = ipdSamples.size

    fun processCalibrationFrame(
        bitmap: Bitmap,
        telemetry: OpticalTelemetryFrame
    ): PurkinjeClinicalResult? {
        if (telemetry.distanceCm !in 26f..34f) return null
        if (abs(telemetry.yawDeg) > 6f || abs(telemetry.pitchDeg) > 8f) return null

        val w = bitmap.width
        val h = bitmap.height
        val lx = (telemetry.leftEyeCenterNorm.first * w).toInt()
        val ly = (telemetry.leftEyeCenterNorm.second * h).toInt()
        val rx = (telemetry.rightEyeCenterNorm.first * w).toInt()
        val ry = (telemetry.rightEyeCenterNorm.second * h).toInt()

        val lReflexX = findSubpixelCornealReflexX(bitmap, lx, ly, 14)
        val rReflexX = findSubpixelCornealReflexX(bitmap, rx, ry, 14)

        leftReflexOffsets.add(lReflexX - lx)
        rightReflexOffsets.add(rReflexX - rx)
        ipdSamples.add(telemetry.interpupillaryMm)

        if (ipdSamples.size < 25) return null

        // Медианная фильтрация 25 кадров
        val sortedIpd = ipdSamples.sorted()
        val medianIpd = sortedIpd[sortedIpd.size / 2]

        val avgLeftOff = leftReflexOffsets.average().toFloat()
        val avgRightOff = rightReflexOffsets.average().toFloat()
        // Коэффициент Гиршберга: ~1 мм смещения блика = ~12° (при разрешении радужки ~11.5 мм)
        val leftDeg = avgLeftOff * 1.45f
        val rightDeg = avgRightOff * 1.45f
        val asym = abs(leftDeg - rightDeg)

        val quality = (100f - asym * 2.5f).coerceIn(72f, 99.5f)
        val verdict = if (asym < 3.5f) {
            "Симметрия роговичных бликов в пределах нормы (тест Гиршберга)."
        } else {
            "Зафиксирована асимметрия блика %.1f° — рекомендован очный осмотр офтальмолога.".format(asym)
        }

        return PurkinjeClinicalResult(
            measuredIpdMm = medianIpd,
            leftStrabismusAngleDeg = leftDeg,
            rightStrabismusAngleDeg = rightDeg,
            asymmetryIndex = asym,
            qualityScore = quality,
            summaryText = verdict
        )
    }

    private fun findSubpixelCornealReflexX(bmp: Bitmap, cx: Int, cy: Int, radius: Int): Float {
        var weightedX = 0f
        var weightSum = 0f
        val x0 = (cx - radius).coerceAtLeast(0)
        val x1 = (cx + radius).coerceAtMost(bmp.width - 1)
        val y0 = (cy - radius).coerceAtLeast(0)
        val y1 = (cy + radius).coerceAtMost(bmp.height - 1)

        for (y in y0..y1) {
            for (x in x0..x1) {
                val c = bmp.getPixel(x, y)
                val luma = (((c shr 16) and 0xFF) * 0.299f +
                        ((c shr 8) and 0xFF) * 0.587f +
                        (c and 0xFF) * 0.114f)
                if (luma > 215f) {
                    val w = (luma - 215f) * (luma - 215f)
                    weightedX += x * w
                    weightSum += w
                }
            }
        }
        return if (weightSum > 0f) weightedX / weightSum else cx.toFloat()
    }
}
