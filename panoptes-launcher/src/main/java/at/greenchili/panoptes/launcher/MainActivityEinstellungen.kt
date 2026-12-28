package at.greenchili.panoptes.launcher

import android.app.AlertDialog
import android.content.Context.MODE_PRIVATE
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import at.greenchili.panoptes.launcher.MainActivity.Companion.KEY_BASIS
import at.greenchili.panoptes.launcher.MainActivity.Companion.KEY_HOME_ANGEBOTEN
import at.greenchili.panoptes.launcher.MainActivity.Companion.KEY_KENNT_KERN
import at.greenchili.panoptes.launcher.MainActivity.Companion.KEY_LAYOUT
import at.greenchili.panoptes.launcher.MainActivity.Companion.KEY_LAYOUT_KAPUTT
import at.greenchili.panoptes.launcher.MainActivity.Companion.KEY_LOKAL_ZEIT
import at.greenchili.panoptes.launcher.MainActivity.Companion.KEY_OFFEN
import at.greenchili.panoptes.launcher.MainActivity.Companion.KEY_PROJEKTION_ERGAENZT
import at.greenchili.panoptes.launcher.MainActivity.Companion.KEY_RUECK_BIS
import at.greenchili.panoptes.launcher.MainActivity.Companion.KEY_RUECK_GROESSE
import at.greenchili.panoptes.launcher.MainActivity.Companion.KEY_RUECK_LAYOUT
import at.greenchili.panoptes.launcher.MainActivity.Companion.KEY_RUECK_TEXT
import at.greenchili.panoptes.launcher.MainActivity.Companion.KEY_RUECK_ZUSTAND
import at.greenchili.panoptes.launcher.MainActivity.Companion.KEY_VORLAGE_GEFRAGT
import at.greenchili.panoptes.launcher.MainActivity.Companion.PREFS
import at.greenchili.panoptes.launcher.MainActivity.Companion.REQ_BILD
import at.greenchili.panoptes.launcher.MainActivity.Companion.REQ_EXPORT
import at.greenchili.panoptes.launcher.MainActivity.Companion.REQ_IMPORT
import at.greenchili.panoptes.launcher.MainActivity.Companion.REQ_STANDORT
import at.greenchili.panoptes.launcher.MainActivity.Companion.UPDATE_TAKT_MS
import at.greenchili.panoptes.launcher.MainActivity.Frageknopf

