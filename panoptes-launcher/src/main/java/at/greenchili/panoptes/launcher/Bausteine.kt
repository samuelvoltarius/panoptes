package at.greenchili.panoptes.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * Bausteine im Panoptes-Stil (index.html Startseite: `.hc`, `.hc h2`, `.big`, `.muted`, `.act`, `.pn-pill`),
 * Schriften Sora (Überschriften/Zahlen) und Manrope (Text) wie die Weboberfläche.
 */
class Ui(val ctx: Context, val p: Palette, val cockpit: Boolean, val bedien: Float = 1f) {
    private val dichte = ctx.resources.displayMetrics.density
    fun dp(v: Int) = (v * dichte).toInt()

    /**
     * Rundgang 08.12. (D-4): Bei kleinen Bildschirmen verkleinert [LauncherGroesse] alles bis auf 0,7. Tippflächen
     * schrumpfen dabei nicht unter das Maß von 0,85 ([LauncherGroesse.bedienAusgleich]); Bilder und Text schon.
     */
    private val ausgleich = LauncherGroesse.bedienAusgleich(dichte / android.content.res.Resources.getSystem().displayMetrics.density)

    /** 0.1.44 (P1): Maß eines Bedienelements (Knopf, Dock, Leiste) mit „Große Bedienung“ ([GrosseBedienung]). */
    fun bd(v: Int) = dp(Math.round(v * bedien * ausgleich))

    /** D-4: Tippfläche, die nicht mit „Große Bedienung“ wächst, aber auch nicht unter das 0,85-Maß schrumpft. */
    fun tipp(v: Int) = dp(Math.round(v * ausgleich))

    /** 0.1.44 (P1): „Große Bedienung“ an = leise Beschriftungen und Titel kontrastreich. */
    val kontrast get() = bedien > 1f
    fun dpf(v: Float) = v * dichte

    /** 0.1.43.3: Überschrift auf Mindestkontrast gesichert (4,5:1, Nacht 7:1, [Kontrast]). */
    val titelFarbe get() = if (cockpit) PanoptesStil.COCKPIT_TITEL else Kontrast.titel(p)
    /** 0.1.43.3: gedämpfter Text, auf Mindestkontrast gesichert. */
    val leiseFarbe get() = if (kontrast) p.onSurface else Kontrast.leise(p)

    fun sora(gewicht: Int) = schrift("fonts/sora.ttf", gewicht)
    fun manrope(gewicht: Int) = schrift("fonts/manrope.ttf", gewicht)

    private fun schrift(datei: String, gewicht: Int): Typeface = cache.getOrPut("$datei:$gewicht") {
        try {
            Typeface.Builder(ctx.assets, datei).setFontVariationSettings("'wght' $gewicht").build()
        } catch (_: Throwable) {
            Typeface.create(Typeface.SANS_SERIF, if (gewicht >= 600) Typeface.BOLD else Typeface.NORMAL)
        }
    }

