package com.example.eyedistance

import android.content.Context
import android.graphics.Bitmap
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.util.SizeF
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.ImageProcessingOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarkerResult
import kotlin.math.*

data class OpticalTelemetryFrame(
    val distanceCm: Float,
    val confidence: Float,
    val interpupillaryMm: Float,
    val pitchDeg: Float,
    val yawDeg: Float,
    val rollDeg: Float,
    val leftEyeEar: Float,
    val rightEyeEar: Float,
    val leftEyeCenterNorm: Pair<Float, Float>,
    val rightEyeCenterNorm: Pair<Float, Float>,
    val foreheadLumaGreen: Float,
    val facesCount: Int,
    val isGlassesGlareDetected: Boolean,
    val timestampMs: Long
)

class Camera2OpticalCalibrationEngine(private val context: Context) {
    private var focalFactorPixels = 680f

    fun calibrateForFrontCamera(cameraId: String, frameWidthPx: Int, frameHeightPx: Int): Float {
        try {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val chars = cm.getCameraCharacteristics(cameraId)
            val focalLengths = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
            val sensorSize: SizeF? = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)

            if (focalLengths != null && focalLengths.isNotEmpty() && sensorSize != null && sensorSize.width > 0f) {
                val fMm = focalLengths[0]
                val fovRad = 2.0 * atan((sensorSize.width / (2.0 * fMm)).toDouble())
                val maxDim = max(frameWidthPx, frameHeightPx).toFloat()
                // Учёт кропа фронтальной камеры (типичный фактор ~1.12)
                focalFactorPixels = ((maxDim / 2.0) / tan(fovRad / 2.0)).toFloat() * 0.92f
            }
        } catch (_: Exception) {
            focalFactorPixels = max(frameWidthPx, frameHeightPx) * 0.88f
        }
        return focalFactorPixels
    }

    fun getFocalFactor(): Float = focalFactorPixels
}

class OmniIpdAndDistanceEngine(private val context: Context) {
    private var faceLandmarker: FaceLandmarker? = null
    private val prefs = context.getSharedPreferences("omni_optics_prefs", Context.MODE_PRIVATE)

    // Фильтр Калмана для сглаживания дистанции и оценки скорости сближения
    private var kalmanDistCm = 38f
    private var kalmanVelocityCmPerSec = 0f
    private var lastUpdateMs = 0L

    // Полировка углов 3D-камеры (OneEuroFilter со сбросом при потере лица > 150 мс)
    private val yawFilter = OneEuroFilter(minCutoff = 1.2f, beta = 0.08f)
    private val pitchFilter = OneEuroFilter(minCutoff = 1.2f, beta = 0.08f)
    private val rollFilter = OneEuroFilter(minCutoff = 1.2f, beta = 0.08f)

    // Калиброванный IPD пользователя (по умолчанию: ребёнок ~56мм, взрослый ~63мм)
    var userIpdMm: Float
        get() = prefs.getFloat("calibrated_ipd_mm", 58.0f)
        set(value) = prefs.edit().putFloat("calibrated_ipd_mm", value.coerceIn(48f, 74f)).apply()

