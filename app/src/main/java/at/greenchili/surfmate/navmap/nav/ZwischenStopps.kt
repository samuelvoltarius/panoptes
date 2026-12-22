package at.greenchili.surfmate.navmap.nav

/**
 * 0.1.43.46: Erreichte Zwischenstopps dauerhaft abhaken. Vorher fiel ein Stopp nur weg, solange das Auto daneben stand;
 * eine Neuberechnung danach fuehrte zu ihm zurueck.
 */
object ZwischenStopps {
    const val ERREICHT_M = 60.0

    /**
     * Ist der NAECHSTE Zwischenstopp erreicht? Nur der erste zaehlt, damit eine Vorbeifahrt an einem spaeteren Stopp
     * nichts streicht. Das Ziel (letzter Eintrag) wird nie abgehakt. [entfernung] in Metern.
     */
    @JvmStatic
    fun naechsterErreicht(anzahl: Int, entfernung: Double): Boolean =
        anzahl > 1 && entfernung.isFinite() && entfernung <= ERREICHT_M
}
