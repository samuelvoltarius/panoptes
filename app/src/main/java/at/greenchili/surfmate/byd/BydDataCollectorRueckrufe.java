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
 * Teil von {@link BydDataCollector}: Entriegelungsquelle, Easy Entry und die Listener-Rückrufe.
 *
 * <p>Q-5 (0.1.43.41): Die frühere Riesendatei ist nur aufgeteilt, nicht umgebaut. Die Kette
 * {@code BydDataCollectorBasis} → Teilklassen → {@code BydDataCollector} ist ein einziges Objekt;
 * Zustand liegt in der Basis, statische Felder und Typen im Kern. Keine Logik hier ändern,
 * ohne die Codekarte (Abschnitt byd/) zu lesen.
 */
public abstract class BydDataCollectorRueckrufe extends BydDataCollectorErweitert {

    BydDataCollectorRueckrufe() {}


    /**
     * Called from the bodywork listener on a fob-button press edge (see
     * onBodyworkCallback). Verified on the car: it fires only on a real fob-button
     * unlock, never on keyless entry. This is the only thing that arms easy entry.
     * unlockSource is set directly, with no property read needed for this case.
     */
    void onFobUnlockEvent() {
        boolean referenced =
                anyReferenced(at.greenchili.surfmate.automation.condition.BydEvent.UNLOCK_SOURCE)
                || anyReferenced(at.greenchili.surfmate.automation.condition.BydEvent.EASY_ENTRY);
        if (!referenced) return;
        publishUnlockSource("fob");
        armEasyEntryPoll();
    }

    // unlockSource is only ever published as "fob", and there is no reset to "none" on
    // lock. None is needed: easyEntry can only be armed by onFobUnlockEvent, so whenever a
    // rule sees easyEntry reach "settled", unlockSource has just been set to "fob". The
    // door-lock listener cannot serve as a trigger for other unlock sources — its callback
    // does not fire on the firmware seen in the field (CameraDaemon polls lock state for
    // the same reason).

