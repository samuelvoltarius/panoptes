package at.greenchili.surfmate.onboarding.schritte

import android.Manifest
import android.content.pm.PackageManager
import android.util.TypedValue
import android.view.View
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.Switch
import at.greenchili.surfmate.R
import at.greenchili.surfmate.overlay.SetupGuideDialog
import org.json.JSONObject

/**
 * Was der Assistent von der App braucht (MainActivity/OnboardingHost liefern das). So bleiben die
 * vorhandenen Abläufe (ADB-Popup, Fahrzeug-Dialog, Kamera-Zuordnung, Fernzugang, Rundgang) unverändert.
 */
interface AssistentHost {
    /** Daemon starten → das Android-Popup „USB-Debugging zulassen?“ erscheint (erst NACH der Erklärung). */
    fun usbAnfragen()
    /** Nur das BYD-Infotainment stellt den lokalen ADB-Dienst bereit; ein normales Android-Handy nicht. */
    fun istBydInfotainment(): Boolean
    fun daemonLaeuft(ergebnis: (Boolean) -> Unit)
    fun kamerasZuordnen(fertig: (Boolean) -> Unit)
    fun fernzugang(fertig: (Boolean) -> Unit)
    /**
     * Web-Seite in der App öffnen (z. B. „telegram.html“, „system.html#planerKarte“). 0.1.38.11: [titel] = Name des
     * Schritts für die Kopfzeile der Ebene („Einrichtung · Tacho“).
     */
    fun seiteOeffnen(pfad: String, titel: CharSequence? = null)
    /**
     * 0.1.38.11 (M1): Einrichtung unterbrechen und zur Oberfläche mit Menüleiste zurück. Markiert nichts als erledigt –
     * der Assistent kommt beim nächsten Start wieder bzw. über Einstellungen → Einrichtung.
     */
    fun unterbrechen() {}
}

// ================================================================ Teil D: Rechte

/**
 * 0.1.38.5 „Panoptes darf loslegen“ – EIN Bildschirm bündelt die vier Android-Freigaben: Autostart, Anzeige über
 * anderen Apps, Android-Rechte und die USB-Freigabe (der Daemon-Start). Jede Zeile öffnet ihren eigenen
 * System-Dialog; der Bildschirm erkennt die Erteilung selbst (alle 2 s) und schaltet „Weiter“ erst frei, wenn
 * alle vier erteilt sind und der Daemon läuft. So wird „läuft schnell“ zu drei Bildschirmen.
 *
 * Gespeichert werden alle vier als Prüf-Schritte (§0, {geprueft, ok}). Vor der USB-Freigabe läuft kein Daemon,
 * dann merkt der [Vorlauf] die Antworten und reicht sie nach. Fail-closed: ohne BYD-Infotainment kann die
 * USB-Freigabe nicht erteilt werden – „Weiter“ bleibt gesperrt (die Kern-App gehört aufs Fahrzeugdisplay).
 */
class FreigabenSchritt(id: String, a: Assistent, private val host: AssistentHost) : SchrittAnsicht(id, a) {
    private lateinit var liste: LinearLayout
    private val ids = listOf("autostart", "ueberlagerung", "rechte", "usb_freigabe")

    // Der Bundle-Schritt bringt Panoptes erst zum Laufen und enthält die Pflicht-USB-Freigabe → nicht überspringbar.
    override val spaeterZeigen = false
    override val spaeterIds: List<String> get() = ids

    private val usbAblauf = UsbFreigabeAblauf()
    private var usbZustand = UsbFreigabeAblauf.Zustand.BEREIT
    private var bydInfotainment = true
    /** 0.1.43.20: BYD-Seiten, die es auf diesem Gerät wirklich gibt (sonst kein Knopf). */
    private var bydSeiten: List<String> = emptyList()
    private var bydAutostartBelegt = false

    private fun autostartOk() = !SetupGuideDialog.autostartFehlt(a.activity)
    private fun anzeigeOk() = !SetupGuideDialog.ueberlagerungFehlt(a.activity)
    private fun erteilt(p: String) = a.activity.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    private fun rechteOk() = ANDROID_RECHTE.all { erteilt(it) }
    private fun usbOk() = usbZustand == UsbFreigabeAblauf.Zustand.ERLEDIGT
    private fun ok(schritt: String) = when (schritt) {
        "autostart" -> autostartOk(); "ueberlagerung" -> anzeigeOk(); "rechte" -> rechteOk(); else -> usbOk()
    }

