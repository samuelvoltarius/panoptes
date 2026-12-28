package at.greenchili.panoptes.launcher

import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.Executors

/*
 * 0.1.43.64 Navigieren im Launcher (28.12.2026): Zielwahl, Vorschau und laufende Führung. Regeln in [NaviZiel]; gerechnet
 * und geführt wird in Panoptes, der Launcher bleibt vorne. Eine selbst gewählte Navi-App gilt unverändert weiter.
 */

/** Eigener Faden: ein Ladeplan darf bis zu zwei Minuten rechnen und hält sonst alle anderen Abfragen auf. */
private val naviIo by lazy { Executors.newCachedThreadPool { r -> Thread(r, "Navi").apply { isDaemon = true } } }

/** Panoptes führt selbst, solange weder im Launcher noch am Tacho eine Navi-App gewählt ist. */
internal fun MainActivity.panoptesFuehrt(): Boolean = naviWahl() == null && summary?.naviGewaehlt == null && !KernVerbindung.ohnePanoptes()

/** Zielwahl; läuft schon eine Führung, zuerst diese. */
internal fun MainActivity.naviFeld() {
    if (NaviZiel.zeigen(fuehrungsLeiste.stand, System.currentTimeMillis()) || summary?.fuehrung == true) naviFuehrungFeld() else naviZielFeld()
}

private fun MainActivity.naviKarte(inhalt: View, breite: Int = 760) {
    zeigeOverlay(inhalt, breit = false)
    val b = minOf(ui.dp(breite), resources.displayMetrics.widthPixels - ui.dp(48))
    (inhalt.parent as? View)?.layoutParams = FrameLayout.LayoutParams(b, -2, Gravity.CENTER)
}

private fun MainActivity.naviKnopf(res: Int?, text: String, hervor: Boolean = false, f: () -> Unit) = ui.act(res, text, primary = hervor, klick = f).apply {
    orientation = LinearLayout.HORIZONTAL
    (getChildAt(childCount - 1) as? TextView)?.apply {
        textSize = 17f * ui.bedien; maxLines = 2; ellipsize = TextUtils.TruncateAt.END
        if (res != null) setPadding(ui.dp(10), 0, 0, 0)
    }
    setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(8))
}

/** Knöpfe gleich breit nebeneinander. */
private fun MainActivity.naviReihe(knoepfe: List<View>) = LinearLayout(this).apply {
    knoepfe.forEachIndexed { i, k -> addView(k, ui.lp(0, ui.bd(Mass.TIPPFLAECHE), 1f, rechts = if (i < knoepfe.size - 1) 12 else 0)) }
}

// ==================== Zielwahl ====================

