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
 * Teil von {@link BydDataCollector}: DiLink-5-Brücke, Frische der Fremddaten, Ladekanten erhalten, Snapshot veröffentlichen.
 *
 * <p>Q-5 (0.1.43.41): Die frühere Riesendatei ist nur aufgeteilt, nicht umgebaut. Die Kette
 * {@code BydDataCollectorBasis} → Teilklassen → {@code BydDataCollector} ist ein einziges Objekt;
 * Zustand liegt in der Basis, statische Felder und Typen im Kern. Keine Logik hier ändern,
 * ohne die Codekarte (Abschnitt byd/) zu lesen.
 */
public abstract class BydDataCollectorDiLink5 extends BydDataCollectorBasis {

    BydDataCollectorDiLink5() {}


    static BydVehicleData clearStaleDiLink5VehicleFields(BydVehicleData current) {
        if (current == null) return null;
        BydVehicleData.Builder cleared = new BydVehicleData.Builder()
                .vin(current.vin)
                .engineCode(current.engineCode)
                .lightKnownMask(BydVehicleData.LIGHT_KNOWN_NONE)
                .wiperState(BydVehicleData.UNAVAILABLE)
                .autoWiperState(BydVehicleData.UNAVAILABLE)
                .availableDevices(current.availableDevices == null
                        ? null : current.availableDevices.clone())
                .unavailableDevices(current.unavailableDevices == null
                        ? null : current.unavailableDevices.clone());
        cleared.timestamp = current.timestamp;
        return cleared.buildPreservingTimestamp();
    }

    static BydVehicleData clearStaleDiLink5DrivingFields(BydVehicleData current) {
        if (current == null
                || (Double.isNaN(current.speedKmh)
                    && current.gearMode == BydVehicleData.UNAVAILABLE
                    && current.accelPercent == BydVehicleData.UNAVAILABLE
                    && current.brakePercent == BydVehicleData.UNAVAILABLE
                    && Double.isNaN(current.steeringAngleDegrees))) {
            return current;
        }
        return current.toBuilder()
                .speedKmh(Double.NaN)
                .gearMode(BydVehicleData.UNAVAILABLE)
                .accelPercent(BydVehicleData.UNAVAILABLE)
                .brakePercent(BydVehicleData.UNAVAILABLE)
                .steeringAngleDegrees(Double.NaN)
                .buildPreservingTimestamp();
    }

    static boolean isNewerDiLink5Message(
            long currentEpoch, long currentSequence,
            long incomingEpoch, long incomingSequence) {
        return incomingEpoch > 0L && incomingSequence > 0L
                && (incomingEpoch > currentEpoch
                    || (incomingEpoch == currentEpoch
                        && incomingSequence > currentSequence));
    }

    static boolean isDiLink5IngressFresh(long nowElapsedMs, long sentElapsedMs) {
        long age = nowElapsedMs - sentElapsedMs;
        return sentElapsedMs > 0L && age >= -5_000L
                && age < DILINK5_INGRESS_MAX_DELAY_MS;
    }

    static boolean isDiLink5DynamicObservationFresh(
            long nowElapsedMs, long observedAtElapsedMs) {
        long age = nowElapsedMs - observedAtElapsedMs;
        return observedAtElapsedMs > 0L && age >= 0L
                && age <= DILINK5_DYNAMIC_MAX_AGE_MS;
    }

    public static long observedAtFromAge(long nowElapsedMs, long ageMs) {
        return ageMs >= 0L && ageMs < nowElapsedMs
                ? nowElapsedMs - ageMs : 0L;
    }

