package com.example.eyedistance.v5

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Rect
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.util.SizeF
import android.view.WindowInsets
import androidx.camera.core.ImageProxy
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

data class DeviceOpticalGeometry(
    val screenWidthMm: Float,
    val screenHeightMm: Float,
    val cameraOffsetFromTopLeftMm: Pair<Float, Float>,
    val targetMarkerOffsetFromTopLeftMm: Pair<Float, Float>
)

data class CompensatedGlintCluster(
    val visualAxisGlintPx: Pair<Float, Float>,
    val triangleBaseSpanPx: Float?,
    val triangleHeightSpanPx: Float?,
    val motionResidualError: Float,
    val snr: Float
)

data class V5FrameTelemetry(
    val leftCluster: CompensatedGlintCluster,
    val rightCluster: CompensatedGlintCluster,
    val nasionPx: Pair<Float, Float>,
    val leftIrisDiameterPx: Float,
    val rightIrisDiameterPx: Float,
    val headYawDeg: Float,
    val headPitchDeg: Float,
    val headRollDeg: Float,
    val frameWidthPx: Int,
    val frameHeightPx: Int,
    val arCoreDeltaMm: Float? = null,
    val arCoreParallaxPx: Float? = null
)

data class V5ClinicalIpdResult(
    val binocularFarPdMm: Float,
    val leftMonoFarPdMm: Float,
    val rightMonoFarPdMm: Float,
    val binocularNearPdMm: Float,
    val workingDistanceCm: Float,
    val estimatedCorneaRadiusMm: Float,
    val uncertaintyPlusMinusMm: Float,
    val readinessProgress: Float,
    val diagnostics: String
)

data class CameraCalibrationParams(
    val fx: Float,
    val cx: Float,
    val cy: Float,
    val k1: Float
)
package com.example.eyedistance.v5

object OpticalConstants {
    const val PRIOR_CORNEA_RADIUS_MM = 7.80f
    const val EYE_ROTATION_CENTER_MM = 13.50f
    const val VERTEX_DISTANCE_MM = 12.00f
    const val PRIOR_HVID_MM = 11.75f
    const val SCREEN_BASE_RATIO = 0.90f

    const val MAX_ALLOWED_YAW_DEG = 10.0f
    const val MAX_ALLOWED_PITCH_DEG = 12.0f
    const val MIN_VALID_DISTANCE_MM = 200.0f
    const val MAX_VALID_DISTANCE_MM = 800.0f
    const val TARGET_QUALITY_WEIGHT = 18.0f
}

object CameraIntrinsicsResolver {

    fun resolve(context: Context, cameraId: String, frameWidth: Int, frameHeight: Int): CameraCalibrationParams {
        return try {
            val mgr = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val chars = mgr.getCameraCharacteristics(cameraId)

            var k1 = -0.05f
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                chars.get(CameraCharacteristics.LENS_DISTORTION)?.let {
                    if (it.isNotEmpty()) k1 = it[0]
                }
            }

            val intr = chars.get(CameraCharacteristics.LENS_INTRINSIC_CALIBRATION)
            val active = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)

            if (intr != null && intr.size >= 4 && active != null && active.width() > 0) {
                val sx = frameWidth.toFloat() / active.width()
                val sy = frameHeight.toFloat() / active.height()
                CameraCalibrationParams(
                    fx = intr[0] * sx,
                    cx = intr[2] * sx,
                    cy = intr[3] * sy,
                    k1 = k1
                )
            } else {
                val fl = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
                val sensor: SizeF? = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
                val fx = if (fl != null && sensor != null && sensor.width > 0f) {
                    (fl / sensor.width) * frameWidth
                } else {
                    frameWidth * 0.85f
                }
                CameraCalibrationParams(fx, frameWidth / 2f, frameHeight / 2f, k1)
            }
        } catch (e: Exception) {
            CameraCalibrationParams(frameWidth * 0.85f, frameWidth / 2f, frameHeight / 2f, -0.05f)
        }
    }
}