internal fun MainActivity.naviZielFeld() {
    val c = spalte(24)
    fun tippen() = NaviZiel.tippenErlaubt(summary?.speedKmh, summary?.gear)
    // Gesperrt kleiner: der Hinweis ist in manchen Sprachen fast 90 Zeichen lang und muss ganz lesbar sein
    fun sperren(feld: EditText, frei: Boolean) {
        feld.isEnabled = frei; feld.textSize = if (frei) 18f else 14f
        feld.hint = getString(if (frei) R.string.navi_suche else R.string.navi_g_fahrt)
    }
    val suche = EditText(this).apply {
        sperren(this, tippen()); setSingleLine(); typeface = ui.manrope(500)
        setTextColor(ui.p.onSurface); setHintTextColor(ui.p.onSurfaceVariant)
        imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
        inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        setCompoundDrawablesRelativeWithIntrinsicBounds(ContextCompat.getDrawable(context, R.drawable.ic_pn_search)?.mutate()?.also { it.setTint(ui.p.aqua) }, null, null, null)
        compoundDrawablePadding = ui.dp(10)
        background = GradientDrawable().apply { cornerRadius = ui.radius(Mass.RADIUS_MITTEL); setColor(ui.p.act); setStroke(ui.dp(1), ui.p.line) }
        setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(12))
        minHeight = ui.bd(Mass.TIPPFLAECHE)
    }
    c.addView(kopf(getString(R.string.widget_navi)))
    c.addView(suche, ui.lp(-1, -2, oben = 12))
    val schnell = LinearLayout(this); c.addView(schnell, ui.lp(-1, -2, oben = 12))
    val liste = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val rolle = ScrollView(this).apply { addView(liste) }
    c.addView(rolle, ui.lp(-1, ui.dp(236), oben = 12))
    var ziele: Wohin.Ziele? = null
    var nummer = 0

    fun leise(t: String) = liste.addView(ui.leise(t, 16f).apply { setPadding(ui.dp(4), ui.dp(12), ui.dp(4), ui.dp(12)) })
    fun ort(z: Wohin.Ziel) = liste.addView(LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL; setPadding(ui.dp(8), ui.dp(6), ui.dp(8), ui.dp(6)); minimumHeight = ui.bd(Mass.TIPPFLAECHE)
        addView(ui.icon(R.drawable.ic_pn_pin, ui.p.aqua, 24), ui.lp(ui.dp(24), ui.dp(24), rechts = 14))
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(ui.text(z.name, 18f, 600).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
            if (z.zusatz != null) addView(ui.leise(z.zusatz, 14f).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        }, ui.lp(0, -2, 1f))
        isClickable = true; foreground = ui.welle(); setOnClickListener { naviVorschau(z) }
    }, ui.lp(-1, -2))
    fun gespeicherte() {
        liste.removeAllViews()
        val o = ziele?.orte.orEmpty()
        if (o.isEmpty()) leise(getString(if (ziele == null && !online) R.string.navi_g_offline else R.string.navi_orte_leer)) else o.forEach { ort(it) }
    }
    fun schnellZeigen() {
        schnell.removeAllViews()
        fun k(res: Int, t: Int, z: Wohin.Ziel?) = naviKnopf(res, getString(t)) { if (z != null) naviVorschau(z) else { schliesseOverlay(); orteAnlegen() } }
            .apply { alpha = if (z != null) 1f else 0.55f }
        schnell.addView(naviReihe(listOf(k(R.drawable.ic_pn_home, R.string.p1_wohin_zuhause, ziele?.zuhause), k(R.drawable.ic_pn_apps, R.string.p1_wohin_arbeit, ziele?.arbeit),
            naviKnopf(R.drawable.ic_pn_map, getString(R.string.navi_grosse_karte)) { schliesseOverlay(); oeffnePanoptes("navi") })), ui.lp(-1, -2))
    }
    fun suchen(q: String) {
        val n = ++nummer
        main.postDelayed({
            if (n != nummer || c.parent == null) return@postDelayed
            naviIo.execute {
                val r = client.naviSuche(q)
                main.post {
                    if (n != nummer || c.parent == null) return@post
                    liste.removeAllViews()
                    if (r.orte == null) leise(getString(NaviZiel.grundText(r.grund)))
                    else if (r.orte.isEmpty()) leise(getString(R.string.navi_nichts)) else r.orte.forEach { ort(it) }
                    rolle.scrollTo(0, 0)
                }
            }
        }, NaviZiel.SUCHE_WARTEN_MS)
    }
    suche.addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun afterTextChanged(s: Editable?) {
            val q = s?.toString()?.trim().orEmpty()
            if (q.length >= NaviZiel.SUCHE_AB_ZEICHEN) suchen(q) else { nummer++; gespeicherte() }
        }
    })
    suche.setOnEditorActionListener { _, _, _ -> tastaturZu(suche); true }
    schnellZeigen(); gespeicherte()
    naviKarte(c)
    // Losgefahren, während das Feld offen ist: Eingabe sofort sperren und leeren (nur noch gespeicherte Ziele), im Stand wieder frei
    val sperre = object : Runnable {
        override fun run() {
            if (c.parent == null || !c.isAttachedToWindow) return
            val frei = tippen()
            if (frei != suche.isEnabled) {
                if (!frei) { tastaturZu(suche); suche.clearFocus(); suche.setText("") }
                sperren(suche, frei)
            }
            main.postDelayed(this, 1000L)
        }
    }
    main.postDelayed(sperre, 1000L)
    Wohin.holen(client) { z -> if (c.parent != null) { ziele = z; schnellZeigen(); if (suche.text.trim().length < NaviZiel.SUCHE_AB_ZEICHEN) gespeicherte() } }
}

private fun MainActivity.tastaturZu(v: View) {
    getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(v.windowToken, 0); v.clearFocus()
}

// ==================== Vorschau ====================

