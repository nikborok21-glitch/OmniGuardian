package com.example.eyedistance

import android.content.*
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.WindowManager

enum class OemVendorFamily {
    XIAOMI_HYPEROS,
    TRANSSION_HIOS_XOS,
    BBK_COLOROS_REALME,
    HONOR_HUAWEI_MAGIC,
    SAMSUNG_ONEUI,
    GENERIC_ANDROID
}

object ChinaOemSurvivalMaster {

    fun detectVendorFamily(): OemVendorFamily {
        val brand = (Build.BRAND + " " + Build.MANUFACTURER).lowercase()
        return when {
            brand.contains("xiaomi") || brand.contains("redmi") || brand.contains("poco") -> OemVendorFamily.XIAOMI_HYPEROS
            brand.contains("tecno") || brand.contains("infinix") || brand.contains("itel") -> OemVendorFamily.TRANSSION_HIOS_XOS
            brand.contains("realme") || brand.contains("oppo") || brand.contains("oneplus") -> OemVendorFamily.BBK_COLOROS_REALME
            brand.contains("honor") || brand.contains("huawei") -> OemVendorFamily.HONOR_HUAWEI_MAGIC
            brand.contains("samsung") -> OemVendorFamily.SAMSUNG_ONEUI
            else -> OemVendorFamily.GENERIC_ANDROID
        }
    }

    fun getVendorGuidanceTitle(): String = when (detectVendorFamily()) {
        OemVendorFamily.XIAOMI_HYPEROS -> "Xiaomi / Redmi / POCO (HyperOS)"
        OemVendorFamily.TRANSSION_HIOS_XOS -> "Tecno / Infinix (HiOS / XOS)"
        OemVendorFamily.BBK_COLOROS_REALME -> "Realme / OPPO / OnePlus (ColorOS)"
        OemVendorFamily.HONOR_HUAWEI_MAGIC -> "Honor / Huawei (MagicOS / EMUI)"
        OemVendorFamily.SAMSUNG_ONEUI -> "Samsung Galaxy (One UI)"
        OemVendorFamily.GENERIC_ANDROID -> "Стандартный Android"
    }

    fun getVendorGuidanceInstructions(): String = when (detectVendorFamily()) {
        OemVendorFamily.XIAOMI_HYPEROS ->
            "Включите «Автозапуск» и в разделе «Разрешения» выберите «Камера -> Всегда разрешать»."
        OemVendorFamily.TRANSSION_HIOS_XOS ->
            "В Phone Master / Автозапуске разрешите Omni-Guardian запуск в фоне."
        OemVendorFamily.BBK_COLOROS_REALME ->
            "Откройте «Управление батареей» и включите «Разрешить фоновую активность» и «Автозапуск»."
        OemVendorFamily.HONOR_HUAWEI_MAGIC ->
            "В «Запуске приложений» переключите тумблер в «Вручную» (Автозапуск + Работа в фоне)."
        OemVendorFamily.SAMSUNG_ONEUI ->
            "Добавьте Omni-Guardian в «Батарея -> Никогда не переводить в спящий режим»."
        OemVendorFamily.GENERIC_ANDROID ->
            "Отключите оптимизацию расхода батареи для Omni-Guardian."
    }

    fun openBestAutoStartIntent(context: Context): Boolean {
        val candidates = listOf(
            Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")),
            Intent("miui.intent.action.APP_PERM_EDITOR").putExtra("extra_pkgname", context.packageName),
            Intent().setComponent(ComponentName("com.transsion.phonemaster", "com.cyin.himgr.autostart.AutoStartManagementActivity")),
            Intent().setComponent(ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity")),
            Intent().setComponent(ComponentName("com.oplus.safecenter", "com.oplus.safecenter.startupapp.StartupAppListActivity")),
            Intent().setComponent(ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity")),
            Intent().setComponent(ComponentName("com.hihonor.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity")),
            Intent().setComponent(ComponentName("com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity"))
        )
        for (intent in candidates) {
            try {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (context.packageManager.resolveActivity(intent, 0) != null) {
                    context.startActivity(intent)
                    return true
                }
            } catch (_: Throwable) {
            }
        }
        return try {
            val fallback = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(fallback)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun buildGameSpaceResistantOverlayParams(width: Int, height: Int): WindowManager.LayoutParams {
        return WindowManager.LayoutParams(
            width,
            height,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED,
            android.graphics.PixelFormat.TRANSLUCENT
        )
    }
}

class FrameEntropySentinel {
    private var zeroVarianceStreak = 0

    fun isCameraBlackedOutByOem(sampleLumaBytes: ByteArray): Boolean {
        if (sampleLumaBytes.isEmpty()) return true
        val first = sampleLumaBytes[0].toInt() and 0xFF
        var diffSum = 0
        val step = maxOf(1, sampleLumaBytes.size / 16)
        var i = 0
        while (i < sampleLumaBytes.size) {
            val v = sampleLumaBytes[i].toInt() and 0xFF
            diffSum += kotlin.math.abs(v - first)
            i += step
        }
        if (diffSum < 12) {
            zeroVarianceStreak++
        } else {
            zeroVarianceStreak = 0
        }
        return zeroVarianceStreak >= 3
    }
}

class EventDrivenStrobeController {
    private var lastMotionTimestampMs = System.currentTimeMillis()

    fun onAccelerometerDelta(deltaMag: Float) {
        if (deltaMag > 0.45f) {
            lastMotionTimestampMs = System.currentTimeMillis()
        }
    }

    fun getRecommendedCaptureIntervalMs(isSafeDistance: Boolean): Long {
        val idleMs = System.currentTimeMillis() - lastMotionTimestampMs
        return when {
            !isSafeDistance -> 120L
            idleMs < 3000L -> 450L
            else -> 2200L
        }
    }
}

class UserPresentWakeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_USER_PRESENT || intent.action == Intent.ACTION_SCREEN_ON) {
            val serviceIntent = Intent(context, BioShieldService::class.java).apply {
                action = "ACTION_WAKE_FROM_UNLOCK"
            }
            try {
                context.startForegroundService(serviceIntent)
            } catch (_: Throwable) {
            }
        }
    }
}
