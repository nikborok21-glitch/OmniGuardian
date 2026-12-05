package com.example.eyedistance

import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Сшитый двухслойный менеджер экранных оверлеев V21:
 * 1. Терапевтический слой (прозрачный для касаний: мягкий анти-ШИМ и фовеальная поддержка)
 * 2. Защитный барьерный слой (ClimateAdaptiveWowFogView + живой Люми V21 + отсрочка 2 мин)
 */
class DualLayerOverlayManager(private val context: Context) {

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var attached = false

    private val barrierContainer = FrameLayout(context)
    val climateFogView = ClimateAdaptiveWowFogView(context)
    val floatingLumiView = LumiQuantumV21LivingView(context).apply { isOverlayContext = true }
    private val promptRow = LinearLayout(context)
    private val promptLabel = TextView(context)
    private val snoozeBtn = Button(context)

    var onSnooze2MinClicked: (() -> Unit)? = null

    init {
        barrierContainer.addView(climateFogView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))

        val lumiSize = (116 * context.resources.displayMetrics.density).toInt()
        val lumiLp = FrameLayout.LayoutParams(lumiSize, lumiSize).apply {
            gravity = Gravity.TOP or Gravity.END
            topMargin = (52 * context.resources.displayMetrics.density).toInt()
            marginEnd = (12 * context.resources.displayMetrics.density).toInt()
        }
        barrierContainer.addView(floatingLumiView, lumiLp)

        promptRow.orientation = LinearLayout.HORIZONTAL
        promptRow.gravity = Gravity.CENTER
        promptRow.setPadding(24, 16, 24, 16)
        promptLabel.setTextColor(0xFFFFFFFF.toInt())
        promptLabel.textSize = 14f
        promptLabel.text = "Отодвиньте экран на 35 см"

        snoozeBtn.text = "Отложить 2 мин"
        snoozeBtn.textSize = 12f
        snoozeBtn.setOnClickListener { onSnooze2MinClicked?.invoke() }

        promptRow.addView(promptLabel)
        promptRow.addView(snoozeBtn)

        val promptLp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            bottomMargin = (44 * context.resources.displayMetrics.density).toInt()
        }
        promptRow.visibility = android.view.View.GONE
        barrierContainer.addView(promptRow, promptLp)
    }

    fun attachOverlays() {
        if (attached) return
        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
} else {
    @Suppress("DEPRECATION")
    WindowManager.LayoutParams.TYPE_PHONE
}
val params = WindowManager.LayoutParams(
    WindowManager.LayoutParams.MATCH_PARENT,
    WindowManager.LayoutParams.MATCH_PARENT,
    overlayType,
    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
    PixelFormat.TRANSLUCENT
).apply {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
    }
}

       val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
} else {
    @Suppress("DEPRECATION")
    WindowManager.LayoutParams.TYPE_PHONE
}
val params = WindowManager.LayoutParams(
    WindowManager.LayoutParams.MATCH_PARENT,
    WindowManager.LayoutParams.MATCH_PARENT,
    overlayType,
    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
    PixelFormat.TRANSLUCENT
).apply {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
    }
}

        try {
            windowManager.addView(barrierContainer, params)
            attached = true
        } catch (_: Exception) {
        }
    }

    fun detachOverlays() {
        if (!attached) return
        try {
            windowManager.removeView(barrierContainer)
        } catch (_: Exception) {
        }
        attached = false
    }

    fun updateUnifiedOptics(
        distanceCm: Float,
        barrierStrength: Float,
        biome: ClimateBiome,
        outdoorTempC: Float,
        isChildMode: Boolean,
        isNightAmber: Boolean
    ) {
        climateFogView.activeBiome = biome
        climateFogView.isChildMode = isChildMode
        climateFogView.isNightAmberMode = isNightAmber
        climateFogView.barrierStrength = barrierStrength

        floatingLumiView.currentDistanceCm = distanceCm
        floatingLumiView.outdoorTempCelsius = outdoorTempC
        floatingLumiView.personaMode = when {
            isNightAmber -> LumiPersonaPersonaMode.NIGHT_SLEEP_AMBER
            isChildMode -> LumiPersonaPersonaMode.CHILD_KID
            else -> LumiPersonaPersonaMode.ADULT_ZEN_ARTIFACT
        }
        floatingLumiView.updateOverlayVisibility()

        val activeBarrier = barrierStrength > 0.12f
        promptRow.visibility = if (activeBarrier) android.view.View.VISIBLE else android.view.View.GONE
        promptLabel.text = "Дистанция ${distanceCm.toInt()} см — отодвиньте на 35 см  "

        if (attached) {
            val lp = barrierContainer.layoutParams as? WindowManager.LayoutParams ?: return
            val newFlags = if (activeBarrier) {
                lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            } else {
                lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            }
            if (newFlags != lp.flags) {
                lp.flags = newFlags
                try { windowManager.updateViewLayout(barrierContainer, lp) } catch (_: Exception) {}
            }
        }
    }
}
