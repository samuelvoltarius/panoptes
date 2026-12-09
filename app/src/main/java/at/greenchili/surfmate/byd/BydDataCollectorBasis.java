package at.greenchili.surfmate.byd;

import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;

import at.greenchili.surfmate.byd.bodywork.BodyworkConstants;
import at.greenchili.surfmate.byd.routing.DrivingSafetyGuard;
import at.greenchili.surfmate.logging.DaemonLogger;
import at.greenchili.surfmate.server.Messages;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static at.greenchili.surfmate.byd.BydDataCollector.DiLink5Confirmation;
import static at.greenchili.surfmate.byd.BydDataCollector.DoorStateListener;
import static at.greenchili.surfmate.byd.BydDataCollector.DoorLockListener;
import static at.greenchili.surfmate.byd.BydDataCollector.LockSnapshotListener;
import static at.greenchili.surfmate.byd.BydDataCollector.ChargingStateListener;
import static at.greenchili.surfmate.byd.BydDataCollector.DiLink5GearObservation;
import static at.greenchili.surfmate.byd.BydDataCollector.CounterCallbackReservation;
import static at.greenchili.surfmate.byd.BydDataCollector.CounterReservationBatch;
import static at.greenchili.surfmate.byd.BydDataCollector.ChargingObservationOrder;
import static at.greenchili.surfmate.byd.BydDataCollector.ChargingObservationVersions;
import static at.greenchili.surfmate.byd.BydDataCollector.ChargingPollEvidence;
import static at.greenchili.surfmate.byd.BydDataCollector.ChargingCapacityReading;
import static at.greenchili.surfmate.byd.BydDataCollector.ChargingPowerReading;
import static at.greenchili.surfmate.byd.BydDataCollector.FastDynamics;
import static at.greenchili.surfmate.byd.BydDataCollector.CounterObservationRoute;
import static at.greenchili.surfmate.byd.BydDataCollector.ChargeSourceSink;
import static at.greenchili.surfmate.byd.BydDataCollector.TyreTempCandidate;
import static at.greenchili.surfmate.byd.BydDataCollector.ChargeCapUpdateResult;
import static at.greenchili.surfmate.byd.BydDataCollector.AcChargingCurrentLimitStatus;
import static at.greenchili.surfmate.byd.BydDataCollector.WirelessPrimaryOutcome;
import static at.greenchili.surfmate.byd.BydDataCollector.EnergyRequest;
import static at.greenchili.surfmate.byd.BydDataCollector.EnergySetterOutcome;
import static at.greenchili.surfmate.byd.BydDataCollector.EnergySetterTask;
import static at.greenchili.surfmate.byd.BydDataCollector.*;

/**
 * Teil von {@link BydDataCollector}: gemeinsamer Zustand (alle Instanzfelder) und die abstrakten Anker für Aufrufe zwischen den Teilen.
 *
 * <p>Q-5 (0.1.43.41): Die frühere Riesendatei ist nur aufgeteilt, nicht umgebaut. Die Kette
 * {@code BydDataCollectorBasis} → Teilklassen → {@code BydDataCollector} ist ein einziges Objekt;
 * Zustand liegt in der Basis, statische Felder und Typen im Kern. Keine Logik hier ändern,
 * ohne die Codekarte (Abschnitt byd/) zu lesen.
 */
public abstract class BydDataCollectorBasis {

    BydDataCollectorBasis() {}


    final AtomicReference<BydVehicleData> snapshot = new AtomicReference<>();
    /**
     * Serializes BMS/gun callback publication against a poll's final snapshot write. The version
     * lets a poll preserve a newer edge instead of overwriting FINISHED/DISCONNECTED with the state
     * it read before that callback arrived.
     */
    final Object chargingEdgePublishLock = new Object();
    /**
     * Serializes raw BMS transition publication through listener delivery. Lock order is always
     * this monitor before {@link #chargingEdgePublishLock}.
     */
    final Object chargingStateTransitionLock = new Object();
    final java.util.concurrent.atomic.AtomicLong bmsEdgeVersion =
            new java.util.concurrent.atomic.AtomicLong();
    final java.util.concurrent.atomic.AtomicLong gunEdgeVersion =
            new java.util.concurrent.atomic.AtomicLong();
    final java.util.concurrent.atomic.AtomicLong chargingTypeVersion =
            new java.util.concurrent.atomic.AtomicLong();
    final java.util.concurrent.atomic.AtomicLong capacityEdgeVersion =
            new java.util.concurrent.atomic.AtomicLong();
    final java.util.concurrent.atomic.AtomicLong devicePowerEdgeVersion =
            new java.util.concurrent.atomic.AtomicLong();
    /** Guarded by {@link #chargingEdgePublishLock}. */
    boolean latestDevicePowerCameFromCallback = false;
    /** Guarded by {@link #chargingEdgePublishLock}. */
    long lastPositiveDevicePowerCallbackAtMs = 0L;
    final java.util.concurrent.atomic.AtomicLong externalPowerEdgeVersion =
            new java.util.concurrent.atomic.AtomicLong();
    final java.util.concurrent.atomic.AtomicLong enginePowerEdgeVersion =
            new java.util.concurrent.atomic.AtomicLong();
    final java.util.concurrent.atomic.AtomicLong chargingRateClearVersion =
            new java.util.concurrent.atomic.AtomicLong();
    final java.util.concurrent.atomic.AtomicLong chargingPollGeneration =
            new java.util.concurrent.atomic.AtomicLong();
    /**
     * Invalidates callback work that began before an init/stop publication barrier. Listener
     * generations identify a registered HAL handle; this epoch additionally distinguishes two
     * lifetimes of the same still-registered singleton handle.
     */
    final java.util.concurrent.atomic.AtomicLong callbackLifecycleGeneration =
            new java.util.concurrent.atomic.AtomicLong();
    /**
     * Identifies the currently installed periodic poll lane. A task checks this only after acquiring
     * the collector monitor, so shutdown also fences a runnable already blocked at monitor entry.
     */
    final java.util.concurrent.atomic.AtomicLong pollSchedulerGeneration =
            new java.util.concurrent.atomic.AtomicLong();
    final ChargingObservationOrder chargingObservationOrder =
            new ChargingObservationOrder();
    /** Guarded by {@link #chargingEdgePublishLock}. */
    long lastPublishedChargingPollGeneration = 0L;
    Context context;
    volatile boolean initialized = false;
    final java.util.concurrent.atomic.AtomicLong safetyBeltListenerGeneration =
            new java.util.concurrent.atomic.AtomicLong();
    volatile Object activeSafetyBeltListenerDevice;
    volatile long activeSafetyBeltListenerGeneration = -1L;
    final java.util.concurrent.atomic.AtomicLong passengerOccupancySampleGeneration =
            new java.util.concurrent.atomic.AtomicLong();
    final Object passengerOccupancyPublishLock = new Object();
    final java.util.concurrent.atomic.AtomicLong chargingListenerGeneration =
            new java.util.concurrent.atomic.AtomicLong();
    final java.util.concurrent.atomic.AtomicLong instrumentListenerGeneration =
            new java.util.concurrent.atomic.AtomicLong();
    final java.util.concurrent.atomic.AtomicLong engineListenerGeneration =
            new java.util.concurrent.atomic.AtomicLong();
    volatile Object activeChargingListenerDevice;
    volatile Object activeInstrumentListenerDevice;
    volatile Object activeEngineListenerDevice;
    volatile long activeChargingListenerGeneration = -1L;
    volatile long activeInstrumentListenerGeneration = -1L;
    volatile long activeEngineListenerGeneration = -1L;
    /**
     * Serializes the complete drivetrain probe/establishment transaction. This is deliberately not
     * the collector monitor: charging callbacks may probe while holding chargingEdgePublishLock,
     * whereas collectAll holds the collector monitor before that lock.
     */
    final Object drivetrainProbeLock = new Object();

