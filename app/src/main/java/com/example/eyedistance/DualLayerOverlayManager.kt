package com.example.eyedistance

import android.content.Context
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.util.function.Consumer

/**
 * Сшитый двухслойный менеджер экранных оверлеев V21 + GPU Blur Engine:
 * 1. Терапевтический слой (прозрачный для касаний: мягкий анти-ШИМ и фовеальная поддержка)
 * 2. Защитный барьерный слой (GPU FLAG_BLUR_BEHIND + ClimateAdaptiveWowFogView + живой Люми V21)
 */
class DualLayerOverlayManager(private val context: Context) {

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val omniConfig = DeviceCapabilityProfiler.buildConfig(context)
    private var attached = false
    private var isSystemBlurActive = true
    private var lastAppliedBlurRadius = -1

    private val barrierContainer = FrameLayout(context)
    val climateFogView = ClimateAdaptiveWowFogView(context)
    val floatingLumiView = LumiQuantumV21LivingView(context).apply { isOverlayContext = true }
    private val promptRow = LinearLayout(context)
    private val promptLabel = TextView(context)
    private val snoozeBtn = Button(context)

    var onSnooze2MinClicked: (() -> Unit)? = null

    private val blurStateListener: Consumer<Boolean>? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        Consumer { enabled ->
            isSystemBlurActive = enabled
            if (!enabled) {
                lastAppliedBlurRadius = 0
                safeApplyWindowChanges(activeBarrier = promptRow.visibility == View.VISIBLE, targetBlurRadius = 0)
            }
        }
    } else null

    init {
        val density = context.resources.displayMetrics.density

        barrierContainer.addView(
            climateFogView,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        )

        val lumiSize = (116 * density).toInt()
        val lumiLp = FrameLayout.LayoutParams(lumiSize, lumiSize).apply {
            gravity = Gravity.TOP or Gravity.END
            topMargin = (52 * density).toInt()
            marginEnd = (12 * density).toInt()
        }
        barrierContainer.addView(floatingLumiView, lumiLp)

        promptRow.orientation = LinearLayout.HORIZONTAL
        promptRow.gravity = Gravity.CENTER
        promptRow.setPadding((16 * density).toInt(), (10 * density).toInt(), (16 * density).toInt(), (10 * density).toInt())
        promptRow.background = GradientDrawable().apply {
            setColor(0xE60F172A.toInt())
            cornerRadius = 28f * density
            setStroke((1.5f * density).toInt(), 0x6638BDF8)
        }

        promptLabel.setTextColor(0xFFFFFFFF.toInt())
        promptLabel.textSize = 13.5f
        promptLabel.text = "Отодвиньте экран на 30 см"

        snoozeBtn.text = "Отложить 2 мин"
        snoozeBtn.textSize = 12f
        snoozeBtn.setOnClickListener { onSnooze2MinClicked?.invoke() }

        promptRow.addView(promptLabel)
        promptRow.addView(snoozeBtn)

        val promptLp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            bottomMargin = (44 * density).toInt()
        }
        promptRow.visibility = View.GONE
        barrierContainer.addView(promptRow, promptLp)

        // Слушатель системного состояния блюра (защита от перехода One UI в энергосбережение)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && blurStateListener != null) {
            barrierContainer.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    isSystemBlurActive = windowManager.isCrossWindowBlurEnabled
                    windowManager.addCrossWindowBlurEnabledListener(blurStateListener)
                }

                override fun onViewDetachedFromWindow(v: View) {
                    windowManager.removeCrossWindowBlurEnabledListener(blurStateListener)
                }
            })
        }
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
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                blurBehindRadius = 0
            }
        }

        try {
            windowManager.addView(barrierContainer, params)
            attached = true
            lastAppliedBlurRadius = 0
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
        lastAppliedBlurRadius = -1
    }

    fun updateUnifiedOptics(
        distanceCm: Float,
        barrierStrength: Float,
        biome: ClimateBiome,
        outdoorTempC: Float,
        isChildMode: Boolean,
        isNightAmber: Boolean,
        targetSafeCm: Float = 30f,
        headYawDeg: Float = 0f,
        headPitchDeg: Float = 0f,
        headRollDeg: Float = 0f,
        eyeCenterXNorm: Float = 0.5f,
        eyeCenterYNorm: Float = 0.5f
    ) {
        val activeBarrier = barrierStrength > 0.08f
        val density = context.resources.displayMetrics.density

        // Если системный GPU-блюр отключен (энергосбережение или бюджетный телефон),
        // усиливаем плотность тумана (фолбэк), чтобы экран оставался читаемым для защиты глаз
        val effectiveBarrierStrength = if (!isSystemBlurActive || omniConfig.blurRadius == 0) {
            (barrierStrength * 1.35f).coerceIn(0f, 1f)
        } else {
            barrierStrength
        }

        climateFogView.activeBiome = biome
        climateFogView.isChildMode = isChildMode
        climateFogView.isNightAmberMode = isNightAmber
        climateFogView.barrierStrength = effectiveBarrierStrength

        floatingLumiView.currentDistanceCm = distanceCm
        floatingLumiView.outdoorTempCelsius = outdoorTempC
        floatingLumiView.personaMode = when {
            isNightAmber -> LumiPersonaPersonaMode.NIGHT_SLEEP_AMBER
            isChildMode -> LumiPersonaPersonaMode.CHILD_KID
            else -> LumiPersonaPersonaMode.ADULT_ZEN_ARTIFACT
        }
        floatingLumiView.updateOverlayVisibility()

        // Живой 3D-параллакс и магнитное слежение Люми за взглядом
        val parallaxX = ((eyeCenterXNorm - 0.5f) * 56f * density).coerceIn(-34f * density, 34f * density)
        val parallaxY = ((eyeCenterYNorm - 0.5f) * 44f * density).coerceIn(-26f * density, 26f * density)
        // При срабатывании барьера Люми плавно выплывает ближе к центру экрана, привлекая внимание
        val alertShiftX = -barrierStrength * 64f * density
        val alertShiftY = barrierStrength * 48f * density

              val targetRot = (headRollDeg * 0.45f).coerceIn(-22f, 22f)
        val targetRotY = (headYawDeg * 0.55f).coerceIn(-28f, 28f)
        val targetRotX = (-headPitchDeg * 0.45f).coerceIn(-22f, 22f)

        floatingLumiView.animate()
            .translationX(parallaxX + alertShiftX)
            .translationY(parallaxY + alertShiftY)
            .rotation(targetRot)
            .rotationY(targetRotY)
            .rotationX(targetRotX)
            .setDuration(145L)
            .setInterpolator(android.view.animation.DecelerateInterpolator())
            .start()

        // Адаптивный отступ плашки в альбомном/портретном режиме + синхронизация с порогом слайдера
        val isLandscape = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        (promptRow.layoutParams as? FrameLayout.LayoutParams)?.bottomMargin =
            ((if (isLandscape) 14 else 44) * density).toInt()

        val showPrompt = activeBarrier && distanceCm < targetSafeCm
        promptRow.visibility = if (showPrompt) View.VISIBLE else View.GONE
        promptLabel.text = "Дистанция ${distanceCm.toInt()} см — отодвиньте на ${targetSafeCm.toInt()} см  "

        // Плавный расчет радиуса GPU-размытия (от 0 до 64px на S26 Ultra)
        val targetBlurRadius = if (activeBarrier && isSystemBlurActive && omniConfig.blurRadius > 0) {
            (omniConfig.blurRadius * barrierStrength).toInt().coerceIn(0, omniConfig.blurRadius)
        } else {
            0
        }

        safeApplyWindowChanges(activeBarrier, targetBlurRadius)
    }

    private fun safeApplyWindowChanges(activeBarrier: Boolean, targetBlurRadius: Int) {
        if (!attached || !barrierContainer.isAttachedToWindow) return
        val lp = barrierContainer.layoutParams as? WindowManager.LayoutParams ?: return

        var newFlags = if (activeBarrier) {
            lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        } else {
            lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }

        var blurChanged = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // Обновляем радиус блюра с шагом в 2px, чтобы не дергать SurfaceFlinger лишний раз
            val quantizedRadius = (targetBlurRadius / 2) * 2
            if (quantizedRadius > 0) {
                newFlags = newFlags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
            } else {
                newFlags = newFlags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND.inv()
            }

            if (quantizedRadius != lastAppliedBlurRadius) {
                lp.blurBehindRadius = quantizedRadius
                lastAppliedBlurRadius = quantizedRadius
                blurChanged = true
            }
        }

        if (newFlags != lp.flags || blurChanged) {
            lp.flags = newFlags
            try {
                windowManager.updateViewLayout(barrierContainer, lp)
            } catch (_: Exception) {
            }
        }
    }
}
