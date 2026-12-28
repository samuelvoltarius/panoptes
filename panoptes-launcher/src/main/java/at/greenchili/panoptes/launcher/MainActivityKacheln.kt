package at.greenchili.panoptes.launcher

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context.MODE_PRIVATE
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.net.Uri
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import at.greenchili.panoptes.launcher.MainActivity.Companion.PREFS
import at.greenchili.panoptes.launcher.MainActivity.KachelAktualisierer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/*
 * Teil der MainActivity: Seiten und Kacheln zeichnen: Bearbeiten, Kachel-Menü, Widgets, Haus und Profile, Bühne, Fahrzeug, Medien, Schublade, Ordner.
 *
 * Q-5 (0.1.43.41): reine Verschiebung aus MainActivity.kt. Die Funktionen sind Erweiterungen
 * der MainActivity und laufen wie vorher auf derselben Activity; Zustand, Lebenszyklus und alles
 * mit this@MainActivity bleiben in der Klasse. Einrückung absichtlich wie in der Klasse.
 */


    internal fun MainActivity.zeichneSeite(richtung: Int = 0) {
        aktualisierer.removeAll { it is KachelAktualisierer }
        seitenHost.removeAllViews()
        // 0.1.44 (E2): Feinraster 48 × 24 (FreiLayout); Elemente auf ganzen Zellen liegen wie bisher
        val r = FreiLayout(this, ui.dp(Raster.abstandDp(layout.abstand)))
        raster = r
        layout.seiten[seite].forEach { e -> val q = Frei.rect(e); r.addView(baueElement(e), FreiLayout.Fein(q[0], q[1], q[2], q[3])) }
        if (bearbeiten) {
            // freie Zellen sichtbar machen
            for (y in 0 until Raster.ZEILEN) for (x in 0 until Raster.SPALTEN) {
                val zelle = intArrayOf(x * Frei.FEIN, y * Frei.FEIN, Frei.FEIN, Frei.FEIN)
                if (Frei.passt(layout.seiten[seite], zelle)) r.addView(View(this).apply {
                    background = GradientDrawable().apply { cornerRadius = ui.radius(Mass.RADIUS_MITTEL); setStroke(ui.dp(1), ui.p.line, ui.dpf(8f), ui.dpf(6f)) }
                }, 0, FreiLayout.Fein(zelle[0], zelle[1], zelle[2], zelle[3]))
            }
        }
        seitenHost.addView(r, FrameLayout.LayoutParams(-1, -1))
        linienAnsicht = if (bearbeiten) HilfslinienAnsicht(this, ui).also { seitenHost.addView(it, FrameLayout.LayoutParams(-1, -1)) } else null
        // 0.1.43.3 (A8): Seitenwechsel gleitet kurz; „Weniger Bewegung“ / Android ohne Animation = sofort (Gestaltung.kt)
        val gleiten = Bewegung.dauer(this, Bewegung.MITTEL)
        if (richtung != 0 && gleiten > 0) { r.translationX = richtung * ui.dpf(120f); r.alpha = 0f; r.animate().translationX(0f).alpha(1f).setDuration(gleiten).start() }
        punkte.removeAllViews()
        if (layout.seiten.size > 1) layout.seiten.indices.forEach { i ->
            punkte.addView(View(this).apply {
                background = GradientDrawable().apply { cornerRadius = ui.dpf(4f); setColor(if (i == seite) ui.p.aqua else ui.p.line) }
            }, ui.lp(ui.dp(if (i == seite) 22 else 8), ui.dp(8), rechts = 6))
        }
        fahrtAnsicht.anwenden()   // 0.1.43.52: Seite „Fahrt 3D“ über den ganzen Bildschirm
        fuehrungsLeiste.anstossen()
        aktualisierer.forEach { it() }
        steigungSichtbarSetzen()
    }

    internal fun MainActivity.baueElement(e: Element): View {
        val box = FrameLayout(this)
        val hero = e.typ == ElementTyp.WIDGET && (e.kachel == Kachel.AKKU || e.kachel == Kachel.FAHRZEUG) && e.b >= 2 && e.h >= 2
        // 0.1.44 (D1): auf einer Szene schwebende Glas-Karten, die Fahrzeug-Ansicht ohne Karte (FahrzeugKacheln.karte)
        box.background = if (e.typ == ElementTyp.WIDGET) FahrzeugKacheln.karte(e.kachel, szene(), ui) { ui.karte(hero) } else null
        if (e.typ == ElementTyp.WIDGET && FahrzeugKacheln.schwebt(e.kachel, szene())) box.elevation = ui.dpf(10f)
        // 0.1.44 (E2): eigener Stil je Element (Ecken, Deckung, Unschärfe-Ersatz, Akzent; Lesbarkeit geprüft)
        if (Stil.gesetzt(e) && e.typ != ElementTyp.TEXT && !FahrzeugKacheln.frei(e.kachel)) box.background = Stil.karte(e, ui)
        val inhalt: View = when (e.typ) {
            ElementTyp.WIDGET -> widget(e)
            ElementTyp.APP -> appKnopf(e.paket!!, mitName = true, gross = 64) { lange -> if (lange) langerDruck(e) else starteApp(e.paket) }.apply {
                background = ui.karte(); setPadding(ui.dp(6), ui.dp(8), ui.dp(6), ui.dp(8))
            }
            ElementTyp.ORDNER -> ordnerKachel(e)
            ElementTyp.TEXT -> textElement(e)
        }
        box.addView(inhalt, FrameLayout.LayoutParams(-1, -1))
        if (bearbeiten) bearbeitenSchicht(box, e)
        return box
    }

    internal fun MainActivity.langerDruck(e: Element) {
        if (!darfBedienen()) return
        bearbeiten = true; verlauf.leeren(); baueAlles()
    }

    /** 0.1.44 (E2): Beschriftung – nur Text, Größe passt sich der Fläche an (mindestens 16 sp), Akzent nur wenn lesbar. */
    internal fun MainActivity.textElement(e: Element): View = TextView(this).apply {
        text = e.name; typeface = ui.sora(600); gravity = Gravity.CENTER_VERTICAL; maxLines = 2
        setAutoSizeTextTypeUniformWithConfiguration(16, 96, 2, android.util.TypedValue.COMPLEX_UNIT_SP)
        val a = Farbe.hex(e.akzent)?.takeIf { Lesbarkeit.kontrast(it, ui.p.background) >= Lesbarkeit.TEXT }
        setTextColor(a ?: ui.p.onSurface)
        setPadding(ui.dp(6), 0, ui.dp(6), 0)
        setOnLongClickListener { langerDruck(e); true }
    }

    /** 0.1.44 (E2): Dock/Reiter als Element; ihre Aktualisierer werden wie die der Kacheln beim Neuzeichnen geräumt. */
    internal fun MainActivity.leisteAlsKachel(f: () -> View): View {
        val vorher = aktualisierer.size
        val v = f()
        val neu = aktualisierer.subList(vorher, aktualisierer.size).toList()
        repeat(neu.size) { aktualisierer.removeAt(aktualisierer.size - 1) }
        neu.forEach { aktualisierer += KachelAktualisierer(it) }
        return v
    }

    // ---------- Bearbeiten-Modus: ziehen, Größe, entfernen ----------

    @SuppressLint("ClickableViewAccessibility")
    internal fun MainActivity.bearbeitenSchicht(box: FrameLayout, e: Element) {
        box.foreground = GradientDrawable().apply { cornerRadius = ui.radius(Mass.RADIUS_GROSS); setStroke(ui.dp(2), ui.p.lime) }
        val fang = View(this)
        box.addView(fang, FrameLayout.LayoutParams(-1, -1))
        // 0.1.44 (E2): frei ziehen mit Einrasten und Hilfslinien (FreiEditor)
        fang.setOnTouchListener(freiEditor.ziehen(box, e) { kachelMenue(e) })
        fun abzeichen(res: Int, schwerkraft: Int, f: () -> Unit) = box.addView(FrameLayout(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(ui.p.lime) }
            addView(ui.icon(res, ui.p.onPrimary, 22), FrameLayout.LayoutParams(ui.dp(22), ui.dp(22), Gravity.CENTER))
            isClickable = true; setOnClickListener { f() }
        }, FrameLayout.LayoutParams(ui.tipp(48), ui.tipp(48), schwerkraft).apply { setMargins(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4)) })
        abzeichen(R.drawable.ic_pn_close, Gravity.TOP or Gravity.END) { aendern(Raster.entfernen(layout, e.id)); main.post { zeichneSeite() } }
        // 0.1.44 (P1): Etikett „Name · B×H“; Tipp öffnet die Größenleiste direkt über der Kachel
        if (e.typ == ElementTyp.WIDGET) box.addView(ui.text(Raster.etikett(titelVon(e), e), 13f, 700, ui.p.onPrimary).apply {
            maxLines = 1; setPadding(ui.dp(10), ui.dp(4), ui.dp(10), ui.dp(4))
            background = GradientDrawable().apply { cornerRadius = ui.radius(Mass.RADIUS_KLEIN); setColor(ui.p.lime) }
            isClickable = true; setOnClickListener { groessenLeiste(box, e) }
        }, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply { setMargins(ui.dp(8), ui.dp(8), ui.dp(60), 0) })
        // 0.1.44 (E2): Größe am Griff frei ziehen; ein Tipp schaltet bei Kacheln wie bisher die Größen durch
        abzeichen(R.drawable.ic_pn_resize, Gravity.BOTTOM or Gravity.END) {}
        val griff = box.getChildAt(box.childCount - 1)
        griff.setOnTouchListener(freiEditor.groesseZiehen(box, griff, e) {
            if (e.typ == ElementTyp.WIDGET) {
                val neu = Raster.groesseWechseln(layout, e.id)
                if (neu === layout) zeigeHinweis(getString(R.string.kein_platz))
                aendern(neu); main.post { zeichneSeite() }
            }
        })
    }

    internal fun MainActivity.kachelMenue(e: Element) {
        val punkte = mutableListOf<Pair<String, () -> Unit>>()
        if (e.typ == ElementTyp.WIDGET) {
            // 0.1.40 (L2): Größe je Kachel in drei Stufen statt Durchschalten
            val jetzt = Raster.stufeVon(e)
            Raster.STUFEN.keys.forEach { st ->
                punkte += ((if (st == jetzt) "✓ " else "") + getString(R.string.groesse) + ": " + stufeName(st)) to {
                    val neu = Raster.kachelStufe(layout, e.id, st)
                    if (neu === layout) zeigeHinweis(getString(R.string.kein_platz)); aendern(neu); zeichneSeite()
                }
            }
            // 0.1.44 (P1): genaue Größe (auch Streifen 3×1, 4×1, 6×1, 6×2)
            punkte += getString(R.string.p1_groesse_genau) to {
                auswahl(getString(R.string.p1_groesse_genau), Raster.moeglicheGroessen(layout, e.id).map { (b, h) ->
                    ((if (b == e.b && h == e.h) "✓ " else "") + "$b×$h") to {
                        val neu = Raster.groesseSetzen(layout, e.id, b, h)
                        if (neu === layout && !(b == e.b && h == e.h)) zeigeHinweis(getString(R.string.kein_platz)); aendern(neu); zeichneSeite()
                    }
                })
            }
        }
        if (e.typ == ElementTyp.APP) {
            layout.seiten.flatten().filter { it.typ == ElementTyp.ORDNER }.forEach { o ->
                punkte += getString(R.string.in_ordner, o.name) to { aendern(Raster.inOrdner(layout, e.id, o.id)); zeichneSeite() }
            }
            punkte += getString(R.string.neuer_ordner) to { nameFragen(getString(R.string.neuer_ordner), "") { n -> aendern(Raster.neuerOrdner(layout, e.id, n)); zeichneSeite() } }
            punkte += getString(R.string.app_info) to { appInfo(e.paket!!) }
        }
        if (e.typ == ElementTyp.ORDNER) punkte += getString(R.string.umbenennen) to { nameFragen(getString(R.string.umbenennen), e.name ?: "") { n -> aendern(Raster.umbenennen(layout, e.id, n)); zeichneSeite() } }
        layout.seiten.indices.filter { it != seite }.forEach { i ->
            punkte += getString(R.string.auf_seite, i + 1) to {
                val neu = Raster.aufSeite(layout, e.id, i)
                if (neu === layout) zeigeHinweis(getString(R.string.kein_platz)); aendern(neu); zeichneSeite()
            }
        }
        if (e.typ == ElementTyp.TEXT) punkte += getString(R.string.umbenennen) to { nameFragen(getString(R.string.umbenennen), e.name ?: "") { n -> aendern(Raster.umbenennen(layout, e.id, n)); zeichneSeite() } }
        // 0.1.44 (E2): Aussehen je Element (Ecken, Deckung, Unschärfe, Akzent)
        punkte += getString(R.string.stil_titel) to { auswahl(getString(R.string.stil_titel), freiEditor.stilPunkte(e) { t, p, fuss -> auswahl(t, p, fuss) }) }
        punkte += getString(R.string.entfernen) to {
            if (e.kachel == Kachel.GERAETEWIDGET) geraeteWidgets.freigeben(e.wid)   // 0.1.41 (LO): Bindung freigeben
            aendern(Raster.entfernen(layout, e.id)); zeichneSeite()
        }
        auswahl(titelVon(e), punkte)
    }

    internal fun MainActivity.schnellName(w: String) = getString(when (w) {
        Schnellleiste.OBEN -> R.string.schnell_oben; Schnellleiste.LINKS -> R.string.schnell_links
        Schnellleiste.RECHTS -> R.string.schnell_rechts; else -> R.string.aus })

    internal fun MainActivity.schnellleisteWaehlen() {
        auswahl(getString(R.string.schnell_titel), Schnellleiste.WAHL.map { w ->
            ((if (w == Schnellleiste.wahl(this)) "✓ " else "") + schnellName(w)) to {
                Schnellleiste.setzen(this, w)
                if (w != Schnellleiste.AUS && !Settings.canDrawOverlays(this)) schnellRechtFragen()
                schnellleiste.launcherVorn(true)
                einstellungen(erweitert = true)
            }
        }, getString(R.string.schnell_hinweis))
    }

    /** Recht nur über die Android-Einstellungsseite, vom Nutzer selbst erteilt (nie über den Daemon). */
    internal fun MainActivity.schnellRechtFragen() {
        AlertDialog.Builder(this).setTitle(R.string.schnell_titel).setMessage(R.string.schnell_recht_text)
            .setPositiveButton(R.string.oeffnen) { _, _ ->
                try { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                catch (_: Exception) { zeigeHinweis(getString(R.string.einstellung_fehlt)) }
            }
            .setNegativeButton(R.string.abbrechen, null).show()
    }

    internal fun MainActivity.geraeteWidgetWaehlen() {
        val liste = geraeteWidgets.anbieter()
        if (liste.isEmpty()) { zeigeHinweis(getString(R.string.widget_geraet_keine)); return }
        auswahl(getString(R.string.widget_geraet_hinzu), liste.map { (name, info) ->
            name to {
                geraeteWidgets.hinzufuegen(info) { wid, i ->
                    val dm = resources.displayMetrics.density
                    val g = GeraeteWidgets.groesse((i.minWidth / dm).toInt(), (i.minHeight / dm).toInt())
                    val neu = Raster.geraeteWidgetHinzufuegen(layout, seite, wid, g)
                    if (neu === layout) { geraeteWidgets.freigeben(wid); zeigeHinweis(getString(R.string.kein_platz)) }
                    else { aendern(neu); zeichneSeite() }
                }
            }
        })
    }

    internal fun MainActivity.geraeteWidgetKachel(e: Element): View {
        val v = e.wid?.let { geraeteWidgets.ansicht(this, it) }
        if (v != null) return v
        return spalte().apply { addView(ui.leise(getString(R.string.widget_geraet_fehlt), 14f)) }
    }

    internal fun MainActivity.stufeName(st: String) = getString(when (st) { "klein" -> R.string.stufe_klein; "gross" -> R.string.stufe_gross; else -> R.string.stufe_mittel })

    internal fun MainActivity.titelVon(e: Element) = when (e.typ) {
        ElementTyp.WIDGET -> kachelName(e.kachel!!)
        ElementTyp.APP -> appName(e.paket!!)
        ElementTyp.ORDNER -> e.name ?: ""
        ElementTyp.TEXT -> e.name ?: ""
    }

    internal fun MainActivity.kachelName(k: Kachel) = getString(when (k) {
        Kachel.FAHRZEUG -> R.string.widget_fahrzeug; Kachel.AKKU -> R.string.widget_akku; Kachel.NAVI -> R.string.widget_navi
        Kachel.MUSIK -> R.string.widget_musik; Kachel.WAECHTER -> R.string.widget_waechter; Kachel.UHR -> R.string.widget_uhr
        Kachel.SCHLOSS -> R.string.widget_schloss; Kachel.LADEN -> R.string.widget_laden; Kachel.KAMERA -> R.string.widget_kamera
        Kachel.PROJEKTION -> R.string.widget_projektion
        Kachel.REIFEN -> R.string.widget_reifendruck; Kachel.FAHRT -> R.string.widget_fahrt; Kachel.TEMPO -> R.string.widget_tempo; Kachel.GERAETEWIDGET -> R.string.widget_geraet
        Kachel.FAHRSTATUS -> R.string.widget_fahrstatus; Kachel.AUTOANSICHT -> R.string.widget_autoansicht
        Kachel.DOCKLEISTE -> R.string.widget_dockleiste; Kachel.REITERLEISTE -> R.string.widget_reiterleiste
        Kachel.HAUS -> R.string.widget_haus; Kachel.PROFIL -> R.string.widget_profil
        Kachel.UMGEBUNG -> R.string.widget_umgebung
        Kachel.SPRACHE -> R.string.widget_sprache
        Kachel.BUEHNE -> R.string.widget_buehne; Kachel.SCHNELLKNOEPFE -> R.string.widget_schnellknoepfe
        Kachel.STEIGUNG -> R.string.p1_widget_steigung; Kachel.WOHIN -> R.string.p1_wohin_titel; Kachel.STUDIO -> R.string.p1_widget_studio
        Kachel.FAHRT3D -> R.string.widget_fahrt3d
    })

    internal fun MainActivity.kachelHinzufuegen() {
        // 0.1.41 (CP): CarPlay / Android Auto nur anbieten, wenn eine Werks-App da ist
        val fehlend = Kachel.values().filter { it != Kachel.GERAETEWIDGET && !Raster.hatWidget(layout, it) && (it != Kachel.PROJEKTION || projektionSichtbar().isNotEmpty()) }
        // E5 (13.11.): zuerst die Grundauswahl (KachelKatalog.GRUND), alles andere unter „Weitere Kacheln …“
        fun eintrag(k: Kachel): Pair<String, () -> Unit> =
            kachelName(k) to {
                if (k == Kachel.DOCKLEISTE || k == Kachel.REITERLEISTE) {
                    // 0.1.44 (E2): Leiste als Element, ganze Breite, an den ersten freien Platz
                    val neu = Frei.hinzufuegen(layout, seite, ElementTyp.WIDGET, Frei.LEISTE.first, Frei.LEISTE.second, kachel = k)
                    if (neu === layout) zeigeHinweis(getString(R.string.kein_platz)) else { aendern(neu); baueAlles() }
                    return@to
                }
                val g = when (k) { Kachel.PROJEKTION -> Projektion.GROESSEN; Kachel.HAUS -> listOf(2 to 2, 2 to 1); Kachel.PROFIL -> listOf(1 to 1, 2 to 1)
                    Kachel.BUEHNE -> listOf(4 to 2, 4 to 3, 6 to 3); Kachel.SCHNELLKNOEPFE -> listOf(4 to 2, 2 to 2, 2 to 1)
                    Kachel.STEIGUNG -> listOf(2 to 2, 2 to 1); Kachel.WOHIN -> listOf(3 to 1, 2 to 1); Kachel.STUDIO -> listOf(6 to 3, 6 to 2, 4 to 3)
                    Kachel.FAHRT3D -> listOf(6 to 3)
                    else -> listOf(2 to 1, 1 to 1) }
                val neu = Raster.widgetHinzufuegen(layout, seite, k, g)
                // 0.1.40 (E2E G2): Seite voll → Kachel auf einer neuen Seite anlegen und dorthin wechseln (statt still nichts)
                val mitSeite = if (neu === layout) Raster.seiteHinzufuegen(layout) else layout
                val aufNeuer = if (mitSeite !== layout) Raster.widgetHinzufuegen(mitSeite, mitSeite.seiten.size - 1, k, g) else neu
                if (neu !== layout) { aendern(neu); zeichneSeite() }
                else if (aufNeuer !== mitSeite) { aendern(aufNeuer); seite = aufNeuer.seiten.size - 1; baueAlles(); zeigeHinweis(getString(R.string.kachel_neue_seite)) }
                else zeigeHinweis(getString(R.string.kein_platz))
            }
        // 0.1.41 (LO): Android-Widgets immer anbietbar (mehrere erlaubt), Auswahl in eigener Liste
        val weitere = { auswahl(getString(R.string.kachel_weitere), KachelKatalog.weitere(fehlend).map { eintrag(it) } +
            listOf(getString(R.string.widget_geraet_hinzu) to { geraeteWidgetWaehlen() })) }
        if (KachelKatalog.direktWeitere(fehlend)) { weitere(); return }
        auswahl(getString(R.string.kachel_hinzu), KachelKatalog.grund(fehlend).map { eintrag(it) } + listOf(getString(R.string.kachel_weitere) to weitere))
    }

    internal fun MainActivity.seiteEntfernenFragen() {
        if (layout.seiten.size <= 1) return
        AlertDialog.Builder(this).setTitle(R.string.seite_weg).setMessage(getString(R.string.seite_weg_frage, seite + 1))
            .setPositiveButton(R.string.entfernen) { _, _ -> aendern(Raster.seiteEntfernen(layout, seite)); seite = (seite - 1).coerceAtLeast(0); zeichneSeite() }
            .setNegativeButton(R.string.abbrechen, null).show()
    }

    // ---------- Widgets ----------

    internal fun MainActivity.widget(e: Element): View {
        val k = e.kachel!!
        val gross = e.b >= 2 && e.h >= 2
        if (KernVerbindung.platzhalter(k)) return mitPanoptesKachel(e, k, gross)   // 0.1.43.4 (Paket S)
        val v = when (k) {
            Kachel.FAHRZEUG -> if (e.b >= 3 && e.h >= 2) fahrzeugFeld() else fahrzeugKlein(gross)
            Kachel.AKKU -> akku(e)
            Kachel.NAVI -> navi(gross)
            Kachel.MUSIK -> medienKarte(e)
            Kachel.WAECHTER -> waechter(gross)
            Kachel.UHR -> uhrKachel(gross)
            Kachel.SCHLOSS -> schlossKachel(gross)
            Kachel.LADEN -> ladenKachel(gross)
            Kachel.KAMERA -> kameraKachel(gross)
            Kachel.PROJEKTION -> projektionKachel(gross)
            Kachel.REIFEN -> zusatz.reifen(gross, e.h)
            Kachel.FAHRT -> zusatz.fahrt(gross)
            Kachel.TEMPO -> zusatz.tempo(gross, e.h)
            Kachel.GERAETEWIDGET -> geraeteWidgetKachel(e)
            Kachel.FAHRSTATUS -> fahrzeugStart.status(gross)
            Kachel.AUTOANSICHT -> fahrzeugStart.ansicht()
            Kachel.DOCKLEISTE -> leisteAlsKachel { dock() }
            Kachel.REITERLEISTE -> leisteAlsKachel { reiterZeile() }
            Kachel.HAUS -> haus.ansicht(gross, e.h)
            Kachel.PROFIL -> profilKachel.ansicht()
            Kachel.UMGEBUNG -> UmgebungKachel(this, ui, client)   // 0.1.44 (L1): Live-Umgebung, ab Werk aus
            Kachel.SPRACHE -> sprachKachel(gross)
            Kachel.BUEHNE -> buehnen.buehne()
            Kachel.SCHNELLKNOEPFE -> buehnen.knoepfe(e.h >= 2) { buehnenKnopf(it) }
            // 0.1.44 (P1 Lücken-Paket): Live-Steigung, „Wohin?“, Studio-Startseite
            Kachel.STEIGUNG -> SteigungKachel(this, ui, { reg(it) }, { summary }, gross)
            Kachel.WOHIN -> WohinKachel(this, ui, client, e.b <= 2 && e.h >= 2, { if (panoptesFuehrt()) naviFeld() else starteNavi() }, { z -> wohinLos(z) }, { orteAnlegen() })
            Kachel.STUDIO -> StudioKachel(this, ui, { reg(it) }, { summary }, { Buehne.einheit(this) })
            // 0.1.43.52: als Kachel nur ein Hinweis; allein auf einer Seite füllt „Fahrt 3D“ den ganzen Bildschirm (fahrtAnsicht)
            Kachel.FAHRT3D -> spalte(20).apply {
                addView(ui.titel(getString(R.string.widget_fahrt3d)))
                addView(ui.text(getString(if (Fahrt3d.seiteGefuellt(layout.seiten[seite])) R.string.fahrt3d_platzhalter else R.string.fahrt3d_eigene_seite), 18f, 600), ui.lp(oben = 12))
            }
        }
        // 0.1.38.5: direkt im Launcher; Panoptes nur über „Mehr in Panoptes“ im jeweiligen Feld
        when (k) {
            Kachel.FAHRZEUG -> v.setOnClickListener { fahrzeugInfo() }
            Kachel.AKKU -> v.setOnClickListener { akkuInfo() }
            Kachel.NAVI -> v.setOnClickListener { if (summary?.fuehrung == true) naviFuehrungFeld() else starteNavi() }
            Kachel.WAECHTER -> v.setOnClickListener { waechterInfo() }
            // 0.1.40: Befehle nie aus dem Launcher (Regel A+); nur auf Tipp, im Stand, mit Rückfrage nach Panoptes
            Kachel.SCHLOSS -> v.setOnClickListener { schlossFrage() }
            Kachel.LADEN -> v.setOnClickListener { akkuInfo() }
            Kachel.KAMERA -> v.setOnClickListener { liveAnsicht() }
            Kachel.FAHRSTATUS -> v.setOnClickListener { fahrzeugInfo() }
            // 0.1.44 (P4): Haus nur Anzeige (Tipp = Geräte wählen, nie schalten); Profil: Tipp wechselt
            Kachel.HAUS -> v.setOnClickListener { hausWaehlen() }
            Kachel.PROFIL -> v.setOnClickListener { profilTipp() }
            Kachel.SPRACHE -> v.setOnClickListener { sprechen() }
            else -> {}
        }
        v.setOnLongClickListener { langerDruck(e); true }
        return v
    }

    internal fun MainActivity.spalte(pad: Int = 20) = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(pad), ui.dp(pad - 2), ui.dp(pad), ui.dp(pad - 2)) }
    internal fun MainActivity.reg(f: () -> Unit) { aktualisierer += KachelAktualisierer(f) }

    internal fun MainActivity.hausAuswahl() = Haus.auswahlLesen(getSharedPreferences(PREFS, MODE_PRIVATE).getString(Haus.KEY, null))

    /** Im Takt der Abfrage (io-Thread): Haus-Zustand und – nur wenn nötig – die erkannte Sitzposition holen. Nur lesen. */
    internal fun MainActivity.hausUndSitzHolen(s: LauncherSummary?, jetzt: Long) {
        val wahl = hausAuswahl()
        if (wahl.isNotEmpty() && layout.seiten.any { p -> p.any { it.kachel == Kachel.HAUS } } && jetzt - lastHausFetch >= Haus.TAKT_MS) {
            lastHausFetch = jetzt
            hausStand = Haus.parse(client.haus(wahl))   // null = nicht lesbar: die Kachel zeigt „—“ und den Hinweis
        }
        val st = Fahrerprofile.stand(this)
        if (Fahrerprofile.sitzAbfragen(st, s?.gear, s?.speedKmh, jetzt, lastSitzFetch)) {
            lastSitzFetch = jetzt
            val info = Fahrerprofile.parseSitz(client.sitz()) ?: return
            val ziel = Fahrerprofile.ziel(st, info.aktuell, letzteSitzId, s?.gear, s?.speedKmh)
            if (info.aktuell != null) letzteSitzId = info.aktuell
            if (ziel != null) main.post { if (!bearbeiten && !stopped) profilWechseln(ziel) }
        }
    }

    internal fun MainActivity.hausWaehlen() {
        if (!darfBedienen()) return
        io.execute {
            val alle = Haus.parse(client.haus(null))
            main.post {
                if (alle == null || alle.geraete.isEmpty()) {
                    zeigeHinweis(getString(if (alle == null) R.string.haus_nicht_lesbar else R.string.haus_keine)); return@post
                }
                var wahl = hausAuswahl()
                val namen = alle.geraete.map { it.titel + (it.raum?.let { r -> " ($r)" } ?: "") }.toTypedArray()
                val an = BooleanArray(alle.geraete.size) { alle.geraete[it].entity in wahl }
                AlertDialog.Builder(this).setCustomTitle(auswahlKopf(getString(R.string.haus_waehlen), getString(R.string.haus_hinweis)))
                    .setMultiChoiceItems(namen, an) { d, i, x ->
                        val neu = Haus.umschalten(wahl, alle.geraete[i].entity)
                        if (x && neu == wahl) { (d as AlertDialog).listView.setItemChecked(i, false); zeigeHinweis(getString(R.string.haus_max)) }
                        else wahl = neu
                    }
                    .setPositiveButton(R.string.fertig) { _, _ ->
                        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(Haus.KEY, Haus.auswahlSchreiben(wahl)).apply()
                        hausStand = null; lastHausFetch = 0L; zeichneSeite()
                    }
                    .setNegativeButton(R.string.abbrechen, null).show()
            }
        }
    }

    /** Wechsel zu Profil [nach]: das aktuelle Layout bleibt beim bisherigen Profil, Layout und Design des Ziels gelten. */
    internal fun MainActivity.profilWechseln(nach: Int) {
        val neu = Fahrerprofile.wechseln(this, layout, nach) ?: return
        aendern(neu); seite = 0; schliesseOverlay(); baueAlles()
        zeigeHinweis(getString(R.string.profil_gewechselt, profilKachel.name(nach)))
    }

    internal fun MainActivity.profilTipp() {
        if (!darfBedienen()) return
        val a = Fahrerprofile.anderes(Fahrerprofile.stand(this))
        if (a != null) profilWechseln(a) else profilDialog()
    }

    internal fun MainActivity.profilDialog() {
        val st = Fahrerprofile.stand(this)
        val punkte = mutableListOf<Pair<String, () -> Unit>>()
        Fahrerprofile.anderes(st)?.let { a -> punkte += getString(R.string.profil_wechseln, profilKachel.name(a)) to { if (darfBedienen()) profilWechseln(a) } }
        if (!st.zweitesDa) {
            punkte += getString(R.string.profil_anlegen) to {
                if (darfBedienen()) Fahrerprofile.anlegen(this, layout)?.let { aendern(it); baueAlles(); profilDialog() }
            }
        } else {
            for (n in 1..Fahrerprofile.MAX) punkte += getString(R.string.profil_sitz, profilKachel.name(n),
                Fahrerprofile.sitzName(this, n) ?: getString(R.string.profil_sitz_keine)) to { sitzWaehlen(n) }
            punkte += getString(R.string.profil_auto) + ": " + getString(if (st.automatisch) R.string.an else R.string.aus) to
                { Fahrerprofile.autoSetzen(this, !st.automatisch); profilDialog() }
            punkte += getString(R.string.profil_entfernen) to {
                if (st.aktiv != 1) zeigeHinweis(getString(R.string.profil_entfernen_erst))
                else AlertDialog.Builder(this).setTitle(R.string.profil_entfernen)
                    .setPositiveButton(R.string.entfernen) { _, _ -> Fahrerprofile.entfernen(this); profilDialog() }
                    .setNegativeButton(R.string.abbrechen, null).show()
            }
        }
        auswahl(getString(R.string.profil_titel) + " – " + getString(R.string.profil_aktiv, profilKachel.name(st.aktiv)), punkte,
            fuss = getString(R.string.profil_hinweis))
    }

    internal fun MainActivity.sitzWaehlen(n: Int) {
        io.execute {
            val info = Fahrerprofile.parseSitz(client.sitz())
            main.post {
                if (info == null || info.positionen.isEmpty()) { zeigeHinweis(getString(R.string.profil_sitz_leer)); return@post }
                val punkte = listOf(getString(R.string.profil_sitz_keine) to { Fahrerprofile.sitzSetzen(this, n, null, null); profilDialog() }) +
                    info.positionen.map { (id, name) -> name to { Fahrerprofile.sitzSetzen(this, n, id, name); profilDialog() } }
                auswahl(getString(R.string.profil_sitz_waehlen, profilKachel.name(n)), punkte, fuss = getString(R.string.profil_sitz_hinweis))
            }
        }
    }

    /**
     * Schnellknopf der Bühne: nur vorhandene sichere Wege, nie ein Befehl ohne Rückfrage. Fenster/Dach: Rückfrage mit
     * Stand-Sperre ([FahrzeugKacheln]), Schloss/Kofferraum: Rückfrage → Panoptes, Klima: Klima-Feld, Ton: nur der
     * Android-Lautstärkeregler (ändert nichts), Tacho: „Tacho wieder normal“ bzw. Tacho-Wahl in Panoptes.
     */
    internal fun MainActivity.buehnenKnopf(k: String) {
        val s = summary
        when (k) {
            Buehne.FENSTER, Buehne.DACH -> {
                Buehne.sperre(k, s)?.let { zeigeHinweis(getString(if (it == FahrzeugStart.FensterSperre.FAHRT) R.string.buehne_sperre_fahrt else R.string.buehne_sperre_gang)); return }
                if (k == Buehne.DACH) {
                    if (!darfBedienen()) return
                    if (!Buehne.dachDa(s)) { zeigeHinweis(getString(R.string.buehne_kein_dach)); return }
                    fahrzeugStart.fensterTipp(FahrzeugStart.DACH)
                } else if (s?.koerper?.fenster?.isNotEmpty() == true) fahrzeugStart.alleTipp()
                else zeigeHinweis(getString(R.string.fenster_unbekannt))
            }
            Buehne.SCHLOSS -> schlossFrage()
            Buehne.KOFFERRAUM -> {
                if (!darfBedienen()) return
                val offen = Buehne.knopfAn(Buehne.KOFFERRAUM, s)
                val text = getString(R.string.buehne_kofferraum_frage) + (offen?.let { "\n\n" + getString(if (it) R.string.buehne_offen else R.string.buehne_zu) } ?: "")
                AlertDialog.Builder(this).setTitle(R.string.buehne_k_kofferraum).setMessage(text)
                    .setPositiveButton(R.string.in_panoptes) { _, _ -> oeffnePanoptes("vehicle") }
                    .setNegativeButton(R.string.abbrechen, null).show()
            }
            Buehne.KLIMA -> klimaFeld()
            Buehne.TON -> runCatching {
                getSystemService(android.media.AudioManager::class.java)?.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC,
                    android.media.AudioManager.ADJUST_SAME, android.media.AudioManager.FLAG_SHOW_UI)
            }
            else -> {
                if (s?.tachoAktiv == true) auswahl(getString(R.string.buehne_k_tacho), listOf(
                    getString(R.string.tacho_normal) to { schliesseOverlay(); tachoNormal() },
                    getString(R.string.buehne_tacho_wahl) to { schliesseOverlay(); oeffnePanoptes("display") }))
                else oeffnePanoptes("display")
            }
        }
    }

    /** Zahnrad auf der Bühne: Szene, eigenes Foto, Leerlauf-Drehung, Reifendruck-Einheit, Knöpfe anordnen. */
    internal fun MainActivity.buehnenEinstellungen() {
        if (!darfBedienen()) return
        val drehen = Buehne.drehen(this)
        val einheit = Buehne.einheit(this)
        auswahl(getString(R.string.buehne_einstellungen), listOf(
            getString(R.string.buehne_szene) to { schliesseOverlay(); buehnenSzene() },
            getString(if (drehen) R.string.buehne_drehen_aus else R.string.buehne_drehen_an) to {
                schliesseOverlay(); Buehne.drehenSpeichern(this, !drehen); baueAlles() },
            getString(R.string.buehne_einheit, if (einheit == Buehne.BAR) "psi" else "bar") to {
                schliesseOverlay(); Buehne.einheitSpeichern(this, if (einheit == Buehne.BAR) Buehne.PSI else Buehne.BAR); zeichneSeite() },
            getString(R.string.buehne_knoepfe) to { schliesseOverlay(); buehnenKnoepfe() }))
    }

    internal fun MainActivity.buehnenSzene() {
        val optionen = Buehne.SZENEN.map { it to hgName(it) } +
            (if (EigenesBild.da(filesDir)) listOf("eigen" to hgName("eigen")) else emptyList())
        auswahl(getString(R.string.buehne_szene), optionen.map { (w, t) -> (if (w == layout.hintergrund) "✓ $t" else t) to {
            schliesseOverlay(); aendern(Raster.hintergrund(layout, w)); baueAlles() } } +
            listOf(getString(R.string.buehne_foto_waehlen) to { schliesseOverlay(); bildWaehlen() }),
            fuss = getString(R.string.buehne_foto_hinweis))
    }

    /** Knöpfe ein-/ausblenden und verschieben; gespeichert nur auf dem Gerät. */
    internal fun MainActivity.buehnenKnoepfe() {
        val liste = Buehne.knoepfe(this)
        val b = buehnen
        val punkte = Buehne.KNOEPFE.map { k ->
            val i = liste.indexOf(k)
            (if (i >= 0) "${i + 1}. " + b.name(k) else "– " + b.name(k)) to { schliesseOverlay(); buehnenKnopfBearbeiten(k) }
        }
        auswahl(getString(R.string.buehne_knoepfe), punkte, fuss = getString(R.string.buehne_knoepfe_hinweis))
    }

    internal fun MainActivity.buehnenKnopfBearbeiten(k: String) {
        val liste = Buehne.knoepfe(this)
        fun speichern(neu: List<String>) { Buehne.knoepfeSpeichern(this, neu); schliesseOverlay(); zeichneSeite(); buehnenKnoepfe() }
        val punkte = mutableListOf<Pair<String, () -> Unit>>()
        punkte += getString(if (k in liste) R.string.buehne_ausblenden else R.string.buehne_einblenden) to { speichern(Buehne.umschalten(liste, k)) }
        if (k in liste) {
            punkte += getString(R.string.buehne_nach_links) to { speichern(Buehne.verschieben(liste, k, -1)) }
            punkte += getString(R.string.buehne_nach_rechts) to { speichern(Buehne.verschieben(liste, k, 1)) }
        }
        auswahl(buehnen.name(k), punkte)
    }

    /** 0.1.43.11: Unterkante der Bühne (Bild + Namensnennung) über der Zeile Gang/Tempo/Akku, mit 4 dp Luft. */
    internal fun MainActivity.buehneUeber(buehne: View, untenHoehe: Int) {
        val lp = buehne.layoutParams as? ViewGroup.MarginLayoutParams ?: return
        val soll = untenHoehe + ui.dp(4)
        if (untenHoehe > 0 && lp.bottomMargin != soll) buehne.post { lp.bottomMargin = soll; buehne.layoutParams = lp }
    }

    /** 3D-Modell: dieselbe Seite wie in Panoptes (Modellkatalog, Renderer ev-card-3d.js), nur bei Bedarf geladen. */
    @SuppressLint("SetJavaScriptEnabled")
    internal fun MainActivity.fahrzeug3d(mitte: FrameLayout, ersatz: View, s: LauncherSummary?) {
        val modell = s?.modelId
        // 0.1.43.5 (E2E_01434 H1): Modelle mit eigenem Bild (5 Renderings, freigestellte Fotos) zeigen hier dasselbe
        // Bild wie die Vorlage „Fahrzeug“ – in Lackfarbe, mit Namensnennung – statt der 3D-Seite.
        val eigenes = modell != null && (FahrzeugBild.hat(this, modell) || FahrzeugBild.hatFoto(this, modell))
        standbildLaden(ersatz as? ImageView, modell, s?.farbe)
        if (eigenes || !layout.zeige3d || modell == null || !online || RendererWache.aus(renderTot)) {
            ersatz.visibility = View.VISIBLE
            webAuto?.let { (it.parent as? ViewGroup)?.removeView(it) }
            return
        }
        val url = PanoptesClient.FAHRZEUG_SEITE + "?modell=" + Uri.encode(modell) + "&farbe=" + Uri.encode(s.farbe ?: "#E8E8EC") + "&ansicht=front"
        val neu = webAuto == null
        val w = webAuto ?: object : WebView(this) {
            // Berührungen gehen an die Kachel (Tipp öffnet Panoptes), nicht an die Seite.
            override fun dispatchTouchEvent(event: MotionEvent?) = false
        }.apply {
            setBackgroundColor(Color.TRANSPARENT)
            settings.javaScriptEnabled = true
            settings.allowFileAccess = false
            isVerticalScrollBarEnabled = false; isHorizontalScrollBarEnabled = false
            isClickable = false; isFocusable = false
        }.also { webAuto = it }
        if (neu) {
            // Rundgang 08.12. (D-2): stirbt der Renderer (WebGL, Speicher), nicht die ganze App mitnehmen: WebView weg,
            // Standbild bleibt; nach [RendererWache.GRENZE] Toden bleibt das 3D für diesen Lauf aus.
            w.webViewClient = object : android.webkit.WebViewClient() {
                override fun onRenderProcessGone(view: WebView?, detail: android.webkit.RenderProcessGoneDetail?): Boolean {
                    renderTot++
                    (view?.parent as? ViewGroup)?.removeView(view)
                    if (view === webAuto) { webAuto = null; webAutoUrl = null; autoGezeichnet = false; autoErsatz?.visibility = View.VISIBLE }
                    runCatching { view?.destroy() }
                    return true
                }
            }
            // Die Seite meldet über ihren Titel, ob das Modell wirklich gezeichnet ist („bereit“) oder nicht („fehler“).
            w.webChromeClient = object : android.webkit.WebChromeClient() {
                override fun onReceivedTitle(view: WebView?, title: String?) {
                    autoGezeichnet = title == "bereit"
                    autoErsatz?.visibility = if (autoGezeichnet) View.GONE else View.VISIBLE
                    view?.visibility = if (autoGezeichnet) View.VISIBLE else View.INVISIBLE
                }
            }
        }
        autoErsatz = ersatz
        // 0.1.41 (G1): nach einem Neuaufbau (Design-Wechsel) hängt das WebView in einer neuen Fläche → neu laden,
        // damit die Seite wieder „bereit“ meldet; bis dahin zeigt das Ersatzbild das gemerkte Standbild.
        if (w.parent !== mitte) { (w.parent as? ViewGroup)?.removeView(w); mitte.addView(w, FrameLayout.LayoutParams(-1, -1)); webAutoUrl = null }
        if (url != webAutoUrl) { webAutoUrl = url; autoGezeichnet = false; w.visibility = View.INVISIBLE; w.loadUrl(url) }
        ersatz.visibility = if (autoGezeichnet) View.GONE else View.VISIBLE
    }

    /**
     * Standbild: 0.1.43.5 (E2E_01434 H1) zuerst das eigene Bild wie in der Vorlage „Fahrzeug“ ([FahrzeugBild]: Rendering
     * in der Lackfarbe des Kerns bzw. freigestelltes Foto) mit Namensnennung; sonst aus Panoptes (`/api/models/art`)
     * einmal je Modell holen; ohne Antwort bleibt die Silhouette.
     */
    internal fun MainActivity.standbildLaden(bildView: ImageView?, modell: String?, farbe: String? = null) {
        if (bildView == null || modell == null) return
        val render = FahrzeugBild.hat(this, modell)
        if (render || FahrzeugBild.hatFoto(this, modell)) {
            val fertig: (android.graphics.Bitmap?) -> Unit = { bmp ->
                if (bmp != null && bildView.tag !== bmp) { bildView.setImageBitmap(bmp); bildView.alpha = 1f; bildView.tag = bmp }
                val roh = if (bmp == null) null else if (render) FahrzeugBild.namensnennung(this, modell) else FahrzeugBild.fotoNennung(this, modell)
                val nn = roh?.let { Namensnennung.lokal(this, it) }
                standNennung?.let { it.text = nn ?: ""; it.visibility = if (nn != null) View.VISIBLE else View.GONE }
            }
            if (render) FahrzeugBild.holen(this, modell, FahrzeugStart.lack(farbe, ui.p), fertig) else FahrzeugBild.fotoHolen(this, modell, fertig)
            return
        }
        standNennung?.visibility = View.GONE
        // 0.1.41 (G1): Das Standbild bleibt gemerkt. Nach einem Neuaufbau bekommt das NEUE Ersatzbild es sofort,
        // statt der flachen Silhouette (vorher wurde es je Modell nur einmal geholt und nur ins alte Bild gelegt).
        standbild?.takeIf { it.first == modell }?.let { (_, bmp) ->
            if (bildView.tag !== bmp) { bildView.setImageBitmap(bmp); bildView.alpha = 1f; bildView.tag = bmp }
            return
        }
        if (!online || modell == standbildFuer) return
        standbildFuer = modell
        io.execute {
            val bmp = runCatching { client.fahrzeugBild(modell) }.getOrNull()?.let { dekodieren(it) }
            main.post {
                if (bmp != null) { standbild = modell to bmp; bildView.setImageBitmap(bmp); bildView.alpha = 1f; bildView.tag = bmp } else standbildFuer = null
            }
        }
    }
    /** 0.1.43.4 (E2E G3): Zündung aus dem Kern („on“/„off“/„charging“) übersetzt, nie der Rohwert. */
    internal fun MainActivity.accText(acc: String?): String = Zuendung.text(acc)?.let { getString(it) } ?: u

    internal fun MainActivity.fahrzeugKlein(gross: Boolean): View {
        val c = spalte()
        val titel = ui.titel(getString(R.string.widget_fahrzeug)); c.addView(titel)
        val reichweite = ui.zahl("—", if (gross) 44f else 30f); c.addView(reichweite, ui.lp(oben = 8))
        val zustand = ui.leise(""); c.addView(zustand, ui.lp(oben = 6))
        val verkehr = ui.leise(""); val verlauf = ui.leise("")
        if (gross) { c.addView(verkehr, ui.lp(oben = 10)); c.addView(verlauf, ui.lp(oben = 4)) }
        reg {
            val s = summary
            s?.vehicleName?.let { titel.text = Gross.eigenname(it) }
            reichweite.text = getString(R.string.range_format, s?.rangeKm?.let { nf.format(it) } ?: u)
            zustand.text = getString(R.string.state_format, accText(s?.acc), s?.gear ?: u)
            verkehr.text = if (traffic.nearby == 0) getString(R.string.traffic_empty) else getString(R.string.traffic_format, traffic.nearby, traffic.approaching)
            val h = cachedHistory
            verlauf.text = if (h.lastTripKm == null && h.lastChargeKwh == null) getString(R.string.history_empty)
            else getString(R.string.history_format, h.lastTripKm?.let { nf.format(it) } ?: u, h.lastChargeKwh?.let { nf.format(it) } ?: u)
        }
        return c
    }

    /** Akku wie der Hero der Startseite: Pegel + Reichweite + Laden. */
    internal fun MainActivity.akku(e: Element): View {
        val z = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(ui.dp(22), ui.dp(18), ui.dp(22), ui.dp(18)) }
        val pegel = Pegel(this, ui)
        val mitPegel = e.b >= 2 && e.h >= 2
        if (mitPegel) z.addView(pegel, ui.lp(ui.dp(120), ui.dp(150), rechts = 22))
        val c = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        c.addView(ui.titel(getString(R.string.widget_akku)))
        val soc = ui.zahl("—", 30f); if (!mitPegel) c.addView(soc, ui.lp(oben = 6))
        val reichweite = ui.zahl("—", if (mitPegel) 48f else 22f); c.addView(reichweite, ui.lp(oben = 6))
        val laden = ui.text("", 14f, 600, ui.p.lime); c.addView(laden, ui.lp(oben = 8))
        // Akku-Gesundheit: kleine Bezeichnung, große Werte (Regel 50+)
        val gesundTitel = ui.leise(getString(R.string.akku_gesundheit_titel), 14f); c.addView(gesundTitel, ui.lp(oben = 6))
        val gesund = ui.zahl("", 20f); c.addView(gesund, ui.lp(oben = 2))
        z.addView(c, ui.lp(0, -2, 1f))
        reg {
            val s = summary
            pegel.soc = s?.socPct
            soc.text = s?.socPct?.let { "${nf.format(it)}%" } ?: "—"
            reichweite.text = s?.rangeKm?.let { "${nf.format(it)} km" } ?: "— km"
            val ch = s?.charging
            laden.text = when {
                ch == null -> ""
                ch.active -> listOfNotNull(getString(R.string.akku_laedt, ch.kw?.let { nf1.format(it) } ?: u),
                    ch.targetPct?.let { getString(R.string.akku_ziel, nf.format(it)) }, ch.etaMin?.let { getString(R.string.akku_eta, nf.format(it)) }).joinToString(" · ")
                else -> getString(R.string.akku_laedt_nicht)
            }
            laden.setTextColor(if (ch?.active == true) ui.p.lime else ui.p.onSurfaceVariant)
            gesund.text = gesundheitWerte(s) ?: ""
            gesund.visibility = if (gesund.text.isEmpty()) View.GONE else View.VISIBLE
            gesundTitel.visibility = gesund.visibility
        }
        return z
    }

    internal fun MainActivity.navi(gross: Boolean): View {
        val c = spalte()
        c.addView(LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; addView(ui.icon(R.drawable.ic_pn_nav, ui.p.aqua, 20)); addView(ui.titel(getString(R.string.widget_navi)).apply { setPadding(ui.dp(8), 0, 0, 0) }) })
        val km = ui.zahl("—", if (gross) 40f else 26f); c.addView(km, ui.lp(oben = 8))
        val stopp = ui.text("", 15f, 600); c.addView(stopp, ui.lp(oben = 4))
        val prog = ui.leise(""); c.addView(prog, ui.lp(oben = 4))
        reg {
            val n = summary?.navi
            if (n != null && n.aktiv && n.naechsterStopp != null) {
                km.text = n.naechsterKm?.let { getString(R.string.navi_km, nf.format(it)) } ?: "—"
                stopp.text = getString(if (n.istZiel) R.string.navi_ziel else R.string.navi_stopp, n.naechsterStopp)
                prog.text = listOfNotNull(n.prognoseProzent?.let { getString(R.string.navi_prognose, nf.format(it)) },
                    if (n.eControl) LauncherNavi.EC_QUELLE else null).joinToString(" · ")
            } else { km.text = "—"; stopp.text = getString(R.string.navi_keine); prog.text = "" }
        }
        return c
    }

    internal fun MainActivity.waechter(gross: Boolean): View {
        val c = spalte()
        c.addView(LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; addView(ui.icon(R.drawable.ic_pn_shield, ui.p.aqua, 20)); addView(ui.titel(getString(R.string.widget_waechter)).apply { setPadding(ui.dp(8), 0, 0, 0) }) })
        val an = ui.zahl("—", if (gross) 40f else 26f); c.addView(an, ui.lp(oben = 8))
        val info = ui.leise(""); c.addView(info, ui.lp(oben = 4))
        reg {
            val w = summary?.waechter
            an.text = when (w?.an) { true -> getString(R.string.waechter_an); false -> getString(R.string.waechter_aus); null -> "—" }
            an.setTextColor(if (w?.an == true) ui.p.lime else ui.p.onSurface)
            info.text = listOfNotNull(if (w?.scharf == true) getString(R.string.waechter_scharf) else null,
                if (w?.aufnahme == true) getString(R.string.waechter_aufnahme) else null).joinToString(" · ")
        }
        return c
    }

    /** 0.1.40 (L2) Schloss: Zustand aus dem Kern (state.locked, nur lesen). */
    internal fun MainActivity.schlossKachel(gross: Boolean): View {
        val c = spalte()
        c.addView(LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; addView(ui.icon(R.drawable.ic_pn_lock, ui.p.aqua, 20)); addView(ui.titel(getString(R.string.widget_schloss)).apply { setPadding(ui.dp(8), 0, 0, 0) }) })
        val wert = ui.zahl("—", if (gross) 34f else 24f); c.addView(wert, ui.lp(oben = 8))
        reg {
            val zu = summary?.locked
            wert.text = when (zu) { true -> getString(R.string.schloss_zu); false -> getString(R.string.schloss_offen); null -> "—" }
            wert.setTextColor(when (zu) { true -> ui.p.lime; false -> ui.p.warning; null -> ui.p.onSurface })
        }
        return c
    }

    /** Ver-/Entriegeln nur in Panoptes (Launcher-Weg für Fahrzeugbefehle gesperrt): im Stand, nach Rückfrage. */
    internal fun MainActivity.schlossFrage() {
        if (!darfBedienen()) return
        AlertDialog.Builder(this).setTitle(R.string.widget_schloss).setMessage(R.string.schloss_frage)
            .setPositiveButton(R.string.in_panoptes) { _, _ -> oeffnePanoptes("vehicle") }
            .setNegativeButton(R.string.abbrechen, null).show()
    }

    /** 0.1.40 (L2) Laden: Ladezustand aus dem Kern (charging, nur lesen). */
    internal fun MainActivity.ladenKachel(gross: Boolean): View {
        val c = spalte()
        c.addView(LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; addView(ui.icon(R.drawable.ic_pn_plug, ui.p.aqua, 20)); addView(ui.titel(getString(R.string.widget_laden)).apply { setPadding(ui.dp(8), 0, 0, 0) }) })
        val wert = ui.zahl("—", if (gross) 34f else 24f); c.addView(wert, ui.lp(oben = 8))
        val info = ui.leise(""); c.addView(info, ui.lp(oben = 4))
        reg {
            val l = summary?.charging
            val soc = summary?.socPct?.let { "${Math.round(it)} %" }
            wert.text = if (l?.active == true) listOfNotNull(soc, l.kw?.let { String.format(Locale.getDefault(), "%.1f kW", it) }).joinToString(" · ").ifEmpty { getString(R.string.laden_aktiv) }
                else getString(R.string.laden_nicht)
            wert.setTextColor(if (l?.active == true) ui.p.lime else ui.p.onSurface)
            info.text = if (l?.active == true) listOfNotNull(l.targetPct?.let { getString(R.string.laden_ziel, Math.round(it).toInt()) },
                l.etaMin?.let { getString(R.string.laden_rest, Math.round(it).toInt()) }).joinToString(" · ") else soc ?: ""
        }
        return c
    }

    /** Live-Bild gibt es nur in Panoptes (Kamera-Daemon); dort gelten dessen Regeln. */
    internal fun MainActivity.liveAnsicht() = oeffnePanoptes("live")

    /** 0.1.44 (P2) Sprechen: öffnet die Sprachbefehle von Panoptes (Regeln, Mikrofon-Erlaubnis und Rückfrage dort). */
    internal fun MainActivity.sprachKachel(gross: Boolean): View {
        val c = spalte()
        c.addView(LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; addView(ui.icon(R.drawable.ic_pn_mikro, ui.p.aqua, if (gross) 30 else 22)); addView(ui.titel(getString(R.string.widget_sprache)).apply { setPadding(ui.dp(8), 0, 0, 0) }) })
        c.addView(ui.leise(getString(R.string.sprache_tipp), 15f), ui.lp(oben = 8))
        // 0.1.43.3 (Rang 7): „Was kann ich sagen?“ direkt aus der Kachel
        c.addView(ui.act(null, getString(R.string.sh_titel)) { SprachHilfeActivity.starten(this) }, ui.lp(-1, ui.bd(56), oben = 8))
        return c
    }

    /** Sprachbefehle von Panoptes (feste Komponente, exportiert); fehlt Panoptes, nur ein Hinweis. */
    internal fun MainActivity.sprechen() {
        val i = Intent().setClassName(Raster.PANOPTES, Raster.PANOPTES + ".sprache.SprachStart").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try { startActivity(i) } catch (_: Exception) { zeigeHinweis(getString(R.string.launch_failed)) }
    }

    /** 0.1.40 (L2) Live-Kamera: öffnet die Panoptes-Liveansicht (dort gelten deren Regeln). */
    internal fun MainActivity.kameraKachel(gross: Boolean): View = KameraKachel(this, ui, { reg(it) },
        { Kamera.erlaubt(summary?.gear, summary?.speedKmh) },
        { cam -> oeffnePanoptes("live", Kamera.EXTRA_KAMERA to cam.toString()) },
        { aufnahmenFenster() }, { zeigeHinweis(it) }).ansicht(gross)

    /** 0.1.43.4: Liste der Aufnahmen als großes Fenster (nur lesen, nur im Stand); Abspielen geschieht in Panoptes. */
    internal fun MainActivity.aufnahmenFenster() {
        if (!Kamera.erlaubt(summary?.gear, summary?.speedKmh)) { zeigeHinweis(getString(R.string.kamera_nur_stand)); return }
        val f = AufnahmenFenster(this, ui, { z, so -> client.aufnahmen(z, so) }, { id ->
            if (Kamera.erlaubt(summary?.gear, summary?.speedKmh) && Kamera.idGueltig(id)) { schliesseOverlay(); oeffnePanoptes("aufnahme_alle", Kamera.EXTRA_AUFNAHME to id) }
            else zeigeHinweis(getString(R.string.kamera_nur_stand))
        }, { id -> if (Kamera.idGueltig(id)) AufnahmeQrFenster(this, ui, id).zeigen() })
        zeigeOverlay(f.ansicht(kopf(getString(R.string.aufn_titel))))
    }

    /**
     * 0.1.41 (CP): CarPlay / Android Auto. Je Werks-App ein großer Knopf, Start im Vollbild (am Surf nicht teilbar).
     * Zustand („verbunden“) ist nicht ermittelbar und wird deshalb nicht gezeigt.
     */
    internal fun MainActivity.projektionKachel(gross: Boolean): View {
        val c = spalte()
        c.addView(ui.titel(getString(R.string.widget_projektion)))
        val knoepfe = LinearLayout(this).apply { orientation = if (gross) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL }
        projektionSichtbar().forEach { p ->
            val name = getString(if (p == Raster.CARPLAY) R.string.projektion_carplay else R.string.projektion_android_auto)
            knoepfe.addView(ui.act(R.drawable.ic_pn_play, name, primary = true) { starteProjektion(p) },
                if (gross) ui.lp(-1, ui.dp(64), oben = 8) else ui.lp(0, ui.dp(64), 1f, rechts = 6))
        }
        c.addView(knoepfe, ui.lp(-1, -2, oben = 4))
        if (gross) c.addView(ui.leise(getString(R.string.projektion_tipp), 15f), ui.lp(oben = 8))
        return c
    }

    /** Startbare Werks-Apps für CarPlay / Android Auto (auch über die belegte Rückfall-Activity). */
    internal fun MainActivity.projektionSichtbar(): List<String> = Projektion.sichtbar { startbar(it) || rueckfallIntent(it) != null }

    internal fun MainActivity.rueckfallIntent(p: String): Intent? {
        val a = Projektion.RUECKFALL[p] ?: return null
        val i = Intent(Intent.ACTION_MAIN).setComponent(android.content.ComponentName(p, a))
        return if (runCatching { packageManager.resolveActivity(i, 0) != null }.getOrDefault(false)) i else null
    }

    /** Immer Vollbild, nie geteilt (resizeableActivity=false, kein force_resizable). */
    internal fun MainActivity.starteProjektion(p: String) = starteVollbild(p)

    internal fun MainActivity.uhrKachel(gross: Boolean): View {
        val c = spalte().apply { gravity = Gravity.CENTER_VERTICAL }
        c.addView(ui.titel(getString(R.string.widget_uhr)))
        val zeit = ui.zahl("", if (gross) 64f else 34f); c.addView(zeit, ui.lp(oben = 2))   // 34: das Datum passt darunter
        val datum = ui.leise("", 15f); c.addView(datum)
        reg {
            val d = Date()
            zeit.text = SimpleDateFormat("HH:mm", Locale.getDefault()).format(d)
            datum.text = SimpleDateFormat("EEEE, d. MMMM", Locale.getDefault()).format(d)
        }
        return c
    }

    /** Medien-Karte: Quelle, Cover, Titel, Fortschritt, Knöpfe. Daten nur aus der Android-Mediensitzung (mit Zugriff). */
    internal fun MainActivity.medienKarte(e: Element): View {
        // Fixrunde 0.1.43b (G1): flache Karte (Vorlage Fahrzeug) mit schmalem Rand, Knopf direkt unter dem Titel (Platzregeln.kt)
        val flach = MusikKartePlatz.flach(e.h)
        val c = spalte(if (flach) MusikKartePlatz.RAND_FLACH else 20)
        val quelle = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val qIcon = ImageView(this); val qName = ui.text("", 18f, 700)
        quelle.addView(qIcon, ui.lp(ui.dp(30), ui.dp(30), rechts = 10)); quelle.addView(qName, ui.lp(0, -2, 1f))
        c.addView(ui.titel(getString(R.string.widget_musik)))
        c.addView(quelle, ui.lp(oben = 10))
        // 0.1.41 (LM, E2E M3): ohne Zugriff Hinweis + Knopf direkt unter dem Titel, damit er bei jeder Größe und
        // Dichte sichtbar bleibt (vorher ganz unten, bei „Größer“ abgeschnitten); auch der Hinweistext öffnet die Seite.
        // Erteilt wird der Zugriff nur dort vom Nutzer, nie per Befehl.
        qName.maxLines = 2
        val zugriff = ui.act(R.drawable.ic_pn_settings, getString(R.string.medien_zugriff_erlauben)) { zugriffSeite() }
        if (flach) {
            zugriff.orientation = LinearLayout.HORIZONTAL; zugriff.minimumHeight = ui.bd(MusikKartePlatz.KNOPF_FLACH)
            zugriff.setPadding(ui.dp(10), ui.dp(2), ui.dp(10), ui.dp(2))
            (zugriff.getChildAt(1) as? TextView)?.apply { setPadding(ui.dp(8), 0, 0, 0); maxLines = 1 }
            zugriff.contentDescription = getString(R.string.medien_zugriff_hinweis)
            c.addView(zugriff, c.childCount - 1, ui.lp(-1, -2, oben = 6))   // vor die Quellen-Zeile
        } else c.addView(zugriff, ui.lp(-1, -2, oben = 8))
        val cover = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true
            background = GradientDrawable().apply { cornerRadius = ui.radius(Mass.RADIUS_MITTEL); setColor(ui.p.act) }
        }
        val coverGross = e.h >= 3
        val coverRahmen = FrameLayout(this).apply { addView(cover, FrameLayout.LayoutParams(ui.dp(if (coverGross) 170 else 96), ui.dp(if (coverGross) 170 else 96), Gravity.CENTER)) }
        if (e.h >= 2) c.addView(coverRahmen, ui.lp(-1, 0, 1f, oben = 10))
        val titel = ui.zahl("—", 22f).apply { ellipsize = android.text.TextUtils.TruncateAt.END }
        val kuenstler = ui.leise("", 15f).apply { maxLines = 1 }
        c.addView(titel, ui.lp(oben = 10)); c.addView(kuenstler, ui.lp(oben = 2))
        val balken = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000; progressTintList = android.content.res.ColorStateList.valueOf(ui.p.lime)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(ui.p.line)
        }
        c.addView(balken, ui.lp(-1, ui.dp(10), oben = 10))
        val tasten = LinearLayout(this).apply { gravity = Gravity.CENTER }
        val playPause = ui.act(R.drawable.ic_pn_play, null, primary = true) { medienTaste(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) }
        tasten.addView(ui.act(R.drawable.ic_pn_prev, null) { medienTaste(KeyEvent.KEYCODE_MEDIA_PREVIOUS) }.apply { contentDescription = getString(R.string.musik_zurueck) }, ui.lp(ui.dp(72), ui.dp(64), rechts = 12))
        tasten.addView(playPause.apply { contentDescription = getString(R.string.musik_pause) }, ui.lp(ui.dp(84), ui.dp(72), rechts = 12))
        tasten.addView(ui.act(R.drawable.ic_pn_next, null) { medienTaste(KeyEvent.KEYCODE_MEDIA_NEXT) }.apply { contentDescription = getString(R.string.musik_weiter) }, ui.lp(ui.dp(72), ui.dp(64)))
        c.addView(tasten, ui.lp(-1, -2, oben = 12))
        reg {
            val m = medien
            val erlaubt = MedienQuelle.zugriffErlaubt(this)
            // M1: ohne Zugriff Titel vom Kern; Knopf zur Android-Seite nur außerhalb des BYD (dort gesperrt)
            val modus = MusikAnzeige.modus(erlaubt, kernMusik.liefert(System.currentTimeMillis()), byd)
            val knopf = modus == MusikAnzeige.Modus.ZUGRIFF
            val daten = modus == MusikAnzeige.Modus.LOKAL || modus == MusikAnzeige.Modus.KERN
            val ohne = if (daten) View.VISIBLE else View.GONE
            zugriff.visibility = if (knopf) View.VISIBLE else View.GONE
            coverRahmen.visibility = ohne; titel.visibility = ohne; kuenstler.visibility = ohne
            balken.visibility = if (modus == MusikAnzeige.Modus.LOKAL) View.VISIBLE else View.GONE
            val kompakt = MusikKartePlatz.kompakt(e.h, !knopf)
            quelle.visibility = if (kompakt) View.GONE else View.VISIBLE; tasten.visibility = if (kompakt) View.GONE else View.VISIBLE
            quelle.setOnClickListener(when (modus) {
                MusikAnzeige.Modus.ZUGRIFF -> View.OnClickListener { zugriffSeite() }
                MusikAnzeige.Modus.OHNE_TITEL -> View.OnClickListener { zugriffErklaeren() }
                else -> null
            })
            if (m == null) {
                qIcon.setImageDrawable(null)
                qName.text = getString(when (modus) {
                    MusikAnzeige.Modus.ZUGRIFF -> R.string.medien_zugriff_hinweis
                    MusikAnzeige.Modus.OHNE_TITEL -> R.string.medien_kern_fehlt
                    else -> R.string.medien_nichts
                })
                // 0.1.41 (Nachtest N1): der Hinweis ist ein ganzer Satz; bis 4 Zeilen (flache Karte 2) statt nach 2 abgeschnitten
                qName.maxLines = if (daten) 2 else if (MusikKartePlatz.flach(e.h)) 2 else 4; qName.textSize = if (daten) 18f else 16f
                titel.text = "—"; kuenstler.text = ""; balken.progress = 0; cover.setImageDrawable(null)
            } else {
                qIcon.setImageDrawable(appsNachPaket[m.paket]?.icon); qName.text = appName(m.paket)
                qName.maxLines = 2; qName.textSize = 18f
                titel.text = m.titel ?: "—"; kuenstler.text = m.kuenstler ?: ""
                balken.progress = MedienQuelle.fortschritt(m.positionMs, m.dauerMs) ?: 0
                if (m.cover != null) cover.setImageBitmap(m.cover) else cover.setImageDrawable(appsNachPaket[m.paket]?.icon)
            }
            ((playPause.getChildAt(0)) as? ImageView)?.setImageDrawable(ContextCompat.getDrawable(this, if (m?.spielt == true) R.drawable.ic_pn_pause else R.drawable.ic_pn_play)?.mutate()?.also { it.setTint(ui.p.onPrimary) })
        }
        return c
    }

    internal fun MainActivity.ordnerKachel(e: Element): View {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; background = ui.karte(); setPadding(ui.dp(6), ui.dp(8), ui.dp(6), ui.dp(8))
            isClickable = true; foreground = ui.welle()
        }
        val g = GridLayout(this).apply { columnCount = 2 }
        e.apps.take(4).forEach { p ->
            g.addView(ImageView(this).apply { setImageDrawable(appsNachPaket[p]?.icon) }, GridLayout.LayoutParams().apply { width = ui.dp(30); height = ui.dp(30); setMargins(ui.dp(3), ui.dp(3), ui.dp(3), ui.dp(3)) })
        }
        c.addView(g)
        c.addView(ui.text(e.name ?: "", 13f, 600, ui.p.onSurfaceVariant).apply { maxLines = 1; gravity = Gravity.CENTER; setPadding(0, ui.dp(4), 0, 0) })
        c.setOnClickListener { ordnerOeffnen(e) }
        c.setOnLongClickListener { langerDruck(e); true }
        return c
    }

    internal fun MainActivity.zeigeOverlay(inhalt: View, breit: Boolean = true) {
        schliesseOverlay()
        val o = FrameLayout(this).apply {
            setBackgroundColor(Color.argb(if (ui.p.hell) 90 else 170, 0, 0, 0)); isClickable = true
            setOnClickListener { schliesseOverlay() }
        }
        val karte = FrameLayout(this).apply {
            background = GradientDrawable().apply { cornerRadius = ui.radius(Mass.RADIUS_GROSS); setColor(ui.p.surface); setStroke(ui.dp(1), ui.p.line) }
            isClickable = true
            addView(inhalt, FrameLayout.LayoutParams(-1, -1))
        }
        o.addView(karte, if (breit) FrameLayout.LayoutParams(-1, -1).apply { setMargins(ui.dp(40), ui.dp(30), ui.dp(40), ui.dp(30)) }
        else FrameLayout.LayoutParams(ui.dp(560), -2, Gravity.CENTER))
        root.addView(o, FrameLayout.LayoutParams(-1, -1))
        // 0.1.43.3 (A8): Fenster blendet kurz ein (ohne Bewegung: sofort)
        val ein = Bewegung.dauer(this, Bewegung.KURZ)
        if (ein > 0) { o.alpha = 0f; o.animate().alpha(1f).setDuration(ein).start() }
        overlay = o
    }

    internal fun MainActivity.schliesseOverlay() { overlay?.let { root.removeView(it) }; overlay = null; klimaFeldZeichnen = null }

    internal fun MainActivity.kopf(titel: String, rechts: View? = null) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(ui.zahl(titel, 26f), ui.lp(0, -2, 1f))
        rechts?.let { addView(it, ui.lp(rechts = 12)) }
        addView(ui.act(R.drawable.ic_pn_close, null) { schliesseOverlay() }, ui.lp(ui.dp(64), ui.dp(64)))
    }

    internal fun MainActivity.schubladenMenue(p: String) {
        val punkte = mutableListOf<Pair<String, () -> Unit>>(getString(R.string.app_info) to { appInfo(p) })
        if (p != Raster.PANOPTES) punkte += nebenPunkt(p)
        if (darfBedienen()) {
            punkte += (if (p in layout.dock) getString(R.string.aus_dock) else getString(R.string.zum_dock)) to {
                aendern(if (p in layout.dock) Raster.dockEntfernen(layout, p) else Raster.dockHinzufuegen(layout, p)); schliesseOverlay(); baueAlles()
            }
            punkte += (if (p in layout.schnell) getString(R.string.aus_schnell) else getString(R.string.zur_schnell)) to {
                aendern(if (p in layout.schnell) Raster.schnellEntfernen(layout, p) else Raster.schnellHinzufuegen(layout, p)); schliesseOverlay(); baueAlles()
            }
            punkte += nebenText(p) to { aendern(Raster.nebenUmschalten(layout, p)) }
            punkte += getString(R.string.auf_startseite) to {
                val n = Raster.appHinzufuegen(layout, seite, p); if (n === layout) zeigeHinweis(getString(R.string.kein_platz)); aendern(n); schliesseOverlay(); zeichneSeite()
            }
        }
        auswahl(appName(p), punkte)
    }

    /** Langer Druck in Dock oder Reiterleiste: App-Info, entfernen, sortieren. Der BYD-Rückweg ist nie dabei. */
    internal fun MainActivity.leistenMenue(p: String, schnell: Boolean) {
        val punkte = mutableListOf<Pair<String, () -> Unit>>(getString(R.string.app_info) to { appInfo(p) })
        if (p != Raster.PANOPTES) punkte += nebenPunkt(p)
        if (darfBedienen()) {
            punkte += getString(if (schnell) R.string.aus_schnell else R.string.aus_dock) to {
                aendern(if (schnell) Raster.schnellEntfernen(layout, p) else Raster.dockEntfernen(layout, p)); baueAlles()
            }
            punkte += nebenText(p) to { aendern(Raster.nebenUmschalten(layout, p)) }
            punkte += getString(R.string.nach_links) to { aendern(if (schnell) Raster.schnellVerschieben(layout, p, -1) else Raster.dockVerschieben(layout, p, -1)); baueAlles() }
            punkte += getString(R.string.nach_rechts) to { aendern(if (schnell) Raster.schnellVerschieben(layout, p, 1) else Raster.dockVerschieben(layout, p, 1)); baueAlles() }
        }
        auswahl(appName(p), punkte)
    }

    /** Menüpunkt „Neben dem Launcher: an/aus“ für diese App (kehrt die Einstellung nur für sie um). */
    internal fun MainActivity.nebenText(p: String) = getString(R.string.neben_app) + ": " +
        getString(if (Raster.oeffnetNeben(layout, p)) R.string.an else R.string.aus)

    internal fun MainActivity.ordnerOeffnen(e: Element) {
        val c = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(24), ui.dp(18), ui.dp(24), ui.dp(24)) }
        c.addView(kopf(e.name ?: ""))
        val g = GridLayout(this).apply { columnCount = 4 }
        e.apps.forEach { p ->
            g.addView(appKnopf(p, mitName = true, gross = 64) { lange ->
                if (!lange) { schliesseOverlay(); starteApp(p) }
                else {
                    val punkte = mutableListOf<Pair<String, () -> Unit>>(getString(R.string.app_info) to { appInfo(p) })
                    if (darfBedienen()) punkte += getString(R.string.aus_ordner) to {
                        val n = Raster.ausOrdner(layout, e.id, p); if (n === layout) zeigeHinweis(getString(R.string.kein_platz)); aendern(n); schliesseOverlay(); zeichneSeite()
                    }
                    auswahl(appName(p), punkte)
                }
            }, GridLayout.LayoutParams().apply { width = ui.dp(120); height = ui.dp(124); setMargins(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4)) })
        }
        c.addView(g, ui.lp(oben = 12))
        zeigeOverlay(c, breit = false)
    }
