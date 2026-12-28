package at.greenchili.panoptes.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 0.1.43.52 Vorlage „Fahrt 3D“: füllt eine ganze Seite des Launchers. Regeln und Datenherkunft in [Fahrt3d].
 *
 * Die Bilder (Straße, Karte, 3D-Auto) zeichnet die Panoptes-Seite `launcher-fahrt.html` in einem WebView; alle Texte, Zahlen
 * und Knöpfe liegen als Android-Ansichten darüber. Stirbt der Renderer, fehlt Speicher oder WebGL, bleibt die einfache
 * Skizze ([FahrtSkizze]) und alles andere läuft weiter. Keine Brücke von der Seite in den Launcher; keine Fahrzeugbefehle
 * außer der vorhandenen Klima-Leiste.
 *
 * Ruhe: Die Fahrt-Abfrage läuft nur in der Fahransicht, sichtbar und bei wachem Bildschirm. Beim Parken wird einmal gefragt,
 * danach steht alles still.
 */
class FahrtAnsicht(private val a: MainActivity) {
    /** Diese Seite ist gerade zu sehen (ersetzt Statusleiste, Kacheln und Dock). */
    var offen = false
        private set

    private var web: WebView? = null
    private var url: String? = null
    private var bereit = false
    private var fehlerFuer: String? = null
    private var renderTot = 0
    private var gesendet: String? = null
    private var formBeiSeite = 0L
    private var seitenstand: Fahrt3d.Seitenstand? = null

    private var stand: FahrtStand? = null
    private var linieFuer = 0L
    private var linie = DoubleArray(0)
    private var fragt = false
    private var ruht = true
    private val wechsel = Fahrt3d.Wechsel()

    private var wurzel: FrameLayout? = null
    private var teile: Teile? = null
    private var bildFuer: String? = null

    private val ui get() = a.ui
    private val fahren get() = wechsel.ansicht == Fahrt3d.FAHREN

    private val takt = object : Runnable {
        override fun run() {
            a.main.removeCallbacks(this)
            if (!sichtbar()) return
            abfragen()
            Fahrt3d.taktMs(wechsel.ansicht, true, tempoJetzt())?.let { a.main.postDelayed(this, it) }
        }
    }

    private fun sichtbar() = offen && !ruht
    private fun tempoJetzt() = Fahrt3d.tempo(stand, a.summary?.speedKmh, System.currentTimeMillis())

    // ==================== Lebenszyklus ====================

    /** Nach jedem Zeichnen einer Seite: gehört sie „Fahrt 3D“, den ganzen Bildschirm übernehmen, sonst freigeben. */
    fun anwenden() {
        (web?.parent as? ViewGroup)?.removeView(web)
        wurzel?.let { (it.parent as? ViewGroup)?.removeView(it) }
        wurzel = null; teile = null
        offen = !a.bearbeiten && !a.isInMultiWindowMode && Fahrt3d.seiteGefuellt(a.layout.seiten[a.seite])
        if (!a.isInMultiWindowMode) a.spalteAnsicht.visibility = if (offen) View.GONE else View.VISIBLE
        if (!offen) { a.main.removeCallbacks(takt); webPause(true); return }
        a.videoStopp()
        ansichtPruefen()
        val w = bauen()
        a.root.addView(w, a.root.indexOfChild(a.spalteAnsicht) + 1, FrameLayout.LayoutParams(-1, -1))
        wurzel = w
        a.reg { if (ansichtPruefen()) ansichtZeigen(true); dreiD(); zeichnen(); if (stand == null && a.online) abfragen() }
        ansichtZeigen(false)
        if (!ruht) { webPause(false); a.main.post(takt) }
    }

    /** Launcher verdeckt, Bildschirm oder Zündung aus: keine Abfrage, kein Bild. */
    fun ruhen(an: Boolean) {
        ruht = an
        if (an) { a.main.removeCallbacks(takt); webPause(true) }
        else if (offen) { webPause(false); a.main.post(takt) }
    }

    private fun webPause(an: Boolean) {
        val w = web ?: return
        if (an) { w.evaluateJavascript("window.fahrt&&window.fahrt.pause(true)", null); w.onPause() }
        else { w.onResume(); w.evaluateJavascript("window.fahrt&&window.fahrt.pause(false)", null) }
    }

    fun weg() {
        a.main.removeCallbacks(takt)
        (web?.parent as? ViewGroup)?.removeView(web)
        web?.destroy(); webVergessen()
    }

    private fun webVergessen() { web = null; url = null; bereit = false; gesendet = null; formBeiSeite = 0L; seitenstand = null }

    // ==================== Daten ====================

    private fun abfragen() {
        if (fragt || !KernVerbindung.verfuegbar()) { zeichnen(); return }
        fragt = true
        val bekannt = Fahrt3d.bekannt(stand)
        a.io.execute {
            val t = a.client.fahrt(bekannt)
            a.main.post {
                fragt = false
                // Unlesbar oder nicht erreichbar: der alte Stand bleibt und altert von selbst aus
                Fahrt3d.lesen(t, stand, System.currentTimeMillis())?.let { stand = it }
                if (offen) { if (ansichtPruefen()) ansichtZeigen(true); senden(); zeichnen() }
            }
        }
    }

