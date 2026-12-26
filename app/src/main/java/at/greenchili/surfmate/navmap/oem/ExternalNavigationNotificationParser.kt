package at.greenchili.surfmate.navmap.oem

import java.util.Locale
import kotlin.math.roundToInt

/** Pure, conservative parser for allow-listed Google Maps/Waze turn notifications. */
object ExternalNavigationNotificationParser {
    const val MAPS = "com.google.android.apps.maps"
    const val WAZE = "com.waze"
    private val packages = setOf(MAPS, WAZE)

    data class Frame(val maneuverType: Int, val distanceMeters: Int, val roundaboutExit: Int = 0)

    /**
     * 0.1.43.30 (Navi im Tacho): dazu Strassenname und Tempolimit, nur wenn die Benachrichtigung sie wirklich enthaelt
     * (sonst null, nie geraten). [quelle] ist "maps" oder "waze".
     */
    data class Details(val frame: Frame, val strasse: String?, val limitKmh: Int?, val quelle: String)

    @JvmStatic
    fun parse(packageName: String?, parts: List<String?>): Frame? = details(packageName, parts)?.frame

    @JvmStatic
    fun details(packageName: String?, parts: List<String?>): Details? {
        if (packageName !in packages) return null
        val text = parts.filterNotNull().joinToString(" ").trim()
        if (text.isEmpty() || text.length > 2_000) return null
        val normalized = text.lowercase(Locale.ROOT).replace('’', '\'')
        val distance = distanceMeters(normalized) ?: return null
        val exit = roundaboutExit(normalized)
        val type = maneuver(normalized) ?: return null
        val frame = Frame(type, distance, if (type == 26) exit else 0)
        return Details(frame, strasse(parts), limitKmh(normalized), if (packageName == WAZE) "waze" else "maps")
    }

    /** Valhalla-Zaehlung wie ueberall, siehe [at.greenchili.surfmate.navmap.nav.ManoeverPfeil]; Wenden im Rechtsverkehr = links herum. */
    private fun maneuver(normalized: String): Int? = when {
        containsAny(normalized, "u-turn", "uturn", "wenden", "demi-tour", "inversione", "omkeren", "cambio de sentido", "inversão de marcha", "u dönüşü", "zawróć", "fordulj vissza", "megfordulás") -> 13
        containsAny(normalized, "roundabout", "kreisverkehr", "rond-point", "rotatoria", "rotonda", "rotonde", "rotunda", "dönel kavşak", "döner kavşak", "na rondzie", "körforgalom", "körforgalm") -> 26
        containsAny(normalized, "sharp right", "scharf rechts", "forte à droite", "net rechts", "destra stretta", "cerrado a la derecha", "cerrada a la derecha", "acentuada à direita", "keskin sağa", "ostro w prawo", "élesen jobbra") -> 11
        containsAny(normalized, "sharp left", "scharf links", "forte à gauche", "scherp links", "sinistra stretta", "cerrado a la izquierda", "cerrada a la izquierda", "acentuada à esquerda", "keskin sola", "ostro w lewo", "élesen balra") -> 14
        containsAny(normalized, "slight right", "leicht rechts", "légèrement à droite", "flauw rechts", "leggermente a destra", "ligeramente a la derecha", "ligeiramente à direita", "hafif sağa", "hafifçe sağa", "lekko w prawo", "enyhén jobbra", "↗") -> 9
        containsAny(normalized, "slight left", "leicht links", "légèrement à gauche", "flauw links", "leggermente a sinistra", "ligeramente a la izquierda", "ligeiramente à esquerda", "hafif sola", "hafifçe sola", "lekko w lewo", "enyhén balra", "↖") -> 16
        containsAny(normalized, "right", "rechts", "droite", "destra", "rechtsaf", "derecha", "direita", "sağa dön", "sağa sap", "sağdan", "w prawo", "jobbra", "→", "↘") -> 10
        containsAny(normalized, "left", "links", "gauche", "sinistra", "linksaf", "izquierda", "esquerda", "sola dön", "sola sap", "soldan", "w lewo", "balra", "←", "↙") -> 15
        containsAny(normalized, "continue", "straight", "geradeaus", "continuer", "tout droit", "prosegui", "dritto", "rechtdoor", "todo recto", "en frente", "continúa", "em frente", "düz git", "devam et", "jedź prosto", "kontynuuj", "egyenesen", "haladj tovább", "↑") -> 22
        else -> null
    }

    private fun containsAny(text: String, vararg needles: String): Boolean =
        needles.any { text.contains(it) }

    private val DISTANZ = Regex("\\b([0-9]{1,4}(?:[.,][0-9]{1,2})?)\\s*(km|mi|ft|yd|m)\\b")

    private fun distanceMeters(text: String): Int? {
        // Word boundaries also accept compact notification forms such as "500m,"
        // without accidentally treating digits embedded in another token as distance.
        val match = DISTANZ.find(text) ?: return null
        val value = match.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
        val meters = when (match.groupValues[2]) {
            "km" -> value * 1_000.0
            "mi" -> value * 1_609.344
            "ft" -> value * 0.3048
            "yd" -> value * 0.9144
            else -> value
        }
        return meters.roundToInt().takeIf { it in 0..2_000_000 }
    }

