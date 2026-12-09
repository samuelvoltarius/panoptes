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
 * Teil von {@link BydDataCollector}: Ladequellen, Zählerstände, Ladezustand, Instrument, Getriebe.
 *
 * <p>Q-5 (0.1.43.41): Die frühere Riesendatei ist nur aufgeteilt, nicht umgebaut. Die Kette
 * {@code BydDataCollectorBasis} → Teilklassen → {@code BydDataCollector} ist ein einziges Objekt;
 * Zustand liegt in der Basis, statische Felder und Typen im Kern. Keine Logik hier ändern,
 * ohne die Codekarte (Abschnitt byd/) zu lesen.
 */
public abstract class BydDataCollectorLaden extends BydDataCollectorAntrieb {

    BydDataCollectorLaden() {}


    /**
     * Single entry point for storing any charging power/energy source.
     *
     * <p>Every such source now passes through here so that the admission gate and the unit
     * interpretation are defined exactly once. Previously the poll path and the listener path
     * for the SAME accessor applied different rules — one divided by 100, the other did not —
     * so the value the rest of the daemon saw depended on which fired last.
     *
     * <p>The gate is the load-bearing part. A charging value is only meaningful while a cable is
     * actually delivering, so we require either a charging-direction gun assertion or a live
     * fused verdict, and refuse a terminal BMS state. Without this a counter that keeps its
     * value with the gun out is admitted as a live reading and never ages out — the exact
     * mechanism behind phantom charging power and phantom sessions.
     *
     * @param raw the RAW getter value, with no scaling applied
     */
    private void storeChargingSource(BydVehicleData.Builder b, String source, double raw,
                                     ChargeSourceSink sink) {
        if (!isRawChargingSourceValueAdmissibleForCurrentDrivetrain(source, raw)) return;
        // BREAK THE CIRCULARITY. The gate below consults ChargingDetector, and the detector's own
        // L3 inference reads the very fields this gate controls — so on the case L3 exists to catch
        // (PHEV parked, BMS stuck at IDLE, gunState UNAVAILABLE, no plug broadcast) nothing would
        // ever be admitted, L3 could never fire, and a real charge would record nothing at all.
        //
        // The detector is given the raw reading through a channel the gate does NOT control. It is
        // evidence for the "is a charge happening" question only; it never becomes a published rate
        // or persisted energy, so a stale or wrong-unit value cannot reach a number the user sees.
        // SENTINELS AND OUT-OF-ENVELOPE VALUES ARE FILTERED FIRST — including before the detector's
        // movement channel below. A getter that flaps between a failure code and a real reading
        // "moves" on every poll, and feeding that to the detector would manufacture charging evidence
        // out of a broken accessor. Only plausible readings may count as movement.
        // 104857.5 and the large negatives are the documented BYD failure codes; 65535 is
        // BMS-unavailable. The bound admits a HECTOWATT reading's full range, because the unit is not
        // known here: a raw 700 is either an impossible 700 kW or an ordinary 7.0 kW three-phase AC
        // charge, and bounding at 500 silently discarded the latter before it could be calibrated
        // against the counter slope. Downstream still bounds the RESOLVED rate at 500 kW.
        if (!allowsRawChargingEvidence(b.chargingGunState, b.vtolCharging)) {
            if (forwardFinalCounterAfterGunOut(
                    source, raw, b.chargingGunState, b.vtolCharging)) {
                // Keep the final value available to the close path, but do not execute any normal
                // source pipeline below this branch.
                sink.accept(raw);
            }
            return;
        }

        boolean gunCharging = b.chargingGunState == 2
                || b.chargingGunState == 3 || b.chargingGunState == 4;
        boolean dischargingState = b.chargingState == 3 || b.chargingState == 11;
        boolean terminalState = isTerminalChargingState(b.chargingState);
        boolean finishedConnected = b.chargingState == 2 && gunCharging;
        boolean finishedConnectedRate =
                finishedConnected && canPreserveFinishedConnectedRate(source);
        if (shouldObserveRawChargingSignal(b.chargingState, finishedConnectedRate)) {
            try {
                at.greenchili.surfmate.monitor.ChargingDetector.getInstance()
                        .observeRawChargingSignal(source, raw);
            } catch (Throwable ignored) { /* detector not up yet */ }
        }
        boolean terminalBarrierActive = isTerminalChargingBarrierActive();
        boolean sessionLive = false;
        try {
            sessionLive = at.greenchili.surfmate.monitor.ChargingDetector.getInstance().isCharging();
        } catch (Throwable ignored) { /* detector not up yet -> treat as idle */ }

        // ONE EXEMPTION: a confirmed-COUNTER energy total at a TERMINAL state. The gate exists to stop a
        // stale RATE being published, but an energy total read as the session ends is the session's final
        // figure — and the close path runs on a slower thread, so refusing it left the tail between the
        // last accepted observation and the end uncounted. Still refused when the gun is OUT, which is
        // where a counter's value stops belonging to this session.
        // Applies to EITHER energy counter. Restricting it to the external source was arbitrary — the
        // capacity counter is the DOCUMENTED per-session total and uses this same gate, so its final
        // callback was still dropped and its tail lost. The test is "is this an energy total", not "which
        // accessor is it".
        boolean terminalCounterTail = allowsTerminalCounterTail(b.chargingState)
                && !dischargingState && !gunOutForSource(b)
                && isFinalEnergyCounterSource(source);
        if (terminalState) {
            if (terminalCounterTail) {
                // Final kWh is accounting data, not another behavioral sample. Forward it without
                // letting a frozen post-FINISHED value train either classifier or generic slope.
                if (terminalBarrierActive) {
                    forwardFinalEnergyCounterToDatabase(source, raw);
                } else {
                    forwardEnergyCounterObservation(source, raw);
                }
                sink.accept(raw);
            } else if (finishedConnectedRate) {
                // Preserve a previously-classified live rate for the independently corroborated taper
                // path, but do not let post-FINISHED repeats or jitter mutate classification/resolution.
                sink.accept(raw);
            }
            return;
        }
        if (!shouldClassifyChargingSource(b.chargingState, terminalBarrierActive)) {
            if (isFinalEnergyCounterSource(source)) {
                forwardFinalEnergyCounterToDatabase(source, raw);
                sink.accept(raw);
            }
            return;
        }
        if (!(gunCharging || sessionLive)) {
            return;
        }

        // Let the source declare what it is from how it moves. Only observed inside the gate,
        // so a value read with the gun out can never shape the verdict.
        ChargeSourceClassifier.observeWhileCharging(source, raw);
        ChargeSourceClassifier.Kind sourceKind = ChargeSourceClassifier.kindOf(source);
        // The DB buffers UNKNOWN external values provisionally and clears them if this source becomes
        // RATE. Only a confirmed counter is also admitted to scale calibration and session energy.
        forwardCounterObservation(source, sourceKind, raw);
        // Advance this source's slope HERE, at observation time. getChargingState() is a read path
        // hit by HTTP/MQTT/ABRP/the sampler, so letting it advance the slope made the derived kW a
        // function of poll cadence rather than of the telemetry.
        try {
            at.greenchili.surfmate.monitor.ChargeRateResolver.observe(source, raw);
        } catch (Throwable ignored) {}
        sink.accept(raw);
    }

    /**
     * Listener-path twin of {@link #storeChargingSource}. The HAL callbacks write straight into
     * the published snapshot rather than into a Builder, so they need the same gate applied
     * against the CURRENT snapshot's gun/BMS state.
     *
     * <p>This exists because the listener path used to admit values the poll path would have
     * rejected — same accessor, different rules, last writer wins. A callback is not evidence
     * that a cable is delivering: the HAL keeps firing them with the gun out on some firmware.
     *
     * @param raw the RAW callback value, with no scaling applied
     * @return the accepted value, or NaN when the gate refused it
     */
    double admitChargingCallback(BydVehicleData current, String source, double raw) {
        if (current == null
                || !isRawChargingSourceValueAdmissibleForCurrentDrivetrain(source, raw)) {
            return Double.NaN;
        }
        if (!allowsRawChargingEvidence(current.chargingGunState, current.vtolCharging)) {
            return forwardFinalCounterAfterGunOut(
                    source, raw, current.chargingGunState, current.vtolCharging)
                    ? raw : Double.NaN;
        }

        boolean gunCharging = current.chargingGunState == 2
                || current.chargingGunState == 3 || current.chargingGunState == 4;
        boolean dischargingState = current.chargingState == 3 || current.chargingState == 11;
        boolean terminalState = isTerminalChargingState(current.chargingState);
        boolean finishedConnected = current.chargingState == 2 && gunCharging;
        boolean finishedConnectedRate =
                finishedConnected && canPreserveFinishedConnectedRate(source);
        // Feed L3's movement channel before the live-session gate, exactly as the poll path does.
        // Terminal counters and fault/timeout values are excluded; only a classified connected
        // FINISHED rate may supply the post-finish movement required by the taper proof.
        if (shouldObserveRawChargingSignal(current.chargingState, finishedConnectedRate)) {
            try {
                at.greenchili.surfmate.monitor.ChargingDetector.getInstance()
                        .observeRawChargingSignal(source, raw);
            } catch (Throwable ignored) { /* detector not up yet */ }
        }
        boolean terminalBarrierActive = isTerminalChargingBarrierActive();
        boolean sessionLive = false;
        try {
            sessionLive = at.greenchili.surfmate.monitor.ChargingDetector.getInstance().isCharging();
        } catch (Throwable ignored) {}

        // Same terminal exemption as the poll path: a confirmed-COUNTER energy total arriving as the
        // session ends is that session's final figure, and the close path runs on a slower thread. Having
        // it only on the poll path meant a trim that reports by CALLBACK still lost its tail. Refused once
        // the gun is OUT, where a counter's value stops belonging to this session.
        boolean terminalCounterTail = allowsTerminalCounterTail(current.chargingState)
                && !dischargingState
                && current.chargingGunState != 1 && isFinalEnergyCounterSource(source);
        if (terminalState) {
            if (terminalCounterTail) {
                if (terminalBarrierActive) {
                    forwardFinalEnergyCounterToDatabase(source, raw);
                } else {
                    forwardEnergyCounterObservation(source, raw);
                }
                return raw;
            }
            return finishedConnectedRate ? raw : Double.NaN;
        }
        if (!shouldClassifyChargingSource(current.chargingState, terminalBarrierActive)) {
            if (isFinalEnergyCounterSource(source)) {
                forwardFinalEnergyCounterToDatabase(source, raw);
                return raw;
            }
            return Double.NaN;
        }
        if (!(gunCharging || sessionLive)) {
            return Double.NaN;
        }

        ChargeSourceClassifier.observeWhileCharging(source, raw);
        ChargeSourceClassifier.Kind sourceKind = ChargeSourceClassifier.kindOf(source);
        forwardCounterObservation(source, sourceKind, raw);
        // Same reason as the poll path: the slope is advanced at observation time only.
        try {
            at.greenchili.surfmate.monitor.ChargeRateResolver.observe(source, raw);
        } catch (Throwable ignored) {}
        return raw;
    }