    public boolean acceptDiLink5Telemetry(
            BydVehicleData incoming,
            long sourceEpoch,
            long sequence,
            long sentElapsedMs,
            long dynamicsObservedAtElapsedMs,
            boolean charging,
            int energyFeedback,
            int doorLockState,
            int[] doorStates) {
        if (incoming == null || !isDiLink5Vehicle() || isMainAppProcess()) return false;
        long nowElapsed = SystemClock.elapsedRealtime();
        if (!isDiLink5IngressFresh(nowElapsed, sentElapsedMs)) return false;
        long sampleElapsed = Math.min(nowElapsed, sentElapsedMs);
        long remainingMs =
                diLink5AutomationLeaseRemainingMs(nowElapsed, sampleElapsed);
        if (remainingMs <= 0L) return false;
        long acceptedDynamicsObservedAt =
                dynamicsObservedAtElapsedMs <= sampleElapsed
                        && isDiLink5DynamicObservationFresh(
                                nowElapsed, dynamicsObservedAtElapsedMs)
                        ? dynamicsObservedAtElapsedMs : 0L;
        BydVehicleData acceptedIncoming =
                acceptedDynamicsObservedAt > 0L
                        ? incoming : clearStaleDiLink5DrivingFields(incoming);
        int[] normalizedDoorStates = normalizeDiLink5DoorStates(doorStates);

        BydVehicleData previous;
        synchronized (diLink5IngressLock) {
            if (!isNewerDiLink5Message(
                    diLink5TelemetrySourceEpoch, diLink5TelemetrySequence,
                    sourceEpoch, sequence)) {
                return false;
            }
            diLink5TelemetrySourceEpoch = sourceEpoch;
            diLink5TelemetrySequence = sequence;
            diLink5BridgeReceivedAtElapsedMs = sampleElapsed;
            diLink5DynamicsObservedAtElapsedMs = acceptedDynamicsObservedAt;
            previous = snapshot.getAndSet(acceptedIncoming);
            diLink5BridgeConsumer = true;
            if (energyFeedback >= 0 && energyFeedback <= 2) {
                diLink5EnergyFeedback = energyFeedback;
            }
            if (doorLockState == DOOR_STATE_UNLOCK
                    || doorLockState == DOOR_STATE_LOCK) {
                diLink5DoorLockState = doorLockState;
            }
            initialized = true;
        }

        return at.greenchili.surfmate.automation.Automations.withStateExpiry(
                System.currentTimeMillis() + remainingMs,
                () -> {
                    at.greenchili.surfmate.monitor.ChargingDetector detector =
                            at.greenchili.surfmate.monitor.ChargingDetector.getInstance();
                    detector.acceptExternalVerdict(
                            charging, "dilink5-telemetry",
                            remainingMs);

                    if (previous != null
                            && previous.chargingState
                                    != acceptedIncoming.chargingState
                            && acceptedIncoming.chargingState
                                    != BydVehicleData.UNAVAILABLE) {
                        notifyChargingStateListeners(
                                previous.chargingState,
                                acceptedIncoming.chargingState);
                    }
                    if (previous == null
                            || !java.util.Arrays.equals(
                                    previous.doorLockStatus,
                                    acceptedIncoming.doorLockStatus)) {
                        notifyLockSnapshotListeners(acceptedIncoming);
                    }
                    publishAutomationSnapshot(acceptedIncoming);
                    publishDiLink5StateSamples(
                            energyFeedback, doorLockState, normalizedDoorStates);
                    return true;
                });
    }

    static int[] normalizeDiLink5DoorStates(int[] states) {
        if (states == null) return null;
        int[] normalized = new int[7];
        java.util.Arrays.fill(normalized, BydVehicleData.UNAVAILABLE);
        for (int i = 0; i < normalized.length && i < states.length; i++) {
            if (states[i] == BodyworkConstants.STATE_OPEN
                    || states[i] == BodyworkConstants.STATE_CLOSED) {
                normalized[i] = states[i];
            }
        }
        return normalized;
    }

