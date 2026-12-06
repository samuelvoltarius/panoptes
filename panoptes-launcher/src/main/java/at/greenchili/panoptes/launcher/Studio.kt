package at.greenchili.panoptes.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale

/**
 * 0.1.44 (P1 Lücken-Paket): Kachel „Studio“ für die gleichnamige Vorlage – das Auto als Dreiviertel-Rendering in der
 * hellen Studio-Szene (Motiv 15), die Reifendrücke direkt an den Rädern (Ankerpunkte aus `<id>_punkte.json`), darüber
 * vier ruhige Zustandszeichen (Türen, Kofferraum, Schloss, Fenster), links Gruß, Zustand und die Reichweite groß.
 *
 * Clean-Room: nur die Idee „Werte schweben am Auto“ aus öffentlichen Screenshots. Aufteilung, Schrift, Farben, Texte
 * und Code sind eigene Arbeit (eigene Renderings, eigene Szene, eigene Zeichen). Nur Anzeige: kein Befehl ans Auto.
 * Reine Regeln hier, im Unit-Test belegt; die Ansicht ist [StudioKachel].
 */
object Studio {
    /** Gruß nach Tageszeit (Stunde 0–23). */
    fun gruss(stunde: Int): Int = when (stunde) {
        in 5..10 -> R.string.p1_gruss_morgen
        in 11..16 -> R.string.p1_gruss_tag
        in 17..21 -> R.string.p1_gruss_abend
        else -> R.string.p1_gruss_nacht
    }

    /** Zustandszeile: Schloss (nur bekannt) und Gang (nur bekannt), z. B. „Versperrt · P“. Leer = nichts bekannt. */
    fun zustandTeile(locked: Boolean?, gear: String?, laedt: Boolean): List<Any> = buildList {
        if (laedt) add(R.string.p1_zustand_laedt)
        when (locked) { true -> add(R.string.p1_zustand_versperrt); false -> add(R.string.p1_zustand_offen); null -> {} }
        gear?.takeIf { it in listOf("P", "R", "N", "D", "S") }?.let { add(it) }
    }

    /** Anteil für den dünnen Reichweiten-Balken (Ladestand 0..1); null = kein Wert (Balken leer, nie geraten). */
    fun balken(socPct: Double?): Float? = socPct?.takeIf { it in 0.0..100.0 }?.let { (it / 100.0).toFloat() }

    /** Rad am Bild: Ankername, Kurzname, Druck in der Einheit, Kern-Warnung, sichtbare Seite. */
    data class Rad(val anker: String, val kurz: Int, val wert: String, val warn: Boolean, val sichtbar: Boolean, val x: Float, val y: Float)

    val RAEDER = listOf("rad_vl" to R.string.rad_vl, "rad_vr" to R.string.rad_vr, "rad_hl" to R.string.rad_hl, "rad_hr" to R.string.rad_hr)

    /**
     * Werte an den Rädern: nur Räder mit Ankerpunkt, Lage in Bild-Anteilen. Ohne Druck „—“ (das Rad bleibt beschriftet,
     * damit ein fehlender Wert sichtbar fehlt). Ohne Ankerpunkte (Foto, gezeichnete Form) leer: dann die Reihe unten.
     */
    fun raeder(r: LauncherReifen?, einheit: String, anker: Map<String, FahrzeugBild.Anker>?, l: Locale = Locale.getDefault()): List<Rad> {
        if (anker == null) return emptyList()
        val werte = listOf(r?.vl, r?.vr, r?.hl, r?.hr)
        return RAEDER.mapIndexedNotNull { i, (name, kurz) ->
            val a = anker[name] ?: return@mapIndexedNotNull null
            Rad(name, kurz, Buehne.druck(werte[i], einheit, l), r?.warn?.getOrNull(i) != null, a.sichtbar, a.x, a.y)
        }
    }

    enum class Zeichen { TUEREN, KOFFERRAUM, SCHLOSS, FENSTER }
    /** Zustand eines Zeichens: true = Aufmerksamkeit (offen), false = in Ordnung, null = unbekannt (leise). */
    fun zeichen(z: Zeichen, s: LauncherSummary?): Boolean? = when (z) {
        Zeichen.TUEREN -> s?.koerper?.tueren?.filterKeys { it in HauptPlaketten.TUEREN }?.takeIf { it.isNotEmpty() }?.values?.any { it }
        Zeichen.KOFFERRAUM -> s?.koerper?.tueren?.get("trunk")
        Zeichen.SCHLOSS -> s?.locked?.not()
        Zeichen.FENSTER -> s?.koerper?.fenster?.filterKeys { it in FahrzeugStart.SEITENFENSTER }?.takeIf { it.isNotEmpty() }
            ?.values?.any { FahrzeugStart.offen(it) }
    }
    fun symbol(z: Zeichen): Int = when (z) {
        Zeichen.TUEREN -> R.drawable.ic_pn_car; Zeichen.KOFFERRAUM -> R.drawable.ic_pn_kofferraum
        Zeichen.SCHLOSS -> R.drawable.ic_pn_lock; Zeichen.FENSTER -> R.drawable.ic_pn_fenster
    }