    private fun ansichtPruefen(): Boolean {
        val s = a.summary
        val war = wechsel.ansicht
        val neu = wechsel.melde(auto(a), prefs(a).getString(Fahrt3d.KEY_ANSICHT, null), s?.gear, s?.acc, s?.charging?.active, tempoJetzt(), System.currentTimeMillis())
        if (neu && war == Fahrt3d.PARKEN && sichtbar()) a.main.post(takt)
        return neu
    }

    private fun senden(auchRuhend: Boolean = false) {
        val w = web ?: return
        if (!bereit || (ruht && !auchRuhend)) return
        val jetzt = System.currentTimeMillis()
        val r = stand?.route
        val z = Fahrt3d.nachricht(wechsel.ansicht, stand, Fahrt3d.farben(ui.p), DOCK, r?.form != null && r.id != formBeiSeite, jetzt)
        val neu = z != gesendet
        if (neu) {
            gesendet = z
            // Die Seite kann die Linie erst mit einer Position verorten; vorher gilt sie als nicht angekommen
            if (fahren) formBeiSeite = Fahrt3d.linieBeiSeite(stand, formBeiSeite, jetzt)
        }
        w.evaluateJavascript("window.fahrt&&(" + (if (neu) "window.fahrt.zustand($z)," else "") + "window.fahrt.lese())") { roh ->
            Fahrt3d.seitenstand(roh)?.let { if (it != seitenstand) { seitenstand = it; zeichnen() } }
        }
    }

    // ==================== 3D-Seite ====================