    /** `.hc`: Kartenfläche, Rand `--sm-line`, Radius 20 (Cockpit: eigene dichte Optik, Radius 14). */
    fun karte(hero: Boolean = false): Drawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        if (cockpit) {
            cornerRadius = dpf(PanoptesStil.RADIUS_KARTE_COCKPIT.toFloat())
            orientation = GradientDrawable.Orientation.TL_BR
            colors = intArrayOf(PanoptesStil.COCKPIT_KARTE_VON, PanoptesStil.COCKPIT_KARTE_BIS)
            setStroke(dp(1), PanoptesStil.COCKPIT_RAND)
        } else {
            cornerRadius = dpf(PanoptesStil.RADIUS_KARTE.toFloat())
            if (hero) {
                orientation = GradientDrawable.Orientation.TL_BR
                colors = intArrayOf(p.heroVon, p.heroBis)
            } else setColor(p.card)
            setStroke(dp(1), p.line)
        }
    }

    /** 0.1.43.4 (E2E G5): Großbuchstaben nach Gerätesprache (Türkisch „MENZİL“), nie Locale.ROOT. */
    fun gross(text: String): String = Gross.text(text, java.util.Locale.getDefault())

    /** `.hc h2`: Sora 13, 600, Großbuchstaben, Sperrung .08em, Farbe outline. */
    fun titel(text: String) = TextView(ctx).apply {
        this.text = gross(text); textSize = 13f * bedien; typeface = sora(600); letterSpacing = 0.08f
        setTextColor(if (kontrast && !cockpit) p.onSurface else titelFarbe); maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END   // 0.1.38.14: lange Titel überlappen nicht, sie enden mit „…“
    }

    /** Große Zahl wie `.big`/`.h-range` (Sora 700). */
    fun zahl(text: String, sp: Float) = TextView(ctx).apply {
        this.text = text; textSize = sp; typeface = sora(700); letterSpacing = -0.02f
        setTextColor(p.onSurface); includeFontPadding = false; maxLines = 1
        fontFeatureSettings = "tnum"   // 0.1.43.3: gleich breite Ziffern, Zahlen springen beim Wechsel nicht
        LeerWert.ruhig(this, p.onSurface, leiseFarbe)   // 0.1.43.3 (A3): „—“ ruhig und gedämpft
    }

    /** 0.1.43.3: Text in einer Stufe der Schriftskala ([Stufe]); Zahlen mit gleich breiten Ziffern. */
    fun stufe(s: Stufe, text: String, farbe: Int? = null) = TextView(ctx).apply {
        this.text = if (s.gross) gross(text) else text
        textSize = s.sp * (if (s.waechst) bedien else 1f)
        typeface = if (s.sora) sora(s.gewicht) else manrope(s.gewicht)
        if (s.sperrung != 0f) letterSpacing = s.sperrung
        if (s.ziffern) { fontFeatureSettings = "tnum"; includeFontPadding = false; maxLines = 1 }
        setTextColor(farbe ?: when { s == Stufe.TITEL -> titelFarbe; s.gedaempft -> leiseFarbe; else -> p.onSurface })
    }

    /** 0.1.43.3: Radius aus [Mass] in Pixel. */
    fun radius(r: Int) = dpf(Mass.radius(r).toFloat())

    /** 0.1.43.3 (L3): Glas-Fläche (Karte, Pillen-Leiste, Plakette) mit Radius aus [Mass]; Werte in [Glas]. */
    fun glas(r: Int = Mass.RADIUS_GROSS): Drawable = GlasFlaeche(p.hell, radius(r), dpf(1f))

    /**
     * 0.1.43.3 (L3): Plakette (Verriegelt, Fenster offen, Lädt …): Glas, runder Rand in der Tonfarbe, Symbol + Text in der
     * Tonfarbe. [Signal.Ton.GEFAHR] ist gefüllt (wie „Gurt fehlt“ im Entwurf). Nur Anzeige, kein Tipp.
     */
    fun plakette(text: String, ton: Signal.Ton, symbol: Int? = null): LinearLayout = LinearLayout(ctx).apply {
        gravity = Gravity.CENTER_VERTICAL
        val f = Signal.farbe(ton, p)
        val gefuellt = ton == Signal.Ton.GEFAHR
        val schrift = if (gefuellt) Color.WHITE else f
        minimumHeight = bd(40)
        setPadding(dp(14), dp(6), dp(16), dp(6))
        background = if (gefuellt) GradientDrawable().apply { cornerRadius = radius(Mass.RADIUS_RUND); setColor(f) }
            else android.graphics.drawable.LayerDrawable(arrayOf(glas(Mass.RADIUS_RUND), GradientDrawable().apply {
                cornerRadius = radius(Mass.RADIUS_RUND); setColor(0); setStroke(dp(1), Farbe.alpha(f, 120)) }))
        symbol?.let { addView(icon(it, schrift, 20), lp(dp(20), dp(20), rechts = 8)) }
        addView(stufe(Stufe.PLAKETTE, text, schrift).apply { maxLines = 1 })
        contentDescription = text
    }

    fun text(text: String, sp: Float = 15f, gewicht: Int = 500, farbe: Int = p.onSurface) = TextView(ctx).apply {
        this.text = text; textSize = sp * bedien; typeface = manrope(gewicht); setTextColor(farbe)
    }

    /** `.muted`: on-surface-variant, 13. */
    fun leise(text: String, sp: Float = 13f) = text(text, sp, 500, leiseFarbe)

    fun icon(res: Int, farbe: Int = p.aqua, groesse: Int = 24) = ImageView(ctx).apply {
        setImageDrawable(ContextCompat.getDrawable(ctx, res)?.mutate()?.also { it.setTint(farbe) })
        layoutParams = LinearLayout.LayoutParams(dp(groesse), dp(groesse))
        scaleType = ImageView.ScaleType.FIT_CENTER
    }

    /** `.act`: Kachelknopf mit Icon (aqua) und Text, Radius 16; primary = Limette. Mindestens 64 dp hoch. */
    fun act(res: Int?, label: String?, primary: Boolean = false, klick: () -> Unit) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
        minimumHeight = bd(64); minimumWidth = bd(64)
        setPadding(dp(10), dp(8), dp(10), dp(8))
        background = GradientDrawable().apply {
            cornerRadius = dpf(PanoptesStil.RADIUS_ACT.toFloat())
            setColor(if (primary) p.lime else p.act)
            if (!primary) setStroke(dp(1), p.line)
        }
        res?.let { addView(icon(it, if (primary) p.onPrimary else p.aqua, Math.round(26 * bedien))) }
        label?.let {
            addView(text(it, 13f, 600, if (primary) p.onPrimary else p.onSurface).apply {
                gravity = Gravity.CENTER; maxLines = 1
                if (res != null) setPadding(0, dp(4), 0, 0)
            })
        }
        isClickable = true; isFocusable = true
        setOnClickListener { klick() }
        foreground = welle()
    }

    /** `.pn-pill`: runde Plakette. */
    fun pill(text: String, aktiv: Boolean = false) = TextView(ctx).apply {
        this.text = text; textSize = 13f * bedien; typeface = sora(600); gravity = Gravity.CENTER
        setTextColor(if (aktiv) p.onPrimary else leiseFarbe)
        setPadding(dp(14), dp(6), dp(14), dp(6))
        background = GradientDrawable().apply {
            cornerRadius = dpf(Mass.RADIUS_RUND.toFloat()); setColor(if (aktiv) p.lime else p.act); if (!aktiv) setStroke(dp(1), p.line)
        }
    }

    fun welle(): Drawable? {
        val tv = TypedValue()
        return if (ctx.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)) ContextCompat.getDrawable(ctx, tv.resourceId) else null
    }

    fun lp(b: Int = ViewGroup.LayoutParams.WRAP_CONTENT, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT, gewicht: Float = 0f,
           oben: Int = 0, rechts: Int = 0) = LinearLayout.LayoutParams(b, h, gewicht).apply { topMargin = dp(oben); marginEnd = dp(rechts) }

    companion object { private val cache = HashMap<String, Typeface>() }
}

