package com.example.eyedistance

import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.DisplayCutout
import android.view.WindowInsets

object DynamicFrontCameraResolver {
    fun resolveActiveFrontCameraId(context: Context): String? {
        return try {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            var bestId: String? = null
            var maxPixels = -1L
            for (id in cm.cameraIdList) {
                val chars = cm.getCameraCharacteristics(id)
                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                if (facing == CameraCharacteristics.LENS_FACING_FRONT) {
                    val array = chars.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
                    val pixels = if (array != null) array.width.toLong() * array.height else 0L
                    if (pixels > maxPixels) {
                        maxPixels = pixels
                        bestId = id
                    }
                }
            }
            bestId
        } catch (_: Exception) {
            null
        }
    }
}

object VendorPwmHarmonyOptimizer {
    fun shouldReduceSoftwareDimming(): Boolean {
        val brand = Build.MANUFACTURER.uppercase()
        return brand.contains("HONOR") || brand.contains("HUAWEI")
    }

    fun computeEffectiveDimmingAlpha(rawAlpha: Float, lux: Float): Float {
        return if (shouldReduceSoftwareDimming() && lux > 10f) {
            (rawAlpha * 0.25f).coerceIn(0f, 0.12f)
        } else {
            rawAlpha.coerceIn(0f, 0.65f)
        }
    }
}

object SamsungDeepSleepAndKnoxHelper {
    fun isSamsung(): Boolean = Build.MANUFACTURER.uppercase().contains("SAMSUNG")

    fun openAppDetailsForRestrictedSettings(context: Context) {
        try {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (_: Exception) {}
    }
}

object FoldableAndTabletBoundsMapper {
    fun getCutoutUnionRect(insets: WindowInsets?): Rect {
        val union = Rect()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && insets != null) {
            val cutout: DisplayCutout? = insets.displayCutout
            cutout?.boundingRects?.forEach { rect ->
                if (union.isEmpty) union.set(rect) else union.union(rect)
            }
        }
        return union
    }
}
