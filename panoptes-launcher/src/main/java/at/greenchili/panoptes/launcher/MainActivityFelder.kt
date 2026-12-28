package at.greenchili.panoptes.launcher

import android.app.AlertDialog
import at.greenchili.panoptes.launcher.MainActivity.Frageknopf
import android.content.Context.AUDIO_SERVICE
import android.content.Context.MODE_PRIVATE
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import at.greenchili.panoptes.launcher.MainActivity.Companion.GROSS_KNOPF
import at.greenchili.panoptes.launcher.MainActivity.Companion.KEY_LAYOUT
import at.greenchili.panoptes.launcher.MainActivity.Companion.KEY_NAVI
import at.greenchili.panoptes.launcher.MainActivity.Companion.KEY_OFFEN
import at.greenchili.panoptes.launcher.MainActivity.Companion.PREFS
import at.greenchili.panoptes.launcher.MainActivity.Ziel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/*
 * Teil der MainActivity: Klima- und Komfort-Feld, Info-Felder, Karte und Split, Zustände der Startseite, Kombi/Seitenblick, Apps starten.
 *
 * Q-5 (0.1.43.41): reine Verschiebung aus MainActivity.kt. Die Funktionen sind Erweiterungen
 * der MainActivity und laufen wie vorher auf derselben Activity; Zustand, Lebenszyklus und alles
 * mit this@MainActivity bleiben in der Klasse. Einrückung absichtlich wie in der Klasse.
 */


    // ---------- Direkt im Launcher (0.1.38.5): Klima-Feld, Info-Felder, Navi ----------

    /**
     * Klima-Feld im Launcher: große −/+ für Temperatur und Gebläse, An/Aus, aktueller Stand und Rückmeldung nach jedem
     * Tipp. Nur der Kern-Weg `klima` (dieselben sechs Aktionen wie im Dock). Panoptes nur über „Mehr in Panoptes“.
     */
    internal fun MainActivity.klimaFeld() {
        val c = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(28), ui.dp(20), ui.dp(28), ui.dp(24)) }
        c.addView(kopf(getString(R.string.klima_feld_titel)))
        val tempKnoepfe = mutableListOf<View>()
        fun reihe(titel: Int, icon: Int, runter: String, hoch: String, wert: TextView) = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(ui.icon(icon, ui.p.aqua, 32), ui.lp(rechts = 14))
            addView(ui.text(getString(titel), 20f, 600), ui.lp(0, -2, 1f))
            addView(ui.act(R.drawable.ic_pn_minus, null) { klimaSenden(runter) }.apply { contentDescription = getString(R.string.klima_runter); if (runter.startsWith("temp")) tempKnoepfe += this },
                ui.lp(ui.dp(GROSS_KNOPF), ui.dp(GROSS_KNOPF)))
            addView(wert.apply { gravity = Gravity.CENTER; minWidth = ui.dp(120) }, ui.lp())
            addView(ui.act(R.drawable.ic_pn_plus, null) { klimaSenden(hoch) }.apply { contentDescription = getString(R.string.klima_hoch); if (hoch.startsWith("temp")) tempKnoepfe += this },
                ui.lp(ui.dp(GROSS_KNOPF), ui.dp(GROSS_KNOPF)))
        }
        val soll = ui.zahl("—", 34f); val luft = ui.zahl("—", 34f)
        c.addView(reihe(R.string.klima_temp, R.drawable.ic_pn_thermo, "temp_runter", "temp_hoch", soll), ui.lp(-1, -2, oben = 18))
        c.addView(reihe(R.string.klima_luft, R.drawable.ic_pn_fan, "luft_runter", "luft_hoch", luft), ui.lp(-1, -2, oben = 14))
        val anAus = ui.act(R.drawable.ic_pn_power, getString(R.string.klima_einschalten), primary = true) {
            klimaSenden(if (summary?.klima?.an == true) "aus" else "an")
        }.apply { orientation = LinearLayout.HORIZONTAL; (getChildAt(1) as? TextView)?.apply { textSize = 18f; setPadding(ui.dp(12), 0, 0, 0) } }
        c.addView(anAus, ui.lp(-1, ui.dp(GROSS_KNOPF), oben = 20))
        val stand = ui.leise("", 16f); c.addView(stand, ui.lp(oben = 14))
        // 0.1.43.63: „Zusperren“ und „Akku heizen“ gehen nur bei ausgeschaltetem Auto (BYD-Cloud); sonst grau, der Tipp sagt warum
        fun halb(res: Int, t: Int, f: () -> Unit) = ui.act(res, getString(t)) { f() }.apply {
            orientation = LinearLayout.HORIZONTAL
            (getChildAt(1) as? TextView)?.apply { textSize = 18f; maxLines = 2; setPadding(ui.dp(12), 0, 0, 0) }
        }
        fun paarZeile(a: View, b: View, hoehe: Int = GROSS_KNOPF) = LinearLayout(this).apply {
            addView(a, ui.lp(0, ui.dp(hoehe), 1f, rechts = 14)); addView(b, ui.lp(0, ui.dp(hoehe), 1f))
        }
        val schloss = halb(R.drawable.ic_pn_lock, R.string.auto_zusperren) { zusperrenFragen() }
        val akku = halb(R.drawable.ic_pn_battery, R.string.auto_akku) { akkuHeizenFragen() }
        c.addView(paarZeile(schloss, akku), ui.lp(-1, -2, oben = 14))
        c.addView(paarZeile(halb(R.drawable.ic_pn_thermo, R.string.komfort_oeffnen) { komfortFeld() },
            halb(R.drawable.ic_pn_car, R.string.mehr_in_panoptes) { schliesseOverlay(); oeffnePanoptes("vehicle") }, 72), ui.lp(-1, -2, oben = 14))
        val zeichnen = {
            val k = summary?.klima
            val autoAn = AutoBefehl.autoAn(summary?.acc)
            schloss.alpha = if (autoAn) 0.45f else 1f; akku.alpha = if (autoAn) 0.45f else 1f
            (schloss.getChildAt(1) as? TextView)?.text = getString(if (summary?.locked == true) R.string.auto_zugesperrt else R.string.auto_zusperren)
            soll.text = sollText(k) ?: "—"
            tempKnoepfe.forEach { it.alpha = if (k?.tempArt == "unbekannt") 0.35f else 1f }
            luft.text = k?.stufe?.toString() ?: "—"
            (anAus.getChildAt(1) as? TextView)?.text = getString(if (k?.an == true) R.string.klima_ausschalten else R.string.klima_einschalten)
            stand.text = listOfNotNull(k?.innenC?.let { getString(R.string.klima_innen, nf1.format(it)) },
                when (k?.an) { true -> getString(R.string.klima_an_ok); false -> getString(R.string.klima_aus_ok); null -> fernText(k) }).joinToString(" · ")
        }
        zeichnen(); klimaFeldZeichnen = zeichnen
        zeigeOverlay(c, breit = false)
        (c.parent as? View)?.layoutParams = FrameLayout.LayoutParams(ui.dp(640), -2, Gravity.CENTER)
    }

    /** 0.1.43.63: Rückfrage vor jedem Senden; bei laufendem Auto nur der Hinweis (der Kern prüft das noch einmal). */
    internal fun MainActivity.zusperrenFragen() {
        if (AutoBefehl.autoAn(summary?.acc)) { zeigeHinweis(getString(R.string.auto_nur_aus)); return }
        frage(getString(R.string.auto_zusperren), getString(R.string.auto_zusperren_frage), listOf(
            Frageknopf(getString(R.string.abbrechen)) {},
            Frageknopf(getString(R.string.auto_zusperren), hervor = true) { autoSenden(AutoBefehl.ZUSPERREN) }))
    }

    internal fun MainActivity.akkuHeizenFragen() {
        if (AutoBefehl.autoAn(summary?.acc)) { zeigeHinweis(getString(R.string.auto_nur_aus)); return }
        frage(getString(R.string.auto_akku), getString(R.string.auto_akku_frage), listOf(
            Frageknopf(getString(R.string.abbrechen)) {},
            Frageknopf(getString(R.string.auto_akku_aus)) { autoSenden(AutoBefehl.AKKU_AUS) },
            Frageknopf(getString(R.string.auto_akku_an), hervor = true) { autoSenden(AutoBefehl.AKKU_AN) }))
    }

    private fun MainActivity.autoSenden(aktion: String) {
        zeigeHinweis(getString(R.string.auto_sendet))
        io.execute {
            val a = client.auto(aktion)
            main.post { zeigeHinweis(getString(AutoBefehl.text(a))) }
        }
    }

    /**
     * 0.1.38.6 Komfort (04.11.: „Sitzheizung steuern und Klimaanlage und so weiter“): große Kacheln, ein Tipp = eine
     * Aktion über den engen Kern-Weg `klima` (feste Namen). Sitze, Lenkrad und Umluft zeigen den gelesenen Zustand und
     * erscheinen nur, wenn er lesbar ist (keine toten Knöpfe); Auto-Modus, Entfrosten und Nur-Gebläse haben keinen Lese-Wert
     * und kommen als An/Aus-Paar, die Rückmeldung sagt dann nur „gesendet“.
     */
    internal fun MainActivity.komfortFeld() {
        val c = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(28), ui.dp(20), ui.dp(28), ui.dp(24)) }
        c.addView(kopf(getString(R.string.komfort_titel)))
        val kacheln = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val paare = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun paar(titel: Int, icon: Int, an: String, aus: String) = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(ui.icon(icon, ui.p.aqua, 32), ui.lp(rechts = 14))
            addView(ui.text(getString(titel), 20f, 600), ui.lp(0, -2, 1f))
            addView(ui.act(null, getString(R.string.komfort_an)) { klimaSenden(an) }, ui.lp(ui.dp(GROSS_KNOPF), ui.dp(GROSS_KNOPF), rechts = 10))
            addView(ui.act(null, getString(R.string.komfort_aus)) { klimaSenden(aus) }, ui.lp(ui.dp(GROSS_KNOPF), ui.dp(GROSS_KNOPF)))
        }
        paare.addView(paar(R.string.komfort_auto, R.drawable.ic_pn_leaf, "auto_an", "auto_aus"), ui.lp(-1, -2, oben = 14))
        paare.addView(paar(R.string.komfort_entfrosten_vorn, R.drawable.ic_pn_entfrosten, "entfrosten_vorn_an", "entfrosten_vorn_aus"), ui.lp(-1, -2, oben = 14))
        paare.addView(paar(R.string.komfort_entfrosten_hinten, R.drawable.ic_pn_entfrosten, "entfrosten_hinten_an", "entfrosten_hinten_aus"), ui.lp(-1, -2, oben = 14))
        paare.addView(paar(R.string.komfort_nur_geblaese, R.drawable.ic_pn_fan, "nur_geblaese_an", "nur_geblaese_aus"), ui.lp(-1, -2, oben = 14))
        fun kachel(icon: Int, name: Int, zustand: String, aktion: String) = ui.act(icon, null) { klimaSenden(aktion) }.apply {
            minimumHeight = ui.dp(GROSS_KNOPF)
            addView(ui.text(getString(name), 17f, 600).apply { gravity = Gravity.CENTER; maxLines = 2 })
            addView(ui.text(zustand, 20f, 700, ui.p.aqua).apply { gravity = Gravity.CENTER; maxLines = 1 })
        }
        val zeichnen = {
            val k = summary?.klima
            val tiles = listOfNotNull(
                k?.sitzFahrer?.let { kachel(R.drawable.ic_pn_sitz, R.string.komfort_sitz_fahrer, stufeKlartext(it), "sitz_fahrer") },
                k?.sitzBeifahrer?.let { kachel(R.drawable.ic_pn_sitz, R.string.komfort_sitz_beifahrer, stufeKlartext(it), "sitz_beifahrer") },
                k?.lueftungFahrer?.let { kachel(R.drawable.ic_pn_fan, R.string.komfort_lueftung_fahrer, stufeKlartext(it), "lueftung_fahrer") },
                k?.lueftungBeifahrer?.let { kachel(R.drawable.ic_pn_fan, R.string.komfort_lueftung_beifahrer, stufeKlartext(it), "lueftung_beifahrer") },
                k?.lenkrad?.let { kachel(R.drawable.ic_pn_lenkrad, R.string.komfort_lenkrad,
                    getString(if (it) R.string.komfort_an else R.string.komfort_aus), "lenkrad") },
                k?.umluft?.let { kachel(R.drawable.ic_pn_umluft, R.string.komfort_umluft,
                    getString(if (it) R.string.komfort_umluft_ein else R.string.komfort_frischluft), "umluft") })
            kacheln.removeAllViews()
            tiles.chunked(2).forEach { zeile ->
                kacheln.addView(LinearLayout(this).apply {
                    zeile.forEachIndexed { i, t -> addView(t, ui.lp(0, -2, 1f, rechts = if (i == 0) 12 else 0)) }
                }, ui.lp(-1, -2, oben = 12))
            }
            if (tiles.isEmpty()) kacheln.addView(ui.leise(getString(R.string.komfort_nichts_lesbar), 16f), ui.lp(oben = 12))
        }
        c.addView(kacheln, ui.lp(-1, -2))
        c.addView(paare, ui.lp(-1, -2))
        zeichnen(); klimaFeldZeichnen = zeichnen
        val scroll = ScrollView(this).apply { addView(c) }
        zeigeOverlay(scroll, breit = false)
        (scroll.parent as? View)?.layoutParams = FrameLayout.LayoutParams(ui.dp(640), -2, Gravity.CENTER)
    }

    internal fun MainActivity.stufeKlartext(s: Int) = getString(when (s) { 1 -> R.string.komfort_stufe_1; 2 -> R.string.komfort_stufe_2; else -> R.string.komfort_aus })

    /**
     * Sollwert für die Anzeige: beim Surf die Stufe wie im Display („Heizen 2“, „Neutral“, „Kühlen 1“), sonst °C.
     * null = unbekannt (dann „—“). Nie eine erfundene Gradzahl.
     */
    internal fun MainActivity.sollText(k: LauncherKlima?): String? {
        if (k == null) return null
        if (k.stufenModell) {
            val (art, zahl) = Fahrsicherheit.klimaStufe(k.tempStufe) ?: return null
            return when (art) { 1 -> getString(R.string.stufe_heizen, zahl); -1 -> getString(R.string.stufe_kuehlen, zahl); else -> getString(R.string.stufe_neutral) }
        }
        return k.sollC?.let { "${nf1.format(it)}°" }
    }

    /**
     * 0.1.38.7: Fernklima laut Befehl, nur wenn das Auto selbst nichts meldet (an == null). Nie „aus“, wenn wir es nicht wissen;
     * der Text nennt immer „laut Befehl“.
     */
    internal fun MainActivity.fernText(k: LauncherKlima?): String? {
        if (k == null) return null
        val zeit = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
        if (k.fernAktiv == true && k.fernGestartetMs != null && k.fernBisMs != null) {
            // fern.stufe = Balkenstufe 1..17 (Mitte 9); im Text steht der Abstand zur Mitte (Stufe 12 -> Heizen Stufe 3)
            val ks = Fahrsicherheit.klimaStufe(k.fernStufe)
            val art = when {
                ks == null -> ""
                ks.first == 1 -> getString(R.string.fern_art_heizen, ks.second)
                ks.first == -1 -> getString(R.string.fern_art_kuehlen, ks.second)
                else -> getString(R.string.fern_art_neutral)
            }
            return getString(R.string.fern_laeuft, zeit.format(java.util.Date(k.fernGestartetMs)), zeit.format(java.util.Date(k.fernBisMs)), art)
        }
        if (k.fernAktiv == false && k.fernBeendetUmMs != null) return getString(R.string.fern_beendet, zeit.format(java.util.Date(k.fernBeendetUmMs)))
        return null
    }

    /** Rückmeldung nach einem Klima-Tipp: neuer Wert in Klartext (REGEL 50+). */
    internal fun MainActivity.klimaRueckmeldung(aktion: String, k: LauncherKlima?) {
        val text = when (aktion) {
            "temp_hoch", "temp_runter" -> sollText(k)?.let { getString(R.string.klima_neu_soll, it) }
            "luft_hoch", "luft_runter" -> k?.stufe?.let { getString(R.string.klima_neu_luft, it.toString()) }
            "an" -> getString(R.string.klima_an_ok)
            "aus" -> getString(R.string.klima_aus_ok)
            "sitz_fahrer" -> k?.sitzFahrer?.let { getString(R.string.komfort_neu, getString(R.string.komfort_sitz_fahrer), stufeKlartext(it)) }
            "sitz_beifahrer" -> k?.sitzBeifahrer?.let { getString(R.string.komfort_neu, getString(R.string.komfort_sitz_beifahrer), stufeKlartext(it)) }
            "lueftung_fahrer" -> k?.lueftungFahrer?.let { getString(R.string.komfort_neu, getString(R.string.komfort_lueftung_fahrer), stufeKlartext(it)) }
            "lueftung_beifahrer" -> k?.lueftungBeifahrer?.let { getString(R.string.komfort_neu, getString(R.string.komfort_lueftung_beifahrer), stufeKlartext(it)) }
            "lenkrad" -> k?.lenkrad?.let { getString(R.string.komfort_neu, getString(R.string.komfort_lenkrad), getString(if (it) R.string.komfort_an else R.string.komfort_aus)) }
            "umluft" -> k?.umluft?.let { getString(R.string.komfort_neu, getString(R.string.komfort_umluft), getString(if (it) R.string.komfort_umluft_ein else R.string.komfort_frischluft)) }
            else -> null   // Auto-Modus, Entfrosten, Nur-Gebläse: kein Lese-Wert, nur „gesendet“
        } ?: getString(R.string.klima_gesendet)
        zeigeHinweis(text)
    }

    /** Info-Feld im Launcher (Fahrzeug, Akku, Wächter): Zeilen in Klartext, Panoptes nur über „Mehr in Panoptes“. */
    internal fun MainActivity.infoFeld(titel: String, ziel: String, zeilen: () -> List<String>) {
        val c = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(28), ui.dp(20), ui.dp(28), ui.dp(24)) }
        c.addView(kopf(titel))
        val liste = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        c.addView(liste, ui.lp(-1, -2, oben = 12))
        c.addView(ui.act(R.drawable.ic_pn_car, getString(R.string.mehr_in_panoptes)) { schliesseOverlay(); oeffnePanoptes(ziel) }
            .apply { orientation = LinearLayout.HORIZONTAL; (getChildAt(1) as? TextView)?.setPadding(ui.dp(12), 0, 0, 0) },
            ui.lp(-1, ui.dp(64), oben = 18))
        val zeichnen = {
            liste.removeAllViews()
            zeilen().ifEmpty { listOf(getString(R.string.unknown)) }.forEach { liste.addView(ui.text(it, 20f, 600), ui.lp(oben = 10)) }
        }
        zeichnen(); klimaFeldZeichnen = zeichnen
        zeigeOverlay(c, breit = false)
        (c.parent as? View)?.layoutParams = FrameLayout.LayoutParams(ui.dp(640), -2, Gravity.CENTER)
    }

    internal fun MainActivity.fahrzeugInfo() = infoFeld(summary?.vehicleName ?: getString(R.string.widget_fahrzeug), "vehicle") {
        val s = summary
        listOfNotNull(
            getString(R.string.range_format, s?.rangeKm?.let { nf.format(it) } ?: u),
            s?.socPct?.let { getString(R.string.info_akku, nf.format(it)) },
            s?.klima?.innenC?.let { getString(R.string.klima_innen, nf1.format(it)) },
            s?.reifen?.let { r -> listOf(r.vl, r.vr, r.hl, r.hr).takeIf { l -> l.any { it != null } }
                ?.joinToString(" · ") { it?.let { b -> nf1.format(b) } ?: "—" }?.let { getString(R.string.info_reifen, it) } },
            s?.gear?.let { getString(R.string.info_gang, it) })
    }

    internal fun MainActivity.akkuInfo() = infoFeld(getString(R.string.widget_akku), "charging") {
        val s = summary; val ch = s?.charging
        listOfNotNull(
            s?.socPct?.let { getString(R.string.info_akku, nf.format(it)) },
            s?.rangeKm?.let { getString(R.string.range_format, nf.format(it)) },
            when {
                ch == null -> null
                ch.active -> listOfNotNull(getString(R.string.akku_laedt, ch.kw?.let { nf1.format(it) } ?: u),
                    ch.targetPct?.let { getString(R.string.akku_ziel, nf.format(it)) }, ch.etaMin?.let { getString(R.string.akku_eta, nf.format(it)) }).joinToString(" · ")
                else -> getString(R.string.akku_laedt_nicht)
            },
            *gesundheitZeilen(s).toTypedArray())
    }

    // ---------- 0.1.38.8: Akku-Gesundheit wie die Web-Akku-Karte – BYD-Wert und Panoptes-Schätzung nebeneinander ----------

    internal fun MainActivity.sohProzent(v: Double?): String =
        v?.let { getString(R.string.akku_prozent, nf1.format(it)) } ?: getString(R.string.nicht_verfuegbar)

    /** Kurzform für Kachel und Startseite: „Auto 100 % · Schätzung 95,4 %“ (alter Kern: nur der Einzelwert). */
    internal fun MainActivity.gesundheitWerte(s: LauncherSummary?): String? = when (LauncherContract.gesundheitArt(s)) {
        LauncherContract.Gesundheit.ZWEI -> getString(R.string.akku_gesundheit_werte, sohProzent(s!!.sohAutoPct), sohProzent(s.sohSchaetzungPct))
        LauncherContract.Gesundheit.EINZELWERT -> getString(R.string.akku_prozent, nf.format(s!!.healthPct!!))
        LauncherContract.Gesundheit.KEINE -> null
    }

    /** Akku-Info: beide Werte je eine Zeile und die Erklärung, welcher gilt. */
    internal fun MainActivity.gesundheitZeilen(s: LauncherSummary?): List<String> = when (LauncherContract.gesundheitArt(s)) {
        LauncherContract.Gesundheit.ZWEI -> listOf(getString(R.string.akku_gesundheit_auto_zeile, sohProzent(s!!.sohAutoPct)),
            getString(R.string.akku_gesundheit_schaetzung_zeile, sohProzent(s.sohSchaetzungPct)), getString(R.string.akku_gesundheit_erklaerung))
        LauncherContract.Gesundheit.EINZELWERT -> listOf(getString(R.string.akku_gesundheit, nf.format(s!!.healthPct!!)))
        LauncherContract.Gesundheit.KEINE -> emptyList()
    }

    internal fun MainActivity.waechterInfo() = infoFeld(getString(R.string.widget_waechter), "waechter") {
        val w = summary?.waechter
        listOfNotNull(
            when (w?.an) { true -> getString(R.string.waechter_an); false -> getString(R.string.waechter_aus); null -> null },
            if (w?.scharf == true) getString(R.string.waechter_scharf) else null,
            if (w?.aufnahme == true) getString(R.string.waechter_aufnahme) else null)
    }

    /**
     * Navi direkt starten: eigene Wahl im Launcher, sonst die am Tacho gewählte Navi-App, sonst die erste installierte
     * bekannte Navi-App. Erst wenn es keine gibt, öffnet sich die Karte in Panoptes (mit Hinweis).
     */
    internal fun MainActivity.starteNavi() {
        val p = Fahrsicherheit.naviZiel(naviWahl(), summary?.naviGewaehlt, summary?.naviBekannt.orEmpty()) { startbar(it) }
        if (p != null) { starteApp(p); return }
        zeigeHinweis(getString(R.string.navi_keine_app)); oeffnePanoptes("navi")
    }

    /**
     * 0.1.43.63 Reiter „Karte“ (UI-Rundgang, 28.12.): ohne eigene Wahl die Panoptes-Navigation; eine in „Navi-App“
     * gewählte App öffnet wie bisher neben dem Launcher. Kachel „Navi“ und die Selbststeuerung bleiben, wie sie sind.
     * 0.1.43.64: Zielwahl und Führung im Launcher selbst ([naviFeld]); „Große Karte“ darin öffnet Panoptes.
     */
    internal fun MainActivity.karteOeffnen() {
        if (naviWahl() != null) karteMitStatus() else if (KernVerbindung.ohnePanoptes()) oeffnePanoptes("navi") else naviFeld()
    }

    /**
     * 0.1.39 (L1) „Karte“: die gewählte Navi-App geteilt neben dem Launcher (der zeigt dann die Statusspalte). Geht das
     * nicht (nicht teilbar / Fehler), sicher auf den Rückfall: Navi im Vollbild + Statusleiste oben (mit Overlay-Recht).
     */
    internal fun MainActivity.karteMitStatus() {
        val p = Fahrsicherheit.naviZiel(naviWahl(), summary?.naviGewaehlt, summary?.naviBekannt.orEmpty()) { startbar(it) }
        if (p == null) { zeigeHinweis(getString(R.string.navi_keine_app)); oeffnePanoptes("navi"); return }
        if (p == Raster.PANOPTES) { starteVollbild(p); return }
        io.execute {
            val r = client.nebenOeffnen(p)
            main.post {
                if (r == NebenErgebnis.OK) karteImSplit = p
                else { splitAbbruchLoggen(p, KartenStatus.abbruchGrund(r, summary?.gear)); karteVollbildMitLeiste(p) }
            }
        }
    }

    /** Einmalige, ehrliche Frage: ohne das Recht öffnet die Karte im Vollbild ohne Leiste. */
    internal fun MainActivity.leisteErlaubenFragen(p: String) {
        AlertDialog.Builder(this).setTitle(R.string.leiste_recht_titel).setMessage(R.string.leiste_recht_text)
            .setPositiveButton(R.string.oeffnen) { _, _ ->
                try { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                catch (_: Exception) { zeigeHinweis(getString(R.string.einstellung_fehlt)) }
            }
            .setNegativeButton(R.string.leiste_ohne) { _, _ -> starteVollbild(p) }.show()
            .getButton(AlertDialog.BUTTON_POSITIVE)?.apply { textSize = 20f; minHeight = ui.dp(64) }
    }

    /**
     * „Start“ neben der Karte: geteilten Bildschirm verlassen, Launcher im Vollbild (Kern verschiebt den Launcher-Task),
     * die Navi läuft dahinter weiter. Geht das nicht, wenigstens den Launcher nach vorn holen (bisheriges Verhalten).
     */
    internal fun MainActivity.splitVerlassen() {
        splitGewolltBeendet = true
        io.execute {
            val ok = client.splitBeenden()
            main.post {
                if (!ok) {
                    android.util.Log.w("PanoptesLauncher", "SPLIT_ENDE fehlgeschlagen, nur nach vorn")
                    startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
                }
            }
        }
    }

    // ---------- 0.1.44 (P1 Lücken-Paket): Zustände, dritter Bereich, Steigung, Wohin ----------

    internal fun MainActivity.steigungSichtbarSetzen() {
        steigungSichtbar = if (isInMultiWindowMode) layout.splitDritte == Kachel.STEIGUNG
            else layout.seiten.getOrNull(seite)?.any { it.kachel == Kachel.STEIGUNG } == true
    }

    internal fun MainActivity.zustandName(z: String) = getString(when (z) {
        LayoutZustand.FAHREN -> R.string.p1_zustand_fahren; LayoutZustand.LADEN -> R.string.p1_zustand_laden; else -> R.string.p1_zustand_parken })

    internal fun MainActivity.zustandAuto() = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(LayoutZustand.KEY_AUTO, true)

    internal fun MainActivity.eigeneZustaende(): Set<String> {
        val p = getSharedPreferences(PREFS, MODE_PRIVATE)
        return LayoutZustand.ALLE.filter { it != LayoutZustand.PARKEN && p.contains(LayoutZustand.schluessel(it, KEY_LAYOUT)) }.toSet()
    }

    /** Nach neuen Daten: geltenden Zustand prüfen; true = umgeschaltet (Ansicht neu gebaut). */
    internal fun MainActivity.zustandPruefen(jetzt: Long): Boolean {
        val gesperrt = bearbeiten || overlay != null
        val soll = if (!zustandAuto()) LayoutZustand.PARKEN else {
            val s = summary
            LayoutZustand.ermitteln(s?.gear, s?.acc, s?.charging?.active, s?.speedKmh)?.let { LayoutZustand.ziel(it, eigeneZustaende()) }
        }
        val neu = umschalter.melde(soll, zustand, jetzt, gesperrt) ?: return false
        zustandWechseln(neu)
        return true
    }

    internal fun MainActivity.zustandWechseln(z: String) {
        if (z == zustand) return
        zustand = z; layout = ladeLayout(); seite = 0; verlauf.leeren(); umschalter.vergessen()
        baueAlles()
        if (z == LayoutZustand.PARKEN && kernPrefs.getBoolean(KEY_OFFEN, false)) kernSpeichern()
    }

    /** Im Editor: Startseite eines Zustands bearbeiten; ein neues Fahren-/Laden-Layout beginnt als Kopie von Parken. */
    internal fun MainActivity.bearbeiteZustand(z: String) {
        if (z == zustand || !darfBedienen()) return
        val p = getSharedPreferences(PREFS, MODE_PRIVATE)
        val k = LayoutZustand.schluessel(z, KEY_LAYOUT)
        if (z != LayoutZustand.PARKEN && !p.contains(k)) {
            val parken = Raster.fromJson(p.getString(KEY_LAYOUT, null)) ?: layout
            p.edit().putString(k, Raster.toJson(parken)).apply()
        }
        zustand = z; layout = ladeLayout(); seite = 0; verlauf.leeren(); umschalter.vergessen()
        baueAlles()
        zeigeHinweis(getString(R.string.p1_zustand_bearbeiten, zustandName(z)))
    }

    internal fun MainActivity.zustandLoeschenFragen(z: String) {
        if (!darfBedienen()) return
        AlertDialog.Builder(this).setTitle(zustandName(z)).setMessage(getString(R.string.p1_zustand_loeschen_frage, zustandName(z)))
            .setPositiveButton(R.string.entfernen) { _, _ ->
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().remove(LayoutZustand.schluessel(z, KEY_LAYOUT)).apply()
                if (zustand == z) { zustand = LayoutZustand.PARKEN; layout = ladeLayout(); seite = 0; verlauf.leeren(); baueAlles() }
            }
            .setNegativeButton(R.string.abbrechen, null).show()
    }

    internal fun MainActivity.zustandAutoUmschalten() {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(LayoutZustand.KEY_AUTO, !zustandAuto()).apply()
        einstellungen(erweitert = true)
    }

    /** Dritter Bereich im Split wählen (aus = wie bisher zwei Bereiche). */
    internal fun MainActivity.splitDritteWaehlen() {
        val jetzt = layout.splitDritte
        auswahl(getString(R.string.p1_split_titel), listOf(((if (jetzt == null) "✓ " else "") + getString(R.string.aus)) to {
            if (darfBedienen()) gestaltet(SplitDrei.setzen(layout, null)) }) +
            SplitDrei.WAHL.map { k -> ((if (k == jetzt) "✓ " else "") + kachelName(k)) to { if (darfBedienen()) gestaltet(SplitDrei.setzen(layout, k)) } },
            getString(R.string.p1_split_hinweis))
    }

    /** Launcher-Hälfte im geteilten Bildschirm: Statusspalte, mit gewähltem dritten Bereich daneben bzw. darunter. */
    internal fun MainActivity.splitAnsicht(): View {
        val k = layout.splitDritte ?: return statusSpalte()
        val cfg = resources.configuration
        val neben = SplitDrei.nebeneinander(cfg.screenWidthDp, cfg.screenHeightDp)
        val c = LinearLayout(this).apply { orientation = if (neben) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL }
        val anteil = SplitDrei.anteilStatus(neben)
        c.addView(statusSpalte(), if (neben) ui.lp(0, -1, anteil) else ui.lp(-1, 0, anteil))
        val box = FrameLayout(this).apply { background = ui.glas() }
        // Aktualisierer ohne Seitenbindung: zeichneSeite() räumt sie sonst weg (die Spalte lebt bis zum nächsten baueAlles())
        val vorher = aktualisierer.size
        val v = widget(Element("p1split", ElementTyp.WIDGET, 0, 0, 2, 2, kachel = k))
        val neu = aktualisierer.subList(vorher, aktualisierer.size).toList()
        repeat(neu.size) { aktualisierer.removeAt(aktualisierer.size - 1) }
        neu.forEach { a -> aktualisierer += { a() } }
        v.setOnLongClickListener(null)
        box.addView(v, FrameLayout.LayoutParams(-1, -1))
        c.addView(box, (if (neben) ui.lp(0, -1, 1f - anteil) else ui.lp(-1, 0, 1f - anteil)).apply { setMargins(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(8)) })
        return c
    }

    /** „Wohin?“ ohne Zuhause/Arbeit: die Orte in Panoptes öffnen (dort anlegen). */
    internal fun MainActivity.orteAnlegen() = oeffnePanoptes("orte")

    /** „Wohin?“: Ziel in der gewählten Navi-App starten (sonst wählt Android); nie automatisch, nur auf Tipp. */
    internal fun MainActivity.wohinLos(z: Wohin.Ziel) {
        if (panoptesFuehrt()) { naviVorschau(z); return }   // 0.1.43.64: ohne gewählte Navi-App führt Panoptes, der Launcher bleibt vorne
        val p = Fahrsicherheit.naviZiel(naviWahl(), summary?.naviGewaehlt, summary?.naviBekannt.orEmpty()) { startbar(it) }
        try { startActivity(Wohin.intent(z, p)) } catch (_: Exception) {
            try { startActivity(Wohin.intent(z, null)) } catch (_: Exception) { zeigeHinweis(getString(R.string.navi_keine_app)) }
        }
    }

    /** 0.1.39 (L1): schmale Statusspalte neben der Karte – große Werte, große Knöpfe, keine Texteingabe. */
    internal fun MainActivity.statusSpalte(): View {
        // 0.1.40 (L2): Teile selbst zusammengestellt (Einstellungen → Erweitert → Statusspalte), „Start“ ist immer da
        val t = layout.spalte
        val c = spalte(18)
        val zeile = ui.zahl("—", 30f); if (t.any { it == "akku" || it == "reichweite" || it == "gang" }) c.addView(zeile)
        val uhr = ui.zahl("", 30f); if ("uhr" in t) c.addView(uhr, ui.lp(oben = 8))
        val waechter = ui.text("", 17f, 600, ui.p.onSurfaceVariant); if ("waechter" in t) c.addView(waechter, ui.lp(oben = 8))
        val titel = ui.text("", 16f, 600).apply { maxLines = 2 }; if ("musik" in t) c.addView(titel, ui.lp(oben = 18))
        val tasten = LinearLayout(this)
        listOf(R.drawable.ic_pn_music to KeyEvent.KEYCODE_MEDIA_PREVIOUS, R.drawable.ic_pn_music to KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            R.drawable.ic_pn_music to KeyEvent.KEYCODE_MEDIA_NEXT).forEachIndexed { i, (res, code) ->
            tasten.addView(ui.act(res, getString(arrayOf(R.string.leiste_zurueck, R.string.leiste_musik, R.string.leiste_weiter)[i])) { medienTaste(code) },
                ui.lp(0, ui.dp(64), 1f, rechts = 6))
        }
        if ("musik" in t) c.addView(tasten, ui.lp(-1, -2, oben = 6))
        if ("kamera" in t) c.addView(ui.act(R.drawable.ic_pn_camera, getString(R.string.leiste_kamera)) { oeffnePanoptes("live") }, ui.lp(-1, ui.dp(64), oben = 18))
        // 0.1.41 (LC): „Navi aufs Kombi“ – nur mit Einstellung und solange der Kern nicht „geht nicht“ gesagt hat
        val kombi = ui.act(R.drawable.ic_pn_nav, getString(R.string.kombi_knopf)) { kombiTipp() }
        if (Kombi.knopfZeigen(kombiKnopfAn(), kombiAngeboten)) c.addView(kombi.also { kombiKnopf = it }, ui.lp(-1, ui.dp(64), oben = 10))
        c.addView(ui.act(R.drawable.ic_pn_status, getString(R.string.leiste_start)) { splitVerlassen() }, ui.lp(-1, ui.dp(64), oben = 10))
        // nicht reg{}: zeichneSeite() räumt KachelAktualisierer weg; die Spalte lebt bis zum nächsten baueAlles()
        aktualisierer += {
            val s = summary
            zeile.text = KartenStatus.zeile(if ("akku" in t) s?.socPct else null, if ("reichweite" in t) s?.rangeKm else null,
                if ("gang" in t) s?.gear else null)
            uhr.text = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
            waechter.text = getString(if (s?.waechter?.an == true) R.string.leiste_waechter_an else R.string.leiste_waechter_aus)
            titel.text = medien?.titel ?: s?.media?.title ?: ""
            (kombi.getChildAt(1) as? TextView)?.text = getString(if (s?.tachoAktiv == true) R.string.kombi_normal else R.string.kombi_knopf)
        }
        return ScrollView(this).apply { addView(c) }
    }

    internal fun MainActivity.kombiKnopfAn() = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(Kombi.KEY_KNOPF, false)

    internal fun MainActivity.kombiZiel() = Kombi.ziel(karteImSplit,
        Fahrsicherheit.naviZiel(naviWahl(), summary?.naviGewaehlt, summary?.naviBekannt.orEmpty()) { startbar(it) })

    /** Einstellung: erst den Kern fragen (nur lesen); sagt er „nein“, bleibt der Knopf aus und der Grund wird genannt. */
    internal fun MainActivity.kombiEinstellung() {
        val an = kombiKnopfAn()
        if (an) { kombiSetzen(false); return }
        val p = kombiZiel() ?: KartenStatus.GOOGLE_MAPS
        io.execute {
            val st = client.kombiStand(p)
            main.post {
                if (isFinishing) return@post
                kombiAngeboten = st?.angeboten
                if (st != null && !st.angeboten) { kombiDialog(R.string.kombi_geht_nicht, false); return@post }
                kombiSetzen(true)
                kombiDialog(R.string.kombi_info, false)
            }
        }
    }

    internal fun MainActivity.kombiSetzen(an: Boolean) {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(Kombi.KEY_KNOPF, an).apply()
        baueAlles(); einstellungen(erweitert = true)
    }

    internal fun MainActivity.kombiDialog(text: Int, panoptesOeffnen: Boolean) {
        val d = AlertDialog.Builder(this).setTitle(R.string.kombi_einstellung).setMessage(text)
        if (panoptesOeffnen) d.setPositiveButton(R.string.oeffnen) { _, _ -> oeffnePanoptes("display") }.setNegativeButton(R.string.zurueck, null)
        else d.setPositiveButton(R.string.verstanden, null)
        d.show().getButton(AlertDialog.BUTTON_POSITIVE)?.apply { textSize = 20f; minHeight = ui.dp(64) }
    }

    /** Tipp auf den Knopf: läuft schon etwas am Kombi → zurück zum normalen Tacho, sonst die Navi aufs Kombi. */
    internal fun MainActivity.kombiTipp() {
        if (summary?.tachoAktiv == true) {
            io.execute { val ok = client.tachoNormal(); main.post { zeigeHinweis(getString(if (ok) R.string.kombi_zurueck else R.string.launch_failed)) } }
            return
        }
        val p = kombiZiel() ?: run { zeigeHinweis(getString(R.string.navi_keine_app)); return }
        io.execute {
            val grund = client.kombiStarten(p)
            main.post { if (!isFinishing) kombiErgebnis(grund) }
        }
    }

    internal fun MainActivity.kombiErgebnis(grund: String?) {
        if (grund == null) { zeigeHinweis(getString(R.string.kombi_laeuft)); return }
        android.util.Log.i("PanoptesLauncher", "KOMBI abgelehnt: $grund")
        when (Kombi.hinweis(grund)) {
            Kombi.Hinweis.GEHT_NICHT -> { kombiAngeboten = false; kombiKnopf?.visibility = View.GONE; kombiDialog(R.string.kombi_geht_nicht, false) }
            Kombi.Hinweis.FREIGEBEN -> kombiDialog(R.string.kombi_freigeben, true)
            Kombi.Hinweis.NUR_STAND -> zeigeHinweis(getString(R.string.kombi_nur_stand))
            Kombi.Hinweis.KEINE_NAVI -> zeigeHinweis(getString(R.string.navi_keine_app))
            Kombi.Hinweis.FEHLER -> zeigeHinweis(getString(R.string.launch_failed))
        }
    }

    /** Seitenblick: Stand vom Kern lesen, Regel erklären, dann ein- bzw. ausschalten (nur über den Kern). */
    internal fun MainActivity.seitenblickFragen() {
        io.execute {
            val st = client.seitenblickStand()
            main.post {
                if (isFinishing) return@post
                if (st == null) { zeigeHinweis(getString(R.string.seitenblick_nicht_erreichbar)); return@post }   // G8 E2E 0.1.41
                val text = getString(R.string.seitenblick_regel) +
                    (if (st.blinker == "nicht_lesbar") "\n\n" + getString(R.string.seitenblick_blinker_fehlt) else "") +
                    "\n\n" + getString(R.string.seitenblick_ist) + " " + getString(if (st.an) R.string.an else R.string.aus)
                AlertDialog.Builder(this).setTitle(R.string.seitenblick_titel).setMessage(text)
                    .setPositiveButton(if (st.an) R.string.seitenblick_aus else R.string.seitenblick_an) { _, _ -> seitenblickSchalten(!st.an) }
                    .setNegativeButton(R.string.zurueck, null).show()
                    .getButton(AlertDialog.BUTTON_POSITIVE)?.apply { textSize = 20f; minHeight = ui.dp(64) }
            }
        }
    }

    internal fun MainActivity.seitenblickSchalten(an: Boolean) {
        io.execute {
            val ok = client.seitenblickSchalten(an)
            main.post { zeigeHinweis(getString(if (!ok) R.string.seitenblick_fehler else if (an) R.string.seitenblick_ist_an else R.string.seitenblick_ist_aus)) }   // G8 E2E 0.1.41
        }
    }

    internal fun MainActivity.naviWahl(): String? = getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_NAVI, null)

    /** Einstellung „Navi-App“: Automatisch (Tacho-Wahl) oder eine der installierten Navi-Apps. */
    internal fun MainActivity.naviWaehlen() {
        val kandidaten = (listOfNotNull(summary?.naviGewaehlt) + summary?.naviBekannt.orEmpty()).distinct().filter { startbar(it) }
        val punkte = mutableListOf<Pair<String, () -> Unit>>(getString(R.string.navi_app_auto) to {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().remove(KEY_NAVI).apply(); einstellungen()
        })
        kandidaten.forEach { p -> punkte += ((if (p == naviWahl()) "✓ " else "") + appName(p)) to {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_NAVI, p).apply(); einstellungen()
        } }
        auswahl(getString(R.string.navi_app), punkte, fuss = getString(if (kandidaten.isEmpty()) R.string.navi_keine_app else R.string.navi_app_hilfe))
    }

    internal fun MainActivity.startbar(p: String) = appsNachPaket.containsKey(p) ||
        runCatching { packageManager.getLaunchIntentForPackage(p) != null }.getOrDefault(false)

    internal fun MainActivity.starteApp(p: String) {
        val a = appsNachPaket[p]
        if (a != null && !Fahrsicherheit.appStartErlaubt(a.video, summary?.gear, summary?.fahrtHinweis == true)) { zeigeHinweis(getString(R.string.video_nur_p)); return }
        if (Raster.oeffnetNeben(layout, p) && p != Raster.PANOPTES) { nebenStarten(p); return }
        starteVollbild(p)
    }

    /**
     * 0.1.38.5: neben dem Launcher öffnen. Kann die App das nicht (Kern prüft vorher) oder klappt es nicht, kommt eine
     * ehrliche Frage mit großem „Im Vollbild öffnen“ – nie mehr stilles Vollbild.
     */
    internal fun MainActivity.nebenStarten(p: String) {
        if (teilbarCache[p] == "nein") { nichtTeilbarFragen(p, NebenErgebnis.NICHT_TEILBAR); return }
        io.execute {
            val r = client.nebenOeffnen(p)
            if (r == NebenErgebnis.NICHT_TEILBAR) teilbarCache[p] = "nein"
            main.post {
                when (r) {
                    NebenErgebnis.OK -> Unit
                    NebenErgebnis.VOLLBILD -> zeigeHinweis(getString(R.string.neben_geht_nicht))
                    else -> nichtTeilbarFragen(p, r)
                }
            }
        }
    }



    internal fun MainActivity.nichtTeilbarFragen(p: String, r: NebenErgebnis) {
        AlertDialog.Builder(this).setTitle(appName(p))
            .setMessage(if (r == NebenErgebnis.NICHT_TEILBAR) R.string.neben_nicht_teilbar else R.string.neben_fehlgeschlagen)
            .setPositiveButton(R.string.im_vollbild_oeffnen) { _, _ -> starteVollbild(p) }
            .setNegativeButton(R.string.abbrechen, null).show()
            .getButton(AlertDialog.BUTTON_POSITIVE)?.apply { textSize = 20f; minHeight = ui.dp(64) }
    }

    /** Langdruck-Menüpunkt „Neben dem Launcher öffnen“, mit ehrlichem Vermerk, wenn die App es nicht kann. */
    internal fun MainActivity.nebenPunkt(p: String): Pair<String, () -> Unit> =
        (getString(R.string.neben_jetzt) + if (teilbarCache[p] == "nein") " – " + getString(R.string.neben_kurz_nein) else "") to { nebenStarten(p) }

    internal fun MainActivity.teilbarLaden(pakete: List<String>) {
        val offen = pakete.filter { !teilbarCache.containsKey(it) }
        if (offen.isEmpty()) return
        io.execute { client.teilbar(offen).forEach { (k, v) -> teilbarCache[k] = v } }
    }

    internal fun MainActivity.starteVollbild(p: String) {
        // 0.1.41 (CP): CarPlay/AA ohne Start-Intent über die am Surf belegte Activity
        val i = packageManager.getLaunchIntentForPackage(p) ?: rueckfallIntent(p)
        if (i == null) { zeigeHinweis(getString(R.string.app_fehlt)); return }
        try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) { zeigeHinweis(getString(R.string.launch_failed)) }
    }

    internal fun MainActivity.appInfo(p: String) {
        try { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$p")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        catch (_: Exception) { zeigeHinweis(getString(R.string.launch_failed)) }
    }

    internal fun MainActivity.zugriffErklaeren() {
        // M1: am BYD ist die Android-Seite gesperrt (Fehlermeldung des IVI) – ehrliche Erklärung ohne Knopf dorthin
        if (!MusikAnzeige.androidSeite(byd)) {
            AlertDialog.Builder(this).setTitle(R.string.medien_zugriff).setMessage(R.string.medien_zugriff_byd)
                .setPositiveButton(android.R.string.ok, null).show()
            return
        }
        AlertDialog.Builder(this).setTitle(R.string.medien_zugriff).setMessage(R.string.medien_zugriff_text)
            .setPositiveButton(R.string.oeffnen) { _, _ -> zugriffSeite() }.setNegativeButton(R.string.abbrechen, null).show()
    }

    /** Android-Seite „Benachrichtigungszugriff“; erlauben muss der Nutzer dort selbst. Am BYD nie (gesperrt, M1). */
    internal fun MainActivity.zugriffSeite() {
        if (!MusikAnzeige.androidSeite(byd)) { zugriffErklaeren(); return }
        try { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) } catch (_: Exception) { zeigeHinweis(getString(R.string.einstellung_fehlt)) }
    }

    /** Medientaste: an die Sitzung (mit Zugriff), sonst als Android-Medientaste. Kein Fahrzeugbefehl. */
    internal fun MainActivity.medienTaste(code: Int) {
        val c = medien?.controller
        if (c != null) {
            val tc = c.transportControls
            when (code) {
                KeyEvent.KEYCODE_MEDIA_PREVIOUS -> tc.skipToPrevious()
                KeyEvent.KEYCODE_MEDIA_NEXT -> tc.skipToNext()
                else -> if (medien?.spielt == true) tc.pause() else tc.play()
            }
            return
        }
        val am = getSystemService(AUDIO_SERVICE) as AudioManager
        val t = SystemClock.uptimeMillis()
        am.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0))
        am.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0))
    }

    /** Panoptes öffnen, optional direkt auf einer Seite (Deep-Link navigate_to, NavigateZiel in Panoptes). */
    internal fun MainActivity.oeffnePanoptes(ziel: String? = null, extra: Pair<String, String>? = null) {
        val i = packageManager.getLaunchIntentForPackage(Raster.PANOPTES)
        if (i == null) { zeigeHinweis(getString(R.string.app_fehlt)); return }
        ziel?.let { i.putExtra("navigate_to", it) }
        extra?.let { i.putExtra(it.first, it.second) }
        try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) { zeigeHinweis(getString(R.string.launch_failed)) }
    }

    /**
     * Rückweg zum BYD-Startbildschirm. Startet gezielt den vom System gemeldeten Home
     * (nie die eigene App, nie die Android-Auswahl, siehe [HomeRueckweg]). Ohne Ziel
     * schließt sich nur die eigene Ansicht; Android zeigt dann, was darunter liegt.
     */
    internal fun MainActivity.zumBydStart() {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val standard = packageManager.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo?.let { HomeKandidat(it.packageName, it.name) }
        val kandidaten = packageManager.queryIntentActivities(home, 0)
            .map { HomeKandidat(it.activityInfo.packageName, it.activityInfo.name) }
        val ziel = HomeRueckweg.ziel(packageName, standard, kandidaten)
        if (ziel == null) { finish(); return }
        try {
            startActivity(Intent(home).setClassName(ziel.packageName, ziel.className).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
            finish()
        }
    }
