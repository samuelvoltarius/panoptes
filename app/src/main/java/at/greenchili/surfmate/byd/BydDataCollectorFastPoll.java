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
 * Teil von {@link BydDataCollector}: Schneller Fahrdynamik-Takt für RoadSense, Sofort-Lesungen, Stopp, Geräte-Init.
 *
 * <p>Q-5 (0.1.43.41): Die frühere Riesendatei ist nur aufgeteilt, nicht umgebaut. Die Kette
 * {@code BydDataCollectorBasis} → Teilklassen → {@code BydDataCollector} ist ein einziges Objekt;
 * Zustand liegt in der Basis, statische Felder und Typen im Kern. Keine Logik hier ändern,
 * ohne die Codekarte (Abschnitt byd/) zu lesen.
 */
public abstract class BydDataCollectorFastPoll extends BydDataCollectorStart {

    BydDataCollectorFastPoll() {}


    static boolean useDiLink5FastRefresh(
            boolean producerActive, boolean schedulerRunning) {
        return producerActive && schedulerRunning;
    }

    /**
     * Latest RoadSense fast-dynamics tuple, or null if the fast poll isn't running
     * (RoadSense disabled / not driving). Consumers must treat null as "use the main
     * snapshot instead". Lock-free.
     */
    public FastDynamics getFastDynamics() {
        return fastDynamics.get();
    }

    /**
     * Current vehicle speed in km/h for the cluster speed badge — self-contained, so
     * it does NOT depend on RoadSense's {@link #startFastDynamicsPoll() fast poll}
     * being active (that poll only runs while RoadSense is enabled + driving).
     *
     * <p>This is a SINGLE live SDK read of {@code getCurrentSpeed}, scaled ONLY by the
     * HARDWARE-detected unit factor ({@link #speedHwFactor} from {@code getMileageUnit}).
     * It is NEVER scaled by {@link #distanceToKmFactor} when that has been driven by the
     * app's km/mi DISPLAY preference, because the app preference is fundamentally
     * AMBIGUOUS about the raw unit — "user picked mi" could mean "my cluster reads
     * miles" OR "my cluster reads km but I want mph shown", and those are
     * indistinguishable. Only hardware detection knows the true raw unit.
     *
     * <p>So:
     * <ul>
     *   <li>hardware unit detected ({@link #hwUnitDetected}) → scale by
     *       {@link #speedHwFactor} → TRUE km/h; the overlay then applies the single
     *       display km↔mph conversion.</li>
     *   <li>hardware unit NOT detected (getMileageUnit failed / returned garbage) →
     *       the raw unit is genuinely UNKNOWN, so return {@link Double#NaN} → the badge
     *       shows "--". Assuming km would read ~1.6× LOW on a real miles cluster, and
     *       the app preference can't disambiguate it — a blank speedometer is safer than
     *       a confidently-wrong one (matches this collector's "-- over a wrong number"
     *       philosophy).</li>
     * </ul>
     * The cached {@code fastDynamics}/{@code snapshot} values are deliberately NOT used
     * as a fallback (they are pre-scaled by the possibly-overridden
     * {@link #distanceToKmFactor}, so they can be unit-contaminated). A transient SDK
     * miss therefore returns NaN → the badge shows "--" for that ~500 ms tick and
     * self-corrects. NaN is also returned when the trim has no speed device / SDK
     * unavailable / ACC off. Lock-free; safe from the overlay's 2 Hz thread.
     */
    public double readCurrentSpeedKmh() {
        if (isDiLink5BridgeConsumer()) {
            BydVehicleData bridge = diLink5DynamicFallback();
            if (bridge != null && Double.isFinite(bridge.speedKmh)) {
                return bridge.speedKmh;
            }
        }
        if (isDiLink5Vehicle()) {
            int carSvc = CarSvcTelemetry.INSTANCE.currentResolvedSpeedKmh();
            if (carSvc >= 0) return carSvc;
            BydVehicleData fallback = diLink5DynamicFallback();
            return fallback != null ? fallback.speedKmh : Double.NaN;
        }
        // Only a HARDWARE-detected unit is trustworthy for the raw value. Without it the
        // unit is unknown → NaN ("--"), never a guess (km would be ~1.6× low on a miles
        // cluster; the app preference can't disambiguate the raw unit).
        if (!isDiLink5Vehicle() && !hwUnitDetected) return Double.NaN;
        try {
            double speed = readSdkSpeedKmh();
            if (!Double.isNaN(speed)) return speed;
        } catch (Throwable ignored) {}
        if (isDiLink5Vehicle()) {
            BydVehicleData bridge = diLink5DynamicFallback();
            if (bridge != null) return bridge.speedKmh;
        }
        return Double.NaN;
    }