    // Device references (all nullable)
    Object bodyworkDevice;
    Object rearViewMirrorDevice;
    // Volatile: read by the cluster speed overlay's 2 Hz thread in readCurrentSpeedKmh()
    // without the monitor, while init() (synchronized) may reassign it on an ACC-on
    // re-init. Volatile gives the happens-before so the overlay never sees a stale ref
    // (matches speedHwFactor/hwUnitDetected, read on the same path).
    volatile Object speedDevice;
    Object engineDevice;
    Object statisticDevice;
    Object energyDevice;
    Object tyreDevice;
    Object chargingDevice;
    Object doorLockDevice;
    Object instrumentDevice;
    Object otaDevice;
    Object sensorDevice;
    Object gearboxDevice;
    Object safetyBeltDevice;
    Object acDevice;
    // PM2.5 air-quality device. A DEDICATED HAL device (the reference apps use exactly this
    // class + getPM2p5Value); the values are not on the bodywork/AC devices, which is why our
    // only PM2.5 source used to be the BYD cloud snapshot — leaving the local reading, and the
    // pm25 automation signal, permanently empty offline.
    Object pm25Device;
    Object lightDevice;
    Object wiperDevice;
    Object adasDevice;
    Object radarDevice;
    Object powerDevice;
    Object settingDevice;
    Object multimediaDevice;
    Object collectDataDevice;
    Object vehicleHealthDevice;
    /** Last capability verdict from a real config value; unavailable reads do not erase it. */
    volatile Boolean acChargingCurrentLimitSupported;
    volatile int dilink5PressureUnit = BydVehicleData.UNAVAILABLE;
    final java.util.concurrent.atomic.AtomicLongArray
            diLink5TyrePressureAt = new java.util.concurrent.atomic.AtomicLongArray(4);
    final java.util.concurrent.atomic.AtomicLongArray
            diLink5TyrePressureStateAt = new java.util.concurrent.atomic.AtomicLongArray(4);
    final java.util.concurrent.atomic.AtomicLongArray
            diLink5TyreAirLeakStateAt = new java.util.concurrent.atomic.AtomicLongArray(4);
    final java.util.concurrent.atomic.AtomicLongArray
            diLink5TyreSignalStateAt = new java.util.concurrent.atomic.AtomicLongArray(4);
    final java.util.concurrent.atomic.AtomicLongArray
            diLink5TyreTemperatureAt = new java.util.concurrent.atomic.AtomicLongArray(4);
    final java.util.concurrent.atomic.AtomicLong diLink5TyreSystemStateAt =
            new java.util.concurrent.atomic.AtomicLong();
    final java.util.concurrent.atomic.AtomicLong diLink5TyreTemperatureStateAt =
            new java.util.concurrent.atomic.AtomicLong();
    final AtomicReference<DiLink5Confirmation> diLink5SeatMemoryConfirmation =
            new AtomicReference<>();
    final AtomicReference<DiLink5Confirmation> diLink5CpdConfirmation =
            new AtomicReference<>();
    final java.util.concurrent.atomic.AtomicReferenceArray<Boolean>
            diLink5SeatVentilationSupport =
                    new java.util.concurrent.atomic.AtomicReferenceArray<>(2);
    volatile double distanceToKmFactor = 1.0;  // 1.0 = already km, 1.60934 = miles→km
    boolean unitDetected = false;
    // App display preference. This is deliberately independent of every raw-data factor.
    volatile boolean milesDisplayMode = false;
    // Hardware-only factor for raw distance registers. When hardware detection is unavailable,
    // getRawDistanceToKmFactor() retains the historical distance-only TripConfig fallback.
    volatile double distanceHwFactor = 1.0;
    volatile boolean distanceHwUnitDetected = false;
    // HARDWARE-ONLY SDK→km factor for the cluster speed badge. Unlike the distance-only
    // compatibility fallback used when hardware detection is unavailable, this tracks
    // ONLY the authoritative getMileageUnit() hardware detection — so
    // readCurrentSpeedKmh() returns TRUE km/h and the overlay's single mph conversion
    // isn't double-applied. When hardware detection never succeeds (hwUnitDetected
    // stays false) readCurrentSpeedKmh() returns NaN ("--") — it NEVER falls back to
    // the distance-only compatibility fallback, since that can be unit-contaminated and
    // the app preference can't disambiguate the raw cluster unit. Volatile: read from
    // the overlay's 2 Hz thread, written on the init/API threads.
    volatile double speedHwFactor = 1.0;
    volatile boolean hwUnitDetected = false;

    // Throttle for the INFO-level PHEV energy diagnostic (all raw getters + SOC).
    // Lets a captured on-device log prove which getter tracks SOC and which is
    // stale, without spamming every 5s poll.
    volatile long lastPhevEnergyDiagMs = 0;

    final List<String> availableDevices = new ArrayList<>();
    final List<String> unavailableDevices = new ArrayList<>();

    final java.util.concurrent.CopyOnWriteArrayList<DoorStateListener> doorStateListeners =
        new java.util.concurrent.CopyOnWriteArrayList<>();
    final java.util.concurrent.CopyOnWriteArrayList<DoorLockListener> doorLockListeners =
        new java.util.concurrent.CopyOnWriteArrayList<>();
    final java.util.concurrent.CopyOnWriteArrayList<LockSnapshotListener> lockSnapshotListeners =
        new java.util.concurrent.CopyOnWriteArrayList<>();
    final java.util.concurrent.CopyOnWriteArrayList<ChargingStateListener> chargingStateListeners =
        new java.util.concurrent.CopyOnWriteArrayList<>();
    final Object diLink5IngressLock = new Object();
    volatile boolean diLink5ProducerActive;
    volatile boolean diLink5BridgeConsumer;
    volatile long diLink5BridgeReceivedAtElapsedMs;
    volatile long diLink5DynamicsObservedAtElapsedMs;
    long diLink5TelemetrySourceEpoch;
    long diLink5TelemetrySequence;
    long diLink5EventSourceEpoch;
    long diLink5EventSequence;
    volatile int diLink5EnergyFeedback = -1;
    volatile int diLink5DoorLockState;
    volatile long lastDiLink5ListenerEventElapsedMs;
    volatile long lastDiLink5ListenerRecoveryElapsedMs;
    final java.util.concurrent.atomic.AtomicBoolean diLink5WakeRecoveryRequested =
            new java.util.concurrent.atomic.AtomicBoolean();

    java.util.concurrent.ScheduledExecutorService pollScheduler;

    String lastSummaryHash = "";

    final java.util.concurrent.atomic.AtomicReference<FastDynamics> fastDynamics =
            new java.util.concurrent.atomic.AtomicReference<>(null);
    java.util.concurrent.ScheduledExecutorService fastPollScheduler;

    // HEV-mileage probe budget. Only ever touched from the single telemetry-poll
    // thread inside collectStatistic, so plain fields are sufficient. A handful of
    // attempts covers a HAL that needs a moment after boot before it answers.
    int hevMileageProbesLeft = 5;
    boolean hevMileagePresent = false;

    // Counter feature ids that have been seen arriving as ADAS EVENTS. The poll
    // skips reading an id once its events are proven to work — polling all eight
    // registers at a fast cadence is a needless stream of HAL round-trips when the
    // callback already delivers them the moment they happen.
    //
    // Tracked PER ID, not as one global flag: coverage of these registers is
    // trim-dependent, so "a door-open event arrived" is no evidence that
    // lane-change events also arrive. A global flag would stop polling the ids that
    // never fire an event, and those alerts would then be missed entirely.
    final java.util.Set<Integer> bsEventProvenIds =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    // Last value seen per counter-encoded feature id, so an alert can be detected
    // as an INCREASE. Written by the ADAS event callback and the fast poll; a
    // concurrent map keeps that safe without locking either path.
    final java.util.Map<Integer, Integer> bsCounterBaseline =
            new java.util.concurrent.ConcurrentHashMap<>();

    android.content.BroadcastReceiver plugEdgeReceiver;

    // ==================== DATA COLLECTION ====================

    // Core data polled every 5s. Display-only data updated via listeners only (no polling).
    // Core = fields consumed by ABRP, MQTT, trip analytics, SOC history.
    // Display = fields only shown on the web dashboard — updated by BYD HAL listener callbacks
    //           or on-demand via collectAllFull() when the HTTP API is queried.