    @SuppressLint("SetJavaScriptEnabled")
    private fun dreiD() {
        val t = teile ?: return
        val s = a.summary
        val soll = Fahrt3d.url(s?.modelId, s?.farbe)
        if (!a.online && web == null || soll == fehlerFuer || RendererWache.aus(renderTot) || (web == null && !BuehnenKachel.speicherOk(a))) {
            if (soll == fehlerFuer) weg()
            ersatz(true); return
        }
        val w = web ?: WebView(a).also { neu ->
            web = neu
            neu.setBackgroundColor(ui.p.background)
            neu.settings.javaScriptEnabled = true
            neu.settings.allowFileAccess = false
            neu.settings.allowContentAccess = false
            neu.isVerticalScrollBarEnabled = false; neu.isHorizontalScrollBarEnabled = false
            neu.contentDescription = a.getString(R.string.buehne_drehen_hinweis)
            neu.webViewClient = object : WebViewClient() {
                override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                    renderTot++
                    (view?.parent as? ViewGroup)?.removeView(view)
                    if (view === web) webVergessen()
                    runCatching { view?.destroy() }
                    ersatz(true); zeichnen()
                    return true
                }
            }
            neu.webChromeClient = object : WebChromeClient() {
                override fun onReceivedTitle(view: WebView?, title: String?) {
                    if (view !== web) return
                    when (title) {
                        "bereit" -> { bereit = true; gesendet = null; formBeiSeite = 0L; if (ruht || !offen) webPause(true); senden(); ersatz(false) }
                        "fehler" -> { fehlerFuer = url; ersatz(true); view?.post { if (view === web) weg() } }
                    }
                }
            }
        }
        if (w.parent !== t.webFlaeche) { (w.parent as? ViewGroup)?.removeView(w); t.webFlaeche.addView(w, FrameLayout.LayoutParams(-1, -1)) }
        if (soll != url) {
            url = soll; bereit = false; gesendet = null; formBeiSeite = 0L; seitenstand = null
            w.loadUrl(soll)
        }
        ersatz(!bereit)
        senden()
    }

    private fun ersatz(an: Boolean) {
        val t = teile ?: return
        t.webFlaeche.visibility = if (an) View.INVISIBLE else View.VISIBLE
        t.skizze.visibility = if (an) View.VISIBLE else View.GONE
        autoBildZeigen()
    }

    /** Standbild des Autos: ohne 3D-Seite, oder wenn nur das Automodell nicht geladen werden konnte. */
    private fun autoBildZeigen() {
        val t = teile ?: return
        t.auto.visibility = if (t.skizze.visibility == View.VISIBLE || seitenstand?.auto == "fehler") View.VISIBLE else View.GONE
    }

    // ==================== Aufbau ====================

    private class Teile(val webFlaeche: FrameLayout, val skizze: FahrtSkizze, val auto: ImageView, val nennung: TextView,
                        val fahrt: View, val park: View) {
        val zeichner = ArrayList<(Long) -> Unit>()
    }

    /** Fläche in Anteilen des Bildschirms, damit Texte und die Bilder der Seite bei jeder Größe zusammenpassen. */
    private fun anteil(x: Float, y: Float, b: Float, h: Float): FrameLayout.LayoutParams {
        val m = a.resources.displayMetrics
        val breite = a.root.width.takeIf { it > 0 } ?: m.widthPixels
        val hoehe = a.root.height.takeIf { it > 0 } ?: m.heightPixels
        return FrameLayout.LayoutParams((breite * b).toInt(), (hoehe * h).toInt()).apply { leftMargin = (breite * x).toInt(); topMargin = (hoehe * y).toInt() }
    }

    private fun bauen(): FrameLayout {
        val w = FrameLayout(a).apply { setBackgroundColor(ui.p.background) }
        val skizze = FahrtSkizze(a, ui)
        val flaeche = FrameLayout(a)
        val auto = ImageView(a).apply { scaleType = ImageView.ScaleType.FIT_CENTER; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        val nennung = ui.leise("", 11f)
        val zeichner = ArrayList<(Long) -> Unit>()
        val fahrt = fahrtTexte(zeichner)
        val park = parkTexte(zeichner)
        w.addView(skizze, FrameLayout.LayoutParams(-1, -1))
        w.addView(flaeche, FrameLayout.LayoutParams(-1, -1))
        w.addView(auto)
        w.addView(fahrt, FrameLayout.LayoutParams(-1, -1).apply { bottomMargin = ui.dp(DOCK) })
        w.addView(park, FrameLayout.LayoutParams(-1, -1).apply { bottomMargin = ui.dp(DOCK) })
        w.addView(kopf(zeichner), FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        w.addView(nennung, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { bottomMargin = ui.dp(DOCK + 4); marginEnd = ui.dp(RAND) })
        w.addView(leiste(), FrameLayout.LayoutParams(-1, ui.dp(DOCK), Gravity.BOTTOM))
        teile = Teile(flaeche, skizze, auto, nennung, fahrt, park).also { it.zeichner += zeichner }
        bildFuer = null
        autoBildLaden()
        return w
    }

    private fun ansichtZeigen(weich: Boolean) {
        val t = teile ?: return
        val an = if (fahren) t.fahrt else t.park
        (if (fahren) t.park else t.fahrt).visibility = View.GONE
        an.visibility = View.VISIBLE
        val ms = if (weich) Bewegung.dauer(a, Bewegung.MITTEL) else 0L
        if (ms > 0) { an.alpha = 0f; an.animate().alpha(1f).setDuration(ms).start() } else an.alpha = 1f
        t.auto.layoutParams = if (fahren) anteil(0.46f, 0.13f, 0.46f, 0.40f) else anteil(0.08f, 0.13f, 0.62f, 0.48f)
        t.skizze.fahren = fahren
        if (ruht && bereit) {
            // Zündung aus gleich nach dem Einparken: die Seite noch einmal kurz wecken, damit das Parkbild steht, dann wieder still
            webPause(false); senden(auchRuhend = true)
            a.main.postDelayed({ if (ruht) webPause(true) }, NACHZIEHEN_MS)
        } else senden()
        zeichnen()
    }

    private fun autoBildLaden() {
        val t = teile ?: return
        val m = a.summary?.modelId
        val k = m + "|" + a.summary?.farbe
        if (k == bildFuer) return
        bildFuer = k
        t.auto.setImageDrawable(androidx.core.content.ContextCompat.getDrawable(a, R.drawable.ic_pn_auto_seite)?.mutate()?.also { it.setTint(Farbe.alpha(ui.p.onSurface, 60)) })
        if (m == null) return
        val fertig: (Bitmap?) -> Unit = { b -> if (b != null && teile === t) t.auto.setImageBitmap(b) }
        if (FahrzeugBild.hat(a, m)) FahrzeugBild.holen(a, m, FahrzeugStart.lack(a.summary?.farbe, ui.p), fertig)
        else if (FahrzeugBild.hatFoto(a, m)) FahrzeugBild.fotoHolen(a, m, fertig)
    }

    private fun autoNennung(): String? {
        val m = a.summary?.modelId ?: return null
        // Steht das Auto aus der 3D-Seite da, gilt dessen Urheber, sonst der des Launcher-Bilds (siehe autoBildZeigen)
        val bildDa = teile?.auto?.visibility == View.VISIBLE
        val roh = if (FahrzeugBild.hat(a, m)) (if (bildDa) FahrzeugBild.namensnennung(a, m) else FahrzeugBild.nennung3d(a, m)) else FahrzeugBild.fotoNennung(a, m)
        return roh?.let { Namensnennung.lokal(a, it) }
    }

    private fun spalte(ausrichtung: Int = Gravity.START) = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; gravity = ausrichtung }
    private fun zeile(ausrichtung: Int = Gravity.CENTER_VERTICAL) = LinearLayout(a).apply { gravity = ausrichtung }

    /** Oben rechts (beim Parken über die ganze Breite): Uhr, Datum, Außentemperatur, WLAN und Bluetooth nur wenn an. */
    private fun kopf(z: MutableList<(Long) -> Unit>): View {
        val r = zeile().apply { setPadding(0, ui.dp(16), ui.dp(RAND), 0) }
        val luecke = View(a); r.addView(luecke, LinearLayout.LayoutParams(0, 1))
        val uhr = ui.zahl("", 30f).apply { isSingleLine = true }; r.addView(uhr, ui.lp(rechts = 14))
        val datum = ui.leise("", 16f).apply { maxLines = 1 }; r.addView(datum)
        r.addView(View(a), ui.lp(0, 1, 1f))
        val wlan = ui.icon(R.drawable.ic_pn_wifi, ui.p.onSurfaceVariant, 20); r.addView(wlan, ui.lp(ui.dp(20), ui.dp(20), rechts = 14))
        val bt = ui.icon(R.drawable.ic_pn_bt, ui.p.onSurfaceVariant, 20); r.addView(bt, ui.lp(ui.dp(20), ui.dp(20), rechts = 18))
        val alt = ui.text("", 15f, 700, ui.p.warning).apply { maxLines = 1 }; r.addView(alt, ui.lp(rechts = 14))
        r.addView(ui.icon(R.drawable.ic_pn_thermo, ui.p.onSurfaceVariant, 20), ui.lp(ui.dp(20), ui.dp(20), rechts = 6))
        val temp = ui.zahl("", 20f).apply { isSingleLine = true }; r.addView(temp)
        val tagFormat = SimpleDateFormat(android.text.format.DateFormat.getBestDateTimePattern(Locale.getDefault(), "EEEdMMMM"), Locale.getDefault())
        z += { jetzt ->
            val links = if (fahren) Math.round(a.resources.displayMetrics.widthPixels * (STREIFEN + 0.02f)) else ui.dp(RAND)
            if (luecke.layoutParams.width != links) { luecke.layoutParams.width = links; luecke.requestLayout() }
            uhr.setze(uhrzeit(jetzt)); datum.setze(tagFormat.format(Date(jetzt)))
            temp.setze(a.summary?.aussenC?.let { "${Math.round(it)}°" } ?: LeerWert.STRICH)
            wlan.zeigen(a.wlanAn()); bt.zeigen(a.btAn() == true)
            alt.setze(a.frische.hinweis(a, a.online, jetzt)); alt.zeigen(alt.text.isNotEmpty())
        }
        return r
    }

    private fun uhrzeit(ms: Long) = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(ms))

    // ---------- Fahransicht ----------

    private fun fahrtTexte(z: MutableList<(Long) -> Unit>): View {
        val f = FrameLayout(a)
        val m = a.resources.displayMetrics
        val streifen = FrameLayout(a)
        f.addView(streifen, FrameLayout.LayoutParams((m.widthPixels * STREIFEN).toInt(), -1))

        // Links oben: Straße, Pfeil mit Entfernung, Anweisung
        val links = spalte()
        val strasse = ui.text("", 17f, 700).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        links.addView(strasse, ui.lp(-1, -2))
        val weg = zeile()
        val pfeil = ImageView(a).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        weg.addView(pfeil, ui.lp(ui.dp(64), ui.dp(64), rechts = 12))
        val strecke = ui.zahl("", 38f).apply { isSingleLine = true }; weg.addView(strecke)
        links.addView(weg, ui.lp(-1, -2, oben = 8))
        val anweisung = ui.text("", 17f, 600).apply { maxLines = 3; ellipsize = android.text.TextUtils.TruncateAt.END }
        links.addView(anweisung, ui.lp(-1, -2, oben = 6))
        val zusatz = ui.leise("", 14f).apply { maxLines = 2 }
        links.addView(zusatz, ui.lp(-1, -2, oben = 2))
        streifen.addView(links, FrameLayout.LayoutParams(-1, -2).apply { leftMargin = ui.dp(RAND); topMargin = ui.dp(20); rightMargin = ui.dp(140) })
        links.setOnClickListener { if (stand?.route != null || stand?.fuehrung != null) a.naviFuehrungFeld() }   // 0.1.43.64: dort auch „Beenden“ und „Große Karte“

        // Rechts am Streifen: Tempo groß, darunter das Schild
        val rechts = spalte(Gravity.END)
        val tempo = ui.zahl(LeerWert.STRICH, 58f).apply { isSingleLine = true }
        rechts.addView(tempo, ui.lp())
        rechts.addView(ui.leise(a.getString(R.string.fahrt3d_kmh), 15f), ui.lp())
        val schild = Tempolimit.schild(a, ui, 56)
        rechts.addView(schild, ui.lp(ui.dp(56), ui.dp(56), oben = 10))
        streifen.addView(rechts, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.TOP).apply { topMargin = ui.dp(14); rightMargin = ui.dp(14) })

        // Links unten: Karte näher / weiter (mindestens 64 dp große Tippflächen)
        val lupe = spalte()
        fun knopf(res: Int, text: Int, d: Int) = FrameLayout(a).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Farbe.alpha(ui.p.surface, 215)); setStroke(ui.dp(1), Farbe.alpha(ui.p.onSurface, 38)) }
            addView(ui.icon(res, ui.p.onSurface, 26), FrameLayout.LayoutParams(ui.dp(26), ui.dp(26), Gravity.CENTER))
            contentDescription = a.getString(text); isClickable = true; foreground = ui.welle()
            setOnClickListener { web?.evaluateJavascript("window.fahrt&&window.fahrt.zoom($d)", null) }
        }
        lupe.addView(knopf(R.drawable.ic_pn_plus, R.string.fahrt3d_naeher, 1), ui.lp(ui.bd(Mass.TIPPFLAECHE), ui.bd(Mass.TIPPFLAECHE)))
        lupe.addView(knopf(R.drawable.ic_pn_minus, R.string.fahrt3d_weiter, -1), ui.lp(ui.bd(Mass.TIPPFLAECHE), ui.bd(Mass.TIPPFLAECHE), oben = 10))
        streifen.addView(lupe, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply { leftMargin = ui.dp(16); bottomMargin = ui.dp(12) })

        // Neben dem Auto: Reichweite und Akku
        val akku = spalte()
        akkuBlock(akku, z, 34f)
        f.addView(akku, anteil(STREIFEN + 0.02f, 0.14f, 0.12f, 0.26f))

        // Über der Karte: Ankunft bzw. der Weg zur Navigation
        val ankunft = spalte()
        ankunft.addView(ui.titel(a.getString(R.string.fahrt3d_ankunft)))
        val zeit = ui.zahl(LeerWert.STRICH, 38f).apply { isSingleLine = true }; ankunft.addView(zeit, ui.lp(oben = 4))
        val rest = ui.text("", 17f, 600).apply { maxLines = 1 }; ankunft.addView(rest, ui.lp(oben = 4))
        val ziel = ui.leise("", 14f).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }; ankunft.addView(ziel, ui.lp(oben = 2))
        val unten = FrameLayout.LayoutParams((m.widthPixels * 0.24f).toInt(), -2, Gravity.BOTTOM or Gravity.START)
            .apply { leftMargin = (m.widthPixels * (STREIFEN + 0.02f)).toInt(); bottomMargin = ui.dp(14) }
        f.addView(ankunft, unten)
        val ohne = naviKnopf()
        f.addView(ohne, FrameLayout.LayoutParams(-2, ui.bd(Mass.TIPPFLAECHE), Gravity.BOTTOM or Gravity.START).apply { leftMargin = unten.leftMargin; bottomMargin = ui.dp(14) })
        val karte = ui.leise("", 15f).apply { gravity = Gravity.END; maxLines = 2 }
        f.addView(karte, FrameLayout.LayoutParams((m.widthPixels * 0.30f).toInt(), -2, Gravity.BOTTOM or Gravity.END).apply { rightMargin = ui.dp(RAND); bottomMargin = ui.dp(28) })

        var pfeilFuer = -1
        z += { jetzt ->
            val s = stand; val h = Fahrt3d.hinweis(s, jetzt); val r = s?.route
            val man = r?.manoever?.takeIf { h == Fahrt3d.Hinweis.ANWEISUNG }
            strasse.setze(seitenstand?.strasse?.takeIf { h != Fahrt3d.Hinweis.OHNE_POSITION && bereit }.orEmpty()); strasse.zeigen(strasse.text.isNotEmpty())
            weg.zeigen(man != null)
            if (man != null) {
                val p = Fahrt3d.pfeil(man.typ)
                pfeil.zeigen(p != null)
                if (man.typ != pfeilFuer) {
                    pfeilFuer = man.typ
                    if (p != null) { pfeil.setImageDrawable(androidx.core.content.ContextCompat.getDrawable(a, p.first)?.mutate()?.also { it.setTint(ui.p.lime) }); pfeil.scaleX = if (p.second) -1f else 1f }
                }
                strecke.setze(Fahrt3d.strecke(man.distM))
            }
            anweisung.setze(when (h) {
                Fahrt3d.Hinweis.ANWEISUNG -> Fahrt3d.anweisung(r)
                Fahrt3d.Hinweis.ABSEITS -> a.getString(R.string.fahrt3d_abseits)
                Fahrt3d.Hinweis.ANGEKOMMEN -> a.getString(R.string.fahrt3d_angekommen)
                Fahrt3d.Hinweis.OHNE_POSITION -> a.getString(R.string.fahrt3d_position)
                Fahrt3d.Hinweis.OHNE_ROUTE -> if (s?.fuehrung != null) a.getString(NaviZiel.meldung(s, jetzt) ?: R.string.navi_rechnet) else ""
            })
            anweisung.zeigen(anweisung.text.isNotEmpty())
            zusatz.setze(if (h == Fahrt3d.Hinweis.ABSEITS) a.getString(NaviZiel.meldung(s, jetzt)?.takeIf { it != R.string.fahrt3d_abseits } ?: R.string.fahrt3d_abseits_text) else ""); zusatz.zeigen(zusatz.text.isNotEmpty())

            val v = Fahrt3d.tempo(s, a.summary?.speedKmh, jetzt)
            val limit = Fahrt3d.limit(s, Tempolimit.anzeige(a.summary?.tempolimit, a.online), jetzt)
            tempo.setze(v?.let { Math.round(it).toString() } ?: LeerWert.STRICH)
            if (v != null) tempo.setTextColor(if (Tempolimit.ueber(v, limit)) ui.p.danger else ui.p.onSurface)
            schild.zeigen(limit != null)
            if (limit != null) { schild.setze(limit.toString()); schild.contentDescription = a.getString(R.string.tempolimit_beschreibung, limit) }

            val mitRest = r != null && (h == Fahrt3d.Hinweis.ANWEISUNG)
            ankunft.zeigen(mitRest); ohne.zeigen(r == null && s?.fuehrung == null)
            if (mitRest) {
                zeit.setze(r!!.restS?.let { uhrzeit(jetzt + (it * 1000).toLong()) } ?: LeerWert.STRICH)
                rest.setze(restText(r)); ziel.setze(r.ziel.orEmpty()); ziel.zeigen(r.ziel != null)
            }
            karte.setze(when {
                !bereit -> if (web == null) a.getString(R.string.fahrt3d_einfach) else ""
                s?.karte == "keine" -> a.getString(R.string.fahrt3d_karte_keine)
                h == Fahrt3d.Hinweis.OHNE_POSITION -> ""
                seitenstand?.karte == "fehler" -> a.getString(R.string.fahrt3d_karte_fehler)
                seitenstand?.karte == "laedt" -> a.getString(R.string.fahrt3d_karte_laedt)
                else -> ""
            })
            lupe.zeigen(bereit && s?.karte != "keine")
        }
        return f
    }

    private fun restText(r: FahrtRouteStand): String = listOfNotNull(
        Fahrt3d.restzeit(r.restS)?.let { (h, min) -> if (h > 0) a.getString(R.string.fahrt3d_std, h.toString(), min.toString()) else a.getString(R.string.fahrt3d_min, min.toString()) },
        r.restM?.let { Fahrt3d.strecke(it) }).joinToString(" · ").ifEmpty { LeerWert.STRICH }

    /** Reichweite groß, darunter Akkubalken und Prozent; grün beim Laden. */
    private fun akkuBlock(c: LinearLayout, z: MutableList<(Long) -> Unit>, sp: Float) {
        val reihe = zeile(Gravity.BOTTOM)
        val km = ui.zahl(LeerWert.STRICH, sp).apply { isSingleLine = true }; reihe.addView(km)
        reihe.addView(ui.leise("km", 16f).apply { setPadding(ui.dp(5), 0, 0, 0) })
        c.addView(reihe)
        val balken = AkkuBalken(a, ui)
        c.addView(balken, ui.lp(-1, ui.dp(8), oben = 10))
        val text = ui.leise("", 14f).apply { maxLines = 1 }
        c.addView(text, ui.lp(oben = 6))
        z += { _ ->
            val s = a.summary; val laedt = s?.charging?.active == true
            km.setze(s?.rangeKm?.takeIf { it in 0.0..2000.0 }?.let { a.nf.format(it) } ?: LeerWert.STRICH)
            balken.setze(s?.socPct, laedt)
            text.setze(a.getString(R.string.fahrt3d_akku, s?.socPct?.let { Math.round(it).toString() } ?: LeerWert.STRICH) +
                if (laedt) " · " + a.getString(R.string.fahrt3d_ladung) + (s?.charging?.kw?.let { " " + a.nf1.format(it) + " kW" } ?: "") else "")
        }
    }

    /** CarPlay / Android Auto, sonst die Navigation: ein großer, ruhiger Knopf. */
    private fun naviKnopf(): View {
        val p = a.projektionSichtbar().firstOrNull()
        return zeile(Gravity.CENTER).apply {
            setPadding(ui.dp(20), 0, ui.dp(24), 0)
            background = GradientDrawable().apply { cornerRadius = ui.radius(Mass.RADIUS_RUND); setColor(Farbe.alpha(ui.p.surface, 225)); setStroke(ui.dp(1), Farbe.alpha(ui.p.aqua, 130)) }
            addView(ui.icon(if (p != null) R.drawable.ic_pn_play else R.drawable.ic_pn_nav, ui.p.aqua, 24), ui.lp(ui.dp(24), ui.dp(24), rechts = 12))
            addView(ui.text(a.getString(naviText(p)), 17f, 700).apply { maxLines = 1 })
            isClickable = true; foreground = ui.welle(); setOnClickListener { naviOeffnen(p) }
        }
    }

    private fun naviText(p: String?) = when (p) { null -> R.string.fahrt3d_navi; Raster.CARPLAY -> R.string.fahrt3d_carplay; else -> R.string.fahrt3d_androidauto }
    private fun naviOeffnen(p: String?) { if (p != null) a.starteProjektion(p) else if (a.panoptesFuehrt()) a.naviFeld() else a.starteNavi() }

    // ---------- Parkansicht ----------

    private fun parkTexte(z: MutableList<(Long) -> Unit>): View {
        val f = FrameLayout(a)
        val rechts = spalte()
        val name = ui.text("", 18f, 600, ui.leiseFarbe).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        rechts.addView(name)
        val block = spalte(); rechts.addView(block, ui.lp(-1, -2, oben = 6))
        akkuBlock(block, z, 60f)
        f.addView(rechts, anteil(0.72f, 0.20f, 0.25f, 0.42f))

        val karten = zeile()
        fun karte(rechtsRand: Int, inhalt: LinearLayout.() -> Unit) = spalte().apply {
            background = ui.glas(Mass.RADIUS_GROSS); setPadding(ui.dp(20), ui.dp(16), ui.dp(16), ui.dp(12)); inhalt()
            karten.addView(this, ui.lp(0, -1, 1f, rechts = rechtsRand))
        }
        fun eineZeile(sp: Float, gewicht: Int) = ui.text("", sp, gewicht).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }

        // Navigation: laufende Panoptes-Route oder der Weg zu CarPlay
        karte(14) {
            val p = a.projektionSichtbar().firstOrNull()
            addView(ui.titel(a.getString(R.string.widget_navi)))
            val gross = eineZeile(19f, 700); addView(gross, ui.lp(-1, -2, oben = 10))
            val klein = ui.leise("", 14f).apply { maxLines = 2 }; addView(klein, ui.lp(-1, -2, oben = 3))
            addView(View(a), ui.lp(-1, 0, 1f))
            val los = ui.text("", 16f, 700, ui.p.aqua).apply { maxLines = 1; gravity = Gravity.CENTER_VERTICAL }; addView(los, ui.lp(-1, ui.dp(28)))
            isClickable = true; foreground = ui.welle()
            setOnClickListener { if (stand?.route != null || stand?.fuehrung != null) a.naviFuehrungFeld() else naviOeffnen(p) }
            z += { _ ->
                val r = stand?.route?.takeIf { it.status != "angekommen" }
                gross.setze(if (r != null) r.ziel ?: restText(r) else a.getString(R.string.fahrt3d_ohne_route))
                klein.setze(if (r != null) (if (r.ziel != null) restText(r) else "") else if (p == Raster.CARPLAY) a.getString(R.string.fahrt3d_carplay_hinweis) else "")
                los.setze(a.getString(if (r != null) R.string.fahrt3d_navi else naviText(p)))
            }
        }
        // Musik
        karte(14) {
            val oben = zeile()
            val cover = ImageView(a).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true; outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
                background = GradientDrawable().apply { cornerRadius = ui.radius(Mass.RADIUS_KLEIN); setColor(Farbe.alpha(ui.p.onSurface, 20)) }
            }
            oben.addView(cover, ui.lp(ui.dp(56), ui.dp(56), rechts = 14))
            val t = spalte()
            t.addView(ui.titel(a.getString(R.string.widget_musik)))
            val titel = eineZeile(18f, 700); t.addView(titel, ui.lp(-1, -2, oben = 4))
            val wer = ui.leise("", 14f).apply { maxLines = 1 }; t.addView(wer, ui.lp(-1, -2))
            oben.addView(t, ui.lp(0, -2, 1f)); addView(oben, ui.lp(-1, -2))
            addView(View(a), ui.lp(-1, 0, 1f))
            val tasten = zeile(Gravity.CENTER)
            fun taste(res: Int, text: Int, code: Int, i: Int) = FrameLayout(a).apply {
                val bild = ui.icon(res, ui.p.onSurface, i); addView(bild, FrameLayout.LayoutParams(ui.dp(i), ui.dp(i), Gravity.CENTER)); tag = bild
                contentDescription = a.getString(text); isClickable = true; foreground = ui.welle(); setOnClickListener { a.medienTaste(code) }
                tasten.addView(this, ui.lp(0, ui.bd(Mass.TIPPFLAECHE), 1f))
            }
            taste(R.drawable.ic_pn_prev, R.string.musik_zurueck, KeyEvent.KEYCODE_MEDIA_PREVIOUS, 26)
            val spiel = taste(R.drawable.ic_pn_play, R.string.musik_pause, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 32).tag as ImageView
            taste(R.drawable.ic_pn_next, R.string.musik_weiter, KeyEvent.KEYCODE_MEDIA_NEXT, 26)
            addView(tasten, ui.lp(-1, -2))
            var gezeigt: Any? = null; var spielte: Boolean? = null
            z += { _ ->
                val m = a.medien
                titel.setze(m?.titel ?: a.getString(R.string.fahrt3d_keine_musik)); wer.setze(m?.kuenstler ?: m?.let { a.appName(it.paket) }.orEmpty()); wer.zeigen(wer.text.isNotEmpty())
                val b: Any? = m?.cover ?: m?.paket?.let { a.appsNachPaket[it]?.icon }
                if (b !== gezeigt || b == null) {
                    gezeigt = b
                    when (b) { is Bitmap -> cover.setImageBitmap(b); is android.graphics.drawable.Drawable -> cover.setImageDrawable(b)
                        else -> if (cover.drawable == null) cover.setImageDrawable(notenBild()) }
                }
                if (m?.spielt != spielte) { spielte = m?.spielt
                    spiel.setImageDrawable(androidx.core.content.ContextCompat.getDrawable(a, if (spielte == true) R.drawable.ic_pn_pause else R.drawable.ic_pn_play)?.mutate()?.also { it.setTint(ui.p.onSurface) }) }
            }
        }
        // Letzte Fahrt: nur die drei Werte, die der Kern liefert (keine erfundene Kurve)
        karte(0) {
            addView(ui.titel(a.getString(R.string.fahrt3d_letzte)))
            val reihe = zeile(Gravity.BOTTOM)
            val km = ui.zahl("", 34f).apply { isSingleLine = true }; reihe.addView(km)
            val kmText = ui.leise("km", 16f).apply { setPadding(ui.dp(5), 0, 0, 0) }; reihe.addView(kmText)
            addView(reihe, ui.lp(-1, -2, oben = 12))
            val leer = ui.text(a.getString(R.string.fahrt3d_keine_fahrt), 19f, 700); addView(leer, ui.lp(-1, -2, oben = 10))
            addView(View(a), ui.lp(-1, 0, 1f))
            val rest = eineZeile(16f, 600); addView(rest, ui.lp(-1, ui.dp(28)))
            z += { _ ->
                val h = a.cachedHistory
                val da = h.lastTripKm != null
                reihe.zeigen(da); leer.zeigen(!da)
                km.setze(h.lastTripKm?.let { a.nf1.format(it) }.orEmpty())
                rest.setze(if (!da) "" else listOfNotNull(h.lastTripMin?.let { a.getString(R.string.fahrt3d_min, Math.round(it).toString()) },
                    h.lastTripWhPerKm?.takeIf { it > 0 }?.let { a.getString(R.string.fahrt3d_verbrauch, a.nf1.format(it / 10)) }).joinToString(" · "))
            }
        }
        f.addView(karten, FrameLayout.LayoutParams(-1, ui.dp(168), Gravity.BOTTOM).apply { leftMargin = ui.dp(RAND); rightMargin = ui.dp(RAND); bottomMargin = ui.dp(26) })
        return f
    }

    private fun notenBild() = android.graphics.drawable.InsetDrawable(
        androidx.core.content.ContextCompat.getDrawable(a, R.drawable.ic_pn_music)?.mutate()?.also { it.setTint(ui.leiseFarbe) }, ui.dp(15))

    // ---------- Schmale Leiste unten ----------

    private fun leiste(): View {
        val z = zeile().apply { setPadding(ui.dp(12), 0, ui.dp(RAND), ui.dp(6)) }
        fun knopf(res: Int, text: String, farbe: Int = ui.p.onSurface, f: () -> Unit) = z.addView(FrameLayout(a).apply {
            addView(ui.icon(res, farbe, 28), FrameLayout.LayoutParams(ui.dp(28), ui.dp(28), Gravity.CENTER))
            contentDescription = text; isClickable = true; foreground = ui.welle(); setOnClickListener { f() }
        }, ui.lp(ui.bd(72), -1))
        knopf(R.drawable.ic_pn_home, a.getString(R.string.byd_home)) { a.zumBydStart() }
        knopf(R.drawable.ic_pn_apps, a.getString(R.string.reiter_apps)) { a.schublade(null) }
        if (!KernVerbindung.ohnePanoptes()) knopf(R.drawable.ic_pn_nav, a.getString(R.string.widget_navi)) { a.naviFeld() }   // 0.1.43.64: auch neben CarPlay erreichbar
        knopf(R.drawable.ic_pn_settings, a.getString(R.string.reiter_einstellungen)) { a.einstellungen() }
        if (a.layout.seiten.size > 1) knopf(R.drawable.ic_pn_seiten, a.getString(R.string.fahrt3d_seiten)) { a.seite = (a.seite + 1) % a.layout.seiten.size; a.zeichneSeite(1) }
        if (!auto(a)) knopf(if (fahren) R.drawable.ic_pn_car else R.drawable.ic_pn_map, a.getString(if (fahren) R.string.fahrt3d_zu_parken else R.string.fahrt3d_zu_fahren)) {
            prefs(a).edit().putString(Fahrt3d.KEY_ANSICHT, if (fahren) Fahrt3d.PARKEN else Fahrt3d.FAHREN).apply(); a.zeichneSeite()
        }
        // „Tacho wieder normal“ bleibt auch hier erreichbar, sobald am Fahrerdisplay etwas läuft
        val tacho = ui.act(R.drawable.ic_pn_status, a.getString(R.string.tacho_normal)) { a.tachoNormal() }.apply {
            orientation = LinearLayout.HORIZONTAL; (getChildAt(1) as? TextView)?.setPadding(ui.dp(8), 0, 0, 0)
        }
        z.addView(tacho, ui.lp(-2, ui.bd(Mass.TIPPFLAECHE)))
        a.reg { tacho.zeigen(a.summary?.tachoAktiv == true) }
        z.addView(View(a), ui.lp(0, 1, 1f))
        if (a.layout.zeigeKlima && !KernVerbindung.ohnePanoptes()) {
            val breite = Math.round(a.resources.displayMetrics.widthPixels / a.resources.displayMetrics.density)
            val kompakt = 6 * 72 * ui.bedien + 230 + DockPlatz.klimaBreite(ui.bedien, false) + 14 > breite
            z.addView(a.leisteAlsKachel { a.klimaLeiste(kompakt) }, ui.lp(-2, ui.bd(66)))
        }
        return z
    }

    // ==================== Texte ====================

    private fun zeichnen() {
        val t = teile ?: return
        val jetzt = System.currentTimeMillis()
        autoBildLaden(); autoBildZeigen()
        val s = stand
        val karte = if (fahren && s != null && (bereit || s.route != null)) Fahrt3d.nennung(s.karte) else null
        t.nennung.setze(listOfNotNull(autoNennung(), karte).joinToString("  ·  "))
        if (t.skizze.visibility == View.VISIBLE) {
            val r = s?.route
            if (r?.form == null) { linie = DoubleArray(0); linieFuer = 0L } else if (linieFuer != r.id) { linie = Fahrt3d.linie(r.form); linieFuer = r.id }
            if (Fahrt3d.positionDa(s, jetzt)) t.skizze.setze(linie, s!!.lat!!, s.lng!!, s.kurs) else t.skizze.leer()
        }
        t.zeichner.forEach { it(jetzt) }
    }

    /** Text nur bei Änderung setzen (sonst misst Android jede Sekunde alles neu). */
    private fun TextView.setze(neu: String) { if (text.toString() != neu) text = neu }
    private fun View.zeigen(an: Boolean) { val v = if (an) View.VISIBLE else View.GONE; if (visibility != v) visibility = v }

    companion object {
        /** Höhe der schmalen Leiste und Seitenrand in dp; Breite des Straßenstreifens wie in launcher-fahrt.js. */
        const val DOCK = 76
        const val RAND = 24
        const val STREIFEN = 0.36f
        const val NACHZIEHEN_MS = 1_500L

        private fun prefs(ctx: Context) = ctx.getSharedPreferences(MainActivity.PREFS, Context.MODE_PRIVATE)
        /** Selbst zwischen Fahren und Parken wechseln (ab Werk an, gilt nur in dieser Vorlage). */
        fun auto(ctx: Context): Boolean = prefs(ctx).getBoolean(Fahrt3d.KEY_AUTO, true)
        fun autoSetzen(ctx: Context, an: Boolean) = prefs(ctx).edit().putBoolean(Fahrt3d.KEY_AUTO, an).apply()
    }
}
