package com.example.eyedistance

import kotlin.math.PI
import kotlin.math.abs

class OneEuroFilter(
    private val minCutoff: Float = 1.2f,
    private val beta: Float = 0.08f,
    private val dCutoff: Float = 1.0f
) {
    private var xPrev: Float? = null
    private var dxPrev: Float = 0f
    private var tPrev: Long = 0L

    fun filter(x: Float, timestampNanos: Long): Float {
        if (xPrev == null) {
            xPrev = x
            tPrev = timestampNanos
            return x
        }

        val rawDt = (timestampNanos - tPrev) / 1_000_000_000f
        // Защита от "квантового скачка" при потере лица более чем на 150 мс
        if (rawDt > 0.15f) {
            xPrev = x
            dxPrev = 0f
            tPrev = timestampNanos
            return x
        }

        val dt = rawDt.coerceAtLeast(1e-5f)
        tPrev = timestampNanos

        val dx = (x - xPrev!!) / dt
        val edx = lowPass(dx, dxPrev, alpha(dt, dCutoff))
        dxPrev = edx

        val cutoff = minCutoff + beta * abs(edx)
        val filtered = lowPass(x, xPrev!!, alpha(dt, cutoff))
        xPrev = filtered
        return filtered
    }

    fun reset() {
        xPrev = null
        dxPrev = 0f
        tPrev = 0L
    }

    private fun alpha(dt: Float, cutoff: Float): Float {
        val tau = 1.0f / (2.0f * PI.toFloat() * cutoff)
        return 1.0f / (1.0f + tau / dt)
    }

    private fun lowPass(x: Float, xPrev: Float, alpha: Float): Float =
        xPrev + alpha * (x - xPrev)
}

class PoseSmoother(
    minCutoff: Float = 1.2f,
    beta: Float = 0.08f
) {
    private val filterX = OneEuroFilter(minCutoff, beta)
    private val filterY = OneEuroFilter(minCutoff, beta)
    private val filterZ = OneEuroFilter(minCutoff, beta)

    fun smoothTranslation(
        rawX: Float,
        rawY: Float,
        rawZ: Float,
        timestampNs: Long,
        isFrontCamera: Boolean = true
    ): FloatArray {
        // Инверсия X для фронтальной камеры (фикс зеркалирования)
        val correctedX = if (isFrontCamera) -rawX else rawX

        val sx = filterX.filter(correctedX, timestampNs)
        val sy = filterY.filter(rawY, timestampNs)
        val sz = filterZ.filter(rawZ, timestampNs)

        // Радиальная компенсация искажений широкоугольной оптики по краям экрана
        val r2 = sx * sx + sy * sy
        val radialScale = 1.0f + 0.165f * r2

        return floatArrayOf(sx * radialScale, sy * radialScale, sz)
    }

    fun reset() {
        filterX.reset()
        filterY.reset()
        filterZ.reset()
    }
}
