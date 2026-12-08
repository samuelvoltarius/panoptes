package at.greenchili.panoptes.launcher

/**
 * Rundgang 08.12. (D-3): Zurücksetzen, Import und Vorlage ersetzen das ganze Layout. Vorher gab es danach keinen Weg
 * zurück. Jetzt wird das alte Layout vorher gesichert und [DAUER_MS] lang „Rückgängig“ angeboten – auch über einen
 * Neustart der Activity hinweg (eine Vorlage mit anderer Größe startet sie neu). Rein, ohne Android, testbar.
 */
object Rueckweg {
    const val DAUER_MS = 10_000L

    /** Gesicherter Stand: altes Layout (JSON), alte Größenwahl, Layout-Zustand (Parken/Fahren/Laden), Hinweistext, Frist. */
    data class Stand(val layoutJson: String, val groesse: String, val zustand: String, val text: String, val bis: Long)

    fun neu(layoutJson: String, groesse: String, zustand: String, text: String, jetzt: Long) =
        Stand(layoutJson, groesse, zustand, text, jetzt + DAUER_MS)

    /** Noch anbieten? Nur innerhalb der Frist, im selben Layout-Zustand; eine verstellte Uhr (Frist zu weit weg) gilt als abgelaufen. */
    fun offen(s: Stand?, zustand: String, jetzt: Long): Boolean =
        s != null && s.zustand == zustand && jetzt < s.bis && s.bis - jetzt <= DAUER_MS

    /** Restzeit für das Ausblenden, nie negativ. */
    fun rest(s: Stand, jetzt: Long): Long = (s.bis - jetzt).coerceIn(0L, DAUER_MS)
}