    private void publishDiLink5StateSamples(
            int energyFeedback, int doorLockState, int[] doorStates) {
        if (energyFeedback >= 0 && energyFeedback <= 2) {
            at.greenchili.surfmate.automation.Automations.update(
                    at.greenchili.surfmate.automation.condition.BydEvent.ENERGY_REGEN,
                    energyFeedback == 0 ? "standard"
                            : energyFeedback == 1 ? "high" : "max",
                    true);
        }
        if (doorLockState == DOOR_STATE_UNLOCK
                || doorLockState == DOOR_STATE_LOCK) {
            at.greenchili.surfmate.automation.Automations.update(
                    at.greenchili.surfmate.automation.condition.BydEvent.LOCK,
                    doorLockState == DOOR_STATE_LOCK ? "locked" : "unlocked",
                    true);
        }
        if (doorStates == null) return;
        for (int i = 0; i < doorStates.length; i++) {
            if (doorStates[i] != BydVehicleData.UNAVAILABLE) {
                notePassengerDoorStateForSeatbelt(i + 1, doorStates[i]);
                at.greenchili.surfmate.automation.condition.DoorEvent.acceptSample(
                        i + 1, doorStates[i]);
            }
        }
    }

    public boolean acceptDiLink5VehicleEvent(
            String event,
            int area,
            int value,
            long sourceEpoch,
            long sequence,
            long sentElapsedMs) {
        if (event == null || !isDiLink5Vehicle() || isMainAppProcess()) return false;
        long nowElapsed = SystemClock.elapsedRealtime();
        if (!isDiLink5IngressFresh(nowElapsed, sentElapsedMs)) return false;
        long sampleElapsed = Math.min(nowElapsed, sentElapsedMs);
        long remainingMs =
                diLink5AutomationLeaseRemainingMs(nowElapsed, sampleElapsed);
        if (remainingMs <= 0L) return false;
        synchronized (diLink5IngressLock) {
            if (!isNewerDiLink5Message(
                    diLink5EventSourceEpoch, diLink5EventSequence,
                    sourceEpoch, sequence)) {
                return false;
            }
            diLink5EventSourceEpoch = sourceEpoch;
            diLink5EventSequence = sequence;
        }

        return at.greenchili.surfmate.automation.Automations.withStateExpiry(
                System.currentTimeMillis() + remainingMs,
                () -> {
        switch (event) {
            case "door":
                if (area < 1 || area > 7 || (value != 0 && value != 1)) return false;
                notifyDoorStateListeners(area, value);
                return true;
            case "doorLock":
                if (area < 1 || area > 7 || value < 0 || value > 2) return false;
                notifyDoorLockListeners(area, value);
                return true;
            case "adas": {
                int validBits = BS_LEFT_BIT | BS_RIGHT_BIT
                        | RCTA_LEFT_BIT | RCTA_RIGHT_BIT
                        | DOW_LEFT_BIT | DOW_RIGHT_BIT;
                if (value == 0 || (value & ~validBits) != 0) return false;
                for (int bit = BS_LEFT_BIT; bit <= DOW_RIGHT_BIT; bit <<= 1) {
                    if ((value & bit) != 0) {
                        at.greenchili.surfmate.automation.condition.BlindSpotEvent.onAlert(bit);
                    }
                }
                return true;
            }
            case "regen":
                if (value < 0 || value > 2) return false;
                diLink5EnergyFeedback = value;
                at.greenchili.surfmate.automation.Automations.update(
                        at.greenchili.surfmate.automation.condition.BydEvent.ENERGY_REGEN,
                        value == 0 ? "standard" : value == 1 ? "high" : "max");
                return true;
            case "lock":
                if (value != DOOR_STATE_UNLOCK && value != DOOR_STATE_LOCK) return false;
                diLink5DoorLockState = value;
                at.greenchili.surfmate.automation.Automations.update(
                        at.greenchili.surfmate.automation.condition.BydEvent.LOCK,
                        value == DOOR_STATE_LOCK ? "locked" : "unlocked");
                return true;
            case "seatbeltDriver":
            case "seatbeltPassenger":
                if (value != 0 && value != 1) return false;
                at.greenchili.surfmate.automation.condition.EventData key =
                        "seatbeltDriver".equals(event)
                                ? at.greenchili.surfmate.automation.condition.BydEvent.SEATBELT_DRIVER
                                : at.greenchili.surfmate.automation.condition.BydEvent.SEATBELT_PASSENGER;
                at.greenchili.surfmate.automation.Automations.updateObservedEdge(
                        key, value == 1 ? "on" : "off");
                return true;
            case "occupantPassenger":
                if (value != 0 && value != 1) return false;
                at.greenchili.surfmate.automation.condition.BydEvent
                        .publishPassengerOccupancy(value);
                return true;
            case "occupantDriver":
                if (value != 1) return false;
                at.greenchili.surfmate.automation.condition.BydEvent
                        .publishDriverOccupancy(value);
                return true;
            default:
                return false;
        }
                });
    }

