package com.example.eyedistance

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sqrt

class GoertzelBank(
    private val sampleRate: Int,
    private val targetFrequencies: FloatArray,
    private val blockSize: Int
) {
    private val coeffs = FloatArray(targetFrequencies.size) { i ->
        val k = (0.5f + (blockSize * targetFrequencies[i]) / sampleRate).toInt()
        val omega = (2.0 * PI * k / blockSize).toFloat()
        2.0f * cos(omega)
    }

    private val hannWindow = FloatArray(blockSize) { i ->
        0.5f * (1f - cos(2.0 * PI * i / (blockSize - 1))).toFloat()
    }

    fun computeMagnitudes(samples: ShortArray): FloatArray {
        val results = FloatArray(targetFrequencies.size)
        val limit = minOf(samples.size, blockSize)

        for (f in targetFrequencies.indices) {
            var q0: Float
            var q1 = 0f
            var q2 = 0f
            val coeff = coeffs[f]

            for (i in 0 until limit) {
                val normalizedSample = (samples[i] / 32768f) * hannWindow[i]
                q0 = coeff * q1 - q2 + normalizedSample
                q2 = q1
                q1 = q0
            }
            val magnitudeSq = (q1 * q1 + q2 * q2 - q1 * q2 * coeff).coerceAtLeast(0f)
            results[f] = sqrt(magnitudeSq)
        }
        return results
    }

    fun maxEnergy(samples: ShortArray): Float {
        val magnitudes = computeMagnitudes(samples)
        return magnitudes.maxOrNull() ?: 0f
    }
}