object GeometryTransformMath {

    fun undistortPoint(pt: Pair<Float, Float>, c: CameraCalibrationParams): Pair<Float, Float> {
        if (abs(c.k1) < 1e-6f) return pt
        val x = (pt.first - c.cx) / c.fx
        val y = (pt.second - c.cy) / c.fx
        val r2 = x * x + y * y
        val factor = 1f + c.k1 * r2
        return Pair(c.cx + (x / factor) * c.fx, c.cy + (y / factor) * c.fx)
    }

    fun projectToHeadHorizontalAxis(
        point: Pair<Float, Float>,
        originNasion: Pair<Float, Float>,
        headRollDeg: Float
    ): Float {
        val rollRad = Math.toRadians(-headRollDeg.toDouble())
        val cosR = cos(rollRad).toFloat()
        val sinR = sin(rollRad).toFloat()
        return (point.first - originNasion.first) * cosR - (point.second - originNasion.second) * sinR
    }
}

object DisplayGeometryDetector {

    fun detect(activity: Activity): DeviceOpticalGeometry {
        val metrics = activity.resources.displayMetrics
        val xdpi = if (metrics.xdpi > 10f) metrics.xdpi else metrics.densityDpi.toFloat()
        val ydpi = if (metrics.ydpi > 10f) metrics.ydpi else metrics.densityDpi.toFloat()

        val screenWidthMm = (metrics.widthPixels / xdpi) * 25.4f
        val screenHeightMm = (metrics.heightPixels / ydpi) * 25.4f

        var camXMm = screenWidthMm / 2.0f
        var camYMm = 3.0f

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val insets: WindowInsets? = activity.window?.decorView?.rootWindowInsets
            val cutout = insets?.displayCutout
            val topRect = cutout?.boundingRects?.firstOrNull()
            if (topRect != null && !topRect.isEmpty) {
                camXMm = (topRect.centerX() / xdpi) * 25.4f
                camYMm = (topRect.centerY() / ydpi) * 25.4f
            }
        }

        val targetMarkerMm = Pair(camXMm, camYMm + 5.0f)

        return DeviceOpticalGeometry(
            screenWidthMm = screenWidthMm,
            screenHeightMm = screenHeightMm,
            cameraOffsetFromTopLeftMm = Pair(camXMm, camYMm),
            targetMarkerOffsetFromTopLeftMm = targetMarkerMm
        )
    }
}

object SubpixelMotionAligner {

    data class ShiftResult(val dx: Float, val dy: Float, val residual: Float)

    fun estimateShift(off: ByteBuffer, on: ByteBuffer, stride: Int, roi: Rect): ShiftResult {
        var bestDx = 0
        var bestDy = 0
        var minSad = Long.MAX_VALUE
        var bestCount = 1

        for (dy in -4..4) {
            for (dx in -4..4) {
                var sad = 0L
                var count = 0
                for (y in roi.top until roi.bottom step 2) {
                    val isCenterY = y in (roi.centerY() - roi.height() / 4)..(roi.centerY() + roi.height() / 4)
                    for (x in roi.left until roi.right step 2) {
                        val isCenterX = x in (roi.centerX() - roi.width() / 4)..(roi.centerX() + roi.width() / 4)
                        if (isCenterX && isCenterY) continue

                        val v1 = on.get(y * stride + x).toInt() and 0xFF
                        val v2 = off.get((y + dy) * stride + (x + dx)).toInt() and 0xFF
                        sad += abs(v1 - v2)
                        count++
                    }
                }
                if (count > 0 && sad < minSad) {
                    minSad = sad
                    bestDx = dx
                    bestDy = dy
                    bestCount = count
                }
            }
        }
        val avgResidual = if (minSad == Long.MAX_VALUE) 99f else minSad.toFloat() / max(1, bestCount)
        return ShiftResult(bestDx.toFloat(), bestDy.toFloat(), avgResidual)
    }

