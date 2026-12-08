package at.greenchili.panoptes.launcher

/**
 * Rundgang 08.12. (U-8): Ohne Fahrzeugdaten zeigte das Fahrzeugfeld nur Striche („—“) bei Tempo, Akku und Reifen.
 * Jetzt steht dort ein Satz, warum nichts da ist. Rein, testbar.
 */
object DatenHinweis {
    enum class Grund { OHNE_PANOPTES, KEINE_VERBINDUNG, WARTET }

    /** null = es gibt Daten (Tempo oder Akku), die normale Anzeige gilt. */
    fun grund(s: LauncherSummary?, online: Boolean, ohnePanoptes: Boolean): Grund? = when {
        s != null && (s.speedKmh != null || s.socPct != null) -> null
        ohnePanoptes -> Grund.OHNE_PANOPTES
        !online -> Grund.KEINE_VERBINDUNG
        else -> Grund.WARTET
    }

    /** Reifenfeld nur, wenn mindestens ein Rad einen Wert hat (sonst vier Striche ohne Aussage). */
    fun reifenZeigen(r: LauncherReifen?): Boolean = r != null && listOf(r.vl, r.vr, r.hl, r.hr).any { it != null }
}