    /** True for the documented BYD failure/unavailable codes that share the numeric channel. */
    static boolean isChargePowerSentinel(double v) {
        return v == 104857.5
                || v == 65535.0
                || v == -10011.0
                || v == BydFeatureIds.INVALID_VALUE
                || v == BydFeatureIds.INVALID_VALUE_2
                || v == Integer.MIN_VALUE;
    }

    /**
     * The dedicated SDK method reads charging property 740506 directly. Some older SDK surfaces
     * expose a compatibility alias, which remains a fallback.
     * A numeric zero is an answered reading and must not fall through to another potentially stale
     * alias.
     */
    static ChargingPowerReading readChargingDevicePower(Object device) {
        Object value = BydDeviceHelper.callGetter(device, "getChargingPower");
        if (value instanceof Number) {
            return new ChargingPowerReading(
                    ((Number) value).doubleValue(), "getChargingPower");
        }
        value = BydDeviceHelper.callGetter(device, "getChargePower");
        if (value instanceof Number) {
            return new ChargingPowerReading(
                    ((Number) value).doubleValue(), "getChargePower");
        }
        return new ChargingPowerReading(Double.NaN, null);
    }

    private ChargingCapacityReading readChargingCapacity() {
        if (chargingDevice == null) {
            return new ChargingCapacityReading(Double.NaN, null);
        }
        try {
            Object value = BydDeviceHelper.callGetter(chargingDevice, "getChargingCapacity");
            if (value instanceof Number) {
                return new ChargingCapacityReading(
                        ((Number) value).doubleValue(), "getChargingCapacity");
            }
        } catch (Exception e) {
            logger.debug("getChargingCapacity error: " + e.getMessage());
        }
        try {
            Object value = BydDeviceHelper.callGetProbing(
                    chargingDevice, BydFeatureIds.CHARGING_CHARGE_CAPACITY);
            if (value != null) {
                return new ChargingCapacityReading(
                        BydDeviceHelper.getDoubleValue(value), "featureId(0x27C00018)");
            }
        } catch (Exception e) {
            logger.debug("charging-capacity feature ID error: " + e.getMessage());
        }
        return new ChargingCapacityReading(Double.NaN, null);
    }

    private void logChargingCapacityOutcome(ChargingCapacityReading reading) {
        if (reading.isValid()) {
            if (!loggedChargeCapacitySource) {
                loggedChargeCapacitySource = true;
                logger.info("Charged-energy counter alive via " + reading.source
                        + ": " + reading.kwh + " kWh");
            }
            return;
        }
        if (loggedChargeCapacityAbsent) return;
        loggedChargeCapacityAbsent = true;
        logger.info(reading.source == null
                ? "Charged-energy counter unavailable (getter and feature id both silent)"
                  + " — session energy falls back to integration/SOC"
                : "Charged-energy counter answered OUT OF DOMAIN via " + reading.source
                  + ": " + reading.kwh + " (expected 0.."
                  + CHARGING_CAPACITY_MAX_KWH + " kWh) — rejected, falling back");
    }

    static boolean isValidFinalCounterValue(String source, double raw) {
        if (!Double.isFinite(raw) || raw < 0.0 || isChargePowerSentinel(raw)) return false;
        if (ChargeSourceClassifier.SRC_CAPACITY.equals(source)) {
            return raw <= CHARGING_CAPACITY_MAX_KWH;
        }
        return ChargeSourceClassifier.SRC_EXTERNAL.equals(source) && raw <= 500.0;
    }

    static double reconcileTerminalCounterObservation(
            String source, double existing, double observed) {
        if (!isValidFinalCounterValue(source, observed)) return existing;
        // Counter order comes from the serialized observation path, not numeric magnitude. A valid
        // lower reading can be the first sample after a register wrap or BMS/session reset.
        return observed;
    }

    /**
     * Read only known energy counters while a terminal edge owns the publication lock. The detector
     * is notified after this returns, so its five-second authoritative-stop drain cannot expire before
     * a getter-only counter is observed. These values bypass behavioral training and raw movement:
     * they are final accounting observations, never evidence that charging is still active.
     */
    BydVehicleData collectFinalChargeCountersLocked(BydVehicleData current) {
        if (current == null) return null;

        BydVehicleData.Builder finalValues = current.toBuilder();
        boolean updated = false;

        ChargingCapacityReading capacity = readChargingCapacity();
        logChargingCapacityOutcome(capacity);
        if (capacity.isValid()) {
            double finalCapacity = reconcileTerminalCounterObservation(
                    ChargeSourceClassifier.SRC_CAPACITY,
                    current.chargingCapacityKwh, capacity.kwh);
            forwardEnergyCounterObservation(
                    ChargeSourceClassifier.SRC_CAPACITY, finalCapacity);
            finalValues.chargingCapacityKwh(finalCapacity);
            capacityEdgeVersion.incrementAndGet();
            updated = true;
        }

        if (instrumentDevice != null
                && ChargeSourceClassifier.isCounter(ChargeSourceClassifier.SRC_EXTERNAL)) {
            try {
                Object value = BydDeviceHelper.callGetter(
                        instrumentDevice, "getExternalChargingPower");
                if (value instanceof Number) {
                    double raw = ((Number) value).doubleValue();
                    if (isValidFinalCounterValue(
                            ChargeSourceClassifier.SRC_EXTERNAL, raw)) {
                        double finalExternal = reconcileTerminalCounterObservation(
                                ChargeSourceClassifier.SRC_EXTERNAL,
                                current.externalChargingPowerKw, raw);
                        forwardEnergyCounterObservation(
                                ChargeSourceClassifier.SRC_EXTERNAL, finalExternal);
                        finalValues.externalChargingPowerKw(finalExternal)
                                .externalChargingPowerAtMs(System.currentTimeMillis());
                        externalPowerEdgeVersion.incrementAndGet();
                        updated = true;
                    }
                }
            } catch (Exception e) {
                logger.debug("final external charge-counter read error: " + e.getMessage());
            }
        }

        if (!updated) return current;
        BydVehicleData published = finalValues.build();
        snapshot.set(published);
        return published;
    }

    /**
     * Settle counter callbacks that linearized before an accepted terminal observation. This path is
     * accounting-only: it never invokes the normal callback admission path, raw detector evidence,
     * source classification, or the generic rate resolver.
     */
    BydVehicleData reconcileReservedFinalCountersLocked(
            BydVehicleData current, long terminalObservation,
            long lifecycleGeneration, boolean sessionWasLive) {
        CounterReservationBatch batch = chargingObservationOrder.settleCounterCallbacks(
                terminalObservation, lifecycleGeneration, sessionWasLive);
        if (!sessionWasLive || (!batch.hasCapacity && !batch.hasExternal)) return current;

        BydVehicleData.Builder finalValues = current != null ? current.toBuilder() : null;
        if (batch.hasCapacity) {
            double existing = current != null
                    ? current.chargingCapacityKwh : Double.NaN;
            double finalCapacity = reconcileTerminalCounterObservation(
                    ChargeSourceClassifier.SRC_CAPACITY, existing, batch.capacityKwh);
            forwardEnergyCounterObservation(
                    ChargeSourceClassifier.SRC_CAPACITY, finalCapacity);
            if (finalValues != null) finalValues.chargingCapacityKwh(finalCapacity);
            capacityEdgeVersion.incrementAndGet();
        }
        if (batch.hasExternal) {
            double existing = current != null
                    ? current.externalChargingPowerKw : Double.NaN;
            double finalExternal = reconcileTerminalCounterObservation(
                    ChargeSourceClassifier.SRC_EXTERNAL, existing, batch.externalKwh);
            forwardEnergyCounterObservation(
                    ChargeSourceClassifier.SRC_EXTERNAL, finalExternal);
            if (finalValues != null) {
                finalValues.externalChargingPowerKw(finalExternal)
                        .externalChargingPowerAtMs(batch.externalAtMs);
            }
            externalPowerEdgeVersion.incrementAndGet();
        }

        if (finalValues == null) return current;
        BydVehicleData published = finalValues.build();
        snapshot.set(published);
        return published;
    }

