package at.greenchili.surfmate.ui.daemon

/**
 * Rundgang U-13 (08.12.2026): Knopf „Dienst starten“ direkt in der Meldung „Kameradienst ist aus“ (WebViewFragment),
 * statt auf einen Bereich „Dienste“ zu verweisen, den es im Menü nicht gibt.
 *
 * Kein eigener Startweg: der Knopf ruft denselben Nutzer-Start wie die Seite „Dienste“
 * (`DaemonsViewModel.startDaemon(CAMERA_DAEMON, userInitiated = true)`). Hier steht nur, was der Knopf zeigt:
 * - während eines Hard-Resets ([at.greenchili.surfmate.updater.HardResetTor]) nicht tippbar,
 * - hat der Nutzer den Dienst bewusst angehalten (Stopp-Marke, Regeln wie [DaemonStartPlan.nutzerGestoppt]), sagt die
 *   Meldung das; gestartet wird trotzdem nur nach einem Tipp,
 * - nach dem Tipp „startet …“, bis die Seite wieder lädt.
 * Reine Funktion, ohne Android – JVM-testbar.
 */
object DienstStartKnopf {

    enum class Anzeige { STARTEN, BEWUSST_AUS, UPDATE_LAEUFT, STARTET }

    /**
     * @param hardResetFrei [at.greenchili.surfmate.updater.HardResetTor.frei]
     * @param stoppMarke erste Zeile der Stopp-Marke des Kamera-Dienstes, null = keine Marke
     * @param imSpeicherGestoppt Nutzer hat in diesem App-Prozess „Stopp“ getippt (DaemonStartupManager.userStoppedDaemons)
     * @param startetGerade der Knopf wurde schon getippt
     */
    @JvmStatic
    fun anzeige(
        hardResetFrei: Boolean,
        stoppMarke: String?,
        imSpeicherGestoppt: Boolean,
        startetGerade: Boolean
    ): Anzeige = when {
        startetGerade -> Anzeige.STARTET
        !hardResetFrei -> Anzeige.UPDATE_LAEUFT
        imSpeicherGestoppt || DaemonStartPlan.nutzerGestoppt(stoppMarke) -> Anzeige.BEWUSST_AUS
        else -> Anzeige.STARTEN
    }

    /** Nur in diesen Zuständen löst ein Tipp den Start aus. */
    @JvmStatic
    fun tippbar(a: Anzeige): Boolean = a == Anzeige.STARTEN || a == Anzeige.BEWUSST_AUS
}
