package com.example.eyedistance

import android.annotation.SuppressLint
import android.media.*
import kotlin.math.*

data class V8TelemetrySnapshot(
    val approachRiskSec: Float,
    val chromaticSwingDiopters: Float,
    val estimatedBpm: Int,
    val stressIndex: Float,
    val isOutdoors: Boolean,
    val outdoorLux: Float,
    val solarCrystalMultiplier: Int,
    val sonarDistanceCm: Float?
)

class OmniV8SingularityCore {
    private val greenChannelTimestampsNs = ArrayDeque<Long>()
    private val greenChannelValues = ArrayDeque<Float>()
    private var swingPhaseRad = 0.0

    fun predictApproachIntentSec(
        gyroPitchRadPerSec: Float,
        accelZ: Float,
        currentDistanceCm: Float,
        devicePitchDeg: Float
    ): Float {
        if (devicePitchDeg < 25f) return 0f
        val forwardTilt = max(0f, -gyroPitchRadPerSec)
        val downwardPull = max(0f, accelZ - 9.81f) * 0.15f
        val velocityCmPerSec = (forwardTilt * 18f) + downwardPull
        if (velocityCmPerSec < 2.5f) return 0f
        val deltaToThreshold = max(0f, currentDistanceCm - 26f)
        val timeToBreach = deltaToThreshold / velocityCmPerSec
        return if (timeToBreach <= 1.2f) (1.2f - timeToBreach).coerceIn(0f, 1.2f) else 0f
    }

    fun computeAccommodationSwingDiopters(
        continuousReadingSec: Int,
        ambientLux: Float,
        deltaSec: Float
    ): Float {
        if (ambientLux < 15f || continuousReadingSec < 240) return 0f
        swingPhaseRad += (2.0 * PI / 45.0) * deltaSec
        return (sin(swingPhaseRad) * 0.35).toFloat()
    }

    fun pushRppgSample(timestampNs: Long, foreheadGreenMean: Float) {
        greenChannelTimestampsNs.addLast(timestampNs)
        greenChannelValues.addLast(foreheadGreenMean)
        while (greenChannelTimestampsNs.size > 120) {
            greenChannelTimestampsNs.removeFirst()
            greenChannelValues.removeFirst()
        }
    }

    fun estimateLombScargleBpm(): Pair<Int, Float> {
        if (greenChannelValues.size < 45) return 76 to 0.25f
        val t0 = greenChannelTimestampsNs.first()
        val times = greenChannelTimestampsNs.map { (it - t0) / 1_000_000_000.0 }
        val meanVal = greenChannelValues.average()
        val centered = greenChannelValues.map { it - meanVal }

        var bestFreqHz = 1.25
        var maxPower = -1.0
        var freq = 0.85
        while (freq <= 2.40) {
            val omega = 2.0 * PI * freq
            var sumSin2 = 0.0
            var sumCos2 = 0.0
            for (t in times) {
                sumSin2 += sin(2.0 * omega * t)
                sumCos2 += cos(2.0 * omega * t)
            }
            val tau = atan2(sumSin2, sumCos2) / (2.0 * omega)
            var cNum = 0.0
            var cDen = 0.0
            var sNum = 0.0
            var sDen = 0.0
            for (i in times.indices) {
                val arg = omega * (times[i] - tau)
                val c = cos(arg)
                val s = sin(arg)
                cNum += centered[i] * c
                cDen += c * c
                sNum += centered[i] * s
                sDen += s * s
            }
            val power = 0.5 * ((cNum * cNum) / max(1e-6, cDen) + (sNum * sNum) / max(1e-6, sDen))
            if (power > maxPower) {
                maxPower = power
                bestFreqHz = freq
            }
            freq += 0.05
        }
        val bpm = (bestFreqHz * 60.0).roundToInt().coerceIn(52, 145)
        val stress = ((bpm - 65f) / 60f).coerceIn(0.05f, 1.0f)
        return bpm to stress
    }

    fun validateOutdoors(rawLux: Float, frameLumaY: Float): Pair<Boolean, Float> {
        val effectiveLux = if (rawLux < 3f && frameLumaY > 95f) 420f else rawLux
        val outdoors = effectiveLux >= 1500f
        return outdoors to effectiveLux
    }
}

class FhssUltrasonicSonar {
    private val sampleRate = 48000
    private val hopFrequencies = doubleArrayOf(19300.0, 19750.0, 20200.0, 20600.0)
    private var hopIndex = 0

    @SuppressLint("MissingPermission")
    fun measureProximityOnceCm(): Float? {
        return try {
            val freq = hopFrequencies[hopIndex % hopFrequencies.size]
            hopIndex++
            val samplesCount = 3600
            val txBuffer = ShortArray(samplesCount)
            for (i in 0 until samplesCount) {
                val hann = 0.5 * (1.0 - cos(2.0 * PI * i / (samplesCount - 1)))
                val sig = sin(2.0 * PI * freq * i / sampleRate) * hann * 0.07
                txBuffer[i] = (sig * Short.MAX_VALUE).toInt().toShort()
            }

            val rxBuffer = ShortArray(samplesCount)
            val recorder = AudioRecord(
                MediaRecorder.AudioSource.UNPROCESSED,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                samplesCount * 4
            )
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                recorder.release()
                return null
            }

            val player = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(samplesCount * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()

            player.write(txBuffer, 0, samplesCount)
            recorder.startRecording()
            player.play()
            val read = recorder.read(rxBuffer, 0, samplesCount)
            player.stop()
            player.release()
            recorder.stop()
            recorder.release()

            if (read <= 0) return null
            val echoEnergy = goertzelMagnitude(rxBuffer, read, freq, sampleRate)
            if (echoEnergy < 12.0) return null
            (46.0 - kotlin.math.log10(echoEnergy) * 11.2).toFloat().coerceIn(14f, 45f)
        } catch (_: Throwable) {
            null
        }
    }

    private fun goertzelMagnitude(samples: ShortArray, count: Int, targetFreq: Double, rate: Int): Double {
        val k = (0.5 + (count * targetFreq) / rate).toInt()
        val omega = (2.0 * PI * k) / count
        val coeff = 2.0 * cos(omega)
        var q0 = 0.0
        var q1 = 0.0
        var q2 = 0.0
        for (i in 0 until count) {
            q0 = coeff * q1 - q2 + samples[i]
            q2 = q1
            q1 = q0
        }
        return sqrt(q1 * q1 + q2 * q2 - q1 * q2 * coeff) / count
    }
}
