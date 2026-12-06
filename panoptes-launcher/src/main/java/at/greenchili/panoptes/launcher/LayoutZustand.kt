package at.greenchili.panoptes.launcher

/**
 * 0.1.44 (P1 Lücken-Paket): eigene Startseite je Zustand – Parken, Fahren, Laden – mit automatischem Umschalten.
 * Clean-Room: nur die Idee (je Zustand ein Layout), Regeln und Namen sind eigene Arbeit.
 *
 * - „Parken“ ist das bisherige Layout (lokal unter [MainActivity.KEY_LAYOUT], mit dem Kern abgeglichen).
 * - „Fahren“ und „Laden“ sind eigene Layouts nur auf dem Gerät (`layout_fahren`, `layout_laden`). Fehlt eins, gilt
 *   Parken – ab Werk ändert sich also nichts.
 * - Umgeschaltet wird erst, wenn ein neuer Zustand [HALTEN_MS] lang stabil ist (kein Flackern an der Ampel, beim
 *   Rangieren oder bei kurzen Ladepausen). Nie während Bearbeiten oder eines offenen Fensters.
 * - Unbekannte Werte (kein Kern, Gang R beim Rangieren) ändern nichts.
 *
 * Reine Regeln, im Unit-Test belegt.
 */
object LayoutZustand {
    const val PARKEN = "parken"
    const val FAHREN = "fahren"
    const val LADEN = "laden"
    val ALLE = listOf(PARKEN, FAHREN, LADEN)

    /** Schalter „automatisch umschalten“ (ab Werk an; wirkt nur, wenn es ein eigenes Fahren-/Laden-Layout gibt). */
    const val KEY_AUTO = "zustand_auto"
    const val HALTEN_MS = 4_000L
    /** Ab dieser Geschwindigkeit gilt „Fahren“ auch ohne Gangwert. */
    const val FAHRT_AB_KMH = 3.0

    /** Speicherschlüssel des Layouts eines Zustands. */
    fun schluessel(z: String, parkenSchluessel: String): String = if (z == PARKEN || z !in ALLE) parkenSchluessel else "layout_$z"

    /**
     * Zustand aus dem Kern-Stand. Laden geht vor (am Kabel steht das Auto); D/N oder Tempo = Fahren; P oder Zündung aus
     * = Parken. R und alles Unbekannte = null (beim Rangieren nicht hin- und herspringen).
     */
    fun ermitteln(gear: String?, acc: String?, laedt: Boolean?, speedKmh: Double?): String? = when {
        laedt == true || acc == "charging" -> LADEN
        speedKmh != null && speedKmh >= FAHRT_AB_KMH -> FAHREN
        gear == "D" || gear == "N" || gear == "S" -> FAHREN
        gear == "P" -> PARKEN
        gear == null && acc == "off" -> PARKEN
        else -> null
    }

    /** Welches Layout gilt: der Zustand, wenn es dafür ein eigenes gibt, sonst Parken. */
    fun ziel(zustand: String, vorhanden: Set<String>): String = if (zustand == PARKEN || zustand in vorhanden) zustand else PARKEN

    /** Hysterese: neuer Zustand muss [halten] ms ohne Unterbrechung anliegen. */
    class Umschalter(private val halten: Long = HALTEN_MS) {
        private var kandidat: String? = null
        private var seit = 0L

        /** Neuer Messwert; liefert den Zustand, auf den jetzt umgeschaltet werden soll, sonst null. */
        fun melde(z: String?, aktuell: String, jetzt: Long, gesperrt: Boolean): String? {
            if (z == null || z == aktuell) { kandidat = null; return null }
            if (z != kandidat) { kandidat = z; seit = jetzt; return null }
            if (gesperrt || jetzt - seit < halten) return null
            kandidat = null
            return z
        }

        fun vergessen() { kandidat = null }
    }
}