    /**
     * Arm the easy-entry poll: read {@code BODYWORK_SEAT_HORIZONTAL} at
     * {@link #EASY_ENTRY_POLL_INTERVAL_MS}, in process (no HTTP), for up to
     * {@link #EASY_ENTRY_ARM_WINDOW_MS}. Publishes "moving" once the value has
     * moved more than {@link #EASY_ENTRY_MOTION_THRESHOLD} from the pre-motion
     * baseline, then "settled" once {@link #EASY_ENTRY_STATIONARY_SAMPLES}
     * consecutive reads come back unchanged AND a further
     * {@link #EASY_ENTRY_SETTLE_EXTRA_DELAY_MS} has passed — but only after
     * motion was observed at least once, so an unlock where the door is never
     * opened (nobody getting in) stays idle and never fires the automation.
     */
    private synchronized void armEasyEntryPoll() {
        stopEasyEntryPoll(); // restart cleanly on a fresh unlock edge
        if (bodyworkDevice == null) return;
        publishEasyEntry("idle");
        final long armedAt = System.currentTimeMillis();
        final double[] baseline = {Double.NaN};
        final double[] lastValue = {Double.NaN};
        final boolean[] hasMoved = {false};
        final int[] stationaryCount = {0};
        easyEntryScheduler = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "EasyEntryPoll");
            t.setDaemon(true);
            return t;
        });
        easyEntryScheduler.scheduleWithFixedDelay(() -> {
            try {
                if (System.currentTimeMillis() - armedAt > EASY_ENTRY_ARM_WINDOW_MS) {
                    stopEasyEntryPoll();
                    publishEasyEntry("idle");
                    return;
                }
                Object raw = BydDeviceHelper.callGet(bodyworkDevice,
                        BydFeatureIds.BODYWORK_SEAT_HORIZONTAL, Double.TYPE);
                double v = raw != null ? BydDeviceHelper.getDoubleValue(raw) : Double.NaN;
                if (Double.isNaN(v)) return; // unreadable tick, don't disturb state

                if (Double.isNaN(baseline[0])) {
                    baseline[0] = v;
                    lastValue[0] = v;
                    return; // first sample: establish the pre-motion baseline only
                }

                if (!hasMoved[0]) {
                    // Displacement from the FIXED baseline. A per-step compare here would latch
                    // "moving" on a single unit of read noise.
                    if (Math.abs(v - baseline[0]) > EASY_ENTRY_MOTION_THRESHOLD) {
                        hasMoved[0] = true;
                        lastValue[0] = v;
                        stationaryCount[0] = 0;
                        publishEasyEntry("moving");
                    }
                    return;
                }

                // Already moving: track quiet vs changing against the PREVIOUS
                // sample (exact compare).
                if (v != lastValue[0]) {
                    lastValue[0] = v;
                    stationaryCount[0] = 0;
                    return;
                }
                if (++stationaryCount[0] < EASY_ENTRY_STATIONARY_SAMPLES) return;

                // Quiet for EASY_ENTRY_STATIONARY_SAMPLES ticks. Wait the small extra
                // margin BEFORE publishing settled, not instead of it. Sleeping on this
                // dedicated single-thread executor blocks nothing else; must run
                // before stopEasyEntryPoll(), which self-interrupts this thread.
                try {
                    Thread.sleep(EASY_ENTRY_SETTLE_EXTRA_DELAY_MS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
                publishEasyEntry("settled");
                stopEasyEntryPoll();
            } catch (Throwable t) {
                logger.debug("Easy-entry poll error: " + t.getMessage());
            }
        }, 0, EASY_ENTRY_POLL_INTERVAL_MS, java.util.concurrent.TimeUnit.MILLISECONDS);
    }

    /** Stop the easy-entry poll if running (idempotent). */
    synchronized void stopEasyEntryPoll() {
        if (easyEntryScheduler != null) {
            easyEntryScheduler.shutdownNow();
            easyEntryScheduler = null;
        }
    }

    private void publishUnlockSource(String word) {
        try {
            at.greenchili.surfmate.automation.Automations.update(
                    at.greenchili.surfmate.automation.condition.BydEvent.UNLOCK_SOURCE, word);
        } catch (Throwable t) {
            logger.debug("publishUnlockSource failed: " + t.getMessage());
        }
    }

    void publishEasyEntry(String word) {
        try {
            at.greenchili.surfmate.automation.Automations.update(
                    at.greenchili.surfmate.automation.condition.BydEvent.EASY_ENTRY, word);
        } catch (Throwable t) {
            logger.debug("publishEasyEntry failed: " + t.getMessage());
        }
    }

    /**
     * Callback for DoorLock device — re-reads lock status on CAN bus state change.
     * Unlike other display-only devices, door lock state is critical for the
     * vehicle control page and must be updated immediately when the HAL reports
     * a change.
     *
     * The typed AbsBYDAutoDoorLockListener delivers onDoorLockStatusChanged(area,state)
     * with raw SDK semantics (UNLOCK=1, LOCK=2). We refresh the snapshot (which
     * uses inverted API contract for backwards compat) and forward the raw
     * SDK-semantic event to door-lock listeners.
     */
    void onDoorLockCallback(String method, Object[] args) {
        if (!initialized || isDiLink5DaemonProcess()) return;
        BydVehicleData current = snapshot.get();
        if (current == null) return;
        BydVehicleData.Builder b = current.toBuilder();
        collectDoorLock(b);
        BydVehicleData updated = publishNonChargingSnapshot(b.build());

        if ("onDoorLockStatusChanged".equals(method) && args != null && args.length >= 2) {
            int area = (args[0] instanceof Integer) ? (Integer) args[0] : -1;
            int sdkState = (args[1] instanceof Integer) ? (Integer) args[1] : -1;
            notifyDoorLockListeners(area, sdkState);
        }
        notifyLockSnapshotListeners(updated);
    }

    /**
     * Callback for display-only devices (Tyre, AC, Sensor, Energy, Power).
     * 
     * These listeners exist solely to keep the BYD device singletons' internal caches
     * fresh. We do NOT re-poll devices here — the snapshot is updated on-demand when
     * the HTTP API calls collectAllFull(), or when the bodywork listener fires.
     * 
     * This avoids the 10Hz SensorDevice postEvent from triggering expensive
     * full display sweeps (tyre×4, seatbelt×5, AC×5, light×8, radar, etc.)
     */
    void onDisplayCallback(String method, Object[] args) {
        // No-op: listener registration keeps BYD HAL singletons' caches alive.
        // Actual data is read on-demand via collectAllFull().
    }

    void onEnergyCallback(Object sourceDevice, String method, Object[] args) {
        if (!initialized || isDiLink5DaemonProcess()) return;
        if (sourceDevice != energyDevice || method == null) return;
        noteDiLink5ListenerEvent();
        if ("onDataChanged".equals(method)) {
            if (args != null && args.length > 0) {
                Object value = args[0];
                double dVal = BydDeviceHelper.getDoubleValue(value);
                logger.info("[mode-diag] energy raw event"
                        + " int=" + diagnosticValue(
                                BydDeviceHelper.getIntValue(value))
                        + " double=" + (Double.isNaN(dVal) ? "n/a" : dVal));
            }
            return;
        }
        if ("onDataEventChanged".equals(method)) {
            if (args != null && args.length >= 2 && args[0] instanceof Number) {
                int eventId = ((Number) args[0]).intValue();
                Object value = args[1];
                double dVal = BydDeviceHelper.getDoubleValue(value);
                String sVal = BydDeviceHelper.getStringValue(value);
                logger.info("[mode-diag] energy feature event id=" + eventId
                        + " (0x" + Integer.toHexString(eventId) + ")"
                        + " int=" + diagnosticValue(
                                BydDeviceHelper.getIntValue(value))
                        + " double=" + (Double.isNaN(dVal) ? "n/a" : dVal)
                        + (sVal == null ? "" : " string=" + sVal));
            }
            return;
        }
        if (args == null || args.length == 0 || !(args[0] instanceof Number)) return;

        int mode = ((Number) args[0]).intValue();
        if ("onEnergyModeChanged".equals(method) && mode >= 0 && mode <= ENERGY_MODE_KEEP) {
            lastEnergyModeEvent = mode;
            if (mode > 0) {
                BydVehicleData current = snapshot.get();
                if (current != null) {
                    publishNonChargingSnapshot(
                            current.toBuilder().energyMode(mode).build());
                }
            }
        } else if ("onOperationModeChanged".equals(method) && mode >= 1 && mode <= 4) {
            lastEnergyOperationModeEvent = mode;
        } else if ("onRoadSurfaceChanged".equals(method) && mode >= 0 && mode <= 4) {
            lastEnergyRoadSurfaceEvent = mode;
        } else if (isDiLink5Vehicle() && "oniTACModeChanged".equals(method)) {
            Boolean drift = decodeDiLink5ItacMode(mode);
            if (drift != null) {
                BydVehicleData current = snapshot.get();
                if (current != null) {
                    publishNonChargingSnapshot(
                            current.toBuilder()
                                    .driftModeEnabled(drift.booleanValue())
                                    .build());
                }
            }
        }
    }

    void onCollectDataCallback(String method, Object[] args) {
        if (!initialized || isDiLink5DaemonProcess()) return;
        if (!isDiLink5Vehicle() || args == null || args.length < 2
                || !(args[0] instanceof Number) || !(args[1] instanceof Number)) {
            return;
        }
        noteDiLink5ListenerEvent();
        try {
            int front = ((Number) args[0]).intValue();
            int rear = ((Number) args[1]).intValue();
            BydVehicleData current = snapshot.get();
            if (current == null) return;
            BydVehicleData.Builder next = current.toBuilder();
            boolean changed = false;
            if ("onMotorMCUGeneratrixVolt".equals(method)
                    && rear >= 100 && rear <= 1000) {
                next.hvPackVoltage(rear);
                if (!Double.isNaN(current.hvPackCurrentAmps)) {
                    next.hvBatteryPowerKw(
                            rear * current.hvPackCurrentAmps / 1000.0);
                }
                changed = true;
            } else if ("onMotorMCUGeneratrixCurrent".equals(method)
                    && rear >= -2000 && rear <= 2000) {
                next.hvPackCurrentAmps(rear);
                if (!Double.isNaN(current.hvPackVoltage)) {
                    next.hvBatteryPowerKw(
                            current.hvPackVoltage * rear / 1000.0);
                }
                changed = true;
            } else if ("onDriverMotorSpeed".equals(method)) {
                if (front >= 0 && front <= 30_000) {
                    next.frontMotorSpeed(front);
                    changed = true;
                }
                if (rear >= 0 && rear <= 30_000) {
                    next.rearMotorSpeed(rear);
                    changed = true;
                }
            }
            if (changed) publishNonChargingSnapshot(next.build());
        } catch (Exception e) {
            logger.debug("onCollectDataCallback error (" + method + "): "
                    + e.getMessage());
        }
    }

    void onGenericCallback(String method, Object[] args) {
        long lifecycleGeneration = callbackLifecycleGeneration.get();
        // Stamp callback arrival before any dispatch work. A reconnect poll can begin while this
        // method is selecting its branch; assigning the sequence only inside the gun branch would
        // make an older queued gun-out callback appear newer than that synchronous reconnect.
        long callbackObservation = chargingObservationOrder.begin();
        if (!isCallbackLifecycleCurrent(lifecycleGeneration)) return;
        noteDiLink5ListenerEvent();
        // Typed callbacks for real-time updates
        if ("onElecPercentageChanged".equals(method) && args != null && args.length > 0) {
            try {
                double soc = ((Number) args[0]).doubleValue();
                if (soc >= 0 && soc <= 100) {
                    BydVehicleData current = snapshot.get();
                    if (current != null) {
                        publishNonChargingSnapshot(current.toBuilder().socPercent(soc).build());
                    }
                    // Fan out to the SoC voluntary-cutoff monitor (no-op when
                    // not running). Doesn't try to subclass the abstract
                    // listener separately — piggybacks on this hub.
                    try {
                        at.greenchili.surfmate.power.SocCutoffMonitor.notifyElecPercentage(soc);
                    } catch (Throwable ignored) {}
                }
            } catch (Exception e) { /* ignore */ }
            return;
        }
        if ("onFuelPercentageChanged".equals(method) && args != null && args.length > 0) {
            try {
                int fuel = ((Number) args[0]).intValue();
                // 0 is a valid reading (empty tank) — accept it, but reject the
                // BEV/rail sentinels. Matches the polled path in collectStatistic.
                if (fuel >= 0 && fuel <= 100 && !isBevFuelSentinel(fuel)) {
                    BydVehicleData current = snapshot.get();
                    if (current != null && isPhev(current)) {
                        publishNonChargingSnapshot(current.toBuilder().fuelPercent(fuel).build());
                    }
                }
            } catch (Exception e) { /* ignore */ }
            return;
        }
        if ("onTotalMileageValueChanged".equals(method)
                && args != null && args.length > 0) {
            try {
                double raw = ((Number) args[0]).doubleValue();
                if (isPlausibleTotalMileage(raw)) {
                    BydVehicleData current = snapshot.get();
                    if (current != null) {
                        double factor = statisticDistanceFactor(
                                isDiLink5Vehicle(), distanceToKmFactor);
                        publishNonChargingSnapshot(current.toBuilder()
                                .totalMileageKm((int) Math.round(
                                        normalizeRawTotalMileage(raw) * factor)).build());
                    }
                }
            } catch (Exception ignored) {}
            return;
        }
        if ("onEVMileageValueChanged".equals(method)
                && args != null && args.length > 0) {
            try {
                int raw = ((Number) args[0]).intValue();
                if (isUsableMileage(raw, isDiLink5Vehicle())) {
                    BydVehicleData current = snapshot.get();
                    if (current != null) {
                        double factor = statisticDistanceFactor(
                                isDiLink5Vehicle(), distanceToKmFactor);
                        publishNonChargingSnapshot(current.toBuilder()
                                .evMileageKm((int) Math.round(raw * factor)).build());
                    }
                }
            } catch (Exception ignored) {}
            return;
        }
        if ("onElecDrivingRangeChanged".equals(method)
                && args != null && args.length > 0) {
            try {
                int raw = ((Number) args[0]).intValue();
                if (isPlausibleElectricRange(raw)) {
                    BydVehicleData current = snapshot.get();
                    if (current != null) {
                        double factor = statisticDistanceFactor(
                                isDiLink5Vehicle(), distanceToKmFactor);
                        publishNonChargingSnapshot(current.toBuilder()
                                .elecRangeKm((int) Math.round(raw * factor)).build());
                    }
                }
            } catch (Exception ignored) {}
            return;
        }
        if ("onFuelDrivingRangeChanged".equals(method)
                && args != null && args.length > 0) {
            try {
                int raw = ((Number) args[0]).intValue();
                BydVehicleData current = snapshot.get();
                if (current != null && isPhev(current) && isPlausibleFuelRangeKm(raw)) {
                    double factor = statisticDistanceFactor(
                            isDiLink5Vehicle(), distanceToKmFactor);
                    publishNonChargingSnapshot(current.toBuilder()
                            .fuelRangeKm((int) Math.round(raw * factor)).build());
                }
            } catch (Exception ignored) {}
            return;
        }
        if ("onRemainingBatteryPowerChanged".equals(method)
                && args != null && args.length > 0) {
            try {
                double kwh = ((Number) args[0]).doubleValue();
                if (kwh >= 0.5 && kwh <= 200.0) {
                    BydVehicleData current = snapshot.get();
                    if (current != null) {
                        publishNonChargingSnapshot(
                                current.toBuilder().remainKwh(kwh).build());
                    }
                }
            } catch (Exception ignored) {}
            return;
        }
        if ("onTotalElecConChanged".equals(method)
                && args != null && args.length > 0) {
            try {
                double kwh = ((Number) args[0]).doubleValue();
                if (isPlausibleTotalElectricConsumption(kwh)) {
                    BydVehicleData current = snapshot.get();
                    if (current != null) {
                        publishNonChargingSnapshot(
                                current.toBuilder().totalElecCon(kwh).build());
                    }
                }
            } catch (Exception ignored) {}
            return;
        }
        if ("onSpeedChanged".equals(method) && args != null && args.length > 0) {
            try {
                double speed = ((Number) args[0]).doubleValue();
                double speedKmh = convertRawSpeedToKmh(
                        speed, isDiLink5Vehicle() ? 1.0 : getSpeedToKmhFactor());
                if (!Double.isNaN(speedKmh)) {
                    BydVehicleData current = snapshot.get();
                    if (current != null) {
                        publishNonChargingSnapshot(current.toBuilder()
                                .speedKmh(speedKmh).build());
                    }
                    if ((!isDiLink5Vehicle() || !isMainAppProcess())
                            && (at.greenchili.surfmate.automation.Automations.isEventReferenced(
                                    at.greenchili.surfmate.automation.condition.BydEvent.SPEED_KMPH)
                            || at.greenchili.surfmate.automation.Automations.isEventReferenced(
                                    at.greenchili.surfmate.automation.condition.BydEvent.SPEED_MPH)
                            || at.greenchili.surfmate.automation.Automations.editorSeedActive())) {
                        at.greenchili.surfmate.automation.condition.BydEvent.publishSpeedKmh(speedKmh);
                    }
                }
            } catch (Exception e) { /* ignore */ }
            return;
        }
        if ("onEngineSpeedChanged".equals(method) && args != null && args.length > 0) {
            try {
                int rpm = ((Number) args[0]).intValue();
                if (rpm >= 0 && rpm <= 8000) {
                    BydVehicleData current = snapshot.get();
                    if (current != null) {
                        publishNonChargingSnapshot(current.toBuilder().engineSpeedRpm(rpm).build());
                    }
                }
            } catch (Exception e) { /* ignore */ }
            return;
        }
        if ("onBatteryPowerVoltageChanged".equals(method) && args != null && args.length > 0) {
            try {
                double voltage = ((Number) args[0]).doubleValue();
                if (voltage > 0 && voltage < 20) {
                    BydVehicleData current = snapshot.get();
                    if (current != null) {
                        publishNonChargingSnapshot(current.toBuilder().voltage12v(voltage).build());
                    }
                    // Fan out — same rationale as onOtaCallback. Some BYD
                    // trims route OTA voltage through the generic hub instead.
                    try {
                        at.greenchili.surfmate.power.BatteryVoltageMonitorV2
                                .notifyBatteryPowerVoltage(voltage);
                    } catch (Throwable ignored) {}
                }
            } catch (Exception e) { /* ignore */ }
            return;
        }
        if ("onChargingGunStateChanged".equals(method) && args != null && args.length > 0) {
            try {
                publishChargingGunEdge(
                        null, -1L, lifecycleGeneration,
                        ((Number) args[0]).intValue(), callbackObservation);
            } catch (Exception e) { /* ignore */ }
            return;
        }

        // HV pack voltage DISPLAY value is no longer taken from this event — it
        // under-reports on the Seal 82.5 trim (~494 V vs true ~570 V), so the shown
        // hvPackVoltage is derived from per-cell voltage × series count in
        // collectStatistic() instead (PR-125).
        //
        // BUT we still route the raw event into CAPACITY DETECTION only. That
        // derivation needs the series cell count, which needs the capacity — a
        // chicken-and-egg that leaves capacity unknown on models with no other
        // detection source (no user model, getBatteryCapacity()=0, SOC-ratio
        // unavailable, unknown ro.product.model, BMS-fuzzy miss). This event is the
        // ONLY independent pack-level voltage on those trims, and even an
        // under-reading value is enough for autoDetectFromPackVoltage() to SNAP to
        // the nearest known BYD pack. It self-guards: no-op once capacity is known
        // or the user set a model, so it never fights PR-125's accurate display
        // value or a user override. We do NOT write hvPackVoltage here (keeping the
        // accurate cell×count value authoritative for display/SOH math).
        if ("onDataEventChanged".equals(method) && args != null && args.length >= 2) {
            try {
                int eventId = ((Number) args[0]).intValue();
                if (eventId == 1151336480) {
                    int iVal = BydDeviceHelper.getIntValue(args[1]);
                    if (iVal > 2000 && iVal < 9000) {       // decivolts: 200.0–900.0 V
                        double volts = iVal / 10.0;
                        at.greenchili.surfmate.abrp.SohEstimator soh =
                            at.greenchili.surfmate.monitor.SocHistoryDatabase.getInstance().getSohEstimator();
                        if (soh != null && !(soh.getNominalCapacityKwh() > 0)) {
                            soh.autoDetectFromPackVoltage(volts, snapshot.get());
                        }
                    }
                }
            } catch (Exception ignored) { /* diagnostic-only path; never disrupt collection */ }
        }
    }

    /**
     * Publish every gun edge through the same lock/version protocol used by BMS edges and deliver it
     * to the detector before releasing that ordering position.
     */
    void publishChargingGunEdge(Object sourceDevice, long generation,
                                        long lifecycleGeneration, int gunState,
                                        long observation) {
        if (!isValidChargingGunState(gunState)) return;
        synchronized (chargingEdgePublishLock) {
            if (sourceDevice != null && !isActiveChargingListener(
                    sourceDevice, generation, lifecycleGeneration)) {
                return;
            }
            if (sourceDevice == null
                    && !isCallbackLifecycleCurrent(lifecycleGeneration)) return;
            // A synchronous poll may have read a reconnect while this older callback waited for
            // the publication lock. Order by observation start, not lock acquisition.
            if (!chargingObservationOrder.claimGunCallback(observation)) return;
            try (at.greenchili.surfmate.monitor.ChargingDetector.PublicationMutation ignored =
                         at.greenchili.surfmate.monitor.ChargingDetector.beginPublicationMutation()) {
                BydVehicleData current = snapshot.get();
                boolean vtol;
                if (gunState == 5) {
                    vtol = true;
                } else if (gunState == 1) {
                    vtol = false;
                } else if (gunState == 2 || gunState == 3 || gunState == 4) {
                    // Keep the snapshot's independent type-derived export bit, but do not send it as
                    // a fresh mode assertion to the detector. This callback observed only the gun.
                    vtol = current != null && current.chargingType == 3;
                } else {
                    vtol = current != null && current.vtolCharging;
                }
                BydVehicleData published = current;
                boolean authoritativeOff = gunState == 1 || gunState == 5;
                boolean sessionWasLive = current != null
                        && (current.chargingState == 1
                            || at.greenchili.surfmate.monitor.ChargingDetector
                                    .getInstance().isCharging());
                if (current != null) {
                    published = current.toBuilder().chargingGunState(gunState)
                            .vtolCharging(vtol).build();
                    if (authoritativeOff) {
                        clearDevicePowerCallbackOriginLocked();
                        published = clearChargingRateFields(
                                published,
                                ChargeSourceClassifier.isCounter(
                                        ChargeSourceClassifier.SRC_EXTERNAL));
                    }
                    snapshot.set(published);
                }
                // Increment even for a duplicate snapshot value. An accepted callback is newer than
                // the last successful synchronous gun observation. This must precede a final-counter
                // getter that can block.
                gunEdgeVersion.incrementAndGet();
                if (authoritativeOff) {
                    chargingRateClearVersion.incrementAndGet();
                }
                if (gunState == 1) {
                    published = reconcileReservedFinalCountersLocked(
                            published, observation, lifecycleGeneration, sessionWasLive);
                }
                if (gunState == 1 && published != null) {
                    // Reservations began before this terminal edge; the synchronous getter below is
                    // newer and must be applied last even when it wrapped/reset to a lower value.
                    published = collectFinalChargeCountersLocked(published);
                }
                at.greenchili.surfmate.monitor.ChargingDetector.getInstance()
                        .updateConnectionState(gunState, gunState == 5);
                publishAutomationSnapshot(published);
            }
        }
    }

    void onChargingCallback(Object sourceDevice, long generation,
                                    String method, Object[] args) {
        // Capture the lifecycle first so an init/stop barrier between callback entry and later
        // publication cannot make old work look current after reactivation.
        long lifecycleGeneration = callbackLifecycleGeneration.get();
        if (!isActiveChargingListener(
                sourceDevice, generation, lifecycleGeneration)) return;
        noteDiLink5ListenerEvent();
        CounterCallbackReservation capacityReservation = null;
        if ("onChargingCapacityChanged".equals(method)
                && args != null && args.length > 0 && args[0] instanceof Number) {
            try {
                double cap = ((Number) args[0]).doubleValue();
                if (isValidFinalCounterValue(ChargeSourceClassifier.SRC_CAPACITY, cap)) {
                    // Reserve the payload atomically with its observation sequence before this callback
                    // can wait for the publication lock. A later terminal edge can then settle it even
                    // if its final getter is unavailable.
                    capacityReservation = chargingObservationOrder.reserveCounterCallback(
                            lifecycleGeneration, ChargeSourceClassifier.SRC_CAPACITY, cap);
                }
            } catch (RuntimeException ignored) {}
        }
        // Hardware-observation ordering is based on callback dispatch/reservation, not on when the
        // callback eventually acquires chargingEdgePublishLock.
        long callbackObservation = capacityReservation != null
                ? capacityReservation.observation : chargingObservationOrder.begin();
        long bmsVersionAtDispatch = bmsEdgeVersion.get();
        long gunVersionAtDispatch = gunEdgeVersion.get();
        long typeVersionAtDispatch = chargingTypeVersion.get();
        // Typed callbacks for real-time charging updates
        if ("onChargingGunStateChanged".equals(method) && args != null && args.length > 0) {
            try {
                publishChargingGunEdge(sourceDevice, generation, lifecycleGeneration,
                        ((Number) args[0]).intValue(), callbackObservation);
            } catch (Exception e) { /* ignore */ }
            return;
        }
        // Real-time BMS state change — critical for detecting AC charging start/stop promptly
        if ("onBatteryManagementDeviceStateChanged".equals(method) && args != null && args.length > 0) {
            try {
                int state = ((Number) args[0]).intValue();
                if (state >= 0 && state <= 15) {
                    synchronized (chargingStateTransitionLock) {
                        int previous = BydVehicleData.UNAVAILABLE;
                        boolean changed = false;
                        synchronized (chargingEdgePublishLock) {
                            if (!isActiveChargingListener(
                                    sourceDevice, generation, lifecycleGeneration)) return;
                            if (!chargingObservationOrder.claimBmsCallback(callbackObservation)) {
                                return;
                            }
                            try (at.greenchili.surfmate.monitor.ChargingDetector.PublicationMutation
                                         ignored = at.greenchili.surfmate.monitor.ChargingDetector
                                                 .beginPublicationMutation()) {
                                BydVehicleData current = snapshot.get();
                                BydVehicleData published = current;
                                at.greenchili.surfmate.monitor.ChargingDetector detector =
                                        at.greenchili.surfmate.monitor.ChargingDetector.getInstance();
                                boolean terminalBarrierActive =
                                        detector.isTerminalSessionBarrierActive();
                                if (current != null) {
                                    previous = current.chargingState;
                                    if (previous != state
                                            && shouldPublishBmsCallbackTransition(
                                                    previous, state,
                                                    terminalBarrierActive)) {
                                        published = current.toBuilder().chargingState(state).build();
                                        changed = true;
                                    }
                                    if (isTerminalChargingState(state)) {
                                        clearDevicePowerCallbackOriginLocked();
                                        boolean chargingConnection =
                                                current.chargingGunState == 2
                                                || current.chargingGunState == 3
                                                || current.chargingGunState == 4;
                                        published = clearChargingRateFields(
                                                published,
                                                ChargeSourceClassifier.isCounter(
                                                        ChargeSourceClassifier.SRC_EXTERNAL),
                                                state == 2 && chargingConnection
                                                        && !current.vtolCharging);
                                    }
                                    snapshot.set(published);
                                }
                                // Linearize the terminal lifecycle and rate clear before any final
                                // counter getter. A newer counter-only callback can now capture these
                                // versions while the getter blocks and will be admitted afterward.
                                bmsEdgeVersion.incrementAndGet();
                                if (isTerminalChargingState(state)) {
                                    chargingRateClearVersion.incrementAndGet();
                                }
                                boolean sessionWasLive = previous == 1
                                        || at.greenchili.surfmate.monitor.ChargingDetector
                                                .getInstance().isCharging();
                                if (isTerminalChargingState(state)) {
                                    published = reconcileReservedFinalCountersLocked(
                                            published, callbackObservation,
                                            lifecycleGeneration, sessionWasLive);
                                }
                                if (published != null
                                        && sessionWasLive
                                        && allowsTerminalCounterTail(state)) {
                                    // A getter executed after the terminal observation is newer than
                                    // every reservation settled above, regardless of value direction.
                                    published = collectFinalChargeCountersLocked(published);
                                }
                                // Snapshot publication and detector delivery share both the collector
                                // lock and the cross-component publication fence.
                                detector.updateBmsState(state);
                                publishAutomationSnapshot(published);
                            }
                        }
                        if (changed) {
                            logger.info("BMS state changed: " + state + " (" +
                                    (state == 0 ? "READY"
                                            : state == 1 ? "CHARGING"
                                            : state == 2 ? "FINISHED"
                                            : state == 3 ? "DISCHARGING"
                                            : state == 15 ? "IDLE" : "OTHER") + ")");
                            notifyChargingStateListeners(previous, state);
                        }
                    }
                }
            } catch (Exception e) { /* ignore */ }
            return;
        }
        // PER-SESSION CHARGED-ENERGY COUNTER, pushed by the HAL. This is the primary source for
        // session energy, so it goes through the same admission gate as the poll read — and the
        // domain is the SDK's [0, 131.07] kWh, not the old 200 (which would admit values that
        // cannot be this counter).
        if ("onChargingCapacityChanged".equals(method) && args != null && args.length > 0) {
            try {
                if (capacityReservation != null) {
                    double cap = capacityReservation.raw;
                    synchronized (chargingEdgePublishLock) {
                        if (!isActiveChargingListener(
                                sourceDevice, generation, lifecycleGeneration)) {
                            chargingObservationOrder.completeCounterCallback(
                                    capacityReservation);
                            return;
                        }
                        if (capacityReservation.settledByTerminal) return;
                        if (!isChargingCallbackLifecycleCurrent(
                                bmsVersionAtDispatch, bmsEdgeVersion.get(),
                                gunVersionAtDispatch, gunEdgeVersion.get(),
                                typeVersionAtDispatch, chargingTypeVersion.get())) {
                            chargingObservationOrder.completeCounterCallback(
                                    capacityReservation);
                            return;
                        }
                        try {
                            try (at.greenchili.surfmate.monitor.ChargingDetector.PublicationMutation
                                         ignored = at.greenchili.surfmate.monitor.ChargingDetector
                                                 .beginPublicationMutation()) {
                                BydVehicleData current = snapshot.get();
                                double admitted = admitChargingCallback(
                                        current, ChargeSourceClassifier.SRC_CAPACITY, cap);
                                if (current != null && !Double.isNaN(admitted)) {
                                    BydVehicleData published = current.toBuilder()
                                            .chargingCapacityKwh(admitted).build();
                                    snapshot.set(published);
                                    capacityEdgeVersion.incrementAndGet();
                                    publishAutomationSnapshot(published);
                                    if (!loggedChargeCapacitySource) {
                                        loggedChargeCapacitySource = true;
                                        logger.info("Charged-energy counter alive via callback: "
                                                + cap + " kWh");
                                    }
                                }
                            }
                        } finally {
                            chargingObservationOrder.completeCounterCallback(
                                    capacityReservation);
                        }
                    }
                }
            } catch (Exception e) { /* ignore */ }
            return;
        }
        // Handle the new-style BYDAutoEvent callbacks from ChargingDevice.
        // IMPORTANT: Do NOT blindly interpret onDataEventChanged values as charging power.
        // The ChargingDevice fires events for many different metrics (voltage, current,
        // capacity, temperature, etc.) and we cannot reliably distinguish power from other
        // values without knowing the specific event ID mapping.
        // The OEM firmware does NOT use onDataEventChanged for power — it only uses
        // onExternalChargingPowerChanged from InstrumentDevice (see onInstrumentCallback).
        // We skip this path entirely to avoid misinterpreting non-power values as kW.
        if ("onDataEventChanged".equals(method) && args != null && args.length >= 2) {
            // Intentionally not processing — see comment above.
            // Power comes from onExternalChargingPowerChanged (InstrumentDevice) or
            // onChargingPowerChanged (typed callback below).
            return;
        }
        if ("onChargingPowerChanged".equals(method) && args != null && args.length > 0) {
            try {
                double power = ((Number) args[0]).doubleValue();
                if (isChargingPowerCallbackPayload(power)) {
                    synchronized (chargingEdgePublishLock) {
                        if (!isActiveChargingListener(
                                sourceDevice, generation, lifecycleGeneration)) return;
                        if (!isChargingCallbackLifecycleCurrent(
                                bmsVersionAtDispatch, bmsEdgeVersion.get(),
                                gunVersionAtDispatch, gunEdgeVersion.get(),
                                typeVersionAtDispatch, chargingTypeVersion.get())) {
                            return;
                        }
                        try (at.greenchili.surfmate.monitor.ChargingDetector.PublicationMutation
                                     ignored = at.greenchili.surfmate.monitor.ChargingDetector
                                             .beginPublicationMutation()) {
                            BydVehicleData current = snapshot.get();
                            double admitted = power > 0.1
                                    ? admitChargingCallback(
                                            current, ChargeSourceClassifier.SRC_DEVICE, power)
                                    : Double.NaN;
                            if (power <= 0.1 && current != null
                                    && allowsRawChargingEvidence(
                                            current.chargingGunState, current.vtolCharging)) {
                                try {
                                    at.greenchili.surfmate.monitor.ChargingDetector.getInstance()
                                            .observeRawChargingSignal(
                                                ChargeSourceClassifier.SRC_DEVICE, 0.0);
                                } catch (Throwable ignoredSignal) {}
                            }
                            if (current != null
                                    && (power <= 0.1 || !Double.isNaN(admitted))) {
                                long observedAtMs = System.currentTimeMillis();
                                BydVehicleData published = current.toBuilder()
                                        .chargingPowerKw(
                                                power <= 0.1 ? Double.NaN : admitted)
                                        .chargingPowerAtMs(
                                                power <= 0.1 ? 0L : observedAtMs)
                                        .build();
                                snapshot.set(published);
                                if (power <= 0.1) {
                                    clearDevicePowerCallbackOriginLocked();
                                } else {
                                    latestDevicePowerCameFromCallback = true;
                                    lastPositiveDevicePowerCallbackAtMs = observedAtMs;
                                }
                                devicePowerEdgeVersion.incrementAndGet();
                                publishAutomationSnapshot(published);
                                long now = System.currentTimeMillis();
                                if (power > 0.1
                                        && now - lastChargingPowerLogTime > 30_000) {
                                    lastChargingPowerLogTime = now;
                                    logger.info("Charging power via callback: "
                                            + String.format("%.1f", power) + " kW");
                                }
                            }
                        }
                    }
                }
            } catch (Exception e) { /* ignore */ }
        }
        // Listener-driven: the specific event value was already captured above.
        // Skip full device re-collection — the 5s polling timer handles periodic refresh.
    }

    void onOtaCallback(String method, Object[] args) {
        if (!initialized || isDiLink5DaemonProcess()) return;
        if ("onBatteryPowerVoltageChanged".equals(method) && args != null && args.length > 0) {
            try {
                double voltage = ((Number) args[0]).doubleValue();
                if (voltage > 0 && voltage < 20) {
                    BydVehicleData current = snapshot.get();
                    if (current != null) {
                        publishNonChargingSnapshot(current.toBuilder().voltage12v(voltage).build());
                    }
                    // Fan out to BatteryVoltageMonitorV2's MCU sleep/wake
                    // hysteresis (no-op when not running). The collector
                    // subclasses AbsBYDAutoOtaListener once and routes here;
                    // V2 piggybacks instead of trying its own registration.
                    try {
                        at.greenchili.surfmate.power.BatteryVoltageMonitorV2
                                .notifyBatteryPowerVoltage(voltage);
                    } catch (Throwable ignored) {}
                }
            } catch (Exception e) { /* ignore */ }
        }
    }

    void onInstrumentCallback(Object sourceDevice, long generation,
                                      String method, Object[] args) {
        long lifecycleGeneration = callbackLifecycleGeneration.get();
        if (!isActiveInstrumentListener(
                sourceDevice, generation, lifecycleGeneration)) return;
        noteDiLink5ListenerEvent();
        CounterCallbackReservation externalCounterReservation = null;
        if ("onExternalChargingPowerChanged".equals(method)
                && args != null && args.length > 0 && args[0] instanceof Number
                && ChargeSourceClassifier.isCounter(ChargeSourceClassifier.SRC_EXTERNAL)) {
            try {
                double raw = ((Number) args[0]).doubleValue();
                if (isValidFinalCounterValue(ChargeSourceClassifier.SRC_EXTERNAL, raw)) {
                    externalCounterReservation = chargingObservationOrder.reserveCounterCallback(
                            lifecycleGeneration, ChargeSourceClassifier.SRC_EXTERNAL, raw);
                }
            } catch (RuntimeException ignored) {}
        }
        long bmsVersionAtDispatch = bmsEdgeVersion.get();
        long gunVersionAtDispatch = gunEdgeVersion.get();
        long typeVersionAtDispatch = chargingTypeVersion.get();
        // Handle the new-style BYDAutoEvent callbacks
        if ("onDataEventChanged".equals(method) && args != null && args.length >= 2) {
            // NOTE: Do NOT blindly interpret all instrument events as charging power.
            // The instrument device fires events for trip odometer, nav data,
            // and dozens of other metrics. Only the typed onExternalChargingPowerChanged
            // callback (below) reliably delivers charging power.
            // Previously, events like INSTRUMENT_2IN1_CURRENT_JOURNEY_DRIVE_MILEAGE
            // (event 1246801948, value=18.7 km) were misinterpreted as 18.7 kW charging.
            int featureId = ((Number) args[0]).intValue();
            if (featureId == DILINK5_PRESSURE_UNIT_FEATURE_ID) {
                int unit = BydDeviceHelper.getIntValue(args[1]);
                if (unit >= 1 && unit <= 3) {
                    dilink5PressureUnit = unit;
                    BydVehicleData current = snapshot.get();
                    if (current != null) {
                        BydVehicleData.Builder next = current.toBuilder();
                        collectTyre(next);
                        publishNonChargingSnapshot(next.build());
                    }
                }
                return;
            }
        }
        if ("onSportModeStateChanged".equals(method)
                && args != null && args.length > 0) {
            int mode = normalizeDiLink5DriveMode(((Number) args[0]).intValue());
            if (mode != BydVehicleData.UNAVAILABLE) {
                BydVehicleData current = snapshot.get();
                if (current != null) {
                    publishNonChargingSnapshot(
                            current.toBuilder().operationMode(mode).build());
                }
            }
            return;
        }
        if ("onOutCarTemperatureChanged".equals(method)
                && args != null && args.length > 0) {
            int tempC = ((Number) args[0]).intValue();
            if (isPlausibleOutsideTempC(tempC)) {
                BydVehicleData current = snapshot.get();
                if (current != null) {
                    publishNonChargingSnapshot(
                            current.toBuilder().outsideTempC(tempC).build());
                }
            }
            return;
        }
        if ("onSafetyBeltStatusChanged".equals(method)) {
            // TRULY-INSTANT belt push. The HAL fires this only on a genuine belt-state edge, so
            // it beats even the 500ms fast poll. We deliberately IGNORE the callback's (seat,
            // state) args — their seat convention (0/1 vs 1/2) and state encoding are unverified
            // on this firmware — and instead re-sample BOTH seats through readSeatbeltPair (the
            // proven getSafetyBeltStatus(area) path). So the callback is only a "something
            // changed, read now" trigger; the mapping/gating/de-glitch stays in one place and a
            // wrong-convention arg can never swap driver↔passenger or invert buckled↔unbuckled.
            // Gated on an enabled seatbelt automation so it stays zero-cost otherwise, mirroring
            // SeatbeltEvent.poll().
            try {
                if (anyReferenced(at.greenchili.surfmate.automation.condition.BydEvent.SEATBELT_DRIVER,
                                  at.greenchili.surfmate.automation.condition.BydEvent.SEATBELT_PASSENGER)) {
                    // Drop the per-tick memo first: this callback exists to beat the 500ms poll,
                    // and an edge landing just after a poll read would otherwise be answered from
                    // the pre-edge memo and have to wait for the next tick.
                    invalidateSeatbeltPairMemo();
                    if (isDiLink5ProducerActive()) {
                        int[] belts = readSeatbeltPair();
                        if (belts != null) {
                            if (belts.length > 0
                                    && (belts[0] == 0 || belts[0] == 1)) {
                                at.greenchili.surfmate.byd.dilink5.Dilink5TelemetryBridge
                                        .publishEvent("seatbeltDriver", 0, belts[0]);
                            }
                            if (belts.length > 1
                                    && (belts[1] == 0 || belts[1] == 1)) {
                                at.greenchili.surfmate.byd.dilink5.Dilink5TelemetryBridge
                                        .publishEvent("seatbeltPassenger", 0, belts[1]);
                            }
                        }
                    } else {
                        at.greenchili.surfmate.automation.condition.BydEvent.pollSeatbelts();
                    }
                }
            } catch (Throwable t) {
                logger.debug("onSafetyBeltStatusChanged re-sample error: " + t.getMessage());
            }
            return;
        }
        if ("onAccelerateDeepnessChanged".equals(method)
                && args != null && args.length > 0) {
            try {
                int value = ((Number) args[0]).intValue();
                if (value >= 0 && value <= 100) {
                    BydVehicleData current = snapshot.get();
                    if (current != null) {
                        publishNonChargingSnapshot(
                                current.toBuilder().accelPercent(value).build());
                    }
                }
            } catch (Exception ignored) {}
            return;
        }
        if ("onBrakeDeepnessChanged".equals(method)
                && args != null && args.length > 0) {
            try {
                int value = ((Number) args[0]).intValue();
                if (value >= 0 && value <= 100) {
                    BydVehicleData current = snapshot.get();
                    if (current != null) {
                        publishNonChargingSnapshot(
                                current.toBuilder().brakePercent(value).build());
                    }
                }
            } catch (Exception ignored) {}
            return;
        }
        if ("onExternalChargingPowerChanged".equals(method) && args != null && args.length > 0) {
            try {
                double power = externalCounterReservation != null
                        ? externalCounterReservation.raw
                        : ((Number) args[0]).doubleValue();
                // RAW, unscaled, and gated exactly like the poll read. This accessor's meaning is
                // firmware-dependent (a live rate on some trims, a cumulative charged-energy
                // counter on others), so the value is stored as-is and ChargeSourceClassifier
                // decides what it is. The old code accepted it here with no gun/BMS gate at all,
                // which is how a counter reading taken with the gun OUT became "charging power".
                boolean accepted = false;
                synchronized (chargingEdgePublishLock) {
                    if (!isActiveInstrumentListener(
                            sourceDevice, generation, lifecycleGeneration)) {
                        chargingObservationOrder.completeCounterCallback(
                                externalCounterReservation);
                        return;
                    }
                    if (externalCounterReservation != null
                            && externalCounterReservation.settledByTerminal) {
                        return;
                    }
                    if (!isChargingCallbackLifecycleCurrent(
                            bmsVersionAtDispatch, bmsEdgeVersion.get(),
                            gunVersionAtDispatch, gunEdgeVersion.get(),
                            typeVersionAtDispatch, chargingTypeVersion.get())) {
                        chargingObservationOrder.completeCounterCallback(
                                externalCounterReservation);
                        return;
                    }
                    try {
                        try (at.greenchili.surfmate.monitor.ChargingDetector.PublicationMutation ignored =
                                     at.greenchili.surfmate.monitor.ChargingDetector
                                             .beginPublicationMutation()) {
                            BydVehicleData current = snapshot.get();
                            ChargeSourceClassifier.Kind sourceKind =
                                    ChargeSourceClassifier.kindOf(
                                            ChargeSourceClassifier.SRC_EXTERNAL);
                            boolean explicitRateStop = current != null
                                    && isExplicitExternalRateStop(power, sourceKind);
                            double admitted = explicitRateStop
                                    ? Double.NaN
                                    : admitChargingCallback(
                                            current, ChargeSourceClassifier.SRC_EXTERNAL, power);
                            accepted = current != null
                                    && (explicitRateStop || !Double.isNaN(admitted));
                            if (accepted) {
                                if (explicitRateStop && allowsRawChargingEvidence(
                                        current.chargingGunState, current.vtolCharging)) {
                                    try {
                                        at.greenchili.surfmate.monitor.ChargingDetector.getInstance()
                                                .observeRawChargingSignal(
                                                    ChargeSourceClassifier.SRC_EXTERNAL, 0.0);
                                    } catch (Throwable ignoredSignal) {}
                                }
                                long observedAtMs = System.currentTimeMillis();
                                BydVehicleData published = current.toBuilder()
                                        .externalChargingPowerKw(
                                                explicitRateStop ? Double.NaN : admitted)
                                        .externalChargingPowerAtMs(
                                                explicitRateStop ? 0L : observedAtMs)
                                        .build();
                                snapshot.set(published);
                                externalPowerEdgeVersion.incrementAndGet();
                                publishAutomationSnapshot(published);
                            }
                        }
                    } finally {
                        chargingObservationOrder.completeCounterCallback(
                                externalCounterReservation);
                    }
                }
                // DIAGNOSTIC: log EVERY callback arrival — this is the proof the
                // typed AbsBYDAutoInstrumentListener registration actually delivers
                // onExternalChargingPowerChanged while parked-charging (the generic
                // IBYDAutoListener-Proxy path never could). Logs the raw value AND
                // whether it passed the accept gate, so a dropped/out-of-range value
                // (e.g. 0.0 → "Charging" fallback) is visible instead of silent.
                // Throttled to once / 30s to avoid spam on a chatty firmware.
                long now = System.currentTimeMillis();
                if (now - lastChargingPowerLogTime > 30_000) {
                    lastChargingPowerLogTime = now;
                    logger.info("onExternalChargingPowerChanged fired: raw=" + power + " kW"
                        + (accepted ? " (accepted)" : " (DROPPED — outside 0.1..500 gate)"));
                }
            } catch (Exception e) {
                logger.debug("onExternalChargingPowerChanged parse error: " + e.getMessage());
            }
        }
        // Listener-driven: the specific event value was already captured above.
        // Skip full device re-collection — the 5s polling timer handles periodic refresh.
    }

    void onLightsCallback(String method, Object[] args) {
        if (!initialized || isDiLink5DaemonProcess()) return;
        if ("onDataEventChanged".equals(method) && args != null && args.length >= 2) {
            try {
                int eventId = ((Number) args[0]).intValue();
                Object eventValue = args[1];
                int iVal = BydDeviceHelper.getIntValue(eventValue);

                if (eventId == BydFeatureIds.LIGHT_DAY_RUNNING_LIGHT_AUTO_STATE && iVal > 0 && iVal < 3) {
                    BydVehicleData current = snapshot.get();
                    if (current != null) {
                        publishNonChargingSnapshot(current.toBuilder()
                                .dayTimeLight(iVal == 1)
                                .markLightKnown(
                                        BydVehicleData.LIGHT_KNOWN_DRL)
                                .build());
                    }
                    return;
                }

                // Ambient main switch. ATMOSPHERE_MAIN_SWITCH_STATUS is a LIGHT-family id
                // (0x3F30…) read off lightDevice, so this is its natural callback — but the
                // same handler also runs in onSettingsCallback because the sibling ambient
                // COLOUR events were observed arriving there. Registering both costs nothing
                // (the id match is exact) and means we don't have to guess which device the
                // firmware routes it through.
                applyAmbientEnabledEvent(eventId, iVal);
            } catch (Exception ignored) {}
        }
    }

    /**
     * Mirror an interior-ambient MAIN SWITCH event into the snapshot so a change made in the
     * OEM UI (or by another app) shows up without waiting for the next 5s poll.
     *
     * <p>Shared by {@link #onLightsCallback} and {@link #onSettingsCallback} because the
     * feature id is Light-family but the sibling ambient-colour events were observed arriving
     * on the Setting device — rather than guess which one the firmware uses, both listen and
     * the exact id match makes a double registration harmless.
     *
     * <p>Only an exact 1/0 is accepted, so an INVALID/sentinel event cannot flip the published
     * state to a wrong value (the field stays UNAVAILABLE and nothing is published).
     *
     * @return true when this event WAS the ambient main switch (caller should stop processing).
     */
    private boolean applyAmbientEnabledEvent(int eventId, int iVal) {
        if (eventId != BydFeatureIds.LIGHT_ATMOSPHERE_MAIN_SWITCH_STATUS) return false;
        if (iVal == 0 || iVal == 1) {
            BydVehicleData current = snapshot.get();
            if (current != null) {
                publishNonChargingSnapshot(current.toBuilder().ambientEnabled(iVal).build());
            }
        }
        return true;
    }

    void onAdasCallback(String method, Object[] args) {
        if (!initialized || isDiLink5DaemonProcess()) return;
        if ("onDataEventChanged".equals(method) && args != null && args.length >= 2) {
            try {
                int eventId = ((Number) args[0]).intValue();
                Object eventValue = args[1];
                int iVal = BydDeviceHelper.getIntValue(eventValue);
                int warningBit = adasWarningBitForId(eventId);

                if (eventId == BydFeatureIds.ADAS_SLW_FUNC_SWITCH_STATE && iVal > 0 && iVal < 3) {
                    BydVehicleData current = snapshot.get();
                    if (current != null) {
                        publishNonChargingSnapshot(current.toBuilder()
                                .speedLimitWarning(iVal == 2).build());
                    }
                    return;
                }
                // Instant path: these warning pulses can disappear before the next poll.
                handleAdasWarningEvent(eventId, warningBit, iVal);
            } catch (Exception ignored) {}
        }
    }

    /**
     * Route one ADAS event to its distinct automation state. FL/FR are levels;
     * LCA/RCTA/DOW are counters.
     */
    private void handleAdasWarningEvent(int eventId, int warningBit, int value) {
        // Defensive: an id this SDK does not publish must never take part in the comparisons below.
        // Currently unreachable (every constant here resolves to a real literal), kept so adding an
        // UNRESOLVED_ID fallback later cannot silently attribute an unrelated event to a side.
        if (!BydFeatureIds.isResolved(eventId) || warningBit == 0) return;
        // Sanitize FIRST, exactly as the poll does. This is the instant path with no confirmation
        // hold, and it writes the SAME bsCounterBaseline map: an event carrying a positive 16-bit
        // rail (65535/65534) would otherwise fire an immediate alert AND park the baseline there,
        // so the next real count reads as a drop and the one after it re-fires.
        int sanitized = sanitizeAdasAlert(value);
        if (sanitized == BydVehicleData.UNAVAILABLE) return;
        value = sanitized;
        boolean alerting;
        if (isAdasLevelWarningId(eventId)) {
            alerting = value >= 1;
        } else {
            // An event for THIS id proves its callback works, so the poll can stop
            // reading it (see anyCounterAdvanced). Recorded per id — an event for one
            // warning says nothing about the others.
            if (bsEventProvenIds.add(eventId)) {
                logger.info("ADAS warning events confirmed for id=" + eventId
                        + " — no longer polling it");
            }
            alerting = counterAdvanced(eventId, value);
        }
        // Only an ALERT is pushed from the event path. The "clear" edge is owned by
        // the hold timer in the automation layer: these signals are momentary
        // pulses, so treating a non-alerting event as "clear" would cancel a live
        // warning almost immediately.
        if (alerting) {
            if (isDiLink5ProducerActive()) {
                at.greenchili.surfmate.byd.dilink5.Dilink5TelemetryBridge.publishEvent(
                        "adas", 0, warningBit);
            } else {
                at.greenchili.surfmate.automation.condition.BlindSpotEvent.onAlert(warningBit);
            }
        }
    }

    static int adasWarningBitForId(int eventId) {
        if (eventId == BydFeatureIds.ADAS_FL_BLIND_SPOT_ALARM
                || eventId == BydFeatureIds.ADAS_LCA_WARNING_LEFT) {
            return BS_LEFT_BIT;
        }
        if (eventId == BydFeatureIds.ADAS_FR_BLIND_SPOT_ALARM
                || eventId == BydFeatureIds.ADAS_LCA_WARNING_RIGHT) {
            return BS_RIGHT_BIT;
        }
        if (eventId == BydFeatureIds.ADAS_RCTA_WARNING_LEFT) return RCTA_LEFT_BIT;
        if (eventId == BydFeatureIds.ADAS_RCTA_WARNING_RIGHT) return RCTA_RIGHT_BIT;
        if (eventId == BydFeatureIds.ADAS_DOW_WARN_LEFT) return DOW_LEFT_BIT;
        if (eventId == BydFeatureIds.ADAS_DOW_WARN_RIGHT) return DOW_RIGHT_BIT;
        return 0;
    }

    static boolean isAdasLevelWarningId(int eventId) {
        return eventId == BydFeatureIds.ADAS_FL_BLIND_SPOT_ALARM
                || eventId == BydFeatureIds.ADAS_FR_BLIND_SPOT_ALARM;
    }

    void onSettingsCallback(String method, Object[] args) {
        if (!initialized || isDiLink5DaemonProcess()) return;
        noteDiLink5ListenerEvent();
        if ("onRecoverOrSaveParamsChanged".equals(method)
                && args != null && args.length >= 4
                && args[0] instanceof Number
                && args[1] instanceof Number
                && args[2] instanceof Number
                && args[3] instanceof Number) {
            completeDiLink5SeatMemory(
                    ((Number) args[0]).intValue(),
                    ((Number) args[1]).intValue(),
                    ((Number) args[2]).intValue(),
                    ((Number) args[3]).intValue());
            return;
        }
        if ("onCpdImsSwitchStateChanged".equals(method)
                && args != null && args.length > 0
                && args[0] instanceof Number) {
            int value = ((Number) args[0]).intValue();
            if (isChildPresenceDetectionValue(value)) {
                completeDiLink5ChildPresence(value);
                BydVehicleData current = snapshot.get();
                if (current != null) {
                    publishNonChargingSnapshot(current.toBuilder()
                            .childPresenceDetection(value).build());
                }
            }
            return;
        }
        if ("onEnergyFeedbackStrengthChanged".equals(method)
                && args != null && args.length > 0 && args[0] instanceof Number) {
            int level = ((Number) args[0]).intValue() - 2;
            String word = level == 0 ? "standard"
                    : level == 1 ? "high"
                    : level == 2 ? "max" : null;
            if (word != null) {
                if (isDiLink5ProducerActive()) {
                    if (level != diLink5EnergyFeedback) {
                        diLink5EnergyFeedback = level;
                        at.greenchili.surfmate.byd.dilink5.Dilink5TelemetryBridge.publishEvent(
                                "regen", 0, level);
                    }
                } else {
                    at.greenchili.surfmate.automation.Automations.update(
                            at.greenchili.surfmate.automation.condition.BydEvent.ENERGY_REGEN,
                            word);
                }
            }
            return;
        }
        if ("onDataChanged".equals(method)) return;
        if (!"onDataEventChanged".equals(method) || args == null || args.length < 2) return;
        try {
            int eventId = ((Number) args[0]).intValue();
            int iVal = BydDeviceHelper.getIntValue(args[1]);
            // SDK reports 1=on, 2=off, 3=delay for CPD
            if (!isDiLink5Vehicle()
                    && eventId == BydFeatureIds.SETTING_CPD_SWITCH_STATUS
                    && isChildPresenceDetectionValue(iVal)) {
                BydVehicleData current = snapshot.get();
                if (current != null) {
                    publishNonChargingSnapshot(current.toBuilder()
                            .childPresenceDetection(iVal).build());
                }
                return;
            }

            // Interior ambient colour (1..31). The "all area" event does not fire, so
            // monitor the FRONT and BACK colour features (same numeric ids as
            // LIGHT_AMBIENT_FRONT/REAR_COLOR) and mirror the latest into the snapshot.
            // Must precede the seat 1..3 guard below (ambient values exceed that range).
            if (eventId == BydFeatureIds.LIGHT_AMBIENT_FRONT_COLOR
                    || eventId == BydFeatureIds.LIGHT_AMBIENT_REAR_COLOR) {
                if (iVal >= 1 && iVal <= 31) {
                    BydVehicleData current = snapshot.get();
                    if (current != null) {
                        publishNonChargingSnapshot(current.toBuilder().ambientColour(iVal).build());
                    }
                }
                return;
            }

            // Interior ambient MAIN SWITCH status. Placed before the seat 1..3 guard below,
            // which would otherwise swallow the 0 (off) edge — the very state this reports.
            if (applyAmbientEnabledEvent(eventId, iVal)) return;

            // SDK reports 1=off, 2=low, 3=high for seats. Anything else is unknown — ignore.
            if (iVal < 1 || iVal > 3) return;

            int normalized = iVal - 1;
            BydVehicleData current = snapshot.get();
            if (current == null) return;
            BydVehicleData.Builder b = current.toBuilder();
            int[] heat = (current.seatHeat == null) ? new int[2] : current.seatHeat.clone();
            int[] cool = (current.seatCool == null) ? new int[2] : current.seatCool.clone();

            if (eventId == BydFeatureIds.SET_DRIVER_SEAT_HEATING_STATE)         heat[0] = normalized;
            else if (eventId == BydFeatureIds.SET_DRIVER_SEAT_VENTILATING_STATE) cool[0] = normalized;
            else if (eventId == BydFeatureIds.SET_PASSENGER_SEAT_HEATING_STATE) heat[1] = normalized;
            else if (eventId == BydFeatureIds.SET_PASSENGER_SEAT_VENTILATING_STATE) cool[1] = normalized;
            else return;

            if (isDiLink5Vehicle()) {
                b.seatClimateAtMs(System.currentTimeMillis());
            }
            publishNonChargingSnapshot(b.seatHeat(heat).seatCool(cool).build());
        } catch (Exception ignored) {}
    }

    static String diagnosticValue(int value) {
        return value == Integer.MIN_VALUE ? "n/a" : Integer.toString(value);
    }

    // ==================== EXTENDED LISTENER HANDLERS ====================
    // These handler methods exist for future use. To activate, add a registerListener() call
    // in registerAllListeners() or registerBodyworkExtendedListeners() etc.

    private void handleSteeringAngleChanged(Object[] args) {
        if (args != null && args.length > 0 && snapshot.get() != null) {
            try {
                double angle = BydDeviceHelper.getDoubleValue(args[0]);
                if (!Double.isNaN(angle) && angle >= -780 && angle <= 780) {
                    BydVehicleData current = snapshot.get();
                    if (current != null) {
                        publishNonChargingSnapshot(current.toBuilder()
                                .steeringAngleDegrees(angle).build());
                    }
                }
            } catch (Exception e) { logger.debug("handleSteeringAngleChanged error: " + e.getMessage()); }
        }
    }

    private void handleAutoSystemStateChanged(Object[] args) {
        if (args != null && args.length > 0 && snapshot.get() != null) {
            try {
                int state = BydDeviceHelper.getIntValue(args[0]);
                if (state >= 0 && state <= 2) {
                    BydVehicleData current = snapshot.get();
                    if (current != null) {
                        publishNonChargingSnapshot(current.toBuilder()
                                .autoSystemState(state).build());
                    }
                }
            } catch (Exception e) { logger.debug("handleAutoSystemStateChanged error: " + e.getMessage()); }
        }
    }

    private void handleSunroofStateChanged(Object[] args) {
        if (args != null && args.length > 0 && snapshot.get() != null) {
            try {
                int state = BydDeviceHelper.getIntValue(args[0]);
                if (state >= 0 && state <= 255) {
                    BydVehicleData current = snapshot.get();
                    if (current != null) {
                        publishNonChargingSnapshot(current.toBuilder().sunroofState(state).build());
                    }
                }
            } catch (Exception e) { logger.debug("handleSunroofStateChanged error: " + e.getMessage()); }
        }
    }

    private void handleSunroofPositionChanged(Object[] args) {
        if (args != null && args.length > 0 && snapshot.get() != null) {
            try {
                int position = BydDeviceHelper.getIntValue(args[0]);
                if (position >= 0 && position <= 100) {
                    BydVehicleData current = snapshot.get();
                    if (current != null) {
                        publishNonChargingSnapshot(current.toBuilder()
                                .sunroofPosition(position).build());
                    }
                }
            } catch (Exception e) { logger.debug("handleSunroofPositionChanged error: " + e.getMessage()); }
        }
    }

    private void handleChargingCapacityChanged(Object[] args) {
        if (args != null && args.length > 0 && snapshot.get() != null) {
            try {
                double capacity = BydDeviceHelper.getDoubleValue(args[0]);
                if (!Double.isNaN(capacity) && capacity >= 0 && capacity <= 200) {
                    BydVehicleData current = snapshot.get();
                    if (current != null) {
                        publishNonChargingSnapshot(current.toBuilder().remainKwh(capacity).build());
                    }
                }
            } catch (Exception e) { logger.debug("handleChargingCapacityChanged error: " + e.getMessage()); }
        }
    }

    private void handleDrivingTimeChanged(Object[] args) {
        if (args != null && args.length > 0 && snapshot.get() != null) {
            try {
                double hours = BydDeviceHelper.getDoubleValue(args[0]);
                if (!Double.isNaN(hours) && hours >= 0 && hours <= 10000) {
                    BydVehicleData current = snapshot.get();
                    if (current != null) {
                        publishNonChargingSnapshot(current.toBuilder()
                                .drivingTimeHours(hours).build());
                    }
                }
            } catch (Exception e) { logger.debug("handleDrivingTimeChanged error: " + e.getMessage()); }
        }
    }

    private void handleKeyBatteryLevelChanged(Object[] args) {
        if (args != null && args.length > 0 && snapshot.get() != null) {
            try {
                int level = BydDeviceHelper.getIntValue(args[0]);
                if (level >= 0 && level <= 1) {
                    BydVehicleData current = snapshot.get();
                    if (current != null) {
                        publishNonChargingSnapshot(current.toBuilder()
                                .keyBatteryLevel(level).build());
                    }
                }
            } catch (Exception e) { logger.debug("handleKeyBatteryLevelChanged error: " + e.getMessage()); }
        }
    }

    /**
     * Dispatcher for the typed engine listener. Routes the three known
     * device-specific callbacks to existing handle* methods, and forwards
     * unrecognised feature-ID events to the discovery logger so we can
     * extend BydFeatureIds.Engine with whatever fluid temperature IDs this
     * firmware happens to publish.
     */
    void onEngineCallback(Object sourceDevice, long generation,
                                  String method, Object[] args) {
        long callbackObservedAtMs = System.currentTimeMillis();
        long lifecycleGeneration = callbackLifecycleGeneration.get();
        if (!isActiveEngineListener(
                sourceDevice, generation, lifecycleGeneration)) return;
        if (args == null) return;
        long bmsVersionAtDispatch = bmsEdgeVersion.get();
        long gunVersionAtDispatch = gunEdgeVersion.get();
        long typeVersionAtDispatch = chargingTypeVersion.get();
        long rateClearVersionAtDispatch = chargingRateClearVersion.get();
        try {
            if ("onEngineCoolantLevelChanged".equals(method)) {
                handleEngineCoolantLevelChanged(args);
                if (!loggedEngineCoolantEvent && args.length > 0) {
                    loggedEngineCoolantEvent = true;
                    int level = BydDeviceHelper.getIntValue(args[0]);
                    logger.info("Engine event FIRST: coolantLevel=" + level
                            + " (0=NORMAL,1=LOW)");
                }
                return;
            }
            if ("onOilLevelChanged".equals(method)) {
                handleOilLevelChanged(args);
                if (!loggedEngineOilEvent && args.length > 0) {
                    loggedEngineOilEvent = true;
                    int level = BydDeviceHelper.getIntValue(args[0]);
                    logger.info("Engine event FIRST: oilLevel=" + level + " (0-254)");
                }
                return;
            }
            if ("onEngineSpeedChanged".equals(method) && args.length > 0) {
                int rpm = ((Number) args[0]).intValue();
                if (rpm >= 0 && rpm <= 8000) {
                    BydVehicleData current = snapshot.get();
                    if (current != null) {
                        publishNonChargingSnapshot(current.toBuilder().engineSpeedRpm(rpm).build());
                    }
                }
                return;
            }
            if ("onDataEventChanged".equals(method) && args.length >= 2) {
                int eventId = ((Number) args[0]).intValue();
                Object eventValue = args[1];
                int rawInt = BydDeviceHelper.getIntValue(eventValue);
                double rawDbl = BydDeviceHelper.getDoubleValue(eventValue);

                // Known engine feature IDs — these are declared in
                // BYDAutoFeatureIds.Engine but the typed callbacks
                // (onEngineSpeedChanged etc.) are dormant on PHEV firmware,
                // so consume them off the generic event channel instead.
                // Apply the same sentinel filters and scaling as collectEngine.
                if (eventId == BydFeatureIds.ENGINE_SPEED
                        || eventId == BydFeatureIds.ENGINE_SPEED_ALT) {
                    // 8191 (0x1FFF) is a PHEV "engine off" sentinel observed on this
                    // firmware family; the standard BMS_UNAVAILABLE family covers the rest.
                    if (rawInt != BydFeatureIds.BMS_UNAVAILABLE
                            && rawInt != BydFeatureIds.INVALID_VALUE
                            && rawInt != BydFeatureIds.INVALID_VALUE_2
                            && rawInt != 8191
                            && rawInt >= 0 && rawInt <= 8000) {
                        BydVehicleData current = snapshot.get();
                        if (current != null) {
                            publishNonChargingSnapshot(current.toBuilder()
                                    .engineSpeedRpm(rawInt).build());
                        }
                    }
                    return;
                }
                if (eventId == BydFeatureIds.ENGINE_POWER) {
                    // The event's intValue carries the raw CAN signal; doubleValue is
                    // typically 0.0 on the listener path. Same dual-scale heuristic as
                    // collectEngine: positive raw > 100 uses the 0.1 multiplier; negative values
                    // are already kW. Range-filter excludes sentinels.
                    double raw = (rawInt != Integer.MIN_VALUE) ? (double) rawInt : rawDbl;
                    if (!Double.isNaN(raw) && raw >= -200.0 && raw <= 400.0) {
                        double kw = scaleEnginePowerKw(raw);
                        // After scaling, re-check the kW range so a hectowatt value
                        // like 3095 (→ 309.5) gets rejected instead of mis-stored.
                        //
                        // Sentinel check MUST be here too, not only in collectEngine's two read
                        // paths. This generic-event listener is a THIRD writer of the same field,
                        // and on the targeted PHEV firmware it is the DOMINANT one: the typed
                        // listeners are dormant there (see the note above), and while parked the
                        // poll interval is 90 s, so the listener supplies nearly every refresh.
                        // A -1.0 sentinel also survives the ACC-off gate below (-1.0 > -0.3 is
                        // false), so without this the phantom re-entered the snapshot downstream
                        // of the filter and ChargingDetector behaviour was bit-identical to
                        // pre-fix — it also re-armed after invalidateAccDependentSignals() had
                        // just cleared it on the ACC-off edge (invariant I4).
                        if (kw >= -200.0 && kw <= 400.0 && !isEnginePowerSentinel(kw)) {
                            // ACC OFF gating: when the key is removed, the only
                            // physically plausible engine-power direction is
                            // current INTO the pack (kw < 0, plug-in charging).
                            // Positive readings while parked are stale ECU
                            // residue or sensor noise — accepting them lets the
                            // ChargingDetector's L3 inference falsely conclude
                            // "engine is running" or wash out a real charging
                            // signal. Reject them; preserve negative values so
                            // charging-while-parked detection still works.
                            if (!accIsOn && kw > -ENGINE_POWER_CHARGING_DEADBAND) {
                                return;
                            }
                            synchronized (chargingEdgePublishLock) {
                                if (!isActiveEngineListener(
                                        sourceDevice, generation,
                                        lifecycleGeneration)) return;
                                BydVehicleData current = snapshot.get();
                                if (allowsEnginePowerCallback(
                                        current, kw, accIsOn,
                                        bmsVersionAtDispatch, bmsEdgeVersion.get(),
                                        gunVersionAtDispatch, gunEdgeVersion.get(),
                                        typeVersionAtDispatch, chargingTypeVersion.get(),
                                        rateClearVersionAtDispatch,
                                        chargingRateClearVersion.get(),
                                        callbackObservedAtMs,
                                        hasCoherentPostFinishedRateProof(
                                                current, callbackObservedAtMs))) {
                                    try (at.greenchili.surfmate.monitor.ChargingDetector
                                                     .PublicationMutation ignored =
                                                 at.greenchili.surfmate.monitor.ChargingDetector
                                                         .beginPublicationMutation()) {
                                        // Preserve dispatch time rather than lock-acquisition time.
                                        // The terminal proof requires this callback itself to have
                                        // begun after FINISHED.
                                        BydVehicleData published = current.toBuilder()
                                                .enginePowerKw(kw)
                                                .enginePowerAtMs(callbackObservedAtMs)
                                                .build();
                                        snapshot.set(published);
                                        enginePowerEdgeVersion.incrementAndGet();
                                        publishAutomationSnapshot(published);
                                    }
                                }
                            }
                        }
                    }
                    return;
                }
                if (eventId == BydFeatureIds.ENGINE_FRONT_MOTOR_SPEED) {
                    // Front motor RPM is negated to match the cluster's display
                    // convention (forward motion = positive). Filter sentinels.
                    if (rawInt != Integer.MIN_VALUE
                            && rawInt != BydFeatureIds.BMS_UNAVAILABLE
                            && rawInt != BydFeatureIds.INVALID_VALUE
                            && rawInt != BydFeatureIds.INVALID_VALUE_2
                            && Math.abs(rawInt) <= 25000) {
                        BydVehicleData current = snapshot.get();
                        if (current != null) {
                            publishNonChargingSnapshot(current.toBuilder()
                                    .frontMotorSpeed(-rawInt).build());
                        }
                    }
                    return;
                }
                if (eventId == BydFeatureIds.ENGINE_REAR_MOTOR_SPEED) {
                    if (rawInt != Integer.MIN_VALUE
                            && rawInt != BydFeatureIds.BMS_UNAVAILABLE
                            && rawInt != BydFeatureIds.INVALID_VALUE
                            && rawInt != BydFeatureIds.INVALID_VALUE_2
                            && Math.abs(rawInt) <= 25000) {
                        BydVehicleData current = snapshot.get();
                        if (current != null) {
                            publishNonChargingSnapshot(current.toBuilder()
                                    .rearMotorSpeed(rawInt).build());
                        }
                    }
                    return;
                }
                if (eventId == BydFeatureIds.ENGINE_FRONT_MOTOR_TORQUE) {
                    // Negated to match cluster convention (same as collectEngine).
                    if (!Double.isNaN(rawDbl) && Math.abs(rawDbl) <= 1000.0) {
                        BydVehicleData current = snapshot.get();
                        if (current != null) {
                            publishNonChargingSnapshot(current.toBuilder()
                                    .frontMotorTorque(-rawDbl).build());
                        }
                    }
                    return;
                }

                // Unknown ID — log once for discovery (capped at 32 unique IDs).
                logUnknownEngineEventOnce(eventId, rawInt, rawDbl);
            }
        } catch (Exception e) {
            logger.debug("onEngineCallback error (" + method + "): " + e.getMessage());
        }
    }

    private void logUnknownEngineEventOnce(int eventId, int rawInt, double rawDbl) {
        if (loggedUnknownEngineIds.size() >= MAX_UNKNOWN_ENGINE_IDS) return;
        if (loggedUnknownEngineIds.putIfAbsent(eventId, Boolean.TRUE) != null) return;
        logger.info("Engine event UNKNOWN id=" + eventId
                + " intValue=" + (rawInt == Integer.MIN_VALUE ? "n/a" : Integer.toString(rawInt))
                + " doubleValue=" + (Double.isNaN(rawDbl) ? "n/a" : Double.toString(rawDbl))
                + " — if this looks like a coolant/oil temp, add it to BydFeatureIds.Engine");
    }

    private void handleEngineCoolantLevelChanged(Object[] args) {
        if (args != null && args.length > 0 && snapshot.get() != null) {
            try {
                int level = BydDeviceHelper.getIntValue(args[0]);
                if (level >= 0 && level <= 1) {
                    BydVehicleData current = snapshot.get();
                    if (current != null) {
                        publishNonChargingSnapshot(current.toBuilder()
                                .engineCoolantLevel(level).build());
                    }
                }
            } catch (Exception e) { logger.debug("handleEngineCoolantLevelChanged error: " + e.getMessage()); }
        }
    }

    private void handleOilLevelChanged(Object[] args) {
        if (args != null && args.length > 0 && snapshot.get() != null) {
            try {
                int level = BydDeviceHelper.getIntValue(args[0]);
                if (level >= 0 && level <= 254) {
                    BydVehicleData current = snapshot.get();
                    if (current != null) {
                        publishNonChargingSnapshot(current.toBuilder().oilLevel(level).build());
                    }
                }
            } catch (Exception e) { logger.debug("handleOilLevelChanged error: " + e.getMessage()); }
        }
    }
}
