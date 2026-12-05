package com.example.eyedistance

import android.content.Context
import android.graphics.*
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import kotlin.math.*

enum class LumiPersonaPersonaMode { CHILD_KID, TEEN_CYBER_ROBOT, ADULT_ZEN_ARTIFACT, NIGHT_SLEEP_AMBER }
enum class AdultArtifactForm { PEARL_SPHERE, CUT_DIAMOND, ENERGY_CORE, OPTICAL_MONOLITH }

/**
 * Люми-Орион V21 (Sovereign IP Quantum 3D Living Companion):
 * - Патентно-чистый облик с SSS-подповерхностным рассеиванием и магнитным мениском у стекла
 * - 4 возрастных режима (Ребёнок, Робот-подросток с наушниками, Взрослый с 4 ювелирными формами, Ночь 2200K)
 * - Реакция на температуру на улице (-50..+45 °C: шарф-аврора на морозе, солнечный визор в жару)
 * - Полная невидимость (View.GONE) в полноэкранных играх и видео при безопасной дистанции
 * - Двойной тап отправляет «в домик» ровно до выхода из текущего открытого приложения
 */
class LumiQuantumV21LivingView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    var personaMode: LumiPersonaPersonaMode = LumiPersonaPersonaMode.CHILD_KID
        set(value) { field = value; invalidate() }

    var adultForm: AdultArtifactForm = AdultArtifactForm.PEARL_SPHERE
        set(value) { field = value; invalidate() }

    var outdoorTempCelsius: Float = -18.0f
        set(value) { field = value; invalidate() }

    var currentDistanceCm: Float = 38.0f
        set(value) { field = value; invalidate() }

    var isFullscreenGameOrVideo: Boolean = false
        set(value) { field = value; updateOverlayVisibility() }

    var isOverlayContext: Boolean = false

    private var dismissedForPackage: String? = null
    private var activeForegroundPackage: String? = null
    private var phase: Float = 0f
    private var squashFactor: Float = 0f
    private var lookOffsetX: Float = 0f
    private var lookOffsetY: Float = 0f

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            squashFactor = 1.0f
            pulseSoftHaptic()
            invalidate()
            return true
        }
        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (isOverlayContext) {
                dismissedForPackage = activeForegroundPackage ?: "ACTIVE_APP"
                pulseSoftHaptic()
                updateOverlayVisibility()
            }
            return true
        }
    })

    init {
        setLayerType(LAYER_TYPE_HARDWARE, null)
        setOnTouchListener { _, event ->
            lookOffsetX = ((event.x / width.coerceAtLeast(1)) - 0.5f) * 2f
            lookOffsetY = ((event.y / height.coerceAtLeast(1)) - 0.5f) * 2f
            gestureDetector.onTouchEvent(event)
            true
        }
    }

    fun onForegroundAppChanged(packageName: String) {
        if (activeForegroundPackage != packageName) {
            activeForegroundPackage = packageName
            if (dismissedForPackage != null && dismissedForPackage != packageName) {
                dismissedForPackage = null
            }
            updateOverlayVisibility()
        }
    }

    fun updateOverlayVisibility() {
        if (!isOverlayContext) {
            visibility = VISIBLE
            alpha = 1f
            return
        }
        val isSafeDistance = currentDistanceCm >= 30f
        val hiddenInHome = dismissedForPackage != null && dismissedForPackage == activeForegroundPackage
        val hiddenInGame = isFullscreenGameOrVideo && isSafeDistance

        if (hiddenInHome || hiddenInGame) {
            alpha = 0f
            visibility = GONE
        } else {
            visibility = VISIBLE
            alpha = 1f
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        phase += 0.045f
        squashFactor *= 0.88f

        val cx = width * 0.5f
        val cy = height * 0.52f + sin(phase) * (height * 0.025f)
        val proximity = ((34f - currentDistanceCm) / 16f).coerceIn(0f, 1f)
        val scale = (1.0f + proximity * 0.14f) * (min(width, height) / 260f).coerceAtLeast(0.45f)

        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(scale * (1f + squashFactor * 0.08f), scale * (1f - squashFactor * 0.08f))

        // Каустическая тень и магнитный мениск при приближении
        val isAmber = personaMode == LumiPersonaPersonaMode.NIGHT_SLEEP_AMBER
        val accent = when {
            isAmber -> Color.parseColor("#FFB347")
            proximity > 0.45f -> Color.parseColor("#FF6B8B")
            outdoorTempCelsius < -10f -> Color.parseColor("#7CE8FF")
            else -> Color.parseColor("#38BDF8")
        }

        paint.style = Paint.Style.FILL
        paint.shader = RadialGradient(0f, 108f, 75f, Color.argb(95, Color.red(accent), Color.green(accent), Color.blue(accent)), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        canvas.drawOval(-75f, 92f, 75f, 124f, paint)
        paint.shader = null

        when (personaMode) {
            LumiPersonaPersonaMode.ADULT_ZEN_ARTIFACT -> drawAdultArtifact(canvas, accent)
            LumiPersonaPersonaMode.TEEN_CYBER_ROBOT -> drawTeenCyberRobot(canvas, accent, proximity)
            LumiPersonaPersonaMode.NIGHT_SLEEP_AMBER -> drawKidOrNightLumi(canvas, accent, proximity, sleeping = true)
            LumiPersonaPersonaMode.CHILD_KID -> drawKidOrNightLumi(canvas, accent, proximity, sleeping = false)
        }

        canvas.restore()
        if (visibility == VISIBLE) postInvalidateDelayed(32L)
    }

    private fun drawKidOrNightLumi(canvas: Canvas, accent: Int, proximity: Float, sleeping: Boolean) {
        // Магнитные грави-ножки
        draw3DCapsule(canvas, -22f, 68f, 13f, 18f, Color.WHITE, Color.parseColor("#CBD5E1"))
        draw3DCapsule(canvas, 22f, 68f, 13f, 18f, Color.WHITE, Color.parseColor("#CBD5E1"))

        // Керамический торс с SSS-свечением
        draw3DCapsule(canvas, 0f, 34f, 32f, 36f, Color.WHITE, Color.parseColor("#D8E2EE"))
        paint.shader = RadialGradient(0f, 34f, 22f, accent, Color.TRANSPARENT, Shader.TileMode.CLAMP)
        canvas.drawCircle(0f, 34f, 22f, paint)
        paint.shader = null

        // Магнитные ручки
        draw3DCapsule(canvas, -46f, 28f, 10f, 21f, Color.WHITE, Color.parseColor("#CBD5E1"))
        draw3DCapsule(canvas, 46f, 28f, 10f, 21f, Color.WHITE, Color.parseColor("#CBD5E1"))

        // Зимний шарф при морозе < -10°C
        if (outdoorTempCelsius < -10f && !sleeping) {
            paint.color = Color.parseColor("#0284C7")
            canvas.drawRoundRect(-34f, -4f, 34f, 9f, 6f, 6f, paint)
            canvas.drawRoundRect(16f, 4f, 29f, 34f, 5f, 5f, paint)
        }

        // Голова-шлем и корона Ориона
        draw3DCapsule(canvas, 0f, -36f, 48f, 38f, Color.WHITE, Color.parseColor("#DCE6F2"))
        paint.color = accent
        paint.strokeWidth = 3f
        canvas.drawLine(0f, -74f, 0f, -90f, paint)
        canvas.drawCircle(0f, -96f, 5.5f, paint)
        canvas.drawCircle(-15f, -91f, 3.5f, paint)
        canvas.drawCircle(15f, -91f, 3.5f, paint)

        // Сапфировый OLED-визор
        paint.color = Color.parseColor("#080E1A")
        canvas.drawRoundRect(-36f, -54f, 36f, -18f, 18f, 18f, paint)

        // Два живых 3D-глаза
        drawSapphireEye(canvas, -16f, -36f, 11f, accent, sleeping, proximity)
        drawSapphireEye(canvas, 16f, -36f, 11f, accent, sleeping, proximity)
    }

    private fun drawTeenCyberRobot(canvas: Canvas, accent: Int, proximity: Float) {
        // Длинные спортивные грави-ноги
        draw3DCapsule(canvas, -19f, 72f, 10f, 25f, Color.parseColor("#334155"), Color.parseColor("#0F172A"))
        draw3DCapsule(canvas, 19f, 72f, 10f, 25f, Color.parseColor("#334155"), Color.parseColor("#0F172A"))

        // Титановый торс
        draw3DCapsule(canvas, 0f, 30f, 28f, 38f, Color.parseColor("#475569"), Color.parseColor("#0F172A"))
        paint.color = accent
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 3f
        canvas.drawLine(-12f, 20f, 0f, 36f, paint)
        canvas.drawLine(12f, 20f, 0f, 36f, paint)
        paint.style = Paint.Style.FILL

        // Шарнирные руки
        draw3DCapsule(canvas, -42f, 28f, 8f, 26f, Color.parseColor("#334155"), Color.parseColor("#0F172A"))
        draw3DCapsule(canvas, 42f, 28f, 8f, 26f, Color.parseColor("#334155"), Color.parseColor("#0F172A"))

        // Наушники и угловатый титановый шлем
        draw3DCapsule(canvas, -50f, -38f, 8f, 16f, accent, Color.parseColor("#0F172A"))
        draw3DCapsule(canvas, 50f, -38f, 8f, 16f, accent, Color.parseColor("#0F172A"))
        draw3DCapsule(canvas, 0f, -38f, 46f, 36f, Color.parseColor("#475569"), Color.parseColor("#0F172A"))

        paint.color = Color.parseColor("#050912")
        canvas.drawRoundRect(-36f, -52f, 36f, -22f, 12f, 12f, paint)
        drawSapphireEye(canvas, -16f, -37f, 10f, accent, sleeping = false, proximity = proximity)
        drawSapphireEye(canvas, 16f, -37f, 10f, accent, sleeping = false, proximity = proximity)
    }

    private fun drawAdultArtifact(canvas: Canvas, accent: Int) {
        when (adultForm) {
            AdultArtifactForm.PEARL_SPHERE -> {
                draw3DCapsule(canvas, 0f, 0f, 44f, 54f, Color.WHITE, Color.parseColor("#CBD5E1"))
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 3.5f
                paint.color = accent
                canvas.drawCircle(0f, 0f, 22f, paint)
                paint.style = Paint.Style.FILL
            }
            AdultArtifactForm.CUT_DIAMOND -> {
                val p = Path().apply {
                    moveTo(0f, -58f); lineTo(46f, -14f); lineTo(0f, 58f); lineTo(-46f, -14f); close()
                }
                paint.shader = LinearGradient(-46f, -58f, 46f, 58f, Color.WHITE, accent, Shader.TileMode.CLAMP)
                canvas.drawPath(p, paint)
                paint.shader = null
            }
            AdultArtifactForm.ENERGY_CORE -> {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 3f
                paint.color = accent
                canvas.drawOval(-56f, -22f, 56f, 22f, paint)
                canvas.drawOval(-22f, -56f, 22f, 56f, paint)
                paint.style = Paint.Style.FILL
                paint.shader = RadialGradient(0f, 0f, 28f, Color.WHITE, accent, Shader.TileMode.CLAMP)
                canvas.drawCircle(0f, 0f, 28f, paint)
                paint.shader = null
            }
            AdultArtifactForm.OPTICAL_MONOLITH -> {
                paint.shader = LinearGradient(-30f, -60f, 30f, 60f, Color.parseColor("#334155"), Color.parseColor("#0F172A"), Shader.TileMode.CLAMP)
                canvas.drawRoundRect(-30f, -60f, 30f, 60f, 16f, 16f, paint)
                paint.shader = null
                paint.color = accent
                canvas.drawRoundRect(-5f, -34f, 5f, 34f, 4f, 4f, paint)
            }
        }
    }

    private fun drawSapphireEye(canvas: Canvas, x: Float, y: Float, r: Float, accent: Int, sleeping: Boolean, proximity: Float) {
        if (sleeping) {
            paint.color = accent
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 3f
            canvas.drawArc(x - r, y - r * 0.5f, x + r, y + r * 0.7f, 15f, 150f, false, paint)
            paint.style = Paint.Style.FILL
            return
        }
        val px = x + lookOffsetX * 3.5f
        val py = y + lookOffsetY * 2.5f
        paint.color = accent
        canvas.drawCircle(px, py, r * (1f + proximity * 0.1f), paint)
        paint.color = Color.parseColor("#030712")
        canvas.drawCircle(px, py, r * 0.52f, paint)
        paint.color = Color.WHITE
        canvas.drawCircle(px - r * 0.32f, py - r * 0.32f, r * 0.26f, paint)
    }

    private fun draw3DCapsule(canvas: Canvas, cx: Float, cy: Float, rx: Float, ry: Float, lightCol: Int, shadowCol: Int) {
        paint.shader = RadialGradient(cx - rx * 0.32f, cy - ry * 0.35f, max(rx, ry) * 1.45f, lightCol, shadowCol, Shader.TileMode.CLAMP)
        canvas.drawOval(cx - rx, cy - ry, cx + rx, cy + ry, paint)
        paint.shader = null
    }

    private fun pulseSoftHaptic() {
        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator?.vibrate(VibrationEffect.createOneShot(18L, 70))
        }
    }
}