internal fun MainActivity.naviVorschau(z: Wohin.Ziel) {
    currentFocus?.let { tastaturZu(it) }
    val c = spalte(24)
    c.addView(kopf(z.name.ifEmpty { getString(R.string.widget_navi) }).apply { (getChildAt(0) as? TextView)?.ellipsize = TextUtils.TruncateAt.END })
    val inhalt = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    c.addView(inhalt, ui.lp(-1, -2, oben = 8))
    inhalt.addView(ui.text(getString(R.string.navi_rechnet), 18f, 600), ui.lp(-1, -2, oben = 8))
    inhalt.addView(ui.leise(getString(R.string.navi_rechnet_lang), 15f), ui.lp(-1, -2, oben = 6))
    inhalt.addView(naviReihe(listOf(naviKnopf(null, getString(R.string.abbrechen)) { schliesseOverlay() })), ui.lp(-1, -2, oben = 20))
    naviKarte(c)
    naviIo.execute {
        val v = client.naviPlan(z)
        main.post { if (c.parent != null && c.isAttachedToWindow) vorschauFuellen(inhalt, z, v) }
    }
}

private fun MainActivity.vorschauFuellen(c: LinearLayout, z: Wohin.Ziel, v: NaviZiel.Vorschau) {
    c.removeAllViews()
    val p = v.plan
    val nein = naviKnopf(null, getString(R.string.abbrechen)) { schliesseOverlay() }
    fun satz(t: String, farbe: Int = ui.p.onSurface) = c.addView(ui.text(t, 16f, 600, farbe), ui.lp(-1, -2, oben = 12))
    if (p == null) {
        satz(v.text ?: getString(NaviZiel.grundText(v.grund)))
        val ohne = v.grund == "kein_plan"
        if (ohne) c.addView(ui.leise(getString(R.string.navi_ohne_plan_text), 15f), ui.lp(-1, -2, oben = 6))
        c.addView(naviReihe(listOfNotNull(nein,
            if (ohne) naviKnopf(R.drawable.ic_pn_nav, getString(R.string.navi_ohne_plan), hervor = true) { naviLos(null, z) } else null)), ui.lp(-1, -2, oben = 20))
        return
    }
    val werte = LinearLayout(this)
    fun wert(titel: Int, text: String) = werte.addView(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(ui.titel(getString(titel)))
        addView(ui.zahl(text, 28f), ui.lp(oben = 4))
    }, ui.lp(0, -2, 1f, rechts = 8))
    wert(R.string.navi_strecke, p.km?.let { getString(R.string.navi_km_wert, nf.format(it)) } ?: LeerWert.STRICH)
    wert(R.string.navi_dauer, NaviZiel.dauer(p.min)?.let { (h, m) -> if (h > 0) getString(R.string.fahrt3d_std, h.toString(), m.toString()) else getString(R.string.fahrt3d_min, m.toString()) } ?: LeerWert.STRICH)
    wert(R.string.fahrt3d_ankunft, p.min?.let { uhrzeitKurz(System.currentTimeMillis() + (it * 60_000).toLong()) } ?: LeerWert.STRICH)
    wert(R.string.navi_akku_an, p.akkuAn?.let { getString(R.string.navi_prozent, Math.round(it).toString()) } ?: LeerWert.STRICH)
    c.addView(werte, ui.lp(-1, -2, oben = 12))
    if (!p.fahrbar) satz(getString(R.string.navi_nicht_fahrbar), ui.p.warning)
    if (p.stopps.isEmpty()) c.addView(ui.leise(getString(R.string.navi_ohne_laden), 16f), ui.lp(-1, -2, oben = 16)) else {
        c.addView(ui.titel(getString(R.string.navi_ladestopps, p.stopps.size, Math.round(p.ladeMin ?: 0.0).toInt())), ui.lp(-1, -2, oben = 18))
        val l = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        p.stopps.forEach { s ->
            l.addView(LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(ui.icon(R.drawable.ic_pn_plug, ui.p.aqua, 22), ui.lp(ui.dp(22), ui.dp(22), rechts = 12))
                addView(ui.text(s.name.ifEmpty { LeerWert.STRICH }, 16f, 600).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }, ui.lp(0, -2, 1f, rechts = 12))
                addView(ui.leise(listOfNotNull(s.km?.let { getString(R.string.navi_km_wert, nf.format(it)) },
                    if (s.akkuAn != null && s.akkuAb != null) getString(R.string.navi_von_bis, Math.round(s.akkuAn).toString(), Math.round(s.akkuAb).toString()) else null,
                    s.min?.let { getString(R.string.fahrt3d_min, Math.round(it).toString()) }).joinToString(" · "), 15f).apply { maxLines = 1 })
            }, ui.lp(-1, ui.dp(40)))
        }
        c.addView(ScrollView(this).apply { addView(l) }, ui.lp(-1, ui.dp(40 * minOf(3, p.stopps.size)), oben = 4))
        if (p.gefuehrt < p.stopps.size) satz(getString(R.string.navi_nur_erste, p.gefuehrt, p.stopps.size), ui.p.warning)
    }
    if (!p.verbunden) satz(getString(R.string.navi_g_verbinden), ui.p.warning)
    c.addView(naviReihe(listOf(nein,
        if (p.verbunden) naviKnopf(R.drawable.ic_pn_nav, getString(R.string.navi_los), hervor = true) { naviLos(p.nr, z) }
        else naviKnopf(R.drawable.ic_pn_map, getString(R.string.navi_grosse_karte)) { schliesseOverlay(); oeffnePanoptes("navi") })), ui.lp(-1, -2, oben = 20))
}