    BydVehicleData diLink5AutomationFallback() {
        if (!isDiLink5BridgeConsumer()) return null;
        long age = SystemClock.elapsedRealtime() - diLink5BridgeReceivedAtElapsedMs;
        return age >= 0L
                && age <= DILINK5_AUTOMATION_MAX_AGE_MS
                ? snapshot.get() : null;
    }

    BydVehicleData diLink5DynamicFallback() {
        return isDiLink5DynamicObservationFresh(
                SystemClock.elapsedRealtime(),
                diLink5DynamicsObservedAtElapsedMs)
                ? diLink5AutomationFallback() : null;
    }

    /**
     * Return the latest bridged DiLink5 gear with its original source timestamp.
     * Freshness is deliberately left to the caller; re-reading a cached snapshot
     * must never make that gear look newly observed.
     */
    public DiLink5GearObservation readDiLink5GearObservation() {
        if (!isDiLink5Vehicle() || isMainAppProcess()) return null;
        synchronized (diLink5IngressLock) {
            BydVehicleData current = snapshot.get();
            if (!diLink5BridgeConsumer
                    || diLink5DynamicsObservedAtElapsedMs <= 0L
                    || current == null
                    || !isValidGearMode(current.gearMode)) {
                return null;
            }
            return new DiLink5GearObservation(
                    current.gearMode, diLink5DynamicsObservedAtElapsedMs);
        }
    }

    boolean isDiLink5BridgeConsumer() {
        return diLink5BridgeConsumer && isDiLink5Vehicle() && !isMainAppProcess();
    }

    static boolean isDiLink5AutomationSnapshotFresh(long nowMs, long receivedAtMs) {
        long age = nowMs - receivedAtMs;
        return receivedAtMs > 0L && age >= 0L
                && age <= DILINK5_AUTOMATION_MAX_AGE_MS;
    }

    static boolean isFreshDiLink5Observation(long nowMs, long observedAtMs) {
        long age = nowMs - observedAtMs;
        return observedAtMs > 0L && age >= 0L
                && age <= DILINK5_AUTOMATION_MAX_AGE_MS;
    }

    static long diLink5AutomationLeaseRemainingMs(long nowMs, long receivedAtMs) {
        if (!isDiLink5AutomationSnapshotFresh(nowMs, receivedAtMs)) return -1L;
        return DILINK5_AUTOMATION_MAX_AGE_MS - (nowMs - receivedAtMs);
    }

    /**
     * Run a daemon-side vehicle publisher only while its DiLink5 bridge sample is fresh, and
     * make every state it publishes expire with that sample rather than with the poll time.
     * Other modes and the app-process producer retain their existing behavior.
     */
    public void runWithDiLink5AutomationFreshness(Runnable publisher) {
        if (publisher == null) return;
        if (!isDiLink5Vehicle() || isMainAppProcess()) {
            publisher.run();
            return;
        }
        long remainingMs = diLink5AutomationLeaseRemainingMs(
                SystemClock.elapsedRealtime(), diLink5BridgeReceivedAtElapsedMs);
        if (!diLink5BridgeConsumer || remainingMs <= 0L) return;
        at.greenchili.surfmate.automation.Automations.withStateExpiry(
                System.currentTimeMillis() + remainingMs,
                () -> {
                    publisher.run();
                    return null;
                });
    }

    static boolean bridgeHasDevice(BydVehicleData data, String deviceName) {
        if (data == null || data.availableDevices == null) return false;
        for (String available : data.availableDevices) {
            if (deviceName.equals(available)
                    || (available != null && available.startsWith(deviceName + "("))) {
                return true;
            }
        }
        return false;
    }

