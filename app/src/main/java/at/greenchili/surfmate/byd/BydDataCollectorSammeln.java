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
 * Teil von {@link BydDataCollector}: Sammelzyklus (collectAll), ACC-Zustand, Lade-Belege, PHEV-Restenergie.
 *
 * <p>Q-5 (0.1.43.41): Die frühere Riesendatei ist nur aufgeteilt, nicht umgebaut. Die Kette
 * {@code BydDataCollectorBasis} → Teilklassen → {@code BydDataCollector} ist ein einziges Objekt;
 * Zustand liegt in der Basis, statische Felder und Typen im Kern. Keine Logik hier ändern,
 * ohne die Codekarte (Abschnitt byd/) zu lesen.
 */
public abstract class BydDataCollectorSammeln extends BydDataCollectorFastPoll {

    BydDataCollectorSammeln() {}


    /**
     * True when {@code device} already has our listener attached, so the caller should skip it.
     * Null devices report false — the register helpers null-check anyway and will report failure.
     */
    boolean alreadyRegistered(Object device) {
        return device != null && Boolean.TRUE.equals(registeredHandles.get(device));
    }

    /**
     * Mark a handle as attached iff this pass actually attempted it.
     *
     * @param field    the live field value (the real device)
     * @param attempted the local that {@code registerAllListeners} used — null when the handle was
     *                  skipped because it was already registered, in which case there is nothing new
     *                  to record
     */
    void markRegistered(Object field, Object attempted) {
        // Marks ONLY on a recorded success. registerAllListeners() calls noteRegisterOk(device) in
        // each branch that actually attached, so a handle whose registration FAILED is never marked
        // and is retried on the next init.
        //
        // The earlier version marked whenever the handle was merely ATTEMPTED, which inverted the
        // intent: the ~25 call sites discard the helper's boolean, so a first init that failed under
        // the broken synthetic Context marked the handle anyway and the ACC-ON re-init then skipped
        // it — killing charging/instrument/bodywork/doorLock callbacks for the process lifetime.
        // That traded "fires twice" for "never fires", which is strictly worse.
        if (field != null && attempted != null && registerOkThisPass.contains(attempted)) {
            registeredHandles.put(field, Boolean.TRUE);
        }
    }

    /** Called by registerAllListeners() from each branch that actually attached a listener. */
    boolean noteRegisterOk(Object device, boolean ok) {
        if (ok && device != null) registerOkThisPass.add(device);
        return ok;
    }

    void noteDiLink5ListenerEvent() {
        if (isDiLink5ProducerActive()) {
            lastDiLink5ListenerEventElapsedMs = SystemClock.elapsedRealtime();
        }
    }

    void maybeRecoverDiLink5Listeners(double speedKmh) {
        if (!isDiLink5ProducerActive()) return;
        if (BydDeviceHelper.hasDetachedRetainedListeners(
                speedDevice,
                collectDataDevice,
                chargingDevice,
                instrumentDevice,
                statisticDevice,
                tyreDevice,
                settingDevice,
                energyDevice)) {
            recoverDiLink5Listeners("incomplete listener refresh", false);
            return;
        }
        if (!(speedKmh > 2.0)) return;
        long now = SystemClock.elapsedRealtime();
        long lastEvent = lastDiLink5ListenerEventElapsedMs;
        if (lastEvent <= 0L || now - lastEvent < DILINK5_LISTENER_SILENCE_MS) return;
        recoverDiLink5Listeners("moving callback stall", false);
    }

    void recoverDiLink5Listeners(String reason, boolean force) {
        if (!isDiLink5ProducerActive()) return;
        long now = SystemClock.elapsedRealtime();
        if (!force
                && now - lastDiLink5ListenerRecoveryElapsedMs
                        < DILINK5_LISTENER_RECOVERY_INTERVAL_MS) {
            return;
        }
        lastDiLink5ListenerRecoveryElapsedMs = now;
        int refreshed = BydDeviceHelper.refreshRetainedListeners(
                speedDevice,
                collectDataDevice,
                chargingDevice,
                instrumentDevice,
                statisticDevice,
                tyreDevice,
                settingDevice,
                energyDevice);
        if (refreshed > 0) {
            lastDiLink5ListenerEventElapsedMs = now;
            logger.warn("DI5 listener channel refreshed after " + reason
                    + " (" + refreshed + " listeners)");
        }
    }