/** „Los“: mit Ladeplan ([nr]) oder direkt zum Ziel. Der Launcher bleibt vorne, geführt wird in Panoptes. */
private fun MainActivity.naviLos(nr: String?, z: Wohin.Ziel) {
    schliesseOverlay()
    zeigeHinweis(getString(R.string.navi_rechnet))
    naviIo.execute {
        val g = client.naviStart(nr, z)
        main.post { if (g != null) zeigeHinweis(getString(NaviZiel.grundText(g))) else fuehrungsLeiste.erwarten() }
    }
}

internal fun MainActivity.naviBefehl(was: String) {
    naviIo.execute {
        val g = client.naviBefehl(was)
        main.post {
            if (g != null) zeigeHinweis(getString(NaviZiel.grundText(g)))
            else if (was == "ende") { fuehrungsLeiste.vergessen(); zeigeHinweis(getString(R.string.navi_beendet)) }
            else fuehrungsLeiste.anstossen()
        }
    }
}

internal fun uhrzeitKurz(ms: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(ms))

/** „1 Std 5 Min · 82 km“ */
internal fun MainActivity.naviRest(r: FahrtRouteStand): String = listOfNotNull(
    Fahrt3d.restzeit(r.restS)?.let { (h, min) -> if (h > 0) getString(R.string.fahrt3d_std, h.toString(), min.toString()) else getString(R.string.fahrt3d_min, min.toString()) },
    r.restM?.let { Fahrt3d.strecke(it) }).joinToString(" · ").ifEmpty { LeerWert.STRICH }

// ==================== Laufende Führung ====================

internal fun MainActivity.naviFuehrungFeld() {
    val c = spalte(24)
    c.addView(kopf(getString(R.string.widget_navi)))
    val titel = c.getChildAt(0).let { (it as LinearLayout).getChildAt(0) as TextView }.apply { ellipsize = TextUtils.TruncateAt.END }
    val anzeige = NaviAnzeige(this, 72, 40f, 20f)
    c.addView(anzeige, ui.lp(-1, -2, oben = 10))
    val rest = ui.text("", 18f, 600, ui.p.onSurfaceVariant); c.addView(rest, ui.lp(-1, -2, oben = 14))
    val stopp = naviKnopf(R.drawable.ic_pn_next, getString(R.string.navi_auslassen)) { naviBefehl("auslassen") }
    c.addView(naviReihe(listOf(naviKnopf(R.drawable.ic_pn_search, getString(R.string.navi_neu)) { naviZielFeld() },
        naviKnopf(R.drawable.ic_pn_map, getString(R.string.navi_grosse_karte)) { schliesseOverlay(); oeffnePanoptes("navi") })), ui.lp(-1, -2, oben = 18))
    val unten = LinearLayout(this)
    unten.addView(stopp, ui.lp(0, ui.bd(Mass.TIPPFLAECHE), 1f, rechts = 12))
    unten.addView(naviKnopf(R.drawable.ic_pn_close, getString(R.string.navi_beenden)) { schliesseOverlay(); naviBefehl("ende") }, ui.lp(0, ui.bd(Mass.TIPPFLAECHE), 1f))
    c.addView(unten, ui.lp(-1, -2, oben = 12))
    naviKarte(c)
    fuehrungsLeiste.feld = c to { s, jetzt ->
        val r = s?.route
        anzeige.setze(s, jetzt)
        titel.text = r?.ziel ?: getString(R.string.widget_navi)
        val mitRest = r != null && Fahrt3d.hinweis(s, jetzt) == Fahrt3d.Hinweis.ANWEISUNG
        rest.visibility = if (mitRest) View.VISIBLE else View.GONE
        if (mitRest) rest.text = listOfNotNull(r!!.restS?.let { getString(R.string.navi_ankunft_um, uhrzeitKurz(jetzt + (it * 1000).toLong())) }, naviRest(r)).joinToString(" · ")
        stopp.visibility = if ((s?.fuehrung?.zwischen ?: 0) > 0 && r != null && r.status != "angekommen") View.VISIBLE else View.GONE
    }
    fuehrungsLeiste.anstossen()
}