    /** Bildrahmen des Autos in der Kachel: rechts der Textspalte, so groß wie möglich (16:9-Rendering). */
    fun autoRahmen(w: Float, h: Float, links: Float): FloatArray {
        val r = FahrzeugStart.bildRahmen(w - links, h)
        return floatArrayOf(r[0] + links, r[1] + h * 0.04f, r[2], r[3])
    }
}

/** Ansicht der Studio-Kachel. */
class StudioKachel(
    ctx: Context, private val ui: Ui, reg: (() -> Unit) -> Unit, private val summary: () -> LauncherSummary?,
    private val einheit: () -> String
) : FrameLayout(ctx) {

    private val bild = StudioBild(ctx, ui)
    private val gruss: TextView = ui.text("", 20f, 600)
    private val zustand: TextView = ui.leise("", 14f)
    private val reichweite: TextView = ui.zahl(ZusatzKacheln.STRICH, 88f)
    private val km: TextView = ui.text("km", 26f, 400, ui.p.onSurfaceVariant)
    private val balken = Balken(ctx, ui)
    private val unter: TextView = ui.leise("", 14f)
    private val zeichen = LinearLayout(ctx).apply { gravity = Gravity.CENTER }

    init {
        addView(bild, LayoutParams(-1, -1))
        val links = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(24), ui.dp(16), 0, 0) }
        links.addView(gruss)
        links.addView(zustand, ui.lp(oben = 2))
        val zeile = LinearLayout(ctx).apply { gravity = Gravity.BOTTOM }
        zeile.addView(reichweite)
        zeile.addView(km, ui.lp(rechts = 0).apply { leftMargin = ui.dp(8); bottomMargin = ui.dp(14) })
        links.addView(zeile, ui.lp(oben = 10))
        links.addView(balken, ui.lp(ui.dp(200), ui.dp(4), oben = 2))
        links.addView(unter, ui.lp(oben = 8))
        addView(links, LayoutParams(-2, -2, Gravity.TOP or Gravity.START))
        // vier ruhige Zeichen über dem Dach (Mitte des Autobereichs)
        Studio.Zeichen.values().forEach { z ->
            zeichen.addView(ui.icon(Studio.symbol(z), ui.p.onSurfaceVariant, 22).apply { tag = z },
                ui.lp(ui.dp(22), ui.dp(22), rechts = 26))
        }
        addView(zeichen, LayoutParams(-1, -2, Gravity.TOP).apply { topMargin = ui.dp(24); leftMargin = ui.dp(260) })
        contentDescription = ctx.getString(R.string.p1_widget_studio)
        reg { aktualisieren() }
    }

    private fun aktualisieren() {
        val s = summary()
        val c = context
        gruss.text = c.getString(Studio.gruss(java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)))
        zustand.text = Studio.zustandTeile(s?.locked, s?.gear, s?.charging?.active == true)
            .joinToString(" · ") { if (it is Int) c.getString(it) else it.toString() }
        reichweite.text = Buehne.reichweite(s?.rangeKm)
        val anteil = Studio.balken(s?.socPct)
        balken.anteil = anteil
        unter.text = anteil?.let { Math.round(it * 100).toString() + " %" } ?: ""
        for (i in 0 until zeichen.childCount) {
            val v = zeichen.getChildAt(i) as? android.widget.ImageView ?: continue
            val z = v.tag as? Studio.Zeichen ?: continue
            val an = Studio.zeichen(z, s)
            v.setColorFilter(when (an) { true -> ui.p.warning; false -> ui.p.onSurface; null -> Farbe.alpha(ui.p.onSurfaceVariant, 120) })
            v.contentDescription = c.getString(when (z) {
                Studio.Zeichen.TUEREN -> R.string.p1_zeichen_tueren; Studio.Zeichen.KOFFERRAUM -> R.string.p1_zeichen_kofferraum
                Studio.Zeichen.SCHLOSS -> R.string.p1_zeichen_schloss; Studio.Zeichen.FENSTER -> R.string.p1_zeichen_fenster })
        }
        bild.setze(s, einheit())
    }

    /** Dünner Balken unter der Reichweite. */
    private class Balken(ctx: Context, private val ui: Ui) : View(ctx) {
        var anteil: Float? = null
            set(v) { if (v != field) { field = v; invalidate() } }
        private val pinsel = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: Canvas) {
            val r = height / 2f
            pinsel.color = Farbe.alpha(ui.p.onSurface, 40); c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, pinsel)
            val a = anteil ?: return
            pinsel.color = ui.p.onSurface; c.drawRoundRect(0f, 0f, width * a.coerceIn(0f, 1f), height.toFloat(), r, r, pinsel)
        }
    }
}