    // Hard throttle: never poll devices more frequently than this, even if listeners fire.
    // Listener callbacks update individual values directly in the snapshot without polling.
    // This guard prevents any code path from triggering a full device sweep within the interval.
    volatile long lastCoreCollectTime = 0;

    // ACC state: when off, skip polling speed/engine/gearbox (always 0 when parked)
    volatile boolean accIsOn = true;

    /**
     * HAL handles we have SUCCESSFULLY attached a listener to. Identity-keyed
     * ({@link java.util.IdentityHashMap}) because the question is "is this the same object", not
     * "is it equals()" — a device's equals may be value-based or absent.
     *
     * <p>Per-handle rather than one whole-set fingerprint so that a device whose registration FAILED
     * is retried on the next {@code init()}, while a device already attached is never doubled. Most
     * registrations have no lifecycle-wide unregister path, so a duplicate can survive for the
     * process lifetime — but so can a missing one, and the missing direction silently kills
     * door/charging notifications.
     */
    final java.util.Map<Object, Boolean> registeredHandles =
            java.util.Collections.synchronizedMap(new java.util.IdentityHashMap<Object, Boolean>());

    /** Handles that successfully attached during the current registerAllListeners() pass. */
    final java.util.Set<Object> registerOkThisPass =
            java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Object, Boolean>());

    /** Throttle for the collectEngine power-resolution diagnostic (1/min). {@code volatile} for the
     *  same poll-thread vs HTTP-thread reason as {@link #lastClusterRawLogMs} — and it matters more
     *  here, because this line is the only field signal that the value is stuck on carry-forward. */
    volatile long lastEnginePowerLogMs = 0;

    /** Throttle for the pre-gate cluster charge-power raw-value capture (1/min). Separate from
     *  {@link #loggedClusterChargePowerScale}, which only fires on an ACCEPTED value and so says
     *  nothing on a trim where the gates never open. {@code volatile}: written from the poll
     *  thread and the HTTP {@code collectAllFull} thread (which bypasses the collect throttle by
     *  design), so a non-volatile long could tear or go unpublished and either spam or suppress
     *  the very capture we need. */
    volatile long lastClusterRawLogMs = 0;

    volatile int cachedDrivetrain = DRIVETRAIN_UNKNOWN;
    /**
     * Conservative verdict used only for ambiguous raw charging-power signatures. PHEV evidence
     * establishes immediately; BEV needs two sentinel-only probes separated by the cache window.
     */
    volatile int establishedDrivetrain = DRIVETRAIN_UNKNOWN;
    volatile long lastDrivetrainProbeMs = 0;
    final PassengerSeatbeltTracker passengerSeatbeltTracker =
            new PassengerSeatbeltTracker();

    // Consecutive-read counters backing the two debounces above. They are touched by BOTH the 5s
    // BydDataPoll thread (collectSafetyBelt) AND the 500ms SeatbeltEvent poll thread
    // (readSeatbeltsNow) via the shared readSeatbeltPair; both read the SAME sensor each tick, so
    // a benign cross-thread read-modify-write on these plain volatile ints can at most advance or
    // reset a streak by one tick (delaying an edge by one poll), never mis-report a state.
    volatile int driverInvalidStreak = 0;
    volatile int passengerEmptyStreak = 0;
    final Object seatbeltPairLock = new Object();
    long seatbeltPairMemoAtMs = 0;
    int[] seatbeltPairMemo = null;
    /** Bumped by every invalidation so an in-flight read can detect that its sample was
     *  superseded and decline to store it. All access under {@link #seatbeltPairLock}. */
    long seatbeltPairGeneration = 0;

    // Throttle (30s) for the diagnostic raw-seatbelt log emitted by readSeatbeltPair — so a
    // future on-device log pins the EXACT raw code the driver channel returns on unbuckle,
    // which the best-effort driver mapping is inferring. Written from both the 5s poll and
    // the 500ms fast poll; a benign cross-thread race only affects log cadence, not data.
    volatile long lastSeatbeltRawLogMs = 0;
    /** 0.1.22 Gurt-Log entprellt: zuletzt geschriebene Werte (ohne die laufenden Zähler). */
    volatile String lastSeatbeltRawLogKey = "";

    /** Cached BYDAutoInstrumentDevice.getSafetyBeltStatus(int) — the dedicated named getter
     *  the WORKING telemetry-recording overlay uses (TelemetryDataCollector.probeSeatbeltApis
     *  / getSafetyBeltStatusMethod). Resolved once, off the same instrumentDevice. Absent →
     *  the feature-id fallback below is used. */
    volatile Method seatbeltStatusMethod;
    volatile boolean seatbeltStatusMethodResolved = false;

    // ---------------------------------------------------------------- 0.1.23 Gurt-Entprellung (Beifahrer-Callback)

    final GurtEntpreller gurtEntpreller = new GurtEntpreller();
    volatile java.util.concurrent.ScheduledExecutorService gurtNachlauf;
    volatile java.util.concurrent.ScheduledFuture<?> gurtNachlaufHalten, gurtNachlaufRuhe;
    volatile int occupancyInvalidStreak = 0;
    volatile boolean occupancyDeadSensorLogged = false;

    // Throttle (30s) for the reminder-mask diagnostic above, so a 500ms poll can't flood the log.
    // Same benign-race stance as lastSeatbeltRawLogMs: a cross-thread write only affects cadence.
    volatile long lastReminderMaskLogMs = 0;
    volatile String lastReminderMaskLogKey = "";

    // Last-seen tyre alert state — change-only logging so a developing slow leak
    // surfaces at info, but a healthy car doesn't spam the log every poll.
    volatile int[] lastTyrePressuresKpa = null;
    volatile int[] lastTyrePressureStates = null;
    volatile int[] lastTyreAirLeakStates = null;
    volatile int[] lastTyreSignalStates = null;
    volatile int lastTyreSystemState = Integer.MIN_VALUE;
    volatile int lastTyreTemperatureState = Integer.MIN_VALUE;

    // --- Tyre alarm notification state machine (per corner FL,FR,RL,RR) ---
    // The push notification is LATCHED so a persisting alarm notifies exactly
    // ONCE and re-arms only after the corner reads normal again. This replaces
    // the old 0->non-zero edge check, which (a) never fired for a tyre already
    // low at daemon start, (b) turned a -1 signal dropout into a bogus
    // "-1 kPa Overpressure" alert, and (c) missed a real alarm that arrived
    // right after a dropout. All access is guarded by tyreAlarmLock because the
    // poll thread and the async onTyreCallback binder thread both drive it.
    //
    // The latch stores the NOTIFIED severity level (0=none, 1=WARN, 2=CRITICAL).
    // We re-notify ONLY on strict escalation (level rises above the latched
    // level, e.g. slow->fast leak, or low->deflated pressure); a same-or-lower
    // reading never re-fires. So a persisting alarm produces at most one push
    // per severity step, and re-arms (latch back to 0) after the corner reads
    // normal for TYRE_ALARM_REARM_STREAK consecutive valid polls.
    final int[] tyrePressureLatchedLevel = new int[4];
    // Monotone-threshold debounce: consecutive confirmed reads at or above each
    // severity. warnStreak counts level>=1 reads, critStreak counts level>=2.
    // A severity fires only once ITS OWN streak meets the required count — so a
    // lone transient deflation spike bumps critStreak to 1 (no CRITICAL) while
    // warnStreak stays continuous (WARN still holds), and a tyre flapping right
    // at the CRITICAL boundary still fires WARN (level>=1 is continuous) without
    // firing a flappy CRITICAL. Escalation earns its own confirming reads
    // instead of inheriting the lower level's count.
    final int[] tyrePressureWarnStreak = new int[4];
    final int[] tyrePressureCritStreak = new int[4];
    final int[] tyrePressureNormalStreak = new int[4];
    // Per corner: has the firmware pressureState enum EVER reported non-zero?
    // This tells us the enum channel is actually live on this firmware. On the
    // stuck-at-0 firmwares the kPa fallback exists to serve, this stays false
    // forever, so a bare enum==0 is NOT accepted as proof-of-normal for re-arm
    // (only a valid kPa reading is) — otherwise a kPa signal dropout, which
    // leaves enum stuck at 0, would masquerade as a normal read, re-arm the
    // latch, and let the SAME persisting low tyre notify again (duplicate).
    final boolean[] tyrePressureEnumEverWorked = new boolean[4];
    // Per corner: consecutive reads where kPa was INVALID (getter null / sentinel)
    // while the corner was still being evaluated. kPa is the ground-truth channel,
    // so a SHORT dropout must HOLD the latch — we can't confirm the tyre recovered
    // without a real reading, and an intermittent enum lying with 0 during the
    // dropout must not re-arm us (that re-fires the same persisting low tyre =
    // duplicate). But once kPa has been dead for TYRE_KPA_DEAD_STREAK reads it is
    // treated as a dead channel, and we fall back to trusting a proven enum's 0
    // for re-arm — otherwise a firmware whose kPa dies (or a single spurious
    // startup kPa reading) would latch the corner forever and suppress every
    // future alarm on it (a missed SAFETY alarm, worse than a duplicate).
    final int[] tyrePressureKpaInvalidStreak = new int[4];
    final int[] tyreLeakLatchedSeverity = new int[4];
    final int[] tyreLeakNormalStreak = new int[4];
    final Object tyreAlarmLock = new Object();

    final int[] tyreTemperatureCache = new int[]{
            BydVehicleData.UNAVAILABLE, BydVehicleData.UNAVAILABLE,
            BydVehicleData.UNAVAILABLE, BydVehicleData.UNAVAILABLE
    };
    volatile boolean loggedTyreSlot0 = false;
    volatile boolean loggedInstrumentTyreTemp = false;
    // Per-wheel one-shot log. We surface the FIRST onTyreBatteryValueChanged
    // arrival for each wheel at info level so it's obvious from a single log
    // pull whether the BYD HAL is delivering temperature events at all on
    // this vehicle. Without this, a silent firmware looks identical to a
    // working firmware where we just haven't received an event yet.
    final boolean[] loggedTyreFirstEvent = new boolean[]{false, false, false, false};
    volatile boolean loggedTyreOutOfRange = false;
    volatile java.lang.reflect.Method resolvedTyreTempMethod = null;
    // Index into TYRE_TEMP_CANDIDATES: which candidate is currently resolved.
    // When the resolved method consistently returns out-of-range values, we advance
    // to the next candidate. This ensures getTyreBatteryValue returning battery voltage
    // doesn't permanently block getTyreTemperatureState from being tried.
    volatile int resolvedTyreTempCandidateIdx = 0;
    volatile int tyreTempOutOfRangeCount = 0;
    final boolean[] loggedTyrePollHit = new boolean[]{false, false, false, false};
    // Diagnostics: surface the FIRST observation per failure mode so a single
    // log capture tells us which path the BYD HAL is taking.
    volatile boolean loggedTyrePollNullReturn = false;
    volatile boolean loggedTyrePollNonNumber = false;
    volatile boolean loggedTyrePollThrew = false;

    // Diagnostic: log each unknown tyre feature ID at most once, capped at 32
    // unique IDs total. The cap prevents a chatty HAL (some emit a feature ID
    // every 100ms for trip metrics) from flooding the log if an unknown one
    // happens to slip through the listener filter.
    final java.util.concurrent.ConcurrentHashMap<Integer, Boolean> loggedUnknownTyreIds =
            new java.util.concurrent.ConcurrentHashMap<>();

    // Per-wheel out-of-range counters for the known LF/RF/LB/RB feature IDs.
    // Logged once per wheel so a sleeping TPMS sensor doesn't spam.
    final boolean[] loggedTyreEventOutOfRange = new boolean[]{false, false, false, false};

    // Last door-open state seen by the POLL fallback, per raw bodywork area (1..7).
    // Distinct from the event path: this lets the poll synthesize an edge only on a real
    // change. -1 = not yet read. Accessed by the telemetry and DoorEvent poll threads.
    final java.util.Map<Integer, Integer> lastPolledDoorState = new java.util.concurrent.ConcurrentHashMap<>();
    final Object doorDriveSideLock = new Object();
    volatile long doorDriveSideCachedAtMs;
    volatile boolean doorDriveSideRhd = true;

    // ==================== KEY PROXIMITY ====================
    // Discrete key/fob proximity & authentication state probed from SettingDevice and
    // InstrumentDevice. Methods are read reflectively so missing ones (model variation)
    // don't break collection. Each value is the raw int from the SDK; UNAVAILABLE means
    // the method returned a sentinel (BMS unavailable / invalid) or wasn't present.
    //
    // Logged on every state transition and at most once per 5 minutes regardless,
    // so the log captures fob behaviour during parked / charging / approach windows.

    volatile int lastKeyStartState = Integer.MIN_VALUE;
    volatile int lastKeyMissingInd = Integer.MIN_VALUE;
    volatile int lastKeyBtLowPowerMode = Integer.MIN_VALUE;
    volatile int lastKeyPowerLowInd = Integer.MIN_VALUE;
    volatile int lastKeyDetectionReminder = Integer.MIN_VALUE;
    volatile int lastSmartKeyWarnState = Integer.MIN_VALUE;
    volatile long lastKeyProbeLogMs = 0;

    // Last-seen engine-fluid readings — change-only logging plus a 5-min
    // heartbeat so a healthy car doesn't spam the log but transitions
    // (e.g. coolant drops to LOW after a leak develops) surface immediately.
    volatile Integer lastCoolantRaw = null;
    volatile Integer lastEngineOilRaw = null;
    volatile Integer lastSettingOilRaw = null;
    volatile Integer lastLowOilIndRaw = null;
    volatile long lastEngineFluidsLogMs = 0;
    volatile boolean firstEngineFluidsLog = true;

    // ==================== UNLOCK SOURCE / EASY ENTRY ====================
    // Two automation signals so the seat-on-unlock automation is config, not code:
    // unlockSource (how the car was unlocked) and easyEntry (whether the driver
    // seat's easy-entry motion has settled). Both self-gated by anyReferenced so
    // they cost nothing unless an automation actually uses one.

    /** Raw intValue last seen from BODYWORK_REMOTE_CONTROL_UNLOCK, for press-edge detection. */
    volatile int lastFobRawIntValue = -1;

    volatile java.util.concurrent.ScheduledExecutorService easyEntryScheduler;

    /**
     * Charging device callback — captures onChargingPowerChanged directly.
     * On many BYD models, getChargingPower() returns 0 but the callback delivers
     * the real value. We store it in the snapshot for VehicleDataMonitor to pick up.
     */
    // Throttle charging power log to once per 30 seconds
    volatile long lastChargingPowerLogTime = 0;
    volatile long lastChargingModeLogMs = 0;
    volatile long lastChargingStateRawLogMs = 0;
    // One-shot: log the raw vs scaled getExternalChargingPower value the first
    // time we successfully publish a value, so the next field log capture can
    // confirm the hectowatt vs kW scaling against the cluster's own readout.
    private volatile boolean loggedExtChargePowerScale = false;

    // One-shot each: whether the per-session charged-energy counter answers on this trim, and
    // through which accessor. "Absent" has to be visible in a capture rather than inferred from
    // a missing line, because it decides whether session energy is metered or reconstructed.
    volatile boolean loggedChargingPowerGetterSource = false;
    volatile boolean loggedChargeCapacitySource = false;
    volatile boolean loggedChargeCapacityAbsent = false;

    // Same one-shot, for the cluster's own CHARGING_CHARGE_POWER_DD readout — the PHEV-
    // trustworthy source. Logged once so a single field capture pins its scale.
    volatile boolean loggedClusterChargePowerScale = false;

    // One-shot: whether the OEM battery-health index reports at all on this trim. The
    // Canonical SOH path prefers that value, so "absent" vs "present" has to be visible in a
    // single log capture rather than inferred from a missing number.
    volatile boolean loggedOemSohOutcome = false;

    // One-shot diagnostic flags for the typed engine callbacks.
    volatile boolean loggedEngineCoolantEvent = false;
    volatile boolean loggedEngineOilEvent = false;

    // Log each unknown engine feature ID once, capped at 32 unique IDs total.
    // Engine fluids on some firmware (coolant temp, oil temp on PHEVs) arrive
    // here keyed on IDs that aren't in BYDAutoFeatureIds.Engine — surface the
    // first sighting of each so we can extend the constant table empirically.
    final java.util.concurrent.ConcurrentHashMap<Integer, Boolean> loggedUnknownEngineIds =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * The four window slots share one HAL transaction. Keep every caller on
     * one lane so an RF start cannot overlap an LR/RR stop and leave the
     * bodywork service with a partially applied vector.
     */
    final Object sideWindowHalCommandLock = new Object();
    /**
     * Serializes user intent transitions (single-window target, vent-all,
     * open/close/stop). The asynchronous motion workers do not hold this lock;
     * a newer intent cancels and drains them while holding it, then writes only
     * after their final safety STOP has completed.
     */
    final Object sideWindowMotionLifecycleLock = new Object();

    // Per-area executor so a new target on one window cancels its prior
    // motion without affecting the others. Lazy-init.
    final java.util.concurrent.ThreadPoolExecutor[] windowExecutors =
            new java.util.concurrent.ThreadPoolExecutor[6];
    final java.util.concurrent.Future<?>[] windowMotionTasks =
            new java.util.concurrent.Future<?>[6];
    java.util.concurrent.ThreadPoolExecutor allSideWindowExecutor;
    volatile java.util.concurrent.Future<?> allSideWindowMotionTask;

    // UNLOCK-direction debounce for collectLockState, mirroring CameraDaemon's unlock poll:
    // the OTA getLFDoorLockState rail emits transient/bluff DOOR_STATE_UNLOCK reads on this
    // hardware, so a single one must NOT fire an "unlocked" automation. Require 2 consecutive
    // UNLOCK reads before publishing unlocked; LOCK publishes eagerly (a real lock is safe to
    // report immediately and resets the streak). Read/written only on the BydDataPoll thread,
    // but volatile because setAccState() swaps that single-thread executor on every ACC edge
    // (shutdownNow + new executor), so successive ticks can run on different threads with no
    // happens-before. A stale read only nudges the debounce counter by one for one cycle (the
    // transition gate still prevents any spurious/duplicate fire), but volatile closes the gap
    // for the price of one word.
    volatile int lockUnlockStreak = 0;

    volatile boolean chargeCapProbed = false;
    volatile boolean chargeCapSupported = false;
    /**
     * Serializes only generic charge-stop mutations and their confirmation reads.
     * The HAL has separate capacity and switch registers, but capacity support is
     * inferred from a write/readback pair, so overlapping writes can otherwise
     * make a working backend look unsupported.
     */
    final Object chargeCapTransactionLock = new Object();
    /** Effective cap the last accepted write actually applied (post-clamp); -1 if none yet. */
    volatile int lastAppliedCapPercent = -1;
    /** Effective range and path from the last verified generic charge-limit write. */
    volatile int chargeCapMinimumPercent = -1;
    volatile int chargeCapMaximumPercent = -1;
    volatile String chargeCapControlKind = "unknown";

    final Object chargingScheduleLock = new Object();

    /**
     * True once this session armed a local schedule window that has not been cleared. Guards the
     * bare smart-charging enable so it never re-arms a stale window the firmware may still hold.
     */
    volatile boolean localScheduleStaged = false;

    /**
     * Per-zone "level before we dimmed it out", so a zoned ambient off→on round-trip preserves
     * the user's brightness. Keyed by IAL area (1=front, 2=rear). Absent → no memory yet.
     *
     * <p>Populated from BOTH directions: every non-zero level we command (in
     * {@link #applyIalBrightness}, the only tier that works with no readback) and the pre-off
     * live read (which catches a level set in the car's own UI).
     *
     * <p>Deliberately in-memory only: a stale level persisted across a reboot could fight a
     * change the user made in the OEM UI meanwhile, and the live readback is preferred whenever
     * the trim supports it.
     */
    final java.util.Map<Integer, Integer> ambientZoneLevelMemory =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** Legacy capability cache. DiLink 5 uses the HVAC trim configuration below. */
    volatile boolean seatVentFeatureProbed = false;
    volatile boolean seatVentFeatureSupported = false;

    // A second BYDAutoSettingDevice handle obtained with the REAL system context
    // (ActivityThread.getSystemContext), NOT the daemon's synthetic PermissionBypassContext.
    // Some setting-HAL writes — driver-cluster brightness among them — bind to the calling
    // package/context and SILENTLY NO-OP when invoked on a device created from the synthetic
    // context (the invoke throws nothing, so it looks like it "worked"). The same SDK call
    // moves the cluster from a normal app process. Built lazily + cached, off the shared
    // `settingDevice` so the many
    // setters that already work on it are never disturbed. null if the system context or
    // device can't be obtained (we then just keep the primary result).
    volatile Object systemCtxSettingDevice;
    volatile boolean systemCtxSettingResolved = false;

    // --- Screen power (backlight on/off) ---
    //
    // Turn the infotainment (centre) screen fully on/off. This is the SAME
    // proven mechanism the ACC-sentry daemon uses to blank the panel while
    // keeping CPU/radio alive — deliberately NOT PowerManager.goToSleep()
    // (which the car's ACC-on keep-awake logic fights, causing the panel to
    // flick back on). The probe order, verified working on this hardware, is:
    //   1. PowerManager.turnBacklightOn/turnBacklightOff(long)   — lowercase
    //   2. PowerManager.TurnBacklightOn/TurnBacklightOff(long)   — PascalCase
    //   3. BYDAutoSettingDevice.turnBacklightOn/turnBacklightOff()
    //   4. shell: settings put system screen_brightness + input keyevent
    //      224 (WAKEUP) / 223 (SLEEP)
    // First success short-circuits. Every tier is independently try/caught so
    // a missing method just falls through to the next. Returns true when any
    // tier is accepted.
    volatile Method screenBacklightLowerOn;
    volatile Method screenBacklightLowerOff;
    volatile boolean screenBacklightLowerProbed;
    volatile Method screenBacklightPascalOn;
    volatile Method screenBacklightPascalOff;
    volatile boolean screenBacklightPascalProbed;
    volatile int lastCommandedDriveMode = -1;
    volatile long lastCommandedDriveModeAtMs = 0L;
    // The live Energy axis collapses Normal and Eco to operation=1. Keep the last successfully
    // commanded base mode while that axis remains ambiguous; Sport clears it, Snow is an overlay.
    volatile int lastNormalEcoDriveMode = -1;
    volatile int lastEnergyModeEvent = -1;
    volatile int lastEnergyOperationModeEvent = -1;
    volatile int lastEnergyRoadSurfaceEvent = -1;
    volatile String lastModeDiagnosticState;
    final Object driveModeDiagnosticProbeLock = new Object();
    long lastDriveModeDiagnosticProbeAtMs;
    String lastDriveModeDiagnosticProbeState = "not-sampled";

    /** Throttle for the getDriveConfig diagnostic (1/min). */
    // volatile: read/written from both the slow BydDataPoll thread and the DriveModeEvent
    // fast-poll thread (getDriveConfigMode is now called from both). Only guards a 1/min
    // diagnostic log, so a torn read is cosmetic, but volatile keeps it consistent (same
    // rationale as lockUnlockStreak).
    volatile long lastDriveConfigLogMs = 0;
    volatile long lastEnergyDriveModeLogMs = 0;

      /** Throttle for the getEnergyMode diagnostic (1/min). Same rationale as above. */
      volatile long lastEnergyModeLogMs = 0;
      final Object daemonEnergyReconcileLock = new Object();
      java.util.concurrent.ScheduledThreadPoolExecutor daemonEnergyReconcileExecutor;
      java.util.concurrent.ScheduledFuture<?> daemonEnergyReconcileFuture;
      long daemonEnergyReconcileTicket;
      int daemonEnergyReconcileFailureCount;
      /** Guarded by {@link #daemonEnergyReconcileLock}. */
      boolean daemonEnergyReconciliationEnabled;

    /** The newest energy-mode command. A verify compares its own ticket against this to tell whether
     *  it has been superseded, and by a DIFFERENT mode or a repeat of its own. */
    final java.util.concurrent.atomic.AtomicReference<EnergyRequest> energyModeCurrent =
            new java.util.concurrent.atomic.AtomicReference<>();

    /** Serializes daemon-side HAL writes; superseded waiters skip before touching the device. */
    final Object energyModeWriteLock = new Object();
    final java.util.concurrent.atomic.AtomicLong energyDeviceResolutionSequence =
            new java.util.concurrent.atomic.AtomicLong();
    final EnergySetterLane energySetterLane = new EnergySetterLane();

    /** Monotonic source generation shared with the ordered app-process bridge. */
    final java.util.concurrent.atomic.AtomicLong lastEnergyRequestGeneration =
            new java.util.concurrent.atomic.AtomicLong();

    final class EnergySetterLane {
        private EnergySetterTask active;
        private EnergySetterTask pending;
        private boolean workerRunning;

        synchronized EnergySetterTask submit(
                EnergyRequest request,
                Object device,
                String methodName,
                int value,
                String label,
                long deviceResolutionSequence) {
            EnergySetterTask task =
                    new EnergySetterTask(
                            request,
                            device,
                            methodName,
                            value,
                            label,
                            deviceResolutionSequence,
                            device != null && device != energyDevice,
                            0,
                            false);
            replacePendingLocked(task);
            ensureWorkerLocked();
            return task;
        }

        synchronized void cancel(EnergySetterTask task) {
            task.cancel();
            if (pending == task) pending = null;
            task.complete(Boolean.FALSE);
        }

        synchronized void cancelThrough(long generation) {
            if (active != null && active.request.generation <= generation
                    && !(active.compensation
                    && active.request.generation == generation)) {
                active.cancel();
            }
            if (pending != null && pending.request.generation <= generation
                    && !(pending.compensation
                    && pending.request.generation == generation)) {
                EnergySetterTask cancelled = pending;
                pending = null;
                cancelled.cancel();
                cancelled.complete(Boolean.FALSE);
            }
        }

          synchronized boolean reconcileCancellation(
                  VehicleActuatorBridge.PublishedEnergyRequest marker) {
              if (marker == null || !marker.cancelled || !marker.rollbackPending
                      || marker.rollbackMode < 1 || marker.rollbackMode > ENERGY_MODE_KEEP
                    || marker.rollbackOwner
                    != VehicleActuatorBridge.ENERGY_ACTUATOR_DAEMON
                      || marker.compensationAttempts
                      >= VehicleActuatorBridge.MAX_ENERGY_COMPENSATION_ATTEMPTS) {
                  return false;
              }
              cancelThrough(marker.generation);
              if (hasOtherCompensationLocked(
                      null, marker.generation, marker.rollbackMode)) {
                  return true;
              }
            EnergyRequest request =
                    new EnergyRequest(marker.generation, marker.requestedMode);
            replacePendingLocked(new EnergySetterTask(
                    request,
                    energyDevice,
                    "setEnergyMode",
                    marker.rollbackMode,
                    "energy cancellation rollback ("
                            + energyModeName(marker.rollbackMode) + ")",
                    energyDeviceResolutionSequence.incrementAndGet(),
                    false,
                    0,
                      true));
              ensureWorkerLocked();
              return hasOtherCompensationLocked(
                      null, marker.generation, marker.rollbackMode);
          }

          synchronized boolean reconcileDesired(
                  VehicleActuatorBridge.PublishedEnergyRequest marker) {
              if (marker == null || marker.cancelled || marker.pending
                      || marker.mode < 1 || marker.mode > ENERGY_MODE_KEEP) {
                  return false;
              }
              if (!VehicleActuatorBridge.isEnergyActuatorOwnershipAvailable(
                      marker, VehicleActuatorBridge.ENERGY_ACTUATOR_DAEMON)) {
                  return true;
              }
              EnergyRequest request = adoptAuthoritativeEnergyRequest(marker);
              if (request == null) return false;
              cancelThrough(marker.generation - 1L);
              if (hasDesiredLocked(marker.generation, marker.mode)) return true;
              replacePendingLocked(new EnergySetterTask(
                      request,
                      energyDevice,
                      "setEnergyMode",
                      marker.mode,
                      "energy/powertrain mode (" + energyModeName(marker.mode)
                              + ") persisted reconciliation",
                      energyDeviceResolutionSequence.incrementAndGet(),
                      false,
                      1,
                      false));
              ensureWorkerLocked();
              return hasDesiredLocked(marker.generation, marker.mode);
          }

        private void drain() {
            while (true) {
                final EnergySetterTask task;
                synchronized (this) {
                    task = pending;
                    pending = null;
                    if (task == null) {
                        workerRunning = false;
                        return;
                    }
                    active = task;
                }

                boolean accepted = false;
                if (isDaemonSetterTaskCurrent(task)) {
                      if (!task.compensation) {
                          int previousMode =
                                  readEnergyModeForSetterTask(task, ENERGY_READ_TIMEOUT_MS);
                          if (previousMode == task.value) {
                              accepted = true;
                          } else if (previousMode >= 1
                                  && previousMode <= ENERGY_MODE_KEEP
                                  && VehicleActuatorBridge.beginEnergyActuation(
                                          context,
                                          task.request.generation,
                                        task.request.mode,
                                        previousMode,
                                        VehicleActuatorBridge.ENERGY_ACTUATOR_DAEMON)) {
                            task.setPreviousMode(previousMode);
                            accepted = invokeEnergyModeSetter(task);
                        } else {
                            logger.warn("setEnergyMode(" + task.value + ") generation="
                                    + task.request.generation
                                    + " skipped: pre-write mode or actuator ownership unavailable");
                        }
                          } else {
                              int currentMode =
                                      readEnergyModeForSetterTask(
                                              task, ENERGY_READ_TIMEOUT_MS);
                              if (currentMode == task.value) {
                                  task.markCompensationPreconfirmed();
                                  accepted = true;
                              } else {
                                  int claim =
                                          VehicleActuatorBridge.claimEnergyRollbackAttempt(
                                                  context,
                                                  task.request.generation,
                                                  task.value,
                                                  VehicleActuatorBridge
                                                  .ENERGY_ACTUATOR_DAEMON);
                                  task.setCompensationClaim(claim);
                                  if (claim > 0 && isDaemonSetterTaskCurrent(task)) {
                                      accepted = invokeEnergyModeSetter(task);
                                  } else {
                                      logger.warn("energy rollback generation="
                                              + task.request.generation
                                              + " was not invoked; shared compensation claim="
                                              + claim);
                                  }
                              }
                          }
                }
                boolean applied = false;
                boolean durableCompletion = false;
                boolean verifyInLane =
                        task.correctionAttempt > 0 || task.compensation;
                if (!verifyInLane) {
                    task.complete(Boolean.valueOf(accepted));
                    verifyInLane = task.callerTimedOut();
                }
                if (verifyInLane && !task.needsCompensation()) {
                    applied = awaitEnergySetterTask(
                            task, ENERGY_LOCAL_APPLY_TIMEOUT_MS);
                    if (applied) {
                        durableCompletion = task.compensation
                                ? VehicleActuatorBridge.completeEnergyRollback(
                                        context,
                                        task.request.generation,
                                        task.value)
                                : VehicleActuatorBridge.completeEnergyActuation(
                                        context,
                                        task.request.generation,
                                        task.value);
                    }
                }
                task.complete(Boolean.valueOf(accepted));

                boolean retained = false;
                if (task.compensation) {
                    if (task.compensationClaim() < 0
                            || task.wasCompensationPreconfirmed()
                            && (!applied || !durableCompletion)) {
                        task.requirePersistedReconciliation();
                    }
                    if ((!applied || !durableCompletion)
                            && task.compensationClaim() > 0) {
                        retained = retainAuthoritativeCorrection(task);
                    }
                } else if (task.needsCompensation()) {
                    retained = retainAuthoritativeCorrection(task);
                } else if (verifyInLane && (!applied || !durableCompletion)) {
                    retained = retainSameRequestCorrection(task);
                    if (!retained) retained = retainAuthoritativeCorrection(task);
                } else {
                    retained = retainAuthoritativeCorrection(task);
                }
                if (durableCompletion) {
                    notePersistedDaemonEnergyReconciliationProgress();
                }
                synchronized (this) {
                    // Atomic handoff with cancelThrough. If cancellation marked the active task
                    // before this monitor was acquired, retain its rollback here. If this block
                    // clears active first, the durable BEGIN metadata lets reconcileCancellation
                    // retain the same rollback afterward.
                    if (retained && (pending == null
                            || pending.request.generation
                            < task.request.generation)) {
                        retained = false;
                    }
                    if (!retained && task.needsCompensation()
                            && task.previousMode() >= 1
                            && task.previousMode() <= ENERGY_MODE_KEEP) {
                        VehicleActuatorBridge.PublishedEnergyRead read =
                                VehicleActuatorBridge.readPublishedEnergyState(context);
                        if (read.status
                                == VehicleActuatorBridge.EnergyReadStatus.VALID
                                && read.request != null
                                && read.request.cancelled
                                  && read.request.generation
                                  == task.request.generation
                                  && read.request.rollbackPending
                                  && !hasOtherCompensationLocked(
                                          task,
                                          read.request.generation,
                                          read.request.rollbackMode)) {
                              replacePendingLocked(new EnergySetterTask(
                                    new EnergyRequest(
                                              read.request.generation,
                                            read.request.requestedMode),
                                    task.device,
                                    "setEnergyMode",
                                    read.request.rollbackMode,
                                    "energy cancellation rollback ("
                                            + energyModeName(
                                                    read.request.rollbackMode)
                                            + ")",
                                    task.deviceResolutionSequence,
                                    task.freshDevice,
                                    0,
                                    true));
                            retained = true;
                        }
                    }
                    if (active == task) active = null;
                }
                if (task.needsPersistedReconciliation()) {
                    rearmPersistedDaemonEnergyReconciliation();
                }
            }
        }

        /**
         * A synthetic correction is not trusted on its setter return: this HAL is known to accept
         * ignored writes. Verify the physical axis and retain one fresh-handle retry when it did not
         * move, unless a real/newer request is already pending.
         */
        private boolean retainSameRequestCorrection(EnergySetterTask completed) {
            if (completed.correctionAttempt >= ENERGY_CORRECTION_MAX_ATTEMPTS) {
                logger.warn("setEnergyMode(" + completed.request.mode + ") generation="
                        + completed.request.generation
                        + " corrective retries exhausted without physical confirmation");
                return false;
            }
            if (!isDaemonSetterTaskCurrent(completed)) return false;
            EnergyRequest current = completed.request;

            long retryResolution = energyDeviceResolutionSequence.incrementAndGet();
            Object retryDevice = freshEnergyDevice();
            boolean retryFresh = retryDevice != null && retryDevice != energyDevice;
            synchronized (this) {
                if (!isDaemonSetterTaskCurrent(completed)) return false;
                if (pending != null
                        && pending.request.generation >= current.generation
                        && isAtLeastAsFresh(pending, retryFresh, retryResolution)) {
                    return false;
                }
                if (pending != null) pending.complete(Boolean.FALSE);
                pending = new EnergySetterTask(
                        current,
                        retryDevice,
                        "setEnergyMode",
                        current.mode,
                        "energy/powertrain mode (" + energyModeName(current.mode)
                                + ") corrective retry",
                        retryResolution,
                        retryFresh,
                        completed.correctionAttempt + 1,
                        completed.compensation);
                return true;
            }
        }

        private boolean retainAuthoritativeCorrection(EnergySetterTask completed) {
            VehicleActuatorBridge.PublishedEnergyRead read =
                    VehicleActuatorBridge.readPublishedEnergyState(context);
            VehicleActuatorBridge.PublishedEnergyRequest marker = read.request;
            if (read.status != VehicleActuatorBridge.EnergyReadStatus.VALID
                    || marker == null) {
                completed.requirePersistedReconciliation();
                return false;
            }
            if (marker.cancelled) {
                if (!marker.rollbackPending
                        || marker.generation < completed.request.generation
                        || marker.rollbackMode < 1
                        || marker.rollbackMode > ENERGY_MODE_KEEP
                        || marker.rollbackOwner
                        != VehicleActuatorBridge.ENERGY_ACTUATOR_DAEMON
                        || marker.compensationAttempts
                        >= VehicleActuatorBridge.MAX_ENERGY_COMPENSATION_ATTEMPTS) {
                    return false;
                  }
                  synchronized (this) {
                      if (hasOtherCompensationLocked(
                              completed,
                              marker.generation,
                              marker.rollbackMode)) {
                          return false;
                      }
                    replacePendingLocked(new EnergySetterTask(
                            new EnergyRequest(
                                    marker.generation, marker.requestedMode),
                            completed.device,
                            "setEnergyMode",
                            marker.rollbackMode,
                            "energy cancellation rollback ("
                                    + energyModeName(marker.rollbackMode) + ")",
                            completed.deviceResolutionSequence,
                            completed.freshDevice,
                            0,
                            true));
                    return true;
                }
            }
            if (marker.pending
                    || marker.generation < completed.request.generation
                    || marker.generation == completed.request.generation
                    && marker.mode == completed.value
                    && !completed.needsCompensation()) {
                return false;
            }
            EnergyRequest latest = adoptAuthoritativeEnergyRequest(marker);
            if (latest == null) return false;
            long correctionResolution =
                    energyDeviceResolutionSequence.incrementAndGet();
            Object correctionDevice = freshEnergyDevice();
            synchronized (this) {
                EnergyRequest current = energyModeCurrent.get();
                if (current != null && current.generation > latest.generation) latest = current;
                if (latest.cancelled) return false;
                boolean correctionFresh =
                        correctionDevice != null && correctionDevice != energyDevice;
                if (pending != null && pending.request.generation >= latest.generation) {
                    if (isAtLeastAsFresh(
                            pending, correctionFresh, correctionResolution)) {
                        return false;
                    }
                }
                replacePendingLocked(new EnergySetterTask(
                        latest,
                        correctionDevice,
                        "setEnergyMode",
                        latest.mode,
                        "energy/powertrain mode (" + energyModeName(latest.mode)
                                + ") corrective",
                        correctionResolution,
                        correctionFresh,
                        1,
                        false));
                return true;
              }
          }

          private boolean hasOtherCompensationLocked(
                  EnergySetterTask excluded, long generation, int mode) {
              return active != excluded && isCompensation(active, generation, mode)
                      || pending != excluded && isCompensation(pending, generation, mode);
          }

          private boolean hasDesiredLocked(long generation, int mode) {
              return isDesired(active, generation, mode)
                      || isDesired(pending, generation, mode);
          }

          private boolean isCompensation(
                  EnergySetterTask task, long generation, int mode) {
              return task != null
                      && task.compensation
                      && task.request.generation == generation
                      && task.value == mode;
          }

          private boolean isDesired(
                  EnergySetterTask task, long generation, int mode) {
              return task != null
                      && !task.compensation
                      && task.request.generation == generation
                      && task.value == mode;
          }

          private void replacePendingLocked(EnergySetterTask replacement) {
              if (pending != null && pending != replacement) {
                  pending.cancel();
                pending.complete(Boolean.FALSE);
            }
            pending = replacement;
        }

        private void ensureWorkerLocked() {
            if (workerRunning) return;
            workerRunning = true;
            try {
                Thread worker = new Thread(this::drain, "EnergyModeSetter");
                worker.setDaemon(true);
                worker.start();
            } catch (Throwable unavailable) {
                EnergySetterTask stranded = pending;
                pending = null;
                workerRunning = false;
                if (stranded != null) {
                    stranded.cancel();
                    stranded.complete(Boolean.FALSE);
                }
                logger.warn("energy setter worker could not start: "
                        + unavailable.getMessage());
            }
        }

        private boolean isAtLeastAsFresh(
                EnergySetterTask candidate, boolean freshDevice, long resolutionSequence) {
            return (candidate.freshDevice && !freshDevice)
                    || (candidate.freshDevice == freshDevice
                    && candidate.deviceResolutionSequence >= resolutionSequence);
        }
    }

    // ---- Anker: in Teilklassen weiter unten umgesetzt (Aufrufe von oben nach unten) ----
    abstract void notifyDoorStateListeners(int area, int state);
    abstract void notifyDoorLockListeners(int area, int sdkState);
    abstract void notifyLockSnapshotListeners(BydVehicleData snap);
    abstract void notifyChargingStateListeners(int previousState, int newState);
    abstract boolean isDiLink5ProducerActive();
    public abstract void startFastDynamicsPoll();
    abstract void startPolling();
    abstract void registerPlugEdgeReceiver();
    abstract Object initDevice(String className, String shortName);
    abstract Object initMultimediaDevice();
    abstract void maybeRecoverDiLink5Listeners(double speedKmh);
    abstract void recoverDiLink5Listeners(String reason, boolean force);
    abstract boolean collectAllFromScheduler(long schedulerGeneration);
    public abstract void collectAllFull();
    abstract void pushChargingEvidence(BydVehicleData built, ChargingObservationVersions observed, boolean connectionObserved, boolean typeObserved, boolean bmsObserved, boolean powerObserved);
    abstract void collectBodywork(BydVehicleData.Builder b);
    abstract void collectSpeed(BydVehicleData.Builder b);
    abstract void collectStatistic(BydVehicleData.Builder b);
    abstract void clearDevicePowerCallbackOriginLocked();
    abstract ChargingObservationVersions collectChargingOrdered(BydVehicleData.Builder b);
    abstract void collectInstrumentOrdered(BydVehicleData.Builder b, ChargingObservationVersions observed);
    abstract void collectEngineOrdered(BydVehicleData.Builder b, ChargingObservationVersions observed);
    abstract void collectOta(BydVehicleData.Builder b);
    abstract void collectGearbox(BydVehicleData.Builder b);
    abstract void collectAc(BydVehicleData.Builder b);
    abstract void collectLight(BydVehicleData.Builder b);
    abstract boolean collectCabinTemperature(BydVehicleData.Builder b);
    public abstract int readAcSetpointNow(int area);
    abstract int getLightStatus(int position);
    abstract void collectAdas(BydVehicleData.Builder b);
    abstract void collectSettings(BydVehicleData.Builder b);
    abstract void collectSocTarget(BydVehicleData.Builder b);
    abstract void collectPower(BydVehicleData.Builder b);
    abstract boolean isPhev(BydVehicleData.Builder b);
    abstract boolean isPhev(BydVehicleData snapshot);
    abstract boolean computeIsPhev();
    abstract void collectSafetyBelt(BydVehicleData.Builder b);
    abstract void notePassengerDoorStateForSeatbelt(int area, int state);
    public abstract void pollPassengerDoorStateForSeatbeltNow();
    abstract void resetPassengerSeatbeltState();
    public abstract int readDriverOccupancyNow();
    abstract void refreshDiLink5PressureUnit();
    abstract void resetDiLink5TyreFreshness();
    abstract void collectTyre(BydVehicleData.Builder b);
    public abstract void pollDoorStatesNow();
    abstract boolean isRightHandDriveForDoorMapping();
    abstract int readDoorOpenState(int area, boolean rightHandDrive);
    abstract void collectDoorLock(BydVehicleData.Builder b);
    abstract void collectSensor(BydVehicleData.Builder b);
    abstract void collectEnergy(BydVehicleData.Builder b);
    abstract void collectRadar(BydVehicleData.Builder b);
    abstract void collectStatisticExtended(BydVehicleData.Builder b);
    abstract void collectInstrumentExtended(BydVehicleData.Builder b);
    abstract void collectKeyProximity(BydVehicleData.Builder b);
    abstract void collectChargingExtended(BydVehicleData.Builder b);
    abstract void collectSteeringAngle(BydVehicleData.Builder b);
    abstract void collectBodyworkExtended(BydVehicleData.Builder b);
    abstract void collectPm25(BydVehicleData.Builder b);
    abstract void collectEngineExtended(BydVehicleData.Builder b);
    abstract void mergeCloudData(BydVehicleData.Builder b, boolean cabinTempHalSucceeded);
    abstract void registerAllListeners();
    abstract void publishPassengerOccupancySample(long sampleGeneration, int state);
    abstract void onFobUnlockEvent();
    abstract void stopEasyEntryPoll();
    abstract void publishEasyEntry(String word);
    abstract void onDoorLockCallback(String method, Object[] args);
    abstract void onDisplayCallback(String method, Object[] args);
    abstract void onEnergyCallback(Object sourceDevice, String method, Object[] args);
    abstract void onCollectDataCallback(String method, Object[] args);
    abstract void onGenericCallback(String method, Object[] args);
    abstract void publishChargingGunEdge(Object sourceDevice, long generation, long lifecycleGeneration, int gunState, long observation);
    abstract void onChargingCallback(Object sourceDevice, long generation, String method, Object[] args);
    abstract void onOtaCallback(String method, Object[] args);
    abstract void onInstrumentCallback(Object sourceDevice, long generation, String method, Object[] args);
    abstract void onLightsCallback(String method, Object[] args);
    abstract void onAdasCallback(String method, Object[] args);
    abstract void onSettingsCallback(String method, Object[] args);
    abstract void onEngineCallback(Object sourceDevice, long generation, String method, Object[] args);
    abstract int readWindowPercent(int area);
    public abstract int readWindowOpenState(int area);
    abstract void collectLockState();
    abstract void resetChargeCapVerification();
    public abstract Boolean reprobeChargeCapFromCurrentState();
    abstract int readSocTarget();
    public abstract int getAmbientLightEnabled();
    public abstract int getSteeringWheelHeatingState();
    abstract void completeDiLink5SeatMemory( int position, int location, int state, int resultCode);
    abstract int readDiLink5ChildPresenceDetection();
    abstract void completeDiLink5ChildPresence(int value);
    abstract Boolean probeDiLink5SeatVentilationSupport(int position);
    abstract void markDiLink5SeatVentilationSupported(int position);
    abstract Object ensureAdasDevice();
    abstract boolean setAndroidScreenBrightness(int percent);
    abstract Boolean invokeChargingSetter(String methodName, int arg);
    abstract boolean setDriveConfigModeInternal(int configMode);
    public abstract int getDriveConfigMode();
    abstract void resetDriveModeDiagnosticProbes();
    abstract void reconcilePersistedDaemonEnergyState();
    abstract void rearmPersistedDaemonEnergyReconciliation();
    abstract void notePersistedDaemonEnergyReconciliationProgress();
    abstract void reconcilePersistedDaemonEnergyState(long ticket, int attempt);
    abstract void cancelPersistedDaemonEnergyReconciliation(boolean shutdown);
    abstract EnergyRequest adoptAuthoritativeEnergyRequest( VehicleActuatorBridge.PublishedEnergyRequest marker);
    abstract Object freshEnergyDevice();
    abstract boolean invokeModeSetterForReadback( Object device, String methodName, int mode);
    abstract boolean isDaemonSetterTaskCurrent(EnergySetterTask task);
    abstract int readEnergyModeForSetterTask( EnergySetterTask task, long timeoutMs);
    abstract boolean awaitEnergySetterTask( EnergySetterTask task, long timeoutMs);
    abstract boolean invokeEnergyModeSetter(EnergySetterTask task);
    abstract boolean isSdkWriteSuccess(Object device, Object result, String methodName);
    abstract void publishDiLink5EnergyFeedback();
}