    static BydVehicleData preserveNewerChargingEdge(BydVehicleData collected,
                                                     BydVehicleData latest,
                                                     long versionAtStart,
                                                     long versionNow) {
        return preserveNewerChargingEdges(collected, latest,
                versionAtStart, versionNow, versionAtStart, versionNow);
    }

    static BydVehicleData preserveNewerChargingEdges(BydVehicleData collected,
                                                      BydVehicleData latest,
                                                      long bmsVersionAtRead,
                                                      long bmsVersionNow,
                                                      long gunVersionAtRead,
                                                      long gunVersionNow) {
        return preserveNewerChargingEdges(collected, latest,
                bmsVersionAtRead, bmsVersionNow,
                gunVersionAtRead, gunVersionNow, 0L, 0L);
    }

    static BydVehicleData preserveNewerChargingEdges(BydVehicleData collected,
                                                      BydVehicleData latest,
                                                      long bmsVersionAtRead,
                                                      long bmsVersionNow,
                                                      long gunVersionAtRead,
                                                      long gunVersionNow,
                                                      long typeVersionAtRead,
                                                      long typeVersionNow) {
        if (collected == null || latest == null) return collected;
        boolean newerBms = bmsVersionAtRead != bmsVersionNow;
        boolean newerGun = gunVersionAtRead != gunVersionNow;
        boolean newerType = typeVersionAtRead != typeVersionNow;
        if (!newerBms && !newerGun && !newerType) return collected;
        BydVehicleData.Builder merged = collected.toBuilder();
        if (newerBms) {
            merged.chargingState(latest.chargingState)
                    .chargingStateAtMs(latest.chargingStateAtMs);
        }
        if (newerGun) {
            merged.chargingGunState(latest.chargingGunState);
        }
        if (newerType) {
            merged.chargingType(latest.chargingType);
        }
        int effectiveGun = newerGun ? latest.chargingGunState : collected.chargingGunState;
        int effectiveType = newerType ? latest.chargingType : collected.chargingType;
        merged.vtolCharging(effectiveGun == 5 || effectiveType == 3);
        return merged.build();
    }

    static void refreshChargingLifecycleContext(BydVehicleData.Builder target,
                                                BydVehicleData latest) {
        refreshChargingLifecycleContext(target, latest, true, true, true);
    }

    static void refreshChargingLifecycleContext(BydVehicleData.Builder target,
                                                BydVehicleData latest,
                                                boolean refreshBms,
                                                boolean refreshGun,
                                                boolean refreshType) {
        if (target == null || latest == null) return;
        if (refreshBms) {
            target.chargingState(latest.chargingState)
                    .chargingStateAtMs(latest.chargingStateAtMs);
        }
        if (refreshGun) target.chargingGunState(latest.chargingGunState);
        if (refreshType) target.chargingType(latest.chargingType);
        target.vtolCharging(target.chargingGunState == 5 || target.chargingType == 3);
    }

    static BydVehicleData clearChargingRateFields(BydVehicleData current,
                                                  boolean preserveExternalCounter) {
        return clearChargingRateFields(current, preserveExternalCounter, false);
    }

    static BydVehicleData clearChargingRateFields(BydVehicleData current,
                                                  boolean preserveExternalCounter,
                                                  boolean preserveFinishedMovementBaselines) {
        if (current == null) return null;
        BydVehicleData.Builder cleared = current.toBuilder()
                .chargingPowerKw(Double.NaN)
                .chargePowerKw(Double.NaN)
                .clusterChargePowerKw(Double.NaN)
                .enginePowerKw(Double.NaN);
        if (!preserveExternalCounter) {
            cleared.externalChargingPowerKw(Double.NaN);
        }
        if (!preserveFinishedMovementBaselines) {
            cleared.clearChargingRateMovement();
        }
        return cleared.build();
    }

