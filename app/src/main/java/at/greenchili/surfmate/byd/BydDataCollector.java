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

/**
 * Universal BYD Data Collector — singleton that initializes ALL BYD device types,
 * reads initial values, registers listeners for live updates, and exposes a
 * thread-safe BydVehicleData snapshot.
 * 
 * Every device init and every method call is individually try/caught — one device
 * failing never affects others. Never crashes.
 */
public class BydDataCollector extends BydDataCollectorEnergie {

    private static final String TAG = "BydDataCollector";
    static final DaemonLogger logger = DaemonLogger.getInstance(TAG);

    /** Connected-unit BYDAutoSettingDevice.setPadRotation enum. */
    public static final int PAD_ROTATION_HORIZONTAL = 1;
    public static final int PAD_ROTATION_VERTICAL = 2;

    /** OEM panorama-view event codes used by the native camera application. */
    public static final int NATIVE_CAMERA_VIEW_FRONT = 3001;
    public static final int NATIVE_CAMERA_VIEW_REAR = 3002;
    public static final int NATIVE_CAMERA_VIEW_LEFT = 3003;
    public static final int NATIVE_CAMERA_VIEW_RIGHT = 3004;
    public static final int NATIVE_CAMERA_VIEW_FRONT_WIDE = 3006;
    public static final int NATIVE_CAMERA_VIEW_REAR_WIDE = 3007;
    public static final int NATIVE_CAMERA_VIEW_LEFT_RIGHT = 3008;
    private static BydDataCollector instance;
    private static final Object lock = new Object();
    static final int DILINK5_PRESSURE_UNIT_FEATURE_ID = 4208;
    static final long DILINK5_TYRE_MAX_AGE_MS = 15_000L;
    static final long DILINK5_TYRE_TEMPERATURE_MAX_AGE_MS = 120_000L;
    static final long DILINK5_COMMAND_CONFIRM_TIMEOUT_MS = 2_500L;

    static final class DiLink5Confirmation {
        final int slot;
        final int location;
        final int state;
        final int value;
        final java.util.concurrent.CountDownLatch done =
                new java.util.concurrent.CountDownLatch(1);
        volatile int code = Integer.MIN_VALUE;

        private DiLink5Confirmation(
                int slot, int location, int state, int value) {
            this.slot = slot;
            this.location = location;
            this.state = state;
            this.value = value;
        }

        static DiLink5Confirmation seatMemory(int slot, int state) {
            return new DiLink5Confirmation(
                    slot, 1, state, BydVehicleData.UNAVAILABLE);
        }

        static DiLink5Confirmation value(int value) {
            return new DiLink5Confirmation(
                    BydVehicleData.UNAVAILABLE,
                    BydVehicleData.UNAVAILABLE,
                    BydVehicleData.UNAVAILABLE,
                    value);
        }

        boolean matchesSeatMemory(
                int position, int location, int state) {
            return slot >= 1 && slot <= 2
                    && position == 0
                    && this.location == location
                    && this.state == state;
        }

        boolean matchesValue(int value) {
            return this.value == value;
        }

        void complete(int resultCode) {
            code = resultCode;
            done.countDown();
        }