    ChargingObservationVersions collectChargingOrdered(BydVehicleData.Builder b) {
        synchronized (chargingEdgePublishLock) {
            // The builder may have been created before a callback updated the snapshot. Refresh the
            // edge-owned fields before reading hardware so a failed getter cannot restore that older
            // seed. Callbacks cannot interleave until both hardware observations are complete.
            BydVehicleData latest = snapshot.get();
            refreshChargingLifecycleContext(b, latest);
            ChargingPollEvidence pollEvidence = collectCharging(b);
            boolean terminalRateBarrier = publishTerminalPollFence(b, pollEvidence);
            return new ChargingObservationVersions(
                    bmsEdgeVersion.get(), gunEdgeVersion.get(),
                    pollEvidence.bmsObserved
                            ? pollEvidence.bmsObservation
                            : chargingObservationOrder.latestBms(),
                    pollEvidence.connectionObserved
                            ? pollEvidence.gunObservation
                            : chargingObservationOrder.latestGun(),
                    chargingTypeVersion.get(),
                    capacityEdgeVersion.get(), devicePowerEdgeVersion.get(),
                    chargingRateClearVersion.get(),
                    pollEvidence.connectionObserved, pollEvidence.typeObserved,
                    pollEvidence.powerIsCharging,
                    pollEvidence.bmsObserved, pollEvidence.observedBmsState,
                    terminalRateBarrier);
        }
    }

    /**
     * Publish only the lifecycle portion of a terminal hardware poll before releasing the charging
     * publication lock. Power callbacks capture lifecycle versions before waiting for this lock; a
     * callback already queued is rejected by the version advance, while one dispatched afterward
     * sees the terminal snapshot and fails the live-rate admission gate.
     */
    private boolean publishTerminalPollFence(BydVehicleData.Builder b,
                                             ChargingPollEvidence evidence) {
        boolean authoritativeGun = evidence.connectionObserved
                && (b.chargingGunState == 1 || b.chargingGunState == 5);
        boolean authoritativeBms = evidence.bmsObserved
                && isTerminalChargingState(evidence.observedBmsState);
        // chargingType=3 is an independent V2L assertion. A power callback can be dispatched after
        // this getter advances chargingTypeVersion but before the poll publishes its final snapshot;
        // without a fence it sees matching versions plus the old non-V2L snapshot and is retained
        // as newer live charging power. Publish export context and clear rates before releasing the
        // lock so type-derived V2L dominates that callback exactly like gunState=5.
        boolean authoritativeTypeExport =
                evidence.typeObserved && b.chargingType == 3;
        if (!authoritativeGun && !authoritativeBms && !authoritativeTypeExport) return false;

        if (authoritativeGun) gunEdgeVersion.incrementAndGet();
        if (authoritativeBms) bmsEdgeVersion.incrementAndGet();
        chargingRateClearVersion.incrementAndGet();
        clearDevicePowerCallbackOriginLocked();

        boolean preserveExternalCounter =
                ChargeSourceClassifier.isCounter(ChargeSourceClassifier.SRC_EXTERNAL);
        b.chargingPowerKw(Double.NaN)
                .chargePowerKw(Double.NaN)
                .clusterChargePowerKw(Double.NaN)
                .enginePowerKw(Double.NaN);
        if (!preserveExternalCounter) {
            b.externalChargingPowerKw(Double.NaN);
        }

        try (at.greenchili.surfmate.monitor.ChargingDetector.PublicationMutation ignored =
                     at.greenchili.surfmate.monitor.ChargingDetector.beginPublicationMutation()) {
            BydVehicleData current = snapshot.get();
            BydVehicleData published = current;
            boolean sessionWasLive = current != null
                    && (current.chargingState == 1
                        || at.greenchili.surfmate.monitor.ChargingDetector
                                .getInstance().isCharging());
            if (current != null) {
                BydVehicleData.Builder fenced = current.toBuilder();
                if (evidence.connectionObserved) {
                    fenced.chargingGunState(b.chargingGunState);
                }
                if (evidence.typeObserved) {
                    fenced.chargingType(b.chargingType);
                }
                if (evidence.bmsObserved) {
                    fenced.chargingState(evidence.observedBmsState)
                            .chargingStateAtMs(b.chargingStateAtMs);
                }
                fenced.vtolCharging(b.chargingGunState == 5 || b.chargingType == 3);
                boolean preserveFinishedMovementBaselines = authoritativeBms
                        && evidence.observedBmsState == 2
                        && !authoritativeGun && !authoritativeTypeExport;
                published = clearChargingRateFields(
                        fenced.build(), preserveExternalCounter,
                        preserveFinishedMovementBaselines);
                snapshot.set(published);
            }

            long terminalObservation = 0L;
            if (authoritativeBms) {
                terminalObservation = evidence.bmsObservation;
            }
            if (authoritativeGun && b.chargingGunState == 1) {
                terminalObservation = Math.max(
                        terminalObservation, evidence.gunObservation);
            }
            if (terminalObservation > 0L) {
                published = reconcileReservedFinalCountersLocked(
                        published, terminalObservation,
                        callbackLifecycleGeneration.get(), sessionWasLive);
            }
            if (evidence.terminalCapacityObserved
                    && isValidFinalCounterValue(
                            ChargeSourceClassifier.SRC_CAPACITY,
                            b.chargingCapacityKwh)) {
                // The poll read occurs after every callback reservation settled above. Preserve that
                // chronology even when the newer value is lower because the register wrapped/reset.
                double finalCapacity = reconcileTerminalCounterObservation(
                        ChargeSourceClassifier.SRC_CAPACITY,
                        published != null
                                ? published.chargingCapacityKwh : Double.NaN,
                        b.chargingCapacityKwh);
                forwardEnergyCounterObservation(
                        ChargeSourceClassifier.SRC_CAPACITY, finalCapacity);
                if (published != null) {
                    published = published.toBuilder()
                            .chargingCapacityKwh(finalCapacity)
                            .build();
                    snapshot.set(published);
                }
                capacityEdgeVersion.incrementAndGet();
            }

            // Close the detector half of the terminal handoff before exposing a stable collector
            // generation. The complete poll below will deliver the same observation atomically
            // again; these idempotent calls exist to eliminate the early terminal-snapshot gap.
            at.greenchili.surfmate.monitor.ChargingDetector detector =
                    at.greenchili.surfmate.monitor.ChargingDetector.getInstance();
            if (authoritativeGun) {
                detector.confirmConnectionState(
                        b.chargingGunState, b.chargingGunState == 5);
            } else if (authoritativeTypeExport) {
                detector.confirmV2lState(true);
            } else if (authoritativeBms) {
                detector.confirmBmsState(evidence.observedBmsState);
            }
        }
        return true;
    }

    void collectInstrumentOrdered(BydVehicleData.Builder b,
                                          ChargingObservationVersions observed) {
        synchronized (chargingEdgePublishLock) {
            BydVehicleData latest = snapshot.get();
            refreshChargingLifecycleContext(
                    b, latest,
                    observed.bms != bmsEdgeVersion.get(),
                    observed.gun != gunEdgeVersion.get(),
                    observed.type != chargingTypeVersion.get());
            if (latest != null) {
                b.externalChargingPowerKw(latest.externalChargingPowerKw)
                        .externalChargingPowerAtMs(latest.externalChargingPowerAtMs)
                        .externalChargingPowerChangedAtMs(
                                latest.externalChargingPowerChangedAtMs)
                        .externalChargingPowerLastObservedKw(
                                latest.externalChargingPowerLastObservedKw)
                        .chargePowerKw(latest.chargePowerKw)
                        .chargePowerAtMs(latest.chargePowerAtMs)
                        .chargePowerChangedAtMs(latest.chargePowerChangedAtMs)
                        .chargePowerLastObservedKw(latest.chargePowerLastObservedKw)
                        .clusterChargePowerKw(latest.clusterChargePowerKw)
                        .clusterChargePowerAtMs(latest.clusterChargePowerAtMs)
                        .clusterChargePowerChangedAtMs(
                                latest.clusterChargePowerChangedAtMs)
                        .clusterChargePowerLastObservedKw(
                                latest.clusterChargePowerLastObservedKw);
            }
            collectInstrument(b);
            observed.externalPower = externalPowerEdgeVersion.get();
            observed.externalPowerObserved = true;
        }
    }

    void collectEngineOrdered(BydVehicleData.Builder b,
                                      ChargingObservationVersions observed) {
        synchronized (chargingEdgePublishLock) {
            BydVehicleData latest = snapshot.get();
            refreshChargingLifecycleContext(
                    b, latest,
                    observed.bms != bmsEdgeVersion.get(),
                    observed.gun != gunEdgeVersion.get(),
                    observed.type != chargingTypeVersion.get());
            if (latest != null) {
                b.enginePowerKw(latest.enginePowerKw)
                        .enginePowerAtMs(latest.enginePowerAtMs);
            }
            collectEngine(b);
            observed.enginePower = enginePowerEdgeVersion.get();
            observed.enginePowerObserved = true;
        }
    }

