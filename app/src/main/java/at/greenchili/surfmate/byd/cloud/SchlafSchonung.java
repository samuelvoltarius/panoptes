package at.greenchili.surfmate.byd.cloud;

import at.greenchili.surfmate.byd.BydVehicleData;

/**
 * 0.1.43.59: ein angestecktes, schlafendes Auto nicht unnötig wecken. Rein, ohne Uhr und ohne Zugriff aufs Auto.
 *
 * <p>Nur {@code vehicleRealTimeRequest} fragt das Auto selbst (die T-Box wacht auf); nach pyBYD Issue 20 kann das ein
 * wartendes Laden neu starten. Alle anderen Lese-Abrufe holen nur den bei BYD gespeicherten Stand. Diese Klasse
 * entscheidet, ob eine <b>automatische</b> Realtime-Abfrage jetzt sein darf. Was der Nutzer anstößt, geht nie hier durch.
 *
 * <p>Gebremst wird nur, wenn alles belegt ist: Auto seit {@link #ANLAUF_MS} aus, Kabel steckt, es lädt nicht, und das
 * Schloss ist im Auto selbst lesbar und zu, BYDs Sofortmeldungen sind verbunden. Unbekannt heißt immer: wie bisher. So verliert kein Wächter eine Quelle –
 * auf Autos ohne lokale Schloss-Lesung (dort ist die Cloud die einzige) wird nie gebremst.
 */
public final class SchlafSchonung {

    /** So oft höchstens, solange gebremst wird (sonst alle 5 min). */
    public static final long PAUSE_MS = 60L * 60_000L;
    /** Erst so lange nach dem Abstellen: „offen gelassen“ und das Scharfschalten laufen vorher mit voller Rate. */
    public static final long ANLAUF_MS = 30L * 60_000L;
    /** Älter gilt eine lokale Schloss-Lesung (Takt 5 s) nicht mehr. */
    public static final long SCHLOSS_MAX_ALTER_MS = 60_000L;
    /** So lange nach einem Fernbefehl (Klima läuft bis 30 min) bleibt der normale Takt, für die Rückmeldung. */
    public static final long NACH_BEFEHL_MS = 45L * 60_000L;
    /** Älter gilt eine „Auto wach“-Lesung nicht mehr. */
    static final long POWER_MAX_ALTER_MS = 180_000L;
    /** Eine Seite, die so lange nichts gefragt hat, wurde neu geöffnet. */
    public static final long SEITE_NEU_NACH_MS = 2L * 60_000L;
    /** So lange zählt eine frisch geöffnete Seite als Wunsch des Nutzers. */
    public static final long SEITE_FRISCH_MS = 60_000L;
    /** So lange wird „wartet auf den Ladeplan“ gezeigt (etwas länger als {@link #PAUSE_MS}). */
    public static final long PLAN_ANZEIGE_MS = PAUSE_MS + 15L * 60_000L;

    /** Was wir über das Auto wissen. Die Standardwerte heißen „unbekannt“ und bremsen nie. */
    public static final class Lage {
        /** Zeit seit „Auto aus“ (belegt), sonst −1. */
        public long accAusSeitMs = -1L;
        public int powerLevel = BydVehicleData.UNAVAILABLE;
        public long powerLevelAlterMs = -1L;
        /** SDK: 1 kein Stecker, 2–4 angesteckt, 5 Strom nach außen. */
        public int stecker = BydVehicleData.UNAVAILABLE;
        /** SDK-Ladezustand (0 bereit, 1 lädt, 2 fertig, 9 Plan …). */
        public int laden = BydVehicleData.UNAVAILABLE;
        /** Letzter Cloud-Ladezustand (1 lädt, 9 wartet auf den Plan). */
        public int cloudLaden = BydVehicleData.UNAVAILABLE;
        /** Lokale Schloss-Lesung: TRUE zu, FALSE offen, null nicht lesbar. */
        public Boolean schlossZu;
        public long schlossAlterMs = -1L;
        /** Meldet der letzte Cloud-Stand eine nicht zugesperrte Tür? */
        public boolean cloudOffen;
        /** Zeit seit dem letzten Fernbefehl über die Cloud, −1 = keiner. */
        public long befehlAlterMs = -1L;
        /** BYDs Sofortmeldungen (MQTT) verbunden: Nur dann fällt eine andere als die Fahrertür ohne Abfrage auf. */
        public boolean sofortmeldung;
    }