    fun sampleBilinear(buf: ByteBuffer, stride: Int, w: Int, h: Int, x: Float, y: Float): Float {
        val x0 = x.toInt().coerceIn(0, w - 2)
        val y0 = y.toInt().coerceIn(0, h - 2)
        val fx = x - x0
        val fy = y - y0

        val p00 = (buf.get(y0 * stride + x0).toInt() and 0xFF)
        val p10 = (buf.get(y0 * stride + x0 + 1).toInt() and 0xFF)
        val p01 = (buf.get((y0 + 1) * stride + x0).toInt() and 0xFF)
        val p11 = (buf.get((y0 + 1) * stride + x0 + 1).toInt() and 0xFF)

        return (p00 * (1 - fx) * (1 - fy) + p10 * fx * (1 - fy) + p01 * (1 - fx) * fy + p11 * fx * fy)
    }
}
package com.example.eyedistance.v5

import kotlin.math.hypot

object PurkinjePeakLocator {

    fun findTopPeaks(map: FloatArray, w: Int, h: Int, threshold: Float, maxPeaks: Int): List<Pair<Int, Int>> {
        val candidates = mutableListOf<Triple<Int, Int, Float>>()
        for (y in 2 until h - 2) {
            for (x in 2 until w - 2) {
                val v = map[y * w + x]
                if (v < threshold) continue
                var isLocalMax = true
                for (dy in -2..2) {
                    for (dx in -2..2) {
                        if (dx == 0 && dy == 0) continue
                        if (map[(y + dy) * w + (x + dx)] > v) {
                            isLocalMax = false
                            break
                        }
                    }
                    if (!isLocalMax) break
                }
                if (isLocalMax) candidates.add(Triple(x, y, v))
            }
        }
        val selected = mutableListOf<Pair<Int, Int>>()
        for (c in candidates.sortedByDescending { it.third }) {
            if (selected.none { hypot((it.first - c.first).toFloat(), (it.second - c.second).toFloat()) < 3.5f }) {
                selected.add(Pair(c.first, c.second))
                if (selected.size == maxPeaks) break
            }
        }
        return selected
    }

    fun computeCubicCentroid(
        map: FloatArray,
        w: Int,
        h: Int,
        cx: Int,
        cy: Int,
        offX: Int,
        offY: Int
    ): Pair<Float, Float> {
        var sumW = 0.0
        var sumX = 0.0
        var sumY = 0.0
        for (dy in -2..2) {
            for (dx in -2..2) {
                val px = cx + dx
                val py = cy + dy
                if (px in 0 until w && py in 0 until h) {
                    val v = map[py * w + px].toDouble()
                    val weight = v * v * v
                    sumW += weight
                    sumX += (px + offX) * weight
                    sumY += (py + offY) * weight
                }
            }
        }
        return if (sumW > 0.0) {
            Pair((sumX / sumW).toFloat(), (sumY / sumW).toFloat())
        } else {
            Pair((cx + offX).toFloat(), (cy + offY).toFloat())
        }
    }
}
package com.example.eyedistance.v5

import android.graphics.Rect
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

object DifferentialPurkinjeDetector {