/*
 * Teil der MainActivity: Einstellungen, Rückfragen, Vorlagen, Layout-Rückweg und Kern-Abgleich, Auffrischen, Hintergrund, Standort.
 *
 * Q-5 (0.1.43.41): reine Verschiebung aus MainActivity.kt. Die Funktionen sind Erweiterungen
 * der MainActivity und laufen wie vorher auf derselben Activity; Zustand, Lebenszyklus und alles
 * mit this@MainActivity bleiben in der Klasse. Einrückung absichtlich wie in der Klasse.
 */


    internal fun MainActivity.einstellungen(erweitert: Boolean = false) {
        val c = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(24), ui.dp(18), ui.dp(24), ui.dp(24)) }
        c.addView(kopf(getString(if (erweitert) R.string.erweitert else R.string.reiter_einstellungen)))
        val liste = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun zeile(res: Int, text: String, f: () -> Unit) = liste.addView(ui.act(res, text) { f() }.apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL or Gravity.START
            (getChildAt(1) as? TextView)?.apply { setPadding(ui.dp(14), 0, 0, 0); textSize = 16f * ui.bedien; gravity = Gravity.START or Gravity.CENTER_VERTICAL }
        }, ui.lp(-1, ui.bd(64), oben = 8))
        fun gruppe(text: Int) = liste.addView(ui.titel(getString(text)), ui.lp(-1, oben = 20))
        fun schalter(text: Int, an: Boolean) = getString(text) + ": " + getString(if (an) R.string.an else R.string.aus)
        // 0.1.38.14 (P4, Zielgruppe 50+): oben nur, was man im Alltag braucht; Seltenes unter „Mehr“ (nichts fällt weg)
        // E5 (13.11.): oben genau die 5 Zeilen aus Einstellungen.OBEN, in dieser Reihenfolge, dann „Mehr“
        if (!erweitert) {
            zeile(R.drawable.ic_pn_home, getString(R.string.einr_titel)) { if (darfBedienen()) EinrichtungActivity.starten(this) }
            zeile(R.drawable.ic_pn_apps, getString(R.string.launcher_groesse) + ": " + groesseName(LauncherGroesse.wahl(this))) { if (darfBedienen()) groesseWaehlen() }
            // 0.1.44 (P1): „Große Bedienung“ (GrosseBedienung.kt) und geführte Einrichtung (Einrichtung.kt)
            zeile(R.drawable.ic_pn_star, schalter(R.string.gross_titel, GrosseBedienung.an(this))) {
                val an = !GrosseBedienung.an(this); GrosseBedienung.setzen(this, an)
                // E5: ein noch unverändertes Werks-Layout wird mit „Großer Bedienung“ zu „Einfach“; eigene Layouts bleiben
                val v = ErstStart.vorlage(an, getSharedPreferences(PREFS, MODE_PRIVATE).contains(KEY_LAYOUT))
                if (v != null && darfBedienen(still = true)) { vorlageSetzen(v); return@zeile }
                baueAlles(); einstellungen(); zeigeHinweis(getString(R.string.gross_hinweis)) }
            zeile(R.drawable.ic_pn_nav, getString(R.string.navi_app) + ": " + (naviWahl()?.let { appName(it) } ?: getString(R.string.navi_app_auto))) { naviWaehlen() }
            zeile(R.drawable.ic_pn_map, getString(R.string.hintergrund)) { if (darfBedienen()) hintergrundWaehlen() }
            zeile(R.drawable.ic_pn_settings, getString(R.string.erweitert)) { einstellungen(erweitert = true) }
        } else {
            zeile(R.drawable.ic_pn_close, getString(R.string.zurueck)) { einstellungen() }
            // 0.1.43.49 (M6): dieselben Zeilen, nach Bereichen mit Zwischenüberschrift geordnet
            // 0.1.40 (E2E M2): Beim Hintergrund „Cockpit“ gilt immer das dunkle Cockpit-Design → gesperrt mit Hinweis statt wirkungslos
            val cockpit = layout.hintergrund == "cockpit"
            gruppe(R.string.grp_aussehen)
            // 0.1.40 (L2) „Selbst gestalten“: alles hier unter „Erweitert“, oben bleibt es einfach
            zeile(R.drawable.ic_pn_star, getString(R.string.design) + ": " + (if (cockpit) getString(R.string.design_cockpit) else designName(layout.design))) {
                if (cockpit) zeigeHinweis(getString(R.string.design_cockpit_hinweis)) else if (darfBedienen()) designWaehlen() }
            zeile(R.drawable.ic_pn_star, getString(R.string.akzent) + ": " + (if (cockpit) getString(R.string.design_cockpit) else akzentName(layout.akzent))) {
                if (cockpit) zeigeHinweis(getString(R.string.design_cockpit_hinweis)) else if (darfBedienen()) akzentWaehlen() }
            // 0.1.41 (LA): Tag/Nacht automatisch (Standard aus) und Layout-Vorlagen
            zeile(R.drawable.ic_pn_star, if (cockpit) getString(R.string.tagnacht) + ": " + getString(R.string.design_cockpit) else schalter(R.string.tagnacht, TagNacht.an(this))) {
                if (cockpit) zeigeHinweis(getString(R.string.design_cockpit_hinweis)) else if (darfBedienen()) tagNachtUmschalten() }
            zeile(R.drawable.ic_pn_map, getString(R.string.bild_waehlen)) { if (darfBedienen()) bildWaehlen() }
            if (layout.hintergrund == "eigen")
                zeile(R.drawable.ic_pn_map, getString(R.string.abdunkelung) + ": " + schleierName(Schleier.wahl(this))) { if (darfBedienen()) schleierWaehlen() }
            zeile(R.drawable.ic_pn_apps, getString(R.string.abstand) + ": " + abstandName(layout.abstand)) { if (darfBedienen()) abstandWaehlen() }
            // 0.1.43.3 (A8): „Weniger Bewegung“ (ab Werk aus) schaltet alle Übergänge ab
            zeile(R.drawable.ic_pn_star, schalter(R.string.weniger_bewegung, Bewegung.weniger(this))) {
                Bewegung.setzen(this, !Bewegung.weniger(this)); einstellungen(erweitert = true); zeigeHinweis(getString(R.string.weniger_bewegung_hinweis)) }
            zeile(R.drawable.ic_pn_clock, getString(R.string.stand_uhr) + ": " + standUhrName(StandUhr.minuten(this))) { standUhrWaehlen() }
            gruppe(R.string.grp_startseite)
            // E5: aus der oberen Liste hierher: Startseiten bearbeiten, Layout-Vorlage, Klima im Dock, 3D-Fahrzeug
            zeile(R.drawable.ic_pn_edit, getString(R.string.bearbeiten)) { if (darfBedienen()) { bearbeiten = true; baueAlles() } }
            zeile(R.drawable.ic_pn_apps, getString(R.string.vorlage)) { if (darfBedienen()) vorlageWaehlen() }
            zeile(R.drawable.ic_pn_thermo, schalter(R.string.zeige_klima, layout.zeigeKlima)) { if (darfBedienen()) { aendern(layout.copy(zeigeKlima = !layout.zeigeKlima)); baueAlles(); einstellungen(erweitert = true) } }
            zeile(R.drawable.ic_pn_status, schalter(R.string.zeige_status, layout.zeigeStatus)) { if (darfBedienen()) { aendern(layout.copy(zeigeStatus = !layout.zeigeStatus)); baueAlles(); einstellungen(erweitert = true) } }
            zeile(R.drawable.ic_pn_apps, schalter(R.string.zeige_reiter, layout.zeigeReiter)) { if (darfBedienen()) { aendern(layout.copy(zeigeReiter = !layout.zeigeReiter)); baueAlles(); einstellungen(erweitert = true) } }
            zeile(R.drawable.ic_pn_apps, schalter(R.string.neben_alle, layout.nebeneinander)) { if (darfBedienen()) { aendern(layout.copy(nebeneinander = !layout.nebeneinander)); baueAlles(); einstellungen(erweitert = true) } }
            zeile(R.drawable.ic_pn_nav, getString(R.string.spalte_titel)) { if (darfBedienen()) spalteWaehlen() }
            // 0.1.44 (P1): dritter Bereich im Split, Startseite je Zustand automatisch
            zeile(R.drawable.ic_pn_apps, getString(R.string.p1_split_titel) + ": " + (layout.splitDritte?.let { kachelName(it) } ?: getString(R.string.aus))) { if (darfBedienen()) splitDritteWaehlen() }
            zeile(R.drawable.ic_pn_car, schalter(R.string.p1_zustand_auto, zustandAuto())) { zustandAutoUmschalten() }
            // 0.1.43.52 „Fahrt 3D“: selbst zwischen Fahren und Parken wechseln (ab Werk an); nur, wenn die Vorlage benutzt wird
            if (Raster.hatWidget(layout, Kachel.FAHRT3D)) zeile(R.drawable.ic_pn_map, schalter(R.string.fahrt3d_auto, FahrtAnsicht.auto(this))) {
                if (darfBedienen()) { FahrtAnsicht.autoSetzen(this, !FahrtAnsicht.auto(this)); baueAlles(); einstellungen(erweitert = true) } }
            // 0.1.44 (P4): Fahrerprofile (ab Werk eines), Sitzposition nur gelesen
            zeile(R.drawable.ic_pn_auto_seite, getString(R.string.profil_titel) + ": " + profilKachel.name(Fahrerprofile.stand(this).aktiv)) { profilDialog() }
            gruppe(R.string.grp_musik)
            zeile(R.drawable.ic_pn_music, schalter(R.string.medien_zugriff, MedienQuelle.zugriffErlaubt(this))) { zugriffErklaeren() }
            zeile(R.drawable.ic_pn_play, schalter(R.string.musik_weiterspielen, MusikStart.an(this))) { MusikStart.umschalten(this); einstellungen(erweitert = true) }
            // 0.1.43.3 (Rang 7): Assistent-Knopf (erscheint nur, wenn Sprachbefehle in Panoptes an sind) und Hilfe
            zeile(R.drawable.ic_pn_mikro, schalter(R.string.sh_knopf_zeigen, Sprache.knopfSchalter(this))) {
                Sprache.knopfSetzen(this, !Sprache.knopfSchalter(this)); baueAlles(); sprachKnopf.aktualisieren(); einstellungen(erweitert = true) }
            zeile(R.drawable.ic_pn_mikro, getString(R.string.sh_titel)) { SprachHilfeActivity.starten(this) }
            gruppe(R.string.grp_auto)
            zeile(R.drawable.ic_pn_car, schalter(R.string.zeige_3d, layout.zeige3d)) { if (darfBedienen()) { aendern(layout.copy(zeige3d = !layout.zeige3d)); baueAlles(); einstellungen(erweitert = true) } }
            // 0.1.44 (D1): Grundform der eigenen Fahrzeug-Ansicht (Automatisch = aus dem Modell)
            zeile(R.drawable.ic_pn_car, getString(R.string.fahrzeug_form) + ": " + formName(FahrzeugStart.formWahl(this))) { formWaehlen() }
            // 0.1.41 (LC): Kombi-Knopf und Seitenblick (KombiSeitenblick.kt), beide ab Werk aus
            zeile(R.drawable.ic_pn_nav, schalter(R.string.kombi_einstellung, kombiKnopfAn())) { if (darfBedienen()) kombiEinstellung() }
            zeile(R.drawable.ic_pn_camera, getString(R.string.seitenblick_titel)) { if (darfBedienen()) seitenblickFragen() }
            gruppe(R.string.grp_zusatz)
            // 0.1.42 (L48): Selbststeuerung und Stand-Uhr, ab Werk aus
            zeile(R.drawable.ic_pn_auto_seite, getString(R.string.selbst_titel) + ": " + getString(if (Selbststeuerung.wahl(this).irgendeine) R.string.an else R.string.aus)) { selbstWaehlen() }
            // 0.1.41 (LO): Leiste über allen Apps (Haus, Lautstärke), Standard aus
            zeile(R.drawable.ic_pn_home, getString(R.string.schnell_titel) + ": " + schnellName(Schnellleiste.wahl(this))) { if (darfBedienen()) schnellleisteWaehlen() }
            // 0.1.44 (P1): Bedienungshilfe für Zurück / Letzte App – nur die Android-Seite öffnen, einschalten tut der Nutzer
            zeile(R.drawable.ic_pn_zurueck, schalter(R.string.hilfe_einstellung, PanoptesBedienhilfe.aktiv != null)) { bedienhilfeErklaeren() }
            zeile(R.drawable.ic_pn_apps, getString(R.string.datei_qr_titel)) { if (darfBedienen()) DateiQrFenster(this, ui).zeigen() }   // 0.1.43.4 F7: Datei per QR
            gruppe(R.string.grp_sichern)
            zeile(R.drawable.ic_pn_route, getString(R.string.exportieren)) { exportieren() }
            zeile(R.drawable.ic_pn_plus, getString(R.string.importieren)) { if (darfBedienen()) importieren() }
            zeile(R.drawable.ic_pn_close, getString(R.string.zuruecksetzen)) { if (darfBedienen()) zuruecksetzenFragen() }
            zeile(R.drawable.ic_pn_info, getString(R.string.app_info)) { appInfo(packageName) }
        }
        liste.addView(ui.leise(getString(R.string.rueckweg_hinweis), 14f), ui.lp(oben = 14))
        c.addView(ScrollView(this).apply { addView(liste) }, ui.lp(-1, 0, 1f, oben = 8))
        zeigeOverlay(c, breit = false)
        (c.parent as? View)?.layoutParams = FrameLayout.LayoutParams(ui.dp(620), -1, Gravity.CENTER).apply { setMargins(0, ui.dp(30), 0, ui.dp(30)) }
    }

    internal fun MainActivity.groesseName(w: String) = getString(when (w) {
        LauncherGroesse.KLEINER -> R.string.groesse_kleiner
        LauncherGroesse.GROESSER -> R.string.groesse_groesser
        else -> R.string.groesse_auto
    })

    /** 0.1.38.14: Größe wie beim Tacho; der Launcher baut sich danach neu auf (gleich sichtbar), nichts sonst ändert sich. */
    internal fun MainActivity.groesseWaehlen() {
        val jetzt = LauncherGroesse.wahl(this)
        auswahl(getString(R.string.launcher_groesse), LauncherGroesse.WAHL.map { w ->
            (if (w == jetzt) "✓ " + groesseName(w) else groesseName(w)) to {
                schliesseOverlay()
                if (w != jetzt) { LauncherGroesse.speichern(this, w); recreate() }
            }
        }, fuss = getString(R.string.groesse_hinweis))
    }

    internal fun MainActivity.hintergrundWaehlen() {
        val a = appearance
        val optionen = (Raster.hintergrundWahl(a?.hintergrundBild == true, a?.hintergrundVideo == true, EigenesBild.da(filesDir)) + Motive.WERTE).map { it to hgName(it) }
        auswahl(getString(R.string.hintergrund), optionen.map { (w, t) -> (if (w == layout.hintergrund) "✓ $t" else t) to { schliesseOverlay(); aendern(Raster.hintergrund(layout, w)); baueAlles() } },
            fuss = getString(R.string.hg_hinweis))
    }

    internal fun MainActivity.hgName(w: String) = Motive.nummer(w)?.let { getString(R.string.hg_motiv) + ": " + getString(motivNamen[it - 1]) } ?: getString(when (w) {
        "cockpit" -> R.string.hg_cockpit; "bild" -> R.string.hg_bild; "video" -> R.string.hg_video; "eigen" -> R.string.hg_eigen
        else -> R.string.hg_panoptes
    })

    internal fun MainActivity.designName(d: String) = getString(when (d) {
        "dunkel" -> R.string.design_dunkel; "hell" -> R.string.design_hell; "kontrast" -> R.string.design_kontrast
        "nacht" -> R.string.design_nacht; else -> R.string.design_auto
    })

    internal fun MainActivity.akzentName(a: String?): String {
        val i = Raster.AKZENTE.indexOf(a)
        return if (i >= 0) getString(akzentNamen[i]) else getString(R.string.akzent_standard)
    }

    internal fun MainActivity.schleierName(w: String) = getString(when (w) {
        Schleier.SCHWACH -> R.string.abdunkelung_schwach; Schleier.STARK -> R.string.abdunkelung_stark; else -> R.string.abdunkelung_auto
    })

    /** 0.1.40 (E2E M1): Stärke des Schleiers über dem eigenen Bild; nur im Launcher gespeichert, nie exportiert. */
    internal fun MainActivity.schleierWaehlen() = auswahl(getString(R.string.abdunkelung), Schleier.WAHL.map { w ->
        ((if (w == Schleier.wahl(this)) "✓ " else "") + schleierName(w)) to {
            Schleier.speichern(this, w); schliesseOverlay(); baueAlles(); einstellungen(erweitert = true)
        }
    }, fuss = getString(R.string.abdunkelung_hinweis))

    internal fun MainActivity.abstandName(a: String) = getString(when (a) { "eng" -> R.string.abstand_eng; "weit" -> R.string.abstand_weit; else -> R.string.abstand_normal })

    /** Nach einer Design-Wahl: speichern, neu aufbauen, „Erweitert“ wieder zeigen (gleich sichtbar). */
    internal fun MainActivity.gestaltet(neu: StartLayout) { schliesseOverlay(); aendern(neu); baueAlles(); einstellungen(erweitert = true) }

    internal fun MainActivity.designWaehlen() = auswahl(getString(R.string.design), Raster.DESIGNS.map { d ->
        ((if (d == layout.design) "✓ " else "") + designName(d)) to { gestaltet(Raster.design(layout, d)) }
    })

    internal fun MainActivity.akzentWaehlen() = auswahl(getString(R.string.akzent),
        listOf(((if (layout.akzent == null) "✓ " else "") + getString(R.string.akzent_standard)) to { gestaltet(Raster.akzent(layout, null)) }) +
            Raster.AKZENTE.map { h -> ((if (h == layout.akzent) "✓ " else "● ") + akzentName(h)) to { gestaltet(Raster.akzent(layout, h)) } })

    internal fun MainActivity.abstandWaehlen() = auswahl(getString(R.string.abstand), Raster.ABSTAENDE.map { a ->
        ((if (a == layout.abstand) "✓ " else "") + abstandName(a)) to { gestaltet(Raster.abstand(layout, a)) }
    })

    internal fun MainActivity.spalteWaehlen() {
        val teile = Raster.SPALTE_TEILE
        val namen = intArrayOf(R.string.spalte_akku, R.string.spalte_reichweite, R.string.spalte_gang, R.string.spalte_waechter,
            R.string.spalte_musik, R.string.spalte_uhr, R.string.spalte_kamera).map { getString(it) }.toTypedArray()
        val an = BooleanArray(teile.size) { teile[it] in layout.spalte }
        AlertDialog.Builder(this).setTitle(R.string.spalte_titel)
            .setMultiChoiceItems(namen, an) { _, i, ja -> an[i] = ja }
            .setPositiveButton(android.R.string.ok) { _, _ -> if (darfBedienen()) gestaltet(Raster.spalte(layout, teile.filterIndexed { i, _ -> an[i] })) }
            .setNegativeButton(R.string.abbrechen, null).show()
    }

    /** Eigenes Hintergrundbild: Datei oder USB-Stick über die Android-Dateiauswahl; wird verkleinert gespeichert. */
    internal fun MainActivity.bildWaehlen() {
        val wege = listOf(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"),
            Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"))
        for (w in wege) {
            try { @Suppress("DEPRECATION") startActivityForResult(w, REQ_BILD); return } catch (_: Exception) {}
        }
        zeigeHinweis(getString(R.string.keine_dateiwahl))
    }

    internal fun MainActivity.zuruecksetzenFragen() = frage(getString(R.string.zuruecksetzen), getString(R.string.zuruecksetzen_frage), listOf(
        Frageknopf(getString(R.string.abbrechen)) {},
        Frageknopf(getString(R.string.zuruecksetzen), hervor = true) { if (darfBedienen()) layoutTauschen(Raster.standard(appearance?.startAnsicht), getString(R.string.zurueckgesetzt)) }))

    /**
     * Rundgang 08.12. (U-8): Rückfrage im Stil des Launchers (Karte in der Palette, große Knöpfe, mind. Tippfläche)
     * statt des Android-Standardfensters mit kleinen Textknöpfen. Eigene Ebene ÜBER einem offenen Fenster (wie vorher
     * der Android-Dialog): „Abbrechen“ oder Tipp daneben schließt nur die Frage, das Einstellungsfenster bleibt.
     */
    internal fun MainActivity.frage(titel: String, text: String, knoepfe: List<Frageknopf>) {
        frageEbene?.let { root.removeView(it) }
        val inhalt = spalte(28)
        inhalt.addView(ui.zahl(titel, 26f).apply { maxLines = 3 }, ui.lp(-1, -2))
        inhalt.addView(ui.text(text, 18f, 500, ui.p.onSurfaceVariant), ui.lp(-1, -2, oben = 12))
        val reihe = LinearLayout(this).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }
        knoepfe.forEachIndexed { i, k ->
            reihe.addView(ui.act(null, k.text, primary = k.hervor) { frageZu(); k.f() }.apply {
                (getChildAt(0) as? TextView)?.apply { textSize = 17f * ui.bedien; maxLines = 2 }
                setPadding(ui.dp(20), ui.dp(8), ui.dp(20), ui.dp(8))
            }, ui.lp(-2, ui.bd(Mass.TIPPFLAECHE), rechts = if (i < knoepfe.size - 1) 12 else 0))
        }
        inhalt.addView(reihe, ui.lp(-1, -2, oben = 24))
        val ebene = FrameLayout(this).apply {
            setBackgroundColor(Color.argb(if (ui.p.hell) 90 else 170, 0, 0, 0)); isClickable = true
            setOnClickListener { frageZu() }
        }
        val karte = FrameLayout(this).apply {
            background = GradientDrawable().apply { cornerRadius = ui.radius(Mass.RADIUS_GROSS); setColor(ui.p.surface); setStroke(ui.dp(1), ui.p.line) }
            isClickable = true
            addView(inhalt, FrameLayout.LayoutParams(-1, -2))
        }
        ebene.addView(karte, FrameLayout.LayoutParams(ui.dp(600), -2, Gravity.CENTER))
        root.addView(ebene, FrameLayout.LayoutParams(-1, -1))
        frageEbene = ebene
    }

    internal fun MainActivity.frageZu() { frageEbene?.let { (it.parent as? ViewGroup)?.removeView(it) }; frageEbene = null }

    /**
     * Liste zum Antippen. 0.1.40 (L2-Fix): KEIN setMessage – bei AlertDialog verdrängt eine Nachricht die Liste aus
     * setItems (darum zeigten „Größe“ und „Hintergrund“ keine Auswahl). Der Hinweis steht jetzt im Kopf über der Liste.
     */
    internal fun MainActivity.auswahl(titel: String, punkte: List<Pair<String, () -> Unit>>, fuss: String? = null) {
        val b = AlertDialog.Builder(this)
        if (fuss == null) b.setTitle(titel) else b.setCustomTitle(auswahlKopf(titel, fuss))
        b.setItems(Auswahl.eintraege(punkte)) { _, i -> punkte[i].second() }
            .setNegativeButton(R.string.abbrechen, null).show()
    }

    internal fun MainActivity.auswahlKopf(titel: String, hinweis: String): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(ui.dp(24), ui.dp(20), ui.dp(24), ui.dp(4))
        addView(TextView(context).apply { setTextAppearance(android.R.style.TextAppearance_DeviceDefault_DialogWindowTitle); text = titel })
        addView(TextView(context).apply { setTextAppearance(android.R.style.TextAppearance_DeviceDefault_Small); text = hinweis; setPadding(0, ui.dp(6), 0, 0) })
    }

    internal fun MainActivity.nameFragen(titel: String, vorgabe: String, ok: (String) -> Unit) {
        if (!darfBedienen()) return
        val feld = EditText(this).apply { setText(vorgabe); setSingleLine(); hint = getString(R.string.ordner_name) }
        AlertDialog.Builder(this).setTitle(titel).setView(feld)
            .setPositiveButton(android.R.string.ok) { _, _ -> if (darfBedienen()) ok(feld.text.toString()) }
            .setNegativeButton(R.string.abbrechen, null).show()
    }

    // ==================== 0.1.41 (LA) Vorlagen, Tag/Nacht ====================

    internal fun MainActivity.vorlageName(v: String) = getString(when (v) {
        Vorlagen.EINFACH -> R.string.vorlage_einfach; Vorlagen.COCKPIT -> R.string.vorlage_cockpit; Vorlagen.FAHRZEUG -> R.string.vorlage_fahrzeug; Vorlagen.BUEHNE -> R.string.vorlage_buehne
        Vorlagen.STUDIO -> R.string.p1_vorlage_studio; Vorlagen.FAHRT3D -> R.string.vorlage_fahrt3d
        else -> R.string.vorlage_standard
    })

    internal fun MainActivity.vorlageText(v: String) = getString(when (v) {
        Vorlagen.EINFACH -> R.string.vorlage_einfach_text; Vorlagen.COCKPIT -> R.string.vorlage_cockpit_text; Vorlagen.FAHRZEUG -> R.string.vorlage_fahrzeug_text; Vorlagen.BUEHNE -> R.string.vorlage_buehne_text
        Vorlagen.STUDIO -> R.string.p1_vorlage_studio_text; Vorlagen.FAHRT3D -> R.string.vorlage_fahrt3d_text
        else -> R.string.vorlage_standard_text
    })

    /**
     * E5 (13.11.): keine Layout-Frage mehr. Neu eingerichtet: „Standard“ bleibt, mit „Großer Bedienung“ gilt „Einfach“
     * ([ErstStart.vorlage]); gewechselt wird unter Einstellungen → Mehr → Layout-Vorlage. Danach einmal das
     * Startbildschirm-Angebot ([startAngebot]).
     */
    internal fun MainActivity.erstStart(neu: Boolean) {
        if (isFinishing) return
        if (neu) {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_VORLAGE_GEFRAGT, true).apply()
            ErstStart.vorlage(GrosseBedienung.an(this))?.let { v ->
                val neustart = Vorlagen.groesse(v).let { g -> g != null && g != LauncherGroesse.wahl(this) }
                vorlageSetzen(v, rueckweg = false)   // erster Start: nichts zum Zurückgehen
                if (neustart) return   // die Activity startet mit der neuen Größe neu; dort kommt das Angebot
            }
        }
        angebotPruefen = true
        startAngebot()
    }

    /**
     * E5 (Alfreds Entscheidung): Nach dem ersten Start EINMAL „Als Startbildschirm einrichten?“ mit „Später“.
     * Nur im Stand und ohne offenes Fenster; sonst beim nächsten Kern-Stand. Danach nur noch in den Einstellungen.
     */
    internal fun MainActivity.startAngebot() {
        if (!angebotPruefen || isFinishing || stopped) return
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        if (ErstStart.erledigt(prefs.getBoolean(KEY_HOME_ANGEBOTEN, false), istStartbildschirm())) { angebotPruefen = false; return }
        if (overlay != null || !darfBedienen(still = true)) return   // später, beim nächsten Kern-Stand
        angebotPruefen = false
        prefs.edit().putBoolean(KEY_HOME_ANGEBOTEN, true).apply()
        // U-8 (Rundgang 08.12.): im Launcher-Stil statt Android-Standardfenster mit kleinen Textknöpfen
        frage(getString(R.string.einr_angebot_titel), getString(R.string.einr_angebot_text), listOf(
            Frageknopf(getString(R.string.einr_angebot_spaeter)) {},
            Frageknopf(getString(R.string.einr_angebot_ja), hervor = true) { if (darfBedienen()) EinrichtungActivity.starten(this) }))
    }

    /** Ist dieser Launcher schon der Startbildschirm des Systems? */
    internal fun MainActivity.istStartbildschirm(): Boolean = runCatching {
        packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo?.packageName == packageName
    }.getOrDefault(false)

    /** 0.1.41 (E2E M2): Update statt Neuinstallation? Dann keine Erst-Frage, auch ohne gespeichertes Layout. */
    internal fun MainActivity.launcherLief(): Boolean {
        val pi = runCatching { packageManager.getPackageInfo(packageName, 0) }.getOrNull()
        return Vorlagen.lief(pi?.firstInstallTime ?: 0L, pi?.lastUpdateTime ?: 0L, kernPrefs.getBoolean(KEY_KENNT_KERN, false))
    }

    /** Unter „Erweitert“: Vorlage wählen, vor dem Ersetzen fragen (mit Weg „erst als Datei sichern“). */
    internal fun MainActivity.vorlageWaehlen() = auswahl(getString(R.string.vorlage), Vorlagen.WAHL.map { v ->
        (vorlageName(v) + " – " + vorlageText(v)) to {
            frage(getString(R.string.vorlage) + ": " + vorlageName(v), getString(R.string.vorlage_ersetzen_frage), listOf(
                Frageknopf(getString(R.string.abbrechen)) {},
                Frageknopf(getString(R.string.vorlage_erst_sichern)) { vorlageNachExport = v; exportieren() },
                Frageknopf(getString(R.string.vorlage_ersetzen), hervor = true) { if (darfBedienen()) vorlageSetzen(v) }))
        }
    }, fuss = getString(R.string.vorlage_hinweis))

    internal fun MainActivity.vorlageSetzen(v: String, rueckweg: Boolean = true) {
        val text = runCatching { assets.open(Vorlagen.datei(v)).use { String(it.readBytes(), Charsets.UTF_8) } }.getOrNull()
        val neu = Vorlagen.lesen(v, text)
        if (neu == null) { zeigeHinweis(getString(R.string.import_fehler)); return }
        val g = Vorlagen.groesse(v)
        layoutTauschen(Vorlagen.anwenden(layout, neu), getString(R.string.vorlage_ok, vorlageName(v)), rueckweg) {
            if (g != null && g != LauncherGroesse.wahl(this)) { LauncherGroesse.speichern(this, g); recreate(); true } else false
        }
    }

    // ==================== Rundgang 08.12.: Layout sicher tauschen (D-1, D-3) ====================

    /**
     * D-3: Import, Vorlage und Zurücksetzen ersetzen das ganze Layout. Vorher wird das alte gesichert ([Rueckweg]) und
     * 10 s „Rückgängig“ angeboten. D-1: lässt sich das neue nicht zeichnen, bleibt das alte. [nachher] = true heißt:
     * die Activity startet neu (Größe), dort erscheint der Balken mit der Restzeit.
     */
    internal fun MainActivity.layoutTauschen(neu: StartLayout, text: String, rueckweg: Boolean = true, nachher: () -> Boolean = { false }) {
        val alt = layout
        schliesseOverlay(); bearbeiten = false
        if (rueckweg) rueckwegMerken(Rueckweg.neu(Raster.toJson(alt), LauncherGroesse.wahl(this), zustand, text, System.currentTimeMillis()))
        aendern(neu); seite = 0
        if (nachher()) return
        try { baueAlles() } catch (t: Throwable) {
            android.util.Log.w("PanoptesLauncher", "Layout nicht zeichenbar, altes bleibt", t)
            rueckwegMerken(null); aendern(alt); baueAlles(); zeigeHinweis(getString(R.string.import_fehler)); return
        }
        if (!rueckweg) zeigeHinweis(text)
    }

    /** D-1: Gespeichertes Layout lässt sich nicht zeichnen → Standard-Layout, das kaputte bleibt zur Fehlersuche liegen. */
    internal fun MainActivity.layoutNotfall(t: Throwable) {
        android.util.Log.e("PanoptesLauncher", "Gespeichertes Layout nicht zeichenbar, Standard-Layout gilt", t)
        val p = getSharedPreferences(PREFS, MODE_PRIVATE)
        val schluessel = if (zustand == LayoutZustand.PARKEN) KEY_LAYOUT else LayoutZustand.schluessel(zustand, KEY_LAYOUT)
        p.getString(schluessel, null)?.let { p.edit().putString(KEY_LAYOUT_KAPUTT, it).apply() }
        bearbeiten = false; overlay = null; seite = 0
        aendern(Raster.standard(null))
        baueAlles()   // scheitert auch das, greift der Absturz-Wächter ([Notfall]) beim nächsten Start
    }

    /** Zeichnen mit Rückfall (Kern-Stand, Neuaufbau von außen): nie ein Absturz wegen eines Layouts. */
    internal fun MainActivity.sicherZeichnen() { try { baueAlles() } catch (t: Throwable) { layoutNotfall(t) } }

    internal fun MainActivity.rueckwegLesen(): Rueckweg.Stand? {
        val p = getSharedPreferences(PREFS, MODE_PRIVATE)
        val j = p.getString(KEY_RUECK_LAYOUT, null) ?: return null
        return Rueckweg.Stand(j, p.getString(KEY_RUECK_GROESSE, null) ?: LauncherGroesse.AUTO,
            p.getString(KEY_RUECK_ZUSTAND, null) ?: LayoutZustand.PARKEN, p.getString(KEY_RUECK_TEXT, null) ?: "", p.getLong(KEY_RUECK_BIS, 0L))
    }

    internal fun MainActivity.rueckwegMerken(s: Rueckweg.Stand?) {
        val e = getSharedPreferences(PREFS, MODE_PRIVATE).edit()
        if (s == null) e.remove(KEY_RUECK_LAYOUT).remove(KEY_RUECK_GROESSE).remove(KEY_RUECK_ZUSTAND).remove(KEY_RUECK_TEXT).remove(KEY_RUECK_BIS)
        else e.putString(KEY_RUECK_LAYOUT, s.layoutJson).putString(KEY_RUECK_GROESSE, s.groesse).putString(KEY_RUECK_ZUSTAND, s.zustand)
            .putString(KEY_RUECK_TEXT, s.text).putLong(KEY_RUECK_BIS, s.bis)
        e.commit()   // vor einem recreate() sicher geschrieben
    }

    /** Balken unten: Text + großer Knopf „Rückgängig“, solange die Frist läuft. */
    internal fun MainActivity.rueckBalkenZeigen() {
        main.removeCallbacks(rueckBalkenWeg)
        rueckBalken = null
        val s = rueckwegLesen() ?: return
        val jetzt = System.currentTimeMillis()
        if (!Rueckweg.offen(s, zustand, jetzt)) { rueckwegMerken(null); return }
        val balken = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(ui.dp(20), ui.dp(8), ui.dp(8), ui.dp(8))
            background = GradientDrawable().apply { cornerRadius = ui.radius(Mass.RADIUS_MITTEL); setColor(ui.p.surface); setStroke(ui.dp(1), ui.p.aqua) }
            elevation = ui.dpf(8f); isClickable = true
            addView(ui.text(s.text, 16f, 600, ui.p.onSurface).apply { maxLines = 2 }, ui.lp(-2, -2, rechts = 16))
            addView(ui.act(R.drawable.ic_pn_prev, getString(R.string.rueckgaengig), primary = true) { rueckgaengigAusfuehren() }
                .apply { orientation = LinearLayout.HORIZONTAL; setPadding(ui.dp(18), ui.dp(8), ui.dp(20), ui.dp(8)); (getChildAt(1) as? TextView)?.apply { setPadding(ui.dp(8), 0, 0, 0); textSize = 17f * ui.bedien } },
                ui.lp(-2, ui.bd(Mass.TIPPFLAECHE)))
        }
        root.addView(balken, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = ui.dp(110) })
        rueckBalken = balken
        main.postDelayed(rueckBalkenWeg, Rueckweg.rest(s, jetzt))
    }

    internal fun MainActivity.rueckgaengigAusfuehren() {
        val s = rueckwegLesen()
        main.removeCallbacks(rueckBalkenWeg)
        rueckBalken?.let { (it.parent as? ViewGroup)?.removeView(it) }; rueckBalken = null
        rueckwegMerken(null)
        if (s == null || !Rueckweg.offen(s, zustand, System.currentTimeMillis()) || !darfBedienen()) return
        val alt = LayoutDatei.gespeichert(s.layoutJson) ?: return
        schliesseOverlay(); bearbeiten = false
        aendern(alt); seite = 0
        if (s.groesse != LauncherGroesse.wahl(this)) { LauncherGroesse.speichern(this, s.groesse); recreate(); return }
        sicherZeichnen()
        zeigeHinweis(getString(R.string.rueckgaengig_ok))
    }

    internal fun MainActivity.tagNachtUmschalten() {
        val an = !TagNacht.an(this)
        TagNacht.speichern(this, an)
        schliesseOverlay(); baueAlles(); einstellungen(erweitert = true)
        if (an) zeigeHinweis(getString(R.string.tagnacht_hinweis))
    }

    // ==================== Layout speichern, Export/Import ====================

    internal fun MainActivity.ladeLayout(): StartLayout {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        if (prefs.contains("ordnung")) prefs.edit().remove("ordnung").apply() // Vorstufe (nur Testbuilds)
        // 0.1.44 (P1): Layout des geltenden Zustands; fehlt es, gilt Parken
        // Rundgang 08.12. (D-1): gespeicherte Layouts laufen durch dieselbe Prüfung wie ein Import; Kaputtes = Standard
        if (zustand != LayoutZustand.PARKEN) LayoutDatei.gespeichert(prefs.getString(LayoutZustand.schluessel(zustand, KEY_LAYOUT), null))?.let { return it }
        return LayoutDatei.gespeichert(prefs.getString(KEY_LAYOUT, null)) ?: Raster.standard(null)
    }

    internal fun MainActivity.aendern(neu: StartLayout, merken: Boolean = true) {
        if (neu === layout) return
        if (bearbeiten && merken) verlauf.merke(layout)   // 0.1.44 (E2): Rückgängig im Bearbeiten-Modus
        layout = neu
        // 0.1.44 (P1): Fahren/Laden nur auf dem Gerät (kein Kern-Abgleich), Parken wie bisher
        if (zustand != LayoutZustand.PARKEN) {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(LayoutZustand.schluessel(zustand, KEY_LAYOUT), Raster.toJson(neu)).apply()
            return
        }
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_LAYOUT, Raster.toJson(neu))
            .putBoolean(KEY_OFFEN, true).putLong(KEY_LOKAL_ZEIT, System.currentTimeMillis()).apply()
        // Während Bearbeiten erst bei „Fertig“; Änderungen außerhalb (Leiste, Import, Einstellungen) gleich.
        if (!bearbeiten) kernSpeichern()
    }

    /** Kern-Stand holen und nach [LayoutAbgleich.beimHolen] übernehmen oder die lokale Änderung hochladen. */
    internal fun MainActivity.kernAbgleich() {
        layoutIo.execute {
            val kern = client.layoutHolen() ?: return@execute
            main.post {
                val p = kernPrefs
                when (LayoutAbgleich.beimHolen(kern, p.getLong(KEY_BASIS, 0L), p.getBoolean(KEY_OFFEN, false),
                    p.contains(KEY_LAYOUT), p.getBoolean(KEY_KENNT_KERN, false))) {
                    LayoutAbgleich.Schritt.HOCHLADEN -> kernSpeichern()
                    LayoutAbgleich.Schritt.UEBERNEHMEN -> uebernimmKern(kern, false)
                    LayoutAbgleich.Schritt.NICHTS -> Unit
                }
            }
        }
    }

    /** Kern-Stand als neues Layout; neu gezeichnet nur, wenn nicht gerade bearbeitet oder ein Fenster offen ist. */
    internal fun MainActivity.uebernimmKern(kern: KernLayout, hinweis: Boolean) {
        val anders = Raster.toJson(kern.layout) != Raster.toJson(layout)
        val e = kernPrefs.edit().putLong(KEY_BASIS, kern.geaendert).putBoolean(KEY_OFFEN, false).putBoolean(KEY_KENNT_KERN, true)
        if (anders) e.putString(KEY_LAYOUT, Raster.toJson(kern.layout))
        e.apply()
        if (!anders) return
        if (zustand != LayoutZustand.PARKEN) return   // 0.1.44 (P1): gilt erst wieder beim Parken
        layout = kern.layout
        if (!bearbeiten && overlay == null) { seite = seite.coerceIn(0, layout.seiten.size - 1); sicherZeichnen() }
        if (hinweis) zeigeHinweis(getString(R.string.layout_neuer_stand))
    }

    /** Lokales Layout in den Kern schreiben. 409: neueste Änderung gewinnt ([LayoutAbgleich.nochmalSenden]). */
    internal fun MainActivity.kernSpeichern(versuch: Int = 0) {
        if (zustand != LayoutZustand.PARKEN) return   // 0.1.44 (P1): nur das Parken-Layout geht in den Kern
        val l = layout
        val basis = kernPrefs.getLong(KEY_BASIS, 0L)
        layoutIo.execute {
            val a = client.layoutSpeichern(l, basis)
            main.post {
                when (a) {
                    is SpeicherAntwort.Ok -> {
                        val e = kernPrefs.edit().putLong(KEY_BASIS, a.geaendert).putBoolean(KEY_KENNT_KERN, true)
                        if (layout === l) e.putBoolean(KEY_OFFEN, false)
                        e.apply()
                        if (a.layout != null && layout === l && Raster.toJson(a.layout) != Raster.toJson(l)) uebernimmKern(KernLayout(a.layout, a.geaendert, false), false)
                    }
                    is SpeicherAntwort.Neuer -> {
                        val lokal = kernPrefs.getLong(KEY_LOKAL_ZEIT, 0L)
                        if (versuch == 0 && LayoutAbgleich.nochmalSenden(lokal, a.kern.geaendert)) {
                            kernPrefs.edit().putLong(KEY_BASIS, a.kern.geaendert).apply()
                            kernSpeichern(1)
                        } else uebernimmKern(a.kern, true)
                    }
                    is SpeicherAntwort.Fehler -> {
                        // 400/413: diese Form nimmt der Kern nie an, nicht immer wieder senden; sonst später erneut.
                        if (a.status == 400 || a.status == 413) kernPrefs.edit().putBoolean(KEY_OFFEN, false).apply()
                    }
                }
            }
        }
    }

    internal fun MainActivity.exportieren() {
        @Suppress("DEPRECATION")
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/json").putExtra(Intent.EXTRA_TITLE, "panoptes-launcher-layout.json"), REQ_EXPORT)
    }

    internal fun MainActivity.importieren() {
        @Suppress("DEPRECATION")
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_IMPORT)
    }

    // ==================== Daten ====================

    internal fun MainActivity.ladeApps() {
        io.execute {
            val liste = runCatching { AppQuelle.laden(this) }.getOrDefault(emptyList())
            main.post {
                apps = liste; appsNachPaket = liste.associateBy { it.paket }
                projektionAbgleichen(liste.isNotEmpty())
                if (overlay == null) baueAlles()
            }
        }
    }

    /**
     * 0.1.41 (CP): Kachel CarPlay / Android Auto höchstens EINMAL auf freien Platz ergänzen (Merker; wer sie entfernt,
     * behält sie weg), nie verschieben, Dock unberührt. Ohne Werks-App fällt sie weg (kein leerer Platz).
     */
    internal fun MainActivity.projektionAbgleichen(appsBekannt: Boolean) {
        if (bearbeiten) return
        val p = getSharedPreferences(PREFS, MODE_PRIVATE)
        val a = Projektion.abgleichen(layout, projektionSichtbar(), p.getBoolean(KEY_PROJEKTION_ERGAENZT, false), appsBekannt)
        if (a.merken) p.edit().putBoolean(KEY_PROJEKTION_ERGAENZT, true).apply()
        if (a.layout !== layout) { aendern(a.layout); seite = seite.coerceIn(0, layout.seiten.size - 1) }
    }

    internal fun MainActivity.refresh() {
        if (!refreshInFlight.compareAndSet(false, true)) return
        io.execute {
            try {
                // 0.1.43.4 (Paket S): Kern nur fragen, wenn KernVerbindung es erlaubt (gedrosselt, ohne Panoptes gar nicht)
                val jetzt0 = System.currentTimeMillis()
                if (!KernVerbindung.sollPruefen(jetzt0) { KernVerbindung.installiert(this) }) {
                    eigenUpdatePruefen(jetzt0)
                    main.post { neueDaten(null, LauncherTraffic(0, 0), appearance, false) }
                    return@execute
                }
                val s = try { if (steigungSichtbar) client.summary(true) else client.summary() } catch (x: Exception) { KernVerbindung.melde(false, System.currentTimeMillis()); throw x }
                KernVerbindung.melde(true, System.currentTimeMillis())
                val trafficValue = runCatching { client.traffic() }.getOrDefault(LauncherTraffic(0, 0))
                val homeWunsch = runCatching { client.homeWunsch() }.getOrNull()
                val a = runCatching { client.appearance() }.getOrDefault(LauncherAppearance("auto", "crystal"))
                val now = System.currentTimeMillis()
                if (now - lastUpdateFetch >= UPDATE_TAKT_MS) {
                    runCatching { client.update() }.getOrNull()?.let { u ->
                        lastUpdateFetch = now
                        main.post { if (u != updateStand) { updateStand = u; zeichneUpdateKarte() } }
                    }
                }
                if (now - lastHistoryFetch >= 60_000) {
                    runCatching { client.history() }.getOrNull()?.let {
                        cachedHistory = it
                        lastHistoryFetch = now
                    }
                }
                runCatching { hausUndSitzHolen(s, now) }   // 0.1.44 (P4): nur lesen
                if (FahrzeugBild.fragtKern(this, s.modelId)) KernModelle.holen(now) { client.modelle() }
                main.post { neueDaten(s, trafficValue, a, true); homeAbgleichen(homeWunsch) }
            } catch (_: Exception) {
                eigenUpdatePruefen(System.currentTimeMillis())
                main.post { neueDaten(null, LauncherTraffic(0, 0), appearance, false) }
            } finally {
                refreshInFlight.set(false)
            }
        }
    }

    /**
     * 0.1.38.7: Alias des Launchers dem Kern-Wunsch anpassen (nie bei unerreichbarem Kern) und, wenn der Schalter frisch an
     * ist, groß fragen. „Ja“: der Kern setzt uns als Standard; „Nein“: Rückweg zum BYD-Startbildschirm.
     */
    internal fun MainActivity.homeAbgleichen(w: HomeWunsch?) {
        // 0.1.43.4 (Paket S): ohne Panoptes gewählter Startbildschirm bleibt, Panoptes übernimmt die Wahl
        if (HomeAbgleich.lokalUebernehmen(w, HomeSchalter.istAn(this), HomeSchalter.lokal(this))) {
            if (!homeUebernahmeLaeuft) {
                homeUebernahmeLaeuft = true
                io.execute {
                    val ok = client.homeAn() && client.homeBehalten()
                    main.post { homeUebernahmeLaeuft = false; if (ok) HomeSchalter.lokalMerken(this, false) }
                }
            }
            return
        }
        HomeAbgleich.aliasSoll(w, HomeSchalter.istAn(this))?.let { HomeSchalter.setze(this, it) }
        if (HomeAbgleich.fragen(w, HomeSchalter.istAn(this)) && !homeFrageOffen && !isFinishing) {
            homeFrageOffen = true
            val d = AlertDialog.Builder(this).setTitle(R.string.home_frage_titel).setMessage(R.string.home_frage_text)
                .setCancelable(false)
                .setPositiveButton(R.string.home_behalten) { _, _ ->
                    homeFrageOffen = false
                    io.execute {
                        val ok = client.homeBehalten()
                        main.post { zeigeHinweis(getString(if (ok) R.string.home_ok else R.string.home_fehler)) }
                    }
                }
                .setNegativeButton(R.string.home_nein) { _, _ ->
                    homeFrageOffen = false
                    io.execute { client.homeAus(); main.post { HomeSchalter.setze(this, false) } }
                }.create()
            d.setOnDismissListener { homeFrageOffen = false }
            d.show()
            d.getButton(AlertDialog.BUTTON_POSITIVE)?.apply { textSize = 22f; minHeight = ui.dp(72) }
            d.getButton(AlertDialog.BUTTON_NEGATIVE)?.apply { textSize = 22f; minHeight = ui.dp(72) }
        }
    }

    internal fun MainActivity.neueDaten(s: LauncherSummary?, t: LauncherTraffic, a: LauncherAppearance?, ok: Boolean) {
        Tasten.kernDa = ok   // 0.1.44 (P1): Weg „Daemon“ für Zurück / Letzte App
        val warOnline = online
        if (ok && !warOnline && kernPrefs.getBoolean(KEY_OFFEN, false)) kernSpeichern()
        if (LayoutAbgleich.neuHolen(s?.layoutGeaendert, kernPrefs.getLong(KEY_BASIS, 0L), kernPrefs.getBoolean(KEY_OFFEN, false),
                bearbeiten || overlay != null)) kernAbgleich()
        val jetzt = System.currentTimeMillis()
        if (ok) frische.gut(s, jetzt)
        if (ok) eigenUpdate = null   // 0.1.43.4 (Paket S): mit Kern meldet der Kern Updates
        gpsAnwenden()   // Paket S: GPS nur ohne Panoptes
        messUhr.daten(ok, jetzt).forEach { Messpunkte.log(it) }
        summary = if (ok) s else frische.alt(jetzt); traffic = t; online = ok
        if (summary?.fuehrung == true) fuehrungsLeiste.anstossen()
        selbstSteuern(); standUhrPruefen()   // 0.1.42 (L48)
        bearbeitenSperren()   // 0.1.44 (E2): Bearbeiten nur im Stand
        if (angebotPruefen) startAngebot()   // E5: Startbildschirm-Angebot, sobald der Stand bekannt ist
        if (!ok && warOnline) zeigeHinweis(getString(R.string.offline))
        if (zustandPruefen(jetzt)) { appearance = a; return }   // 0.1.44 (P1): Startseite je Zustand (baut neu)
        // 0.1.43.4 (Paket S): Panoptes kam dazu oder fehlt (seit Start nie erreicht) → Kacheln/Leiste neu, ohne Meldung
        val ohne = KernVerbindung.ohnePanoptes()
        if (ohne != ohneGezeigt && overlay == null && !bearbeiten) {
            ohneGezeigt = ohne
            if (!ohne) { eigenUpdate = null; sprachKnopf.aktualisieren() }
            appearance = a; baueAlles(); return
        }
        val alt = appearance; appearance = a
        val cockpit = layout.hintergrund == "cockpit"
        val pal = stilPalette(cockpit, a?.modus)
        if ("${pal.hell}:$cockpit:${pal.aqua}:${pal.background}" != stilSchluessel && overlay == null) { baueAlles(); return }
        if (alt?.hintergrundBild != a?.hintergrundBild || alt?.hintergrundVideo != a?.hintergrundVideo) bildGeladen = false
        hintergrundAnwenden()
        // 0.1.41 (E2E M1): ruht der Sekundentakt, hält die Abfrage auch die Medien aktuell
        if (!Ruhe.taktLaeuft(stopped, bildAn, fokus)) medien = medienLesen()
        aktualisierer.forEach { it() }
        // ohne Sekundentakt (Ruhe, kein Fokus) hält die Abfrage Uhr und Statusleiste aktuell
        if (!Ruhe.taktLaeuft(stopped, bildAn, fokus)) statusAktualisierer.forEach { it() }
        klimaFeldZeichnen?.invoke()
        if (bildAn != warBildAn) zustandAnwenden()
    }

    // ---------- Hintergrund ----------

    internal fun MainActivity.hintergrundAnwenden() {
        szeneWechseln()
        if (layout.hintergrund == "eigen") {
            // 0.1.40: eigenes Bild aus dem Launcher (fehlt es, bleibt der Panoptes-Look)
            videoStopp()
            if (!bildGeladen) {
                bildGeladen = true
                io.execute {
                    val bmp = EigenesBild.laden(filesDir)
                    val hell = bmp?.let { Schleier.bildHelligkeit(it) } ?: 0.5f
                    main.post {
                        if (bmp != null) { bild.setImageBitmap(bmp); bild.visibility = View.VISIBLE }
                        schleier.setBackgroundColor(Schleier.farbe(ui.p.seiteBis, Schleier.deckung(hell, ui.p.seiteBis, Schleier.wahl(this), ui.p.onSurfaceVariant)))
                        schleier.visibility = if (bmp != null) View.VISIBLE else View.GONE
                    }
                }
            }
            return
        }
        schleier.visibility = View.GONE
        val a = appearance
        val willBild = (layout.hintergrund == "bild" || layout.hintergrund == "video") && a?.hintergrundBild == true
        if (willBild && !bildGeladen) {
            bildGeladen = true
            io.execute {
                val bytes = runCatching { client.hintergrundBild() }.getOrNull()
                val bmp = bytes?.let { dekodieren(it) }
                main.post { if (bmp != null) { bild.setImageBitmap(bmp); bild.visibility = View.VISIBLE } else bildGeladen = false }
            }
        } else if (!willBild) { bild.setImageDrawable(null); bild.visibility = View.GONE; bildGeladen = false }
        // Video nur mit Wahl „Video“, Kern-Schalter UND Gang P (Fahrsicherheit). Sonst sofort aus.
        if (bildAn && !stopped && layout.hintergrund == "video" && !fahrtAnsicht.offen && Fahrsicherheit.videoErlaubt(a?.hintergrundVideo == true, summary?.gear)) videoStart() else videoStopp()
    }

    internal fun MainActivity.dekodieren(bytes: ByteArray) = try {
        val grenzen = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, grenzen)
        var teiler = 1
        while (grenzen.outWidth / teiler > 1920 || grenzen.outHeight / teiler > 1920) teiler *= 2
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = teiler })
    } catch (_: Throwable) { null }

    internal fun MainActivity.videoStart() {
        if (videoLaeuft) return
        videoLaeuft = true
        video.visibility = View.VISIBLE
        video.setOnPreparedListener { mp -> mp.isLooping = true; mp.setVolume(0f, 0f); video.start() }
        video.setOnErrorListener { _, _, _ -> videoStopp(); true }
        video.setVideoURI(Uri.parse(client.hintergrundVideoUrl))
    }

    internal fun MainActivity.videoStopp() {
        if (!videoLaeuft) return
        videoLaeuft = false
        video.stopPlayback()
        video.visibility = View.GONE
    }

    // ==================== Aktionen ====================

    /** Bedienen nur im Stand (Fahrsicherheit). Starten und Ansehen geht immer. */
    /** 0.1.44 (E2): beim Losfahren den Bearbeiten-Modus beenden (Stand bleibt gespeichert), Bedienung normal. */
    internal fun MainActivity.bearbeitenSperren() {
        if (!bearbeiten || standOk()) return
        main.post { if (bearbeiten) { bearbeiten = false; verlauf.leeren(); baueAlles(); kernSpeichern(); zeigeHinweis(getString(R.string.bearbeiten_gesperrt)) } }
    }

    internal fun MainActivity.darfBedienen(still: Boolean = false): Boolean {
        if (standOk()) return true
        val fragen = KernVerbindung.ohnePanoptes() &&
            StandOhneKern.urteil(StandOhneKern.recht(this), gps.letzter, System.currentTimeMillis()) == StandOhneKern.Urteil.FRAGEN
        if (!still && fragen) standFragen() else if (!still) zeigeHinweis(getString(R.string.nur_im_stand))
        return false
    }

    /**
     * 0.1.43.4 (Paket S, Projektinhaber 13.11. „GPS-Tempo, sonst fragen“): mit Panoptes allein der Kern-Stand; ohne Panoptes
     * das GPS-Tempo (unter 3 km/h, höchstens 10 s alt), sonst die Bestätigung „Ich stehe“ (StandOhneKern).
     */
    internal fun MainActivity.standOk(): Boolean {
        val s = summary
        return StandOhneKern.erlaubt(Fahrsicherheit.bearbeitenErlaubt(s?.gear, s?.acc, s?.speedKmh),
            KernVerbindung.ohnePanoptes(), StandOhneKern.recht(this), gps.letzter, standBestaetigtBis, System.currentTimeMillis())
    }

    internal fun MainActivity.gpsAnwenden() { if (!stopped && KernVerbindung.ohnePanoptes()) gps.start() else gps.stop() }

    /** Ohne Panoptes und ohne GPS-Wert: einmal fragen, dann gilt es 10 min. Standort nur auf Tipp, mit Erklärung. */
    internal fun MainActivity.standFragen() {
        val b = AlertDialog.Builder(this).setTitle(R.string.stand_frage_titel).setMessage(R.string.stand_frage_text)
            .setPositiveButton(R.string.stand_frage_ja) { _, _ ->
                standBestaetigtBis = System.currentTimeMillis() + StandOhneKern.BESTAETIGT_MS
                zeigeHinweis(getString(R.string.stand_frage_ok))
            }
            .setNegativeButton(R.string.abbrechen, null)
        if (!StandOhneKern.recht(this)) b.setNeutralButton(R.string.stand_gps_knopf) { _, _ -> standortErklaeren() }
        b.show().apply {
            listOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL).forEach { k ->
                getButton(k)?.apply { textSize = 20f; minHeight = ui.dp(64) }
            }
        }
    }

    /** Freiwillig: erst erklären, dann fragt Android. Nie von selbst beim Start. */
    internal fun MainActivity.standortErklaeren() {
        AlertDialog.Builder(this).setTitle(R.string.stand_gps_knopf).setMessage(R.string.stand_gps_erklaerung)
            .setPositiveButton(R.string.stand_gps_erlauben) { _, _ ->
                requestPermissions(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION), REQ_STANDORT)
            }
            .setNegativeButton(R.string.abbrechen, null).show()
    }

    internal fun MainActivity.appName(p: String) = AppName.anzeige(this, p, appsNachPaket[p]?.name)
