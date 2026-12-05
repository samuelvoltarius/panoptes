package at.greenchili.surfmate.tacho

import at.greenchili.surfmate.navmap.oem.ExternalNavigationNotificationParser
import org.json.JSONObject

/**
 * 0.1.43.30 (Navi im Tacho): Abbiegehinweis aus Google Maps oder Waze fuer die Panoptes-Tacho-Ansicht (Fahrerdisplay-Projektion
 * UND Mittelbildschirm, also auch beim Single-OS-Surf). Quelle ist der vorhandene Benachrichtigungs-Leser
 * ([at.greenchili.surfmate.navmap.oem.ExternalNavigationNotificationService]); er laeuft im App-Prozess, genau wie die
 * Tacho-Ansicht (Activity). Darum bleibt alles hier: Strassenname und Pfeil gehen nie an den Kern und nie aus dem Geraet,
 * nur das Tempolimit (eine Zahl) geht fuer die Warnhervorhebung an den eigenen Kern.
 *
 * Regeln:
 * - Nur mit Schalter [TachoOptionen.NAVI_FREMD] (ab Werk aus) UND dem Android-Benachrichtigungszugriff, den nur der Fahrer in
 *   den Android-Einstellungen erteilen kann. Der Kombi-Weg (OEM-Pfeile) ist davon unberuehrt und bleibt gesperrt wie bisher.
 * - Panoptes-eigene Navigation hat Vorrang ([TachoAnsichtManoever]).
 * - Weg, sobald die Benachrichtigung weg ist, und spaetestens nach [STALE_MS] ohne neue Meldung (nie ein alter Pfeil).
 */
object TachoFremdNavi {
    /** Maps/Waze erneuern die Meldung beim Naeherkommen; nach so langer Stille gilt der Hinweis als veraltet. */
    const val STALE_MS = 90_000L

    data class Stand(
        /** Manoevertyp im Schema des Tacho-Renderers (Valhalla, wie [TachoAnsichtManoever]). */
        val typ: Int,
        val distanzM: Int,
        val ausfahrt: Int,
        val strasse: String?,
        val limitKmh: Int?,
        val quelle: String,
        val zeitMs: Long
    )

    @Volatile private var stand: Stand? = null

    /**
     * Typ des Parsers (Schema der OEM-Pfeile) → Valhalla-Typ des Tacho-Renderers (`manoeverArt` in tacho-designs.js).
     * Wenden: Rechtsverkehr, also links herum. Unbekannt = geradeaus (nie eine Richtung erfinden).
     */
    @JvmStatic
    fun tachoTyp(parserTyp: Int): Int = when (parserTyp) {
        14 -> 13   // Wenden (links herum)
        26 -> 26   // Kreisverkehr
        12 -> 11   // scharf rechts
        16 -> 14   // scharf links
        9 -> 9     // leicht rechts
        10 -> 16   // leicht links
        11 -> 10   // rechts
        15 -> 15   // links
        else -> 22 // geradeaus
    }

    @JvmStatic
    fun setze(d: ExternalNavigationNotificationParser.Details, jetztMs: Long = System.currentTimeMillis()) {
        val f = d.frame
        stand = Stand(
            tachoTyp(f.maneuverType), f.distanceMeters.coerceIn(0, 2_000_000),
            if (f.maneuverType == 26) f.roundaboutExit.coerceIn(0, 10) else 0,
            d.strasse, d.limitKmh, if (d.quelle == "waze") "waze" else "maps", jetztMs
        )
    }

    @JvmStatic
    fun loesche() { stand = null }

    @JvmStatic
    @JvmOverloads
    fun aktuell(jetztMs: Long = System.currentTimeMillis()): Stand? {
        val s = stand ?: return null
        return if (jetztMs - s.zeitMs in 0..STALE_MS) s else null
    }

    /** Teil `navi` fuer den Renderer; null ohne frischen Hinweis. Gleiche Felder wie [TachoAnsichtManoever.json] plus Quelle. */
    @JvmStatic
    fun json(s: Stand?): JSONObject? {
        if (s == null) return null
        val o = JSONObject().put("typ", s.typ).put("distanzM", s.distanzM).put("quelle", s.quelle)
        if (s.ausfahrt > 0) o.put("ausfahrt", s.ausfahrt)
        if (!s.strasse.isNullOrEmpty()) o.put("strasse", s.strasse)
        return o
    }

    /**
     * Was die Seite als `navi` bekommt: Panoptes-Navigation vor Maps/Waze; Maps/Waze nur, wenn der Kern den Schalter als an
     * meldet ([erlaubt]).
     */
    @JvmStatic
    fun fuerSeite(eigen: JSONObject?, erlaubt: Boolean, jetztMs: Long = System.currentTimeMillis()): JSONObject? {
        if (eigen != null) return eigen
        if (!erlaubt) return null
        return json(aktuell(jetztMs))
    }

    /** Tempolimit aus Maps/Waze fuer den Kern (nur belegt, nur ohne eigene Panoptes-Route), sonst null. */
    @JvmStatic
    fun limitFuerKern(eigeneRoute: Boolean, erlaubt: Boolean, jetztMs: Long = System.currentTimeMillis()): Int? {
        if (eigeneRoute || !erlaubt) return null
        return aktuell(jetztMs)?.limitKmh
    }

    /** Schalter aus der Konfiguration (App-Prozess). Fehler = aus. */
    @JvmStatic
    fun eingeschaltet(): Boolean = try {
        TachoOptionen.jetzt().naviFremd
    } catch (_: Throwable) { false }
}