    fun extractCluster(
        lumaOff: ByteBuffer,
        lumaOn: ByteBuffer,
        width: Int,
        height: Int,
        stride: Int,
        eyeRoi: Rect
    ): CompensatedGlintCluster? {
        val margin = 6
        val roi = Rect(
            max(margin, eyeRoi.left),
            max(margin, eyeRoi.top),
            min(width - margin - 1, eyeRoi.right),
            min(height - margin - 1, eyeRoi.bottom)
        )
        if (roi.width() < 16 || roi.height() < 12) return null

        val shift = SubpixelMotionAligner.estimateShift(lumaOff, lumaOn, stride, roi)
        if (shift.residual > 18.0f) return null

        val w = roi.width()
        val h = roi.height()
        val diffMap = FloatArray(w * h)
        var maxSignal = 0f
        var noiseSum = 0f

        for (y in 0 until h) {
            val srcYOn = roi.top + y
            val srcYOff = srcYOn + shift.dy
            for (x in 0 until w) {
                val srcXOn = roi.left + x
                val srcXOff = srcXOn + shift.dx

                val valOn = (lumaOn.get(srcYOn * stride + srcXOn).toInt() and 0xFF).toFloat()
                val valOff = SubpixelMotionAligner.sampleBilinear(lumaOff, stride, width, height, srcXOff, srcYOff)

                val diff = max(0f, valOn - valOff)
                diffMap[y * w + x] = diff
                if (diff > maxSignal) maxSignal = diff
                noiseSum += diff
            }
        }

        val meanNoise = noiseSum / (w * h)
        val snr = if (meanNoise > 0.4f) maxSignal / meanNoise else maxSignal
        if (maxSignal < 22f || snr < 5.0f) return null

        val peaks = PurkinjePeakLocator.findTopPeaks(diffMap, w, h, maxSignal * 0.52f, maxPeaks = 3)
        if (peaks.isEmpty()) return null

        val glints = peaks.map { p ->
            PurkinjePeakLocator.computeCubicCentroid(diffMap, w, h, p.first, p.second, roi.left, roi.top)
        }

        return when (glints.size) {
            3 -> {
                val sortedByY = glints.sortedBy { it.second }
                val topGlint = sortedByY[0]
                val bottomPair = sortedByY.drop(1).sortedBy { it.first }
                val bottomLeft = bottomPair[0]
                val bottomRight = bottomPair[1]

                val baseSpan = hypot(bottomRight.first - bottomLeft.first, bottomRight.second - bottomLeft.second)
                val midBottomY = (bottomLeft.second + bottomRight.second) / 2f
                val heightSpan = abs(midBottomY - topGlint.second)

                CompensatedGlintCluster(topGlint, baseSpan, heightSpan, shift.residual, snr)
            }
            2 -> {
                val sortedByX = glints.sortedBy { it.first }
                val span = hypot(sortedByX[1].first - sortedByX[0].first, sortedByX[1].second - sortedByX[0].second)
                val center = Pair(
                    (sortedByX[0].first + sortedByX[1].first) / 2f,
                    (sortedByX[0].second + sortedByX[1].second) / 2f
                )
                CompensatedGlintCluster(center, span, null, shift.residual, snr)
            }
            else -> CompensatedGlintCluster(glints[0], null, null, shift.residual, snr)
        }
    }
}
package com.example.eyedistance.v5

import kotlin.math.max

class WeightedKalmanFilter(
    private val processNoiseQ: Float,
    private val measurementNoiseR: Float
) {
    private var stateX = 0f
    private var covarianceP = 1f
    private var isInitialized = false

    fun currentOrDefault(defaultVal: Float): Float = if (isInitialized) stateX else defaultVal

    fun update(measurementZ: Float, measurementWeight: Float): Float {
        if (!isInitialized) {
            stateX = measurementZ
            isInitialized = true
            return stateX
        }
        covarianceP += processNoiseQ
        val effectiveR = measurementNoiseR / max(0.1f, measurementWeight)
        val kalmanGain = covarianceP / (covarianceP + effectiveR)
        stateX += kalmanGain * (measurementZ - stateX)
        covarianceP *= (1f - kalmanGain)
        return stateX
    }
}
package com.example.eyedistance.v5

import android.app.Activity
import android.content.Context
import android.graphics.Rect
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sqrt