    static BydVehicleData preserveNewerChargingRateClear(BydVehicleData collected,
                                                         BydVehicleData latest,
                                                         long versionAtStart,
                                                         long versionNow) {
        if (collected == null || latest == null || versionAtStart == versionNow) {
            return collected;
        }
        return collected.toBuilder()
                .chargingPowerKw(latest.chargingPowerKw)
                .chargingPowerAtMs(latest.chargingPowerAtMs)
                .chargingPowerChangedAtMs(latest.chargingPowerChangedAtMs)
                .chargingPowerLastObservedKw(latest.chargingPowerLastObservedKw)
                .externalChargingPowerKw(latest.externalChargingPowerKw)
                .externalChargingPowerAtMs(latest.externalChargingPowerAtMs)
                .externalChargingPowerChangedAtMs(latest.externalChargingPowerChangedAtMs)
                .externalChargingPowerLastObservedKw(
                        latest.externalChargingPowerLastObservedKw)
                .chargePowerKw(latest.chargePowerKw)
                .chargePowerAtMs(latest.chargePowerAtMs)
                .chargePowerChangedAtMs(latest.chargePowerChangedAtMs)
                .chargePowerLastObservedKw(latest.chargePowerLastObservedKw)
                .clusterChargePowerKw(latest.clusterChargePowerKw)
                .clusterChargePowerAtMs(latest.clusterChargePowerAtMs)
                .clusterChargePowerChangedAtMs(latest.clusterChargePowerChangedAtMs)
                .clusterChargePowerLastObservedKw(latest.clusterChargePowerLastObservedKw)
                .enginePowerKw(latest.enginePowerKw)
                .enginePowerAtMs(latest.enginePowerAtMs)
                .build();
    }

    public static boolean isValidChargingType(
            int chargingType, boolean diLink5) {
        return chargingType >= 0
                && (!diLink5
                    || !isDiLink5UnavailableRail(chargingType));
    }

    static boolean isDiLink5UnavailableRail(int value) {
        return value < 0 || value == 65534 || value == 65535;
    }

