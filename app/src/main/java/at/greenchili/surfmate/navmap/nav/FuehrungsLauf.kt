package at.greenchili.surfmate.navmap.nav

/**
 * 0.1.43.64: ein Schritt der Führung ohne Oberfläche (reine Logik, Unit-Test FuehrungsLaufTest). Der Führungsdienst
 * ([at.greenchili.surfmate.navmap.NaviDienst]) füttert jede Sekunde eine Position und bekommt gesagt, was zu tun ist:
 * ansagen, neu berechnen, Stopp erreicht, angekommen. Die Grenzwerte gelten auch für die große Karte (eine Quelle).
 *
 * Nicht threadsicher (wie [NavGuidanceEngine]); alles auf einem Faden.
 */
class FuehrungsLauf {

    /** Position aus dem Kern. [alt] = Position veraltet, obwohl das Auto fährt (Tunnel): daraus wird nichts abgeleitet. */
    data class Fix(val lat: Double, val lng: Double, val kurs: Double?, val mps: Double, val alt: Boolean)

    /** Stopp in Fahrreihenfolge, das Ziel zuletzt. */
    data class Halt(val name: String, val lat: Double, val lng: Double)

    data class Schritt(
        val stand: NavGuidanceEngine.GuidanceState,
        val ansage: String?,
        val angekommen: Boolean,
        val neuBerechnen: Boolean,
        val stoppErreicht: Boolean,
        /** Belegtes Tempolimit; null auch abseits der Route, bei alter Position und am Ziel. */
        val limitKmh: Int?
    )

    val engine = NavGuidanceEngine()
    var route: NavRoute? = null
        private set
    val stopps = ArrayList<Halt>()
    var gesprochen: String? = null
        private set
    private var steht = 0
    private var neuLaeuft = false
    private var neuZuletztMs = 0L
    private var warteBisMs = 0L

    fun start(r: NavRoute, halte: List<Halt>, schonGesprochen: String? = null) {
        engine.start(r)
        route = r
        if (halte !== stopps) { stopps.clear(); stopps.addAll(halte) }
        gesprochen = schonGesprochen
        steht = 0
        neuLaeuft = false
    }

    fun stop() {
        engine.stop()
        route = null
        stopps.clear()
        gesprochen = null
        neuLaeuft = false
        warteBisMs = 0L
        neuZuletztMs = 0L
    }

    /** Ein Takt. [jetztMs] = laufende Uhr (elapsedRealtime), nicht 0. */
    fun schritt(f: Fix, jetztMs: Long): Schritt {
        val s = engine.update(f.lat, f.lng, f.kurs, f.mps, jetztMs)
        val erreicht = !f.alt && stopps.firstOrNull()?.let {
            ZwischenStopps.naechsterErreicht(stopps.size, engine.haversineMeters(f.lat, f.lng, it.lat, it.lng))
        } == true
        if (erreicht) stopps.removeAt(0)
        if (s.remainingDistanceM <= NAHE_ZIEL_M && f.mps <= STEHT_MPS) steht++ else steht = 0
        val da = s.arrived || steht >= STEHT_TAKTE
        val abseits = s.offRoute && !f.alt && !da
        val m = s.currentManeuver
        val ansage = if (!da && !s.offRoute && m != null && s.distanceToManeuverM <= ansageAbM(f.mps, m.type) && m.instruction != gesprochen) {
            gesprochen = m.instruction
            ansageText(m.verbalPre.ifBlank { m.instruction }, s.distanceToManeuverM)
        } else null
        return Schritt(s, ansage, da, abseits && darfNeu(jetztMs), erreicht,
            if (f.alt || s.offRoute || da) null else engine.tempolimitKmh())
    }

    /** Höchstens eine Neuberechnung zugleich, mit Mindestabstand und der vom Planer verlangten Wartezeit. */
    fun darfNeu(jetztMs: Long): Boolean =
        !neuLaeuft && jetztMs >= warteBisMs && (neuZuletztMs == 0L || jetztMs - neuZuletztMs >= NEU_ABSTAND_MS)

    fun neuBegonnen(jetztMs: Long) { neuLaeuft = true; neuZuletztMs = jetztMs }

    fun neuFehlgeschlagen(jetztMs: Long, warteS: Int) { neuLaeuft = false; warteBisMs = jetztMs + warteS.coerceAtLeast(0) * 1000L }

    /** Nächsten Zwischenstopp auslassen; false, wenn nur noch das Ziel übrig ist. */
    fun auslassen(): Boolean {
        if (stopps.size <= 1) return false
        stopps.removeAt(0)
        return true
    }

    /** Punkte für die Neuberechnung: von hier durch alle offenen Stopps bis zum Ziel. */
    fun punkteAb(lat: Double, lng: Double): List<GeoPoint> = listOf(GeoPoint(lat, lng)) + stopps.map { GeoPoint(it.lat, it.lng) }

    companion object {
        /** Ansage einmal ab dieser Entfernung zum Abbiegen, bei höherem Tempo früher ([ansageAbM]). */
        const val ANSAGE_AB_M = 180.0
        /** Vorlauf bei Tempo: 180 m wären auf der Autobahn nur fünf Sekunden. */
        const val ANSAGE_VORLAUF_S = 15.0
        const val ANSAGE_HOECHSTENS_M = 600.0

        /** Frühe Ansagen nennen die Entfernung, damit niemand die Ausfahrt davor nimmt. */
        private const val MIT_ENTFERNUNG_AB_M = 220.0

        /** Ziel und Zwischenziel (Valhalla 4 bis 6) bleiben bei [ANSAGE_AB_M]: „angekommen“ darf nicht zu früh kommen. */
        fun ansageAbM(mps: Double, typ: Int): Double =
            if (mps.isNaN() || typ in 4..6) ANSAGE_AB_M else (mps * ANSAGE_VORLAUF_S).coerceIn(ANSAGE_AB_M, ANSAGE_HOECHSTENS_M)

        fun ansageText(text: String, entfernungM: Double): String =
            if (entfernungM < MIT_ENTFERNUNG_AB_M) text else MapNetworking.formatTurnDistance(entfernungM) + ": " + text
        const val NEU_ABSTAND_MS = 8_000L
        /** Ankunft auch, wenn das Auto so nah am Ziel steht (GPS liegt oft 20 bis 30 m daneben). */
        const val NAHE_ZIEL_M = 60.0
        const val STEHT_MPS = 1.5
        const val STEHT_TAKTE = 2

        const val TAKT_MS = 1_000L
        const val TAKT_RUHE_MS = 10_000L
        const val RUHE_NACH_MS = 10 * 60_000L
        /** Länger gilt eine Führung nie, auch nicht nach einem Neustart der App. */
        const val MAX_ALTER_MS = 12 * 3_600_000L

        /** Takt: jede Sekunde; steht das Auto seit zehn Minuten (Ladestopp, Pause), nur alle zehn Sekunden. */
        fun taktMs(seitBewegungMs: Long): Long = if (seitBewegungMs >= RUHE_NACH_MS) TAKT_RUHE_MS else TAKT_MS
    }
}
