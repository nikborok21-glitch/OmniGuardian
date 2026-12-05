package com.example.eyedistance

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.KeyGenerator

object SymbioticLockGuard {
    private const val KEY_ALIAS = "omni_guardian_parent_biometric_key"

    fun ensureParentKeyExists(): Boolean {
        return try {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (ks.containsAlias(KEY_ALIAS)) return true
            val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            val spec = KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setUserAuthenticationRequired(true)
                .setInvalidatedByBiometricEnrollment(true)
                .build()
            kg.init(spec)
            kg.generateKey()
            true
        } catch (_: Exception) {
            false
        }
    }
}

object UnderBlanketDarknessGuard {
    fun evaluateDarknessRisk(lux: Float, frameLumaY: Float): Float {
        // Кросс-валидация: защита от перекрытия датчика света пальцем в играх
        if (lux < 3.0f && frameLumaY > 95f) return 0f
        if (lux >= 12f) return 0f
        return ((12f - lux) / 12f).coerceIn(0f, 1f)
    }
}

object LongTerm30DayEnduranceGuard {
    private const val PREFS = "omni_blackbox_guard"

    fun logIncident(context: Context, code: String) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val prev = prefs.getString("events", "") ?: ""
        val next = (prev.split(";").filter { it.isNotBlank() } + "${System.currentTimeMillis()}:$code").takeLast(50)
        prefs.edit().putString("events", next.joinToString(";")).apply()
    }
}