    /** Called by CameraDaemon when ACC state changes. Adjusts poll rate accordingly. */
    public synchronized void setAccState(boolean isOn) {
        boolean wasOn = this.accIsOn;
        this.accIsOn = isOn;

        if (wasOn != isOn) {
            try (at.greenchili.surfmate.monitor.ChargingDetector.PublicationMutation ignored =
                         at.greenchili.surfmate.monitor.ChargingDetector.beginPublicationMutation()) {
                // Notify the fused detector first so it can invalidate ACC-dependent signals
                // before the corresponding collector value becomes externally stable.
                at.greenchili.surfmate.monitor.ChargingDetector.getInstance().updateAccState(isOn);

                // ACC just turned ON: easy-entry's job is done (or never started) — disarm.
                // Keeps a mid-poll episode from surviving into a drive if ACC comes on
                // before the seat settles.
                if (isOn && anyReferenced(at.greenchili.surfmate.automation.condition.BydEvent.EASY_ENTRY)) {
                    stopEasyEntryPoll();
                    publishEasyEntry("idle");
                }

                // ACC just transitioned OFF: also clear the snapshot's enginePowerKw so direct
                // snapshot consumers cannot retain the last drive's value while parked.
                if (!isOn) {
                    diLink5DynamicsObservedAtElapsedMs = 0L;
                    synchronized (chargingEdgePublishLock) {
                        BydVehicleData current = snapshot.get();
                        if (current != null) {
                            boolean engineInvalidated =
                                    !Double.isNaN(current.enginePowerKw);
                            BydVehicleData published = isDiLink5ProducerActive()
                                    ? clearStaleDiLink5DrivingFields(current) : current;
                            if (engineInvalidated) {
                                published = published.toBuilder()
                                        .enginePowerKw(Double.NaN).build();
                            }
                            if (published != current) {
                                snapshot.set(published);
                                if (engineInvalidated) {
                                    enginePowerEdgeVersion.incrementAndGet();
                                }
                                publishAutomationSnapshot(published);
                                logger.info("ACC OFF: invalidated stale driving telemetry");
                            }
                        }
                    }
                }
            }
        } else {
            at.greenchili.surfmate.monitor.ChargingDetector.getInstance().updateAccState(isOn);
        }

        if (!wasOn && isOn && isDiLink5ProducerActive()) {
            diLink5WakeRecoveryRequested.set(true);
        }

        // NOTE: the snapshot's powerLevel is deliberately NOT rewritten here. It is only
        // refreshed by collectBodywork, so it can carry a stale value across this edge and fight
        // the instant "power" publish (Invariant 1) — but correcting it would need a
        // snapshot rewrite. BydEvent itself suppresses a power value that contradicts this flag,
        // so the next committed publication cannot strobe an unrelated AC rule.

        // Restart poll scheduler at the appropriate rate
        if (initialized && pollScheduler != null && !pollScheduler.isShutdown()) {
            pollScheduler.shutdownNow();
            long interval = pollIntervalMs(isOn, isDiLink5ProducerActive(), parkedPollMs());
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
            }, 0, interval, java.util.concurrent.TimeUnit.MILLISECONDS);
            logger.info("BydDataPoll rate changed to " + (interval / 1000) + "s (ACC " + (isOn ? "ON" : "OFF") + ")");
        }
        if (isDiLink5ProducerActive()) startFastDynamicsPoll();
    }

    /**
     * Scheduled entry point. The generation/lifecycle check intentionally runs after this method has
     * acquired the collector monitor; shutdownNow cannot interrupt a thread blocked on that monitor.
     */
    synchronized boolean collectAllFromScheduler(long schedulerGeneration) {
        if (!initialized || schedulerGeneration != pollSchedulerGeneration.get()) {
            return false;
        }
        collectAll();
        return true;
    }

    /**
     * Current ACC (ignition) state as last set by {@link #setAccState} on the ACC edge.
     * Defaults to {@code true} (fail toward polling) until the first edge is observed.
     * Used by the fast automation pollers to skip their live SDK reads while parked —
     * accelerator / brake / steering / gear / drive mode / regen are all inert with the key
     * removed, so reading them 1–4x/sec on a parked car is pure waste. The reads resume on the
     * very next tick once ACC returns, so trigger latency is unchanged.
     *
     * <p><b>Do NOT gate the turn signal on this.</b> {@link #readTurnNow} folds the HAZARD
     * flash state into both side bits, and hazards are used on a parked car — gating it would
     * silently kill a hazard-driven rule and could strand a side latched "on". Blind spot is
     * likewise only NARROWED while parked (door-open warning stays armed), never gated off.
     */
    public boolean isAccOn() {
        return accIsOn;
    }

    /**
     * Collect core telemetry data from devices into the snapshot.
     * Safe to call from any thread.
     * 
     * Hard-throttled: will not poll devices if called within 5 seconds of the last poll.
     * 
     * Only polls CORE devices (used by ABRP, MQTT, trips, SOC history).
     * When ACC is off, skips speed/engine/gearbox (always 0 when parked).
     * Display-only devices are NOT polled — updated via listeners or on-demand.
     */
    /** True if ANY of the given automation events is referenced by an enabled automation.
     *  Used to self-gate the display-only device polls below so they cost nothing (no SDK
     *  read) unless a rule actually keys off that signal. Never throws. */
    static boolean anyReferenced(at.greenchili.surfmate.automation.condition.EventData... keys) {
        if (isDiLink5ProducerProcess()) return true;
        try {
            for (at.greenchili.surfmate.automation.condition.EventData k : keys) {
                if (at.greenchili.surfmate.automation.Automations.isEventReferenced(k)) return true;
            }
        } catch (Throwable ignored) { }
        return false;
    }

    /**
     * Declare whether {@code key}'s recording flow currently draws the
     * low/high-beam overlay fields. Safe to call from any thread.
     */
    public static void setOverlayBeamDemand(String key, boolean wanted) {
        if (key == null) return;
        if (wanted) beamDemand.add(key);
        else beamDemand.remove(key);
    }

    /** True if any active overlay flow draws the beam fields. */
    private static boolean overlayWantsBeams() {
        return !beamDemand.isEmpty();
    }

    /**
     * Use the S7 car_service property bus as the final DiLink 5 telemetry
     * source. The legacy SDK remains available for controls/events, while
     * non-DiLink5 models return before doing any work.
     */
    private static void applyCarSvcTelemetry(BydVehicleData.Builder builder) {
        try {
            CarSvcTelemetry.applyTo(builder);
        } catch (Throwable t) {
            logger.debug("car_service telemetry overlay failed: " + t.getMessage());
        }
    }

    public synchronized void collectAll() {
        if (isDiLink5DaemonProcess()) return;
        long now = System.currentTimeMillis();

        // Hard throttle: skip if called within MIN_COLLECT_INTERVAL_MS of last poll.
        if (now - lastCoreCollectTime < MIN_COLLECT_INTERVAL_MS) {
            return;
        }
        try (at.greenchili.surfmate.monitor.ChargingDetector.PublicationMutation ignored =
                     at.greenchili.surfmate.monitor.ChargingDetector.beginPublicationMutation()) {
            lastCoreCollectTime = now;

            long pollGeneration = chargingPollGeneration.incrementAndGet();
            BydVehicleData.Builder b = (snapshot.get() != null) ? snapshot.get().toBuilder() : new BydVehicleData.Builder();
            b.availableDevices(availableDevices.toArray(new String[0]));
            b.unavailableDevices(unavailableDevices.toArray(new String[0]));
            java.util.concurrent.ScheduledExecutorService fastScheduler =
                    fastPollScheduler;
            boolean diLink5FastRefresh = useDiLink5FastRefresh(
                    isDiLink5ProducerActive(),
                    fastScheduler != null && !fastScheduler.isShutdown());

        // ALWAYS needed: battery, SOC, charging, temperature, 12V
        collectBodywork(b);     // SOC, 12V, remainKwh, powerLevel
        collectStatistic(b);    // SOC, mileage, range, cellTemps, cellVoltages
        collectSocTarget(b);    // configured SOC target/hold percentage
        ChargingObservationVersions chargingObserved = collectChargingOrdered(b);
        collectInstrumentOrdered(b, chargingObserved); // outsideTemp, externalChargingPower
        collectOta(b);          // 12V voltage (precise)
        collectTyre(b);         // pressure (kPa), pressure/leak/signal state per wheel

        // DRIVING ONLY: skip most when ACC is off (values are always 0/stale when parked).
        // EXCEPTION: enginePower remains meaningful when the car is plugged in and
        // charging — current flowing into the pack reads negative on the engine
        // bus and is the most authoritative charging signal we have on PHEVs
        // (where chargingGunState is often UNAVAILABLE and chargingState is
        // stuck at 15=IDLE due to firmware bugs). Detect "probably charging"
        // from the listener-delivered chargingPower / externalChargingPower
        // values populated from typed callbacks even while ACC is off.
        if (accIsOn) {
            if (!isDiLink5Vehicle()) {
                collectSpeed(b);        // speed, accel, brake
                collectGearbox(b);      // gearMode
            }
            collectEngineOrdered(b, chargingObserved); // enginePower, motorSpeed/torque
            collectSteeringAngle(b);// live steering angle (init-only otherwise → dead trigger)
        } else {
            // NB the power terms here read fields the admission gate populates, so on a trim whose
            // gun state is UNAVAILABLE and whose BMS sits at IDLE they can both be NaN even during a
            // real charge. The detector's own ungated observation is the reliable signal in that
            // case, so consult it too — otherwise engine power (the most authoritative charging
            // evidence on such a PHEV) is never collected and the detector is starved of the one
            // input that could resolve the session.
            boolean rawSignalActive = false;
            try {
                rawSignalActive = at.greenchili.surfmate.monitor.ChargingDetector.getInstance()
                        .hasRecentRawChargingSignal();
            } catch (Throwable rawSignalError) {}
            boolean possiblyCharging =
                (!Double.isNaN(b.chargingPowerKw) && Math.abs(b.chargingPowerKw) > 0.1)
                || (!Double.isNaN(b.externalChargingPowerKw) && b.externalChargingPowerKw > 0.1)
                || rawSignalActive
                || b.chargingState == 1   // BMS explicitly says CHARGING
                || b.chargingGunState == 2 || b.chargingGunState == 3
                || b.chargingGunState == 4 || b.chargingGunState == 5;
            if (possiblyCharging) {
                collectEngineOrdered(b, chargingObserved); // adds enginePowerKw → confirms direction
            }
        }

        // Read AC_TEMP_INSIDE exactly once for this poll. Both legacy cabin fields consume this
        // one observation, and the result tells cloud fallback whether the HAL answered now
        // rather than merely leaving a carried-forward value in the builder.
        boolean cabinTempHalSucceeded = collectCabinTemperature(b);

        // Extended data consumed by ABRP/MQTT/trips
        collectStatisticExtended(b);   // SOH, driving time, key battery
        collectInstrumentExtended(b);  // trip data, consumption
        // AC device: acStartState/fan. Normally a "display-only,
        // listener-driven" device, but its listener (onDisplayCallback) is a
        // deliberate no-op, so without polling here acStartState was
        // read exactly once at init (collectAllFull) and then carried forward
        // unchanged on every toBuilder() poll. Poll it every cycle (ACC on AND off),
        // except when DI5's synchronized one-second refresh is already doing the
        // same read. The cabin read above remains separate so this method cannot
        // read the same AC_TEMP_INSIDE channel a second time.
        if (!diLink5FastRefresh) collectAc(b);
        // Charging rest time (time-to-full) HAL fallback. The primary feature-ID
        // read lives in collectInstrument() above, but many trims/firmware leave
        // those instrument IDs at 255/not-available while charging — so the
        // dashboard "Time to full" stayed blank because the chargingDevice
        // getChargingRestTime() fallback only ran once at init (collectAllFull).
        // Run it every poll here so a live charge populates rest time. The method
        // self-guards on chargingRestTimeHours==UNAVAILABLE, so it only fills the
        // gap and never clobbers a good feature-ID value.
        collectChargingExtended(b);    // charging rest time (fallback)

        // Key proximity probe — runs every poll (ACC on or off) so we keep observing
        // fob state across the parked-charging window and any "approach unlock" event.
        collectKeyProximity(b);

        // Door open/close POLL fallback — every cycle, ACC on AND off. The HAL stops
        // pushing onDoorStateChanged callbacks when parked, so a door automation only
        // fired with the car on; polling getDoorState(area) here keeps it working parked.
        // Self-guards on "no door listeners" so it's a true no-op without a door rule.
        if (!diLink5FastRefresh) pollDoorStatesNow();

        // ── Display-only device polls, self-gated per automation event ──────────────
        // These devices were polled ONLY in collectAllFull() (daemon init + on-demand
        // HTTP), so after startup their fields were frozen: the toBuilder() snapshot
        // carried the init value forward and the corresponding automation events never
        // transitioned — so a trigger/condition on them could never fire (field-reported
        // for seatbelt; the same root cause as the gear-P bug). Their HAL listeners cover
        // only a subset (light→DRL only, adas→SLW, settings→CPD/ambient/seatHeat), leaving
        // the rest stale. Poll each on the LIVE path, but ONLY when an enabled automation
        // references its event — anyReferenced() gates the SDK read to zero cost otherwise.
        // Cheap HAL getters, each self-guarded + try/catch inside its collector.
        // Seatbelt (buckled/unbuckled) — instrument device — AND seat occupancy, which is
        // read in the SAME collector off the safety-belt device. The occupant events must be
        // named here too: collectSafetyBelt is the only producer of passengerDetection, so
        // gating it on the belt events alone left occupancy permanently null (never published,
        // so an occupancy trigger/condition could never fire) unless the user happened to also
        // have a seatbelt automation.
        // OCCUPANT_DRIVER is named here too: it is inferred from the driver belt (plus the
        // reminder mask), so it needs this collector running for the same reason the belt
        // events do — otherwise a driver-occupancy rule alone would leave the belt unpolled.
        if (!diLink5FastRefresh
                && anyReferenced(at.greenchili.surfmate.automation.condition.BydEvent.SEATBELT_DRIVER,
                          at.greenchili.surfmate.automation.condition.BydEvent.SEATBELT_PASSENGER,
                          at.greenchili.surfmate.automation.condition.BydEvent.OCCUPANT_PASSENGER,
                          at.greenchili.surfmate.automation.condition.BydEvent.OCCUPANT_DRIVER)) {
            collectSafetyBelt(b);
        }
        // Drive mode + powertrain (EV/HEV) — energy/drive-config device.
        if (!(diLink5FastRefresh && accIsOn)
                && (isDiLink5ProducerActive()
                    || anyReferenced(at.greenchili.surfmate.automation.condition.BydEvent.DRIVE_MODE,
                          at.greenchili.surfmate.automation.condition.BydEvent.POWERTRAIN_MODE))) {
            collectEnergy(b);
        }
        // Lights (hazard / high-beam / low-beam) + auto-lights — light device. The light
        // callback refreshes only DRL, so these need the poll. (DRL stays callback-fed.)
        //
        // NOT automation-only: collectLight is the SOLE producer of lowBeam/highBeam,
        // and three non-automation consumers read them off this snapshot —
        // the burn-in telemetry overlay (OverlayBitmapRenderer LOW_BEAM/HIGH_BEAM
        // fields), /api/vehicle-control's lights block, and the MQTT
        // light_low_beam/light_high_beam topics. Gating purely on anyReferenced()
        // meant that, with no lights automation enabled, the beams were read once
        // in collectAllFull() at init and then carried forward unchanged forever by
        // toBuilder() — so the overlay's beam glyphs were frozen at their boot
        // state (the reported "headlight icons don't work") and MQTT/API reported a
        // stale value. Poll whenever an automation OR the overlay wants beams.
        if (!diLink5FastRefresh
                && (anyReferenced(at.greenchili.surfmate.automation.condition.BydEvent.LIGHTS_HAZARD,
                          at.greenchili.surfmate.automation.condition.BydEvent.LIGHTS_HIGH_BEAM,
                          at.greenchili.surfmate.automation.condition.BydEvent.LIGHTS_LOW_BEAM,
                          at.greenchili.surfmate.automation.condition.BydEvent.AUTO_LIGHTS)
                    || overlayWantsBeams())) {
            collectLight(b);
        }
        // Interior ambient MAIN SWITCH — UNGATED, every poll. Deliberately NOT folded into the
        // automation-gated collectLight above, for two reasons:
        //  (1) its non-automation consumers (the HA switch, MQTT ambient_enabled, the /api state
        //      lights object) would otherwise never see a change, because collectAllFull runs
        //      only at daemon init;
        //  (2) one of its two tiers is the carsettings PROVIDER, for which no HAL callback can
        //      ever fire — so unlike beams, the listener cannot cover the gap. On a
        //      provider-only trim the state would latch at its boot value forever, and the HA
        //      toggle would then resolve against a stale "on" and look dead.
        // Cost is two cheap reads (one reflective HAL get + one provider get), both self-guarded
        // and each returning UNAVAILABLE rather than a fabricated 0. Runs regardless of
        // lightDevice, since the provider tier needs no Light device.
        if (isDiLink5Vehicle()) b.ambientEnabled(BydVehicleData.UNAVAILABLE);
        int ambientOn = getAmbientLightEnabled();
        if (ambientOn != BydVehicleData.UNAVAILABLE) b.ambientEnabled(ambientOn);
        // Steering-wheel heater — UNGATED, every poll, for the same reason as the ambient
        // switch above: its producer collectSettings() runs only in collectAllFull() at
        // daemon init, and no settings-HAL callback covers this id (onSettingsCallback
        // handles only CPD, ambient, and the four seat channels). Left init-only, the
        // value would latch at its boot state forever — the /api/vehicle/state tile would
        // then keep reverting the user's own successful toggle on the next poll.
        if (!diLink5FastRefresh) {
            int wheelHeat = getSteeringWheelHeatingState();
            if (wheelHeat != BydVehicleData.UNAVAILABLE) {
                b.steeringWheelHeat(wheelHeat);
            }
        }
        // Slope (incline degrees) — sensor device. 0.1.44 (P1): also while a live display asks for it (SteigungLive).
        if (anyReferenced(at.greenchili.surfmate.automation.condition.BydEvent.SLOPE)
                || SteigungLive.gewuenscht(System.currentTimeMillis())) {
            collectSensor(b);
        }
        // Central-lock state (locked/unlocked) — OTA rail (getLFDoorLockState). Published
        // here on the ALWAYS-ALIVE poll loop (both ACC-on and ACC-off) so a "when the car
        // locks/unlocks" automation fires regardless of vehicle state. Previously the only
        // publisher was CameraDaemon.applyLockEvent, which runs solely inside the ACC-off
        // surveillance arm-gate AND early-returns while ACC is on — so the lock trigger was
        // dead outside that narrow window (the reported "lock trigger doesn't fire" bug).
        // Self-gated by anyReferenced so it costs nothing unless a rule keys off it.
        if (!diLink5FastRefresh
                && (anyReferenced(at.greenchili.surfmate.automation.condition.BydEvent.LOCK)
                // 0.1.43.51 „aufgesperrt“ melden, auch wenn der Wächter nicht aufs Schloss wartet (ab Werk aus)
                || at.greenchili.surfmate.surveillance.WarnungenKonfig.an(
                        at.greenchili.surfmate.surveillance.WarnungenKonfig.AUFGESPERRT))) {
            collectLockState();
        }
        // Nearest radar obstacle (cm) — radar/PDC device (parked-radar dependent).
        if (anyReferenced(at.greenchili.surfmate.automation.condition.BydEvent.RADAR_NEAREST)) {
            collectRadar(b);
        }
        // Air quality PM2.5 — dedicated pm2p5 device. MUST be on this periodic path, not only
        // in collectAllFull(): that runs at daemon init / the ACC-ON edge only, so a value read
        // there is carried forward by toBuilder() unchanged for the whole drive. Cabin PM2.5
        // climbing in a tunnel would never reach a "PM2.5 above X" rule, and — because
        // mergeCloudData below only fills when the field is still UNAVAILABLE — a stale local
        // value would also block the cloud value that used to refresh every poll.
        if (anyReferenced(at.greenchili.surfmate.automation.condition.BydEvent.PM25_INSIDE,
                at.greenchili.surfmate.automation.condition.BydEvent.PM25_OUTSIDE)) {
            collectPm25(b);
        }
        if (isDiLink5ProducerActive()) {
            collectAdas(b);
            if (!diLink5FastRefresh) collectSettings(b);
            collectPower(b);
            collectDoorLock(b);
            collectBodyworkExtended(b);
            if (!accIsOn) b.steeringAngleDegrees(Double.NaN);
            collectEngineExtended(b);
        }

        // Cloud data merge (when toggle enabled and data is fresh)
        mergeCloudData(b, cabinTempHalSucceeded);
        applyCarSvcTelemetry(b);

            BydVehicleData built = b.build();
            if (isDiLink5ProducerActive() && !accIsOn) {
                built = clearStaleDiLink5DrivingFields(built);
            }
            built = publishCollectedSnapshot(built, chargingObserved, pollGeneration);
        }
    }

    /**
     * Force a full collection of ALL data including display-only fields.
     * Bypasses the 5-second throttle. Called by the HTTP API when a client
     * explicitly requests the full vehicle data, or during init().
     */
    public synchronized void collectAllFull() {
        if (isDiLink5DaemonProcess()) return;
        try (at.greenchili.surfmate.monitor.ChargingDetector.PublicationMutation ignored =
                     at.greenchili.surfmate.monitor.ChargingDetector.beginPublicationMutation()) {
            lastCoreCollectTime = 0;  // Bypass throttle

            long pollGeneration = chargingPollGeneration.incrementAndGet();
            BydVehicleData.Builder b = (snapshot.get() != null) ? snapshot.get().toBuilder() : new BydVehicleData.Builder();
            b.availableDevices(availableDevices.toArray(new String[0]));
            b.unavailableDevices(unavailableDevices.toArray(new String[0]));

        // Core devices
        collectBodywork(b);
        if (!isDiLink5Vehicle()) collectSpeed(b);
        collectStatistic(b);
        collectSocTarget(b);
        ChargingObservationVersions chargingObserved = collectChargingOrdered(b);
        collectInstrumentOrdered(b, chargingObserved);
        collectEngineOrdered(b, chargingObserved);
        collectOta(b);
        if (!isDiLink5Vehicle()) collectGearbox(b);

        // Read AC_TEMP_INSIDE exactly once for this poll and publish that one observation to
        // both legacy cabin fields.
        boolean cabinTempHalSucceeded = collectCabinTemperature(b);

        // Display-only devices (normally listener-driven, polled here on-demand)
        collectAc(b);
        collectLight(b);
        // Ambient main switch — separate from collectLight on purpose (it also has a
        // carsettings-provider tier that works with no Light device); see the ungated call on
        // the incremental path for the full rationale.
        if (isDiLink5Vehicle()) b.ambientEnabled(BydVehicleData.UNAVAILABLE);
        int ambientOn = getAmbientLightEnabled();
        if (ambientOn != BydVehicleData.UNAVAILABLE) b.ambientEnabled(ambientOn);
        collectAdas(b);
        collectSettings(b);
        collectPower(b);
        collectSafetyBelt(b);
        collectTyre(b);
        collectDoorLock(b);
        collectSensor(b);
        collectEnergy(b);
        collectRadar(b);

        // Extended data — core + display-only
        collectStatisticExtended(b);   // SOH, driving time, key battery
        collectInstrumentExtended(b);  // trip data, consumption
        collectChargingExtended(b);    // charging rest time
        collectBodyworkExtended(b);
        // PM2.5 independently of the bodywork device: collectBodyworkExtended early-returns when
        // bodyworkDevice is null, which would silently skip air quality on a trim that HAS the
        // pm2p5 device but no bodywork one. collectPm25 self-guards on its own null device.
        collectPm25(b);                // air quality, inside + outside (µg/m³)
        collectEngineExtended(b);      // coolant, oil, engine code

        // Cloud data merge (when toggle enabled and data is fresh)
        mergeCloudData(b, cabinTempHalSucceeded);
        applyCarSvcTelemetry(b);

            BydVehicleData built = b.build();
            if (isDiLink5ProducerActive() && !accIsOn) {
                built = clearStaleDiLink5DrivingFields(built);
            }
            built = publishCollectedSnapshot(built, chargingObserved, pollGeneration);
            lastCoreCollectTime = System.currentTimeMillis();
        }
    }

    /**
     * Push the latest snapshot into the fused ChargingDetector so its
     * inference layer can reason about fresh power-flow / gun / gear data.
     * The detector's L1 (BMS edge) and L2 (Power.isCharging) inputs come
     * from listener callbacks and the explicit poll above; this method
     * supplies L3 evidence.
     */
    void pushChargingEvidence(BydVehicleData built,
                                      ChargingObservationVersions observed,
                                      boolean connectionObserved,
                                      boolean typeObserved,
                                      boolean bmsObserved,
                                      boolean powerObserved) {
        if (built == null) return;
        // AGE-OUT A CARRIED-FORWARD ENGINE-POWER VALUE before the detector sees it.
        //
        // collectEngine's own clear only runs when collectEngine RUNS — and while ACC is off it is
        // skipped entirely unless `possiblyCharging` holds. This method, by contrast, is called on
        // every poll from both entry points, so it is the only place that can guarantee the
        // detector never receives a value older than the freshness window it claims to enforce.
        // Without this, the most common parked case (ACC off, nothing charging) carried the last
        // reading forward indefinitely and the detector re-stamped it fresh every 90 s — and
        // VehicleDataMonitor publishes abs(enginePowerKw) as charging power, so an hours-old
        // reading could surface as a live kW rate (invariants I2/I4).
        if (!Double.isNaN(built.enginePowerKw)
                && built.enginePowerAtMs > 0
                && (System.currentTimeMillis() - built.enginePowerAtMs) >= ENGINE_POWER_LIVE_TTL_MS) {
            synchronized (chargingEdgePublishLock) {
                BydVehicleData current = snapshot.get();
                // Clear only the exact stale sample this poll evaluated. A live engine callback may
                // have published a newer timestamp while the poll was being assembled.
                if (current != null
                        && current.enginePowerAtMs == built.enginePowerAtMs
                        && current.enginePowerAtMs > 0
                        && (System.currentTimeMillis() - current.enginePowerAtMs)
                                >= ENGINE_POWER_LIVE_TTL_MS) {
                    built = current.toBuilder().enginePowerKw(Double.NaN).build();
                    snapshot.set(built);
                } else if (current != null) {
                    built = current;
                }
            }
        }
        // DI5 snapshots carry the source-observed gear. Prefer it so a cold
        // GearMonitor default can never be mistaken for an observed Park.
        int gearNow;
        if (isDiLink5Vehicle()) {
            int monitoredGear = BydVehicleData.UNAVAILABLE;
            if (!isValidGearMode(built.gearMode)) {
                try {
                    monitoredGear = at.greenchili.surfmate.monitor.GearMonitor
                            .getInstance().getCurrentGearIfFresh();
                } catch (Exception ignored) {
                }
            }
            gearNow = selectDiLink5ChargingGear(
                    built.gearMode, monitoredGear);
        } else {
            try {
                at.greenchili.surfmate.monitor.GearMonitor gm =
                    at.greenchili.surfmate.monitor.GearMonitor.getInstance();
                gearNow = gm.getCurrentGear();
            } catch (Exception e) {
                gearNow = (built.gearMode != BydVehicleData.UNAVAILABLE)
                    ? built.gearMode
                    : at.greenchili.surfmate.monitor.GearMonitor.GEAR_P;
            }
        }
        at.greenchili.surfmate.monitor.ChargingDetector.getInstance()
            .updatePollObservation(
                built, gearNow, at.greenchili.surfmate.monitor.GearMonitor.GEAR_P,
                connectionObserved, typeObserved,
                bmsObserved, observed.observedBmsState,
                powerObserved, observed.powerIsCharging);

        // Feed the ring-buffer power estimator (FALLBACK power source for models
        // that report no direct/external charging power). It accumulates ONLY
        // while the fused detector says CHARGING and the car is in Park, and only
        // from a rising charge-energy counter — so regen (gear D/R) and V2L
        // discharge can never produce a phantom reading. See ChargingPowerEstimator.
        try {
            boolean fusedCharging =
                at.greenchili.surfmate.monitor.ChargingDetector.getInstance().isCharging();
            boolean inPark = (gearNow == at.greenchili.surfmate.monitor.GearMonitor.GEAR_P);
            // SOC-derived energy = SOC × nominal × SOH. The SOC gauge is the ONE
            // signal that reliably tracks charging on every drivetrain, and it's the
            // estimator's PREFERRED source now: on PHEV the hardware energy getters
            // lie (getBatteryRemainPowerEV=0, getBatteryPowerHEV constant,
            // getRemainingBatteryPower FREEZES for tens of minutes while charging),
            // and externalChargingPower reports the EVSE's rated capacity, not the
            // real draw — so SOC-rate is the only truthful charging power on those
            // trims. NaN when SOC or nominal isn't known yet, so the estimator falls
            // back to the remain/cap counters exactly as before.
            // PHEV ONLY. Pass raw SOC% + the SOC→energy scale (nominal × SOH); the
            // estimator FREEZES the scale at session start so socE moves only with
            // SOC, not with mid-charge SohEstimator revisions. On BEV we pass
            // socScaleKwh = NaN so the estimator's socE stays NaN. DC and unknown
            // connector states remain remain-first; confirmed AC cross-checks that
            // field against the session-capacity counter because the Atto 3 exposes
            // a cycling non-energy value through remainKwh.
            // Only PHEV — whose hardware energy counters freeze/lie during charge —
            // needs the SOC-derived source.
            double socPctForEst = built.socPercent;
            double socScaleKwh = Double.NaN;
            // Gated on (fusedCharging && inPark) as well as PHEV: sample() discards everything and
            // calls reset() unless BOTH hold, so on a parked/driving car this whole block — an
            // isPhev() probe, a cross-subsystem getSohEstimator(), getNominalCapacityKwh() and the
            // SOH read — was computed and thrown away on every poll. Both flags are already in hand
            // above, so the gate is free.
            if (fusedCharging && inPark && isPhev(built)) {
                try {
                    at.greenchili.surfmate.abrp.SohEstimator soh =
                        at.greenchili.surfmate.monitor.SocHistoryDatabase.getInstance().getSohEstimator();
                    at.greenchili.surfmate.abrp.SohEstimator.CapacitySohSnapshot capacitySoh =
                            soh != null ? soh.getCapacitySohSnapshot() : null;
                    double nominal = capacitySoh != null
                            ? capacitySoh.getNominalCapacityKwh() : 0;
                    if (nominal > 0) {
                        double dSoh = capacitySoh.hasDisplaySoh()
                                ? capacitySoh.getDisplaySoh() : 0;
                        double sohFrac = (dSoh > 0) ? dSoh / 100.0 : 1.0;
                        if (sohFrac <= 0) sohFrac = 1.0;
                        socScaleKwh = nominal * sohFrac;
                    }
                } catch (Throwable ignored) { /* leave NaN → estimator uses remain/cap */ }
            }
            long estimatorSampleAtMs = System.currentTimeMillis();
            at.greenchili.surfmate.monitor.ChargingPowerEstimator.getInstance().sample(
                estimatorSampleAtMs,
                built.chargingCapacityKwh,
                built.remainKwh,
                socPctForEst, socScaleKwh,
                fusedCharging, inPark, built.chargingGunState);
            // Calibrate the charged-energy counter's UNIT against remaining pack energy. Both are read
            // on this same tick, which is what makes the pair comparable; remainKwh is a separate
            // register the charging counter does not feed, which is what makes it independent.
            if (fusedCharging && inPark) {
                at.greenchili.surfmate.charging.CounterScaleCalibrator.observePaired(
                    at.greenchili.surfmate.byd.ChargeSourceClassifier.SRC_CAPACITY,
                    built.chargingCapacityKwh, built.remainKwh, estimatorSampleAtMs);
            }
        } catch (Exception e) {
            logger.info("ChargingPowerEstimator.sample failed: " + e.getMessage());
        }
    }

    /**
     * Resolve a raw PHEV remaining-energy reading to the true GROSS frame.
     *
     * <p>The BYD HAL reports PHEV remaining energy at HALF the gross-nameplate
     * scale on its PRIMARY getter ({@code getBatteryRemainPowerEV}). But that
     * getter goes stale when the ICE is running, and the priority cascade then
     * falls back to {@code getRemainingBatteryPower} / {@code getBatteryCapacity},
     * which are NOT necessarily in the same half frame — field-confirmed: on a
     * 21.5 kWh-gross Tang-class DM-i, the live card read a correct ~16.5 kWh at
     * 77% SOC most of the time (half primary ×2), but intermittently jumped to
     * ~22 kWh for the ICE-running window because a near-gross fallback getter was
     * being blindly doubled. That doubled remainKwh also poisoned the SOC capacity
     * heuristic (estimatedCapacity = remainKwh/SOC) and per-trip kWh, so BOTH the
     * displayed remaining AND trip consumption read exactly double until detection
     * re-anchored — hence the "sometimes, especially after a SOH reset" symptom.
     *
     * <p>So a BLANKET ×2 is wrong. Instead, when we have a trustworthy nominal
     * capacity anchor and a valid SOC, pick whichever frame — raw, or raw×2 —
     * implies a pack capacity CLOSEST to nominal. A genuine half reading (implied
     * cap ≈ nominal/2) doubles cleanly; an already-gross fallback (implied cap ≈
     * nominal) is left alone. When a reading can't be placed in either frame
     * within tolerance, return NaN so the caller skips it and keeps the last
     * known-good value rather than writing a wrong one.
     *
     * <p>When no nominal anchor is available yet, only a getter with a known half-frame contract may
     * use the historical ×2. Ambiguous fallback getters are kept raw; otherwise an already-gross
     * series is doubled and its derivative publishes exactly twice the real charging power.
     *
     * @param rawKwh the raw HAL reading (already in kWh, e.g. rawVal/10 for the
     *               0.1-kWh-unit getters)
     * @param socPercent current display SOC, or NaN if unknown this cycle
     * @param assumeHalfWithoutNominal true only for a getter known to use the half frame
     * @return the gross-frame kWh, or NaN if the reading is frame-ambiguous and
     *         should be skipped
     */
    double phevGrossRemainKwh(double rawKwh, double socPercent,
                                      boolean assumeHalfWithoutNominal) {
        double nominal = 0;
        try {
            at.greenchili.surfmate.abrp.SohEstimator sohEst =
                at.greenchili.surfmate.monitor.SocHistoryDatabase.getInstance().getSohEstimator();
            if (sohEst != null) nominal = sohEst.getNominalCapacityKwh();
        } catch (Throwable ignored) { /* nominal stays 0 */ }
        return resolvePhevGrossRemainKwh(
                rawKwh, socPercent, nominal, assumeHalfWithoutNominal);
    }

    static double resolvePhevGrossRemainKwh(double rawKwh, double socPercent, double nominal,
                                            boolean assumeHalfWithoutNominal) {
        if (Double.isNaN(rawKwh) || rawKwh <= 0) return rawKwh;
        // No anchor (or no SOC) means the frame cannot be inferred from the value. Preserve ambiguous
        // fallbacks as reported; apply ×2 only where the getter contract supplies that missing fact.
        if (nominal <= 0 || Double.isNaN(socPercent) || socPercent <= 5) {
            return assumeHalfWithoutNominal
                    ? rawKwh * PHEV_ENERGY_HALF_SCALE_CORRECTION : rawKwh;
        }

        // The discriminator is the IMPLIED CAPACITY = remainKwh / SOC, NOT the
        // remaining kWh itself. A reading in the true gross frame implies a pack
        // capacity equal to nominal × SOH; in the half frame it implies half that.
        // The two candidate frames (raw, raw×2) are therefore exactly 2× apart in
        // implied capacity, while a real pack's implied capacity sits in a bounded
        // band below nominal — so at most ONE frame can land in the band, making
        // the choice unambiguous given a trustworthy nominal + SOC.
        //
        // Worked example (the user's challenge): raw = 8.5 kWh.
        //  - at 40% SOC, 8.5 is the TRUE gross value: impliedRaw = 8.5/0.40 = 21.25
        //    (≈ nominal, in band) while impliedDoubled = 42.5 (≫ nominal, rejected)
        //    → return 8.5, NOT doubled. Correct.
        //  - at 77% SOC, 8.5 is the HALF value: impliedRaw = 11.0 (too low, below
        //    band) while impliedDoubled = 17/0.77 = 22.1 (≈ nominal, in band)
        //    → return 17. Correct. SOC breaks the tie; doubling a genuine gross
        //    reading always implies ~2× the pack, which never qualifies.
        double socFraction = socPercent / 100.0;
        double impliedRaw = rawKwh / socFraction;                               // capacity if raw is gross
        double impliedDoubled = (rawKwh * PHEV_ENERGY_HALF_SCALE_CORRECTION) / socFraction; // capacity if raw is half
        double errRaw = Math.abs(impliedRaw - nominal);        // how well "raw is gross" fits the pack
        double errDoubled = Math.abs(impliedDoubled - nominal);// how well "raw is half" fits the pack

        // Pick the frame whose implied capacity fits the known pack, but ONLY when
        // the fit is BOTH (a) within a plausible-capacity tolerance of nominal, and
        // (b) DECISIVELY better than the other frame. The two frames are exactly 2×
        // apart, so for a genuine reading one fits tightly while the other implies
        // ~2× (or ~0.5×) the pack — a clear winner. When the two errors are
        // comparable, the reading is frame-ambiguous (a stale / decoupled getter
        // value that fits neither clean frame), so we SKIP it (return NaN) and the
        // caller keeps the last known-good remainKwh — never writing a doubled value.
        //
        // Tolerance 0.45·nominal on the absolute fit accommodates a degraded pack
        // (implied cap = nominal × SOH, SOH down to ~0.6) plus SOC-curve slop,
        // without being so wide both frames qualify. "Decisive" = the loser's error
        // is at least 2× the winner's — guarantees we only correct/keep when the
        // frame is unambiguous.
        double fitTol = 0.45 * nominal;
        boolean halfWins = errDoubled < errRaw;
        double winErr = halfWins ? errDoubled : errRaw;
        double loseErr = halfWins ? errRaw : errDoubled;
        boolean decisive = winErr <= fitTol && loseErr >= 2.0 * winErr;

        if (!decisive) {
            // Ambiguous — e.g. raw ≈ 11 at 77% on a 21.5 pack implies 14.3 (raw)
            // vs 28.6 (doubled): both ~7 off nominal, neither clean → skip.
            return Double.NaN;
        }
        double chosen = halfWins ? rawKwh * PHEV_ENERGY_HALF_SCALE_CORRECTION : rawKwh;

        // Hard physical ceiling: a pack cannot hold more than its nameplate (plus a
        // little top-balancing / measurement slop). A STALE getter that froze at a
        // full-charge value while SOC has since dropped implies a capacity far above
        // nominal (field bug: 22.4 kWh frozen at 77% SOC → implies 29 kWh on a 21.5
        // pack, ratio 1.35). The fit tolerance above can let such a value through as
        // "already gross", so enforce the ceiling explicitly: if the CHOSEN frame
        // still implies > ~1.12× nominal, reject it (return NaN) so the caller keeps
        // last-good and the SOC-synthesized remaining (which tracks live) takes over.
        double chosenImpliedCap = chosen / socFraction;
        if (chosenImpliedCap > 1.12 * nominal) {
            return Double.NaN;
        }
        return chosen;
    }

    /** Höchster glaubhafter Restinhalt: 120 kWh wie bisher, nur bei einem eingetragenen größeren Akku 150 (0.1.43.56). */
    static double maxRestKwh(double nominalKwh) {
        return nominalKwh > 120.0 ? 150.0 : 120.0;
    }

    static boolean isPlausibleBevRemainKwh(double remainKwh, double socPercent,
                                            double nominalKwh) {
        if (!Double.isFinite(remainKwh) || remainKwh <= 1.0 || remainKwh >= maxRestKwh(nominalKwh)) {
            return false;
        }
        if (!Double.isFinite(socPercent) || socPercent <= 5.0) return true;
        double impliedCapacity = remainKwh / (socPercent / 100.0);
        if (nominalKwh > 0) {
            double ratio = impliedCapacity / nominalKwh;
            return ratio >= 0.5 && ratio <= 1.12;
        }
        return impliedCapacity >= 10.0 && impliedCapacity <= 130.0;
    }
}