    private SchlafSchonung() {}

    static boolean angesteckt(Lage l) {
        if (l.stecker >= 2 && l.stecker <= 4) return true;
        return l.stecker == BydVehicleData.UNAVAILABLE && l.cloudLaden == VehicleCloudSnapshot.LADEN_WARTET_AUF_PLAN;
    }

    /** Sicher kein laufendes Laden oder Entladen. Jeder andere Code (lädt, Fehler, V2L) bremst nicht. */
    static boolean laedtNicht(Lage l) {
        if (l.cloudLaden == 1) return false;
        return l.laden == BydVehicleData.UNAVAILABLE || l.laden == 0 || l.laden == 2 || l.laden == 9 || l.laden == 15;
    }

    /** Angestecktes, schlafendes, zugesperrtes Auto, das nicht lädt? */
    public static boolean schonen(Lage l) {
        if (l == null || !l.sofortmeldung || l.accAusSeitMs < ANLAUF_MS) return false;
        if (l.befehlAlterMs >= 0L && l.befehlAlterMs <= NACH_BEFEHL_MS) return false;
        boolean wach = l.powerLevel != BydVehicleData.UNAVAILABLE && l.powerLevel != 0
                && l.powerLevelAlterMs >= 0L && l.powerLevelAlterMs <= POWER_MAX_ALTER_MS;
        if (wach || !angesteckt(l) || !laedtNicht(l)) return false;
        return Boolean.TRUE.equals(l.schlossZu) && l.schlossAlterMs >= 0L && l.schlossAlterMs <= SCHLOSS_MAX_ALTER_MS
                && !l.cloudOffen;
    }

    /** Darf eine automatische Realtime-Abfrage jetzt raus? {@code letzteMs} = letzte Realtime-Abfrage, egal von wem. */
    public static boolean automatikDarf(Lage l, long letzteMs, long jetzt) {
        return !schonen(l) || letzteMs <= 0L || jetzt < letzteMs || jetzt - letzteMs >= PAUSE_MS;
    }

    /**
     * Beginn des laufenden Seitenbesuchs. Eine offene Seite fragt alle paar Sekunden; erst nach einer Lücke von
     * {@link #SEITE_NEU_NACH_MS} beginnt ein neuer Besuch.
     */
    public static long besuchSeit(long besuchSeit, long letzteAnfrage, long jetzt) {
        return besuchSeit <= 0L || letzteAnfrage <= 0L || jetzt < letzteAnfrage || jetzt - letzteAnfrage >= SEITE_NEU_NACH_MS
                ? jetzt : besuchSeit;
    }

    /** Gerade erst geöffnet = Wunsch des Nutzers (sofort); danach zählt die offene Seite als Automatik. */
    public static boolean vomNutzer(long besuchSeit, long jetzt) {
        return jetzt >= besuchSeit && jetzt - besuchSeit <= SEITE_FRISCH_MS;
    }

    /**
     * Anzeige „wartet auf den Ladeplan“: das Auto selbst (SDK 9) oder ein noch gültiger Cloud-Stand (9). Abgesteckt
     * oder ladend laut Auto: nie.
     */
    public static boolean wartetAufLadeplan(int stecker, int laden, int cloudLaden, long cloudAlterMs) {
        if (stecker == 1 || stecker == 5 || laden == 1) return false;
        return laden == 9 || cloudLaden == VehicleCloudSnapshot.LADEN_WARTET_AUF_PLAN
                && cloudAlterMs >= 0L && cloudAlterMs <= PLAN_ANZEIGE_MS;
    }
}
