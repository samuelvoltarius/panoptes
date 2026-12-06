package at.greenchili.panoptes.launcher

/**
 * 0.1.44 (P1 Lücken-Paket): geteilter Bildschirm mit drei Bereichen. Android 10 (DiLink 3/4) teilt den Bildschirm nur
 * in zwei Apps; mehr Fenster gingen nur über die Entwickler-Einstellung „Freiform“, die Panoptes am Auto nicht setzt.
 * Der dritte Bereich entsteht darum ehrlich im Launcher selbst: neben der Karte (zweite App) zeigt die Launcher-Hälfte
 * die Statusspalte UND eine gewählte Kachel (Musik, Steigung, Umgebung …). Ab Werk aus (wie bisher zwei Bereiche).
 *
 * Reine Regeln, im Unit-Test belegt; der Kern prüft dieselbe Liste (`LauncherLayoutPruefung.SPLIT_DRITTE`).
 */
object SplitDrei {
    /** Kacheln, die im schmalen dritten Bereich gut lesbar sind (keine Leisten, kein 3D, keine Bühne). */
    val WAHL = listOf(Kachel.MUSIK, Kachel.STEIGUNG, Kachel.UMGEBUNG, Kachel.UHR, Kachel.AKKU, Kachel.REIFEN,
        Kachel.FAHRT, Kachel.WAECHTER, Kachel.TEMPO, Kachel.HAUS, Kachel.WOHIN)

    fun lesen(name: String?): Kachel? = WAHL.firstOrNull { it.name.lowercase() == name }

    fun setzen(l: StartLayout, k: Kachel?): StartLayout = l.copy(splitDritte = k?.takeIf { it in WAHL })

    /** Mindestbreite (dp) je Bereich, damit Werte und Knöpfe lesbar bleiben. */
    const val MIN_BREITE_DP = 280

    /** Nebeneinander, wenn die Launcher-Hälfte breit genug für zwei Spalten ist, sonst übereinander. */
    fun nebeneinander(breiteDp: Int, hoeheDp: Int): Boolean = breiteDp >= 2 * MIN_BREITE_DP && breiteDp >= hoeheDp

    /** Anteil der Statusspalte an der Launcher-Hälfte (Rest = dritter Bereich). */
    fun anteilStatus(nebeneinander: Boolean): Float = if (nebeneinander) 0.45f else 0.5f
}
