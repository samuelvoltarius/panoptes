package at.greenchili.panoptes.launcher

import android.content.Context
import org.json.JSONObject
import java.util.Locale

/**
 * 0.1.43.30 Vorlage „Bühne“ (05.12.: 3D-Auto auf einer beleuchteten Drehbühne, Szenen, runde Schnellknöpfe,
 * unten Reichweite und Reifendruck). Clean-Room: nur die Idee aus Screenshots, Aufteilung, Formen, Farben und Code sind
 * eigene Arbeit; keine fremde APK geöffnet, keine fremden Bilder. Reine Regeln hier, im Unit-Test belegt; die Ansicht
 * baut [BuehnenKachel], das 3D zeichnet die Panoptes-Seite `launcher-fahrzeug.html?buehne=1` (derselbe Renderer und
 * Modellkatalog wie überall, keine three.js-Kopie in der Launcher-APK).
 *
 * Sicherheit: Die Schnellknöpfe lösen selbst NIE einen Fahrzeugbefehl aus. Fenster/Schiebedach gehen über die schon
 * vorhandene Rückfrage mit Stand-Sperre ([FahrzeugKacheln.fensterTipp]/[FahrzeugKacheln.alleTipp], Kern-Weg `fenster`),
 * Schloss und Kofferraum nur über eine Rückfrage nach Panoptes (der Launcher hat dafür keinen Weg), Klima über das
 * vorhandene Klima-Feld, Ton zeigt nur den Android-Lautstärkeregler, Tacho öffnet die Tacho-Wahl in Panoptes.
 */
object Buehne {
    const val VORLAGE = "buehne"
    const val PREFS = "launcher"
    const val KEY_KNOEPFE = "buehne_knoepfe"
    const val KEY_DREHEN = "buehne_drehen"
    const val KEY_EINHEIT = "buehne_einheit"

    // ---------- Szenen (vorhandene eigene Blender-Renderings, SzenenBilder 15–20) ----------

    /** Studio, Garage, Nachtstadt, Berge, Strand/Küste, Ladepark – in dieser Reihenfolge angeboten. */
    val SZENEN = listOf("motiv-15", "motiv-19", "motiv-16", "motiv-17", "motiv-18", "motiv-20")
    /** Ab Werk: dunkles Studio mit Lichtring. */
    const val STANDARD_SZENE = "motiv-15"
    fun istSzene(w: String?) = w in SZENEN

    // ---------- Schnellknöpfe ----------

    const val SCHLOSS = "schloss"
    const val FENSTER = "fenster"
    const val DACH = "dach"
    const val KOFFERRAUM = "kofferraum"
    const val KLIMA = "klima"
    const val TON = "ton"
    const val TACHO = "tacho"
    val KNOEPFE = listOf(SCHLOSS, FENSTER, DACH, KOFFERRAUM, KLIMA, TON, TACHO)
    /** Ab Werk alle in dieser Reihenfolge. */
    val STANDARD_KNOEPFE = KNOEPFE

    /** Gespeicherte Reihe lesen: nur bekannte Knöpfe, ohne Dubletten; leer/kaputt = Standard. Leer gespeichert gibt es nicht. */
    fun knoepfeLesen(text: String?): List<String> {
        val l = text.orEmpty().split(',').map { it.trim() }.filter { it in KNOEPFE }.distinct()
        return l.ifEmpty { STANDARD_KNOEPFE }
    }

    fun knoepfeSchreiben(l: List<String>): String = l.filter { it in KNOEPFE }.distinct().joinToString(",")

    /** Knopf um eine Stelle nach links (-1) oder rechts (+1); am Rand unverändert. */
    fun verschieben(l: List<String>, knopf: String, richtung: Int): List<String> {
        val i = l.indexOf(knopf)
        val j = i + richtung
        if (i < 0 || j < 0 || j >= l.size || richtung !in listOf(-1, 1)) return l
        return l.toMutableList().apply { this[i] = this[j]; this[j] = knopf }
    }

    /** Knopf ein- oder ausblenden. Der letzte sichtbare Knopf bleibt (die Reihe ist nie leer). Neu Eingeblendete kommen ans Ende. */
    fun umschalten(l: List<String>, knopf: String): List<String> = when {
        knopf !in KNOEPFE -> l
        knopf in l -> if (l.size <= 1) l else l - knopf
        else -> l + knopf
    }

    /** Hervorheben, wenn der Knopf auf etwas „Offenes“ oder Laufendes zeigt; null = unbekannt (neutral). Nur gelesen. */
    fun knopfAn(knopf: String, s: LauncherSummary?): Boolean? = when (knopf) {
        SCHLOSS -> s?.locked?.not()   // offen = hervorheben
        FENSTER -> s?.koerper?.let { k -> FahrzeugStart.SEITENFENSTER.mapNotNull { k.fenster[it] }.takeIf { it.isNotEmpty() }?.any { FahrzeugStart.offen(it) } }
        DACH -> s?.koerper?.takeIf { it.dach }?.fenster?.get(FahrzeugStart.DACH)?.let { FahrzeugStart.offen(it) }
        KOFFERRAUM -> s?.koerper?.tueren?.get("trunk")
        KLIMA -> s?.klima?.an
        else -> null
    }

    /** Schiebedach-Knopf nur, wenn das Auto ein Dach meldet (sonst ist er ausgegraut mit Hinweis). */
    fun dachDa(s: LauncherSummary?): Boolean {
        val k = s?.koerper ?: return false
        return k.dach && k.fenster[FahrzeugStart.DACH] != null
    }