/** Auto mit Werten an den Rädern; ohne Rendering die gezeichnete Form und die Drücke in einer Reihe darunter. */
class StudioBild(ctx: Context, private val ui: Ui) : View(ctx) {
    private var s: LauncherSummary? = null
    private var einheit = Buehne.BAR
    private var bmp: android.graphics.Bitmap? = null
    private var anker: Map<String, FahrzeugBild.Anker>? = null
    private var geladenFuer: String? = null
    private val bildPinsel = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val wert = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = ui.sora(600); textAlign = Paint.Align.CENTER }
    private val name = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = ui.manrope(600); textAlign = Paint.Align.CENTER; letterSpacing = 0.12f }
    private val ziel = RectF()

    fun setze(neu: LauncherSummary?, e: String) {
        s = neu; einheit = e
        val m = neu?.modelId
        val farbe = FahrzeugStart.lack(neu?.farbe, ui.p)
        val k = m + "#" + farbe
        if (k != geladenFuer && m != null && FahrzeugStart.formWahl(context) == FahrzeugStart.AUTO && FahrzeugBild.hat(context, m)) {
            geladenFuer = k
            FahrzeugBild.holen(context, m, farbe) { b -> bmp = b; anker = if (b != null) FahrzeugBild.punkte(context, m) else null; invalidate() }
        }
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        if (width <= 0 || height <= 0) return
        val l = AndroidLeinwand(c)
        val links = minOf(width * 0.30f, ui.dpf(300f))
        val r = Studio.autoRahmen(width.toFloat(), height.toFloat(), links)
        val z = FahrzeugStart.zustand(s)
        val b = bmp
        if (b != null) {
            FahrzeugStart.bodenlicht(l, z, ui.p, r)
            ziel.set(r[0], r[1], r[0] + r[2], r[1] + r[3]); c.drawBitmap(b, null, ziel, bildPinsel)
            anker?.let { FahrzeugBild.zustandZeichnen(l, z, it, ui.p, r) }
        } else {
            val g = FahrzeugStart.laenge(r[2], r[3])
            FahrzeugStart.zeichne(l, FahrzeugStart.form(FahrzeugStart.formWahl(context), s?.modelId), z, ui.p,
                FahrzeugStart.lack(s?.farbe, ui.p), r[0] + r[2] / 2f, r[1] + r[3] * 0.5f, g)
        }
        val raeder = Studio.raeder(s?.reifen, einheit, if (b != null) anker else null)
        wert.textSize = ui.dpf(17f); name.textSize = ui.dpf(10f)
        if (raeder.isNotEmpty()) {
            // sichtbare Räder: Wert unter dem Rad; verdeckte (andere Seite): leiser, über dem Radpunkt
            for (rad in raeder) {
                val x = r[0] + rad.x * r[2]
                val y = r[1] + rad.y * r[3] + (if (rad.sichtbar) ui.dpf(44f) else -ui.dpf(34f))
                schreibe(c, x, y, rad.kurz, rad.wert, rad.warn, if (rad.sichtbar) 255 else 150)
            }
        } else {
            // ohne Ankerpunkte: die vier Werte in einer ruhigen Reihe unter dem Auto
            val werte = listOf(s?.reifen?.vl, s?.reifen?.vr, s?.reifen?.hl, s?.reifen?.hr)
            val y = minOf(height - ui.dpf(10f), r[1] + r[3] + ui.dpf(26f))
            Studio.RAEDER.forEachIndexed { i, (_, kurz) ->
                val x = r[0] + r[2] * (0.2f + 0.2f * i)
                schreibe(c, x, y, kurz, Buehne.druck(werte[i], einheit), s?.reifen?.warn?.getOrNull(i) != null, 220)
            }
        }
        contentDescription = context.getString(R.string.p1_widget_studio)
    }

    private fun schreibe(c: Canvas, x: Float, y: Float, kurz: Int, text: String, warn: Boolean, alpha: Int) {
        name.color = Farbe.alpha(ui.p.onSurfaceVariant, alpha)
        c.drawText(context.getString(kurz).uppercase(Locale.getDefault()), x, y - ui.dpf(20f), name)
        wert.color = Farbe.alpha(if (warn) ui.p.warning else ui.p.onSurface, alpha)
        c.drawText(text + " " + (if (einheit == Buehne.PSI) "psi" else "bar"), x, y, wert)
    }
}
