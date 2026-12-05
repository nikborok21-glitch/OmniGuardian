package com.example.eyedistance

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.util.Base64
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.*

data class ClinicalPrescription(
    val doctorId: String,
    val patientAge: Int,
    val targetDistanceCm: Float,
    val peripheralDefocusStrength: Float,
    val breakIntervalMinutes: Int,
    val notes: String
)

object DoctorVaultEngine {
    private const val PREFS = "omni_clinical_vault"

    fun encodePrescriptionUri(rx: ClinicalPrescription): String {
        val json = JSONObject().apply {
            put("doc", rx.doctorId)
            put("age", rx.patientAge)
            put("dist", rx.targetDistanceCm.toDouble())
            put("defocus", rx.peripheralDefocusStrength.toDouble())
            put("break", rx.breakIntervalMinutes)
            put("notes", rx.notes)
        }
        val b64 = Base64.encodeToString(json.toString().toByteArray(Charsets.UTF_8), Base64.URL_SAFE or Base64.NO_WRAP)
        return "ogrx://rx?payload=$b64"
    }

    fun parsePrescriptionUri(uriString: String): ClinicalPrescription? {
        return try {
            val uri = Uri.parse(uriString)
            if (uri.scheme != "ogrx") return null
            val payload = uri.getQueryParameter("payload") ?: return null
            val raw = String(Base64.decode(payload, Base64.URL_SAFE), Charsets.UTF_8)
            val json = JSONObject(raw)
            ClinicalPrescription(
                doctorId = json.optString("doc", "UNKNOWN"),
                patientAge = json.optInt("age", 10),
                targetDistanceCm = json.optDouble("dist", 35.0).toFloat(),
                peripheralDefocusStrength = json.optDouble("defocus", 0.35).toFloat(),
                breakIntervalMinutes = json.optInt("break", 20),
                notes = json.optString("notes", "")
            )
        } catch (_: Exception) {
            null
        }
    }

    fun savePrescription(context: Context, rx: ClinicalPrescription) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("active_rx_uri", encodePrescriptionUri(rx))
            .apply()
    }

    fun loadPrescription(context: Context): ClinicalPrescription {
        val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("active_rx_uri", null)
        return saved?.let { parsePrescriptionUri(it) } ?: ClinicalPrescription(
            doctorId = "DEFAULT_PROTO",
            patientAge = 10,
            targetDistanceCm = 35f,
            peripheralDefocusStrength = 0.30f,
            breakIntervalMinutes = 20,
            notes = "Стандартный профилактический профиль"
        )
    }

    fun recordDailyTelemetry(context: Context, avgDistCm: Float, blinkRatePerMin: Float, outdoorMin: Int, warningsCount: Int) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val dayKey = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val entry = "$dayKey|${"%.1f".format(Locale.US, avgDistCm)}|${"%.1f".format(Locale.US, blinkRatePerMin)}|$outdoorMin|$warningsCount"
        val list = prefs.getString("holter_ring_30d", "")?.split(";")?.filter { it.isNotBlank() }?.toMutableList() ?: mutableListOf()
        list.removeAll { it.startsWith(dayKey) }
        list.add(entry)
        while (list.size > 30) list.removeAt(0)
        prefs.edit().putString("holter_ring_30d", list.joinToString(";")).apply()
    }

    fun generateHolterPdfA4(context: Context, purkinje: PurkinjeClinicalSummary? = null): File {
        val doc = PdfDocument()
        val pageInfo = PdfDocument.PageInfo.Builder(595, 842, 1).create()
        val page = doc.startPage(pageInfo)
        val c: Canvas = page.canvas

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#0F172A"); textSize = 18f; isFakeBoldText = true }
        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#334155"); textSize = 11f }
        val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#0284C7"); textSize = 12f; isFakeBoldText = true }

        c.drawText("OMNI-GUARDIAN V21 — ОФТАЛЬМОЛОГИЧЕСКИЙ ХОЛТЕР (30 ДНЕЙ)", 40f, 52f, titlePaint)
        c.drawText("Дата формирования: ${SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date())}", 40f, 74f, bodyPaint)

        val rx = loadPrescription(context)
        c.drawText("Активный протокол: Порог ${rx.targetDistanceCm.toInt()} см | Дефокус ${(rx.peripheralDefocusStrength * 100).toInt()}% | Перерыв ${rx.breakIntervalMinutes} мин", 40f, 102f, accentPaint)

        var y = 132f
        if (purkinje != null) {
            c.drawText("Скрининг роговичных бликов Пуркинье: IPD = ${"%.1f".format(purkinje.estimatedIpdMm)} мм | Асимметрия Гиршберга = ${"%.2f".format(purkinje.hirschbergAsymmetryDeg)}° (${purkinje.confidence})", 40f, y, bodyPaint)
            y += 24f
        }

        c.drawText("Дата         | Ср. дистанция | Морганий/мин | Улица (мин) | Сближений", 40f, y, accentPaint)
        y += 18f
        val rows = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("holter_ring_30d", "")?.split(";")?.filter { it.isNotBlank() }.orEmpty()
        if (rows.isEmpty()) {
            c.drawText("Накопление 30-дневного профиля в процессе...", 40f, y, bodyPaint)
        } else {
            for (r in rows.takeLast(24)) {
                val p = r.split("|")
                if (p.size >= 5) {
                    c.drawText("${p[0]}   |   ${p[1]} см      |     ${p[2]}      |     ${p[3]} мин   |     ${p[4]}", 40f, y, bodyPaint)
                    y += 16f
                }
            }
        }

        doc.finishPage(page)
        val outDir = File(context.cacheDir, "holter").apply { mkdirs() }
        val outFile = File(outDir, "OmniGuardian_Holter_A4.pdf")
        FileOutputStream(outFile).use { doc.writeTo(it) }
        doc.close()
        return outFile
    }
}
data class PurkinjeClinicalSummary(
    val leftEyeIpMm: Float = 31.5f,
    val rightEyeIpMm: Float = 31.5f,
    val totalIpdMm: Float = 63.0f,
    val viewingDistanceCm: Float = 40.0f,
    val corneaRadiusMm: Float = 7.8f,
    val confidenceScore: Float = 0.95f
)