    /** Fenster/Dach: dieselbe Stand-Sperre wie die Fenster-Pillen (der Kern prüft noch einmal). null = frei. */
    fun sperre(knopf: String, s: LauncherSummary?): FahrzeugStart.FensterSperre? =
        if (knopf == FENSTER || knopf == DACH) FahrzeugStart.fensterSperre(s?.gear, s?.acc, s?.speedKmh) else null

    // ---------- Reifendruck ----------

    const val BAR = "bar"
    const val PSI = "psi"
    val EINHEITEN = listOf(BAR, PSI)
    const val PSI_JE_BAR = 14.5037738

    /** „2,4“ bar (eine Stelle) oder „35“ psi (ganz); unplausibel/fehlend = „—“. */
    fun druck(bar: Double?, einheit: String, l: Locale = Locale.getDefault()): String {
        val b = bar?.takeIf { it > 0 && it < 10 } ?: return ZusatzKacheln.STRICH
        return if (einheit == PSI) Math.round(b * PSI_JE_BAR).toString() else String.format(l, "%.1f", b)
    }

    // ---------- Reichweite ----------

    fun reichweite(km: Double?): String = km?.takeIf { it >= 0 && it < 2000 }?.let { Math.round(it).toString() } ?: ZusatzKacheln.STRICH

    // ---------- Leistung: 3D nur, wenn genug Speicher; Bildrate begrenzt ----------

    /** Höchste Bildrate der Leerlauf-Drehung (die Seite zeichnet sonst nur bei Änderungen). */
    const val FPS = 20
    /** Mindestens so viel freier Arbeitsspeicher (MB), sonst Fahrzeugbild statt 3D. */
    const val MIN_FREI_MB = 350L
    /** Kleinste Speicherklasse der App (MB), unter der 3D gar nicht versucht wird. */
    const val MIN_KLASSE_MB = 128

    fun dreiDErlaubt(lowRamGeraet: Boolean, speicherKnapp: Boolean, klasseMb: Int, freiMb: Long): Boolean =
        !lowRamGeraet && !speicherKnapp && klasseMb >= MIN_KLASSE_MB && freiMb >= MIN_FREI_MB

    /** Adresse der Bühnen-Seite: nur Modell, Lackfarbe, Akzent, Drehen, Bildrate (keine weiteren Daten in der Adresse). */
    fun url(modell: String, farbe: String?, akzent: Int, drehen: Boolean): String {
        val f = farbe?.takeIf { Regex("^#[0-9A-Fa-f]{6}$").matches(it) } ?: "#E8E8EC"
        val a = String.format(Locale.ROOT, "#%06X", akzent and 0xFFFFFF)
        return PanoptesClient.BUEHNEN_SEITE + "&modell=" + enc(modell) + "&farbe=" + enc(f) + "&akzent=" + enc(a) +
            "&drehen=" + (if (drehen) "1" else "0") + "&fps=" + FPS
    }

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")

    /**
     * Live-Zustand für das Modell, nur belegte Werte (fehlt einer, fehlt der Schlüssel): Türen/Klappen offen, Fenster
     * offen (ab [FahrzeugStart.OFFEN_AB] %), Laden, Schloss. Geht per evaluateJavascript an die Seite, nie in die Adresse.
     */
    fun zustand(s: LauncherSummary?): String {
        val o = JSONObject()
        s?.koerper?.let { k ->
            val t = JSONObject()
            for ((n, offen) in k.tueren) if (n in TUEREN) t.put(n, offen)
            if (t.length() > 0) o.put("tueren", t)
            val f = JSONObject()
            for ((n, pct) in k.fenster) if (n in FENSTER_NAMEN && (n != FahrzeugStart.DACH || k.dach)) f.put(n, FahrzeugStart.offen(pct))
            if (f.length() > 0) o.put("fenster", f)
        }
        s?.charging?.let { o.put("laedt", it.active) }
        s?.locked?.let { o.put("zu", it) }
        return o.toString()
    }

    val TUEREN = listOf("lf", "rf", "lr", "rr", "trunk", "hood")
    val FENSTER_NAMEN = FahrzeugStart.SEITENFENSTER + FahrzeugStart.DACH

    // ---------- Einstellungen (nur auf dem Gerät) ----------

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun knoepfe(ctx: Context): List<String> = knoepfeLesen(prefs(ctx).getString(KEY_KNOEPFE, null))
    fun knoepfeSpeichern(ctx: Context, l: List<String>) = prefs(ctx).edit().putString(KEY_KNOEPFE, knoepfeSchreiben(l)).apply()
    /** Leerlauf-Drehung ab Werk an (abschaltbar). */
    fun drehen(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_DREHEN, true)
    fun drehenSpeichern(ctx: Context, an: Boolean) = prefs(ctx).edit().putBoolean(KEY_DREHEN, an).apply()
    fun einheit(ctx: Context): String = prefs(ctx).getString(KEY_EINHEIT, null)?.takeIf { it in EINHEITEN } ?: standardEinheit(Locale.getDefault())
    fun einheitSpeichern(ctx: Context, e: String) { if (e in EINHEITEN) prefs(ctx).edit().putString(KEY_EINHEIT, e).apply() }

    /** Ab Werk bar; psi nur für Länder, die psi gewohnt sind (USA, Liberia, Myanmar, UK). */
    fun standardEinheit(l: Locale): String = if (l.country in listOf("US", "LR", "MM", "GB")) PSI else BAR
}