class OpticCorePupillometerV5(
    private val context: Context,
    private val cameraId: String,
    private val geometry: DeviceOpticalGeometry,
    private val spectacleDiopters: Float = 0.0f
) {
    private var estLeftFarPd = WeightedKalmanFilter(0.005f, 0.08f)
    private var estRightFarPd = WeightedKalmanFilter(0.005f, 0.08f)
    private var estDistanceMm = WeightedKalmanFilter(0.25f, 2.0f)
    private var estCorneaRadius = WeightedKalmanFilter(0.001f, 0.15f)

    private var accumulatedQualityWeight = 0f
    private var validFrames = 0
    private val usedTechTags = mutableSetOf<String>()

    fun reset() {
        estLeftFarPd = WeightedKalmanFilter(0.005f, 0.08f)
        estRightFarPd = WeightedKalmanFilter(0.005f, 0.08f)
        estDistanceMm = WeightedKalmanFilter(0.25f, 2.0f)
        estCorneaRadius = WeightedKalmanFilter(0.001f, 0.15f)
        accumulatedQualityWeight = 0f
        validFrames = 0
        usedTechTags.clear()
    }

    fun process(telemetry: V5FrameTelemetry): V5ClinicalIpdResult? {
        if (abs(telemetry.headYawDeg) > OpticalConstants.MAX_ALLOWED_YAW_DEG ||
            abs(telemetry.headPitchDeg) > OpticalConstants.MAX_ALLOWED_PITCH_DEG
        ) return null

        val cam = CameraIntrinsicsResolver.resolve(context, cameraId, telemetry.frameWidthPx, telemetry.frameHeightPx)

        val leftGlint = GeometryTransformMath.undistortPoint(telemetry.leftCluster.visualAxisGlintPx, cam)
        val rightGlint = GeometryTransformMath.undistortPoint(telemetry.rightCluster.visualAxisGlintPx, cam)
        val nasion = GeometryTransformMath.undistortPoint(telemetry.nasionPx, cam)

        val cosYaw = max(0.90f, cos(Math.toRadians(abs(telemetry.headYawDeg).toDouble())).toFloat())
        val leftMonoPx = abs(GeometryTransformMath.projectToHeadHorizontalAxis(leftGlint, nasion, telemetry.headRollDeg)) / cosYaw
        val rightMonoPx = abs(GeometryTransformMath.projectToHeadHorizontalAxis(rightGlint, nasion, telemetry.headRollDeg)) / cosYaw

        if (leftMonoPx + rightMonoPx < 35f) return null

        var currentR = estCorneaRadius.currentOrDefault(OpticalConstants.PRIOR_CORNEA_RADIUS_MM)
        val screenBaseMm = geometry.screenWidthMm * OpticalConstants.SCREEN_BASE_RATIO
        val glintBases = listOfNotNull(
            telemetry.leftCluster.triangleBaseSpanPx,
            telemetry.rightCluster.triangleBaseSpanPx
        ).filter { it > 3.0f }

        if (telemetry.arCoreDeltaMm != null && telemetry.arCoreParallaxPx != null &&
            telemetry.arCoreDeltaMm > 12f && telemetry.arCoreParallaxPx > 4f && glintBases.isNotEmpty()
        ) {
            val zVio = (cam.fx * telemetry.arCoreDeltaMm) / telemetry.arCoreParallaxPx
            val avgBasePx = glintBases.average().toFloat() / cosYaw
            val measuredR = (2.0f * avgBasePx * zVio * zVio) / (cam.fx * screenBaseMm)
            if (measuredR in 7.0f..8.7f) {
                currentR = estCorneaRadius.update(measuredR, 1.0f)
                usedTechTags.add("SELF_CALIBRATED_CORNEA_R")
            }
        }

        val zEstimates = mutableListOf<Pair<Float, Float>>()

        if (glintBases.isNotEmpty() && screenBaseMm > 20f) {
            val avgBasePx = glintBases.average().toFloat() / cosYaw
            val zFromBase = sqrt((cam.fx * screenBaseMm * currentR) / (2.0f * avgBasePx))
            if (zFromBase in OpticalConstants.MIN_VALID_DISTANCE_MM..OpticalConstants.MAX_VALID_DISTANCE_MM) {
                val avgSnr = (telemetry.leftCluster.snr + telemetry.rightCluster.snr) / 2f
                val motionPenalty = 1.0f / (1.0f + (telemetry.leftCluster.motionResidualError + telemetry.rightCluster.motionResidualError) * 0.1f)
                val w = ((avgSnr / 15f) * motionPenalty).coerceIn(0.5f, 1.5f)
                zEstimates.add(zFromBase to w)
                usedTechTags.add("MOTION_COMP_PURKINJE_TRIANGLE")
            }
        }

        if (telemetry.arCoreDeltaMm != null && telemetry.arCoreParallaxPx != null &&
            telemetry.arCoreDeltaMm > 12f && telemetry.arCoreParallaxPx > 4f
        ) {
            val zVio = (cam.fx * telemetry.arCoreDeltaMm) / telemetry.arCoreParallaxPx
            if (zVio in OpticalConstants.MIN_VALID_DISTANCE_MM..OpticalConstants.MAX_VALID_DISTANCE_MM) {
                zEstimates.add(zVio to 1.2f)
                usedTechTags.add("VIO_STEREO_FUSION")
            }
        }

        if (zEstimates.isEmpty()) {
            val avgIris = ((telemetry.leftIrisDiameterPx + telemetry.rightIrisDiameterPx) / 2f) / cosYaw
            if (avgIris > 15f) {
                zEstimates.add(((cam.fx * OpticalConstants.PRIOR_HVID_MM) / avgIris) to 0.35f)
                usedTechTags.add("HVID_PRIOR_FALLBACK")
            }
        }

        if (zEstimates.isEmpty()) return null

        val sumW = zEstimates.sumOf { it.second.toDouble() }.toFloat()
        val fusedZ = zEstimates.sumOf { (it.first * it.second).toDouble() }.toFloat() / sumW

        var leftNearMm = (leftMonoPx * fusedZ) / cam.fx
        var rightNearMm = (rightMonoPx * fusedZ) / cam.fx

        val deltaCamTargetXMm = geometry.targetMarkerOffsetFromTopLeftMm.first - geometry.cameraOffsetFromTopLeftMm.first
        if (abs(deltaCamTargetXMm) > 0.5f) {
            val parallaxShiftMm = (currentR / (2.0f * fusedZ)) * deltaCamTargetXMm
            leftNearMm += parallaxShiftMm
            rightNearMm -= parallaxShiftMm
            usedTechTags.add("3D_CAMERA_OFFSET_RAYTRACE")
        }

        if (abs(spectacleDiopters) > 0.01f) {
            val lensMag = 1.0f / (1.0f - (OpticalConstants.VERTEX_DISTANCE_MM / 1000f) * spectacleDiopters)
            leftNearMm /= lensMag
            rightNearMm /= lensMag
            usedTechTags.add("SPECTACLE_REFRACTION_COMP")
        }

        val convRatio = 1.0f + (OpticalConstants.EYE_ROTATION_CENTER_MM / fusedZ)
        val poseStability = (1.0f - (abs(telemetry.headYawDeg) + abs(telemetry.headPitchDeg)) / 40f).coerceIn(0.4f, 1.0f)
        val frameWeight = sumW * poseStability

        val smoothLeftFar = estLeftFarPd.update(leftNearMm * convRatio, frameWeight)
        val smoothRightFar = estRightFarPd.update(rightNearMm * convRatio, frameWeight)
        val smoothZ = estDistanceMm.update(fusedZ, frameWeight)

        validFrames++
        accumulatedQualityWeight += frameWeight

        val binocularFar = smoothLeftFar + smoothRightFar
        val binocularNear = binocularFar / (1.0f + (OpticalConstants.EYE_ROTATION_CENTER_MM / smoothZ))

        val isHardwareCalibrated = usedTechTags.contains("MOTION_COMP_PURKINJE_TRIANGLE") ||
                usedTechTags.contains("VIO_STEREO_FUSION")
        val baseNoise = if (isHardwareCalibrated) 0.28f else 1.85f
        val convergenceFactor = (1.0f / sqrt(max(1f, accumulatedQualityWeight))).coerceIn(0.45f, 1.0f)
        val uncertaintyMm = baseNoise * convergenceFactor + (abs(telemetry.headYawDeg) * 0.025f)
        val readiness = (accumulatedQualityWeight / OpticalConstants.TARGET_QUALITY_WEIGHT).coerceIn(0.0f, 1.0f)

        return V5ClinicalIpdResult(
            binocularFarPdMm = round1(binocularFar),
            leftMonoFarPdMm = round1(smoothLeftFar),
            rightMonoFarPdMm = round1(smoothRightFar),
            binocularNearPdMm = round1(binocularNear),
            workingDistanceCm = round1(smoothZ / 10f),
            estimatedCorneaRadiusMm = round2(currentR),
            uncertaintyPlusMinusMm = round2(uncertaintyMm),
            readinessProgress = round2(readiness),
            diagnostics = usedTechTags.joinToString(" + ")
        )
    }

    private fun round1(v: Float) = (v * 10f).toInt() / 10f
    private fun round2(v: Float) = (v * 100f).toInt() / 100f
}