    /**
     * Start the narrowly-scoped fast dynamics poll (idempotent). Reads ONLY
     * brake/accel/gear/speed from the already-resolved device handles. Safe to call
     * from any thread; a no-op if already running or if the speed device isn't
     * available on this trim.
     */
    public synchronized void startFastDynamicsPoll() {
        if (fastPollScheduler != null) return;       // already running
        if (isDiLink5BridgeConsumer()) return;
        if (speedDevice == null && gearboxDevice == null && !isDiLink5Vehicle()) return;
        fastPollScheduler = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "RoadSenseFastPoll");
            t.setDaemon(true);
            return t;
        });
        final long[] tick = {0L};
        fastPollScheduler.scheduleWithFixedDelay(() -> {
            try {
                if (isDiLink5Vehicle() && !isDiLink5ProducerActive()) return;
                if (isDiLink5ProducerActive()) {
                    BydVehicleData current = snapshot.get();
                    if (current == null) return;
                    if (diLink5WakeRecoveryRequested.getAndSet(false)) {
                        recoverDiLink5Listeners("ACC wake", true);
                    }

                    BydVehicleData base = accIsOn
                            ? current : clearStaleDiLink5DrivingFields(current);
                    BydVehicleData.Builder next = base.toBuilder();
                    boolean changed = base != current;

                    double speedKmh = Double.NaN;
                    int accel = BydVehicleData.UNAVAILABLE;
                    int brake = BydVehicleData.UNAVAILABLE;
                    int gear = BydVehicleData.UNAVAILABLE;
                    int steering = BydVehicleData.UNAVAILABLE;
                    if (accIsOn) {
                        long accGeneration = pollSchedulerGeneration.get();
                        CarSvcTelemetry.DynamicObservation dynamics =
                                CarSvcTelemetry.INSTANCE.currentDynamics();
                        long dynamicsNow = SystemClock.elapsedRealtime();
                        long observedAt = dynamics != null
                                ? observedAtFromAge(
                                        dynamicsNow, dynamics.ageMs)
                                : 0L;
                        if (dynamics != null
                                && isDiLink5DynamicObservationFresh(
                                        dynamicsNow, observedAt)) {
                            speedKmh = dynamics.speedKmh >= 0
                                    ? dynamics.speedKmh : Double.NaN;
                            accel = dynamics.accelPercent;
                            brake = dynamics.brakePercent;
                            gear = dynamics.gear;
                            diLink5DynamicsObservedAtElapsedMs = observedAt;
                        } else {
                            diLink5DynamicsObservedAtElapsedMs = 0L;
                        }
                        maybeRecoverDiLink5Listeners(speedKmh);
                        steering = readSteeringNow();
                        if (!accIsOn
                                || accGeneration
                                        != pollSchedulerGeneration.get()) {
                            return;
                        }
                        double observedSpeed = Double.isFinite(speedKmh)
                                ? speedKmh : Double.NaN;
                        if (Double.compare(observedSpeed, base.speedKmh) != 0) {
                            next.speedKmh(observedSpeed);
                            changed = true;
                        }
                        if (accel != base.accelPercent) {
                            next.accelPercent(accel);
                            changed = true;
                        }
                        if (brake != base.brakePercent) {
                            next.brakePercent(brake);
                            changed = true;
                        }
                        if (gear != base.gearMode) {
                            next.gearMode(gear);
                            changed = true;
                        }
                        double observedSteering =
                                steering != BydVehicleData.UNAVAILABLE
                                        ? steering : Double.NaN;
                        if (Double.compare(observedSteering,
                                base.steeringAngleDegrees) != 0) {
                            next.steeringAngleDegrees(observedSteering);
                            changed = true;
                        }
                    }

                    int turn = readTurnNow();
                    int lightKnownMask = base.lightKnownMask()
                            & ~BydVehicleData.LIGHT_KNOWN_TURN_HAZARD;
                    if (turn >= 0) {
                        lightKnownMask |=
                                BydVehicleData.LIGHT_KNOWN_TURN_HAZARD;
                        int left = (turn & 0x1) != 0 ? 1 : 0;
                        int right = (turn & 0x2) != 0 ? 1 : 0;
                        boolean hazard = turn == 0x3;
                        if (left != base.leftTurnState) {
                            next.leftTurnState(left);
                            changed = true;
                        }
                        if (right != base.rightTurnState) {
                            next.rightTurnState(right);
                            changed = true;
                        }
                        if (hazard != base.hazard) {
                            next.hazard(hazard);
                            changed = true;
                        }
                    }
                    if (lightKnownMask != base.lightKnownMask()) {
                        next.lightKnownMask(lightKnownMask);
                        changed = true;
                    }

                    BydVehicleData published = changed
                            ? publishNonChargingSnapshot(next.build()) : base;
                    long currentTick = ++tick[0];
                    if (!changed && (currentTick & 0xfL) == 0L) {
                        publishAutomationSnapshot(published);
                    }
                    if (accIsOn) {
                        fastDynamics.set(new FastDynamics(
                                published.speedKmh,
                                published.accelPercent,
                                published.brakePercent,
                                published.gearMode,
                                System.currentTimeMillis()));
                    } else {
                        fastDynamics.set(null);
                    }
                    if ((currentTick & 0x3L) == 0L) {
                        pollDoorStatesNow();
                        publishDiLink5EnergyFeedback();
                        collectLockState();
                        refreshDiLink5AutomationSnapshot();
                        publishDiLink5FallbackEvents();
                    }
                    return;
                }

                double speedKmh = Double.NaN;
                int accel = BydVehicleData.UNAVAILABLE;
                int brake = BydVehicleData.UNAVAILABLE;
                int gear = BydVehicleData.UNAVAILABLE;
                if (isDiLink5Vehicle()) {
                    speedKmh = readSpeedNowKmh();
                    accel = readAccelNow();
                    brake = readBrakeNow();
                    gear = readGearNow();
                } else if (speedDevice != null) {
                    speedKmh = readSdkSpeedKmh();
                    accel = normalizePedalPercent(BydDeviceHelper.callGetter(
                            speedDevice, "getAccelerateDeepness"));
                    brake = normalizePedalPercent(BydDeviceHelper.callGetter(
                            speedDevice, "getBrakeDeepness"));
                }
                if (!isDiLink5Vehicle() && gearboxDevice != null) {
                    Object g = BydDeviceHelper.callGetter(gearboxDevice, "getGearboxAutoModeType");
                    if (g instanceof Number) gear = ((Number) g).intValue();
                }
                // Fall back to the last main-snapshot value for any field the fast
                // read couldn't get, so a momentary SDK miss doesn't blank a signal.
                BydVehicleData snap = snapshot.get();
                if (Double.isNaN(speedKmh) && snap != null) speedKmh = snap.speedKmh;
                if (accel == BydVehicleData.UNAVAILABLE && snap != null) accel = snap.accelPercent;
                if (brake == BydVehicleData.UNAVAILABLE && snap != null) brake = snap.brakePercent;
                if (gear == BydVehicleData.UNAVAILABLE && snap != null) gear = snap.gearMode;
                fastDynamics.set(new FastDynamics(speedKmh, accel, brake, gear, System.currentTimeMillis()));
            } catch (Throwable t) {
                logger.debug("Fast dynamics poll error: " + t.getMessage());
            }
        }, 0, FAST_POLL_INTERVAL_MS, java.util.concurrent.TimeUnit.MILLISECONDS);
        if (isDiLink5ProducerActive()) {
            for (long delayMs : DILINK5_STARTUP_LISTENER_REFRESH_MS) {
                fastPollScheduler.schedule(
                        () -> recoverDiLink5Listeners("startup verification", true),
                        delayMs,
                        java.util.concurrent.TimeUnit.MILLISECONDS);
            }
        }
        logger.info("RoadSense fast dynamics poll started (" + FAST_POLL_INTERVAL_MS + "ms)");
    }

    private void publishDiLink5FallbackEvents() {
        if (readDriverOccupancyNow() == 1) {
            at.greenchili.surfmate.byd.dilink5.Dilink5TelemetryBridge.publishEvent(
                    "occupantDriver", 0, 1);
        }
        int warnings = readAdasWarningsNow();
        if (warnings > 0) {
            at.greenchili.surfmate.byd.dilink5.Dilink5TelemetryBridge.publishEvent(
                    "adas", 0, warnings);
        }
    }

    /**
     * Refresh the fields whose daemon-side automation pollers normally read straight from the SDK.
     * DI5 keeps those handles in the app process, so the existing one-second producer heartbeat
     * performs the same reads and republishes one coherent snapshot. Legacy modes never enter here.
     */
    private synchronized void refreshDiLink5AutomationSnapshot() {
        if (!isDiLink5ProducerActive()) return;
        synchronized (chargingEdgePublishLock) {
            BydVehicleData current = snapshot.get();
            if (current == null || !isDiLink5ProducerActive()) return;
            BydVehicleData.Builder next = current.toBuilder();
            collectAc(next);
            collectSettings(next);
            collectLight(next);
            collectSafetyBelt(next);
            if (accIsOn) collectEnergy(next);

            next.autoWiperState(BydVehicleData.UNAVAILABLE);
            next.wiperState(BydVehicleData.UNAVAILABLE);
            int autoWiper = readAutoWiperNow();
            if (autoWiper != BydVehicleData.UNAVAILABLE) {
                next.autoWiperState(autoWiper);
            }
            int wiperActive = readWiperActiveNow();
            if (wiperActive != BydVehicleData.UNAVAILABLE) {
                next.wiperState(wiperActive);
            }
            publishNonChargingSnapshot(next.build());
        }
    }

    /** Stop the fast dynamics poll and clear its snapshot (idempotent). */
    public synchronized void stopFastDynamicsPoll() {
        if (fastPollScheduler != null) {
            fastPollScheduler.shutdownNow();
            fastPollScheduler = null;
            logger.info("RoadSense fast dynamics poll stopped");
        }
        fastDynamics.set(null);
    }

    // ── Turn-indicator read (Blind Spot) ─────────────────────────────────────
    // The main light poll runs on the 5s full-snapshot cadence — far too slow to
    // pop the blind-spot overlay the instant the driver flicks the indicator.
    // The overlay (app process, no BYD handles) instead reads the lamps on-demand
    // over the daemon's loopback /api/stream/turn at its own 250ms tick, so there
    // is exactly ONE cadence and NO background scheduler here — the daemon just
    // answers each read inline.

    /** Read the turn lamps inline (no background scheduler), packed bit0=L, bit1=R
     *  (so 0=none, 1=left, 2=right, 3=both/hazard). Returns -1 if the light device
     *  is unavailable.
     *
     *  Uses getTurnLightFlashState() — a SINGLE combined enum — NOT the per-side
     *  getTurnLightState(1/2), which on this BYD firmware does not reflect the
     *  blinking indicator (it returned 0 even with the indicator on, so the
     *  blind-spot overlay never popped on a real turn signal — only debugPreview
     *  worked). TelemetryDataCollector uses this same getter+enum and is proven to
     *  detect turn signals reliably. Flash-state enum: 2|3=left, 4|5=right,
     *  6|7=hazard (both). Caller bridges the blink off-phase (the lamp toggles
     *  ~1.5Hz) via its own off-debounce. */
    public int readTurnNow() {
        if (isDiLink5BridgeConsumer()) {
            BydVehicleData bridge = diLink5AutomationFallback();
            if (bridge == null || !bridge.isLightKnown(
                            BydVehicleData.LIGHT_KNOWN_TURN_HAZARD)) {
                return -1;
            }
            if (bridge.hazard) return 0x3;
            int packed = bridge.leftTurnState == 1 ? 0x1 : 0;
            if (bridge.rightTurnState == 1) packed |= 0x2;
            return packed;
        }
        if (isDiLink5Vehicle()) {
            int flashState = CarSvcTelemetry.INSTANCE.turnLightState();
            if (flashState >= 0) {
                boolean left = flashState == 2 || flashState == 3
                        || flashState == 6 || flashState == 7;
                boolean right = flashState == 4 || flashState == 5
                        || flashState == 6 || flashState == 7;
                return (left ? 0x1 : 0) | (right ? 0x2 : 0);
            }
        }
        if (lightDevice != null) {
            try {
                if (isDiLink5Vehicle()) {
                    Object doubleFlash = BydDeviceHelper.callGetter(
                            lightDevice, "getDoubleFlashLightState");
                    if (doubleFlash instanceof Number
                            && ((Number) doubleFlash).intValue() == 1) {
                        return 0x3;
                    }
                }
                Object fs = BydDeviceHelper.callGetter(lightDevice, "getTurnLightFlashState");
                if (fs instanceof Number) {
                    int flashState = ((Number) fs).intValue();
                    if (flashState >= 0 && flashState != 65535 && flashState != 65534) {
                        boolean left = flashState == 2 || flashState == 3;
                        boolean right = flashState == 4 || flashState == 5;
                        if (flashState == 6 || flashState == 7) {
                            left = true;
                            right = true;
                        }
                        return (left ? 0x1 : 0) | (right ? 0x2 : 0);
                    }
                }
            } catch (Throwable t) {
                logger.debug("readTurnNow error: " + t.getMessage());
            }
        }
        BydVehicleData bridge = diLink5AutomationFallback();
        if (bridge == null || !bridge.isLightKnown(
                        BydVehicleData.LIGHT_KNOWN_TURN_HAZARD)) {
            return -1;
        }
        if (bridge.hazard) return 0x3;
        int packed = bridge.leftTurnState == 1 ? 0x1 : 0;
        if (bridge.rightTurnState == 1) packed |= 0x2;
        // The bridge is a fallback, not proof of an off phase. Only carry positive lamp evidence;
        // the existing debounce expires an old on-state safely when no live read is available.
        return packed == 0 ? -1 : packed;
    }

    /** Live ADAS handle for the read-only blind-spot probe. Uses ensureAdasDevice so a
     *  boot-race null self-heals, exactly as readBlindSpotNow does. */
    public Object adasHandleForProbe() {
        return ensureAdasDevice();
    }

    /** Unmodifiable view of the counter baselines, so the probe can report what the poll
     *  WOULD conclude without advancing them (which would consume a real alert). */
    public java.util.Map<Integer, Integer> bsBaselineView() {
        return java.util.Collections.unmodifiableMap(bsCounterBaseline);
    }

    /** Unmodifiable view of the ids whose ADAS events are proven, i.e. no longer polled. */
    public java.util.Set<Integer> bsProvenView() {
        return java.util.Collections.unmodifiableSet(bsEventProvenIds);
    }

    /**
     * Live ADAS warning state. Returns -1 when the ADAS device is unavailable so
     * callers can distinguish "no data" from "no alert".
     *
     * <p>Always reads the two dedicated FL/FR level alarms. The six LCA/RCTA/DOW
     * counters are read ONLY while the ADAS event callback has not been seen
     * working: this method is called at a fast cadence, and reading all eight
     * registers every tick means eight synchronous HAL round-trips several times a
     * second — far more than any comparable signal in this daemon, and almost
     * entirely redundant, since the event path already delivers every counter
     * alert the moment it happens. Polling them is the fallback for firmware that
     * doesn't honour the filtered registration, so once an event has actually
     * arrived the poll drops to two reads and the events carry the rest.
     *
     * <p>While PARKED the radar is unpowered and only the door-open warning can fire, so the
     * read narrows to that one counter per side (2 reads/tick instead of 8) — the level alarms
     * and LCA/RCTA all need a moving car. That keeps the parked exit-warning working while
     * removing the bulk of this signal's parked cost; the ADAS event path stays fully armed
     * either way, and the next tick after ACC returns reads everything again.
     */
    public int readAdasWarningsNow() {
        if (isDiLink5BridgeConsumer()) return -1;
        // ensureAdasDevice (not the raw field) so a boot-race null self-heals
        // instead of leaving the signal permanently dead.
        Object device = ensureAdasDevice();
        if (device == null) return -1;
        // Read once: a mid-method ACC edge would otherwise mix the two register sets.
        boolean accOn = accIsOn;
        try {
            int packed = 0;
            // Tracks whether ANY register answered a real value this tick. Without it an ADAS
            // device that answers nothing at all (every read a sentinel) yields packed=0, which the
            // caller cannot tell from a genuine "no vehicle in the blind spot" — a safety signal
            // reporting a confident, permanent "clear". Every id being unreadable must report
            // unavailable (-1) so the caller expires its holds instead of publishing "clear".
            boolean[] readOk = new boolean[1];
            // Each half is evaluated into its own local FIRST, deliberately avoiding a short-circuit
            // ||: the counter read is not just a test, it ADVANCES each counter's baseline. Skipping
            // it whenever the level alarm was already asserting froze those baselines for as long as
            // a car sat in the blind spot, so the next genuine counter step was measured against a
            // stale value and re-fired as a phantom alert once the level alarm cleared.
            boolean leftLevel = accOn && anyLevelActive(device, BS_LEVEL_IDS_LEFT, readOk);
            boolean leftCounter = accOn
                    && anyCounterAdvanced(device, BS_COUNTER_IDS_LEFT, readOk);
            if (leftLevel || leftCounter) packed |= BS_LEFT_BIT;
            boolean rightLevel = accOn && anyLevelActive(device, BS_LEVEL_IDS_RIGHT, readOk);
            boolean rightCounter = accOn
                    && anyCounterAdvanced(device, BS_COUNTER_IDS_RIGHT, readOk);
            if (rightLevel || rightCounter) packed |= BS_RIGHT_BIT;
            if (accOn && anyCounterAdvanced(device, RCTA_COUNTER_IDS_LEFT, readOk)) {
                packed |= RCTA_LEFT_BIT;
            }
            if (accOn && anyCounterAdvanced(device, RCTA_COUNTER_IDS_RIGHT, readOk)) {
                packed |= RCTA_RIGHT_BIT;
            }
            if (anyCounterAdvanced(device, DOW_COUNTER_IDS_LEFT, readOk)) {
                packed |= DOW_LEFT_BIT;
            }
            if (anyCounterAdvanced(device, DOW_COUNTER_IDS_RIGHT, readOk)) {
                packed |= DOW_RIGHT_BIT;
            }
            // Exception: when every polled id is event-proven the poll deliberately reads nothing,
            // and that is a healthy state, not a dead device — the callback carries the alerts.
            if (!readOk[0] && !allBsIdsEventProven(accOn)) return -1;
            return packed;
        } catch (Throwable t) {
            logger.debug("readAdasWarningsNow error: " + t.getMessage());
            return -1;
        }
    }

    /** Compatibility view for callers interested only in the blind-spot/lane-change family. */
    public int readBlindSpotNow() {
        int packed = readAdasWarningsNow();
        return packed < 0 ? packed : packed & (BS_LEFT_BIT | BS_RIGHT_BIT);
    }

    /** The subscribable subset of {@code ids} — an id this SDK does not publish must not be sent in
     *  a registration filter, since a HAL that rejects one unknown id can refuse the whole call. */
    static int[] resolvedIds(int[] ids) {
        int n = 0;
        for (int id : ids) if (BydFeatureIds.isResolved(id)) n++;
        if (n == ids.length) return ids;
        int[] out = new int[n];
        int i = 0;
        for (int id : ids) if (BydFeatureIds.isResolved(id)) out[i++] = id;
        return out;
    }

    /**
     * Whether every id this tick WOULD have polled is already event-proven, i.e. the poll
     * legitimately read nothing because the ADAS callback is delivering these alerts instead.
     * Distinguishes that healthy case from an ADAS device answering only sentinels.
     */
    private boolean allBsIdsEventProven(boolean accOn) {
        // Level ids are never event-proven-skipped by anyLevelActive, so if they were polled at all
        // (ACC on) a total read failure is genuine unavailability.
        if (accOn) return false;
        for (int id : DOW_COUNTER_IDS_LEFT) if (!bsEventProvenIds.contains(id)) return false;
        for (int id : DOW_COUNTER_IDS_RIGHT) if (!bsEventProvenIds.contains(id)) return false;
        return true;
    }

    /** True when any level-encoded alarm in {@code ids} reads as a real, active alert.
     *  {@code readOk[0]} is set whenever ANY id in this call answered a real value — the caller
     *  uses it to tell a genuine "clear" from an ADAS device that answered nothing at all. */
    private boolean anyLevelActive(Object device, int[] ids, boolean[] readOk) {
        boolean active = false;
        for (int id : ids) {
            int raw = readAdasAlertRaw(device, id);
            if (raw == BydVehicleData.UNAVAILABLE) continue;
            readOk[0] = true;
            if (raw >= 1) active = true;
        }
        return active;
    }

    /**
     * Read one ADAS alert register through the {@code get(int[], Class)} overload — the form the
     * OEM's own ADAS code uses for these ids. The {@code get(int deviceType, int featureId)}
     * overload answers the {@code -10011} unavailable sentinel for this family, which is why every
     * blind-spot read looked permanently dead.
     *
     * <p>Tries BOTH read overloads and takes whichever answers a real value. Which one a given
     * register honours is firmware-dependent and not knowable from here: sibling ADAS reads
     * (speed-limit warning, ISLA) demonstrably work through {@code get(int deviceType, int
     * featureId)}, while the OEM's own ADAS code reads the blind-spot registers through
     * {@code get(int[], Class)} — and a register that answers only through the other form reads as
     * a permanent sentinel, which is indistinguishable from "no alert". Trying both costs one extra
     * reflective call only when the first form fails.
     *
     * <p>The array form answers a {@code BYDAutoEventValue}, NOT a boxed int, so its result must go
     * through {@link BydDeviceHelper#getIntValue}; testing it for {@code Number} would discard every
     * real reading.
     *
     * <p>Returns {@link BydVehicleData#UNAVAILABLE} for a failed read or a known sentinel, so
     * callers can tell "no data" from a genuine value. Negatives (the {@code -10011} family) and
     * {@code 65535} are this HAL's unset/unsupported markers and must never be read as an alert
     * level or a counter step.
     */
    private int readAdasAlertRaw(Object device, int id) {
        // An id this SDK does not publish is not sendable — the HAL would answer a sentinel that a
        // magnitude test could read as a real alert level.
        if (!BydFeatureIds.isResolved(id)) return BydVehicleData.UNAVAILABLE;
        int single = sanitizeAdasAlert(BydDeviceHelper.callGetSingle(device, id));
        if (single != BydVehicleData.UNAVAILABLE) return single;
        return sanitizeAdasAlert(
                BydDeviceHelper.getIntValue(BydDeviceHelper.callGet(device, id, Integer.TYPE)));
    }

    /** Map a raw ADAS alert reading to itself, or UNAVAILABLE for a failure/unset sentinel. */
    static int sanitizeAdasAlert(int raw) {
        // Both 16-bit rails, not just 0xFFFF: 65534 is filtered everywhere else in this file, and a
        // level register resting on it would satisfy `>= 1` on every tick — asserting the side
        // permanently so the hold never expires and a blind-spot automation latches on.
        if (raw < 0 || raw == 65535 || raw == 65534) return BydVehicleData.UNAVAILABLE;
        return raw;
    }

    /**
     * True when any counter-encoded warning in {@code ids} has INCREASED since the
     * last observed value.
     */
    private boolean anyCounterAdvanced(Object device, int[] ids, boolean[] readOk) {
        boolean advanced = false;
        for (int id : ids) {
            // Skip ids whose events are proven to arrive — the callback already
            // reports those, so polling them is pure duplicate HAL traffic. Per id,
            // so an id that never fires an event keeps being polled.
            if (bsEventProvenIds.contains(id)) continue;
            int raw = readAdasAlertRaw(device, id);
            // Unreadable or a sentinel this tick — leave the baseline alone. Feeding a sentinel in
            // would either fake an increment or park the baseline at a value no real count reaches.
            if (raw == BydVehicleData.UNAVAILABLE) continue;
            readOk[0] = true;
            if (counterAdvanced(id, raw)) advanced = true;
        }
        return advanced;
    }

    /**
     * Record one counter-encoded reading and report whether it represents a new
     * alert (a genuine increase over the highest value seen so far).
     *
     * <p>Shared by the poll and the ADAS event callback, which run on different
     * threads and observe the same counters. The update is a monotonic MAX rather
     * than a plain overwrite: a stale reading arriving after a newer one (an
     * out-of-order event, or an event racing a poll) would otherwise push the
     * baseline BACKWARDS, and the next read of the unchanged counter would be
     * re-detected as a fresh increment — a phantom alert. Taking the max makes the
     * detection idempotent, so whichever path observes an increment first reports
     * it and the other sees nothing new.
     *
     * <p>But a monotonic max alone would WEDGE the signal if the counter genuinely
     * resets or wraps mid-drive: every later reading sits below the retained peak,
     * so no increase is ever seen again and the side goes permanently silent. A
     * LARGE drop is therefore treated as a reset and re-baselines downward, while a
     * small one is treated as stale ordering and ignored. The two cases are
     * distinguishable because out-of-order noise moves the value by a step or two,
     * whereas a reset drops it to near zero.
     *
     * <p>First sight only establishes the baseline and never reports an alert:
     * a counter resting at a non-zero value would otherwise fire the moment the
     * feature was enabled.
     */
    boolean counterAdvanced(int id, int raw) {
        // Atomic per key on a ConcurrentHashMap, so two threads observing the same
        // counter cannot interleave a read-modify-write or lose an update.
        Integer prev = bsCounterBaseline.get(id);
        bsCounterBaseline.merge(id, raw, (oldVal, newVal) ->
                newVal < oldVal - COUNTER_RESET_DROP ? newVal : Math.max(oldVal, newVal));
        // An alert is a genuine increase. A reset is NOT an alert — it re-baselines
        // (above) and waits for the next real increment, so a wrap can't fire a
        // phantom warning.
        return prev != null && raw > prev;
    }

    // ── Fast dynamic-input reads (speed / accelerator / brake / steering) ─────
    // Single live SDK reads mirroring readTurnNow(), for the self-gated DynamicsEvent
    // fast poll so an "accelerator > X%" / "steering past Y°" automation fires promptly
    // (the 5s telemetry snapshot lagged it by up to that long). Each guards the
    // SDK_NOT_AVAILABLE sentinel so a miss returns NaN/UNAVAILABLE (the caller skips the
    // publish) rather than a bogus value. Only called while a matching automation exists.

    /** Live vehicle speed in canonical km/h, or NaN on a miss/sentinel. Speed uses the
     * hardware-derived factor when available: the app's distance-display override can differ from
     * the cluster's real raw-speed unit and must not scale an automation threshold by 1.6x. */
    public double readSpeedNowKmh() {
        if (isDiLink5BridgeConsumer()) {
            BydVehicleData bridge = diLink5DynamicFallback();
            if (bridge != null && Double.isFinite(bridge.speedKmh)) {
                return bridge.speedKmh;
            }
        }
        if (isDiLink5Vehicle()) {
            int carSvc = CarSvcTelemetry.INSTANCE.currentResolvedSpeedKmh();
            if (carSvc >= 0) return carSvc;
            BydVehicleData fallback = diLink5DynamicFallback();
            return fallback != null ? fallback.speedKmh : Double.NaN;
        }
        if (speedDevice != null) {
            try {
                double speed = readSdkSpeedKmh();
                if (!Double.isNaN(speed)) return speed;
            } catch (Throwable t) {
                logger.debug("readSpeedNowKmh error: " + t.getMessage());
            }
        }
        BydVehicleData bridge = diLink5DynamicFallback();
        return bridge != null ? bridge.speedKmh : Double.NaN;
    }

    /** Live accelerator deepness 0-100, or UNAVAILABLE on a miss/sentinel. */
    public int readAccelNow() {
        if (isDiLink5BridgeConsumer()) {
            BydVehicleData bridge = diLink5DynamicFallback();
            if (bridge != null
                    && bridge.accelPercent >= 0
                    && bridge.accelPercent <= 100) {
                return bridge.accelPercent;
            }
        }
        if (isDiLink5Vehicle()) {
            int carSvc = CarSvcTelemetry.INSTANCE.currentAccelPercent();
            if (carSvc >= 0) return carSvc;
            BydVehicleData fallback = diLink5DynamicFallback();
            return fallback != null
                    ? fallback.accelPercent : BydVehicleData.UNAVAILABLE;
        }
        if (speedDevice != null) {
            try {
                Object ac = BydDeviceHelper.callGetter(speedDevice, "getAccelerateDeepness");
                int value = normalizePedalPercent(ac);
                if (value != BydVehicleData.UNAVAILABLE) return value;
            } catch (Throwable t) { logger.debug("readAccelNow error: " + t.getMessage()); }
        }
        BydVehicleData bridge = diLink5DynamicFallback();
        return bridge != null ? bridge.accelPercent : BydVehicleData.UNAVAILABLE;
    }

    /** Live brake deepness 0-100, or UNAVAILABLE on a miss/sentinel. */
    public int readBrakeNow() {
        if (isDiLink5BridgeConsumer()) {
            BydVehicleData bridge = diLink5DynamicFallback();
            if (bridge != null
                    && bridge.brakePercent >= 0
                    && bridge.brakePercent <= 100) {
                return bridge.brakePercent;
            }
        }
        if (isDiLink5Vehicle()) {
            int carSvc = CarSvcTelemetry.INSTANCE.currentBrakePercent();
            if (carSvc >= 0) return carSvc;
            BydVehicleData fallback = diLink5DynamicFallback();
            return fallback != null
                    ? fallback.brakePercent : BydVehicleData.UNAVAILABLE;
        }
        if (speedDevice != null) {
            try {
                Object br = BydDeviceHelper.callGetter(speedDevice, "getBrakeDeepness");
                int value = normalizePedalPercent(br);
                if (value != BydVehicleData.UNAVAILABLE) return value;
            } catch (Throwable t) { logger.debug("readBrakeNow error: " + t.getMessage()); }
        }
        BydVehicleData bridge = diLink5DynamicFallback();
        return bridge != null ? bridge.brakePercent : BydVehicleData.UNAVAILABLE;
    }

    /** Live signed steering angle in degrees (clamped ±780), or UNAVAILABLE on a
     *  miss/sentinel/out-of-range. Returned as an int (rounded) to match the published
     *  STEERING_ANGLE event's integer value. */
    public int readSteeringNow() {
        if (isDiLink5BridgeConsumer()) {
            BydVehicleData bridge = diLink5DynamicFallback();
            if (bridge != null && Double.isFinite(bridge.steeringAngleDegrees)
                    && bridge.steeringAngleDegrees >= -780
                    && bridge.steeringAngleDegrees <= 780) {
                return (int) Math.round(bridge.steeringAngleDegrees);
            }
            return BydVehicleData.UNAVAILABLE;
        }
        if (bodyworkDevice != null) {
            try {
                Object s = BydDeviceHelper.callGetter(bodyworkDevice, "getSteeringWheelValue", 1);
                if (s instanceof Number) {
                    double angle = ((Number) s).doubleValue();
                    if (angle != BydFeatureIds.SDK_NOT_AVAILABLE
                            && angle >= -780 && angle <= 780) {
                        return (int) Math.round(angle);
                    }
                }
            } catch (Throwable t) { logger.debug("readSteeringNow error: " + t.getMessage()); }
        }
        BydVehicleData bridge = diLink5DynamicFallback();
        if (bridge != null && Double.isFinite(bridge.steeringAngleDegrees)
                && bridge.steeringAngleDegrees >= -780
                && bridge.steeringAngleDegrees <= 780) {
            return (int) Math.round(bridge.steeringAngleDegrees);
        }
        return BydVehicleData.UNAVAILABLE;
    }

    // ── Live single-signal reads for the fast automation pollers (GearEvent /
    // ClimateEvent) ─────────────────────────────────────────────────────────────
    // Same contract as readAccelNow/readSteeringNow above: read ONE signal directly off
    // the already-resolved device handle and return it, WITHOUT touching the shared
    // snapshot or its debounce state. The gear read deliberately uses ONLY
    // getGearboxAutoModeType() — never the crashing learningEPB() path that forced the
    // gearbox HAL LISTENER to be disabled (see registerAllListeners) — so it's safe to
    // call at a fast cadence. Each returns UNAVAILABLE on a miss so the caller skips the
    // publish rather than manufacturing a spurious edge.

    /** Live gearbox mode (raw SDK enum for {@link at.greenchili.surfmate.monitor.GearMonitor}),
     *  or UNAVAILABLE on a miss. Uses the same getter the 5s poll (collectGearbox) and the
     *  fast-dynamics poll already call — NOT the learningEPB() listener path. */
    public int readGearNow() {
        if (isDiLink5BridgeConsumer()) {
            BydVehicleData bridge = diLink5DynamicFallback();
            int bridged = bridge != null
                    ? selectDiLink5ChargingGear(
                            bridge.gearMode, BydVehicleData.UNAVAILABLE)
                    : BydVehicleData.UNAVAILABLE;
            if (bridged != BydVehicleData.UNAVAILABLE) return bridged;
        }
        if (isDiLink5Vehicle()) {
            int carSvc = CarSvcTelemetry.INSTANCE.currentGearValue();
            if (carSvc >= 1 && carSvc <= 6) return carSvc;
            BydVehicleData fallback = diLink5DynamicFallback();
            return fallback != null
                    ? selectDiLink5ChargingGear(
                            fallback.gearMode, BydVehicleData.UNAVAILABLE)
                    : BydVehicleData.UNAVAILABLE;
        }
        if (gearboxDevice != null) {
            try {
                Object g = BydDeviceHelper.callGetter(gearboxDevice, "getGearboxAutoModeType");
                if (g instanceof Number) {
                    int gear = ((Number) g).intValue();
                    return isDiLink5Vehicle()
                            ? selectDiLink5ChargingGear(
                                    gear, BydVehicleData.UNAVAILABLE)
                            : gear;
                }
            } catch (Throwable t) { logger.debug("readGearNow error: " + t.getMessage()); }
        }
        BydVehicleData bridge = diLink5DynamicFallback();
        if (bridge == null) return BydVehicleData.UNAVAILABLE;
        return isDiLink5Vehicle()
                ? selectDiLink5ChargingGear(
                        bridge.gearMode, BydVehicleData.UNAVAILABLE)
                : bridge.gearMode;
    }

    /** Live per-seat climate level normalized to 0=off/1=low/2=high (the wire format the
     *  {@code seatClimate} events use), or UNAVAILABLE on a miss. {@code heat=true} reads
     *  ventilation-OFF heating; {@code heat=false} reads cooling (ventilation). {@code area}
     *  is 1=driver, 2=passenger. Mirrors collectSettings' normalization exactly. */
    public int readSeatClimateNow(boolean heat, int area) {
        if (isDiLink5BridgeConsumer()) {
            BydVehicleData bridge = diLink5AutomationFallback();
            if (bridge == null || !isFreshDiLink5Observation(
                    System.currentTimeMillis(), bridge.seatClimateAtMs)) {
                return BydVehicleData.UNAVAILABLE;
            }
            int[] values = bridge == null ? null : heat ? bridge.seatHeat : bridge.seatCool;
            int index = area - 1;
            return values != null && index >= 0 && index < values.length
                    && values[index] >= 0 && values[index] <= 2
                    ? values[index] : BydVehicleData.UNAVAILABLE;
        }
        if (settingDevice != null) {
            try {
                String getter = heat ? "getSeatHeatingState" : "getSeatVentilatingState";
                Object v = BydDeviceHelper.callGetter(settingDevice, getter, area);
                if (v instanceof Number) {
                    int norm = ((Number) v).intValue() - 1;
                    if (norm >= 0 && norm <= 2) return norm;
                }
            } catch (Throwable t) { logger.debug("readSeatClimateNow error: " + t.getMessage()); }
        }
        BydVehicleData bridge = diLink5AutomationFallback();
        int[] values = bridge == null ? null : heat ? bridge.seatHeat : bridge.seatCool;
        int index = area - 1;
        if (values != null && index >= 0 && index < values.length
                && values[index] >= 0 && values[index] <= 2) {
            return values[index];
        }
        return BydVehicleData.UNAVAILABLE;
    }

    /**
     * 0.1.16.1: Wartet, bis {@link #readSeatClimateNow} den Sollwert ({@code soll} 0–2) meldet; pollt alle
     * 150 ms. {@link #ECHO_OK} | {@link #ECHO_AUS} (lesbar, nicht erreicht) | {@link #ECHO_UNBEKANNT} (nie lesbar,
     * z. B. Rücksitze oder fehlender Getter).
     */
    public int warteAufSitzEcho(boolean heat, int position, int soll, long maxMs) {
        long ende = System.currentTimeMillis() + Math.max(0L, maxMs);
        boolean lesbar = false;
        while (true) {
            int v = readSeatClimateNow(heat, position);
            if (v != BydVehicleData.UNAVAILABLE) {
                lesbar = true;
                if (v == soll) return ECHO_OK;
            }
            if (System.currentTimeMillis() >= ende) return lesbar ? ECHO_AUS : ECHO_UNBEKANNT;
            try {
                Thread.sleep(150);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return lesbar ? ECHO_AUS : ECHO_UNBEKANNT;
            }
        }
    }

    /**
     * 0.1.18: Allgemeines Echo (wie Klima/Sitz): pollt {@code leser} alle {@code schrittMs}, bis er {@code soll}
     * liefert. Ein negativer Wert heißt „nicht lesbar“. {@link #ECHO_OK} | {@link #ECHO_AUS} (lesbar, nicht
     * erreicht) | {@link #ECHO_UNBEKANNT} (nie lesbar – keine Aussage, dann gilt die HAL-Rückgabe).
     */
    public static int warteAufEcho(java.util.function.IntSupplier leser, int soll, long maxMs, long schrittMs) {
        long ende = System.currentTimeMillis() + Math.max(0L, maxMs);
        boolean lesbar = false;
        while (true) {
            int v;
            try {
                v = leser.getAsInt();
            } catch (Throwable t) {
                v = -1;
            }
            if (v >= 0) {
                lesbar = true;
                if (v == soll) return ECHO_OK;
            }
            if (System.currentTimeMillis() >= ende) return lesbar ? ECHO_AUS : ECHO_UNBEKANNT;
            try {
                Thread.sleep(Math.max(10L, schrittMs));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return lesbar ? ECHO_AUS : ECHO_UNBEKANNT;
            }
        }
    }

    /**
     * 0.1.38.8 Aufsperren beim Annähern: 1 = irgendeine Tür oder die Heckklappe offen, 0 = alle lesbaren zu, −1 = keine
     * lesbar. Nur lesen (dieselbe Lesung wie die Tür-Ereignisse, geht auch geparkt).
     */
    public int readTuerenOffen() {
        boolean lesbar = false;
        try {
            boolean rhd = isRightHandDriveForDoorMapping();
            for (int area : new int[] {BodyworkConstants.AREA_FRONT_DRIVER, BodyworkConstants.AREA_FRONT_PASSENGER,
                    BodyworkConstants.AREA_REAR_LEFT, BodyworkConstants.AREA_REAR_RIGHT, BodyworkConstants.AREA_TRUNK}) {
                int s = normalizeDoorOpen(readDoorOpenState(area, rhd));
                if (s == 1) return 1;
                if (s == 0) lesbar = true;
            }
        } catch (Throwable t) {
            return lesbar ? 0 : -1;
        }
        return lesbar ? 0 : -1;
    }

    /** 0.1.18: Heckklappe 1 = offen, 0 = zu, −1 = nicht lesbar (dieselbe Lesung wie die Tür-Ereignisse). */
    public int readTrunkOpenState() {
        try {
            return normalizeDoorOpen(readDoorOpenState(BodyworkConstants.AREA_TRUNK,
                    isRightHandDriveForDoorMapping()));
        } catch (Throwable t) {
            return -1;
        }
    }

    /**
     * 0.1.18: Sammelzustand der vier Seitenfenster (grob, {@link #readWindowOpenState}): 1 = alle lesbaren offen,
     * 0 = alle lesbaren zu, 2 = gemischt, −1 = keins lesbar.
     */
    public int readAllSideWindowsOpenState() {
        int offen = 0, zu = 0;
        for (int area = 1; area <= 4; area++) {
            int s = readWindowOpenState(area);
            if (s == 1) offen++;
            else if (s == 0) zu++;
        }
        return sammelZustand(offen, zu);
    }

    static int sammelZustand(int offen, int zu) {
        if (offen + zu == 0) return -1;
        if (zu == 0) return 1;
        if (offen == 0) return 0;
        return 2;
    }

    /**
     * 0.1.16: Wartet, bis {@link #readAcPowerNow()} den Sollzustand meldet (Deploy-Test 23.10.: bei Auto aus
     * meldet start(0) „0 = ok“, die AC bleibt aber aus; nach dem Einschalten bei Auto an war das Echo nach
     * spätestens 32 s da). Pollt alle 500 ms.
     */
    public int warteAufKlimaEcho(boolean an, long maxMs) {
        int soll = an ? 1 : 0;
        long ende = System.currentTimeMillis() + Math.max(0L, maxMs);
        boolean lesbar = false;
        while (true) {
            int v = readAcPowerNow();
            if (v == 0 || v == 1) {
                lesbar = true;
                if (v == soll) return ECHO_OK;
            }
            if (System.currentTimeMillis() >= ende) return lesbar ? ECHO_AUS : ECHO_UNBEKANNT;
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return lesbar ? ECHO_AUS : ECHO_UNBEKANNT;
            }
        }
    }

    /**
     * 0.1.16: Wartet, bis der Fahrer-Sollwert (Drehregler) {@code zielC} zeigt. Nur bei °C-Anzeige
     * vergleichbar; bei °F oder unlesbar {@link #ECHO_UNBEKANNT}.
     */
    public int warteAufSollwertEcho(double zielC, long maxMs) {
        int ziel = (int) Math.round(zielC);
        long ende = System.currentTimeMillis() + Math.max(0L, maxMs);
        boolean lesbar = false;
        while (true) {
            int v = readAcSetpointNow(AC_TEMP_AREA_DRIVER);
            if (v >= AC_SETPOINT_MIN_C && v <= AC_SETPOINT_MAX_C) {
                lesbar = true;
                if (v == ziel) return ECHO_OK;
            }
            if (System.currentTimeMillis() >= ende) return lesbar ? ECHO_AUS : ECHO_UNBEKANNT;
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return lesbar ? ECHO_AUS : ECHO_UNBEKANNT;
            }
        }
    }

    /** Live AC power state: 0=off, 1=on, or UNAVAILABLE for every other SDK value. */
    public int readAcPowerNow() {
        if (isDiLink5BridgeConsumer()) {
            BydVehicleData bridge = diLink5AutomationFallback();
            if (bridge != null
                    && (bridge.acStartState == 0
                        || bridge.acStartState == 1)) {
                return bridge.acStartState;
            }
        }
        if (isDiLink5Vehicle()) {
            int carSvc = CarSvcTelemetry.INSTANCE.climateAcOnRaw();
            if (carSvc == 0 || carSvc == 1) return carSvc;
            BydVehicleData fallback = diLink5AutomationFallback();
            return fallback != null
                    && (fallback.acStartState == 0 || fallback.acStartState == 1)
                    ? fallback.acStartState : BydVehicleData.UNAVAILABLE;
        }
        if (acDevice != null) {
            try {
                Object v = BydDeviceHelper.callGetter(acDevice, "getAcStartState");
                if (v instanceof Number) {
                    int raw = ((Number) v).intValue();
                    if (raw == 0 || raw == 1) return raw;
                }
            } catch (Throwable t) {
                logger.debug("readAcPowerNow error: " + t.getMessage());
            }
        }
        BydVehicleData bridge = diLink5AutomationFallback();
        if (bridge != null && (bridge.acStartState == 0 || bridge.acStartState == 1)) {
            return bridge.acStartState;
        }
        return BydVehicleData.UNAVAILABLE;
    }

    /** Live headlamp beam state: {@code high=true} reads high-beam, else low-beam. Returns 1
     *  (on) / 0 (off), or UNAVAILABLE on a miss. Shares collectLight's light-TYPE constants
     *  ({@link #LIGHT_TYPE_LOW_BEAM}/{@link #LIGHT_TYPE_HIGH_BEAM}; status 1 = that beam is
     *  on) so the fast automation path and the snapshot path can't drift apart — this used to
     *  hold its own copy of the numbering and inherited the same off-by-one. */
    public int readBeamNow(boolean high) {
        int knownBit = high
                ? BydVehicleData.LIGHT_KNOWN_HIGH_BEAM
                : BydVehicleData.LIGHT_KNOWN_LOW_BEAM;
        if (isDiLink5BridgeConsumer()) {
            BydVehicleData bridge = diLink5AutomationFallback();
            if (!bridgeHasDevice(bridge, "Light")
                    || !bridge.isLightKnown(knownBit)) {
                return BydVehicleData.UNAVAILABLE;
            }
            return (high ? bridge.highBeam : bridge.lowBeam) ? 1 : 0;
        }
        if (lightDevice != null) {
            try {
                int state = getLightStatus(high ? LIGHT_TYPE_HIGH_BEAM : LIGHT_TYPE_LOW_BEAM);
                if (state != BydVehicleData.UNAVAILABLE) return state;
            } catch (Throwable t) { logger.debug("readBeamNow error: " + t.getMessage()); }
        }
        BydVehicleData bridge = diLink5AutomationFallback();
        if (!bridgeHasDevice(bridge, "Light")
                || !bridge.isLightKnown(knownBit)) {
            return BydVehicleData.UNAVAILABLE;
        }
        return (high ? bridge.highBeam : bridge.lowBeam) ? 1 : 0;
    }

    /** Daytime-running-light switch: SDK 1=on, 2=off. */
    public int readDrlNow() {
        if (isDiLink5BridgeConsumer()) {
            BydVehicleData bridge = diLink5AutomationFallback();
            return bridgeHasDevice(bridge, "Light")
                    && bridge.isLightKnown(BydVehicleData.LIGHT_KNOWN_DRL)
                    ? (bridge.dayTimeLight ? 1 : 0)
                    : BydVehicleData.UNAVAILABLE;
        }
        if (lightDevice != null) {
            try {
                Object value = BydDeviceHelper.callGetter(lightDevice, "getDayTimeLightState");
                if (value instanceof Number) {
                    int state = normalizeDrlState(((Number) value).intValue());
                    if (state != BydVehicleData.UNAVAILABLE) return state;
                }
            } catch (Throwable t) {
                logger.debug("readDrlNow error: " + t.getMessage());
            }
        }
        BydVehicleData bridge = diLink5AutomationFallback();
        return bridgeHasDevice(bridge, "Light")
                && bridge.isLightKnown(BydVehicleData.LIGHT_KNOWN_DRL)
                ? (bridge.dayTimeLight ? 1 : 0)
                : BydVehicleData.UNAVAILABLE;
    }

    /** AUTO-headlight mode switch: SDK 0=off, 1=on. This is not a darkness sensor. */
    public int readAutoHeadlightNow() {
        if (isDiLink5BridgeConsumer()) {
            BydVehicleData bridge = diLink5AutomationFallback();
            return bridge != null
                    ? normalizeAutoHeadlightState(bridge.lightAutoStatus)
                    : BydVehicleData.UNAVAILABLE;
        }
        if (lightDevice != null) {
            try {
                Object value = BydDeviceHelper.callGetter(lightDevice, "getLightAutoStatus");
                if (value instanceof Number) {
                    int state = normalizeAutoHeadlightState(((Number) value).intValue());
                    if (state != BydVehicleData.UNAVAILABLE) return state;
                }
            } catch (Throwable t) {
                logger.debug("readAutoHeadlightNow error: " + t.getMessage());
            }
        }
        BydVehicleData bridge = diLink5AutomationFallback();
        return bridge != null
                ? normalizeAutoHeadlightState(bridge.lightAutoStatus)
                : BydVehicleData.UNAVAILABLE;
    }

    /**
     * Automatic rain-wiper mode, normalized to 0/1.
     *
     * <p>The connected-model SDK exposes this on Setting as 1=on, 2=off. An older Bodywork getter
     * uses 1=on, 0=off and is retained only as a compatibility fallback. Every other value is
     * unavailable.
     */
    public int readAutoWiperNow() {
        if (isDiLink5BridgeConsumer()) {
            BydVehicleData bridge = diLink5AutomationFallback();
            return bridge != null
                    ? normalizeAutoWiperBodyworkState(bridge.autoWiperState)
                    : BydVehicleData.UNAVAILABLE;
        }
        if (settingDevice != null) {
            try {
                Object value = BydDeviceHelper.callGetter(settingDevice, "getAutoRainWiperState");
                if (value instanceof Number) {
                    int normalized = normalizeAutoWiperSettingState(
                            ((Number) value).intValue());
                    if (normalized != BydVehicleData.UNAVAILABLE) return normalized;
                }
            } catch (Throwable t) {
                logger.debug("readAutoWiperNow setting error: " + t.getMessage());
            }
        }
        if (bodyworkDevice != null) {
            try {
                Object value = BydDeviceHelper.callGetter(bodyworkDevice, "getAutoWiperState");
                if (value instanceof Number) {
                    int normalized = normalizeAutoWiperBodyworkState(
                            ((Number) value).intValue());
                    if (normalized != BydVehicleData.UNAVAILABLE) return normalized;
                }
            } catch (Throwable t) {
                logger.debug("readAutoWiperNow bodywork error: " + t.getMessage());
            }
        }
        BydVehicleData bridge = diLink5AutomationFallback();
        return bridge != null
                ? normalizeAutoWiperBodyworkState(bridge.autoWiperState)
                : BydVehicleData.UNAVAILABLE;
    }

    /**
     * Front-wiper activity, normalized to 0/1 from the two available rails: dedicated Wiper front
     * level 8/9 is active; Setting state 1 is stopped and 2/3 is slow/fast.
     */
    public int readWiperActiveNow() {
        if (isDiLink5BridgeConsumer()) {
            BydVehicleData bridge = diLink5AutomationFallback();
            int value = bridge != null
                    ? bridge.wiperState : BydVehicleData.UNAVAILABLE;
            return value == 0 || value == 1
                    ? value : BydVehicleData.UNAVAILABLE;
        }
        int wiperLevel = BydVehicleData.UNAVAILABLE;
        int settingSpeed = BydVehicleData.UNAVAILABLE;
        if (wiperDevice != null) {
            try {
                Object event = BydDeviceHelper.callGet(
                        wiperDevice, BydFeatureIds.WIPER_FRONT_LEVEL, Integer.class);
                wiperLevel = BydDeviceHelper.getIntValue(event);
            } catch (Throwable t) {
                logger.debug("readWiperActiveNow wiper error: " + t.getMessage());
            }
        }
        if (settingDevice != null) {
            try {
                Object event = BydDeviceHelper.callGet(
                        settingDevice, BydFeatureIds.SETTING_RAIN_WIPER_SPEED, Integer.class);
                settingSpeed = BydDeviceHelper.getIntValue(event);
            } catch (Throwable t) {
                logger.debug("readWiperActiveNow setting error: " + t.getMessage());
            }
        }
        int direct = normalizeWiperActivity(wiperLevel, settingSpeed);
        if (direct != BydVehicleData.UNAVAILABLE) return direct;
        BydVehicleData bridge = diLink5AutomationFallback();
        int value = bridge != null
                ? bridge.wiperState : BydVehicleData.UNAVAILABLE;
        return value == 0 || value == 1
                ? value : BydVehicleData.UNAVAILABLE;
    }

    static int normalizeDrlState(int raw) {
        if (raw == 1) return 1;
        if (raw == 2) return 0;
        return BydVehicleData.UNAVAILABLE;
    }

    static int normalizeAutoHeadlightState(int raw) {
        return raw == 0 || raw == 1 ? raw : BydVehicleData.UNAVAILABLE;
    }

    static int normalizeAutoWiperSettingState(int raw) {
        if (raw == 1) return 1;
        if (raw == 2) return 0;
        return BydVehicleData.UNAVAILABLE;
    }

    static int normalizeAutoWiperBodyworkState(int raw) {
        return raw == 0 || raw == 1 ? raw : BydVehicleData.UNAVAILABLE;
    }

    static int normalizeWiperActivity(int wiperLevel, int settingSpeed) {
        boolean levelValid = wiperLevel >= 0 && wiperLevel <= 9;
        if ((levelValid && (wiperLevel == 8 || wiperLevel == 9))
                || settingSpeed == 2 || settingSpeed == 3) {
            return 1;
        }
        return levelValid || settingSpeed == 1
                ? 0 : BydVehicleData.UNAVAILABLE;
    }

    void startPolling() {
        // Honour the CURRENT ACC state. This used to hard-code the 5s ACC-on interval, so a
        // re-init while parked (context recovery / watchdog) left the poll at 5s for the whole
        // park — 18x the intended rate — with no ACC edge left to correct it.
        long interval = pollIntervalMs(accIsOn, isDiLink5ProducerActive(), parkedPollMs());
        long schedulerGeneration = pollSchedulerGeneration.incrementAndGet();
        pollScheduler = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "BydDataPoll");
            t.setDaemon(true);
            return t;
        });
        // A broad HAL sweep can exceed its interval on slow head units.
        // Leave an idle gap instead of running overdue sweeps back-to-back.
        // The separate fast/event-driven telemetry paths are unchanged.
        pollScheduler.scheduleWithFixedDelay(() -> {
            try {
                if (!collectAllFromScheduler(schedulerGeneration)) return;
                // Log when data actually changes
                BydVehicleData d = snapshot.get();
                if (d != null) {
                    String hash = String.format("%.1f|%.2f|%.1f/%.1f/%.1f|%.3f/%.3f",
                        d.socPercent, d.voltage12v, d.highCellTempC, d.lowCellTempC, d.avgCellTempC,
                        d.highCellVoltage, d.lowCellVoltage);
                    if (!hash.equals(lastSummaryHash)) {
                        logger.info("Data changed: SOC=" + d.socPercent + "% 12V=" + d.voltage12v + "V" +
                            " Temp=" + d.highCellTempC + "/" + d.lowCellTempC + "/" + d.avgCellTempC + "°C" +
                            " CellV=" + d.highCellVoltage + "/" + d.lowCellVoltage + "V");
                        lastSummaryHash = hash;
                    }
                }
            } catch (Throwable t) {
                logger.debug("Poll error: " + t.getMessage());
            }
        }, interval, interval, java.util.concurrent.TimeUnit.MILLISECONDS);
        logger.info("BydDataPoll started at " + (interval / 1000) + "s (ACC "
                + (accIsOn ? "ON" : "OFF") + ")");
    }

    public synchronized void stop() {
        // Make shutdown a publication barrier for charging transitions, charging-rate callbacks,
        // and occupancy samples. A callback that already passed its optimistic outer check either
        // finishes before these locks are acquired or fails its final check after initialized=false.
        boolean stopDiLink5Bridge = diLink5ProducerActive;
        boolean resetDiLink5State = diLink5ProducerActive || diLink5BridgeConsumer;
        deactivateCallbackPublication();
        diLink5ProducerActive = false;
        diLink5BridgeConsumer = false;
        if (resetDiLink5State) {
            diLink5BridgeReceivedAtElapsedMs = 0L;
            diLink5DynamicsObservedAtElapsedMs = 0L;
            diLink5EnergyFeedback = -1;
            diLink5DoorLockState = DOOR_STATE_INVALID;
            lastPolledDoorState.clear();
            resetDiLink5TyreFreshness();
        }
        diLink5WakeRecoveryRequested.set(false);
        lastDiLink5ListenerEventElapsedMs = 0L;
        lastDiLink5ListenerRecoveryElapsedMs = 0L;
        pollSchedulerGeneration.incrementAndGet();
        if (pollScheduler != null) {
            pollScheduler.shutdownNow();
            pollScheduler = null;
        }
        cancelPersistedDaemonEnergyReconciliation(true);
        if (safetyBeltDevice != null) {
            if (BydDeviceHelper.unregisterSafetyBeltListener(safetyBeltDevice)) {
                registeredHandles.remove(safetyBeltDevice);
                activeSafetyBeltListenerDevice = null;
                activeSafetyBeltListenerGeneration = safetyBeltListenerGeneration.incrementAndGet();
            }
        }
        resetPassengerSeatbeltState();
        stopFastDynamicsPoll();
        unregisterPlugEdgeReceiver();
        if (stopDiLink5Bridge) {
            snapshot.set(null);
            at.greenchili.surfmate.byd.dilink5.Dilink5TelemetryBridge.stop();
        }
    }

    void registerPlugEdgeReceiver() {
        if (context == null) return;
        // Idempotent — re-init flow tears down and re-registers.
        unregisterPlugEdgeReceiver();
        plugEdgeReceiver = new android.content.BroadcastReceiver() {
            @Override
            public void onReceive(android.content.Context ctx, android.content.Intent intent) {
                if (intent == null || intent.getAction() == null) return;
                long lifecycleGeneration = callbackLifecycleGeneration.get();
                if (!isCallbackLifecycleCurrent(lifecycleGeneration)) return;
                switch (intent.getAction()) {
                    case android.content.Intent.ACTION_POWER_CONNECTED:
                        synchronized (chargingEdgePublishLock) {
                            if (!isCallbackLifecycleCurrent(lifecycleGeneration)) return;
                            at.greenchili.surfmate.monitor.ChargingDetector.getInstance()
                                    .onPowerConnected();
                        }
                        break;
                    case android.content.Intent.ACTION_POWER_DISCONNECTED:
                        publishChargingGunEdge(
                                null, -1L, lifecycleGeneration,
                                1, chargingObservationOrder.begin());
                        break;
                }
            }
        };
        try {
            android.content.IntentFilter f = new android.content.IntentFilter();
            f.addAction(android.content.Intent.ACTION_POWER_CONNECTED);
            f.addAction(android.content.Intent.ACTION_POWER_DISCONNECTED);
            context.registerReceiver(plugEdgeReceiver, f);
            logger.info("Plug-edge receiver registered (CONNECTED/DISCONNECTED)");
        } catch (Exception e) {
            logger.debug("registerPlugEdgeReceiver failed: " + e.getMessage());
            plugEdgeReceiver = null;
        }
    }

    private void unregisterPlugEdgeReceiver() {
        if (context == null || plugEdgeReceiver == null) return;
        try {
            context.unregisterReceiver(plugEdgeReceiver);
        } catch (Exception ignored) {}
        plugEdgeReceiver = null;
    }

    /**
     * Resolve one HAL device, with FALLBACK TIERS for the case where the singleton accessor we have
     * always used returns null.
     *
     * <p>Tier 1 is unchanged ({@code Device.getInstance(ctx)}), so a vehicle that works today
     * resolves on the first attempt and takes a byte-identical path — the fallbacks are pure
     * addition and cannot regress it. Tiers 2-3 ({@code DeviceManager.getDevice(type)}, then direct
     * construction) come from a reference app's own device-init ladder; we previously had only
     * tier 1, so on a trim where the singleton is null we ended up with no handle at all and every
     * getter on that device returned nothing in lockstep. That is exactly the pattern a BEV capture
     * showed for the whole charging surface at once.
     *
     * <p>The tier that won is logged once per device so a single capture identifies which
     * acquisition route a trim needs.
     */
    Object initDevice(String className, String shortName) {
        Object device = BydDeviceHelper.getDevice(className, context);
        boolean viaFallback = false;
        if (device == null) {
            // Tier 2/3. A deviceType cannot be known before we hold an instance, so pass MIN_VALUE
            // and let resolveDeviceFallback substitute a LEARNED type when one was recorded on an
            // earlier pass — that is what makes its manager tier reachable at all (it is otherwise
            // statically dead, since this is its only caller).
            device = BydManagerChannel.resolveDeviceFallback(context, className, Integer.MIN_VALUE);
            if (device != null) {
                viaFallback = true;
                logger.info("initDevice[" + shortName + "]: recovered via fallback tier"
                        + " (getInstance returned null)");
            }
        }
        if (device != null) {
            // Learn this class's HAL type while we hold a live handle. Read off the instance
            // because the bundled stubs report placeholder types, so a hardcoded table would be
            // wrong. Feeds the manager acquisition tier and the manager-level reads.
            BydManagerChannel.rememberDeviceType(className, device);
            // Tag a fallback-acquired handle so it stays DISTINGUISHABLE in the diagnostic dump.
            // availableDevices is the project's "is the HAL alive" readout (snapshot JSON + the
            // "N devices" health line); listing a fallback handle identically to a real singleton
            // would collapse the very "no handle" vs "handle but dead" distinction this whole
            // change set was reasoned from — a future capture would read 17/17 available with the
            // charging surface still NaN and no way to tell which case it was.
            availableDevices.add(viaFallback ? shortName + "(fallback)" : shortName);
            // ACTIVATION. Reference behaviour is to explicitly enable each telemetry device before
            // polling it; we never did. Harmless when the HAL does not require it (the call simply
            // reports a non-zero code or is absent), and decisive if it does.
            //
            // The RESULT IS DELIBERATELY IGNORED. Activation is advisory: the overwhelmingly common
            // case is a HAL that needs no enabling and answers non-zero (or has no such method at
            // all), and treating that as "device unusable" would drop every device on every trim
            // that works today — a catastrophic regression to buy a theoretical gain. The outcome
            // is logged per device instead, so a capture still shows whether activation mattered.
            try {
                BydManagerChannel.enableDevice(context, device, shortName);
            } catch (Throwable t) {
                logger.debug("enableDevice[" + shortName + "] threw: " + t.getMessage());
            }
        } else {
            unavailableDevices.add(shortName);
        }
        return device;
    }

    /**
     * Initialize the multimedia device with multiple context strategies.
     * BYDAutoMultimediaDevice does NOT extend AbsBYDAutoDevice — it's a separate class
     * that connects to a binder service and may require a specific package identity.
     */
    Object initMultimediaDevice() {
        String className = "android.hardware.bydauto.multimedia.BYDAutoMultimediaDevice";

        // Strategy 1: Use our normal context (works for all other devices)
        Object device = BydDeviceHelper.getDevice(className, context);
        if (device != null) {
            availableDevices.add("Multimedia");
            return device;
        }

        // Strategy 2: Try with a proper app context for at.greenchili.surfmate
        // The daemon runs via app_process with a synthetic context. But the actual app
        // is installed — createPackageContext gives us a real app context with proper
        // service bindings that the multimedia device might need.
        try {
            android.content.Context appPkgCtx = context.createPackageContext(
                "at.greenchili.surfmate",
                android.content.Context.CONTEXT_INCLUDE_CODE | android.content.Context.CONTEXT_IGNORE_SECURITY);
            if (appPkgCtx != null) {
                device = BydDeviceHelper.getDevice(className, appPkgCtx);
                if (device != null) {
                    logger.info("Multimedia device OK via at.greenchili.surfmate package context");
                    availableDevices.add("Multimedia");
                    return device;
                }
            }
        } catch (Exception e) {
            logger.debug("Multimedia strategy 2 (surfmate package context) failed: " + e.getMessage());
        }

        // Strategy 3: Try with system context directly (with timeout — can deadlock)
        try {
            final Object[] result = new Object[1];
            Thread t = new Thread(() -> {
                try {
                    Class<?> atClass = Class.forName("android.app.ActivityThread");
                    java.lang.reflect.Method currentAt = atClass.getMethod("currentActivityThread");
                    Object at = currentAt.invoke(null);
                    if (at != null) {
                        java.lang.reflect.Method getSystemContext = atClass.getMethod("getSystemContext");
                        android.content.Context sysCtx = (android.content.Context) getSystemContext.invoke(at);
                        if (sysCtx != null) {
                            result[0] = BydDeviceHelper.getDevice(className, sysCtx);
                        }
                    }
                } catch (Exception e) {
                    logger.debug("Multimedia strategy 3 inner: " + e.getMessage());
                }
            }, "MultimediaInit-SysCtx");
            t.setDaemon(true);
            t.start();
            t.join(3000); // 3s timeout — abort if it hangs
            if (t.isAlive()) {
                logger.warn("Multimedia strategy 3 timed out (3s) — skipping to avoid freeze");
                t.interrupt();
            } else if (result[0] != null) {
                device = result[0];
                logger.info("Multimedia device OK via system context");
                availableDevices.add("Multimedia");
                return device;
            }
        } catch (Exception e) {
            logger.debug("Multimedia strategy 3 (system context) failed: " + e.getMessage());
        }

        // Strategy 4: Try a DIFFERENT context object than the one already tried.
        // The daemon's PermissionBypassContext.getApplicationContext() returns the
        // wrapper itself (so its BYD-permission overrides survive SDK re-normalization),
        // which means getApplicationContext() == context here and would make this
        // fallback a no-op. Unwrap to the underlying base context in that case so
        // Strategy 4 genuinely tries a distinct handle. Compare identity to skip when
        // there's nothing new to try.
        try {
            android.content.Context appCtx = context.getApplicationContext();
            if (appCtx == context && context instanceof android.content.ContextWrapper) {
                android.content.Context base = ((android.content.ContextWrapper) context).getBaseContext();
                if (base != null) appCtx = base;
            }
            if (appCtx != null && appCtx != context) {
                device = BydDeviceHelper.getDevice(className, appCtx);
                if (device != null) {
                    logger.info("Multimedia device OK via alternate (app/base) context");
                    availableDevices.add("Multimedia");
                    return device;
                }
            }
        } catch (Exception e) {
            logger.debug("Multimedia strategy 4 (app/base context) failed: " + e.getMessage());
        }

        unavailableDevices.add("Multimedia");
        return null;
    }
}