    fun initLandmarker(): Boolean {
        if (faceLandmarker != null) return true
        return try {
            val baseOptions = BaseOptions.builder()
                .setModelAssetPath("face_landmarker.task")
                .build()
            val options = FaceLandmarker.FaceLandmarkerOptions.builder()
                .setBaseOptions(baseOptions)
                .setRunningMode(RunningMode.IMAGE)
                .setNumFaces(2)
                .setOutputFaceBlendshapes(true)
                .setMinFaceDetectionConfidence(0.45f)
                .setMinFacePresenceConfidence(0.45f)
                .setMinTrackingConfidence(0.45f)
                .build()
            faceLandmarker = FaceLandmarker.createFromOptions(context, options)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun analyzeFrame(
        bitmap: Bitmap,
        focalFactorPx: Float,
        timestampMs: Long,
        rotationDegrees: Int = 0
    ): OpticalTelemetryFrame? {
        val detector = faceLandmarker ?: run {
            if (!initLandmarker()) return null
            faceLandmarker!!
        }

        val mpImage = BitmapImageBuilder(bitmap).build()
        val imageProcessingOptions = ImageProcessingOptions.builder()
            .setRotationDegrees(rotationDegrees)
            .build()

        val result: FaceLandmarkerResult = try {
            detector.detect(mpImage, imageProcessingOptions)
        } catch (_: Exception) {
            return null
        }

        val landmarksList = result.faceLandmarks()
        if (landmarksList.isNullOrEmpty()) return null

        // Если в кадре 2 лица (ребёнок + родитель), выбираем ближайшее к экрану (наибольший межзрачковый базис)
        var bestIdx = 0
        var maxSpanPx = 0f
        val w = bitmap.width.toFloat()
        val h = bitmap.height.toFloat()

        for (i in landmarksList.indices) {
            val lm = landmarksList[i]
            if (lm.size > 473) {
                val dx = (lm[468].x() - lm[473].x()) * w
                val dy = (lm[468].y() - lm[473].y()) * h
                val span = hypot(dx, dy)
                if (span > maxSpanPx) {
                    maxSpanPx = span
                    bestIdx = i
                }
            }
        }

        val lm = landmarksList[bestIdx]
        if (lm.size <= 473) return null
        // Центры радужек (MediaPipe Iris: 468 левый, 473 правый)
        val lx = lm[468].x() * w
        val ly = lm[468].y() * h
        val rx = lm[473].x() * w
        val ry = lm[473].y() * h
        val irisDistPx = hypot(rx - lx, ry - ly).coerceAtLeast(1f)

        // Костный базис наружных уголков глаз (33 и 263) — страховка при бликах на очках
        val outerLx = lm[33].x() * w
        val outerLy = lm[33].y() * h
        val outerRx = lm[263].x() * w
        val outerRy = lm[263].y() * h
        val outerCanthalPx = hypot(outerRx - outerLx, outerRy - outerLy).coerceAtLeast(1f)

        // Проверка на сильные блики очков (аномальное расхождение зрачков относительно костного базиса)
        val ratio = irisDistPx / outerCanthalPx
        val glareDetected = ratio !in 0.56f..0.78f

        // Углы поворота головы (3D коррекция перспективы)
        val nose = lm[1]
        val leftCheek = lm[234]
        val rightCheek = lm[454]
        val forehead = lm[10]
        val chin = lm[152]

        // Радиальная компенсация искажений широкоугольной фронтальной камеры по краям экрана
        val normOffsetX = (nose.x() - 0.5f) * 2f
        val normOffsetY = (nose.y() - 0.5f) * 2f
        val r2 = (normOffsetX * normOffsetX + normOffsetY * normOffsetY).coerceIn(0f, 1.5f)
        val radialScale = 1.0f + 0.165f * r2

        val yawNorm = ((nose.x() - (leftCheek.x() + rightCheek.x()) * 0.5f) /
                (abs(rightCheek.x() - leftCheek.x()).coerceAtLeast(0.01f)))
        val yawRad = (yawNorm * 1.15f * radialScale).coerceIn(-1.1f, 1.1f)
        val rawYawDeg = Math.toDegrees(yawRad.toDouble()).toFloat()

        val pitchNorm = ((nose.y() - (forehead.y() + chin.y()) * 0.5f) /
                (abs(chin.y() - forehead.y()).coerceAtLeast(0.01f)))
        val rawPitchDeg = Math.toDegrees((pitchNorm * 1.1f * radialScale).toDouble()).toFloat()
        val rawRollDeg = Math.toDegrees(atan2((ry - ly).toDouble(), (rx - lx).toDouble())).toFloat()

        // Сглаживание углов OneEuroFilter + инверсия для фронтальной камеры (устранение зеркальности)
        val timestampNs = timestampMs * 1_000_000L
        val smoothYawDeg = yawFilter.filter(-rawYawDeg, timestampNs)
        val smoothPitchDeg = pitchFilter.filter(rawPitchDeg, timestampNs)
        val smoothRollDeg = rollFilter.filter(-rawRollDeg, timestampNs)

        val cosCorrection = cos(Math.toRadians(smoothYawDeg.toDouble()).toFloat()).coerceIn(0.45f, 1.0f)

        // Расчёт дистанции в сантиметрах с компенсацией широкоугольной дисторсии на краях
        val effectiveBasisPx = if (glareDetected) outerCanthalPx * 0.66f else irisDistPx
        val rawDistCm = ((userIpdMm * 0.1f * focalFactorPx * cosCorrection * (1.0f + 0.06f * r2)) / effectiveBasisPx)
            .coerceIn(10f, 120f)

        // Предиктивный фильтр Калмана со сбросом скорости при долгой потере лица
        val elapsedMs = timestampMs - lastUpdateMs
        if (lastUpdateMs == 0L || elapsedMs > 250L) {
            kalmanDistCm = rawDistCm
            kalmanVelocityCmPerSec = 0f
        } else {
            val dt = (elapsedMs.coerceIn(16L, 250L)) / 1000f
            val predicted = kalmanDistCm + kalmanVelocityCmPerSec * dt
            val residual = rawDistCm - predicted
            kalmanDistCm = predicted + 0.42f * residual
            kalmanVelocityCmPerSec = 0.75f * kalmanVelocityCmPerSec + 0.25f * (residual / dt)
        }
        lastUpdateMs = timestampMs

        // Вычисление EAR (Eye Aspect Ratio) для моргания и прищура
        val leftEar = computeEar(lm[33], lm[160], lm[158], lm[133], lm[153], lm[144])
        val rightEar = computeEar(lm[362], lm[385], lm[387], lm[263], lm[373], lm[380])

        // Сэмплинг зелёного канала на лбу (точка 151) для бесконтактного rPPG пульса
        val fhX = (lm[151].x() * w).toInt().coerceIn(2, bitmap.width - 3)
        val fhY = (lm[151].y() * h).toInt().coerceIn(2, bitmap.height - 3)
        var greenSum = 0f
        for (dx in -1..1) {
            for (dy in -1..1) {
                val px = bitmap.getPixel(fhX + dx, fhY + dy)
                greenSum += ((px shr 8) and 0xFF)
            }
        }
        val foreheadGreen = greenSum / 9f

        return OpticalTelemetryFrame(
            distanceCm = kalmanDistCm,
            confidence = if (glareDetected) 0.78f else 0.96f,
            interpupillaryMm = userIpdMm,
            pitchDeg = smoothPitchDeg,
            yawDeg = smoothYawDeg,
            rollDeg = smoothRollDeg,
            leftEyeEar = leftEar,
            rightEyeEar = rightEar,
            leftEyeCenterNorm = Pair(lm[468].x(), lm[468].y()),
            rightEyeCenterNorm = Pair(lm[473].x(), lm[473].y()),
            foreheadLumaGreen = foreheadGreen,
            facesCount = landmarksList.size,
            isGlassesGlareDetected = glareDetected,
            timestampMs = timestampMs
        )
    }

    fun predictDistanceInMs(horizonMs: Long = 450L): Float {
        val futureSec = horizonMs / 1000f
        return (kalmanDistCm + kalmanVelocityCmPerSec * futureSec).coerceIn(10f, 120f)
    }

       fun calibrateAt30Cm(currentMeasuredCm: Float) {
        if (currentMeasuredCm in 15f..65f) {
            val scale = 30.0f / currentMeasuredCm
            // Плавная коррекция с шагом 0.65 и жёсткими анатомическими границами (55..67 мм)
            val targetIpd = (userIpdMm * scale).coerceIn(55.0f, 67.0f)
            userIpdMm = (userIpdMm * 0.35f + targetIpd * 0.65f).coerceIn(55.0f, 67.0f)
            kalmanDistCm = 30.0f
            kalmanVelocityCmPerSec = 0f
            yawFilter.reset()
            pitchFilter.reset()
            rollFilter.reset()
        }
    }

    private fun computeEar(
        p1: com.google.mediapipe.tasks.components.containers.NormalizedLandmark,
        p2: com.google.mediapipe.tasks.components.containers.NormalizedLandmark,
        p3: com.google.mediapipe.tasks.components.containers.NormalizedLandmark,
        p4: com.google.mediapipe.tasks.components.containers.NormalizedLandmark,
        p5: com.google.mediapipe.tasks.components.containers.NormalizedLandmark,
        p6: com.google.mediapipe.tasks.components.containers.NormalizedLandmark
    ): Float {
        val v1 = hypot(p2.x() - p6.x(), p2.y() - p6.y())
        val v2 = hypot(p3.x() - p5.x(), p3.y() - p5.y())
        val h = hypot(p1.x() - p4.x(), p1.y() - p4.y()).coerceAtLeast(0.0001f)
        return (v1 + v2) / (2.0f * h)
    }

    fun close() {
        try {
            faceLandmarker?.close()
        } catch (_: Exception) {
        }
        faceLandmarker = null
    }
}