    BydVehicleData publishCollectedSnapshot(BydVehicleData collected,
                                                     ChargingObservationVersions observed,
                                                     long pollGeneration) {
        if (isDiLink5DaemonProcess()) return snapshot.get();
        synchronized (chargingEdgePublishLock) {
            if (pollGeneration < lastPublishedChargingPollGeneration) {
                return snapshot.get(); // a newer concurrent poll already won
            }
            BydVehicleData previous = snapshot.get();
            BydVehicleData merged = preserveNewerChargingEdges(
                    collected, previous,
                    observed.bmsObservation, chargingObservationOrder.latestBms(),
                    observed.gunObservation, chargingObservationOrder.latestGun(),
                    observed.type, chargingTypeVersion.get());
            boolean newerCapacity = observed.capacity != capacityEdgeVersion.get();
            // A terminal poll is newer lifecycle evidence than any live-rate callback admitted
            // after its hardware read but before this final publication. Counters remain eligible
            // for their final tail, but live device/external/engine rates must not cross that fence.
            boolean newerDevicePower = !observed.terminalRateBarrier
                    && observed.devicePower != devicePowerEdgeVersion.get();
            boolean newerExternalPower =
                    (!observed.terminalRateBarrier
                            || ChargeSourceClassifier.isCounter(
                                    ChargeSourceClassifier.SRC_EXTERNAL))
                    && (!observed.externalPowerObserved
                            || observed.externalPower != externalPowerEdgeVersion.get());
            boolean newerEnginePower = !observed.terminalRateBarrier
                    && (!observed.enginePowerObserved
                            || observed.enginePower != enginePowerEdgeVersion.get());
            boolean newerRateClear =
                    observed.rateClear != chargingRateClearVersion.get();
            if (newerRateClear) {
                merged = preserveNewerChargingRateClear(
                        merged, previous, observed.rateClear, chargingRateClearVersion.get());
            }
            if (previous != null && (newerCapacity || newerDevicePower
                    || newerExternalPower || newerEnginePower)) {
                BydVehicleData.Builder latestValues = merged.toBuilder();
                if (newerCapacity) {
                    latestValues.chargingCapacityKwh(previous.chargingCapacityKwh);
                }
                if (newerDevicePower) {
                    latestValues.chargingPowerKw(previous.chargingPowerKw)
                            .chargingPowerAtMs(previous.chargingPowerAtMs)
                            .chargingPowerChangedAtMs(previous.chargingPowerChangedAtMs)
                            .chargingPowerLastObservedKw(
                                    previous.chargingPowerLastObservedKw);
                }
                if (newerExternalPower) {
                    latestValues.externalChargingPowerKw(previous.externalChargingPowerKw)
                            .externalChargingPowerAtMs(previous.externalChargingPowerAtMs)
                            .externalChargingPowerChangedAtMs(
                                    previous.externalChargingPowerChangedAtMs)
                            .externalChargingPowerLastObservedKw(
                                    previous.externalChargingPowerLastObservedKw);
                }
                if (newerEnginePower) {
                    latestValues.enginePowerKw(previous.enginePowerKw)
                            .enginePowerAtMs(previous.enginePowerAtMs);
                }
                merged = latestValues.build();
            }
            BydVehicleData published;
            try (at.greenchili.surfmate.monitor.ChargingDetector.PublicationMutation ignored =
                         at.greenchili.surfmate.monitor.ChargingDetector.beginPublicationMutation()) {
                snapshot.set(merged);
                lastPublishedChargingPollGeneration = pollGeneration;
                // Confirm every successful hardware read, not only a snapshot edge. A positive
                // callback publishes into the snapshot before the next poll, so edge-only delivery
                // skipped the very poll that was supposed to corroborate a genuine reconnect.
                boolean stableGunObservation = observed.connectionObserved
                        && observed.gunObservation == chargingObservationOrder.latestGun()
                        && merged != null;
                boolean stableTypeObservation = observed.typeObserved
                        && observed.type == chargingTypeVersion.get() && merged != null;
                boolean stableBmsObservation = observed.bmsObserved
                        && observed.bmsObservation == chargingObservationOrder.latestBms();
                boolean cohesivePowerObservation =
                        observed.bmsObservation == chargingObservationOrder.latestBms()
                        && observed.gunObservation == chargingObservationOrder.latestGun()
                        && observed.type == chargingTypeVersion.get();
                // Snapshot publication and detector delivery are one externally fenced handoff.
                pushChargingEvidence(merged, observed,
                        stableGunObservation, stableTypeObservation,
                        stableBmsObservation, cohesivePowerObservation);
                published = snapshot.get();
                at.greenchili.surfmate.monitor.ChargingDetector detector =
                        at.greenchili.surfmate.monitor.ChargingDetector.getInstance();
                if (published != null && isPhev(published)
                        && detector.isCharging()
                        && !detector.isTerminalSessionBarrierActive()) {
                    // Resolver proof state is part of the same externally-observable charging
                    // publication. Keep it inside this mutation so a terminal callback cannot
                    // publish a stable stop between detector delivery and proof installation.
                    at.greenchili.surfmate.monitor.VehicleDataMonitor.observePhevSessionRateProofs(
                            published, detector.getLastSessionStartedAtMs(),
                            System.currentTimeMillis());
                }
            }
            publishAutomationSnapshot(published);
            return published;
        }
    }

