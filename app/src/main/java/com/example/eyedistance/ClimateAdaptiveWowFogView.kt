package com.example.eyedistance

import android.content.Context
import android.graphics.*
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Климатически-адаптивный интерактивный барьер V21 (OS-Native Glass Layer):
 * - Меняет физику, частицы и палитру под активный биом (Арктика, Континентальная зима, Лес, Пустыня, Тропики)
 * - Поддерживает протирание инея пальцем с тактильным откликом и сдувание через микрофон без чёрных артефактов
 * - Учитывает ночной янтарный фильтр 2200K
 */
class ClimateAdaptiveWowFogView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    var barrierStrength: Float = 0f
        set(value) { field = value.coerceIn(0f, 1f); invalidate() }

    var activeBiome: ClimateBiome = ClimateBiome.CONTINENTAL_WINTER
        set(value) { field = value; invalidate() }

    var isChildMode: Boolean = true
        set(value) { field = value; invalidate() }

    var isNightAmberMode: Boolean = false
        set(value) { field = value; invalidate() }

    private val wipePoints = ArrayList<PointF>(96)
    private var lastHapticMs = 0L
    private var phase = 0f

    private val fogPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val clearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    }

    fun blowSteamClearWave() {
        wipePoints.add(PointF(width * 0.5f, height * 0.5f))
        wipePoints.add(PointF(width * 0.42f, height * 0.46f))
        wipePoints.add(PointF(width * 0.58f, height * 0.54f))
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (barrierStrength < 0.08f) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                val safeMargin = 22f * resources.displayMetrics.density
                if (event.x in safeMargin..(width - safeMargin)) {
                    if (wipePoints.size >= 96) wipePoints.removeAt(0)
                    wipePoints.add(PointF(event.x, event.y))
                    triggerTextureTick()
                    invalidate()
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        if (barrierStrength <= 0.02f || width == 0 || height == 0) {
            wipePoints.clear()
            return
        }
        phase += 0.04f
        val alpha = (barrierStrength * 205).toInt().coerceIn(0, 220)

        val baseColor = when {
            isNightAmberMode -> Color.argb(alpha, 54, 30, 8)
            activeBiome == ClimateBiome.ARCTIC_POLAR -> Color.argb(alpha, 165, 224, 255)
            activeBiome == ClimateBiome.CONTINENTAL_WINTER -> Color.argb(alpha, 198, 232, 255)
            activeBiome == ClimateBiome.TEMPERATE_FOREST -> Color.argb(alpha, 175, 218, 195)
            activeBiome == ClimateBiome.ARID_DESERT -> Color.argb(alpha, 245, 208, 145)
            else -> Color.argb(alpha, 185, 235, 228)
        }

        // Изолированный offscreen-слой: PorterDuff.Mode.CLEAR стирает только туман, открывая GPU-блюр под ним
        val saveCount = canvas.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), null)

        val cx = width * 0.5f
        val cy = height * 0.48f
        val radius = hypot(cx, cy).coerceAtLeast(100f)
        fogPaint.shader = RadialGradient(
            cx, cy, radius,
            intArrayOf(
                Color.TRANSPARENT,
                Color.argb((alpha * 0.42f).toInt(), Color.red(baseColor), Color.green(baseColor), Color.blue(baseColor)),
                baseColor
            ),
            floatArrayOf(0.28f, 0.65f, 1.0f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fogPaint)
        fogPaint.shader = null

        // Протёртые пальцем или дыханием окошки в инее
        if (wipePoints.isNotEmpty()) {
            val wipeRadius = 56f * resources.displayMetrics.density
            for (pt in wipePoints) {
                canvas.drawCircle(pt.x, pt.y, wipeRadius, clearPaint)
            }
        }

        // Кристаллы инея по краям в зимних биомах
        if (isChildMode && (activeBiome == ClimateBiome.ARCTIC_POLAR || activeBiome == ClimateBiome.CONTINENTAL_WINTER)) {
            fogPaint.color = Color.argb((alpha * 0.85f).toInt(), 240, 249, 255)
            for (i in 0..14) {
                val fx = (width / 15f) * i + sin(phase + i) * 6f
                canvas.drawCircle(fx, 18f + (i % 3) * 14f, 5f + (i % 4) * 2.5f, fogPaint)
                canvas.drawCircle(fx, height - 24f - (i % 3) * 14f, 5f + (i % 4) * 2.5f, fogPaint)
            }
        }

        canvas.restoreToCount(saveCount)
    }

    private fun triggerTextureTick() {
        val now = System.currentTimeMillis()
        if (now - lastHapticMs < 65L) return
        lastHapticMs = now
        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            vibrator?.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
        }
    }
}
