package at.greenchili.surfmate.byd.routing;

import at.greenchili.surfmate.byd.BydDataCollector;
import at.greenchili.surfmate.byd.BydVehicleData;

/**
 * Fail-closed gate for EVERY BYD cloud command the app sends (21.10.2026).
 *
 * <p>Incident 13.10.2026: a cloud "climate off" powered down the RUNNING car. So a command may
 * only take the cloud leg with fresh proof that the car is off — the same rule as the server-side
 * bridge gate {@code deploy/server/bridge/befehl_gate.py}:
 * <ul>
 *   <li>{@code powerLevel == 0}, read LIVE from the head unit in this process
 *       ({@link BydVehicleData#powerLevelAtMs} = time of the live head-unit reading; it keeps
 *       its age across the DiLink 5 IPC bridge and no snapshot is restored from disk),</li>
 *   <li>at most {@link #MAX_AGE_MS} old,</li>
 *   <li>and the daemon's authoritative ACC rail must not report "on".</li>
 * </ul>
 * Missing, stale or contradictory state blocks the cloud leg; the command then runs locally (if it
 * has a local leg) or not at all, with a message. Remote unlock is never allowed.
 */
public final class CloudPowerGate {
    private static final at.greenchili.surfmate.logging.DaemonLogger logger =
            at.greenchili.surfmate.logging.DaemonLogger.getInstance("CloudPowerGate");

    public static final long MAX_AGE_MS = 180_000L;
    /**
     * 0.1.16 (Koordination 23.10.): CLOSEAIR beendet die Fernsitzung – bei laufendem Auto schaltet es das
     * Auto ab (Vorfall 13.10.). Dafür muss „Auto aus“ unmittelbar davor belegt sein: höchstens 60 s alt.
     */
    public static final long MAX_AGE_KLIMA_AUS_MS = 60_000L;
    /** Tolerated clock skew for a reading stamped slightly in the future. */
    static final long FUTURE_SKEW_MS = 5_000L;

    public static final String REASON_UNLOCK_NEVER = "cloud_gate_unlock_never";
    public static final String REASON_CAR_ON = "cloud_gate_car_on";
    public static final String REASON_STATE_UNKNOWN = "cloud_gate_state_unknown";
    public static final String REASON_STATE_STALE = "cloud_gate_state_stale";

    private CloudPowerGate() {}

    public static final class Decision {
        public final boolean allowed;
        /** i18n key under {@code vehicle_control.*}; null when allowed. */
        public final String reasonKey;
        /** Age of the power reading in ms, or -1 when there was none. */
        public final long ageMs;

        private Decision(boolean allowed, String reasonKey, long ageMs) {
            this.allowed = allowed;
            this.reasonKey = reasonKey;
            this.ageMs = ageMs;
        }

        @Override
        public String toString() {
            return allowed ? "allowed(age=" + ageMs + "ms)" : "blocked(" + reasonKey + ", age=" + ageMs + "ms)";
        }
    }

    /** Pure decision, used by the router and by tests. */
    public static Decision evaluate(String commandName, int powerLevel, long powerLevelAtMs,
                                    boolean accAuthoritative, boolean accOn, long nowMs) {
        if (isUnlock(commandName)) return new Decision(false, REASON_UNLOCK_NEVER, -1L);
        if (accAuthoritative && accOn) return new Decision(false, REASON_CAR_ON, -1L);
        if (powerLevel == BydVehicleData.UNAVAILABLE || powerLevelAtMs <= 0L) {
            return new Decision(false, REASON_STATE_UNKNOWN, -1L);
        }
        long age = nowMs - powerLevelAtMs;
        long maxAge = isClimateOff(commandName) ? MAX_AGE_KLIMA_AUS_MS : MAX_AGE_MS;
        if (age > maxAge || age < -FUTURE_SKEW_MS) {
            return new Decision(false, REASON_STATE_STALE, age);
        }
        if (powerLevel != 0) return new Decision(false, REASON_CAR_ON, age);
        return new Decision(true, null, age);
    }

    /**
     * 0.1.43.25 (Befund 02.12., CLOSEAIR blockiert mit 63 s altem Zustand, Klima lief weiter): Für Abschalt-Befehle
     * ({@code sicherAus}) wird bei veraltetem oder fehlendem Nachweis genau einmal live vom Gerät gelesen und dann mit
     * dieser frischen Lesung entschieden. Die Regel selbst bleibt: nur bei belegtem {@code powerLevel == 0} und ACC
     * nicht an (Vorfall 13.10.: CLOSEAIR schaltete ein laufendes Auto ab). EIN-Befehle lesen nicht nach.
     */
    public interface LiveLeser {
        /** powerLevel jetzt vom Gerät, sonst {@link BydVehicleData#UNAVAILABLE}. */
        int powerLevelJetzt();
    }