    override fun ansicht(): View = spalte().apply {
        dazu(titel(t.res(R.string.einr_freigaben_titel)), 0f)
        dazu(a.text(t.res(R.string.einr_freigaben_text), 17f, leise = true))
        liste = spalte()
        dazu(liste, 16f)
    }

    override fun betreten() {
        bydInfotainment = host.istBydInfotainment()
        bydSeiten = at.greenchili.surfmate.einrichtung.BydSeiten.verfuegbar(a.activity,
            listOf(at.greenchili.surfmate.einrichtung.BydSeiten.AUTOSTART, at.greenchili.surfmate.einrichtung.BydSeiten.RECHTE))
        bydAutostartBelegt = at.greenchili.surfmate.einrichtung.BydSeiten.autostartBelegt()
        pruefe()
    }

    /** Autostart/Anzeige/Rechte prüft die App selbst (synchron); den Daemon-Lauf fragt sie asynchron ab, dann zeichnen. */
    private fun pruefe() {
        if (!bydInfotainment) {
            usbZustand = UsbFreigabeAblauf.Zustand.NICHT_UNTERSTUETZT
            zeichne()
            // die drei Android-Freigaben trotzdem weiter selbst erkennen (sonst bleibt eine erteilte Zeile auf ✗)
            if (!(autostartOk() && anzeigeOk() && rechteOk())) nachher(2000) { pruefe() }
            return
        }
        host.daemonLaeuft { laeuft ->
            a.haupt.post {
                usbZustand = usbAblauf.zustand(true, laeuft, android.os.SystemClock.elapsedRealtime())
                zeichne()
                if (!ids.all { ok(it) }) nachher(2000) { pruefe() }
            }
        }
    }

    private fun zeichne() {
        liste.removeAllViews()
        zeile(R.string.einr_freigabe_autostart, autostartOk()) { SetupGuideDialog.autostartEinrichten(a.activity) }
        zeile(R.string.einr_freigabe_anzeige, anzeigeOk()) { SetupGuideDialog.ueberlagerungOeffnen(a.activity) }
        zeile(R.string.einr_freigabe_rechte, rechteOk()) {
            // schon alle erteilt (Zeile noch nicht neu gezeichnet): leere Liste würde Android abstürzen lassen
            val fehlen = ANDROID_RECHTE.filter { !erteilt(it) }
            if (fehlen.isEmpty()) zeichne() else a.activity.requestPermissions(fehlen.toTypedArray(), 4711)
        }
        usbZeile()
        bydZeile()
        a.geaendert()
    }