    private fun roundaboutExit(text: String): Int {
        val match = Regex("(?:exit|ausfahrt|sortie|uscita|afslag|salida|saída|zjazd)\\s*(?:no\\.?\\s*)?([1-9]|10)|(?:([1-9]|10)(?:\\.ª|\\.|st|nd|rd|th|e|er|ème|ª|a)?\\s*(?:exit|ausfahrt|sortie|uscita|afslag|salida|saída|çıkış|zjazd|kijárat))")
            .find(text) ?: return 0
        return (match.groupValues[1].ifEmpty { match.groupValues[2] }).toIntOrNull() ?: 0
    }

    // ------------------------------------------------------------ 0.1.43.30 Strassenname und Tempolimit

    /** Hoechstens so viele Zeichen Strassenname; mehr wird gekuerzt (Tacho hat eine Zeile). */
    const val STRASSE_MAX = 48

    /** Nach diesen Woertern folgt in Abbiege-Saetzen der Strassenname (de, en, fr, it, nl). */
    private val VOR_STRASSE = Regex(
        "(?i)(?:^|[\\s,(])(?:onto|on|auf|in die|in den|in das|sur|su|in|naar)\\s+(?!\\d)(\\p{L}[^,;·•|\\n()]{1,80})")
    /** Hier endet der Name (Richtungs-/Zielangaben, Zeiten). */
    private val NAME_ENDE = Regex(
        "(?i)\\s+(?:toward|towards|richtung|vers|verso|direzione|richting|then|dann|puis|poi|daarna)\\b.*$")
    private val UHRZEIT = Regex("\\b\\d{1,2}:\\d{2}\\b")
    private val MINUTEN = Regex("(?i)\\b\\d+\\s*(?:min|h|std)\\b")
    private val ABBIEGE_WORT = Regex(
        "(?i)\\b(?:turn|keep|take|exit|continue|head|rechts|links|abbiegen|halten|ausfahrt|weiter|tournez|prenez|restez|" +
            "svolta|svoltare|mantieni|prendi|sla|houd|neem|gira|girar|toma|sigue|continúa|salida|vira|virar|vire|sai|saída|derecha|izquierda|direita|esquerda|right|left|droite|gauche|destra|sinistra|rechtsaf|linksaf|" +
            "roundabout|kreisverkehr|rond-point|rotatoria|rotonde|rotonda|rotunda|u-turn|wenden|arrive|ankunft|ziel|destination)\\b")

    /** Tuerkisch, polnisch, ungarisch: als Teiltext, weil \b bei Buchstaben wie „ç“ und „ć“ nicht ueberall greift. */
    private val ABBIEGE_TEIL = listOf("sağa dön", "sola dön", "sağa sap", "sola sap", "kavşak", "çıkış", "devam et", "dönüşü",
        "skręć", "w prawo", "w lewo", "zjazd", "na rondzie", "zawróć", "kontynuuj", "jedź prosto",
        "fordulj", "jobbra", "balra", "kijárat", "körforgalom", "haladj")

    /**
     * Strassenname aus der Benachrichtigung. Erst aus einem Abbiege-Satz („rechts abbiegen auf Hauptstrasse“), sonst aus
     * einem Teil, der selbst nur ein Name ist (kein Abbiegewort, keine Entfernung, keine Zeit). Unklar = null.
     */
    @JvmStatic
    fun strasse(parts: List<String?>): String? {
        val teile = parts.mapNotNull { it?.replace('\n', ' ')?.trim()?.takeIf { s -> s.isNotEmpty() && s.length <= 300 } }
        for (t in teile) {
            val m = VOR_STRASSE.find(t) ?: continue
            val name = bereinigen(m.groupValues[1]) ?: continue
            if (DISTANZ.containsMatchIn(name.lowercase(Locale.ROOT))) continue
            return name
        }
        for (t in teile) {
            if (DISTANZ.containsMatchIn(t.lowercase(Locale.ROOT)) || UHRZEIT.containsMatchIn(t) || MINUTEN.containsMatchIn(t)) continue
            if (ABBIEGE_WORT.containsMatchIn(t) || ABBIEGE_TEIL.any { t.lowercase(Locale.ROOT).contains(it) }) continue
            return bereinigen(t) ?: continue
        }
        return null
    }

    private fun bereinigen(roh: String): String? {
        var s = roh.replace(NAME_ENDE, "").replace(Regex("[\\p{Cntrl}]"), " ").replace(Regex("\\s+"), " ").trim()
            .trimEnd('.', ',', ';', ':', '-', '·')
        if (s.length < 2 || !s.any { it.isLetter() }) return null
        if (s.length > STRASSE_MAX) s = s.substring(0, STRASSE_MAX - 1).trimEnd() + "…"
        return s
    }

    private val LIMIT = Regex(
        "(?:speed limit|tempolimit|höchstgeschwindigkeit|geschwindigkeitsbegrenzung|limitation de vitesse|" +
            "vitesse limitée|limite di velocità|snelheidslimiet|maximumsnelheid)\\D{0,6}([0-9]{2,3})")

    /** Tempolimit nur bei ausdruecklicher Angabe (Schluesselwort + Zahl, 5..130, Vielfaches von 5); sonst null. */
    @JvmStatic
    fun limitKmh(normalized: String): Int? {
        val m = LIMIT.find(normalized.lowercase(Locale.ROOT)) ?: return null
        val v = m.groupValues[1].toIntOrNull() ?: return null
        return v.takeIf { it in 5..130 && it % 5 == 0 }
    }
}