    private ChargingPollEvidence collectCharging(BydVehicleData.Builder b) {
        ChargingPollEvidence evidence = new ChargingPollEvidence();
        int observedChargingState = BydVehicleData.UNAVAILABLE;
        boolean chargingStateApplied = false;
        // Power.isCharging belongs to a different HAL device and remains usable even when the
        // ChargingDevice handle disappears during a manager restart.
        if (powerDevice != null) {
            try {
                Object pic = BydDeviceHelper.callGetter(powerDevice, "isCharging");
                evidence.powerIsCharging = decodePowerIsCharging(pic);
            } catch (Exception e) {
                logger.debug("collectCharging Power.isCharging error: " + e.getMessage());
            }
        }

        // These are per-read values. A missing handle must not turn the previous CHARGING/rate
        // snapshot into a fresh observation on every poll.
        b.chargingPowerKw(Double.NaN);
        if (chargingDevice == null) {
            b.chargingState(BydVehicleData.UNAVAILABLE)
                    .chargingGunState(BydVehicleData.UNAVAILABLE)
                    .chargingType(BydVehicleData.UNAVAILABLE)
                    .vtolCharging(false);
            return isDiLink5Vehicle()
                    ? applyDiLink5Charging(b, evidence) : evidence;
        }
        try {
            // Named getters for init read
            long gunObservation = chargingObservationOrder.begin();
            Object gunState = BydDeviceHelper.callGetter(chargingDevice, "getChargingGunState");
            if (gunState instanceof Number) {
                int observedGun = ((Number) gunState).intValue();
                if (observedGun >= 1 && observedGun <= 5) {
                    chargingObservationOrder.recordGunPoll(gunObservation);
                    b.chargingGunState(observedGun);
                    evidence.connectionObserved = true;
                    evidence.gunObservation = gunObservation;
                }
            }

            Object charger = BydDeviceHelper.callGetter(
                    chargingDevice, "getChargerWorkState");
            if (charger instanceof Number) {
                int value = ((Number) charger).intValue();
                if (!isDiLink5Vehicle()
                        || !isDiLink5UnavailableRail(value)) {
                    b.chargerWorkState(value);
                }
            }

            // Resolve V2L before reading any positive charging source. Otherwise this same poll can
            // feed export-period values into the classifier/resolver before the mode flag is known.
            int previousType = b.chargingType;
            if (isDiLink5Vehicle()) {
                b.chargingType(BydVehicleData.UNAVAILABLE);
            }
            Object type = BydDeviceHelper.callGetter(chargingDevice, "getChargingType");
            if (type instanceof Number) {
                int observedType = ((Number) type).intValue();
                if (isValidChargingType(
                        observedType, isDiLink5Vehicle())) {
                    b.chargingType(observedType);
                    evidence.typeObserved = true;
                    if (observedType != previousType) {
                        chargingTypeVersion.incrementAndGet();
                    }
                }
            }
            boolean isVtol = b.chargingGunState == 5 || b.chargingType == 3;
            b.vtolCharging(isVtol);

            // BYDAutoPowerDevice.isCharging() — independent ground truth from
            // the power MCU. Used by ChargingDetector as the L2 cross-check
            // that catches the PHEV "BMS stuck at 15 IDLE while charging" bug.
            // Tri-state: null when the device is unavailable or the call fails.
            if (isVtol) evidence.powerIsCharging = Boolean.FALSE;

            // Read into a local before publishing it to the builder. Both the feature-id and the
            // named-getter fallback below can fail,
            // and toBuilder() carries the previous poll's value forward — so a BMS that stops
            // answering left chargingState pinned at whatever it last said. Pinned at CHARGING(1) that
            // is worse than a blank: it is L1, the authoritative fusion layer, so the detector keeps a
            // finished session alive indefinitely on a dead accessor. UNAVAILABLE is the honest input
            // (the detector treats it as ambiguous and falls through to L2/L3), and it is what
            // powerIsCharging above already does by resetting to null each poll.
            // Feature ID for battery device state, fallback to named getter
            try {
                long bmsObservation = chargingObservationOrder.begin();
                Object val = BydDeviceHelper.callGet(chargingDevice, BydFeatureIds.CHARGING_BATTERY_DEVICE_STATE, Integer.class);
                if (val != null) {
                    int raw = BydDeviceHelper.getIntValue(val);
                    if (isValidChargingBmsState(raw)) {
                        observedChargingState = raw;
                        evidence.bmsObservation = bmsObservation;
                    }
                }
            } catch (Exception e) {
                logger.debug("collectCharging batteryState feature ID error: " + e.getMessage());
            }
            if (observedChargingState == BydVehicleData.UNAVAILABLE) {
                long bmsObservation = chargingObservationOrder.begin();
                Object battState = BydDeviceHelper.callGetter(chargingDevice, "getBatteryManagementDeviceState");
                if (battState instanceof Number) {
                    int raw = ((Number) battState).intValue();
                    if (isValidChargingBmsState(raw)) {
                        observedChargingState = raw;
                        evidence.bmsObservation = bmsObservation;
                    }
                }
            }
            // The setter stamps only a real transition. Avoiding an intermediate UNAVAILABLE write is
            // what makes chargingStateAtMs the actual FINISHED boundary instead of "this poll".
            b.chargingState(observedChargingState);
            chargingStateApplied = true;
            if (observedChargingState != BydVehicleData.UNAVAILABLE) {
                chargingObservationOrder.recordBmsPoll(evidence.bmsObservation);
                evidence.bmsObserved = true;
                evidence.observedBmsState = observedChargingState;
            }

            // Charging power from the dedicated SDK getter. Older SDK generations expose a
            // compatibility alias, but the framework-defined method is always preferred.
            // Sentinel filter: SDK reports up to ±500 kW; reject anything beyond.
            // Listener callbacks (onChargingPowerChanged) keep this fresh between polls.
            // Reset BEFORE the read, like its siblings. A null/failed getter left toBuilder() carrying
            // the previous poll's value forward with nothing to age it out — and on a PHEV whose rate
            // arrives by callback that stale figure stayed selected and sampled. The callback re-populates
            // it within the same cycle when the device is genuinely alive, so a working trim loses nothing.
            ChargingPowerReading power = readChargingDevicePower(chargingDevice);
            boolean getterPowerPublished = false;
            if (power.answered()) {
                double kw = power.raw;
                if (!loggedChargingPowerGetterSource) {
                    loggedChargingPowerGetterSource = true;
                    logger.info("Charging-device power getter answered via "
                            + power.getter + ": raw=" + kw);
                }
                // Signed by contract: negative is discharge (V2L), which is not charging.
                // Keep the sign here; the consumer rejects negatives rather than abs()-ing them.
                if (Math.abs(kw) > 0.01) {
                    storeChargingSource(b, ChargeSourceClassifier.SRC_DEVICE, kw,
                            v -> b.chargingPowerKw(v)
                                    .chargingPowerAtMs(System.currentTimeMillis()));
                    getterPowerPublished = Double.isFinite(b.chargingPowerKw);
                    if (getterPowerPublished) {
                        clearDevicePowerCallbackOriginLocked();
                    }
                }
            }
            if (!getterPowerPublished && !retainFreshDevicePowerCallback(b)) {
                if (power.answered() && Math.abs(power.raw) <= 0.01) {
                    // A ZERO READING IS INFORMATION: the device is answering and says no power is
                    // flowing. The only exception is a still-fresh value owned by the typed callback:
                    // several SDK variants return zero here while that callback carries the real kW.
                    // Retaining its original timestamp preserves it only for the normal freshness
                    // window; it cannot become an indefinitely sticky rate.
                    b.chargingPowerKw(Double.NaN);
                    if (allowsRawChargingEvidence(b.chargingGunState, b.vtolCharging)) {
                        try {
                            at.greenchili.surfmate.monitor.ChargingDetector.getInstance()
                                    .observeRawChargingSignal(
                                            ChargeSourceClassifier.SRC_DEVICE, 0.0);
                        } catch (Throwable ignored) {}
                    }
                }
            }

            // Targeted clear: when the BMS reports an EXPLICIT non-charging
            // terminal state (including fault and timeout states),
            // we know the previous charging session is over. Clear sticky listener-
            // delivered power so the inference layer in VehicleDataMonitor can't
            // false-trigger from leftover values. We do NOT clear on IDLE (15)
            // because that's the buggy reading some PHEV firmwares give while
            // actually charging — clearing there would break detection again.
            // We do NOT clear on disconnect-only signals (gunState==1) without a
            // BMS state agreeing, because PHEVs often leave gunState UNAVAILABLE.
            // CLEAR ON ABSENCE OF EVIDENCE, not on a specific state code. The old condition
            // listed only the terminal BMS codes (0/2/4/12), so a trim whose BMS parks at an
            // idle code the list did not name never cleared at all and carried a stale value for
            // the whole daemon uptime. That idle code is NOT drivetrain-specific — it has been
            // observed on both a PHEV and a BEV parked with the gun out — so the old condition
            // leaked phantom power on both.
            //
            // Gun-out (state 1) is unambiguous physical proof that nothing is delivering, and it
            // does not depend on the BMS agreeing. Clear when the gun is out, or on any terminal
            // code, EXCEPT while the fused detector still asserts a live session (which is the
            // firmware case where the BMS lies about an in-progress charge).
            boolean gunOut = b.chargingGunState == 1;
            boolean dischargingBms = b.chargingState == 3 || b.chargingState == 11;
            boolean terminalBms = isTerminalChargingState(b.chargingState);
            boolean detectorLive = false;
            try {
                detectorLive = at.greenchili.surfmate.monitor.ChargingDetector.getInstance().isCharging();
            } catch (Throwable ignored) {}
            if (gunOut || dischargingBms || (terminalBms && !detectorLive)) {
                clearDevicePowerCallbackOriginLocked();
                b.chargingPowerKw(Double.NaN);
                // externalChargingPowerKw is cleared ONLY while it is a RATE. Once the classifier has
                // ruled it a COUNTER it is an ENERGY TOTAL serving the same role as the capacity
                // counter below, and the reasoning there applies identically: the close path runs on a
                // slower thread, so clearing at the gun-out edge discards whatever was delivered
                // between the last tick and the unplug. A stale rate must not survive; a stale energy
                // total is still this session's true figure.
                if (!ChargeSourceClassifier.isCounter(ChargeSourceClassifier.SRC_EXTERNAL)) {
                    b.externalChargingPowerKw(Double.NaN);
                }
                // The charged-energy counter is deliberately NOT cleared here. It is an ENERGY
                // total, not a rate, so a value read after the gun comes out is still the true
                // amount this session delivered — and the session-close path runs on a different,
                // slower thread. Clearing it at the gun-out edge dropped whatever was delivered
                // between the last SoC tick and the unplug (at 150 kW, a 90 s tail is 3.75 kWh of
                // real, paid-for energy).
                //
                // It cannot go stale into the NEXT session: the accumulator re-baselines at SESSION
                // START, and the counter itself resets per session.
                // The pack-side alias remains a guarded fallback, but a carried-forward in-band
                // value could still surface after the dedicated signal disappears. Clear it with
                // its sibling rates at the physical session edge.
                b.chargePowerKw(Double.NaN);
                // The cluster rate is another guarded fallback and toBuilder() carries it between
                // polls. Clear it here so it cannot outlive the session if a later read stalls.
                b.clusterChargePowerKw(Double.NaN);
            }

            // Charging mode — getChargingMode() raw value (AC vs DC vs wireless, model-specific).
            // Stored on the snapshot; logged once on first sight then throttled at 5min.
            Object mode = BydDeviceHelper.callGetter(chargingDevice, "getChargingMode");
            if (mode instanceof Number) {
                int rawMode = ((Number) mode).intValue();
                // Filter sentinels (BMS_UNAVAILABLE=65535, INVALID values)
                if (rawMode >= 0 && rawMode < 100) {
                    b.chargingMode(rawMode);
                    long now = System.currentTimeMillis();
                    if (now - lastChargingModeLogMs > 300_000) {
                        lastChargingModeLogMs = now;
                        logger.info("getChargingMode=" + rawMode);
                    }
                }
            }

            // SDK getChargingState() — distinct from getBatteryManagementDeviceState() above.
            // Diagnostic only for now: log to verify the value space against our existing
            // chargingState (which may come from a different source).
            Object chState = BydDeviceHelper.callGetter(chargingDevice, "getChargingState");
            if (chState instanceof Number) {
                int rawState = ((Number) chState).intValue();
                if (rawState >= 0 && rawState < 100) {
                    long now = System.currentTimeMillis();
                    if (now - lastChargingStateRawLogMs > 300_000) {
                        lastChargingStateRawLogMs = now;
                        logger.debug("getChargingState=" + rawState + " (collector chargingState=" + b.chargingState + ")");
                    }
                }
            }

            // PER-SESSION CHARGED-ENERGY COUNTER (kWh). This is the vehicle's own metered figure
            // for "energy added", so when it is alive it outranks anything we could integrate or
            // derive from the SOC gauge: no unit guess, no pack-capacity divisor, and none of the
            // 1%-SOC quantisation. Session energy is simply end - start.
            //
            // Read via the typed getter first, then the feature id, because the getter is absent
            // on some trims while the id still answers. The id is read DOUBLE-first to match the
            // HAL's float accessor width — requesting the wrong width returns null silently.
            ChargingCapacityReading capacity = readChargingCapacity();
            double capKwh = capacity.kwh;
            // Bound to the SDK's documented counter domain [0, 131.07] kWh. A value outside it is
            // not this counter, whatever else it may be.
            //
            // ZERO IS ADMITTED. It is a legitimate — in fact the ideal — reading: a counter the
            // vehicle has just reset for a new session reads exactly 0, and that is the only value
            // that makes a perfect baseline. Rejecting it meant the baseline could only be taken from
            // the first POSITIVE reading, so on a DC session everything delivered between the reset
            // and that reading was absorbed into the baseline and never counted. The domain is
            // inclusive of 0 by the SDK's own definition, so the filter now matches it.
            if (capacity.isValid()) {
                boolean terminalPollObservation =
                        isTerminalChargingState(b.chargingState)
                        || b.chargingGunState == 1
                        || b.chargingGunState == 5
                        || b.vtolCharging;
                if (terminalPollObservation) {
                    // Publish/forward this only after the terminal fence has settled callbacks whose
                    // observation sequence precedes this synchronous getter.
                    b.chargingCapacityKwh(capKwh);
                    evidence.terminalCapacityObserved = true;
                } else {
                    storeChargingSource(b, ChargeSourceClassifier.SRC_CAPACITY, capKwh,
                            v -> b.chargingCapacityKwh(v));
                }
            }
            // Distinguish "nothing answered" from "answered out-of-domain": the second means the
            // accessor exists but reports in another unit or a sentinel, not simply that it is absent.
            logChargingCapacityOutcome(capacity);

            // Charging percent from chargingDevice
            Object pct = BydDeviceHelper.callGetter(chargingDevice, "getChargingPercent");
            if (pct instanceof Number) {
                int chgPct = ((Number) pct).intValue();
                if (chgPct >= 0 && chgPct <= 100) b.chargingPercent(chgPct);
            }

            // Charger work state via feature ID fallback
            if (b.chargerWorkState == BydVehicleData.UNAVAILABLE) {
                try {
                    Object val = BydDeviceHelper.callGet(chargingDevice, BydFeatureIds.CHARGING_CHARGER_WORK_STATE, Integer.class);
                    if (val != null) {
                        int raw = BydDeviceHelper.getIntValue(val);
                        if (raw != BydFeatureIds.BMS_UNAVAILABLE && raw != BydFeatureIds.INVALID_VALUE
                            && raw != BydFeatureIds.INVALID_VALUE_2 && raw >= 0) {
                            b.chargerWorkState(raw);
                        }
                    }
                } catch (Exception e) {
                    logger.debug("collectCharging chargerWorkState feature ID error: " + e.getMessage());
                }
            }

            // Wireless charging states via feature IDs
            try {
                Object wlLeft = BydDeviceHelper.callGet(chargingDevice, BydFeatureIds.CHARGING_WIRELESS_LEFT_STATE, Integer.class);
                if (wlLeft != null) {
                    int raw = BydDeviceHelper.getIntValue(wlLeft);
                    if (raw >= 0
                            && raw != BydFeatureIds.BMS_UNAVAILABLE
                            && raw != BydFeatureIds.INVALID_VALUE
                            && raw != BydFeatureIds.INVALID_VALUE_2) {
                        b.wirelessChargingLeftState(raw);
                    }
                }
            } catch (Exception e) {
                logger.debug("collectCharging wirelessLeft error: " + e.getMessage());
            }
            try {
                Object wlRight = BydDeviceHelper.callGet(chargingDevice, BydFeatureIds.CHARGING_WIRELESS_RIGHT_STATE, Integer.class);
                if (wlRight != null) {
                    int raw = BydDeviceHelper.getIntValue(wlRight);
                    if (raw >= 0
                            && raw != BydFeatureIds.BMS_UNAVAILABLE
                            && raw != BydFeatureIds.INVALID_VALUE
                            && raw != BydFeatureIds.INVALID_VALUE_2) {
                        b.wirelessChargingRightState(raw);
                    }
                }
            } catch (Exception e) {
                logger.debug("collectCharging wirelessRight error: " + e.getMessage());
            }
            try {
                Object wlState = BydDeviceHelper.callGet(chargingDevice, BydFeatureIds.CHARGING_WIRELESS_STATE, Integer.class);
                if (wlState != null) {
                    int raw = BydDeviceHelper.getIntValue(wlState);
                    if (raw >= 0
                            && raw != BydFeatureIds.BMS_UNAVAILABLE
                            && raw != BydFeatureIds.INVALID_VALUE
                            && raw != BydFeatureIds.INVALID_VALUE_2) {
                        b.wirelessChargingStatus(raw);
                    }
                }
            } catch (Exception e) {
                logger.debug("collectCharging wirelessState error: " + e.getMessage());
            }
        } catch (Exception e) {
            logger.debug("collectCharging error: " + e.getMessage());
        }
        if (!chargingStateApplied) {
            // A failure before the BMS read is still an unavailable observation, but it must be one
            // semantic write rather than UNAVAILABLE followed by a restoration of the old state.
            b.chargingState(observedChargingState);
        }
        return isDiLink5Vehicle()
                ? applyDiLink5Charging(b, evidence) : evidence;
    }

