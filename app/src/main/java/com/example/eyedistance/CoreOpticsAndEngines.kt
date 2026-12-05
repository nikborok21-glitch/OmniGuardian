package com.example.eyedistance

import android.content.Context
import java.util.Calendar
import java.util.TimeZone

enum class ClimateBiome(val titleRu: String, val targetBlinkPerMin: Float, val accentHex: String) {
    ARCTIC_POLAR("Арктический щит", 17f, "#38BDF8"),
    CONTINENTAL_WINTER("Зимний континентальный", 16f, "#60A5FA"),
    TEMPERATE_FOREST("Умеренный лес", 14f, "#34D399"),
    ARID_DESERT("Солнечная пустыня", 18f, "#FBBF24"),
    TROPICAL_SUN("Тропический оазис", 13f, "#2DD4BF")
}

enum class AppUserMode { CHILD_SPACE_SHIELD, TEEN_CYBER_GUARD, ADULT_BIOSPHERE_PRO }

object GeoClimateThemeEngine {
    fun detectCurrentBiome(): ClimateBiome {
        val month = Calendar.getInstance().get(Calendar.MONTH) // 0..11
        val tz = TimeZone.getDefault().id
        val isColdSeason = month in listOf(10, 11, 0, 1, 2)
        return when {
            tz.contains("Omsk") || tz.contains("Novosibirsk") || tz.contains("Krasnoyarsk") || tz.contains("Yakutsk") ->
                if (isColdSeason) ClimateBiome.CONTINENTAL_WINTER else ClimateBiome.TEMPERATE_FOREST
            isColdSeason -> ClimateBiome.CONTINENTAL_WINTER
            month in 5..7 -> ClimateBiome.TEMPERATE_FOREST
            else -> ClimateBiome.TEMPERATE_FOREST
        }
    }

    fun estimateOfflineOutdoorTempC(): Int {
        val cal = Calendar.getInstance()
        val month = cal.get(Calendar.MONTH)
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        val baseMonth = when (month) {
            11, 0, 1 -> -19
            2, 10 -> -6
            3, 9 -> 7
            4, 8 -> 16
            else -> 24
        }
        val diurnal = if (hour in 12..17) 3 else if (hour in 0..6) -4 else 0
        return baseMonth + diurnal
    }
}

object UserModeManager {
    private const val PREFS = "omni_user_mode"

    fun getMode(context: Context): AppUserMode {
        val name = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("mode", AppUserMode.CHILD_SPACE_SHIELD.name)
        return try { AppUserMode.valueOf(name!!) } catch (_: Exception) { AppUserMode.CHILD_SPACE_SHIELD }
    }

    fun setMode(context: Context, mode: AppUserMode) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("mode", mode.name).apply()
    }

    fun isChildOrTeen(context: Context): Boolean = getMode(context) != AppUserMode.ADULT_BIOSPHERE_PRO
}

class Rule202020Tracker(private val intervalMinutes: Int = 20) {
    private var continuousScreenSec = 0f

    fun update(dtSec: Float, isScreenOn: Boolean, isLookingAway: Boolean): Boolean {
        if (!isScreenOn || isLookingAway) {
            continuousScreenSec = (continuousScreenSec - dtSec * 3f).coerceAtLeast(0f)
            return false
        }
        continuousScreenSec += dtSec
        return continuousScreenSec >= intervalMinutes * 60f
    }

    fun resetAfterBreak() {
        continuousScreenSec = 0f
    }

    fun progress01(): Float = (continuousScreenSec / (intervalMinutes * 60f)).coerceIn(0f, 1f)
}