/** Pfeil, Entfernung und Anweisung; ohne Manöver ein Satz zum Stand. */
internal class NaviAnzeige(private val a: MainActivity, symbolDp: Int, streckeSp: Float, textSp: Float) : LinearLayout(a) {
    private val pfeil = ImageView(a).apply { scaleType = ImageView.ScaleType.FIT_CENTER; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
    private val strecke = a.ui.zahl("", streckeSp).apply { isSingleLine = true }
    private val text = a.ui.text("", textSp, 600).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
    private var pfeilFuer = -1

    init {
        gravity = Gravity.CENTER_VERTICAL
        addView(pfeil, a.ui.lp(a.ui.dp(symbolDp), a.ui.dp(symbolDp), rechts = 14))
        addView(strecke, a.ui.lp(rechts = 18))
        addView(text, a.ui.lp(0, -2, 1f))
    }

    fun setze(s: FahrtStand?, jetzt: Long) {
        val m = s?.route?.manoever?.takeIf { NaviZiel.meldung(s, jetzt) == null }
        val p = m?.let { Fahrt3d.pfeil(it.typ) }
        pfeil.visibility = if (p != null) View.VISIBLE else View.GONE
        strecke.visibility = if (m != null) View.VISIBLE else View.GONE
        if (m != null && m.typ != pfeilFuer) {
            pfeilFuer = m.typ
            if (p != null) { pfeil.setImageDrawable(ContextCompat.getDrawable(a, p.first)?.mutate()?.also { it.setTint(a.ui.p.lime) }); pfeil.scaleX = if (p.second) -1f else 1f }
        }
        if (m != null) strecke.neu(Fahrt3d.strecke(m.distM))
        text.neu(if (m != null) Fahrt3d.anweisung(s.route) else a.getString(NaviZiel.meldung(s, jetzt) ?: R.string.navi_rechnet))
    }

    private fun TextView.neu(t: String) { if (this.text.toString() != t) this.text = t }
}

/**
 * Streifen über den Kacheln, solange Panoptes führt: Abbiegen, Entfernung, Ankunft, „Beenden“. „Fahrt 3D“ zeigt das selbst.
 * Gefragt wird nur bei laufender Führung und sichtbarem Launcher (Loopback, ein bis drei Sekunden), sonst steht alles still.
 */
internal class FuehrungsLeiste(private val a: MainActivity) {
    var stand: FahrtStand? = null
        private set
    /** Offenes Feld mit seinem Zeichner; gilt, solange es im Fenster hängt. */
    var feld: Pair<View, (FahrtStand?, Long) -> Unit>? = null
    private var host: FrameLayout? = null
    private var zeile: Zeile? = null
    private var erwartetBis = 0L
    private var ruht = true
    private var fragt = false
    private var nummer = 0

    private class Zeile(val anzeige: NaviAnzeige, val ankunft: TextView, val rest: TextView, val rechts: View)

    private val takt = object : Runnable {
        override fun run() {
            a.main.removeCallbacks(this)
            if (ruht) return
            val jetzt = System.currentTimeMillis()
            if (!noetig(jetzt)) { if (stand != null) { stand = null; zeichnen() }; return }
            fragen()
            a.main.postDelayed(this, if ((stand?.kmh ?: 0.0) >= 1.0 || stand?.route == null) 1_000L else 3_000L)
        }
    }