    private fun zeile(text: Int, ok: Boolean, klick: () -> Unit) {
        val z = LinearLayout(a.activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
        z.addView(a.text((if (ok) "✓ " else "✗ ") + t.res(text), 21f, fett = true).apply { if (!ok) setTextColor(a.farbeWarnung) },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (!ok) z.addView(a.knopf(t.res(R.string.einr_freigabe_knopf), primaer = true, klick = klick))
        liste.dazu(z, 12f)
    }

    /** Die USB-Zeile: eigener Zustand (Warte/Zeit abgelaufen/erledigt), Knopf löst das Android-Popup aus. */
    private fun usbZeile() {
        val ok = usbOk()
        val z = LinearLayout(a.activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
        z.addView(a.text((if (ok) "✓ " else "✗ ") + t.res(R.string.einr_usb_titel), 21f, fett = true).apply { if (!ok) setTextColor(a.farbeWarnung) },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (!ok && usbZustand != UsbFreigabeAblauf.Zustand.NICHT_UNTERSTUETZT) {
            val knopfText = when (usbZustand) {
                UsbFreigabeAblauf.Zustand.WARTET -> t.res(R.string.einr_usb_knopf_warte)
                UsbFreigabeAblauf.Zustand.ZEIT_ABGELAUFEN -> t.res(R.string.einr_usb_knopf_nochmal)
                else -> t.res(R.string.einr_usb_knopf)
            }
            val b = a.knopf(knopfText, primaer = true) { usbAnfordern() }
            if (usbZustand == UsbFreigabeAblauf.Zustand.WARTET) b.isEnabled = false
            z.addView(b)
        }
        liste.dazu(z, 12f)
        // Erklärung je Zustand (warum / Popup-Beschreibung / nicht unterstützt)
        val hinweis = when (usbZustand) {
            UsbFreigabeAblauf.Zustand.NICHT_UNTERSTUETZT -> t.res(R.string.einr_usb_nur_infotainment)
            UsbFreigabeAblauf.Zustand.WARTET -> t.res(R.string.einr_usb_popup)
            UsbFreigabeAblauf.Zustand.ZEIT_ABGELAUFEN -> t.res(R.string.einr_usb_zeit_abgelaufen)
            UsbFreigabeAblauf.Zustand.ERLEDIGT -> ""
            UsbFreigabeAblauf.Zustand.BEREIT -> t.res(R.string.einr_usb_warum)
        }
        if (hinweis.isNotEmpty()) liste.dazu(a.text(hinweis, 16f, leise = usbZustand != UsbFreigabeAblauf.Zustand.WARTET).apply {
            if (usbZustand == UsbFreigabeAblauf.Zustand.WARTET) setTextColor(a.farbeAkzent)
            if (usbZustand == UsbFreigabeAblauf.Zustand.ZEIT_ABGELAUFEN) setTextColor(a.farbeWarnung)
        }, 4f)
    }

    /** 0.1.43.20: BYDs eigene Seiten zum Selbst-Nachsehen (öffnen nur, stellen nichts ein). Gibt es keine: nichts. */
    private fun bydZeile() {
        if (bydSeiten.isEmpty()) return
        liste.dazu(a.text(t.res(R.string.einr_byd_seiten_titel), 19f, fett = true), 22f)
        // Sperrliste (Fundgrube Teil 2, AutoStartEnabler): „AN = Start gesperrt“ nur auf DiLink 3 / Surf gemessen (0.1.43.21);
        // sonst der neutrale Satz (umstellen, einmal aus/ein, nachsehen). Satz nur mit Autostart-Knopf.
        if (at.greenchili.surfmate.einrichtung.BydSeiten.AUTOSTART in bydSeiten) {
            val satz = if (bydAutostartBelegt) R.string.einr_byd_seiten_text else R.string.einr_byd_seiten_text_neutral
            liste.dazu(a.text(t.res(satz), 16f, leise = true), 4f)
        }
        val z = LinearLayout(a.activity).apply { orientation = LinearLayout.HORIZONTAL }
        val abstand = (12 * a.activity.resources.displayMetrics.density).toInt()
        for (k in bydSeiten) {
            val text = if (k == at.greenchili.surfmate.einrichtung.BydSeiten.AUTOSTART) R.string.einr_byd_autostart else R.string.einr_byd_rechte
            z.addView(a.knopf(t.res(text)) { at.greenchili.surfmate.einrichtung.BydSeiten.oeffnen(a.activity, k) },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { rightMargin = abstand })
        }
        liste.dazu(z, 8f)
    }

    private fun usbAnfordern() {
        usbAblauf.anfragen(android.os.SystemClock.elapsedRealtime())
        usbZustand = UsbFreigabeAblauf.Zustand.WARTET
        host.usbAnfragen()
        pruefe()
    }

    override fun weiterMoeglich(): Boolean = ids.all { ok(it) }

    override fun weiter(fertig: (Boolean, String?) -> Unit) {
        fun speichere(rest: List<String>) {
            val s = rest.firstOrNull() ?: return fertig(true, null)
            a.speichereAntwort(s, JSONObject().put("geprueft", true).put("ok", ok(s))) { gut, text ->
                if (gut) speichere(rest.drop(1)) else fertig(false, text)
            }
        }
        speichere(ids)
    }

    companion object {
        /** Die Android-Rechte (auch für den Abgleich beim App-Start, OnboardingHost). */
        val ANDROID_RECHTE = listOf(Manifest.permission.CAMERA, Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.WRITE_EXTERNAL_STORAGE)
    }
}

// ================================================================ Teil E: Auto + Kameras

class AutoSchritt(a: Assistent, private val host: AssistentHost) : SchrittAnsicht("auto", a) {
    private var modell: String? = null
    private lateinit var modellText: android.widget.TextView

    override fun ansicht(): View = spalte().apply {
        dazu(titel(t.res(R.string.einr_auto_titel)), 0f)
        val f = a.stand().faehigkeiten
        if (f == null) {
            dazu(a.text(t.res(R.string.einr_auto_unbekannt), 17f, leise = true))
        } else {
            faehigkeiten(f).forEach { (name, wert) ->
                val z = when (wert) { "ja" -> "✓ "; "nein" -> "✗ "; else -> "? " }
                val text = z + name + when (wert) { "ja" -> ""; "nein" -> " – " + t.res(R.string.einr_kann_nicht); else -> " – " + t.res(R.string.einr_unbekannt) }
                dazu(a.text(text, 18f), 6f)
            }
            dazu(a.text(t.res(R.string.einr_auto_ausblenden), 17f, leise = true))
        }
        dazu(a.text(t.res(R.string.einr_auto_modell), 20f, fett = true), 20f)
        // 0.1.39 A1: kein Knopf „Modell und Akku wählen“ mehr (öffnete den Dialog im gelöschten Dashboard, tat nichts) –
        // Panoptes liest das Modell aus dem Auto, sonst der Menüweg in der Web-Oberfläche
        dazu(a.text(t.res(R.string.einr_auto_menueweg), 17f, leise = true), 4f)
        modellText = a.text("", 18f, leise = true)
        dazu(modellText, 4f)
        dazu(a.knopf(t.res(R.string.einr_weiss_nicht)) {
            modell = "unbekannt"; modellText.text = t.res(R.string.einr_auto_weiss_nicht_satz); a.geaendert()
        }, 8f)
    }

    /** faehigkeiten → (Name, ja|nein|unbekannt). Unbekanntes bleibt „unbekannt“, nie „ja“. */
    private fun faehigkeiten(f: JSONObject): List<Pair<String, String>> {
        val l = ArrayList<Pair<String, String>>()
        fun norm(v: String) = if (v == "ja" || v == "nein") v else "unbekannt"
        f.optJSONObject("kameras")?.let { k ->
            val n = if (k.has("anzahl") && !k.isNull("anzahl")) k.optInt("anzahl", -1) else -1
            l.add(Pair(if (n >= 0) t.res(R.string.einr_f_kameras_n, n) else t.res(R.string.einr_f_kameras), norm(k.optString("status", "unbekannt"))))
        }
        val namen = mapOf("ladestand" to R.string.einr_wert_ladestand, "spannung12v" to R.string.einr_wert_12v,
            "innentemperatur" to R.string.einr_wert_innen, "akkutemperatur" to R.string.einr_wert_akkutemp,
            "reifendruck" to R.string.einr_wert_reifen)
        f.optJSONObject("werte")?.let { w ->
            namen.forEach { (k, res) -> if (w.has(k)) l.add(Pair(t.res(res), norm(w.optString(k)))) }
        }
        f.optJSONObject("ueberProjektion")?.let { p ->
            if (p.has("carplay")) l.add(Pair(t.res(R.string.einr_wert_carplay), norm(p.optString("carplay"))))
            if (p.has("androidauto")) l.add(Pair(t.res(R.string.einr_wert_androidauto), norm(p.optString("androidauto"))))
        }
        return l
    }

    override fun weiterMoeglich(): Boolean = modell != null
    override fun antwort(): JSONObject = JSONObject().put("modell", modell ?: "unbekannt")
}

class KamerasSchritt(a: Assistent, private val host: AssistentHost) : SchrittAnsicht("kameras", a) {
    private var gespeichert = false
    private lateinit var status: android.widget.TextView
    override fun ansicht(): View = spalte().apply {
        dazu(titel(t.res(R.string.einr_kameras_titel)), 0f)
        dazu(a.text(t.res(R.string.einr_kameras_text)))
        dazu(a.knopf(t.res(R.string.einr_kameras_knopf), primaer = false) {
            host.kamerasZuordnen { ok -> gespeichert = ok; status.text = if (ok) "✓ " + t.res(R.string.einr_kameras_ok) else t.res(R.string.einr_kameras_nicht); a.geaendert() }
        }, 18f)
        status = a.text("", 18f, fett = true)
        dazu(status)
    }
    override fun weiterMoeglich(): Boolean = gespeichert
    override fun antwort(): JSONObject = JSONObject().put("geprueft", true).put("ok", gespeichert)
}

// ================================================================ Teil F: Daten teilen (alle aus, je Was/Wofür/Wohin)

class DatenSchritt(a: Assistent) : SchrittAnsicht("daten", a) {
    private lateinit var liste: LinearLayout
    private val schalter = LinkedHashMap<String, Switch>()

    override fun ansicht(): View = spalte().apply {
        dazu(titel(t.res(R.string.einr_daten_titel)), 0f)
        dazu(a.text(t.res(R.string.einr_daten_text), 17f, leise = true))
        liste = spalte()
        dazu(liste)
    }

    override fun betreten() {
        if (!a.stand().vomKern) return
        a.imHintergrund({ EinrichtungApi.get("/api/einstellungen/schema") }) { r ->
            liste.removeAllViews(); schalter.clear()
            val gr = r?.json?.optJSONArray("gruppen") ?: return@imHintergrund
            for (i in 0 until gr.length()) {
                val g = gr.optJSONObject(i) ?: continue
                if (g.optString("id") != "datenschutz") continue
                val f = g.optJSONArray("felder") ?: continue
                for (j in 0 until f.length()) {
                    val feld = f.optJSONObject(j) ?: continue
                    if (feld.optString("typ") != "bool" || feld.optBoolean("sichtbar", true).not()) continue
                    val key = feld.optString("key")
                    val sw = Switch(a.activity).apply {
                        text = feld.optString("titel", key)
                        setTextSize(TypedValue.COMPLEX_UNIT_PX, a.schrift(19f))
                        setTextColor(a.farbeText)
                        minHeight = a.knopfHoehe
                        isChecked = false                       // alle aus, keine Vorauswahl
                    }
                    schalter[key] = sw
                    liste.dazu(sw, 14f)
                    val hilfe = feld.optString("hilfe", "")
                    val bt = feld.optJSONObject("bestaetigungText")?.optString("text", "") ?: ""
                    (if (bt.isNotEmpty()) bt else hilfe).takeIf { it.isNotEmpty() }?.let { liste.dazu(a.text(it, 16f, leise = true), 2f) }
                }
            }
            if (schalter.isEmpty()) liste.dazu(a.text(t.res(R.string.einr_daten_keine), 17f, leise = true))
        }
    }

    /** Nur genannte Freigaben werden geschrieben; nicht genannte bleiben aus (§0). */
    override fun antwort(): JSONObject = JSONObject().apply { schalter.forEach { (k, s) -> put(k, s.isChecked) } }
}

// ================================================================ Blitzer (nur wenn gewollt; Rechtshinweis)

class BlitzerSchritt(a: Assistent) : SchrittAnsicht("blitzer", a) {
    private val wahl = Wahl(a, nebeneinander = true) { a.geaendert() }
    override fun ansicht(): View = spalte().apply {
        dazu(titel(t.web("speedcam.rechtshinweis.title", "Blitzer-Anzeige: bitte zuerst lesen")), 0f)
        dazu(a.text(t.web("speedcam.rechtshinweis.text"), 17f))
        wahl.option("aus", t.res(R.string.einr_blitzer_aus), null)
        wahl.option("an", t.res(R.string.einr_blitzer_an), null)
        dazu(wahl.ansicht, 16f)
    }
    override fun weiterMoeglich(): Boolean = wahl.wert != null
    override fun antwort(): JSONObject = JSONObject()

    override fun weiter(fertig: (Boolean, String?) -> Unit) {
        if (!a.stand().vomKern) { fertig(false, t.res(R.string.einr_fehler_verbindung)); return }
        val an = wahl.wert == "an"
        a.imHintergrund({
            EinrichtungApi.einstellungSetzen(JSONObject().put("speedcam.enabled", an), if (an) listOf("speedcam.enabled") else emptyList())
        }) { r ->
            if (r == null || !r.ok || r.json.optBoolean("ok", true) == false) { fertig(false, t.res(R.string.einr_fehler_speichern)); return@imHintergrund }
            a.speichereAntwort(id, JSONObject(), fertig)
        }
    }
}

// ================================================================ Teil I: Extras (alle „Später“-fähig; Handy: HandySchritt)

class ExtraSchritt(id: String, a: Assistent, private val host: AssistentHost) : SchrittAnsicht(id, a) {
    private var erledigt = false
    override fun ansicht(): View = spalte().apply {
        val sid = this@ExtraSchritt.id
        val (titelId, textId) = when (sid) {
            "extra_telegram" -> R.string.einr_extra_telegram_titel to R.string.einr_extra_telegram_text
            "extra_planer" -> R.string.einr_extra_planer_titel to R.string.einr_extra_planer_text
            "extra_cockpit" -> R.string.einr_extra_cockpit_titel to R.string.einr_extra_cockpit_text
            // 0.1.14: Notzugang (Kern 7) – Standard aus; eingerichtet wird nur auf der System-Seite (Auth-Key nie im Assistenten)
            "extra_notzugang" -> R.string.einr_extra_notzugang_titel to R.string.einr_extra_notzugang_text
            else -> R.string.einr_extra_fernzugang_titel to R.string.einr_extra_fernzugang_text
        }
        // 0.1.24: Tailscale-Schritte sind „Für Fortgeschrittene“ – Laien können sie mit „Später“ übergehen
        if (sid in FORTGESCHRITTEN) dazu(a.text(t.res(R.string.einr_fortgeschritten), 14f, fett = true, leise = true), 0f)
        dazu(titel(t.res(titelId)), 0f)
        dazu(a.text(t.res(textId)))
        dazu(a.knopf(t.res(R.string.einr_jetzt_einrichten)) {
            when (sid) {
                "extra_telegram" -> host.seiteOeffnen("/telegram", t.res(titelId))
                "extra_planer" -> host.seiteOeffnen("/system#planerKarte", t.res(titelId))
                "extra_cockpit" -> host.seiteOeffnen("/system#kopplung", t.res(titelId))
                "extra_notzugang" -> host.seiteOeffnen("/system#notzugang", t.res(titelId))
                else -> host.fernzugang { ok -> erledigt = ok; a.geaendert() }
            }
        }, 18f)
    }
    override fun antwort(): JSONObject = JSONObject()

    companion object {
        /** Wie EinrichtungApiHandler.FORTGESCHRITTEN. */
        val FORTGESCHRITTEN = setOf("extra_fernzugang", "extra_notzugang")
    }
}

// ================================================================ Teil G: Fertig – Selbsttest (nur echte Prüfungen)

/**
 * Fail-closed screen for a server step this APK does not know yet. Falling through to
 * [FertigSchritt] would incorrectly mark setup as complete; instead the user gets an explicit
 * update hint and may close the assistant without setting the completion flag.
 */
class UnbekannterSchritt(private val unbekannteId: String, a: Assistent) : SchrittAnsicht(unbekannteId, a) {
    override val spaeterZeigen = false

    override fun ansicht(): View = spalte().apply {
        dazu(titel(t.res(R.string.einr_unbekannter_schritt_titel)), 0f)
        dazu(a.text(t.res(R.string.einr_unbekannter_schritt_text, unbekannteId), 18f), 18f)
    }

    override fun weiterText(): String = t.res(R.string.einr_unbekannter_schritt_schliessen)

    override fun weiter(fertig: (Boolean, String?) -> Unit) {
        a.beenden(false)
    }
}

class FertigSchritt(a: Assistent, private val host: AssistentHost) : SchrittAnsicht("fertig", a) {
    override val spaeterZeigen = false
    private lateinit var liste: LinearLayout

    override fun ansicht(): View = spalte().apply {
        dazu(titel(t.res(R.string.einr_fertig_titel)), 0f)
        liste = spalte()
        dazu(liste)
        liste.dazu(a.text(t.res(R.string.einr_fertig_pruefe), 17f, leise = true))
        // 0.1.43.51: Hinweis auf BYDs eigene Fahr-PIN (nur Text; ob das Auto sie hat, weiß Panoptes nicht)
        dazu(a.text(t.web("einr.fahrpin.titel"), 19f, fett = true), 28f)
        dazu(a.text(t.web("einr.fahrpin.text"), 16f), 4f)
        dazu(a.text(t.web("einr.fahrpin.grenze"), 16f, leise = true), 6f)
    }

    override fun betreten() {
        if (!a.stand().vomKern) { liste.removeAllViews(); liste.dazu(a.text(t.res(R.string.einr_ungeprueft), 17f, leise = true)); return }
        a.imHintergrund({ EinrichtungApi.selbsttest() }) { r -> zeichne(r?.json?.optJSONObject("selbsttest") ?: r?.json) }
    }

    private fun zeichne(j: JSONObject?) {
        liste.removeAllViews()
        val punkte = j?.optJSONArray("punkte")
        if (punkte == null || punkte.length() == 0) { liste.dazu(a.text(t.res(R.string.einr_ungeprueft), 17f, leise = true)); return }
        for (i in 0 until punkte.length()) {
            val p = punkte.optJSONObject(i) ?: continue
            val status = p.optString("status")
            val zeichen = when (status) { "ok" -> "✓"; "fehlt" -> "✗"; "entfaellt" -> "–"; "freiwillig" -> "○"; else -> "?" }
            val wort = when (status) {
                "ok" -> t.res(R.string.einr_st_ok)
                "fehlt" -> t.res(R.string.einr_st_fehlt)
                // 0.1.44 (V1 E2): bewusst nicht gefragt (Wächter, Kameras) → ruhig, kein Fehler
                "freiwillig" -> t.res(R.string.einr_st_freiwillig)
                // „entfällt“ nie ohne Grund (Koordination 22.10.: Laien verwirrt das)
                "entfaellt" -> t.res(R.string.einr_st_entfaellt) + " – " + when (p.optString("id")) {
                    "autostart", "kameras" -> t.res(R.string.einr_entfaellt_nicht_noetig)
                    "projektion" -> t.res(R.string.einr_entfaellt_nicht_genutzt)
                    else -> t.res(R.string.einr_entfaellt_nicht_eingerichtet)
                }
                else -> t.res(R.string.einr_st_ungeprueft)
            }
            val name = selbsttestName(p)
            val zeile = LinearLayout(a.activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
            zeile.addView(a.text("$zeichen $name – $wort", 18f).apply { if (status == "fehlt") setTextColor(a.farbeWarnung) },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            val ziel = p.optString("ziel", "")
            // „Beheben“ nur mit Ziel-Schritt; Punkte mit „einstellungen“ (z. B. projektion) nennen die Einstellung im Text.
            // 0.1.44 (E1): der Knopf richtet sich nach dem PUNKT (früher fälschlich nach der ID dieses Bildschirms = „fertig“).
            if ((status == "fehlt" || status == "freiwillig") && ziel.isNotEmpty()) {
                zeile.addView(a.knopf(knopfText(p.optString("id"), status)) { a.zeige(ziel) })
            }
            liste.dazu(zeile, 8f)
        }
        nochEinrichten()
    }

    /** Knopftext je Selbsttest-Punkt: Kameras zuordnen, sonst Beheben (Fehler) bzw. Einrichten (freiwillig). */
    private fun knopfText(punkt: String, status: String): String = when {
        punkt == "kameras" -> t.res(R.string.einr_kameras_knopf)
        status == "freiwillig" -> t.res(R.string.einr_noch_knopf)
        else -> t.res(R.string.einr_beheben)
    }

    /**
     * 0.1.32: ruhige Liste, alles freiwillig; ein Tipp öffnet genau diesen Schritt, danach geht es hierher zurück.
     * 0.1.44 (V1 E3 „Einfach ab Werk“): oben höchstens drei große Empfehlungskarten (Wächter, Handy, Launcher), alles
     * Weitere eingeklappt hinter „Weitere Schritte (n)“. Nichts entfällt.
     */
    private fun nochEinrichten() {
        val stand = a.stand()
        val empfohlen = stand.empfehlungen()
        val weitere = stand.weitere()
        if (empfohlen.isEmpty() && weitere.isEmpty()) return
        if (empfohlen.isNotEmpty()) {
            liste.dazu(a.text(t.res(R.string.einr_empf_titel), 21f, fett = true), 24f)
            liste.dazu(a.text(t.res(R.string.einr_noch_text), 16f, leise = true), 2f)
            empfohlen.forEach { empfehlung(it) }
        }
        if (weitere.isEmpty()) return
        val box = spalte().apply { visibility = View.GONE }
        val (einfach, fortgeschritten) = weitere.partition { it !in ExtraSchritt.FORTGESCHRITTEN }
        einfach.forEach { eintrag(box, it) }
        if (fortgeschritten.isNotEmpty()) {
            box.dazu(a.text(t.res(R.string.einr_fortgeschritten), 16f, leise = true), 16f)
            fortgeschritten.forEach { eintrag(box, it) }
        }
        lateinit var auf: com.google.android.material.button.MaterialButton
        auf = a.knopf(t.res(R.string.einr_weitere_zeigen, weitere.size)) {
            val zu = box.visibility == View.VISIBLE
            box.visibility = if (zu) View.GONE else View.VISIBLE
            auf.text = if (zu) t.res(R.string.einr_weitere_zeigen, weitere.size) else t.res(R.string.einr_weitere_verbergen)
        }
        liste.dazu(auf, 16f)
        liste.dazu(box, 4f)
    }

    /** 0.1.44 (E3): eine große Karte – Titel, ein Satz, „Einrichten“ und „Nicht nötig“. */
    private fun empfehlung(id: String) {
        val karte = spalte().apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                // U-5: Karte wie im Web (Fläche, Linie, Radius 20)
                cornerRadius = a.px(EinrichtungStil.RADIUS_KARTE_DP).toFloat(); setColor(a.farbeFlaeche); setStroke(a.px(1.5f), a.farbeLinie)
            }
            setPadding(a.px(20f), a.px(14f), a.px(20f), a.px(14f))
        }
        karte.dazu(a.text(t.web("einr.schritt.$id", id), 20f, fett = true), 0f)
        val satz = when (id) {
            "waechter" -> R.string.einr_empf_waechter
            "extra_handy" -> R.string.einr_empf_handy
            else -> R.string.einr_empf_launcher
        }
        karte.dazu(a.text(t.res(satz), 16f, leise = true), 4f)
        val knoepfe = LinearLayout(a.activity).apply { orientation = LinearLayout.HORIZONTAL }
        knoepfe.addView(a.knopf(t.res(R.string.einr_noch_knopf), primaer = true) { a.zeige(id) })
        knoepfe.addView(erledigtKnopf(id), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT).apply { leftMargin = a.px(12f) })
        karte.dazu(knoepfe, 10f)
        liste.dazu(karte, 12f)
    }

    private fun erledigtKnopf(id: String) = a.knopf(t.res(R.string.einr_noch_erledigt)) {
        a.imHintergrund({ EinrichtungApi.erledigt(id) }) { r ->
            if (r != null && r.ok) a.laden { a.zeige("fertig") } else a.zeigeMeldung(t.res(R.string.einr_fehler_speichern))
        }
    }

    private fun eintrag(ziel: LinearLayout, id: String) {
        val zeile = LinearLayout(a.activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
        zeile.addView(a.text(t.web("einr.schritt.$id", id), 18f), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        // 0.1.38.8: „Erledigt / nicht nötig“ blendet den Punkt dauerhaft aus (für Nicht-prüfbares am Display)
        val erl = erledigtKnopf(id)
        zeile.addView(erl, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { rightMargin = a.px(8f) })
        zeile.addView(a.knopf(t.res(R.string.einr_noch_knopf)) { a.zeige(id) })
        ziel.dazu(zeile, 6f)
    }

    /** Name je Punkt-ID (Kern G), mit Wert (Kameras n, Speicher GB, Wächter-Modus). Unbekannte IDs: Text des Kerns bzw. die ID. */
    private fun selbsttestName(p: JSONObject): String {
        val id = p.optString("id")
        val w = if (p.has("wert") && !p.isNull("wert")) p.opt("wert") else null
        return when (id) {
            "autostart" -> t.res(R.string.einr_st_autostart)
            "dienste" -> t.res(R.string.einr_st_dienste)
            "kameras" -> if (w is Number) t.res(R.string.einr_st_kameras_n, w.toInt()) else t.res(R.string.einr_st_kameras)
            "speicher" -> if (w is Number) t.res(R.string.einr_st_speicher_gb,
                java.text.NumberFormat.getNumberInstance(a.activity.resources.configuration.locales[0]).apply { maximumFractionDigits = 1 }.format(w.toDouble()))
                else t.res(R.string.einr_st_speicher)
            "internet" -> t.res(R.string.einr_st_internet)
            "planer" -> t.res(R.string.einr_st_planer)
            "fernzugang" -> t.res(R.string.einr_st_fernzugang)
            "waechter" -> t.res(R.string.einr_st_waechter) + (if (w != null) ": " + t.web("guardLegal.trigger." + mapOf("shock" to "a", "ai_everywhere" to "b", "ai_private" to "c", "aus" to "aus")[w.toString()] + ".label", w.toString()) else "")
            "projektion" -> t.res(R.string.einr_st_projektion)
            else -> p.optString("text", "").ifEmpty { id }
        }
    }

    override fun weiterText(): String = t.res(R.string.einr_fertig_knopf)

    // 0.1.39 A1 (Koordination 10.11.): kein Angebot „Kurze Führung durch Panoptes?“ mehr – die Führung zeigte das alte
    // native Dashboard (gelöscht), eine Web-Führung gibt es nicht. Abschluss melden, dann fertig.
    override fun weiter(fertig: (Boolean, String?) -> Unit) {
        a.speichereAntwort(id, JSONObject().put("ok", true)) { ok, text ->
            if (!ok) { fertig(false, text); return@speichereAntwort }
            a.beenden(true)
        }
    }
}