    /**
     * Publish a callback that does not own charging fields without restoring an older charging
     * snapshot. Most HAL listeners build from a snapshot before acquiring any shared lock; a
     * FINISHED/gun-out/power callback can land in between that read and write.
     */
    BydVehicleData publishNonChargingSnapshot(BydVehicleData candidate) {
        if (candidate == null) return null;
        if (isDiLink5DaemonProcess()) return snapshot.get();
        synchronized (chargingEdgePublishLock) {
            BydVehicleData latest = snapshot.get();
            if (latest == null) {
                snapshot.set(candidate);
                publishAutomationSnapshot(candidate);
                return candidate;
            }
            // This callback owns no charging field. Always merge the complete charging surface from
            // the current snapshot; comparing only the primary power fields allowed a stale callback
            // candidate to roll back mode, percent, remaining time, or charger/wireless state.
            candidate = candidate.toBuilder()
                    .chargingState(latest.chargingState)
                    .chargingStateAtMs(latest.chargingStateAtMs)
                    .chargingGunState(latest.chargingGunState)
                    .chargerWorkState(latest.chargerWorkState)
                    .chargingMode(latest.chargingMode)
                    .chargingType(latest.chargingType)
                    .vtolCharging(latest.vtolCharging)
                    .chargingPowerKw(latest.chargingPowerKw)
                    .chargingPowerAtMs(latest.chargingPowerAtMs)
                    .chargingPowerChangedAtMs(latest.chargingPowerChangedAtMs)
                    .chargingPowerLastObservedKw(latest.chargingPowerLastObservedKw)
                    .externalChargingPowerKw(latest.externalChargingPowerKw)
                    .externalChargingPowerAtMs(latest.externalChargingPowerAtMs)
                    .externalChargingPowerChangedAtMs(
                            latest.externalChargingPowerChangedAtMs)
                    .externalChargingPowerLastObservedKw(
                            latest.externalChargingPowerLastObservedKw)
                    .chargingCapacityKwh(latest.chargingCapacityKwh)
                    .chargePowerKw(latest.chargePowerKw)
                    .chargePowerAtMs(latest.chargePowerAtMs)
                    .chargePowerChangedAtMs(latest.chargePowerChangedAtMs)
                    .chargePowerLastObservedKw(latest.chargePowerLastObservedKw)
                    .clusterChargePowerKw(latest.clusterChargePowerKw)
                    .clusterChargePowerAtMs(latest.clusterChargePowerAtMs)
                    .clusterChargePowerChangedAtMs(latest.clusterChargePowerChangedAtMs)
                    .clusterChargePowerLastObservedKw(
                            latest.clusterChargePowerLastObservedKw)
                    .enginePowerKw(latest.enginePowerKw)
                    .enginePowerAtMs(latest.enginePowerAtMs)
                    .chargingRestTimeHours(latest.chargingRestTimeHours)
                    .chargingRestTimeMinutes(latest.chargingRestTimeMinutes)
                    .chargingPercent(latest.chargingPercent)
                    .wirelessChargingLeftState(latest.wirelessChargingLeftState)
                    .wirelessChargingRightState(latest.wirelessChargingRightState)
                    .wirelessChargingStatus(latest.wirelessChargingStatus)
                    .insideTempC(latest.insideTempC, latest.insideTempReadAt)
                    .klimaSollwertC(latest.klimaSollwertC, latest.klimaSollwertReadAt)
                    .build();
            snapshot.set(candidate);
            publishAutomationSnapshot(candidate);
            return candidate;
        }
    }

    void publishAutomationSnapshot(BydVehicleData published) {
        if (published == null) return;
        if (isDiLink5ProducerActive()) {
            at.greenchili.surfmate.byd.dilink5.Dilink5TelemetryBridge.publish(
                    published,
                    diLink5DynamicsObservedAtElapsedMs,
                    at.greenchili.surfmate.monitor.ChargingDetector.getInstance().isCharging(),
                    diLink5EnergyFeedback,
                    diLink5DoorLockState,
                    snapshotDiLink5DoorStates());
            return;
        }
        if (isDiLink5Vehicle() && isMainAppProcess()) {
            return;
        }
        try {
            at.greenchili.surfmate.automation.condition.BydEvent.bydEvent(published);
        } catch (Throwable t) {
            logger.debug("Automation snapshot publish error: " + t.getMessage());
        }
    }

    private int[] snapshotDiLink5DoorStates() {
        int[] states = new int[7];
        java.util.Arrays.fill(states, BydVehicleData.UNAVAILABLE);
        for (int area = 1; area <= states.length; area++) {
            Integer state = lastPolledDoorState.get(area);
            if (state != null) states[area - 1] = state;
        }
        return states;
    }

    /** Check if the collector has been initialized. */
    public boolean isInitialized() {
        return initialized;
    }

    /** Context currently backing this process's vehicle SDK handles. */
    public Context getRuntimeContext() {
        return context;
    }
}