/**
 * 0.1.43.3 (L3): Glas als eigene Zeichnung: Füllung von oben hell nach unten satt, 1 dp Rand, 1 dp Innenlicht an der
 * Oberkante (innerhalb der Rundung). Keine Unschärfe (Android 10), dafür dichtere Füllung ([Glas]).
 */
class GlasFlaeche(private val hell: Boolean, private val r: Float, private val linie: Float) : Drawable() {
    private val f = Paint(Paint.ANTI_ALIAS_FLAG)
    private val s = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val box = RectF()
    private val form = Path()
    override fun draw(c: Canvas) {
        val b = bounds; if (b.isEmpty) return
        val rr = minOf(r, b.height() / 2f, b.width() / 2f)
        box.set(b.left + linie / 2, b.top + linie / 2, b.right - linie / 2, b.bottom - linie / 2)
        f.shader = LinearGradient(0f, b.top.toFloat(), 0f, b.bottom.toFloat(), Glas.fuellung(hell), Glas.fuellungUnten(hell), Shader.TileMode.CLAMP)
        c.drawRoundRect(box, rr, rr, f)
        // Innenlicht: 1 dp unter der Oberkante, zwischen den Rundungen
        form.reset(); form.addRoundRect(box, rr, rr, Path.Direction.CW)
        c.save(); c.clipPath(form)
        s.strokeWidth = linie; s.color = Glas.innenlicht(hell)
        c.drawLine(box.left + rr * 0.6f, box.top + linie * 1.5f, box.right - rr * 0.6f, box.top + linie * 1.5f, s)
        c.restore()
        s.color = Glas.rand(hell); c.drawRoundRect(box, rr, rr, s)
    }
    override fun getOutline(o: android.graphics.Outline) { o.setRoundRect(bounds, minOf(r, bounds.height() / 2f, bounds.width() / 2f)); o.alpha = 1f }
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** Seitenhintergrund wie `--sm-page-bg` (bzw. Cockpit-Hintergrund der Startansicht „Cockpit“). */
class SeitenHintergrund(private val p: Palette, private val cockpit: Boolean) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun draw(c: Canvas) {
        val r = bounds; val w = r.width().toFloat(); val h = r.height().toFloat()
        if (cockpit) {
            // linear-gradient(145deg, …): von links oben nach rechts unten
            paint.shader = LinearGradient(0f, 0f, w, h, PanoptesStil.COCKPIT_SEITE, floatArrayOf(0f, 0.48f, 1f), Shader.TileMode.CLAMP)
            c.drawRect(r, paint)
            paint.shader = RadialGradient(w * 0.48f, h * 0.34f, max(w, h) * 0.34f, PanoptesStil.COCKPIT_GLOW, 0, Shader.TileMode.CLAMP)
            c.drawRect(r, paint)
            return
        }
        // linear-gradient(160deg, von, bis 70%)
        val a = Math.toRadians(160.0 - 90.0)
        val dx = (cos(a) * w / 2).toFloat(); val dy = (sin(a) * h / 2).toFloat()
        paint.shader = LinearGradient(w / 2 - dx, h / 2 - dy, w / 2 + dx, h / 2 + dy, intArrayOf(p.seiteVon, p.seiteBis, p.seiteBis), floatArrayOf(0f, 0.7f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(r, paint)
        if (Color.alpha(p.glowA) > 0) {
            paint.shader = RadialGradient(w * 0.85f, -h * 0.10f, max(w, h) * 0.6f, p.glowA, 0, Shader.TileMode.CLAMP)
            c.drawRect(r, paint)
        }
        if (Color.alpha(p.glowB) > 0) {
            paint.shader = RadialGradient(-w * 0.10f, h * 1.10f, max(w, h) * 0.45f, p.glowB, 0, Shader.TileMode.CLAMP)
            c.drawRect(r, paint)
        }
    }
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.OPAQUE
}

/** Ladestand als Pegel wie `.gauge` der Startseite (Form 90/90/34/34, Wasser mit Verlauf, Farbe nach Stand). */
class Pegel(ctx: Context, private val ui: Ui) : View(ctx) {
    var soc: Double? = null; set(v) { field = v; invalidate() }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textAlign = Paint.Align.CENTER; typeface = ui.sora(700) }
    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val oben = w / 2; val unten = w * 0.19f
        val form = Path().apply {
            addRoundRect(RectF(0f, 0f, w, h), floatArrayOf(oben, oben, oben, oben, unten, unten, unten, unten), Path.Direction.CW)
        }
        c.save(); c.clipPath(form)
        paint.shader = null; paint.color = Color.argb(140, 4, 16, 27); c.drawRect(0f, 0f, w, h, paint)
        val stand = ((soc ?: 0.0).coerceIn(0.0, 100.0) / 100.0).toFloat()
        val farben = PanoptesStil.pegel(soc)
        val wasser = h * (1 - stand)
        paint.shader = LinearGradient(0f, wasser, 0f, h, farben[0], farben[1], Shader.TileMode.CLAMP)
        c.drawRect(0f, wasser, w, h, paint)
        c.restore()
        paint.shader = null; paint.style = Paint.Style.STROKE; paint.strokeWidth = ui.dpf(1f); paint.color = Color.argb(64, 95, 214, 230)
        c.drawPath(form, paint); paint.style = Paint.Style.FILL
        text.textSize = w * 0.27f
        c.drawText(soc?.let { "${Math.round(it)}%" } ?: "—", w / 2, h / 2 + text.textSize / 3, text)
    }
}