class PupillometerHardwareBridge(
    activity: Activity,
    cameraId: String,
    spectacleDiopters: Float = 0.0f
) {
    val deviceGeometry: DeviceOpticalGeometry = DisplayGeometryDetector.detect(activity)
    private val solver = OpticCorePupillometerV5(activity, cameraId, deviceGeometry, spectacleDiopters)

    private var cachedOffLuma: ByteBuffer? = null
    private var cachedWidth: Int = 0
    private var cachedHeight: Int = 0
    private var cachedStride: Int = 0

    fun resetSession() {
        cachedOffLuma = null
        solver.reset()
    }

    fun submitDarkFrame(yPlaneBuffer: ByteBuffer, width: Int, height: Int, rowStride: Int) {
        val capacity = yPlaneBuffer.remaining()
        if (cachedOffLuma == null || cachedOffLuma!!.capacity() < capacity) {
            cachedOffLuma = ByteBuffer.allocateDirect(capacity)
        }
        cachedOffLuma!!.clear()
        cachedOffLuma!!.put(yPlaneBuffer.duplicate())
        cachedOffLuma!!.flip()

        cachedWidth = width
        cachedHeight = height
        cachedStride = rowStride
    }

    fun submitFlashFrameAndMeasure(
        yPlaneOnBuffer: ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int,
        leftEyeRoi: Rect,
        rightEyeRoi: Rect,
        nasionPx: Pair<Float, Float>,
        leftIrisPx: Float,
        rightIrisPx: Float,
        headYawDeg: Float,
        headPitchDeg: Float,
        headRollDeg: Float,
        arCoreDeltaMm: Float? = null,
        arCoreParallaxPx: Float? = null
    ): V5ClinicalIpdResult? {
        val offBuf = cachedOffLuma ?: return null
        if (width != cachedWidth || height != cachedHeight || rowStride != cachedStride) return null

        val leftCluster = DifferentialPurkinjeDetector.extractCluster(
            lumaOff = offBuf.duplicate(),
            lumaOn = yPlaneOnBuffer.duplicate(),
            width = width,
            height = height,
            stride = rowStride,
            eyeRoi = leftEyeRoi
        ) ?: return null

val rightCluster = DifferentialPurkinjeDetector.extractCluster(
lumaOff = offBuf.duplicate(),
lumaOn = yPlaneOnBuffer.duplicate(),
width = width,
height = height,
stride = rowStride,
eyeRoi = rightEyeRoi
) ?: return null
val telemetry = V5FrameTelemetry(
leftCluster = leftCluster,
rightCluster = rightCluster,
nasionPx = nasionPx,
leftIrisDiameterPx = leftIrisPx,
rightIrisDiameterPx = rightIrisPx,
headYawDeg = headYawDeg,
headPitchDeg = headPitchDeg,
headRollDeg = headRollDeg,
frameWidthPx = width,
frameHeightPx = height,
arCoreDeltaMm = arCoreDeltaMm,
arCoreParallaxPx = arCoreParallaxPx
)
return solver.process(telemetry)
}
}
