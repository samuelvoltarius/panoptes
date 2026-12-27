package at.greenchili.panoptes.launcher

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * 0.1.43.30 Vorlage „Bühne“: Ansicht der Kacheln [Kachel.BUEHNE] (3D-Auto auf der Drehbühne, unten Reichweite und
 * Reifendruck) und [Kachel.SCHNELLKNOEPFE] (runde Knöpfe). Regeln in [Buehne]. Das 3D zeichnet Panoptes
 * (`launcher-fahrzeug.html?buehne=1` mit launcher-buehne.js, Renderer ev-card-3d.js); der Launcher hält nur das WebView, pausiert es im Hintergrund und
 * schickt den gelesenen Zustand per evaluateJavascript (keine JS-Brücke, die Seite kann nichts im Launcher auslösen).
 * Rückfall: wenig Speicher, kein Panoptes, kein WebGL oder Fehler → das Fahrzeugbild ([FahrzeugBild]) auf einem
 * gezeichneten Lichtring.
 */
class BuehnenKachel(
    private val ctx: Context,
    private val ui: Ui,
    private val reg: (() -> Unit) -> Unit,
    private val summary: () -> LauncherSummary?,
    private val online: () -> Boolean,
    private val halter: Halter,
    private val einstellungen: () -> Unit
) {
    /** Ein WebView je Activity (überlebt das Neuzeichnen der Seiten, wird in onDestroy freigegeben). */
    class Halter {
        var web: WebView? = null
        var url: String? = null
        var bereit = false
        /** Modell, für das die Seite „fehler“ gemeldet hat: kein neuer Versuch, bis sich Modell oder Farbe ändern. */
        var fehlerFuer: String? = null
        var gesendet: String? = null
        var ersatz: View? = null
        var ring: View? = null
        var pausiert = false
        /** Rundgang 08.12. (D-2): Renderer-Tode in diesem Lauf. */
        var renderTot = 0

        fun pausieren(an: Boolean) {
            pausiert = an
            val w = web ?: return
            if (an) w.onPause() else w.onResume()
            w.evaluateJavascript("window.buehne&&window.buehne.pause(" + an + ")", null)
        }

        fun weg() { web?.destroy(); web = null; url = null; bereit = false; ersatz = null; ring = null }
    }

    /** Speicher reicht für 3D? Nur gelesen (ActivityManager), nie etwas beendet. */
    private fun speicherOk(): Boolean = speicherOk(ctx)

    companion object {
        fun speicherOk(ctx: Context): Boolean = runCatching {
            val am = ctx.getSystemService(ActivityManager::class.java) ?: return false
            val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
            Buehne.dreiDErlaubt(am.isLowRamDevice, mi.lowMemory, am.memoryClass, mi.availMem / (1024 * 1024))
        }.getOrDefault(false)
    }

    // ==================== Bühne ====================

    fun buehne(): View {
        val root = FrameLayout(ctx)
        // Rückfall-Bühne: Fahrzeugbild auf dem gezeichneten Lichtring (über der Leiste unten)
        val ring = LichtRing(ctx, ui).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        root.addView(ring, FrameLayout.LayoutParams(-1, -1).apply { bottomMargin = ui.dp(70) })
        val webFlaeche = FrameLayout(ctx)
        root.addView(webFlaeche, FrameLayout.LayoutParams(-1, -1).apply { bottomMargin = ui.dp(70) })

        val nennung = ui.leise("", 11f).apply { visibility = View.GONE; setPadding(ui.dp(14), ui.dp(8), 0, 0) }
        root.addView(nennung, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START))

        val zahnrad = FrameLayout(ctx).apply {
            background = rund(Farbe.alpha(ui.p.surface, 170), Farbe.alpha(ui.p.onSurface, 40))
            addView(ui.icon(R.drawable.ic_pn_settings, ui.p.onSurface, 22), FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            contentDescription = ctx.getString(R.string.buehne_einstellungen)
            isClickable = true; foreground = ui.welle(); setOnClickListener { einstellungen() }
        }
        root.addView(zahnrad, FrameLayout.LayoutParams(ui.bd(52), ui.bd(52), Gravity.TOP or Gravity.END).apply { setMargins(0, ui.dp(8), ui.dp(10), 0) })

        root.addView(leiste(), FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(ui.dp(10), 0, ui.dp(10), ui.dp(8)) })

        halter.ersatz = ring; halter.ring = ring
        this.nennung = nennung
        var fuer: String? = null
        reg {
            val s = summary()
            val m = s?.modelId
            val schluessel = m + "|" + s?.farbe
            if (schluessel != fuer) { fuer = schluessel; bildLaden(ring, m, s?.farbe) }
            ring.laedt = s?.charging?.active == true   // Rückfall: Ring grün beim Laden, wie in 3D
            dreiD(webFlaeche, root, s)
            zustandSenden(s)
            nennungZeigen()
        }
        return root
    }

    private var nennung: TextView? = null
    /** Nennung zum Launcher-Bild (Rückfall) und Modell dazu; solange das 3D steht, gilt die des Kern-Modells. */
    private var bildNennung: String? = null
    private var nennungFuer: String? = null

    private fun nennungZeigen() {
        val t = nennung ?: return
        val m = nennungFuer
        val roh = if (halter.bereit && m != null && FahrzeugBild.hat(ctx, m)) FahrzeugBild.nennung3d(ctx, m) else bildNennung
        val nn = roh?.let { Namensnennung.lokal(ctx, it) }
        if (t.text.toString() != (nn ?: "")) t.text = nn ?: ""
        t.visibility = if (nn != null) View.VISIBLE else View.GONE
    }

    private fun bildLaden(ersatz: LichtRing, m: String?, farbe: String?) {
        nennungFuer = m; bildNennung = null
        if (m == null) return
        val render = FahrzeugBild.hat(ctx, m)
        if (!render && !FahrzeugBild.hatFoto(ctx, m)) return
        val fertig: (android.graphics.Bitmap?) -> Unit = { bmp ->
            if (bmp != null) ersatz.bild = bmp
            bildNennung = if (bmp == null) null else if (render) FahrzeugBild.namensnennung(ctx, m) else FahrzeugBild.fotoNennung(ctx, m)
            nennungZeigen()
        }
        if (render) FahrzeugBild.holen(ctx, m, FahrzeugStart.lack(farbe, ui.p), fertig) else FahrzeugBild.fotoHolen(ctx, m, fertig)
    }

    private fun ersatzZeigen(an: Boolean) {
        halter.ersatz?.visibility = if (an) View.VISIBLE else View.INVISIBLE
        halter.ring?.visibility = if (an) View.VISIBLE else View.INVISIBLE
    }

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    private fun dreiD(flaeche: FrameLayout, root: View, s: LauncherSummary?) {
        val m = s?.modelId
        val url = m?.let { Buehne.url(it, s.farbe, ui.p.aqua, Buehne.drehen(ctx)) }
        if (url == null || !online() || url == halter.fehlerFuer || !speicherOk() || RendererWache.aus(halter.renderTot)) {
            if (url == null || !online()) halter.url = null
            halter.web?.let { (it.parent as? ViewGroup)?.removeView(it) }
            ersatzZeigen(true)
            return
        }
        val neu = halter.web == null
        val w = halter.web ?: BuehnenWeb(ctx).also { halter.web = it }
        (w as? BuehnenWeb)?.langDruck = { root.performLongClick() }
        if (neu) {
            w.setBackgroundColor(Color.TRANSPARENT)
            w.settings.javaScriptEnabled = true
            w.settings.allowFileAccess = false
            w.settings.allowContentAccess = false
            w.isVerticalScrollBarEnabled = false; w.isHorizontalScrollBarEnabled = false
            w.contentDescription = ctx.getString(R.string.buehne_drehen_hinweis)
            // Rundgang 08.12. (D-2): Renderer tot → WebView weg, Lichtring-Bühne bleibt; die App lebt weiter
            w.webViewClient = object : android.webkit.WebViewClient() {
                override fun onRenderProcessGone(view: WebView?, detail: android.webkit.RenderProcessGoneDetail?): Boolean {
                    halter.renderTot++
                    (view?.parent as? ViewGroup)?.removeView(view)
                    if (view === halter.web) { halter.web = null; halter.url = null; halter.bereit = false }
                    runCatching { view?.destroy() }
                    ersatzZeigen(true)
                    return true
                }
            }
            // Die Seite meldet über den Titel „bereit“ (Modell gezeichnet) oder „fehler“ (kein WebGL, kein Speicher, kein Modell).
            w.webChromeClient = object : WebChromeClient() {
                override fun onReceivedTitle(view: WebView?, title: String?) {
                    when (title) {
                        "bereit" -> { halter.bereit = true; view?.visibility = View.VISIBLE; ersatzZeigen(false); halter.gesendet = null; zustandSenden(summary()) }
                        "fehler" -> { halter.bereit = false; halter.fehlerFuer = halter.url; view?.visibility = View.INVISIBLE; ersatzZeigen(true) }
                    }
                }
            }
        }
        if (w.parent !== flaeche) { (w.parent as? ViewGroup)?.removeView(w); flaeche.addView(w, FrameLayout.LayoutParams(-1, -1)); halter.url = null }
        if (url != halter.url) {
            halter.url = url; halter.bereit = false; halter.gesendet = null
            w.visibility = View.INVISIBLE; ersatzZeigen(true)
            w.loadUrl(url)
        } else ersatzZeigen(!halter.bereit)
        if (halter.pausiert) w.onPause()
    }

    private fun zustandSenden(s: LauncherSummary?) {
        val w = halter.web ?: return
        if (!halter.bereit) return
        val z = Buehne.zustand(s)
        if (z == halter.gesendet) return
        halter.gesendet = z
        w.evaluateJavascript("window.buehne&&window.buehne.zustand($z)", null)
    }

    /** Unten: Reichweite groß, daneben die vier Reifendrücke in der gewählten Einheit (Warnfarbe je Rad aus dem Kern). */
    private fun leiste(): View {
        val c = LinearLayout(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = ui.glas(Mass.RADIUS_GROSS)
            setPadding(ui.dp(18), ui.dp(8), ui.dp(18), ui.dp(8))
        }
        val rw = LinearLayout(ctx).apply { gravity = Gravity.BOTTOM }
        val rwZahl = ui.stufe(Stufe.ZAHL, ZusatzKacheln.STRICH)
        rw.addView(ui.icon(R.drawable.ic_pn_route, ui.p.aqua, 22), ui.lp(rechts = 8))
        rw.addView(rwZahl)
        rw.addView(ui.stufe(Stufe.KLEIN, "km").apply { setPadding(ui.dp(4), 0, 0, ui.dp(4)) })
        c.addView(rw, ui.lp(0, -2, 1f))
        val trenner = View(ctx).apply { setBackgroundColor(Farbe.alpha(ui.p.onSurface, 40)) }
        c.addView(trenner, ui.lp(ui.dp(1), ui.dp(40), rechts = 16))
        val namen = intArrayOf(R.string.rad_vl, R.string.rad_vr, R.string.rad_hl, R.string.rad_hr)
        val werte = ArrayList<TextView>()
        for (n in namen) {
            val sp = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
            sp.addView(ui.leise(ctx.getString(n), 12f))
            val v = ui.text(ZusatzKacheln.STRICH, 20f, 700).apply { setTypeface(ui.sora(700)) }
            sp.addView(v); werte += v
            c.addView(sp, ui.lp(rechts = 14))
        }
        val einheit = ui.leise("", 13f)
        c.addView(einheit, ui.lp())
        c.contentDescription = ctx.getString(R.string.buehne_leiste)
        reg {
            val s = summary()
            rwZahl.text = Buehne.reichweite(s?.rangeKm)
            val e = Buehne.einheit(ctx)
            einheit.text = if (e == Buehne.PSI) "psi" else "bar"
            val r = s?.reifen
            val warn = ZusatzKacheln.warnungen(r)
            listOf(r?.vl, r?.vr, r?.hl, r?.hr).forEachIndexed { i, bar ->
                werte[i].text = Buehne.druck(bar, e)
                werte[i].setTextColor(if (warn[i] != null) Signal.warnung(ui.p) else ui.p.onSurface)
            }
        }
        return c
    }

    // ==================== Schnellknöpfe ====================

    /** Runde Knöpfe in der gespeicherten Reihenfolge; [aktion] führt in MainActivity den vorhandenen sicheren Weg aus. */
    fun knoepfe(hoch: Boolean, aktion: (String) -> Unit): View {
        val reihe = LinearLayout(ctx).apply { gravity = Gravity.CENTER; setPadding(ui.dp(8), ui.dp(6), ui.dp(8), ui.dp(6)) }
        val groesse = ui.bd(if (hoch) 76 else 64)
        val ansichten = ArrayList<Pair<String, FrameLayout>>()
        for (k in Buehne.knoepfe(ctx)) {
            val sp = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
            val kreis = FrameLayout(ctx).apply {
                addView(ui.icon(symbol(k), ui.p.onSurface, if (hoch) 32 else 28), FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
                contentDescription = name(k)
                isClickable = true; foreground = ui.welle(); setOnClickListener { aktion(k) }
            }
            sp.addView(kreis, ui.lp(groesse, groesse))
            sp.addView(ui.leise(name(k), 12f).apply { gravity = Gravity.CENTER; maxLines = 1 }, ui.lp(oben = 4))
            sp.setOnClickListener { aktion(k) }   // auch die Beschriftung trifft (größere Tippfläche)
            reihe.addView(sp, ui.lp(0, -2, 1f))
            ansichten += k to kreis
        }
        reg {
            val s = summary()
            for ((k, v) in ansichten) {
                val an = Buehne.knopfAn(k, s) == true
                val grau = (k == Buehne.DACH && !Buehne.dachDa(s)) || Buehne.sperre(k, s) != null
                // deckend, damit es auf jeder Szene lesbar bleibt (die Reihe liegt auf einer Glas-Karte)
                v.background = rund(if (an) Farbe.mix(ui.p.surface, ui.p.aqua, 0.30f) else ui.p.surface,
                    if (an) ui.p.aqua else Farbe.alpha(ui.p.onSurface, 50))
                v.alpha = if (grau) 0.45f else 1f
                (v.getChildAt(0) as? ImageView)?.setColorFilter(if (an) ui.p.aqua else ui.p.onSurface)
            }
        }
        return reihe
    }

    private fun rund(fuellung: Int, rand: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL; setColor(fuellung); setStroke(ui.dp(2), rand)
    }

    fun symbol(k: String) = when (k) {
        Buehne.SCHLOSS -> R.drawable.ic_pn_lock
        Buehne.FENSTER -> R.drawable.ic_pn_fenster
        Buehne.DACH -> R.drawable.ic_pn_dach
        Buehne.KOFFERRAUM -> R.drawable.ic_pn_kofferraum
        Buehne.KLIMA -> R.drawable.ic_pn_fan
        Buehne.TON -> R.drawable.ic_pn_ton
        else -> R.drawable.ic_pn_tacho
    }

    fun name(k: String): String = ctx.getString(when (k) {
        Buehne.SCHLOSS -> R.string.buehne_k_schloss
        Buehne.FENSTER -> R.string.buehne_k_fenster
        Buehne.DACH -> R.string.buehne_k_dach
        Buehne.KOFFERRAUM -> R.string.buehne_k_kofferraum
        Buehne.KLIMA -> R.string.buehne_k_klima
        Buehne.TON -> R.string.buehne_k_ton
        else -> R.string.buehne_k_tacho
    })

    /**
     * WebView der Bühne: Wischen dreht das Auto (die Seite bekommt die Berührung, die Seitenleiste nicht), langes Drücken
     * bleibt das Bearbeiten der Kachel. Keine Schnittstelle von der Seite in den Launcher.
     */
    @SuppressLint("ViewConstructor")
    class BuehnenWeb(ctx: Context) : WebView(ctx) {
        var langDruck: (() -> Unit)? = null
        private val gesten = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
            override fun onLongPress(e: MotionEvent) { langDruck?.invoke() }
        })

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            gesten.onTouchEvent(event)
            if (event.actionMasked == MotionEvent.ACTION_DOWN) parent?.requestDisallowInterceptTouchEvent(true)
            return super.onTouchEvent(event)
        }
    }

    /**
     * Rückfall-Bühne ohne 3D: Lichtring und weiches Bodenlicht, per Code gezeichnet (keine Bilddatei); darauf das
     * Fahrzeugbild ([FahrzeugBild], Rendering in Lackfarbe bzw. Foto) oder, solange keins da ist, die Silhouette.
     */
    class LichtRing(ctx: Context, private val ui: Ui) : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val r = RectF()
        private val silhouette = androidx.core.content.ContextCompat.getDrawable(ctx, R.drawable.ic_pn_auto_seite)?.mutate()
        var bild: android.graphics.Bitmap? = null
            set(v) { field = v; invalidate() }
        var laedt = false
            set(v) { if (v != field) { field = v; invalidate() } }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val cx = w / 2; val cy = h * 0.80f
            val rx = minOf(w * 0.30f, h * 1.1f); val ry = rx * 0.20f
            val licht = if (laedt) ui.p.lime else ui.p.aqua
            p.style = Paint.Style.FILL
            p.shader = RadialGradient(cx, cy, rx * 1.25f, intArrayOf(Farbe.alpha(licht, 70), Farbe.alpha(licht, 0)), floatArrayOf(0f, 1f), Shader.TileMode.CLAMP)
            c.save(); c.scale(1f, ry / rx, cx, cy); c.drawCircle(cx, cy, rx * 1.25f, p); c.restore()
            p.shader = null
            p.color = Farbe.alpha(Color.BLACK, 120)
            r.set(cx - rx, cy - ry, cx + rx, cy + ry); c.drawOval(r, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = ui.dpf(3f); p.color = licht
            c.drawOval(r, p)
            p.strokeWidth = ui.dpf(9f); p.color = Farbe.alpha(licht, 50)
            c.drawOval(r, p)
            p.style = Paint.Style.FILL; p.color = Color.WHITE   // volle Deckung für das Bild
            // Auto: Räder knapp unter der Ringmitte, so groß wie Ring und Höhe erlauben
            val oben = ui.dpf(26f); val boden = cy + ry * 0.35f
            val b = bild
            if (b != null && b.width > 0 && b.height > 0) {
                val s = minOf(rx * 1.8f / b.width, (boden - oben) / b.height)
                val bw = b.width * s; val bh = b.height * s
                r.set(cx - bw / 2, boden - bh, cx + bw / 2, boden)
                c.drawBitmap(b, null, r, p)
            } else silhouette?.let { d ->
                val bh = (boden - oben) * 0.6f; val bw = bh * 2.2f
                d.setBounds((cx - bw / 2).toInt(), (boden - bh).toInt(), (cx + bw / 2).toInt(), boden.toInt())
                d.setTint(Farbe.alpha(ui.p.onSurface, 160)); d.draw(c)
            }
        }
    }
}