    private ChargingPollEvidence applyDiLink5Charging(
            BydVehicleData.Builder b, ChargingPollEvidence evidence) {
        try {
            CarSvcTelemetry.ChargingObservation observation =
                    CarSvcTelemetry.readChargingObservation();
            if (!observation.isAvailable()) return evidence;

            boolean vtol = observation.gunState != 1
                    && (b.vtolCharging
                        || b.chargingGunState == 5
                        || b.chargingType == 3);
            boolean carSvcCharging = observation.charging && !vtol;
            if (observation.gunState != BydVehicleData.UNAVAILABLE) {
                long gunObservation = chargingObservationOrder.begin();
                chargingObservationOrder.recordGunPoll(gunObservation);
                int gunState = observation.gunState;
                if (gunState == 2
                        && b.chargingGunState >= 2
                        && b.chargingGunState <= 5) {
                    gunState = b.chargingGunState;
                }
                b.chargingGunState(gunState);
                evidence.connectionObserved = true;
                evidence.gunObservation = gunObservation;
            }
            if (!vtol
                    && observation.bmsState != BydVehicleData.UNAVAILABLE) {
                long bmsObservation = chargingObservationOrder.begin();
                chargingObservationOrder.recordBmsPoll(bmsObservation);
                b.chargingState(observation.bmsState);
                evidence.bmsObserved = true;
                evidence.observedBmsState = observation.bmsState;
                evidence.bmsObservation = bmsObservation;
            }
            if (vtol) {
                evidence.powerIsCharging = Boolean.FALSE;
            } else if (observation.bmsState != BydVehicleData.UNAVAILABLE
                    || observation.gunState == 1) {
                evidence.powerIsCharging = carSvcCharging;
            }
            boolean lifecycleKnown = !vtol
                    && (observation.bmsState != BydVehicleData.UNAVAILABLE
                        || observation.gunState == 1);
            if (lifecycleKnown) {
                b.chargingPowerKw(Double.NaN)
                        .chargingRestTimeHours(BydVehicleData.UNAVAILABLE)
                        .chargingRestTimeMinutes(BydVehicleData.UNAVAILABLE);
            }
            if (carSvcCharging && Double.isFinite(observation.powerKw)) {
                b.chargingPowerKw(observation.powerKw);
            }
            if (carSvcCharging
                    && observation.restHours != BydVehicleData.UNAVAILABLE) {
                b.chargingRestTimeHours(observation.restHours);
            }
            if (carSvcCharging
                    && observation.restMinutes != BydVehicleData.UNAVAILABLE) {
                b.chargingRestTimeMinutes(observation.restMinutes);
            }
        } catch (Throwable t) {
            logger.debug("DiLink5 CarSvc charging read failed: " + t.getMessage());
        }
        return evidence;
    }