        boolean await(long timeoutMs) {
            if (timeoutMs <= 0L) return false;
            try {
                return done.await(
                        timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }

    // Unit conversion. BYD distance and speed APIs do not share one reliable unit contract:
    // on the unit=2 firmware observed in the field, distance registers follow the imperial
    // cluster setting while BYDAutoSpeedDevice.getCurrentSpeed() remains km/h. Keep separate
    // hardware factors so a Trips display preference can never rescale vehicle speed.
    static final double MILES_TO_KM = 1.60934;

    // PHEV half-scale energy correction. FIELD-CONFIRMED (owner ground truth,
    // multiple BYD PHEVs): on EVERY PHEV the BYD HAL reports remaining battery
    // energy at HALF the true (gross-nameplate) scale — a constant ~0.497
    // fraction across pack sizes, the fingerprint of a fixed scaling artifact,
    // not real degradation (e.g. ~9.1 kWh read on an 18.3 kWh gross pack at full
    // charge; ×2 = 18.2 ≈ nameplate). This is NOT a "usable window" — every
    // remaining-energy getter (getBatteryRemainPowerEV / getRemainingBatteryPower
    // / getBatteryPowerHEV / getBatteryCapacity) is affected. We correct it ONCE,
    // at the read boundary in collectBodywork, so the single corrected remainKwh
    // flows in the true gross frame into trips, MQTT, and SOH. BEV is never
    // touched (gated on isPhevForKwh). Applied BEFORE the validation gates so a
    // gross value at full charge passes the impliedCap[10,130] check instead of
    // failing it (a half value implies ~9 kWh and would be rejected).
    static final double PHEV_ENERGY_HALF_SCALE_CORRECTION = 2.0;
    static final long PHEV_ENERGY_DIAG_INTERVAL_MS = 60_000;

    // ==================== EVENT LISTENERS ====================
    // Subscribers receive door/lock events from the typed BYD HAL listeners.
    // Use these instead of polling the snapshot when you need immediate
    // notification of state transitions (e.g. surveillance arming gates).

    /** Raw SDK door-open/close events from the bodywork HAL. */
    public interface DoorStateListener {
        /** @param area BYD area constant. @param state 0=closed,1=open per SDK. */
        void onDoorStateChanged(int area, int state);
    }

    /** Raw SDK lock events from the doorlock HAL. */
    public interface DoorLockListener {
        /** @param area BYD area constant. @param sdkState SDK semantics: INVALID=0,UNLOCK=1,LOCK=2. */
        void onDoorLockStatusChanged(int area, int sdkState);
    }

    /** Snapshot-level lock summary listener — called on every snapshot update
     *  whose lock data may have changed. Use this when you want a single
     *  cohesive view of all areas rather than per-area events. */
    public interface LockSnapshotListener {
        void onLockSnapshotUpdated(BydVehicleData snapshot);
    }

    /** Raw BMS charging-state edges from the charging HAL. Fires only on
     *  transitions (current != previous), not on every poll. State values
     *  match {@code ChargingStateData.CHARGING_BATTERY_STATE_*}. */
    public interface ChargingStateListener {
        void onChargingStateChanged(int previousState, int newState);
    }

    public void addDoorStateListener(DoorStateListener l) { if (l != null) doorStateListeners.addIfAbsent(l); }
    public void removeDoorStateListener(DoorStateListener l) { doorStateListeners.remove(l); }
    public void addDoorLockListener(DoorLockListener l) { if (l != null) doorLockListeners.addIfAbsent(l); }
    public void removeDoorLockListener(DoorLockListener l) { doorLockListeners.remove(l); }
    public void addLockSnapshotListener(LockSnapshotListener l) { if (l != null) lockSnapshotListeners.addIfAbsent(l); }
    public void removeLockSnapshotListener(LockSnapshotListener l) { lockSnapshotListeners.remove(l); }
    public void addChargingStateListener(ChargingStateListener l) { if (l != null) chargingStateListeners.addIfAbsent(l); }
    public void removeChargingStateListener(ChargingStateListener l) { chargingStateListeners.remove(l); }

    void notifyDoorStateListeners(int area, int state) {
        notePassengerDoorStateForSeatbelt(area, state);
        if (isDiLink5ProducerActive()) {
            at.greenchili.surfmate.byd.dilink5.Dilink5TelemetryBridge.publishEvent(
                    "door", area, state);
        }
        for (DoorStateListener l : doorStateListeners) {
            try { l.onDoorStateChanged(area, state); }
            catch (Exception e) { logger.debug("DoorStateListener error: " + e.getMessage()); }
        }
    }

    void notifyDoorLockListeners(int area, int sdkState) {
        if (isDiLink5ProducerActive()) {
            at.greenchili.surfmate.byd.dilink5.Dilink5TelemetryBridge.publishEvent(
                    "doorLock", area, sdkState);
        }
        for (DoorLockListener l : doorLockListeners) {
            try { l.onDoorLockStatusChanged(area, sdkState); }
            catch (Exception e) { logger.debug("DoorLockListener error: " + e.getMessage()); }
        }
    }

    void notifyLockSnapshotListeners(BydVehicleData snap) {
        for (LockSnapshotListener l : lockSnapshotListeners) {
            try { l.onLockSnapshotUpdated(snap); }
            catch (Exception e) { logger.debug("LockSnapshotListener error: " + e.getMessage()); }
        }
    }

    void notifyChargingStateListeners(int previousState, int newState) {
        for (ChargingStateListener l : chargingStateListeners) {
            try { l.onChargingStateChanged(previousState, newState); }
            catch (Exception e) { logger.debug("ChargingStateListener error: " + e.getMessage()); }
        }
    }

    private BydDataCollector() {}

    static boolean isDiLink5Vehicle() {
        return at.greenchili.surfmate.camera.dilink5.DiLink5Platform.isSelected();
    }

    public static BydDataCollector getInstance() {
        if (instance == null) {
            synchronized (lock) {
                if (instance == null) instance = new BydDataCollector();
            }
        }
        return instance;
    }

    private static final String APP_PROCESS = "at.greenchili.surfmate";
    static final long DILINK5_AUTOMATION_MAX_AGE_MS = 15_000L;
    static final long DILINK5_DYNAMIC_MAX_AGE_MS =
            CarSvcTelemetry.DUMP_TTL_MS + 1_000L;
    static final long DILINK5_INGRESS_MAX_DELAY_MS =
            DILINK5_AUTOMATION_MAX_AGE_MS;
    static final long DILINK5_LISTENER_SILENCE_MS = 8_000L;
    static final long DILINK5_LISTENER_RECOVERY_INTERVAL_MS = 30_000L;
    static final long[] DILINK5_STARTUP_LISTENER_REFRESH_MS = {
        12_000L, 35_000L
    };

    static boolean isMainAppProcess() {
        return APP_PROCESS.equals(android.app.Application.getProcessName());
    }

    static boolean isDiLink5ProducerProcess() {
        return isDiLink5Vehicle() && isMainAppProcess();
    }

    static boolean isDiLink5DaemonProcess() {
        return isDiLink5Vehicle() && !isMainAppProcess();
    }

    boolean isDiLink5ProducerActive() {
        return diLink5ProducerActive && isDiLink5ProducerProcess();
    }

    /**
     * Reconcile the app-process DI5 producer with the persisted diagnostics mode.
     * Safe to call repeatedly after startup or a live mode change.
     */
    public static synchronized void syncDiLink5Producer(Context context) {
        if (!isMainAppProcess()) return;
        at.greenchili.surfmate.config.UnifiedConfigManager.forceReload();
        BydDataCollector collector = getInstance();
        Context appContext = context != null && context.getApplicationContext() != null
                ? context.getApplicationContext() : context;
        boolean freshStart = !collector.diLink5ProducerActive;
        for (int attempt = 0; attempt < 2; attempt++) {
            if (!isDiLink5Vehicle()) {
                if (collector.diLink5ProducerActive) collector.stop();
                at.greenchili.surfmate.byd.dilink5.Dilink5TelemetryBridge.stop();
                return;
            }
            if (appContext != null
                    && at.greenchili.surfmate.byd.dilink5.Dilink5SdkInjector.ensure(appContext)) {
                Boolean accOn =
                        at.greenchili.surfmate.monitor.AccMonitor.probeDiLink5AccOn(appContext);
                collector.setAccState(accOn == null || accOn);
                collector.init(appContext);
                boolean retryStartup = collector.availableDevices.isEmpty()
                        || (freshStart && !collector.unavailableDevices.isEmpty());
                if (!retryStartup || attempt > 0) {
                    if (collector.availableDevices.isEmpty()) {
                        logger.warn("DI5 telemetry initialized without SDK devices");
                    }
                    return;
                }
            }
            if (collector.diLink5ProducerActive) collector.stop();
            if (attempt == 0) {
                logger.warn("DI5 telemetry startup incomplete; retrying once");
                SystemClock.sleep(1500L);
            }
        }
        logger.warn("DI5 telemetry SDK unavailable in app process");
    }

    public static void updateDiLink5ProducerAccState(boolean accOn) {
        if (isDiLink5ProducerProcess() && instance != null) {
            instance.setAccState(accOn);
        }
    }

    public static void stopDiLink5Producer() {
        if (instance != null && instance.diLink5ProducerActive
                && isMainAppProcess()) {
            instance.stop();
        }
    }

    /** Get the latest vehicle data snapshot. Thread-safe. */
    public BydVehicleData getData() {
        BydVehicleData current = snapshot.get();
        return isDiLink5BridgeConsumer()
                && !isDiLink5AutomationSnapshotFresh(
                        SystemClock.elapsedRealtime(),
                        diLink5BridgeReceivedAtElapsedMs)
                ? clearStaleDiLink5VehicleFields(current) : current;
    }

    /** Atomic gear/timestamp pair from the app-process DiLink5 telemetry bridge. */
    public static final class DiLink5GearObservation {
        public final int gear;
        public final long observedAtElapsedMs;

        DiLink5GearObservation(int gear, long observedAtElapsedMs) {
            this.gear = gear;
            this.observedAtElapsedMs = observedAtElapsedMs;
        }
    }

    static final class CounterCallbackReservation {
        final long observation;
        final long lifecycleGeneration;
        final String source;
        final double raw;
        final long observedAtMs;
        volatile boolean settledByTerminal;

        CounterCallbackReservation(long observation, long lifecycleGeneration,
                                   String source, double raw, long observedAtMs) {
            this.observation = observation;
            this.lifecycleGeneration = lifecycleGeneration;
            this.source = source;
            this.raw = raw;
            this.observedAtMs = observedAtMs;
        }
    }

    static final class CounterReservationBatch {
        boolean hasCapacity;
        double capacityKwh = Double.NaN;
        long capacityAtMs;
        long capacityObservation;
        boolean hasExternal;
        double externalKwh = Double.NaN;
        long externalAtMs;
        long externalObservation;

        void include(CounterCallbackReservation reservation) {
            if (ChargeSourceClassifier.SRC_CAPACITY.equals(reservation.source)) {
                if (!hasCapacity || reservation.observation > capacityObservation) {
                    capacityKwh = reservation.raw;
                    capacityAtMs = reservation.observedAtMs;
                    capacityObservation = reservation.observation;
                }
                hasCapacity = true;
            } else if (ChargeSourceClassifier.SRC_EXTERNAL.equals(reservation.source)) {
                if (!hasExternal || reservation.observation > externalObservation) {
                    externalKwh = reservation.raw;
                    externalAtMs = reservation.observedAtMs;
                    externalObservation = reservation.observation;
                }
                hasExternal = true;
            }
        }
    }

    /**
     * Orders charging observations by when their hardware read or callback dispatch begins, not by
     * when a callback eventually acquires {@link #chargingEdgePublishLock}.
     */
    static final class ChargingObservationOrder {
        private final java.util.concurrent.atomic.AtomicLong sequence =
                new java.util.concurrent.atomic.AtomicLong();
        private final java.util.ArrayList<CounterCallbackReservation> counterReservations =
                new java.util.ArrayList<>();
        private long latestBms;
        private long latestGun;

        long begin() {
            return sequence.incrementAndGet();
        }

        synchronized CounterCallbackReservation reserveCounterCallback(
                long lifecycleGeneration, String source, double raw) {
            CounterCallbackReservation reservation = new CounterCallbackReservation(
                    sequence.incrementAndGet(), lifecycleGeneration, source, raw,
                    System.currentTimeMillis());
            counterReservations.add(reservation);
            return reservation;
        }

        synchronized void completeCounterCallback(CounterCallbackReservation reservation) {
            if (reservation == null || reservation.settledByTerminal) return;
            counterReservations.remove(reservation);
        }

        synchronized CounterReservationBatch settleCounterCallbacks(
                long terminalObservation, long lifecycleGeneration, boolean account) {
            CounterReservationBatch batch = new CounterReservationBatch();
            java.util.Iterator<CounterCallbackReservation> iterator =
                    counterReservations.iterator();
            while (iterator.hasNext()) {
                CounterCallbackReservation reservation = iterator.next();
                if (reservation.lifecycleGeneration != lifecycleGeneration
                        || reservation.observation > terminalObservation) {
                    continue;
                }
                reservation.settledByTerminal = true;
                if (account) batch.include(reservation);
                iterator.remove();
            }
            return batch;
        }

        synchronized void discardCounterCallbacks() {
            for (CounterCallbackReservation reservation : counterReservations) {
                reservation.settledByTerminal = true;
            }
            counterReservations.clear();
        }

        synchronized void recordBmsPoll(long observation) {
            if (observation > latestBms) latestBms = observation;
        }

        synchronized void recordGunPoll(long observation) {
            if (observation > latestGun) latestGun = observation;
        }

        synchronized boolean claimBmsCallback(long observation) {
            if (observation < latestBms) return false;
            latestBms = observation;
            return true;
        }

        synchronized boolean claimGunCallback(long observation) {
            if (observation < latestGun) return false;
            latestGun = observation;
            return true;
        }

        synchronized long latestBms() {
            return latestBms;
        }

        synchronized long latestGun() {
            return latestGun;
        }
    }

    static final class ChargingObservationVersions {
        final long bms;
        final long gun;
        final long bmsObservation;
        final long gunObservation;
        final long type;
        final long capacity;
        final long devicePower;
        final long rateClear;
        long externalPower;
        long enginePower;
        boolean externalPowerObserved;
        boolean enginePowerObserved;
        final boolean connectionObserved;
        final boolean typeObserved;
        final Boolean powerIsCharging;
        final boolean bmsObserved;
        final int observedBmsState;
        final boolean terminalRateBarrier;
        ChargingObservationVersions(long bms, long gun,
                                    long bmsObservation, long gunObservation,
                                    long type,
                                    long capacity, long devicePower, long rateClear,
                                    boolean connectionObserved,
                                    boolean typeObserved,
                                    Boolean powerIsCharging,
                                    boolean bmsObserved,
                                    int observedBmsState,
                                    boolean terminalRateBarrier) {
            this.bms = bms;
            this.gun = gun;
            this.bmsObservation = bmsObservation;
            this.gunObservation = gunObservation;
            this.type = type;
            this.capacity = capacity;
            this.devicePower = devicePower;
            this.rateClear = rateClear;
            this.connectionObserved = connectionObserved;
            this.typeObserved = typeObserved;
            this.powerIsCharging = powerIsCharging;
            this.bmsObserved = bmsObserved;
            this.observedBmsState = observedBmsState;
            this.terminalRateBarrier = terminalRateBarrier;
        }
    }

    static final class ChargingPollEvidence {
        boolean connectionObserved;
        boolean typeObserved;
        Boolean powerIsCharging;
        boolean bmsObserved;
        int observedBmsState = BydVehicleData.UNAVAILABLE;
        long bmsObservation;
        long gunObservation;
        boolean terminalCapacityObserved;
    }

    static final class ChargingCapacityReading {
        final double kwh;
        final String source;

        ChargingCapacityReading(double kwh, String source) {
            this.kwh = kwh;
            this.source = source;
        }

        boolean isValid() {
            return Double.isFinite(kwh)
                    && kwh >= 0.0
                    && kwh <= CHARGING_CAPACITY_MAX_KWH;
        }
    }

    /** Framework-declared range of the per-session charged-energy counter. */
    public static final double CHARGING_CAPACITY_MAX_KWH = 131.07;

    static final class ChargingPowerReading {
        final double raw;
        final String getter;

        ChargingPowerReading(double raw, String getter) {
            this.raw = raw;
            this.getter = getter;
        }

        boolean answered() {
            return getter != null;
        }
    }
    /**
     * Upper bound on a RAW charging-rate reading whose unit is not yet known, in raw units.
     *
     * <p>500 kW is the resolved-rate ceiling, but a raw reading may be in hectowatts — so the same
     * physical rate arrives as a number 100x larger. Bounding the raw value at 500 therefore discarded
     * every hectowatt reading above 5 kW, including ordinary three-phase AC (raw 700 = 7.0 kW), before
     * {@link at.greenchili.surfmate.monitor.ChargeRateResolver} could calibrate it. The resolved figure is
     * still bounded at 500 kW downstream, so widening here cannot let an implausible rate through.
     */
    static final double RAW_RATE_ENVELOPE_MAX = 500.0 * 100.0;
    /** Must match VehicleDataMonitor's resolver key for InstrumentDevice.getChargePower(). */
    static final String SRC_PACK_SIDE_DIRECT = "__packSideDirect";

    static final long POLL_INTERVAL_MS = 5000; // 5 seconds when ACC on
    static final long POLL_INTERVAL_PARKED_MS = 90000; // 90 seconds when ACC off — listener callbacks keep the snapshot fresh between polls

    // ==================== RoadSense fast dynamics poll ====================
    // RoadSense needs brake/accel/gear event-aligned to ~200 ms jolts (R-PERF-4),
    // but the main 5 s poll is far too coarse and we must NOT speed the whole poll
    // up (battery/SDK load) just for one consumer. So we expose an OPT-IN, narrowly
    // scoped fast poll that reads ONLY the four signals RoadSense uses
    // (brake %, accel %, gear, speed) via the device handles the collector already
    // holds, and publishes them to a SEPARATE lightweight atomic — never touching
    // the main snapshot, so no other consumer's freshness/values change. Started by
    // RoadSenseController only while RoadSense is ENABLED and the regime is DRIVING;
    // stopped otherwise. Zero cost when RoadSense is off.

    /** Immutable fast-dynamics tuple — only the fields RoadSense rejection needs. */
    public static final class FastDynamics {
        public final double speedKmh;
        public final int accelPercent;
        public final int brakePercent;
        public final int gearMode;
        public final long timestamp;
        FastDynamics(double speedKmh, int accelPercent, int brakePercent, int gearMode, long timestamp) {
            this.speedKmh = speedKmh; this.accelPercent = accelPercent;
            this.brakePercent = brakePercent; this.gearMode = gearMode; this.timestamp = timestamp;
        }
    }
    /** Fast-poll cadence: 250 ms ≈ event-aligned for ~200 ms jolts without hammering
     *  the SDK (4 Hz on three cheap getters, vs the 5 s full poll). */
    static final long FAST_POLL_INTERVAL_MS = 250;

    // ── Blind-spot / lane-change / cross-traffic warning reads ───────────────
    // Packed bits identify the warning family and side; -1 = ADAS unavailable.
    public static final int BS_LEFT_BIT = 0x1;
    public static final int BS_RIGHT_BIT = 0x2;
    public static final int RCTA_LEFT_BIT = 0x4;
    public static final int RCTA_RIGHT_BIT = 0x8;
    public static final int DOW_LEFT_BIT = 0x10;
    public static final int DOW_RIGHT_BIT = 0x20;

    // The per-side alert IDs. FL/FR are level-encoded; the rest are counters.
    static final int[] BS_LEVEL_IDS_LEFT = { BydFeatureIds.ADAS_FL_BLIND_SPOT_ALARM };
    static final int[] BS_LEVEL_IDS_RIGHT = { BydFeatureIds.ADAS_FR_BLIND_SPOT_ALARM };
    static final int[] BS_COUNTER_IDS_LEFT = { BydFeatureIds.ADAS_LCA_WARNING_LEFT };
    static final int[] BS_COUNTER_IDS_RIGHT = { BydFeatureIds.ADAS_LCA_WARNING_RIGHT };
    static final int[] RCTA_COUNTER_IDS_LEFT = { BydFeatureIds.ADAS_RCTA_WARNING_LEFT };
    static final int[] RCTA_COUNTER_IDS_RIGHT = { BydFeatureIds.ADAS_RCTA_WARNING_RIGHT };
    static final int[] DOW_COUNTER_IDS_LEFT = { BydFeatureIds.ADAS_DOW_WARN_LEFT };
    static final int[] DOW_COUNTER_IDS_RIGHT = { BydFeatureIds.ADAS_DOW_WARN_RIGHT };

    /** Feature ids the ADAS listener subscribes to. SLW is included so the
     *  pre-existing speed-limit-warning event keeps arriving unchanged. */
    static final int[] ADAS_EVENT_FILTER = {
        BydFeatureIds.ADAS_SLW_FUNC_SWITCH_STATE,
        BydFeatureIds.ADAS_FL_BLIND_SPOT_ALARM,
        BydFeatureIds.ADAS_FR_BLIND_SPOT_ALARM,
        BydFeatureIds.ADAS_LCA_WARNING_LEFT,
        BydFeatureIds.ADAS_LCA_WARNING_RIGHT,
        BydFeatureIds.ADAS_RCTA_WARNING_LEFT,
        BydFeatureIds.ADAS_RCTA_WARNING_RIGHT,
        BydFeatureIds.ADAS_DOW_WARN_LEFT,
        BydFeatureIds.ADAS_DOW_WARN_RIGHT,
    };

    /** How far a blind-spot counter must fall below its retained peak to be read as
     *  a firmware reset/wrap rather than a stale out-of-order reading. Warning
     *  counters advance one step per event, so a drop of more than a few steps
     *  cannot be ordering noise. */
    static final int COUNTER_RESET_DROP = 4;

    /** 0.1.16.1: Frist für das Echo der Sitzheizung (Setting-Rail meist < 200 ms, großzügig wegen Weckens). */
    static final long SITZ_ECHO_MS = 1_500L;

    /** 0.1.18: Echo-Fristen Fenster bzw. Heckklappe (Fenster ~4–6 s Fahrweg, Heckklappe zu ~6–10 s). */
    public static final long FENSTER_ECHO_MS = 10_000L;
    public static final long HECKKLAPPE_AUF_ECHO_MS = 10_000L;
    public static final long HECKKLAPPE_ZU_ECHO_MS = 20_000L;

    /** Echo-Ergebnis: bestätigt. */
    public static final int ECHO_OK = 1;
    /** Echo-Ergebnis: Wert lesbar, aber nicht binnen der Frist erreicht. */
    public static final int ECHO_AUS = 0;
    /** Echo-Ergebnis: nicht lesbar (Getter fehlt / Sentinel) – keine Aussage. */
    public static final int ECHO_UNBEKANNT = -1;
    static final long MIN_COLLECT_INTERVAL_MS = 5000; // 5 seconds

    /**
     * Threshold below which a post-ACC-OFF engine-power reading is treated
     * as plausible "current flowing into pack" (plug-in charging) rather
     * than ECU residue. Values more positive than this (above the deadband)
     * are rejected when accIsOn==false because the ICE cannot be running
     * with the key removed — those readings are stale/noisy.
     */
    static final double ENGINE_POWER_CHARGING_DEADBAND = 0.3;

    /**
     * How long an engine-power value (from either collectEngine read or the generic-event
     * listener) is honoured by the poll path before it is cleared as stale.
     *
     * <p>Deliberately ALIGNED to {@code ChargingDetector.ENGINE_POWER_FRESHNESS_MS} (15 s) rather
     * than to the poll interval. A longer TTL here was self-defeating: it kept the value non-NaN
     * for up to 24 five-second polls while the detector — which stamps freshness on any non-NaN
     * push — re-armed it each time, exactly reproducing the phantom this clear exists to remove
     * for anything in the 15-120 s band. Keeping a value only while its consumer would still call
     * it fresh means the two cannot disagree. The age itself now travels in
     * {@code BydVehicleData.enginePowerAtMs}, so no separate per-writer marker is needed.
     */
    static final long ENGINE_POWER_LIVE_TTL_MS = 15_000L;
    /**
     * Matches VehicleDataMonitor's charging-power freshness bound. A poll may preserve the original
     * callback observation inside this window, but must never re-stamp it as a new hardware read.
     */
    static final long DEVICE_POWER_CALLBACK_MAX_AGE_MS = 120_000L;
    /** Maximum age/skew for the moving-rate proof that can reopen a connected FINISHED taper. */
    static final long POST_FINISHED_RATE_PROOF_FRESHNESS_MS = 15_000L;

    // ── Overlay beam demand ──────────────────────────────────────────────
    // Set by whichever recording flow currently burns in the LOW_BEAM/HIGH_BEAM
    // telemetry fields (see OverlayBitmapRenderer). Keyed so set/clear is
    // idempotent across the pano / surveillance / OEM flows without start-stop
    // pairing. Empty map => no overlay wants beams, and the light poll falls
    // back to being automation-gated exactly as before.
    static final java.util.Set<String> beamDemand =
        java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * A raw total-distance register at or above this is being reported in 0.1 units rather
     * than whole ones — no production odometer legitimately reaches 1,000,000.
     */
    public static final double RAW_TOTAL_MILEAGE_FINE_THRESHOLD = 1_000_000.0;

    enum CounterObservationRoute {
        NONE,
        DATABASE_ONLY,
        SCALE_AND_DATABASE
    }

    /** Sink for a validated charging-source value. */
    interface ChargeSourceSink { void accept(double value); }

    // BYDAutoLightDevice.getLightStatus() light-TYPE constants, per the SDK javadoc's
    // constant-values table. Named here (rather than inlined as bare ints) because the two
    // callers — collectLight's snapshot path and readBeamNow's fast automation path — MUST
    // agree; they previously each carried their own off-by-one copy of the numbering.
    static final int LIGHT_TYPE_LOW_BEAM   = 2;
    static final int LIGHT_TYPE_HIGH_BEAM  = 3;
    static final int LIGHT_TYPE_FRONT_FOG  = 6;
    static final int LIGHT_TYPE_REAR_FOG   = 7;

    // ── AC temperature SETPOINT (the dial), distinct from the measured cabin temp ────

    /** {@code getTemprature(area)} areas — MAIN=1 / DEPUTY=2 are the driver / passenger dials. */
    public static final int AC_TEMP_AREA_DRIVER = 1;
    public static final int AC_TEMP_AREA_PASSENGER = 2;
    /** {@code getTemperatureUnit()}: 0 = Fahrenheit, non-zero = Celsius (proven against the OEM implementation). */
    public static final int TEMP_UNIT_FAHRENHEIT = 0;
    /** Setpoint clamps per display unit — the SDK's own documented dial ranges. */
    public static final int AC_SETPOINT_MIN_C = 17, AC_SETPOINT_MAX_C = 33;
    public static final int AC_SETPOINT_MIN_F = 64, AC_SETPOINT_MAX_F = 91;
    /** {@code AC_TEMP_INVALID} — the setpoint API's documented "no value" return. */
    static final int AC_TEMP_INVALID = 0;
    
    /**
     * Force-update a BYD device singleton's internal context field.
     * BYD singletons store context from the first getInstance() call.
     * If another daemon initialized it first with a null/stale context, methods NPE.
     */
    /**
     * PHEV detection. getEnergyType is unreliable — observed returning 1 on
     * both BEV and PHEV firmwares, so we cannot trust it as the discriminator.
     * Primary signal: live fuel HAL values. If both getFuelPercentageValue
     * and getFuelDrivingRangeValue return BMS-unavailable sentinels, the
     * vehicle has no fuel system → BEV. Otherwise (real fuel readings, OR
     * we haven't been able to probe yet) treat as PHEV/HEV.
     *
     * Cached after first successful probe to avoid hammering reflection.
     */
    static final int DRIVETRAIN_UNKNOWN = 0;
    static final int DRIVETRAIN_BEV = 1;
    static final int DRIVETRAIN_PHEV = 2;
    static final long DRIVETRAIN_REPROBE_MS = 60_000;

    /**
     * Upper bound for a believable petrol range, in km. The SDK's field can carry
     * up to 4095, but no BYD PHEV tank goes remotely that far — a value in the
     * upper hundreds is already a sensor rail, not a range. 1200 km leaves ample
     * headroom over the ~1000 km best case for a full tank plus a full battery.
     */
    static final int MAX_PLAUSIBLE_FUEL_RANGE_KM = 1200;

    // Seatbelt raw values that are NOT a real belt state — SDK failure/unavailable
    // codes. Matches the OEM firmware's FAILURE_STATUS_CODES set exactly. These are RAW
    // 32-bit negatives, so sanitizeSeatbelt tests them BEFORE the &0xFFFF mask (see the
    // ORDER MATTERS note there); a raw read equal to any of these — or masked to 2
    // (INVALID) — is dropped to "unknown" rather than mis-reported as buckled/unbuckled.
    static final java.util.Set<Integer> SEATBELT_FAILURE_CODES = new java.util.HashSet<>(
            java.util.Arrays.asList(-2147482647, -2147482648, -2147482645, -2147482646,
                    -10011, Integer.MIN_VALUE, -1, -10013));

    static final int SEATBELT_AREA_FRONT_PASSENGER = 2;
    static final int BODYWORK_AREA_FRONT_PASSENGER = 2;

    // Debounce thresholds for two safety-adjacent, on-device-unverified inferences in
    // readSeatbeltPair: (1) the driver INVALID(2)→unbuckled best-effort mapping and (2) the
    // passenger confirmed-empty occupancy gate. Both require N consecutive matching reads
    // before acting, so a SINGLE transient/spurious read can't publish (or suppress) a belt
    // edge. N=2 is the minimum that still surfaces a genuinely sustained state within one extra
    // poll tick (≤1s on the fast poll).
    static final int DRIVER_INVALID_UNBUCKLE_STREAK = 2;
    static final int PASSENGER_EMPTY_STREAK = 2;

    // Very-short-lived memo of the last readSeatbeltPair result, so the several callers that can
    // run within one poll tick share ONE set of HAL reads.
    //
    // Two reasons, the second being the important one:
    //  1. Cost — with both a seatbelt rule and a driver-occupancy rule enabled, the 500ms poller
    //     called readSeatbeltPair twice per tick (pollSeatbelts, then again inside
    //     readDriverOccupancyNow) = 3 wasted HAL reads/tick, paid 24/7 because this poller is
    //     deliberately not ACC-gated (parked entry/exit is its whole purpose).
    //  2. Correctness — the two de-glitch streaks above advance once per CALL, so that second
    //     call made a "2 consecutive reads" debounce complete in ONE tick. The debounce interval
    //     silently depended on which rules the user had enabled. Sharing one read per tick makes
    //     it exactly N ticks in every configuration.
    //
    // TTL is far below the 500ms fast-poll period, so a fresh tick always re-reads; it only
    // collapses calls made back-to-back within the same tick.
    static final long SEATBELT_PAIR_MEMO_TTL_MS = 100;
    /** Sentinel stored in the memo to mean "the read returned null", so a memoized null is not
     *  mistaken for "nothing memoized yet". Never handed to a caller. */
    static final int[] EMPTY_SEATBELT_PAIR = new int[0];
    static final long GURT_LOG_MIN_MS = 30_000L, GURT_LOG_HERZSCHLAG_MS = 30L * 60_000L;

    /**
     * Seat areas for {@code getPassengerStatus(area)} — SAFETY_BELT_PASSENGER_* in the SDK.
     * These are NOT the SAFETY_BELT_AREA_* values used by {@code getSafetyBeltStatus}: the belt
     * set is MAIN=1, DEPUTY=2, SECOND_ROW L/R/MID=3/4/5, while this set is DEPUTY=1,
     * SECOND_ROW L=2, R=3, MID=4 — and has NO main-seat entry. Passing a belt area here reads a
     * different seat: the old value of 2 asked for the second-row LEFT seat, not the front
     * passenger, so the front-passenger occupancy gate and the published occupant events were
     * both keyed to the wrong seat.
     *
     * <p>AUTHORITATIVE, do not "hedge" this: the bundled SDK javadoc
     * ({@code doc/constant-values.html}) states {@code SAFETY_BELT_PASSENGER_DEPUTY = 1} and
     * {@code SAFETY_BELT_PASSENGER_SECOND_ROW_SEAT_LEFT = 2}. The reference app agrees — its
     * {@code getOmsFeatureId} uses a PUBLIC-API convention (1=driver, 2=passenger) that
     * {@code mapPassengerArea} resolves to HAL index 1 for the passenger, and that same
     * {@code mapPassengerArea} is otherwise used as a BIT INDEX into {@code REMINDER_MASK},
     * NOT as a {@code getPassengerStatus} area. So there is no competing HAL numbering, and
     * probing area 2 as a "fallback" would read the SECOND-ROW LEFT seat — reintroducing
     * exactly the wrong-seat bug described above.
     */
    static final int OCCUPANT_AREA_FRONT_PASSENGER = 1;   // SAFETY_BELT_PASSENGER_DEPUTY

    // One-shot dead-sensor diagnostic for the front-passenger occupancy getter. On some trims
    // getPassengerStatus(1) returns Integer.MIN_VALUE on EVERY call (2026-08 field log: 274/274
    // reads invalid), which silently disables the occupant{seat:passenger} automation event AND
    // the passenger-belt occupancy gate — the user just sees "seat occupancy doesn't work" with
    // nothing in the log naming the cause. After a sustained run of invalid reads, say so once,
    // with the automation-facing consequence spelled out. A later real 0/1 resets the streak
    // (but not the once-only flag — one line per process is enough).
    static final int OCCUPANCY_DEAD_SENSOR_STREAK = 60; // ≈30s at the 500ms fast poll

    /**
     * Bit index into {@code SAFETYBELT_REMINDER_MASK} for the driver/main seat.
     *
     * <p>This is the ONLY route to a driver-seat signal. {@code getPassengerStatus}'s area set
     * has no main-seat entry (see {@link #OCCUPANT_AREA_FRONT_PASSENGER}), but the reminder mask
     * is BIT-indexed and does carry the driver — which is why the reference app feeds
     * {@code mapPassengerArea} into {@code (mask >> bitIndex) & 1} rather than into a
     * {@code getPassengerStatus} call. Do not confuse these numbers with either area set.
     */
    static final int REMINDER_BIT_DRIVER = 0;
    static final int REMINDER_BIT_PASSENGER = 1;

    // kPa numeric thresholds — now USER-CONFIGURABLE per axle via the tyres
    // section of the unified config (Notifications screen → Tyre pressure
    // limits). The shipped defaults still mirror the vehicle-control.js corner
    // colouring (PSI = kPa * 0.1450377): warn below ~34 PSI / above ~45 PSI,
    // critical below ~22 PSI (deflated). These are the SAFETY NET for firmwares
    // whose getTyrePressureState enum stays stuck at 0 even when a tyre is
    // clearly low — the exact case the old enum-only notifier missed.
    //
    // Read fresh per evaluation pass (see evaluateTyreAlarms) so a limit the
    // user just saved applies to the very next poll without a daemon restart.
    // Corner index order is [FL, FR, RL, RR], so 0/1 are the front axle.
    // These mirror the UnifiedConfigManager defaults and are the fallback used
    // when the config is unreadable.
    static final int TYRE_LOW_DEFAULT_KPA =
            at.greenchili.surfmate.config.UnifiedConfigManager.TYRE_LOW_DEFAULT_KPA;
    static final int TYRE_HIGH_DEFAULT_KPA =
            at.greenchili.surfmate.config.UnifiedConfigManager.TYRE_HIGH_DEFAULT_KPA;
    static final int TYRE_CRITICAL_LOW_DEFAULT_KPA =
            at.greenchili.surfmate.config.UnifiedConfigManager.TYRE_CRITICAL_LOW_DEFAULT_KPA;
    // Consecutive-read debounce so a single transient kPa sample (hard cornering,
    // temperature spike) can't fire, and a single blip can't re-arm.
    static final int TYRE_ALARM_FIRE_STREAK = 2;
    static final int TYRE_ALARM_REARM_STREAK = 2;
    // How many consecutive invalid-kPa reads before kPa is considered a DEAD
    // channel (vs. a transient dropout). Above this, a proven-live enum's 0 is
    // allowed to re-arm the latch again. Kept comfortably above the dropout
    // lengths seen in practice so a brief signal gap can't re-enable enum re-arm
    // and re-fire a persisting alarm, while a genuinely dead kPa channel still
    // recovers its ability to re-arm within a few polls.
    static final int TYRE_KPA_DEAD_STREAK = 4;

    // Per-wheel temperature poll: candidate (device, method, slot-mapping)
    // tuples, in priority order. Each candidate names a getter on either
    // tyreDevice or instrumentDevice plus a per-corner slot map, because the
    // two HALs use DIFFERENT wheel-index conventions:
    //   tyreDevice.getTyreXxx(int):       1=LF, 2=RF, 3=LR, 4=RR
    //   instrumentDevice.getWheelTemperature(int): 1=RF, 2=RR, 3=LF, 4=LR
    // Cache layout is fixed at [FL=0, FR=1, RL=2, RR=3]; each candidate's
    // slotForCacheIdx[i] gives the int to pass for cache slot i.
    //
    // On the first poll we look up each via reflection; from then on we go
    // straight to the surviving method (or short-circuit if none exist on
    // this firmware). This means a sensor that wakes up later still gets a
    // chance to report — we only lock out based on method-existence, not on
    // whether a value was in range.
    private static final int DEV_TYRE = 0;
    static final int DEV_INSTRUMENT = 1;
    static final class TyreTempCandidate {
        final int deviceKind;
        final String methodName;
        final int[] slotForCacheIdx; // index by [FL=0, FR=1, RL=2, RR=3]
        TyreTempCandidate(int deviceKind, String methodName, int[] slotForCacheIdx) {
            this.deviceKind = deviceKind;
            this.methodName = methodName;
            this.slotForCacheIdx = slotForCacheIdx;
        }
    }
    private static final int[] TYRE_DEVICE_SLOTS       = {1, 2, 3, 4}; // identity
    private static final int[] INSTRUMENT_DEVICE_SLOTS = {3, 1, 4, 2}; // FL=slot3, FR=slot1, RL=slot4, RR=slot2
    static final TyreTempCandidate[] TYRE_TEMP_CANDIDATES = {
            // Instrument-side first: confirmed to return real per-corner °C
            // on firmwares where every tyreDevice candidate returns null.
            new TyreTempCandidate(DEV_INSTRUMENT, "getWheelTemperature",     INSTRUMENT_DEVICE_SLOTS),
            // tyreDevice fallbacks — order preserves prior behaviour.
            new TyreTempCandidate(DEV_TYRE,       "getTyreBatteryValue",      TYRE_DEVICE_SLOTS),
            new TyreTempCandidate(DEV_TYRE,       "getTyreTemperatureValue",  TYRE_DEVICE_SLOTS),
            new TyreTempCandidate(DEV_TYRE,       "getTyreTemperature",       TYRE_DEVICE_SLOTS),
            new TyreTempCandidate(DEV_TYRE,       "getTyreTemperatureState",  TYRE_DEVICE_SLOTS),
    };
    // null = not resolved yet (first cycle still running),
    // != null and != NO_TYRE_TEMP_GETTER = the resolved Method,
    // == NO_TYRE_TEMP_GETTER sentinel = no candidate exists on this firmware.
    static final java.lang.reflect.Method NO_TYRE_TEMP_GETTER;
    static {
        java.lang.reflect.Method m = null;
        try { m = Object.class.getDeclaredMethod("toString"); }
        catch (NoSuchMethodException e) { /* impossible */ }
        NO_TYRE_TEMP_GETTER = m;
    }
    static final int TYRE_TEMP_OUT_OF_RANGE_THRESHOLD = 5; // after 5 bad reads, try next
    static final int MAX_UNKNOWN_TYRE_IDS = 32;
    static final long DOOR_DRIVE_SIDE_CACHE_MS = 1000L;
    // Timing verified on a BYD Seal (DiLink 3.0): a real easy-entry retract runs about
    // 1.9 s with no gap between samples above ~95 ms, so three unchanged 200 ms reads
    // after motion clear it with margin.
    static final long EASY_ENTRY_POLL_INTERVAL_MS = 200;
    /** Consecutive unchanged reads AFTER motion has started before declaring "settled". */
    static final int EASY_ENTRY_STATIONARY_SAMPLES = 3;
    /** Displacement from the pre-motion baseline required to call it real motion, not noise. */
    static final double EASY_ENTRY_MOTION_THRESHOLD = 2.0;
    /**
     * Extra margin AFTER the stationary-samples threshold, before actually publishing settled.
     *
     * <p>Measured on the car with 1500 ms here (2026-10-05):
     * easy entry stopped at 14:12:43.2 and the seat did not start towards the driver's position
     * until 48.5. The stationary samples above already confirm the seat has stopped (3 x 200 ms),
     * so 1.5 s on top was pure wait; 300 ms keeps a small margin for the BYD seat controller to
     * finish its own easy-entry sequence before a new target is sent.
     */
    static final long EASY_ENTRY_SETTLE_EXTRA_DELAY_MS = 300;
    /** Disarm quietly if nothing ever settles (e.g. the door was never opened). */
    static final long EASY_ENTRY_ARM_WINDOW_MS = 30_000;

    // Device-type argument for the STATISTIC family's get(deviceType, featureId) overload.
    // 1014 per the OEM app's own SOH read (its second-tier attempt).
    static final int STATISTIC_DEVICE_TYPE = 1014;
    static final int MAX_UNKNOWN_ENGINE_IDS = 32;

    // ---- Lüfter eine Stufe ± (Upstream OverDrive #373, MIT, Copyright (c) Yash Srivastava and
    // OverDrive contributors; für Panoptes angepasst: testbare Kernlogik, nur lokaler HAL-Weg).

    /** Fan levels a write accepts — the same 1..7 band {@link #setAcFanLevel} enforces. */
    public static final int AC_FAN_LEVEL_MIN = 1, AC_FAN_LEVEL_MAX = 7;

    /** AC_CTRL_MODE_SET values from the DiLink 3.0 OEM control implementation. */
    static final int AC_CTRLMODE_AUTO = 0;
    static final int AC_CTRLMODE_MANUAL = 1;
    /** Attribute the control-mode write to the UI key, matching a panel press. */
    static final int AC_CTRL_SOURCE_UI_KEY = 0;

    /** Four-position exterior-light selector values used by the instrument controller. */
    public static final int HEADLIGHT_MODE_OFF = 1;
    public static final int HEADLIGHT_MODE_AUTO = 2;
    public static final int HEADLIGHT_MODE_PARKING = 3;
    public static final int HEADLIGHT_MODE_LOW_BEAM = 4;

    // --- Door lock state ---

    /** Driver's-door lock states from {@code BYDAutoOtaDevice.getLFDoorLockState}. */
    public static final int DOOR_STATE_INVALID = 0;
    public static final int DOOR_STATE_UNLOCK = 1;
    public static final int DOOR_STATE_LOCK = 2;

    // --- Charging ---
    // The smart-charging schedule lives in BYD cloud, not the HAL. The Seal HAL
    // exposes setChargeStop*/getChargeStop* methods that look like they should
    // work but: getChargeStopSupportConfig=0, getters return 0xFFFF, setters
    // silently return success-but-no-op. See feedback_byd_hal_unreliable_signals.
    // All schedule reads/writes go through BydCloudClient smart-charging
    // endpoints in VehicleControlApiHandler / VehicleCommandRouter.

    // Generic charge limit and PHEV SOC hold are distinct controls.
    //
    // Generic charge limit uses BYDAutoChargingDevice
    // setChargeStopCapacityState (target %) and setChargeStopSwitchState
    // (master on/off). Some Seal trims accept these writes without applying
    // them, so every write requires matching readback before the control is
    // exposed as supported.
    //
    // SOC hold uses setSOCTarget + setSocSaveSwitch and is intentionally
    // available only through the explicit SOC-hold commands below. It controls
    // PHEV driving behavior, not the generic charge-stop cutoff.
    //
    // The smart-charging SCHEDULE (distinct from the cap) lives in BYD cloud,
    // not the HAL — see BydCloudClient smart-charging endpoints.

    public static final int SOC_TARGET_MIN = 15;      // SET_DR_SOC_TARGET_MIN
    public static final int SOC_TARGET_MAX = 70;      // SET_DR_SOC_TARGET_MAX
    static final int SOC_TARGET_FLOOR_DEFAULT = SOC_TARGET_MIN;
    static final int SOC_TARGET_FLOOR_ALT = 25; // when getSOCConfig()==2

    /**
     * Final state sampled while a combined charge-cap write still owns the transaction lock.
     * The HAL exposes independent capacity and switch setters, so a rejected second setter must
     * be reported as a partial application instead of hiding a capacity change that took effect.
     */
    public static final class ChargeCapUpdateResult {
        public final boolean fullyApplied;
        public final int capacityPercent;
        public final int enabledState;

        ChargeCapUpdateResult(boolean fullyApplied, int capacityPercent, int enabledState) {
            this.fullyApplied = fullyApplied;
            this.capacityPercent = capacityPercent;
            this.enabledState = enabledState;
        }

        public boolean partiallyApplied(int requestedPercent, boolean requestedEnabled) {
            return !fullyApplied
                    && (capacityPercent == requestedPercent
                    || enabledState == (requestedEnabled ? 1 : 0));
        }
    }

    // OEM ElectricLimit state values: 1=6 A, 2=8 A, 3=10 A, 4=16 A, 5=maximum.
    public static final int AC_CHARGE_CURRENT_6A = 1;
    public static final int AC_CHARGE_CURRENT_8A = 2;
    public static final int AC_CHARGE_CURRENT_10A = 3;
    public static final int AC_CHARGE_CURRENT_16A = 4;
    public static final int AC_CHARGE_CURRENT_MAX = 5;

    /** One coherent capability/readback sample for the current-limit API and UI. */
    public static final class AcChargingCurrentLimitStatus {
        public final Boolean supported;
        public final boolean available;
        public final int configState;
        public final int state;

        AcChargingCurrentLimitStatus(
                Boolean supported, boolean available, int configState, int state) {
            this.supported = supported;
            this.available = available;
            this.configState = configState;
            this.state = state;
        }
    }

    // ===== Local smart-charge schedule (fallback when BYD cloud is unavailable) =====
    //
    // Cloud (/control/smartCharge/*) stays the primary path — see
    // VehicleCommandRouter.ChargeScheduleCommand, which is CLOUD_FIRST. These SDK
    // legs run only when the cloud leg is unavailable or fails, so a schedule can
    // still be set from an offline / account-less head unit.
    //
    // Technique: the charging-schedule time family is written GROUPED via
    // set(int[], BYDAutoEventValue) and then the timing-enable flag is written.
    // This is the sequence the OD Charge companion app uses, and every write here
    // was confirmed accepted (result 0) live on a Sealion 6 DM-i. The per-id
    // set(deviceType, id, value) form is silently dropped on this trim, so it is
    // deliberately NOT used. Effectiveness of a local *time-window* schedule is
    // best-effort and trim-dependent: the verify below only confirms the writes
    // were accepted and reads back the schedule state for diagnostics.

    static final int[] SCHEDULE_START_IDS = {
            BydFeatureIds.CHARGING_SCHEDULE_START_TIME_YEAR_SET,
            BydFeatureIds.CHARGING_SCHEDULE_START_TIME_MONTH_SET,
            BydFeatureIds.CHARGING_SCHEDULE_START_TIME_DAY_SET,
            BydFeatureIds.CHARGING_SCHEDULE_START_TIME_HOUR_SET,
            BydFeatureIds.CHARGING_SCHEDULE_START_TIME_MINUTE_SET };
    static final int[] SCHEDULE_END_IDS = {
            BydFeatureIds.CHARGING_SCHEDULE_END_TIME_YEAR_SET,
            BydFeatureIds.CHARGING_SCHEDULE_END_TIME_MONTH_SET,
            BydFeatureIds.CHARGING_SCHEDULE_END_TIME_DAY_SET,
            BydFeatureIds.CHARGING_SCHEDULE_END_TIME_HOUR_SET,
            BydFeatureIds.CHARGING_SCHEDULE_END_TIME_MINUTE_SET };
    static final int[] APPOINTMENT_START_IDS = {
            BydFeatureIds.CHARGING_APPOINTMENT_START_TIME_YEAR_SET,
            BydFeatureIds.CHARGING_APPOINTMENT_START_TIME_MONTH_SET,
            BydFeatureIds.CHARGING_APPOINTMENT_START_TIME_DAY_SET,
            BydFeatureIds.CHARGING_APPOINTMENT_START_TIME_HOUR_SET,
            BydFeatureIds.CHARGING_APPOINTMENT_START_TIME_MINUTE_SET };
    static final int[] APPOINTMENT_END_IDS = {
            BydFeatureIds.CHARGING_APPOINTMENT_END_TIME_YEAR_SET,
            BydFeatureIds.CHARGING_APPOINTMENT_END_TIME_MONTH_SET,
            BydFeatureIds.CHARGING_APPOINTMENT_END_TIME_DAY_SET,
            BydFeatureIds.CHARGING_APPOINTMENT_END_TIME_HOUR_SET,
            BydFeatureIds.CHARGING_APPOINTMENT_END_TIME_MINUTE_SET };

    /** Far-future "unset" window {year, month, day, hour, minute} the OEM uses to blank a plan. */
    static final int[] SCHEDULE_SENTINEL_FIELDS = { 2127, 15, 0, 31, 63 };

    // setSocSaveSwitch modes. 1 and 2 are two DISTINCT hold modes, not a boolean — reference app
    // the OEM uses 1 for its city preset and 2 for its long-distance preset.
    // The previous code hardcoded `enabled ? 1 : 0`, so mode 2 was unreachable.
    //
    // What each mode MEANS follows from the target the OEM pairs with it, and it is the opposite
    // of what "city/long-distance" suggests to an English reader:
    //   mode 1 ← setSOCTarget(FLOOR)          → let the pack DEPLETE to the floor (urban EV driving)
    //   mode 2 ← setSOCTarget(min(SOC, 50))   → HOLD the charge you have now (save it for later)
    // The AT_FLOOR / AT_CURRENT names encode the behaviour rather than the OEM's city /
    // long-distance labels, which read backwards in English. The wire values are unchanged, and
    // automations/keymaps store option WORDS, so no stored config depends on these names.
    public static final int SOC_HOLD_MODE_OFF = 0;
    public static final int SOC_HOLD_MODE_AT_FLOOR = 1;
    public static final int SOC_HOLD_MODE_AT_CURRENT = 2;

    /** Ceiling the OEM applies to a hold-at-current target. Not the API max (70) — see applySocHoldAtCurrent. */
    static final int SOC_HOLD_AT_CURRENT_MAX = 50;

    // Tri-state capability-probe results. A probe that cannot answer is INDETERMINATE, which is
    // NOT the same as "unsupported": callers must fail OPEN on it and must not cache it, or one
    // transient miss disables a feature for the whole daemon lifetime (the seat-ventilation bug).
    static final int FEATURE_SUPPORTED = 1;
    static final int FEATURE_UNSUPPORTED = 0;
    static final int FEATURE_INDETERMINATE = -1;

    // ── ADAS feature writes ──────────────────────────────────────────────────
    // All ADAS feature-id writes target the ADAS device (BYDAutoADASDevice), NOT the
    // setting device. The orphaned setters below originally wrote to settingDevice,
    // which is why they were silent no-ops. A generic helper keeps them consistent and
    // guards the null device. Feature ids + on/off values are per the OEM SDK; verify
    // on-car via GET /api/vehicle/adas before trusting on any given trim.

    /** Fully-qualified ADAS device class — shared by init and the on-demand re-acquire. */
    static final String ADAS_DEVICE_CLASS = "android.hardware.bydauto.adas.BYDAutoADASDevice";

    // Wireless-charging pads. Two independent pads on trims that have them; a single pad
    // otherwise (the global setWirelessCharging above still drives that case).
    public static final int WIRELESS_PAD_LEFT = 0;
    public static final int WIRELESS_PAD_RIGHT = 1;

    enum WirelessPrimaryOutcome {
        ACCEPTED,
        REJECTED,
        ABSENT,
        ERROR
    }

    static final long DRIVE_MODE_APPLY_TIMEOUT_MS = 1500L;
    static final long DRIVE_MODE_APPLY_POLL_MS = 50L;

    // Short optimistic echo while the HAL settles. It must expire so a later physical/manual
    // mode change cannot be hidden for the rest of the process lifetime.
    static final long DRIVE_MODE_COMMAND_ECHO_MS = 3000L;
    static final long DRIVE_MODE_DIAGNOSTIC_PROBE_INTERVAL_MS = 1000L;
    // Connected CanFD Energy readback properties from BYDAutoFeatureIds; diagnostics only.
    static final int DIAG_ENERGY_OPERATION_MODE = 0x2120000e;
    static final int DIAG_ENERGY_OPERATION_MODE_SECONDARY = 0x3420001c;
    static final int DIAG_ENERGY_OPERATION_MODE_EV = 0x3420001e;
    static final int DIAG_SETTING_TARGET_DRIVING_MODE_LEGACY = 0x000ae2ac;

      static final int DAEMON_ENERGY_RECONCILE_MAX_ATTEMPTS = 6;
      static final long DAEMON_ENERGY_RECONCILE_BASE_DELAY_MS = 250L;
      static final long DAEMON_ENERGY_RECONCILE_MAX_DELAY_MS = 4000L;

    /** One energy-mode command: its sequence number and the mode it asked for, published together
     *  so a pending verify can never see one without the other. */
    static final class EnergyRequest {
        final long generation; final int mode;
        volatile boolean cancelled;
        EnergyRequest(long generation, int mode) { this.generation = generation; this.mode = mode; }
    }

    static final long ENERGY_APP_APPLY_TIMEOUT_MS = 1500L;
    static final long ENERGY_LOCAL_APPLY_TIMEOUT_MS = 500L;
    static final long ENERGY_APPLY_POLL_MS = 50L;
    static final long ENERGY_DEVICE_LOOKUP_TIMEOUT_MS = 500L;
    static final long ENERGY_SETTER_TIMEOUT_MS = 500L;
    static final long ENERGY_READ_TIMEOUT_MS = 200L;
    static final int ENERGY_CORRECTION_MAX_ATTEMPTS = 2;
    static final java.util.concurrent.ExecutorService ENERGY_DEVICE_LOOKUP_EXECUTOR =
            newEnergyHalExecutor("EnergyDeviceLookup");
    static final java.util.concurrent.ExecutorService ENERGY_DIRECT_SET_EXECUTOR =
            newEnergyHalExecutor("EnergyModeDirectSet");
    static final java.util.concurrent.ExecutorService ENERGY_READ_EXECUTOR =
            newEnergyHalExecutor("EnergyModeRead");
    static final java.util.concurrent.atomic.AtomicBoolean ENERGY_LOOKUP_STALLED =
            new java.util.concurrent.atomic.AtomicBoolean();
    static final java.util.concurrent.atomic.AtomicBoolean ENERGY_DIRECT_SET_STALLED =
            new java.util.concurrent.atomic.AtomicBoolean();
    static final java.util.concurrent.atomic.AtomicBoolean ENERGY_READ_STALLED =
            new java.util.concurrent.atomic.AtomicBoolean();

    static final class EnergySetterOutcome {
        final boolean accepted;
        final boolean verificationHandedOff;

        EnergySetterOutcome(boolean accepted, boolean verificationHandedOff) {
            this.accepted = accepted;
            this.verificationHandedOff = verificationHandedOff;
        }
    }

    boolean invokeEnergyModeSetter(EnergySetterTask task) {
        if (task.device == null) {
            logger.warn(task.methodName + ": device unavailable — "
                    + task.label + " cannot be set");
            return false;
        }
        if (!isDiLink5Vehicle()) {
            final Method method;
            try {
                method = task.device.getClass().getMethod(
                        task.methodName, int.class);
            } catch (NoSuchMethodException absent) {
                logger.warn(task.methodName + ": method not present on "
                        + task.device.getClass().getSimpleName() + " — "
                        + task.label + " has no local SDK write path on this build");
                return false;
            } catch (Throwable failed) {
                logger.warn(task.methodName + ": lookup failed: "
                        + failed.getMessage());
                return false;
            }
            try {
                Object result = task.invoke(this, method, task.device);
                if (result == EnergySetterTask.INVOCATION_SKIPPED) return false;
                return isSdkWriteSuccess(
                        task.device, result, task.methodName);
            } catch (Throwable failed) {
                logger.warn(task.methodName + "(" + task.value + ") failed: "
                        + failed.getMessage());
                return false;
            }
        }
        try {
            Object result = task.invokeRaw(this, task.device);
            if (result == EnergySetterTask.INVOCATION_SKIPPED) return false;
            int code = result instanceof Number
                    ? ((Number) result).intValue() : Integer.MIN_VALUE;
            logger.info(task.methodName + " mode=" + task.value
                    + " feature=" + BydFeatureIds.ENERGY_MODE_SET
                    + " raw=" + VehicleActuatorBridge.rawEnergyModeValue(task.value)
                    + " return=" + code);
            return code >= 0;
        } catch (Throwable failed) {
            logger.warn(task.methodName + "(" + task.value + ") failed: "
                    + failed.getMessage());
            return false;
        }
    }

    static final class EnergySetterTask {
        static final Object INVOCATION_SKIPPED = new Object();
        final EnergyRequest request;
        final Object device;
        final String methodName;
        final int value;
        final String label;
        final long deviceResolutionSequence;
        final boolean freshDevice;
        final int correctionAttempt;
        final boolean compensation;
        final java.util.concurrent.CountDownLatch done =
                new java.util.concurrent.CountDownLatch(1);
        private final java.util.concurrent.locks.ReentrantLock invocationGate =
                new java.util.concurrent.locks.ReentrantLock();
        private volatile boolean cancelled;
        private volatile boolean actuationStarted;
        private volatile boolean compensationRequired;
        private volatile boolean persistedReconciliationRequired;
        private volatile int previousMode = BydVehicleData.UNAVAILABLE;
        private volatile int compensationClaim = Integer.MIN_VALUE;
        private volatile boolean compensationPreconfirmed;
        private Boolean result;
        private boolean completed;
        private boolean callerTimedOut;

        EnergySetterTask(
                EnergyRequest request,
                Object device,
                String methodName,
                int value,
                String label,
                long deviceResolutionSequence,
                boolean freshDevice,
                int correctionAttempt,
                boolean compensation) {
            this.request = request;
            this.device = device;
            this.methodName = methodName;
            this.value = value;
            this.label = label;
            this.deviceResolutionSequence = deviceResolutionSequence;
            this.freshDevice = freshDevice;
            this.correctionAttempt = correctionAttempt;
            this.compensation = compensation;
        }

        Boolean await(long timeoutMs) {
            try {
                if (!done.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                    synchronized (this) {
                        if (completed) return result;
                        callerTimedOut = true;
                        return null;
                    }
                }
                synchronized (this) {
                    return result;
                }
            } catch (InterruptedException interrupted) {
                cancel();
                Thread.currentThread().interrupt();
                return null;
            }
        }

        synchronized boolean callerTimedOut() {
            return callerTimedOut;
        }

        void setPreviousMode(int mode) {
            previousMode = mode;
        }

        int previousMode() {
            return previousMode;
        }

        boolean needsCompensation() {
            return compensationRequired;
        }

        void setCompensationClaim(int claim) {
            compensationClaim = claim;
        }

        int compensationClaim() {
            return compensationClaim;
        }

        void markCompensationPreconfirmed() {
            compensationClaim = 0;
            compensationPreconfirmed = true;
        }

        boolean wasCompensationPreconfirmed() {
            return compensationPreconfirmed;
        }

        void requirePersistedReconciliation() {
            persistedReconciliationRequired = true;
        }

        boolean needsPersistedReconciliation() {
            return persistedReconciliationRequired;
        }

        Object invoke(
                BydDataCollector owner, Method method, Object target)
                throws Exception {
            invocationGate.lock();
            try {
                if (cancelled || !owner.isDaemonSetterTaskCurrent(this)) {
                    return INVOCATION_SKIPPED;
                }
                actuationStarted = true;
                Object value = method.invoke(target, this.value);
                if (cancelled || !owner.isDaemonSetterTaskCurrent(this)) {
                    if (!compensation) compensationRequired = true;
                }
                return value;
            } finally {
                invocationGate.unlock();
            }
        }

        Object invokeRaw(BydDataCollector owner, Object target) {
            invocationGate.lock();
            try {
                if (cancelled || !owner.isDaemonSetterTaskCurrent(this)) {
                    return INVOCATION_SKIPPED;
                }
                actuationStarted = true;
                Object value = Integer.valueOf(
                        VehicleActuatorBridge.writeEnergyModeRaw(
                                target, this.value));
                if (cancelled || !owner.isDaemonSetterTaskCurrent(this)) {
                    if (!compensation) compensationRequired = true;
                }
                return value;
            } finally {
                invocationGate.unlock();
            }
        }

        void cancel() {
            if (invocationGate.tryLock()) {
                try {
                    cancelled = true;
                    if (actuationStarted && !compensation) {
                        compensationRequired = true;
                    }
                } finally {
                    invocationGate.unlock();
                }
                return;
            }
            cancelled = true;
            if (!compensation) compensationRequired = true;
        }

        synchronized void complete(Boolean value) {
            if (completed) return;
            completed = true;
            result = value;
            done.countDown();
        }
    }

    // BYDAutoEnergyDevice energy-mode enum, from the OFFICIAL SDK constants (and the
    // onEnergyModeChanged javadoc: Stop / Electric / Fuel / Force EV / HEV). Only EV and HEV
    // were previously representable, so a car sitting in any other mode published NO
    // powertrain state at all and no powertrain automation could match it.
    public static final int ENERGY_MODE_STOP = 0;
    public static final int ENERGY_MODE_EV = 1;
    public static final int ENERGY_MODE_FORCE_EV = 2;
    public static final int ENERGY_MODE_HEV = 3;
    public static final int ENERGY_MODE_FUEL = 4;
    public static final int ENERGY_MODE_KEEP = 5;

    // Per-device cache of the resolved <FAMILY>_COMMAND_SUCCESS constant value, so
    // we reflect it once per device class rather than on every write.
    static final java.util.concurrent.ConcurrentHashMap<Class<?>, Integer> COMMAND_SUCCESS_CACHE =
            new java.util.concurrent.ConcurrentHashMap<>();
    static final int COMMAND_SUCCESS_UNKNOWN = Integer.MIN_VALUE;
}
