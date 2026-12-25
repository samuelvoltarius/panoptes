package at.greenchili.panoptes.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import android.view.View

/**
 * 0.1.43.52 „Fahrt 3D“ ohne 3D: ruhiger Grund, links die Route in Fahrtrichtung, rechts die Route mit Norden oben. Gezeichnet wird
 * nur die echte Linie der Panoptes-Navigation und der eigene Standort, keine Straßen. Zeichnet nur bei neuen Werten.
 */
class FahrtSkizze(ctx: Context, private val ui: Ui) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pfad = Path()
    private var nah = FloatArray(0)
    private var weit = FloatArray(0)
    private var kurs: Double? = null
    private var da = false
    private var stand = ""
    var fahren = true
        set(v) { if (v != field) { field = v; invalidate() } }

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    fun setze(linie: DoubleArray, lat: Double, lng: Double, k: Double?) {
        val neu = "${linie.size}|${Math.round(lat * 1e5)}|${Math.round(lng * 1e5)}|${k?.let { Math.round(it / 2) }}"
        if (neu == stand) return
        stand = neu; da = true; kurs = k
        nah = Fahrt3d.umkreis(linie, lat, lng, 600.0); weit = Fahrt3d.umkreis(linie, lat, lng, 4_000.0)
        invalidate()
    }

    fun leer() { if (da || stand.isEmpty()) { da = false; stand = "-"; invalidate() } }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0 || h <= 0) return
        p.style = Paint.Style.FILL
        p.shader = LinearGradient(0f, 0f, 0f, h, ui.p.seiteVon, ui.p.seiteBis, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, p); p.shader = null
        if (!fahren) {
            // Parken: weicher Bodenschatten unter dem Auto
            p.shader = android.graphics.RadialGradient(0f, 0f, w * 0.27f, Farbe.alpha(if (ui.p.hell) 0xFF0A2238.toInt() else ui.p.aqua, 46), 0, Shader.TileMode.CLAMP)
            c.save(); c.translate(w * 0.39f, h * 0.58f); c.scale(1f, 0.16f); c.drawCircle(0f, 0f, w * 0.27f, p); c.restore(); p.shader = null
            return
        }
        val dock = ui.dpf(FahrtAnsicht.DOCK.toFloat())
        val sx = w * 0.18f; val sy = h * 0.70f
        linie(c, nah, RectF(0f, h * 0.34f, w * FahrtAnsicht.STREIFEN, h - dock), sx, sy, h / 520f, -(kurs ?: 0.0), 20f)
        val kx = w * 0.70f; val ky = h * 0.72f
        linie(c, weit, RectF(w * 0.40f, h * 0.58f, w, h - dock), kx, ky, h * 0.30f / 4_000f * 2.2f, 0.0, 7f)
        if (da) { pfeil(c, sx, sy, 15f, 0.0); pfeil(c, kx, ky, 9f, kurs ?: return) }
    }

    /** Liniezug aus Metern (Ost, Nord), gedreht um [grad]; NaN = Lücke. */
    private fun linie(c: Canvas, m: FloatArray, feld: RectF, x0: Float, y0: Float, pxJeM: Float, grad: Double, breite: Float) {
        if (m.isEmpty() || !da) return
        val s = Math.sin(Math.toRadians(grad)); val k = Math.cos(Math.toRadians(grad))
        pfad.rewind(); var auf = true
        for (i in 0 until m.size / 2) {
            val x = m[2 * i]; val y = m[2 * i + 1]
            if (x.isNaN()) { auf = true; continue }
            // [grad] im Uhrzeigersinn, y zeigt nach Norden
            val px = x0 + ((x * k + y * s) * pxJeM).toFloat(); val py = y0 - ((y * k - x * s) * pxJeM).toFloat()
            if (auf) { pfad.moveTo(px, py); auf = false } else pfad.lineTo(px, py)
        }
        // Zu den Texten hin weich auslaufen statt hart abzuschneiden (nur bei neuen Werten gezeichnet, darum darf es eine Ebene sein)
        c.saveLayer(feld, null)
        p.style = Paint.Style.STROKE; p.strokeJoin = Paint.Join.ROUND; p.strokeCap = Paint.Cap.ROUND
        p.strokeWidth = ui.dpf(breite); p.color = ui.p.lime; c.drawPath(pfad, p)
        p.style = Paint.Style.FILL; p.xfermode = WEG
        val f = feld
        rand(c, f, f.left, f.top, f.left, f.top + ui.dpf(48f)); rand(c, f, f.right, f.top, f.right - ui.dpf(64f), f.top)
        rand(c, f, f.left, f.bottom - ui.dpf(30f), f.left, f.bottom - ui.dpf(76f))
        p.xfermode = null; p.shader = null
        c.restore(); p.style = Paint.Style.FILL
    }

    /** Löscht die Ebene am Rand: bei (x0,y0) ganz, bis (x1,y1) auslaufend. */
    private fun rand(c: Canvas, f: RectF, x0: Float, y0: Float, x1: Float, y1: Float) {
        p.color = Color.BLACK; p.shader = LinearGradient(x0, y0, x1, y1, Color.BLACK, 0, Shader.TileMode.CLAMP); c.drawRect(f, p)
    }

    private companion object { val WEG = PorterDuffXfermode(PorterDuff.Mode.DST_OUT) }

    private fun pfeil(c: Canvas, x: Float, y: Float, dp: Float, grad: Double) {
        val r = ui.dpf(dp)
        c.save(); c.translate(x, y); c.rotate(grad.toFloat())
        p.color = Farbe.alpha(ui.p.aqua, 60); c.drawCircle(0f, 0f, r * 1.9f, p)
        pfad.rewind(); pfad.moveTo(0f, -r * 1.25f); pfad.lineTo(r, r); pfad.lineTo(0f, r * 0.5f); pfad.lineTo(-r, r); pfad.close()
        p.color = ui.p.onSurface; c.drawPath(pfad, p)
        c.restore()
    }
}

/** Schlanker Akkubalken: Füllung in Ladefarbe, unter 15 % Warnfarbe; ohne Wert nur die leere Spur. */
class AkkuBalken(ctx: Context, private val ui: Ui) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private var pct: Double? = null
    private var laedt = false

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    fun setze(v: Double?, l: Boolean) { val n = v?.takeIf { it in 0.0..100.0 }; if (n != pct || l != laedt) { pct = n; laedt = l; invalidate() } }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        p.color = Farbe.alpha(ui.p.onSurface, 34); c.drawRoundRect(0f, 0f, w, h, h / 2, h / 2, p)
        val v = pct ?: return
        p.color = if (v < 15 && !laedt) ui.p.warning else ui.p.lime
        c.drawRoundRect(0f, 0f, maxOf(h, w * (v / 100).toFloat()), h, h / 2, h / 2, p)
    }
}