    private void collectInstrument(BydVehicleData.Builder b) {
        // Clear the cluster charge-power BEFORE anything can bail out. The read itself lives
        // ~100 lines down inside the shared try below, so a null instrument device (early
        // return) or a throw from ANY earlier read in this method would skip the reset — and
        // because this builder is seeded from the previous snapshot via toBuilder(), the last
        // good fallback rate would otherwise stick indefinitely. Resetting up front makes these
        // ambiguous fields genuinely per-poll on every exit path.
        b.clusterChargePowerKw(Double.NaN);
        b.chargePowerKw(Double.NaN);
        if (!ChargeSourceClassifier.isCounter(ChargeSourceClassifier.SRC_EXTERNAL)) {
            b.externalChargingPowerKw(Double.NaN);
        }
        boolean dilink5 = isDiLink5Vehicle();
        if (instrumentDevice == null && (!dilink5 || acDevice == null)) return;
        try {
            Object instrumentOutside = instrumentDevice != null
                    ? BydDeviceHelper.callGetter(
                            instrumentDevice, "getOutCarTemperature")
                    : null;
            if (dilink5) {
                Object acOutside = acDevice != null
                        ? BydDeviceHelper.callGetter(acDevice, "getTemprature", 4)
                        : null;
                double outside = selectDiLink5OutsideTemperatureC(
                        acOutside, instrumentOutside);
                if (!Double.isNaN(outside)) b.outsideTempC(outside);
            } else if (instrumentOutside instanceof Number) {
                int t = ((Number) instrumentOutside).intValue();
                if (isPlausibleOutsideTempC(t)) b.outsideTempC(t);
            }

            if (instrumentDevice == null) return;
            if (dilink5) {
                Object sportMode =
                        BydDeviceHelper.callGetter(instrumentDevice, "getSportModeState");
                if (sportMode instanceof Number) {
                    int mode = normalizeDiLink5DriveMode(
                            ((Number) sportMode).intValue());
                    if (mode != BydVehicleData.UNAVAILABLE) b.operationMode(mode);
                }
            }

            // External charging power. STORED RAW — no scaling, on either the listener or the polled
            // path. The old "above 50 means hectowatts, divide" heuristic is deleted: it rested on
            // asserted captures (221.7 for ~1.9 kW, 189.5 for ~1.8 kW) that exist nowhere in this repo
            // as a log or device record, and a magnitude split is unsound regardless, since the
            // ambiguous band holds both a real DC rate and a plausible hectowatt reading. Worse, this
            // same accessor answers a cumulative kWh COUNTER on some firmware — a captured sample read
            // 119.0 with the gun physically out — so a divide here silently turned an energy total into
            // a believable rate. The unit is decided at runtime from movement (ChargeSourceClassifier)
            // and converted by ChargeRateResolver against the kWh-grounded counter slope.

            // Pack-side charge power from getChargePower(). Store the RAW value: some firmware
            // exposes hectowatts (650/700 means 6.5/7.0 kW), while another exposes plain kW, and no
            // magnitude split can distinguish that from a real DC rate. The shared source pipeline
            // classifies behavior and lets ChargeRateResolver corroborate scale independently.
            // Reset before the read, exactly as clusterChargePowerKw is. toBuilder() carries the
            // previous poll's value forward, so a FAILING read (callGetter returns null, or the value
            // falls outside the envelope) silently republished the last good rate — and this field is
            // a priceable cascade tier, so a stale in-band value becomes persisted energy on a car
            // that has stopped charging. The gun-out clear does not cover this: it only fires when the
            // gun/BMS says the session ended, whereas a dead accessor says nothing at all.
            Object chgPower = BydDeviceHelper.callGetter(instrumentDevice, "getChargePower");
            if (chgPower instanceof Number) {
                double raw = ((Number) chgPower).doubleValue();
                if (Math.abs(raw) > 0.01) {
                    storeChargingSource(b, SRC_PACK_SIDE_DIRECT, raw,
                            v -> b.chargePowerKw(v)
                                    .chargePowerAtMs(System.currentTimeMillis()));
                } else if (allowsRawChargingEvidence(
                        b.chargingGunState, b.vtolCharging)) {
                    try {
                        at.greenchili.surfmate.monitor.ChargingDetector.getInstance()
                                .observeRawChargingSignal(SRC_PACK_SIDE_DIRECT, 0.0);
                    } catch (Throwable ignored) {}
                }
            }

            // Reset before the read, exactly as clusterChargePowerKw is. toBuilder() carries the previous
            // poll's value forward, so a FAILED getter silently republished the last rate with nothing to
            // age it out — and a RATE source has no freshness bound in the resolver, so it stayed
            // publishable and priceable indefinitely. The gun-out clear does not cover a dead accessor,
            // which reports no terminal state at all.
            // Reset unconditionally while this source is a RATE. Once it is a confirmed COUNTER, HOLD
            // the previous value instead: the admission gate refuses everything at a terminal BMS state,
            // so resetting here left the close path with NaN and the session lost its final energy tail.
            // An energy total does not go stale the way a rate does — it remains this session's figure —
            // and it cannot leak into the next session, which re-baselines at SESSION START.
            // getExternalChargingPower is NOT reliably an instantaneous rate. On some firmware
            // families it answers a cumulative charged-energy counter (kWh) that keeps its value
            // with the gun out — a captured sample read 119.0 while gunState=1 (unplugged) and
            // the BMS was idle, which no live rate can be. Its meaning is therefore decided by
            // ChargeSourceClassifier from how the value MOVES, not by its magnitude.
            //
            // The previous `raw > 50 -> raw/100` rule is deleted: it is a magnitude guess with no
            // basis in the API, it silently turned that 119.0 counter into a plausible-looking
            // "1.19 kW", and it would divide a genuine 60-500 kW DC session by 100 on a BEV.
            // Store the RAW value and let the consumer interpret it.
            Object extPower = BydDeviceHelper.callGetter(instrumentDevice, "getExternalChargingPower");
            if (extPower instanceof Number) {
                double raw = ((Number) extPower).doubleValue();
                storeChargingSource(b, ChargeSourceClassifier.SRC_EXTERNAL, raw,
                        v -> b.externalChargingPowerKw(v)
                                .externalChargingPowerAtMs(System.currentTimeMillis()));
            }

            // CLUSTER charge power — feature ID 842006552 (0x32300018,
            // Instrument.CHARGING_CHARGE_POWER_DD). This is the number the dash itself shows,
            // and remains a useful guarded fallback on PHEV when the dedicated charging-device
            // property is unavailable. It is not the primary source: firmware can retain a
            // plausible idle value here, so VehicleDataMonitor selects the dedicated property first.
            //
            // Read UNCONDITIONALLY. It used to be gated behind
            //   isNaN(externalChargingPowerKw) && (isNaN(chargingPowerKw) || ==0)
            // i.e. "only if the typed getters found nothing" — which is exactly backwards for
            // PHEV. There getExternalChargingPower() returns the EVSE's RATED capacity: a flat,
            // confidently-WRONG value (~7 kW on a 1.7 kW charge). That satisfied the gate, so
            // this good source NEVER ran on the very trims that need it, and PHEV fell through
            // to the SOC-derived estimator and the nominal 3.3/7.0 kW placeholder. The OEM
            // reference cascades on the VALUE being out of band, never on a previous getter
            // having succeeded — so do the same: read it, then let the consumer cascade decide.
            //
            // Stored separately in clusterChargePowerKw (NOT over chargingPowerKw) so the
            // consumer can prefer it explicitly without this read clobbering the device-getter
            // value that BEV logic still uses.
            //
            // Scaling: NONE. scaleClusterChargePowerKw() is an identity, and the magnitude-inferred
            // "/100 above 22 kW" rule it used to apply is deleted. That rule rested on a single
            // asserted capture (a "1.8 kW charger reports 189.5 raw") for which no log or device
            // record exists anywhere in this repo — only the assertion itself, restated in comments.
            // Meanwhile a magnitude split cannot work even in principle: the ambiguous band holds
            // both a genuine 60-500 kW DC rate and a plausible hectowatt reading, so any threshold
            // is a 100x error on one firmware family or the other. The unit is decided at runtime
            // from how the value MOVES (ChargeSourceClassifier) and converted by ChargeRateResolver,
            // which corroborates a rate against the kWh-grounded counter slope instead of guessing.
            // Do not reintroduce a divide here without a device capture that shows the raw value
            // alongside the dash reading DURING a charge.
            //
            // That inference is not decidable for raw 22..500: it is either a 22-500 kW DC fast
            // charge or a 0.22-5 kW AC charge, and it is resolved as the latter (our field
            // evidence). Which means this stored value is only trustworthy where the ambiguous
            // band is physically unreachable — i.e. on PHEV, whose onboard charger cannot exceed
            // ~7 kW. The read itself stays unconditional and drivetrain-agnostic (a debug dump
            // should show what the cluster reports on any car); it is the CONSUMER that is
            // restricted, in VehicleDataMonitor.getChargingState(), which uses this field on PHEV
            // only. Anyone lifting that restriction must first make the scale unambiguous —
            // otherwise a genuine 150 kW BEV session displays as 1.5 kW.
            try {
                // Probe the primitive widths rather than passing a wrapper Class: the HAL
                // dispatches on the EXACT Class object and matches PRIMITIVES only, so the old
                // `Double.class` argument returned null on every trim (see
                // BydDeviceHelper.callGetProbing). That alone would have kept this read dead
                // even without the gating bug above.
                Object val = BydDeviceHelper.callGetProbing(
                        instrumentDevice, BydFeatureIds.INSTRUMENT_CHARGING_CHARGE_POWER_DD);
                // SECOND CHANNEL. The per-device get(int[], Class) form above is not the only way
                // into the HAL: the manager exposes getDouble(deviceType, featureId), and a trim
                // may implement one and not the other. Reference apps resolve BOTH accessors at
                // init; we only ever probed the per-device form, so on such a trim this read came
                // back null and the whole PHEV cascade collapsed to an estimate. Only consulted
                // when the primary yielded nothing, so a working trim is unaffected.
                // Trigger on "no USABLE number", not merely on a null reference. callGetProbing's
                // width ladder returns the first non-null result, but getDoubleValue always reads
                // BYDAutoEventValue.doubleValue — so a trim that answers only on Integer.TYPE hands
                // back a non-null wrapper whose doubleValue is still its default 0.0. Gating on
                // `val == null` would treat that as a successful read and never consult the second
                // channel, which is precisely the trim this fallback exists for.
                double devRaw = (val != null) ? BydDeviceHelper.getDoubleValue(val) : Double.NaN;
                boolean devUsable = !Double.isNaN(devRaw) && devRaw != 0.0;
                // Plausible-charging-context gate, hoisted so the READ shares it with the log below.
                // A parked, unplugged car cannot have a charge power, so walking the fallback chain
                // there is pure IPC waste: each attempt is 1-3 uncached binder round-trips (the
                // Method resolves on a real trim, so only the VALUE lookup can be cached — the
                // invoke cannot). Ungated that was thousands of pointless calls/day. The primary
                // read above is deliberately NOT gated: it is a single cheap call and the field is
                // recomputed per poll by design.
                boolean chargingContext = accIsOn
                        || b.chargingGunState == 2 || b.chargingGunState == 3
                        || b.chargingGunState == 4 || b.chargingState == 1;
                double mgrKw = Double.NaN;
                if (!devUsable && chargingContext) {
                    mgrKw = BydManagerChannel.getDouble(context, instrumentDevice,
                            BydFeatureIds.INSTRUMENT_CHARGING_CHARGE_POWER_DD);
                }
                // Resolve to a value or explicitly to NaN on EVERY poll. Unlike its siblings
                // (which stay sticky until the terminal-state clear in collectCharging), this
                // field is the TOP of the power cascade and toBuilder() carries it forward, so
                // a one-off good read followed by failing reads would pin a phantom rate for
                // the rest of the session. Recomputing per poll makes it self-correcting.
                // (The method entry already reset it to NaN so the paths that never reach this
                // line — null device, a throw from an earlier read — are covered too.)
                double clusterKw = Double.NaN;
                // Take whichever channel produced a number. Both feed the SAME scaling and the SAME
                // validity gates below, so a manager-sourced value can never bypass a check that a
                // device-sourced one has to pass.
                //
                // UNIT CAVEAT — deliberately unresolved, and instrumented rather than guessed.
                // Asymmetry 1 records that this feature id is hectowatts on the firmware family we
                // captured and plain kW on the family the reference apps target, with no unit flag;
                // scaleClusterChargePowerKw() therefore INFERS the scale from magnitude. Whether the
                // manager channel pre-scales differently from the per-device channel is unknown —
                // we have no capture in which the manager channel produced a value at all (it only
                // runs where the per-device read already failed). Both are fed through the same
                // inference because a magnitude-based rule is unit-agnostic by construction: a kW
                // value stays kW, a hectowatt value is divided. The residual risk is confined to
                // the ambiguous 22..500 raw band, which a PHEV onboard charger cannot reach — the
                // same containment that already makes this field PHEV-only. The raw log below
                // records WHICH channel produced the number, so the first capture that exercises
                // the manager path settles it with data instead of inference.
                boolean fromManager = !devUsable;
                if (devUsable || !Double.isNaN(mgrKw)) {
                    double raw = devUsable ? devRaw : mgrKw;
                    // RAW-SCALE CAPTURE, throttled 1/min and independent of every gate below.
                    // The one-shot scale logs only fire when a value is ACCEPTED, so on a trim
                    // where the gates never open (exactly the log_X5RRX996 case) we learned
                    // nothing about the unit — and the kW-vs-hectowatts question can only be
                    // settled by seeing the raw number next to a known charger rate. Logging the
                    // pre-scale value plus the gate states makes one real charge conclusive.
                    // Gated on a plausible charging context, not unconditional: an always-on
                    // 1/min INFO would emit ~1440 lines/day forever on every trim including a
                    // parked car, long after the kW-vs-hectowatts question is settled. Emitting
                    // only while ACC is on or a charge looks live keeps the capture useful and
                    // bounded — and the answer only exists during a charge anyway.
                    long rawNow = System.currentTimeMillis();
                    if (chargingContext && rawNow - lastClusterRawLogMs > 60_000L) {
                        lastClusterRawLogMs = rawNow;
                        logger.info(String.format(java.util.Locale.US,
                            "CHARGING_CHARGE_POWER_DD raw=%.3f src=%s kind=%s"
                            + " (bmsState=%d gunState=%d)",
                            raw, fromManager ? "manager" : "device",
                            ChargeSourceClassifier.kindOf(ChargeSourceClassifier.SRC_CLUSTER),
                            b.chargingState, b.chargingGunState));
                    }
                    // Floor matches the CONSUMERS (>0.1), not a separate 1.0. A kW-reporting trim
                    // tapering at 0.9 kW had its cluster reading dropped here while the taper gate
                    // still accepted >0.1 — so the source vanished exactly when the taper needed it,
                    // ending taper accounting and losing the tail energy. Two thresholds for one
                    // field is the bug; there is now one.
                    // Ceiling is the shared raw envelope, not a separate 35000. The two disagreed, and
                    // the smaller one won: a 350-500 kW DC session reported in hectowatts (raw
                    // 35000-50000) was rejected here before the resolver could calibrate it.
                    if (!Double.isNaN(raw) && Math.abs(raw) > 0.1
                            && Math.abs(raw) <= RAW_RATE_ENVELOPE_MAX
                            && isRawChargingSourceValueAdmissibleForCurrentDrivetrain(raw)) {
                        double kw = scaleClusterChargePowerKw(raw);
                        // Band matches every CONSUMER of this field exactly (VehicleDataMonitor's
                        // cascade gate and the diagnostic JSON both use >0.1 && <=300, the same
                        // convention as its chargePowerKw sibling). Accepting up to 500 here
                        // while consumers cap at 300 would store values that silently never
                        // surface — the field would look populated in a debug dump yet be
                        // skipped by the cascade, which is worse than rejecting them outright.
                        // Suppress on an EXPLICIT non-charging terminal state (READY=0,
                        // FINISHED=2, TERMINATED=4, DISCHARG_FINISH=12). The cluster feature id
                        // keeps answering with the last in-band rate after the gun comes out, and
                        // collectInstrument runs immediately AFTER collectCharging in both poll
                        // entry points and overwrites this field unconditionally — so the sibling
                        // clear in collectCharging's terminal block could never survive the same
                        // poll. Without this, a finished session reported a phantom rate (e.g.
                        // 1.895 kW) into the PHEV cascade and poisoned the session peak/avg. NOT
                        // suppressed on IDLE=15, which is the buggy state some PHEV firmwares
                        // report while genuinely charging.
                        // GUN-CONNECTED CARVE-OUT for FINISHED(2). Field evidence
                        // (log_X5RRX996): at 07:01:28 the BMS flipped to state 2 at 100% SOC
                        // while gunState stayed 2 (AC connected) and the pack kept drawing taper
                        // current. Treating FINISHED as terminal there suppressed this — the only
                        // trustworthy PHEV source — for the whole session, and the cascade fell
                        // through to a frozen SOC-derived estimate. On BYD PHEV firmware "FINISHED"
                        // means "bulk charge complete", NOT "cable removed": the CV taper continues
                        // and the dash keeps showing a real rate.
                        //
                        // Scoped deliberately to FINISHED only, and only while the gun asserts a
                        // CHARGING-direction connection (2=AC, 3=DC, 4=AC_DC — never 5=V2L, where
                        // the pack DISCHARGES and any rate would be backwards; see I7). READY(0),
                        // TERMINATED(4) and DISCHARG_FINISH(12) stay terminal unconditionally:
                        // those mean the session is genuinely over or reversed, so the sticky
                        // feature-id value must not survive them.
                        boolean gunCharging = b.chargingGunState == 2
                                || b.chargingGunState == 3 || b.chargingGunState == 4;
                        boolean terminalState = isTerminalChargingState(b.chargingState);
                        boolean finishedConnected = b.chargingState == 2 && gunCharging;
                        // ALSO require the fused detector to agree a session is live. Device
                        // capture (boot, ACC off, gun out): this feature id emitted raw=359.4 →
                        // 3.594 kW — the same "~359 garbage when idle" signature getChargePower
                        // shows — and 3.594 is squarely in band, so the magnitude gates can't
                        // reject it, and chargingState wasn't a terminal code at that instant so
                        // the suppression above didn't either. The detector fuses BMS state +
                        // isCharging() + power flow and reads nothing derived from this field
                        // (no circularity), so idle junk is rejected while a real session —
                        // including the PHEV stuck-at-IDLE(15) firmware case, which the detector
                        // exists to catch — still passes on its very first poll.
                        boolean sessionLive = false;
                        try {
                            sessionLive = at.greenchili.surfmate.monitor.ChargingDetector
                                    .getInstance().isCharging();
                        } catch (Throwable ignored) { /* detector not up yet → treat as idle */ }
                        // SECOND ADMISSION PATH — the detector is not the only proof of a live
                        // session. It can legitimately read false during a real charge: it fused
                        // ON->OFF at 07:01:28 on `l1-bms-negative` (BMS said FINISHED) while the
                        // cable was still in and SOC still rising. Requiring isCharging() alone
                        // therefore gated the good source off exactly when the BMS lies — which is
                        // the failure this field exists to cover.
                        //
                        // A charging-direction gun assertion is independent physical evidence that
                        // a cable is delivering energy, and it defeats the raw=359.4 idle-junk case
                        // that motivated the original gate: that capture was taken with the gun OUT
                        // (boot, ACC off), so gunCharging is false there and the junk is still
                        // rejected. No circularity — gunState comes from collectCharging (which runs
                        // BEFORE this method in both poll entry points) and is not derived from this
                        // field (I6).
                        // NB: no `&& !terminalState` here — the accept condition below already
                        // requires it, so repeating it was pure boolean noise.
                        boolean plugAsserted = gunCharging;
                        // Movement evidence for L3, fed BEFORE the gate below — the same ungated
                        // channel the other sources get in storeChargingSource. On a trim where the
                        // cluster feature id is the only live charging signal, this is the only
                        // evidence L3 can bootstrap from, and the gate consults the detector, so a
                        // gated-only feed deadlocks. Bounded to the SDK envelope first so idle junk
                        // and sentinels cannot register as movement. The bound is the RAW envelope, not
                        // the kW ceiling: this channel only reports that a value MOVED, which is
                        // unit-agnostic, and capping at 500 excluded every hectowatt reading above 5 kW
                        // from detection — so a 7 kW session (raw 700) was stored but could never start.
                        boolean rawEvidenceAllowed = allowsRawChargingEvidence(
                                b.chargingGunState, b.vtolCharging);
                        ChargeSourceClassifier.Kind clusterKind =
                                ChargeSourceClassifier.kindOf(
                                        ChargeSourceClassifier.SRC_CLUSTER);
                        boolean finishedTaperRate = terminalState
                                && finishedConnected
                                && clusterKind == ChargeSourceClassifier.Kind.RATE;
                        boolean rawMovementAllowed = shouldObserveClusterRawChargingSignal(
                                b.chargingState, b.chargingGunState, clusterKind);
                        if (rawEvidenceAllowed && rawMovementAllowed
                                && kw > 0.1 && kw <= RAW_RATE_ENVELOPE_MAX) {
                            try {
                                at.greenchili.surfmate.monitor.ChargingDetector.getInstance()
                                        .observeRawChargingSignal(
                                                ChargeSourceClassifier.SRC_CLUSTER, kw);
                            } catch (Throwable ignored) { /* detector not up yet */ }
                        }
                        boolean terminalBarrierActive = isTerminalChargingBarrierActive();
                        boolean liveTrainingAllowed =
                                !terminalState && !terminalBarrierActive;
                        // Envelope must admit a HECTOWATT reading's full range, not just a kW one.
                        // The unit is unknown at this point — that is the whole premise — so a raw 700
                        // is either an impossible 700 kW or a perfectly ordinary 7.0 kW three-phase AC
                        // charge. Capping at 500 discarded the latter before ChargeRateResolver ever got
                        // the chance to calibrate it against the counter slope, which is precisely the
                        // trim this pipeline exists to serve. The ceiling is therefore the kW ceiling
                        // scaled by the candidate unit factor; the resolver still bounds the RESOLVED
                        // rate at 500 kW, so nothing implausible can reach a consumer.
                        // Direction still matters — a negative reading is discharge, not charging.
                        if (rawEvidenceAllowed && kw > 0.1 && kw <= RAW_RATE_ENVELOPE_MAX
                                && (sessionLive || plugAsserted)
                                && (liveTrainingAllowed || finishedTaperRate)) {
                            clusterKw = kw;
                            if (liveTrainingAllowed) {
                                ChargeSourceClassifier.observeWhileCharging(
                                        ChargeSourceClassifier.SRC_CLUSTER, kw);
                                // FINISHED values may refresh a known taper RATE snapshot, but frozen
                                // post-stop data must not train classification or resolver state.
                                try {
                                    at.greenchili.surfmate.monitor.ChargeRateResolver.observe(
                                            ChargeSourceClassifier.SRC_CLUSTER, kw);
                                } catch (Throwable ignored) {}
                            }
                            if (!loggedClusterChargePowerScale) {
                                loggedClusterChargePowerScale = true;
                                logger.info("CHARGING_CHARGE_POWER_DD accepted raw=" + raw
                                        + " (stored unscaled; kind decided by observed movement)");
                            }
                        }
                    }
                }
                b.clusterChargePowerKw(clusterKw);
            } catch (Exception e) {
                logger.debug("collectInstrument cluster charge-power feature ID error: " + e.getMessage());
            }

            // Charging percent via instrument feature ID (842006544) — read
            // unconditionally as fallback when the chargingDevice path didn't
            // populate it. Gating on a BMS-derived "may be charging" flag here
            // creates the same circular dependency we removed from the power
            // reads above; the safe-clear in collectCharging() wipes stale
            // values when the vehicle is genuinely idle (BMS not charging AND
            // gun disconnected).
            if (b.chargingPercent == BydVehicleData.UNAVAILABLE) {
                try {
                    Object val = BydDeviceHelper.callGet(instrumentDevice,
                            BydFeatureIds.INSTRUMENT_CHARGING_CHARGE_PERCENT_DD, Integer.class);
                    if (val != null) {
                        int raw = BydDeviceHelper.getIntValue(val);
                        if (raw >= 0 && raw <= 100) {
                            b.chargingPercent(raw);
                        }
                    }
                } catch (Exception e) {
                    logger.debug("collectInstrument chargingPercent feature ID error: " + e.getMessage());
                }
            }

            // Charging rest time via instrument feature IDs (primary path)
            // Fallback to chargingDevice.getChargingRestTime() is in collectChargingExtended()
            // Validates: 255 = not available, hours 0-23, minutes 0-59
            //
            // CRITICAL: reset to UNAVAILABLE FIRST so this value RE-DERIVES every poll.
            // The builder carries the previous snapshot forward via toBuilder(), and the
            // fallback in collectChargingExtended() self-guards on `== UNAVAILABLE` — so
            // without this reset the FIRST rest-time reading of a session would latch and
            // never count down (the "Time to full stuck / not updating" bug). Clearing
            // here lets both the feature-ID path (below) and the fallback re-populate a
            // FRESH value each cycle; feature-ID priority is preserved because it runs
            // first and the fallback only fills when this is still UNAVAILABLE.
            b.chargingRestTimeHours(BydVehicleData.UNAVAILABLE);
            b.chargingRestTimeMinutes(BydVehicleData.UNAVAILABLE);
            try {
                Object hourVal = BydDeviceHelper.callGet(instrumentDevice,
                        BydFeatureIds.INSTRUMENT_CHARGING_CHARGE_REST_HOUR_DD, Integer.class);
                Object minVal = BydDeviceHelper.callGet(instrumentDevice,
                        BydFeatureIds.INSTRUMENT_CHARGING_CHARGE_REST_MINUTE_DD, Integer.class);
                if (hourVal != null && minVal != null) {
                    int hours = BydDeviceHelper.getIntValue(hourVal);
                    int minutes = BydDeviceHelper.getIntValue(minVal);
                    if (hours != 255 && minutes != 255 && hours >= 0 && hours <= 23 && minutes >= 0 && minutes <= 59) {
                        b.chargingRestTimeHours(hours);
                        b.chargingRestTimeMinutes(minutes);
                    }
                }
            } catch (Exception e) {
                logger.debug("collectInstrument chargingRestTime feature ID error: " + e.getMessage());
            }
        } catch (Exception e) {
            logger.debug("collectInstrument error: " + e.getMessage());
        }
    }