    private fun feldOffen() = feld?.first?.isAttachedToWindow == true
    private fun noetig(jetzt: Long) = (a.summary?.fuehrung == true || jetzt < erwartetBis || stand?.fuehrung != null) && (!a.fahrtAnsicht.offen || feldOffen())

    /** Nach jedem Neuaufbau der Startseite. */
    fun einhaengen(h: FrameLayout) { host = h; zeile = null; feld = null; zeichnen() }

    fun ruhen(an: Boolean) { ruht = an; a.main.removeCallbacks(takt); if (!an) a.main.post(takt) }

    /** Neue Übersicht vom Kern oder Tipp: läuft die Abfrage schon, ändert sich nichts. */
    fun anstossen() { if (!ruht && !fragt) { a.main.removeCallbacks(takt); a.main.post(takt) } }

    fun erwarten() { erwartetBis = System.currentTimeMillis() + NaviZiel.START_WARTEN_MS; anstossen() }

    fun vergessen() { nummer++; erwartetBis = 0L; stand = null; a.summary = a.summary?.copy(fuehrung = false); zeichnen() }

    private fun fragen() {
        if (fragt) return
        fragt = true
        val n = nummer
        naviIo.execute {
            // Die Linie braucht hier niemand: die eigene Nummer mitschicken, dann lässt der Kern sie weg
            val t = a.client.fahrt(stand?.route?.id ?: 0L)
            a.main.post {
                fragt = false
                if (n != nummer) return@post
                val jetzt = System.currentTimeMillis()
                Fahrt3d.lesen(t, stand, jetzt)?.let {
                    stand = it
                    if (it.fuehrung?.zustand == "laeuft" || it.fuehrung?.zustand == "fehler") erwartetBis = 0L
                }
                zeichnen()
            }
        }
    }

    private fun zeichnen() {
        val jetzt = System.currentTimeMillis()
        feld?.let { (v, f) -> if (v.isAttachedToWindow || v.parent != null) f(stand, jetzt) else feld = null }
        val h = host ?: return
        val an = NaviZiel.zeigen(stand, jetzt) && !a.fahrtAnsicht.offen && !a.bearbeiten && !a.isInMultiWindowMode
        if (!an) { if (zeile != null) { h.removeAllViews(); zeile = null }; return }
        val z = zeile ?: bauen(h).also { zeile = it }
        val r = stand?.route
        z.anzeige.setze(stand, jetzt)
        val mitRest = r != null && Fahrt3d.hinweis(stand, jetzt) == Fahrt3d.Hinweis.ANWEISUNG
        z.rechts.visibility = if (mitRest) View.VISIBLE else View.GONE
        if (mitRest) {
            z.ankunft.text = r!!.restS?.let { uhrzeitKurz(jetzt + (it * 1000).toLong()) } ?: LeerWert.STRICH
            z.rest.text = a.naviRest(r)
        }
    }

    private fun bauen(h: FrameLayout): Zeile {
        val ui = a.ui
        val z = LinearLayout(a).apply {
            gravity = Gravity.CENTER_VERTICAL; background = ui.karte(); setPadding(ui.dp(16), ui.dp(6), ui.dp(8), ui.dp(6))
            isClickable = true; foreground = ui.welle(); setOnClickListener { a.naviFuehrungFeld() }
        }
        val anzeige = NaviAnzeige(a, 44, 28f, 17f)
        z.addView(anzeige, ui.lp(0, -2, 1f, rechts = 16))
        val rechts = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.END }
        val ankunft = ui.zahl("", 22f).apply { isSingleLine = true }; rechts.addView(ankunft)
        val rest = ui.leise("", 14f).apply { maxLines = 1 }; rechts.addView(rest)
        z.addView(rechts, ui.lp(rechts = 14))
        z.addView(a.naviKnopf(null, a.getString(R.string.navi_beenden)) { a.naviBefehl("ende") }, ui.lp(-2, ui.bd(Mass.TIPPFLAECHE - 8)))
        h.removeAllViews()
        h.addView(z, FrameLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(4) })
        return Zeile(anzeige, ankunft, rest, rechts)
    }
}