    private static final LiveLeser ECHT = () -> BydDataCollector.getInstance().readPowerLevelLive();
    private static volatile LiveLeser liveLeser = ECHT;

    /** Nur für Tests; null = echter Leser. */
    public static void fuerTest(LiveLeser l) {
        liveLeser = l == null ? ECHT : l;
    }

    /**
     * Rein: hat {@code alt} nur wegen veraltetem/fehlendem Nachweis abgelehnt und ist der Befehl ein Abschalt-Befehl,
     * wird mit einer frischen Lesung (Zeit {@code nowMs}) neu entschieden. Scheitert das Lesen, bleibt {@code alt}.
     */
    public static Decision mitFrischerLesung(String commandName, Decision alt, boolean sicherAus,
                                             boolean accAuthoritative, boolean accOn, LiveLeser leser, long nowMs) {
        if (alt == null || alt.allowed || !sicherAus || leser == null) return alt;
        if (!REASON_STATE_STALE.equals(alt.reasonKey) && !REASON_STATE_UNKNOWN.equals(alt.reasonKey)) return alt;
        int level;
        try {
            level = leser.powerLevelJetzt();
        } catch (Throwable e) {
            level = BydVehicleData.UNAVAILABLE;
        }
        if (level == BydVehicleData.UNAVAILABLE) return alt;
        return evaluate(commandName, level, nowMs, accAuthoritative, accOn, nowMs);
    }

    /** Decision against the live collector snapshot and ACC monitor of this process. */
    public static Decision evaluateLive(String commandName) {
        return evaluateLive(commandName, isClimateOff(commandName));
    }

    /** Wie oben; {@code sicherAus} = Abschalt-Befehl (CLOSEAIR, Akkuheizung aus, Sitzklima aus). */
    public static Decision evaluateLive(String commandName, boolean sicherAus) {
        int level = BydVehicleData.UNAVAILABLE;
        long readAt = 0L;
        try {
            BydVehicleData d = BydDataCollector.getInstance().getData();
            if (d != null) {
                level = d.powerLevel;
                readAt = d.powerLevelAtMs;
            }
        } catch (Throwable ignored) {
            // unknown -> blocked below
            logger.warn("CloudPowerGate.evaluateLive: Ausnahme ignoriert (" + ignored.getClass().getSimpleName() + ")");
        }
        boolean authoritative = false;
        boolean accOn = false;
        try {
            authoritative = at.greenchili.surfmate.monitor.AccMonitor.isAccStateAuthoritative();
            accOn = at.greenchili.surfmate.monitor.AccMonitor.isAccOn();
        } catch (Throwable ignored) {
            // the power reading alone still has to prove "off"
            logger.warn("CloudPowerGate.evaluateLive: Ausnahme ignoriert (" + ignored.getClass().getSimpleName() + ")");
        }
        long now = System.currentTimeMillis();
        Decision d = evaluate(commandName, level, readAt, authoritative, accOn, now);
        Decision neu = mitFrischerLesung(commandName, d, sicherAus, authoritative, accOn, liveLeser, now);
        if (neu != d) {
            try {
                at.greenchili.surfmate.logging.DaemonLogger.getInstance("CloudPowerGate").info(
                        "Abschalt-Befehl '" + commandName + "': " + d + " → frisch gelesen: " + neu);
            } catch (Throwable ignored) { }
        }
        return neu;
    }

    /** Befehle, deren Cloud-Seite CLOSEAIR ist. */
    static boolean isClimateOff(String commandName) {
        return "climate-off".equals(commandName) || "climate-remote-off".equals(commandName);
    }

    /**
     * Aufsperren über die Cloud nie – einzige Ausnahme (0.1.18, 27.10.) ist der handy-signierte Befehl
     * {@code unlock-handy} (VehicleCommandRouter.HandyUnlockCommand, nur mit Biometrie-Freigabe baubar). Für ihn gilt
     * die normale Regel: nur bei frischem power_level 0 und ACC nicht an. Jeder andere Name mit „unlock“ bleibt zu.
     */
    static boolean isUnlock(String commandName) {
        if (commandName == null) return false;
        String n = commandName.trim().toLowerCase(java.util.Locale.ROOT);
        if (n.equals(UNLOCK_HANDY)) return false;
        return n.contains("unlock");
    }

    static final String UNLOCK_HANDY = "unlock-handy";
}