    void collectOta(BydVehicleData.Builder b) {
        if (otaDevice == null) return;
        try {
            double voltage = readOtaVoltage12v(otaDevice, isDiLink5Vehicle());
            if (!Double.isNaN(voltage)) b.voltage12v(voltage);
        } catch (Exception e) {
            logger.debug("collectOta error: " + e.getMessage());
        }
    }

    static double readOtaVoltage12v(Object device, boolean diLink5) {
        Object value = BydDeviceHelper.callGetter(device, "getBatteryPowerVoltage");
        if (value instanceof Number) {
            double voltage = ((Number) value).doubleValue();
            if (voltage > 0 && voltage < 20) return voltage;
        }
        if (diLink5) {
            value = BydDeviceHelper.callGetter(device, "getBatteryVoltage", 0);
            if (value instanceof Number) {
                double voltage = ((Number) value).doubleValue();
                if (voltage > 0 && voltage < 20) return voltage;
            }
        }
        return Double.NaN;
    }

    void collectGearbox(BydVehicleData.Builder b) {
        if (isDiLink5Vehicle()) {
            b.gearMode(readGearNow());
            return;
        }
        if (gearboxDevice == null) return;
        try {
            Object gear = BydDeviceHelper.callGetter(gearboxDevice, "getGearboxAutoModeType");
            if (gear instanceof Number) b.gearMode(((Number) gear).intValue());
        } catch (Exception e) {
            logger.debug("collectGearbox error: " + e.getMessage());
        }
    }
}
