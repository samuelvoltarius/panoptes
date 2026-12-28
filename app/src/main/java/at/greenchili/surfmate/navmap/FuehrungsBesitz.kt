package at.greenchili.surfmate.navmap

/**
 * 0.1.43.64: Es führt immer nur EINER, die große Karte ([RoadSenseMapActivity]) oder der Führungsdienst ([NaviDienst]).
 * Nur wer hier eingetragen ist, sagt an, berechnet neu und meldet an Kern und Tacho; sonst gäbe es doppelte Ansagen und
 * doppelte Anfragen. Nur auf dem Hauptthread benutzen (beide laufen im selben App-Prozess).
 */
object FuehrungsBesitz {

    interface Fuehrer {
        /** Führung ganz beenden (Tipp auf „Beenden“ im Launcher oder in der Benachrichtigung, neues Ziel). */
        fun fuehrungBeenden()
        /** Nächsten Zwischenstopp auslassen und neu berechnen. */
        fun stoppAuslassen()
    }

    @Volatile
    var wer: Fuehrer? = null
        private set

    fun nimm(f: Fuehrer) { wer = f }

    /** Nur der Eingetragene kann sich austragen; ein alter, schon abgelöster Führer ändert nichts. */
    fun gibAb(f: Fuehrer): Boolean {
        if (wer !== f) return false
        wer = null
        return true
    }

    fun hat(f: Fuehrer): Boolean = wer === f
}