/** Raster für eine Startseite: Kinder bekommen [Zelle] als LayoutParams (x, y, Breite, Höhe in Zellen). */
class RasterLayout(ctx: Context, private val spalten: Int, private val zeilen: Int, private val luecke: Int) : ViewGroup(ctx) {
    class Zelle(val x: Int, val y: Int, val b: Int, val h: Int) : ViewGroup.LayoutParams(0, 0)
    val zellBreite get() = (width - paddingLeft - paddingRight - luecke * (spalten - 1)).toFloat() / spalten
    val zellHoehe get() = (height - paddingTop - paddingBottom - luecke * (zeilen - 1)).toFloat() / zeilen

    override fun onMeasure(wSpec: Int, hSpec: Int) {
        val w = MeasureSpec.getSize(wSpec); val h = MeasureSpec.getSize(hSpec)
        setMeasuredDimension(w, h)
        val zb = (w - paddingLeft - paddingRight - luecke * (spalten - 1)).toFloat() / spalten
        val zh = (h - paddingTop - paddingBottom - luecke * (zeilen - 1)).toFloat() / zeilen
        for (i in 0 until childCount) {
            val k = getChildAt(i); val z = k.layoutParams as? Zelle ?: continue
            k.measure(MeasureSpec.makeMeasureSpec((zb * z.b + luecke * (z.b - 1)).toInt(), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec((zh * z.h + luecke * (z.h - 1)).toInt(), MeasureSpec.EXACTLY))
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val zb = zellBreite; val zh = zellHoehe
        for (i in 0 until childCount) {
            val k = getChildAt(i); val z = k.layoutParams as? Zelle ?: continue
            val x = paddingLeft + (z.x * (zb + luecke)).toInt(); val y = paddingTop + (z.y * (zh + luecke)).toInt()
            k.layout(x, y, x + k.measuredWidth, y + k.measuredHeight)
        }
    }

    /** Zelle unter einem Punkt (für Ziehen im Bearbeiten-Modus), auf das Raster begrenzt. */
    fun zelleBei(px: Float, py: Float, b: Int, h: Int): Pair<Int, Int> {
        val x = ((px - paddingLeft) / (zellBreite + luecke)).toInt().coerceIn(0, spalten - b)
        val y = ((py - paddingTop) / (zellHoehe + luecke)).toInt().coerceIn(0, zeilen - h)
        return x to y
    }
}
