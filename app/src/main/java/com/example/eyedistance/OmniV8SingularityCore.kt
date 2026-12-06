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

class FhssUltrasonicSonar(
    private val config: OmniConfig? = null
) {
    private val sampleRate = 48000
    private val samplesCount = 3600 // 75 мс импульс

    private val hopFrequencies: FloatArray = config?.radarFrequencies
        ?: floatArrayOf(19200f, 19800f, 20400f, 21000f)

    private val preferredAudioSource: Int = config?.audioSource
        ?: MediaRecorder.AudioSource.UNPROCESSED
    var onBlowDetected: (() -> Unit)? = null

    private var hopIndex = 0

    // Базовый отпечаток кросс-тока корпуса (динамик -> микрофон), обновляется плавно
    private var baselineEchoEnergy: Float = 8.5f

    // Кэшированный банк фильтров Гёрцеля (основная частота + доплеровские сдвиги ±140 Гц)
    private var cachedGoertzelFreq: Float = -1f
    private var cachedGoertzelBank: GoertzelBank? = null

    private fun getDopplerGoertzelBank(centerFreq: Float): GoertzelBank {
        val existing = cachedGoertzelBank
        if (existing != null && cachedGoertzelFreq == centerFreq) return existing

        val bank = GoertzelBank(
            sampleRate = sampleRate,
            targetFrequencies = floatArrayOf(centerFreq - 140f, centerFreq, centerFreq + 140f),
            blockSize = samplesCount
        )
        cachedGoertzelFreq = centerFreq
        cachedGoertzelBank = bank
        return bank
    }

    @SuppressLint("MissingPermission")
    fun measureProximityOnceCm(): Float? {
        var recorder: AudioRecord? = null
        var player: AudioTrack? = null

        return try {
            val freq = hopFrequencies[hopIndex % hopFrequencies.size]
            hopIndex++

            val txBuffer = ShortArray(samplesCount)
            for (i in 0 until samplesCount) {
                val hann = 0.5 * (1.0 - cos(2.0 * PI * i / (samplesCount - 1)))
                val sig = sin(2.0 * PI * freq * i / sampleRate) * hann * 0.07
                txBuffer[i] = (sig * Short.MAX_VALUE).toInt().toShort()
            }

            val rxBuffer = ShortArray(samplesCount)
            recorder = createSafeRecorder(preferredAudioSource, samplesCount * 4) ?: return null

            player = AudioTrack.Builder()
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
            if (read <= 0) return null
            
                        // Детектор сдувания тумана дыханием (низкочастотный поток воздуха в микрофон)
            var sumSq = 0.0
            var diffSum = 0.0
            for (i in 1 until read) {
                val s = rxBuffer[i].toDouble()
                sumSq += s * s
                diffSum += abs(s - rxBuffer[i - 1])
            }
            val rms = sqrt(sumSq / read)
            val avgDiff = diffSum / read
            if (rms > 2200.0 && (avgDiff / rms.coerceAtLeast(1.0)) < 0.28) {
                onBlowDetected?.invoke()
            }

            // Анализ через банк фильтров Гёрцеля (учитывает доплеровский сдвиг при движении)
            val bank = getDopplerGoertzelBank(freq)
            val peakMagnitude = bank.maxEnergy(rxBuffer)

            // Приводим к шкале энергии сигнала
            val scaledEchoEnergy = (peakMagnitude * 32768f) / read
            if (scaledEchoEnergy < 2.0f) return null

            // Плавно обновляем фоновый отпечаток корпуса (динамик -> микрофон)
            baselineEchoEnergy = baselineEchoEnergy * 0.92f + scaledEchoEnergy * 0.08f

            // Относительный прирост отражения от лица/ладони сверх фона корпуса (работает в темноте)
            val reflectionRatio = scaledEchoEnergy / baselineEchoEnergy.coerceAtLeast(3.0f)
            if (reflectionRatio < 1.12f) return null

            // Чем сильнее прирост отражения относительно фона, тем ближе объект (от 14 до 40 см)
            (38.0f - (reflectionRatio - 1.12f) * 32.0f).toFloat().coerceIn(14f, 40f)
        } catch (_: Throwable) {
            null
        } finally {
            // Гарантированное освобождение микрофона и динамика даже при ошибке или входящем звонке
            try { player?.stop() } catch (_: Throwable) {}
            try { player?.release() } catch (_: Throwable) {}
            try { recorder?.stop() } catch (_: Throwable) {}
            try { recorder?.release() } catch (_: Throwable) {}
        }
    }

    @SuppressLint("MissingPermission")
    private fun createSafeRecorder(primarySource: Int, bufferSize: Int): AudioRecord? {
        val sourcesToTry = listOf(
            primarySource,
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC
        ).distinct()

        for (src in sourcesToTry) {
            try {
                val rec = AudioRecord(
                    src,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSize
                )
                if (rec.state == AudioRecord.STATE_INITIALIZED) {
                    return rec
                }
                rec.release()
            } catch (_: Throwable) {
            }
        }
        return null
    }
}
