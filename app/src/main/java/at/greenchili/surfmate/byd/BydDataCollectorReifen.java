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
 * Teil von {@link BydDataCollector}: Reifen, Türen, Sensoren, Energie, Radar.
 *
 * <p>Q-5 (0.1.43.41): Die frühere Riesendatei ist nur aufgeteilt, nicht umgebaut. Die Kette
 * {@code BydDataCollectorBasis} → Teilklassen → {@code BydDataCollector} ist ein einziges Objekt;
 * Zustand liegt in der Basis, statische Felder und Typen im Kern. Keine Logik hier ändern,
 * ohne die Codekarte (Abschnitt byd/) zu lesen.
 */
public abstract class BydDataCollectorReifen extends BydDataCollectorKabine {

    BydDataCollectorReifen() {}


    void collectTyre(BydVehicleData.Builder b) {
        if (tyreDevice == null) {
            if (isDiLink5Vehicle()) {
                resetDiLink5TyreFreshness();
                clearDiLink5TyreSnapshot(b);
            }
            return;
        }
        try {
            boolean dilink5 = isDiLink5Vehicle();
            if (dilink5) refreshDiLink5PressureUnit();
            long nowElapsed = dilink5 ? SystemClock.elapsedRealtime() : 0L;
            boolean adapterReady = !dilink5
                    || BydDeviceHelper.isDiLink5AdapterReady(
                            context, tyreDevice, "getCarBodyManager");
            // DI5 ByType values follow the cluster pressure unit; legacy
            // values are raw kPa. Areas: 1=FL, 2=FR, 3=RL, 4=RR.
            int[] pressures = dilink5
                    ? fourWheelValues(b.tyrePressure)
                    : new int[4];
            int[] pressureStates = dilink5
                    ? fourWheelValues(b.tyrePressureState)
                    : new int[4];
            int[] airLeakStates = dilink5
                    ? fourWheelValues(b.tyreAirLeakState)
                    : new int[4];
            int[] signalStates = dilink5
                    ? fourWheelValues(b.tyreSignalState)
                    : new int[4];
            for (int i = 0; i < 4; i++) {
                if (dilink5) {
                    int pressure = adapterReady
                            ? readDiLink5TyrePressureKpa(i + 1)
                            : BydVehicleData.UNAVAILABLE;
                    if (pressure != BydVehicleData.UNAVAILABLE) {
                        diLink5TyrePressureAt.set(i, nowElapsed);
                    }
                    pressures[i] = retainFreshDiLink5TyreValue(
                            pressures[i], pressure, nowElapsed,
                            diLink5TyrePressureAt.get(i));
                } else {
                    Object p = BydDeviceHelper.callGetter(
                            tyreDevice, "getTyrePressureValue", i + 1);
                    pressures[i] =
                            (p instanceof Number) ? ((Number) p).intValue() : -1;
                }
                Object s = !dilink5 || adapterReady
                        ? BydDeviceHelper.callGetter(
                                tyreDevice, "getTyrePressureState", i + 1)
                        : null;
                int pressureState =
                        (s instanceof Number) ? ((Number) s).intValue()
                                : BydVehicleData.UNAVAILABLE;
                if (dilink5) {
                    pressureState = normalizeDiLink5TyreStatus(pressureState);
                }
                if (dilink5 && pressureState != BydVehicleData.UNAVAILABLE) {
                    diLink5TyrePressureStateAt.set(i, nowElapsed);
                }
                pressureStates[i] = dilink5
                        ? retainFreshDiLink5TyreValue(
                                pressureStates[i], pressureState, nowElapsed,
                                diLink5TyrePressureStateAt.get(i))
                        : pressureState;
                Object leak = !dilink5 || adapterReady
                        ? BydDeviceHelper.callGetter(
                                tyreDevice, "getTyreAirLeakState", i + 1)
                        : null;
                int airLeakState =
                        (leak instanceof Number) ? ((Number) leak).intValue()
                                : BydVehicleData.UNAVAILABLE;
                if (dilink5) {
                    airLeakState = normalizeDiLink5TyreLeakState(airLeakState);
                }
                if (dilink5 && airLeakState != BydVehicleData.UNAVAILABLE) {
                    diLink5TyreAirLeakStateAt.set(i, nowElapsed);
                }
                airLeakStates[i] = dilink5
                        ? retainFreshDiLink5TyreValue(
                                airLeakStates[i], airLeakState, nowElapsed,
                                diLink5TyreAirLeakStateAt.get(i))
                        : airLeakState;
                Object sig = !dilink5 || adapterReady
                        ? BydDeviceHelper.callGetter(
                                tyreDevice, "getTyreSignalState", i + 1)
                        : null;
                int signalState =
                        (sig instanceof Number) ? ((Number) sig).intValue()
                                : BydVehicleData.UNAVAILABLE;
                if (dilink5) {
                    signalState = normalizeDiLink5TyreStatus(signalState);
                }
                if (dilink5 && signalState != BydVehicleData.UNAVAILABLE) {
                    diLink5TyreSignalStateAt.set(i, nowElapsed);
                }
                signalStates[i] = dilink5
                        ? retainFreshDiLink5TyreValue(
                                signalStates[i], signalState, nowElapsed,
                                diLink5TyreSignalStateAt.get(i))
                        : signalState;

                // Poll per-wheel temperature via the matching SDK getter.
                // The async onTyreBatteryValueChanged callback is dormant on
                // some firmwares (PHEV models on this fleet, confirmed by
                // log capture), but a small subset of those firmwares still
                // answer getTyreBatteryValue(area) with the same temperature
                // value the cluster reads. callGetter is null-safe so this
                // is a no-op on firmwares that don't expose the getter.
                if (!dilink5) pollPerWheelTyreTemp(i);
            }
            b.tyrePressure(pressures);
            b.tyrePressureState(pressureStates);
            b.tyreAirLeakState(airLeakStates);
            b.tyreSignalState(signalStates);
            b.tyreTemperature(snapshotTyreTemperatures());

            Object sys = !dilink5 || adapterReady
                    ? BydDeviceHelper.callGetter(tyreDevice, "getTyreSystemState")
                    : null;
            int systemState = sys instanceof Number
                    ? ((Number) sys).intValue() : BydVehicleData.UNAVAILABLE;
            if (dilink5) {
                systemState = normalizeDiLink5TyreStatus(systemState);
                if (systemState != BydVehicleData.UNAVAILABLE) {
                    diLink5TyreSystemStateAt.set(nowElapsed);
                }
                systemState = retainFreshDiLink5TyreValue(
                        b.tyreSystemState, systemState, nowElapsed,
                        diLink5TyreSystemStateAt.get());
                b.tyreSystemState(systemState);
            } else if (sys instanceof Number) {
                b.tyreSystemState(systemState);
            }
            Object temp = !dilink5 || adapterReady
                    ? BydDeviceHelper.callGetter(
                            tyreDevice, "getTyreTemperatureState")
                    : null;
            int temperatureState = temp instanceof Number
                    ? ((Number) temp).intValue() : BydVehicleData.UNAVAILABLE;
            if (dilink5) {
                temperatureState = normalizeDiLink5TyreStatus(temperatureState);
                if (temperatureState != BydVehicleData.UNAVAILABLE) {
                    diLink5TyreTemperatureStateAt.set(nowElapsed);
                }
                temperatureState = retainFreshDiLink5TyreValue(
                        b.tyreTemperatureState, temperatureState, nowElapsed,
                        diLink5TyreTemperatureStateAt.get());
                b.tyreTemperatureState(temperatureState);
            } else if (temp instanceof Number) {
                b.tyreTemperatureState(temperatureState);
            }

            // DI5 per-wheel temperature is event-backed through
            // onTyreTemperatureValueChanged (0-based wheel index). Older SDKs
            // additionally use the battery callback/getter and instrument IDs.

            logTyreAlertsIfChanged(pressures, pressureStates, airLeakStates, signalStates,
                    dilink5 || sys instanceof Number ? systemState : Integer.MIN_VALUE,
                    dilink5 || temp instanceof Number
                            ? temperatureState : Integer.MIN_VALUE);
        } catch (Exception e) {
            logger.debug("collectTyre error: " + e.getMessage());
        }
    }

    private void logTyreAlertsIfChanged(int[] pressuresKpa, int[] pressureStates,
                                        int[] airLeakStates, int[] signalStates,
                                        int sysState, int tempState) {
        // Notification emit — delegated to a per-corner LATCHED state machine
        // (see evaluateTyreAlarms). Unlike the old 0->non-zero enum edge, this:
        //   - fires for a tyre already low at daemon start (no baseline miss),
        //   - falls back to kPa thresholds when the firmware alarm enum is
        //     stuck at 0 (the common BYD-HAL failure mode our own UI already
        //     works around), and
        //   - never emits a duplicate: one push per severity step, re-armed
        //     only after the corner reads normal again.
        // Runs BEFORE the change-detection early-return below, which only
        // throttles the diagnostic log — the state machine must observe every
        // poll so its normal-streak re-arm counter advances and a tyre that
        // stays low across the very first poll still notifies once.
        evaluateTyreAlarms(pressuresKpa, pressureStates, airLeakStates);

        // Pressures fluctuate constantly (heat, drive cycle). Only treat as
        // "changed" if any wheel moves more than 5 kPa; otherwise the log
        // would fire every poll on a moving car.
        boolean pressureChanged = lastTyrePressuresKpa == null;
        if (!pressureChanged) {
            for (int i = 0; i < pressuresKpa.length; i++) {
                if (Math.abs(pressuresKpa[i] - lastTyrePressuresKpa[i]) > 5) {
                    pressureChanged = true;
                    break;
                }
            }
        }
        boolean alertChanged =
                !java.util.Arrays.equals(pressureStates, lastTyrePressureStates)
                || !java.util.Arrays.equals(airLeakStates, lastTyreAirLeakStates)
                || !java.util.Arrays.equals(signalStates, lastTyreSignalStates)
                || sysState != lastTyreSystemState
                || tempState != lastTyreTemperatureState;
        if (!pressureChanged && !alertChanged) return;

        lastTyrePressuresKpa = pressuresKpa.clone();
        lastTyrePressureStates = pressureStates.clone();
        lastTyreAirLeakStates = airLeakStates.clone();
        lastTyreSignalStates = signalStates.clone();
        lastTyreSystemState = sysState;
        lastTyreTemperatureState = tempState;
        // Per-wheel readout: kPa, alarm-state enum (0=NORMAL/1=OVER/2=UNDER),
        // leak-state enum (0=Normal/1=Slow/2=Fast), signal-state enum (0=OK/1=Err)
        StringBuilder sb = new StringBuilder("Tyre:");
        String[] labels = {" FL", " FR", " RL", " RR"};
        for (int i = 0; i < 4; i++) {
            sb.append(labels[i]).append("=").append(pressuresKpa[i]).append("kPa");
            sb.append("/alarm=").append(pressureStates[i]);
            sb.append("/leak=").append(airLeakStates[i]);
            sb.append("/sig=").append(signalStates[i]);
        }
        sb.append(" sys=").append(sysState == Integer.MIN_VALUE ? "n/a" : sysState);
        sb.append(" temp=").append(tempState == Integer.MIN_VALUE ? "n/a" : tempState);
        logger.info(sb.toString());
    }

    private static String tyreWheelLabel(int wheel) {
        switch (wheel) {
            case 0: return Messages.get("notifications.area_front_left");
            case 1: return Messages.get("notifications.area_front_right");
            case 2: return Messages.get("notifications.area_rear_left");
            case 3: return Messages.get("notifications.area_rear_right");
            default: return Messages.get("notifications.area_door_n", wheel + 1);
        }
    }

    /**
     * Format a tyre pressure reading in the user's display unit for
     * notification text (push, Telegram, persisted history — they all share
     * the composed string). The measured/compared unit remains kPa
     * throughout; this converts at the last render step only, mirroring what
     * the web UI does via {@code BYD.units.pressure}.
     *
     * <p>Decimals per unit match the web UI: kPa integer (the TPMS step is
     * ~3 kPa), PSI one decimal ({@code VehicleControlApiHandler} rounds the
     * API's psi field the same way), bar two decimals. The unit label comes
     * from the message catalog so locales that localise it (ru: "кПа") stay
     * correct.
     */
    private static String formatTyrePressure(int kPa) {
        String unit;
        try {
            unit = at.greenchili.surfmate.config.UnifiedConfigManager.getTyrePressureUnit();
        } catch (Throwable t) {
            unit = "psi"; // config unreadable — fall back to the shipped default
        }
        switch (unit) {
            case "kpa":
                return kPa + " " + Messages.get("units.kpa");
            case "bar":
                return String.format(java.util.Locale.US, "%.2f", kPa / 100.0)
                        + " " + Messages.get("units.bar");
            case "psi":
            default:
                return String.format(java.util.Locale.US, "%.1f", kPa * 0.1450377)
                        + " " + Messages.get("units.psi");
        }
    }

    /**
     * Per-corner latched tyre-alarm evaluator. Called on every tyre read (poll
     * or async listener), it fires a push at most ONCE per severity step and
     * re-arms only after the corner returns to normal — so a persisting alarm
     * never spams, but a fresh or escalating one always notifies.
     *
     * <p><b>Pressure severity</b> is the max of the firmware enum and the kPa
     * fallback:
     * <ul>
     *   <li>2 (CRITICAL): kPa &le; the configured {@code criticalLow} (deflated)</li>
     *   <li>1 (WARN): firmware pressureState != 0, OR kPa outside the
     *       configured [low, high] band for THIS corner's axle</li>
     *   <li>0: normal</li>
     * </ul>
     * Limits come from {@code UnifiedConfigManager.getTyreThresholds()} (front
     * and rear are independent); the shipped defaults reproduce the previous
     * hardcoded 234 / 310 / 152 kPa behaviour.
     * <b>Leak severity</b> comes straight from the firmware air-leak enum
     * (1=slow/WARN, 2=fast/CRITICAL) — there is no kPa proxy for a leak.
     *
     * <p>A value of -1 (getter returned null / signal dropout) is treated as
     * "no data": it neither fires an alarm nor counts toward the normal-streak
     * re-arm, so a transient dropout can't emit a bogus "-1 kPa" push and can't
     * silently re-arm a latch mid-alarm.
     */
    private void evaluateTyreAlarms(int[] pressuresKpa, int[] pressureStates, int[] airLeakStates) {
        if (pressuresKpa == null || pressureStates == null || airLeakStates == null) return;
        // Resolve the user's limits ONCE per pass — all four corners must be
        // judged against the same snapshot, and re-reading per corner would
        // also multiply the config read by 4. getTyreThresholds() is clamped
        // and invariant-checked, so the comparisons below need no validation.
        int lowFront = TYRE_LOW_DEFAULT_KPA;
        int highFront = TYRE_HIGH_DEFAULT_KPA;
        int lowRear = TYRE_LOW_DEFAULT_KPA;
        int highRear = TYRE_HIGH_DEFAULT_KPA;
        int criticalLow = TYRE_CRITICAL_LOW_DEFAULT_KPA;
        try {
            org.json.JSONObject th =
                    at.greenchili.surfmate.config.UnifiedConfigManager.getTyreThresholds();
            lowFront = th.optInt("frontLow", lowFront);
            highFront = th.optInt("frontHigh", highFront);
            lowRear = th.optInt("rearLow", lowRear);
            highRear = th.optInt("rearHigh", highRear);
            criticalLow = th.optInt("criticalLow", criticalLow);
        } catch (Throwable t) {
            // Config unreadable — fall back to the shipped defaults rather than
            // skipping evaluation. A missed tyre alarm is a safety issue.
            logger.debug("Tyre threshold read failed, using defaults: " + t.getMessage());
        }

        synchronized (tyreAlarmLock) {
            for (int i = 0; i < 4; i++) {
                int kPa = i < pressuresKpa.length ? pressuresKpa[i] : -1;
                int pState = i < pressureStates.length ? pressureStates[i] : -1;
                int leak = i < airLeakStates.length ? airLeakStates[i] : -1;

                // [FL, FR, RL, RR] — indices 0/1 are the front axle.
                boolean isFront = i < 2;
                evaluatePressureCorner(i, kPa, pState,
                        isFront ? lowFront : lowRear,
                        isFront ? highFront : highRear,
                        criticalLow);
                evaluateLeakCorner(i, kPa, leak);
            }
        }
    }

    /**
     * Pressure alarm for one corner. Caller holds tyreAlarmLock.
     *
     * @param lowWarnKpa  under-pressure WARN floor for THIS corner's axle
     * @param highWarnKpa over-pressure WARN ceiling for THIS corner's axle
     * @param lowAlertKpa deflated/CRITICAL threshold (axle-independent)
     */
    private void evaluatePressureCorner(int i, int kPa, int pState,
                                        int lowWarnKpa, int highWarnKpa, int lowAlertKpa) {
        // kPa is valid only when the getter answered with a real reading.
        // BydVehicleData.UNAVAILABLE (Integer.MIN_VALUE) and the -1 dropout
        // sentinel both mean "no pressure data". <=0 is never a real tyre.
        boolean kPaValid = kPa > 0 && kPa != BydVehicleData.UNAVAILABLE;
        boolean enumOver = BydVehicleData.isTyreOverpressureState(pState);
        boolean enumUnder = BydVehicleData.isTyreUnderpressureState(pState);
        boolean stateValid =
                pState == BydVehicleData.TYRE_PRESSURE_STATE_NORMAL
                        || enumOver || enumUnder;
        boolean enumAlarm = enumOver || enumUnder;
        if (enumAlarm) tyrePressureEnumEverWorked[i] = true;
        // Track kPa channel liveness: reset on any valid reading, count up while
        // it's invalid. A single valid read clears the "dead" state, so one
        // spurious startup blip can't poison re-arm forever.
        if (kPaValid) tyrePressureKpaInvalidStreak[i] = 0;
        else if (tyrePressureKpaInvalidStreak[i] < Integer.MAX_VALUE) tyrePressureKpaInvalidStreak[i]++;

        // No usable signal at all this poll — don't advance either streak so a
        // dropout neither fires nor re-arms; hold the latch as-is.
        if (!kPaValid && !stateValid) return;

        // Severity = max(firmware enum, kPa fallback). The kPa net is what
        // catches firmwares whose pressureState stays stuck at 0. Direction
        // (under/over) is taken from kPa when we have a real reading — the kPa
        // is ground truth; the enum's 1=OVER/2=UNDER is only a fallback for the
        // direction word when kPa is absent, and it can disagree with reality
        // on a misreporting firmware, so kPa wins when present.
        int level = 0;
        boolean under = false, over = false;
        if (enumAlarm) {
            level = 1;
            over = enumOver;
            under = enumUnder;
        }
        if (kPaValid) {
            if (kPa <= lowAlertKpa) { level = 2; under = true; over = false; }
            else if (kPa < lowWarnKpa) { level = Math.max(level, 1); under = true; over = false; }
            else if (kPa > highWarnKpa) { level = Math.max(level, 1); over = true; under = false; }
            // else: kPa is in the normal band. It does NOT clear an enum alarm
            // (level stays 1 from enumAlarm above) — the firmware enum is
            // authoritative for "there is a problem"; we just can't name a kPa
            // direction, so leave the enum's under/over.
        }

        if (level == 0) {
            // Normal reading — but re-arm ONLY on positive proof of normal, not
            // mere absence of an alarm. Channel priority mirrors firing: kPa is
            // ground truth, the enum is only trusted where kPa isn't answering.
            //   - kPa valid & in-band  -> confirmed normal.
            //   - kPa dead (invalid for >= TYRE_KPA_DEAD_STREAK reads) but a
            //     proven-live enum reads 0 -> confirmed normal (enum is all we
            //     have; refusing forever would suppress every future alarm on a
            //     firmware whose kPa channel died = missed safety alarm).
            //   - kPa merely dropped out briefly (invalid but under the dead
            //     threshold) -> NOT confirmed, even if a proven enum reads 0:
            //     without a real kPa we can't tell the tyre recovered, and an
            //     intermittent enum lying with 0 during the dropout would
            //     otherwise re-arm and re-fire the same persisting low tyre
            //     (duplicate). Hold the latch instead.
            //   - stuck-at-0 enum never proven + kPa invalid -> NOT confirmed.
            boolean kPaDead = tyrePressureKpaInvalidStreak[i] >= TYRE_KPA_DEAD_STREAK;
            boolean normalConfirmed = kPaValid
                    || (stateValid && tyrePressureEnumEverWorked[i] && kPaDead);
            if (!normalConfirmed) return; // hold latch + streaks; no re-arm, no reset

            tyrePressureWarnStreak[i] = 0;
            tyrePressureCritStreak[i] = 0;
            if (tyrePressureLatchedLevel[i] != 0) {
                if (++tyrePressureNormalStreak[i] >= TYRE_ALARM_REARM_STREAK) {
                    tyrePressureLatchedLevel[i] = 0;
                    tyrePressureNormalStreak[i] = 0;
                    logger.info("Tyre pressure re-armed (normal): " + tyreWheelLabel(i)
                            + (kPaValid ? " " + kPa + " kPa" : ""));
                }
            }
            return;
        }

        // Abnormal reading. Advance monotone per-severity streaks: any abnormal
        // read (level>=1) advances warnStreak; only a deflated read (level==2)
        // advances critStreak. A read that drops from CRITICAL back to WARN
        // resets critStreak (the deflation didn't persist) while warnStreak
        // keeps climbing — so boundary flapping still holds WARN and a lone
        // deflation spike can't fire CRITICAL. A firmware-enum alarm is already
        // debounced by the TPMS firmware, so it fires on the first read;
        // the noisier kPa-only fallback waits for a confirming read.
        tyrePressureNormalStreak[i] = 0;
        tyrePressureWarnStreak[i]++;
        if (level >= 2) tyrePressureCritStreak[i]++; else tyrePressureCritStreak[i] = 0;

        // WARN may fire on the first read when the firmware enum confirms it
        // (already firmware-debounced); a kPa-only WARN waits for a confirming
        // read. CRITICAL is ALWAYS kPa-derived (level 2 comes only from
        // kPa<=deflated threshold, never from the enum), so it ALWAYS waits for
        // a confirming read — a single transient deflation sample never fires
        // CRITICAL, even when an enum WARN alarm is simultaneously active.
        int warnRequired = enumAlarm ? 1 : TYRE_ALARM_FIRE_STREAK;
        int critRequired = TYRE_ALARM_FIRE_STREAK;

        // The severity we're allowed to fire is the HIGHEST whose own streak has
        // met its required count. Check CRITICAL first, then WARN.
        int fireLevel = 0;
        if (level >= 2 && tyrePressureCritStreak[i] >= critRequired) fireLevel = 2;
        else if (tyrePressureWarnStreak[i] >= warnRequired) fireLevel = 1;

        // Notify only on strict escalation above the latched level. A
        // same-or-lower fireLevel while already latched is the persisting alarm
        // — stay silent.
        if (fireLevel > tyrePressureLatchedLevel[i]) {
            tyrePressureLatchedLevel[i] = fireLevel;
            String kPaText = kPaValid ? formatTyrePressure(kPa)
                    : Messages.get("notifications.tyre_no_reading");
            String title = fireLevel >= 2
                    ? Messages.get("notifications.tyre_critically_low")
                    : Messages.get(over
                            ? "notifications.tyre_overpressure"
                            : "notifications.tyre_underpressure");
            at.greenchili.surfmate.notifications.NotificationEvent.Severity sev = fireLevel >= 2
                    ? at.greenchili.surfmate.notifications.NotificationEvent.Severity.CRITICAL
                    : at.greenchili.surfmate.notifications.NotificationEvent.Severity.WARN;
            try {
                org.json.JSONObject data = new org.json.JSONObject();
                data.put("wheel", i);
                if (kPaValid) data.put("kPa", kPa);
                if (stateValid) data.put("state", pState);
                data.put("level", fireLevel);
                at.greenchili.surfmate.notifications.NotificationBus.get().publish(
                        new at.greenchili.surfmate.notifications.NotificationEvent(
                                "vehicle.health.tyre.pressure",
                                sev,
                                title,
                                Messages.get("notifications.tyre_wheel_reading",
                                        tyreWheelLabel(i), kPaText),
                                "tyre-pressure-" + i,
                                null,
                                data));
            } catch (Throwable t) {
                // Roll the latch back so a publish failure doesn't permanently
                // suppress this corner — next abnormal read retries.
                tyrePressureLatchedLevel[i] = 0;
                logger.debug("tyre.pressure notify failed: " + t.getMessage());
            }
        }
    }

    /** Leak alarm for one corner. Caller holds tyreAlarmLock. */
    private void evaluateLeakCorner(int i, int kPa, int leak) {
        if (leak < 0) return; // getter returned null / dropout — hold latch, no re-arm

        if (leak == 0) {
            if (tyreLeakLatchedSeverity[i] != 0) {
                if (++tyreLeakNormalStreak[i] >= TYRE_ALARM_REARM_STREAK) {
                    tyreLeakLatchedSeverity[i] = 0;
                    tyreLeakNormalStreak[i] = 0;
                    logger.info("Tyre leak re-armed (normal): " + tyreWheelLabel(i));
                }
            }
            return;
        }

        // leak >= 1. Fire once on first detection and once more on escalation
        // (slow=1 -> fast=2); a same-or-lower severity while latched is silent.
        tyreLeakNormalStreak[i] = 0;
        if (leak > tyreLeakLatchedSeverity[i]) {
            tyreLeakLatchedSeverity[i] = leak;
            boolean kPaValid = kPa > 0 && kPa != BydVehicleData.UNAVAILABLE;
            at.greenchili.surfmate.notifications.NotificationEvent.Severity sev = leak == 2
                    ? at.greenchili.surfmate.notifications.NotificationEvent.Severity.CRITICAL
                    : at.greenchili.surfmate.notifications.NotificationEvent.Severity.WARN;
            try {
                org.json.JSONObject data = new org.json.JSONObject();
                data.put("wheel", i);
                data.put("leakState", leak);
                if (kPaValid) data.put("kPa", kPa);
                at.greenchili.surfmate.notifications.NotificationBus.get().publish(
                        new at.greenchili.surfmate.notifications.NotificationEvent(
                                "vehicle.health.tyre.leak",
                                sev,
                                Messages.get(leak == 2
                                        ? "notifications.tyre_fast_leak"
                                        : "notifications.tyre_slow_leak"),
                                kPaValid
                                        ? Messages.get("notifications.tyre_wheel_pressure",
                                                tyreWheelLabel(i), formatTyrePressure(kPa))
                                        : tyreWheelLabel(i),
                                "tyre-leak-" + i,
                                null,
                                data));
            } catch (Throwable t) {
                tyreLeakLatchedSeverity[i] = 0;
                logger.debug("tyre.leak notify failed: " + t.getMessage());
            }
        }
    }

    /**
     * Try to read per-wheel temperature via a getter call. On firmwares where
     * the {@code onTyreBatteryValueChanged} async callback never fires, a
     * polled getter is the only remaining channel.
     *
     * <p>The first invocation looks up each candidate method by name; the
     * first one that exists is cached and used from then on. We do NOT
     * require a value in range to "resolve" the getter — a sensor that's
     * temporarily out of signal can still come online later.
     */
    private void pollPerWheelTyreTemp(int idx) {
        java.lang.reflect.Method method = resolvedTyreTempMethod;
        if (method == NO_TYRE_TEMP_GETTER) return;
        if (method == null) {
            method = resolveTyreTempMethod();
            resolvedTyreTempMethod = method;
            if (method == NO_TYRE_TEMP_GETTER) return;
        }
        if (resolvedTyreTempCandidateIdx >= TYRE_TEMP_CANDIDATES.length) return;

        TyreTempCandidate cand = TYRE_TEMP_CANDIDATES[resolvedTyreTempCandidateIdx];
        Object device = (cand.deviceKind == DEV_INSTRUMENT) ? instrumentDevice : tyreDevice;
        if (device == null) {
            // The candidate's device was nulled out after resolution (init
            // failure, device unavailable). Advance so the next poll picks
            // a candidate whose device is still alive.
            resolvedTyreTempCandidateIdx++;
            resolvedTyreTempMethod = null;
            return;
        }
        int wheel = cand.slotForCacheIdx[idx];

        Object raw;
        try {
            raw = method.invoke(device, wheel);
        } catch (Throwable t) {
            if (!loggedTyrePollThrew) {
                loggedTyrePollThrew = true;
                Throwable cause = t.getCause() != null ? t.getCause() : t;
                logger.info("Tyre temp poll: " + method.getName() + "(" + wheel
                        + ") threw " + cause.getClass().getSimpleName()
                        + ": " + cause.getMessage());
            }
            return; // transient failure; method stays resolved for next cycle
        }
        if (raw == null) {
            if (!loggedTyrePollNullReturn) {
                loggedTyrePollNullReturn = true;
                logger.info("Tyre temp poll: " + method.getName() + "(" + wheel
                        + ") returned null — getter exists but firmware has no value");
            }
            return;
        }
        if (!(raw instanceof Number)) {
            if (!loggedTyrePollNonNumber) {
                loggedTyrePollNonNumber = true;
                logger.info("Tyre temp poll: " + method.getName() + "(" + wheel
                        + ") returned " + raw.getClass().getSimpleName() + " = " + raw);
            }
            return;
        }
        double v = ((Number) raw).doubleValue();
        if (!(v >= -40.0 && v <= 125.0)) {
            tyreTempOutOfRangeCount++;
            if (tyreTempOutOfRangeCount == 1) {
                // Log on first occurrence
                logger.info("Tyre temp poll: " + method.getName() + "(" + wheel
                        + ") returned " + v + " — outside temperature range, "
                        + "this firmware reports battery voltage via this getter. "
                        + "Will try next candidate after " + TYRE_TEMP_OUT_OF_RANGE_THRESHOLD + " bad reads.");
            }
            if (tyreTempOutOfRangeCount >= TYRE_TEMP_OUT_OF_RANGE_THRESHOLD) {
                // This method consistently returns garbage — advance to next candidate
                tyreTempOutOfRangeCount = 0;
                resolvedTyreTempCandidateIdx++;
                resolvedTyreTempMethod = null; // force re-resolution from next candidate
                logger.info("Tyre temp poll: " + method.getName()
                        + " returned out-of-range " + TYRE_TEMP_OUT_OF_RANGE_THRESHOLD
                        + " times — advancing to next candidate (idx="
                        + resolvedTyreTempCandidateIdx + ")");
            }
            return;
        }
        // Valid reading — reset the out-of-range counter
        tyreTempOutOfRangeCount = 0;

        int tempC = (int) Math.round(v);
        synchronized (tyreTemperatureCache) {
            tyreTemperatureCache[idx] = tempC;
        }
        if (!loggedTyrePollHit[idx]) {
            loggedTyrePollHit[idx] = true;
            logger.info("Tyre temp poll FIRST: wheel=" + wheel
                    + " (" + new String[]{"FL","FR","RL","RR"}[idx] + ") via "
                    + method.getName() + " = " + tempC + "°C");
        }
    }

    private java.lang.reflect.Method resolveTyreTempMethod() {
        for (int i = resolvedTyreTempCandidateIdx; i < TYRE_TEMP_CANDIDATES.length; i++) {
            TyreTempCandidate cand = TYRE_TEMP_CANDIDATES[i];
            Object device = (cand.deviceKind == DEV_INSTRUMENT) ? instrumentDevice : tyreDevice;
            if (device == null) continue; // device unavailable on this firmware
            try {
                java.lang.reflect.Method m = device.getClass().getMethod(cand.methodName, int.class);
                resolvedTyreTempCandidateIdx = i;
                logger.info("Tyre temp poll: using " + cand.methodName + "(int) on "
                        + device.getClass().getSimpleName() + " (candidate idx=" + i + ")");
                return m;
            } catch (NoSuchMethodException ignored) { /* try next */ }
        }
        StringBuilder tried = new StringBuilder();
        for (int i = 0; i < TYRE_TEMP_CANDIDATES.length; i++) {
            if (i > 0) tried.append(", ");
            tried.append(TYRE_TEMP_CANDIDATES[i].deviceKind == DEV_INSTRUMENT ? "instrument." : "tyre.");
            tried.append(TYRE_TEMP_CANDIDATES[i].methodName);
        }
        logger.info("Tyre temp poll: no getter on this firmware "
                + "(tried " + tried + " starting from idx=" + resolvedTyreTempCandidateIdx + ")");
        return NO_TYRE_TEMP_GETTER;
    }

    int[] snapshotTyreTemperatures() {
        boolean dilink5 = isDiLink5Vehicle();
        long nowElapsed = dilink5 ? SystemClock.elapsedRealtime() : 0L;
        synchronized (tyreTemperatureCache) {
            int[] values = new int[]{
                    tyreTemperatureCache[0], tyreTemperatureCache[1],
                    tyreTemperatureCache[2], tyreTemperatureCache[3]
            };
            if (dilink5) {
                for (int i = 0; i < values.length; i++) {
                    values[i] = retainFreshDiLink5TyreValue(
                            values[i], BydVehicleData.UNAVAILABLE,
                            nowElapsed, diLink5TyreTemperatureAt.get(i),
                            DILINK5_TYRE_TEMPERATURE_MAX_AGE_MS);
                }
            }
            return values;
        }
    }

    private void logUnknownTyreEventOnce(int eventId, int rawInt, double rawDbl) {
        if (loggedUnknownTyreIds.size() >= MAX_UNKNOWN_TYRE_IDS) return;
        if (loggedUnknownTyreIds.putIfAbsent(eventId, Boolean.TRUE) != null) return;
        logger.info("Tyre event UNKNOWN id=" + eventId
                + " intValue=" + (rawInt == Integer.MIN_VALUE ? "n/a" : Integer.toString(rawInt))
                + " doubleValue=" + (Double.isNaN(rawDbl) ? "n/a" : Double.toString(rawDbl))
                + " — if this looks like a temperature, add it to BydFeatureIds.INSTRUMENT_*_TYRE_TEMPERATURE");
    }

    private void logTyreEventOutOfRangeOnce(int eventId, int wheelIdx, int rawInt, double rawDbl) {
        if (wheelIdx < 0 || wheelIdx > 3 || loggedTyreEventOutOfRange[wheelIdx]) return;
        loggedTyreEventOutOfRange[wheelIdx] = true;
        logger.info("Tyre event OUT-OF-RANGE: " + new String[]{"FL","FR","RL","RR"}[wheelIdx]
                + " (id=" + eventId + ") intValue="
                + (rawInt == Integer.MIN_VALUE ? "n/a" : Integer.toString(rawInt))
                + " doubleValue=" + (Double.isNaN(rawDbl) ? "n/a" : Double.toString(rawDbl))
                + " — sensor likely asleep; will retry silently on next event.");
    }

    void onTyreCallback(String method, Object[] args) {
        if (!initialized || isDiLink5DaemonProcess()) return;
        if (args == null) return;
        noteDiLink5ListenerEvent();
        try {
            // Generic feature-ID event when this firmware uses the filtered
            // listener overload.
            // Per-wheel temperature on this firmware family arrives here keyed
            // on the LF/RF/LB/RB Instrument feature IDs. We accept either
            // intValue (some firmwares emit °C as an integer) or doubleValue
            // (others emit a fractional °C).
            if ("onDataEventChanged".equals(method) && args.length >= 2) {
                int eventId = ((Number) args[0]).intValue();
                Object eventValue = args[1];
                int idx = -1;
                if (eventId == BydFeatureIds.INSTRUMENT_LF_TYRE_TEMPERATURE) idx = 0;
                else if (eventId == BydFeatureIds.INSTRUMENT_RF_TYRE_TEMPERATURE) idx = 1;
                else if (eventId == BydFeatureIds.INSTRUMENT_LB_TYRE_TEMPERATURE) idx = 2;
                else if (eventId == BydFeatureIds.INSTRUMENT_RB_TYRE_TEMPERATURE) idx = 3;

                if (idx < 0) {
                    // Unknown feature ID — log once per ID so the next log
                    // capture surfaces real per-wheel temperature IDs we
                    // can add to BydFeatureIds.
                    if (eventValue != null) {
                        int rawInt = BydDeviceHelper.getIntValue(eventValue);
                        double rawDbl = BydDeviceHelper.getDoubleValue(eventValue);
                        logUnknownTyreEventOnce(eventId, rawInt, rawDbl);
                    }
                    return;
                }

                // Known wheel — extract value, prefer the int slot.
                int rawInt = BydDeviceHelper.getIntValue(eventValue);
                double rawDbl = BydDeviceHelper.getDoubleValue(eventValue);
                Double tempC = null;
                if (rawInt != Integer.MIN_VALUE && rawInt >= -40 && rawInt <= 125) {
                    tempC = (double) rawInt;
                } else if (!Double.isNaN(rawDbl) && rawDbl >= -40.0 && rawDbl <= 125.0) {
                    tempC = rawDbl;
                }
                if (tempC == null) {
                    // Sentinel — TPMS hasn't reported this wheel yet, or
                    // the value lives in a slot we don't know about.
                    logTyreEventOutOfRangeOnce(eventId, idx, rawInt, rawDbl);
                    return;
                }
                int tempCi = (int) Math.round(tempC);
                synchronized (tyreTemperatureCache) {
                    tyreTemperatureCache[idx] = tempCi;
                }
                if (isDiLink5Vehicle()) {
                    diLink5TyreTemperatureAt.set(
                            idx, SystemClock.elapsedRealtime());
                }
                if (!loggedTyreFirstEvent[idx]) {
                    loggedTyreFirstEvent[idx] = true;
                    logger.info("Tyre event FIRST: " + new String[]{"FL","FR","RL","RR"}[idx]
                            + " (id=" + eventId + ") = " + tempCi + "°C");
                }
                BydVehicleData current = snapshot.get();
                if (current != null) {
                    publishNonChargingSnapshot(current.toBuilder()
                            .tyreTemperature(snapshotTyreTemperatures()).build());
                }
                return;
            }

            if (isDiLink5Vehicle()
                    && "onTyrePressureValueByTypeChanged".equals(method)
                    && args.length >= 2) {
                int wheel = ((Number) args[0]).intValue();
                if (wheel < 1 || wheel > 4) return;
                int kpa = decodeDiLink5TyrePressureKpa(
                        ((Number) args[1]).floatValue(), dilink5PressureUnit);
                if (kpa == BydVehicleData.UNAVAILABLE) return;
                diLink5TyrePressureAt.set(
                        wheel - 1, SystemClock.elapsedRealtime());
                BydVehicleData current = snapshot.get();
                if (current != null) {
                    int[] pressures = fourWheelValues(current.tyrePressure);
                    pressures[wheel - 1] = kpa;
                    publishNonChargingSnapshot(current.toBuilder()
                            .tyrePressure(pressures).build());
                }
                return;
            }

            if (isDiLink5Vehicle()
                    && "onTyreTemperatureValueChanged".equals(method)
                    && args.length >= 2) {
                int wheel = ((Number) args[0]).intValue();
                int tempC = ((Number) args[1]).intValue();
                if (wheel < 0 || wheel > 3 || !isValidTyreTemperatureC(tempC)) return;
                synchronized (tyreTemperatureCache) {
                    tyreTemperatureCache[wheel] = tempC;
                }
                diLink5TyreTemperatureAt.set(
                        wheel, SystemClock.elapsedRealtime());
                BydVehicleData current = snapshot.get();
                if (current != null) {
                    publishNonChargingSnapshot(current.toBuilder()
                            .tyreTemperature(snapshotTyreTemperatures()).build());
                }
                return;
            }

            if ("onTyreBatteryValueChanged".equals(method) && args.length >= 2) {
                // DI5 exposes a dedicated per-wheel temperature event. Its
                // battery callback is a different signal and must not replace
                // a real temperature with a battery reading.
                if (isDiLink5Vehicle()) return;
                int wheel = ((Number) args[0]).intValue();
                double value = ((Number) args[1]).doubleValue();
                if (wheel == 0) {
                    if (!loggedTyreSlot0) {
                        loggedTyreSlot0 = true;
                        logger.info("Tyre slot 0 raw event observed (value=" + value + ") — ignoring further slot 0");
                    }
                    return;
                }
                if (wheel < 1 || wheel > 4) {
                    logger.info("Tyre battery callback: unexpected wheel=" + wheel + " value=" + value);
                    return;
                }
                int idx = wheel - 1;
                if (!loggedTyreFirstEvent[idx]) {
                    loggedTyreFirstEvent[idx] = true;
                    logger.info("Tyre battery callback FIRST: wheel=" + wheel
                            + " (" + new String[]{"FL","FR","RL","RR"}[idx] + ") value=" + value);
                }
                if (!(value >= -40.0 && value <= 125.0)) {
                    if (!loggedTyreOutOfRange) {
                        loggedTyreOutOfRange = true;
                        logger.info("Tyre battery callback: value " + value
                                + " outside temperature range — likely battery voltage on this firmware");
                    }
                    return;
                }
                int tempC = (int) Math.round(value);
                synchronized (tyreTemperatureCache) {
                    tyreTemperatureCache[idx] = tempC;
                }
                BydVehicleData current = snapshot.get();
                if (current != null) {
                    publishNonChargingSnapshot(current.toBuilder()
                            .tyreTemperature(snapshotTyreTemperatures()).build());
                }
                return;
            }

            if (isDiLink5Vehicle()) {
                BydVehicleData current = snapshot.get();
                if (current == null) return;
                if (args.length >= 2 && args[0] instanceof Number
                        && args[1] instanceof Number) {
                    int wheel = ((Number) args[0]).intValue();
                    if (wheel < 1 || wheel > 4) return;
                    int state = ((Number) args[1]).intValue();
                    if ("onTyrePressureStateChanged".equals(method)) {
                        state = normalizeDiLink5TyreStatus(state);
                        if (state != BydVehicleData.UNAVAILABLE) {
                            diLink5TyrePressureStateAt.set(
                                    wheel - 1, SystemClock.elapsedRealtime());
                        }
                        int[] states = fourWheelValues(current.tyrePressureState);
                        states[wheel - 1] = state;
                        publishNonChargingSnapshot(current.toBuilder()
                                .tyrePressureState(states).build());
                        return;
                    }
                    if ("onTyreAirLeakStateChanged".equals(method)) {
                        state = normalizeDiLink5TyreLeakState(state);
                        if (state != BydVehicleData.UNAVAILABLE) {
                            diLink5TyreAirLeakStateAt.set(
                                    wheel - 1, SystemClock.elapsedRealtime());
                        }
                        int[] states = fourWheelValues(current.tyreAirLeakState);
                        states[wheel - 1] = state;
                        publishNonChargingSnapshot(current.toBuilder()
                                .tyreAirLeakState(states).build());
                        return;
                    }
                    if ("onTyreSignalStateChanged".equals(method)) {
                        state = normalizeDiLink5TyreStatus(state);
                        if (state != BydVehicleData.UNAVAILABLE) {
                            diLink5TyreSignalStateAt.set(
                                    wheel - 1, SystemClock.elapsedRealtime());
                        }
                        int[] states = fourWheelValues(current.tyreSignalState);
                        states[wheel - 1] = state;
                        publishNonChargingSnapshot(current.toBuilder()
                                .tyreSignalState(states).build());
                        return;
                    }
                }
                if (args.length >= 1 && args[0] instanceof Number) {
                    int state = ((Number) args[0]).intValue();
                    if ("onTyreSystemStateChanged".equals(method)) {
                        state = normalizeDiLink5TyreStatus(state);
                        if (state != BydVehicleData.UNAVAILABLE) {
                            diLink5TyreSystemStateAt.set(
                                    SystemClock.elapsedRealtime());
                        }
                        publishNonChargingSnapshot(current.toBuilder()
                                .tyreSystemState(state).build());
                        return;
                    }
                    if ("onTyreTemperatureStateChanged".equals(method)) {
                        state = normalizeDiLink5TyreStatus(state);
                        if (state != BydVehicleData.UNAVAILABLE) {
                            diLink5TyreTemperatureStateAt.set(
                                    SystemClock.elapsedRealtime());
                        }
                        publishNonChargingSnapshot(current.toBuilder()
                                .tyreTemperatureState(state).build());
                        return;
                    }
                }
            }

            if ("onTyrePressureValueChanged".equals(method)
                    || "onTyrePressureStateChanged".equals(method)
                    || "onTyreAirLeakStateChanged".equals(method)
                    || "onTyreSignalStateChanged".equals(method)
                    || "onTyreSystemStateChanged".equals(method)
                    || "onTyreTemperatureStateChanged".equals(method)
                    || "onIndirectTyreSystemStateChanged".equals(method)) {
                BydVehicleData current = snapshot.get();
                if (current == null) return;
                BydVehicleData.Builder b = current.toBuilder();
                collectTyre(b);
                publishNonChargingSnapshot(b.build());
            }
        } catch (Exception e) {
            logger.debug("onTyreCallback error (" + method + "): " + e.getMessage());
        }
    }

    /**
     * POLL-based door open/close fallback. The bodywork HAL delivers {@code onDoorStateChanged}
     * callbacks only while the vehicle is powered/awake — field reports show a parked car
     * stops pushing them, so a "when a door opens" automation never fired once the car was
     * off (the reported bug). The reference app reads door state on-demand via
     * {@code bodyworkDevice.getDoorState(area)} (area 1..7; 1=open, 0=closed, 255=unavailable),
     * which keeps working parked — so the self-gated DoorEvent poll reads it every second and
     * the core collect retains a fallback call; both synthesize the
     * same {@link #notifyDoorStateListeners} edges the callback would, but only on a real
     * transition. The callback path stays primary (instant while awake); this only covers the
     * gap. Both feed {@link at.greenchili.surfmate.automation.condition.DoorEvent}, whose
     * {@code Automations.update} is transition-gated, so an overlap can't double-fire.
     *
     * <p>Zero-cost when unused: skipped unless a door signal is referenced by an enabled rule
     * (or the automation editor is requesting live state).
     */
    public void pollDoorStatesNow() {
        if (isDiLink5BridgeConsumer()) return;
        if (bodyworkDevice == null) return;
        // DoorEvent is always registered as a callback listener. Gate on an actual rule/editor
        // reference instead, otherwise this fallback would perform seven HAL reads every core
        // telemetry cycle even on cars that never use door automations.
        if (!isDiLink5ProducerActive()
                && !at.greenchili.surfmate.automation.condition.DoorEvent.shouldPoll()) return;
        boolean rightHandDrive = isRightHandDriveForDoorMapping();
        // When only driver occupancy needs the door lifecycle, sample just area 1. DiLink 5
        // producer must still fill all seven bridge areas, regardless of automation rules (#862).
        int lastArea = isDiLink5ProducerActive()
                || at.greenchili.surfmate.automation.condition.DoorEvent.hasDoorReferences()
                ? 7 : BodyworkConstants.AREA_FRONT_DRIVER;
        for (int area = 1; area <= lastArea; area++) {
            try {
                int raw = readDoorOpenState(area, rightHandDrive);
                // Only 0 (closed) / 1 (open) are meaningful; HAL sentinels are unavailable → skip so
                // an unreadable area never manufactures a spurious "closed" edge.
                if (!isValidDoorOpenState(raw)) continue;
                Integer prev = lastPolledDoorState.get(area);
                if (prev == null && isDiLink5ProducerActive()) {
                    // The bridge snapshot seeds current door state in the daemon. Keep the first
                    // poll out of the edge channel so a daemon/app restart cannot look like seven
                    // physical door transitions to notification listeners.
                    lastPolledDoorState.put(area, raw);
                    continue;
                }
                if (prev != null && prev == raw) continue; // no change
                lastPolledDoorState.put(area, raw);
                // Publish the first definite value too. Automations.update silently seeds a first
                // sample, so suppressing "closed" here only left the condition uninitialized and
                // caused the first later close/open transition to be lost as that silent seed.
                notifyDoorStateListeners(area, raw);
            } catch (Exception ignored) {
                // Getter absent on this trim → nothing to poll; leave to the callback path.
            }
        }
    }

    static boolean isValidDoorOpenState(int state) {
        return state == BodyworkConstants.STATE_OPEN
                || state == BodyworkConstants.STATE_CLOSED;
    }

    /**
     * Manager ids are physical left/right, while event areas 1 and 2 are driver/passenger.
     * On RHD area 1 is physical RF and area 2 LF; on LHD they are LF and RF respectively.
     */
    static int doorFeatureForArea(int area, boolean rightHandDrive) {
        switch (area) {
            case BodyworkConstants.AREA_FRONT_DRIVER:
                return rightHandDrive
                        ? BydFeatureIds.BODYWORK_DOOR_RF
                        : BydFeatureIds.BODYWORK_DOOR_LF;
            case BodyworkConstants.AREA_FRONT_PASSENGER:
                return rightHandDrive
                        ? BydFeatureIds.BODYWORK_DOOR_LF
                        : BydFeatureIds.BODYWORK_DOOR_RF;
            case BodyworkConstants.AREA_REAR_LEFT: return BydFeatureIds.BODYWORK_DOOR_LR;
            case BodyworkConstants.AREA_REAR_RIGHT: return BydFeatureIds.BODYWORK_DOOR_RR;
            case BodyworkConstants.AREA_HOOD: return BydFeatureIds.BODYWORK_HOOD;
            case BodyworkConstants.AREA_TRUNK: return BydFeatureIds.BODYWORK_TRUNK;
            case BodyworkConstants.AREA_FUEL_CAP: return BydFeatureIds.BODYWORK_FUEL_CAP;
            default: return BydFeatureIds.UNRESOLVED_ID;
        }
    }

    /**
     * Refresh the drive-side mapping at most once per second. The collector can poll the passenger
     * door every 500ms; reading and locking the cross-UID config file on every sample would add
     * avoidable I/O, while this bound still applies a user-side change almost immediately.
     */
    boolean isRightHandDriveForDoorMapping() {
        long now = SystemClock.elapsedRealtime();
        long cachedAt = doorDriveSideCachedAtMs;
        if (cachedAt != 0L && now - cachedAt < DOOR_DRIVE_SIDE_CACHE_MS) {
            return doorDriveSideRhd;
        }
        synchronized (doorDriveSideLock) {
            cachedAt = doorDriveSideCachedAtMs;
            if (cachedAt != 0L && now - cachedAt < DOOR_DRIVE_SIDE_CACHE_MS) {
                return doorDriveSideRhd;
            }
            try {
                at.greenchili.surfmate.config.UnifiedConfigManager.forceReload();
                String side = at.greenchili.surfmate.config.UnifiedConfigManager
                        .getVehicle().optString("driveSide", "rhd");
                doorDriveSideRhd = !"lhd".equalsIgnoreCase(side);
            } catch (Throwable t) {
                logger.debug("door drive-side refresh failed; retaining "
                        + (doorDriveSideRhd ? "RHD" : "LHD") + ": " + t.getMessage());
            }
            doorDriveSideCachedAtMs = now;
            return doorDriveSideRhd;
        }
    }

    /**
     * Read one door/lid state through the manager tier, falling back to the legacy per-device
     * getter whenever the manager reports anything except a real open/closed value.
     */
    int readDoorOpenState(int area, boolean rightHandDrive) {
        if (bodyworkDevice == null) return Integer.MIN_VALUE;

        int featureId = doorFeatureForArea(area, rightHandDrive);
        if (BydFeatureIds.isResolved(featureId)) {
            int managerState = BydManagerChannel.getInt(context, bodyworkDevice, featureId);
            if (isValidDoorOpenState(managerState)) return managerState;
        }

        Object legacy = BydDeviceHelper.callMethod(bodyworkDevice, "getDoorState", area);
        if (!(legacy instanceof Number)) return Integer.MIN_VALUE;
        int legacyState = ((Number) legacy).intValue();
        return isValidDoorOpenState(legacyState) ? legacyState : Integer.MIN_VALUE;
    }

    /**
     * Live open/close state for every door and lid, mapped to physical positions. Reads via the
     * manager channel (works parked, verified on Di 3.0) with the legacy {@code getDoorState}
     * fallback — the same read the poll/notifier use, so it stays consistent with door events.
     *
     * @return {@code [lf, rf, lr, rr, hood, trunk, fuelCap]}; each 1=open, 0=closed, -1=unknown.
     */
    public int[] readAllDoorOpenStates() {
        boolean rhd = isRightHandDriveForDoorMapping();
        // The front axis is by seat; doorFeatureForArea maps driver/passenger to the physical
        // L/R feature by drive side, so pick the seat-area that yields each physical door.
        int lf = normalizeDoorOpen(readDoorOpenState(
                rhd ? BodyworkConstants.AREA_FRONT_PASSENGER : BodyworkConstants.AREA_FRONT_DRIVER, rhd));
        int rf = normalizeDoorOpen(readDoorOpenState(
                rhd ? BodyworkConstants.AREA_FRONT_DRIVER : BodyworkConstants.AREA_FRONT_PASSENGER, rhd));
        int lr = normalizeDoorOpen(readDoorOpenState(BodyworkConstants.AREA_REAR_LEFT, rhd));
        int rr = normalizeDoorOpen(readDoorOpenState(BodyworkConstants.AREA_REAR_RIGHT, rhd));
        int hood = normalizeDoorOpen(readDoorOpenState(BodyworkConstants.AREA_HOOD, rhd));
        int trunk = normalizeDoorOpen(readDoorOpenState(BodyworkConstants.AREA_TRUNK, rhd));
        int fuelCap = normalizeDoorOpen(readDoorOpenState(BodyworkConstants.AREA_FUEL_CAP, rhd));
        return new int[] { lf, rf, lr, rr, hood, trunk, fuelCap };
    }

    /** Map the raw door read (which uses MIN_VALUE for unavailable) to the API's 1/0/-1. */
    static int normalizeDoorOpen(int raw) {
        return (raw == BodyworkConstants.STATE_OPEN || raw == BodyworkConstants.STATE_CLOSED)
                ? raw : -1;
    }

    void collectDoorLock(BydVehicleData.Builder b) {
        // The BYDAutoDoorLockDevice service does not expose lock state to
        // user-UID processes on most BYD firmwares — every getDoorLockStatus(area)
        // call returns INVALID(0) and onDoorLockStatusChanged never fires.
        // Field testing confirmed this on Sealion 6 / Atto 3 / others.
        //
        // Lock state is sourced exclusively from the BYD cloud REST/MQTT path
        // via BydCloudDataProvider. The vehicle-control page calls the cloud
        // API directly on load; the lock-gate uses CloudLockStateListener.
        //
        // We still publish a doorLockStatus[] array on the snapshot for
        // compatibility with downstream consumers, but with all-UNAVAILABLE
        // values — the cloud-lock fields on the JSON response carry the
        // authoritative state.
        if (b.doorLockStatus == null) {
            int[] locks = new int[7];
            for (int i = 0; i < 7; i++) locks[i] = -1;
            b.doorLockStatus(locks);
        }
    }

    void collectSensor(BydVehicleData.Builder b) {
        if (sensorDevice == null) return;
        try {
            Object slope = BydDeviceHelper.callGetter(sensorDevice, "getSlope");
            if (slope instanceof Number) {
                int raw = ((Number) slope).intValue();
                double degrees = Math.toDegrees(Math.atan(raw / 100.0));
                if (degrees >= -60 && degrees <= 60) {
                    b.slopeDegrees(degrees);
                    SteigungLive.gemessen(degrees, System.currentTimeMillis());
                }
            }
        } catch (Exception e) {
            logger.debug("collectSensor error: " + e.getMessage());
        }
    }

    void collectEnergy(BydVehicleData.Builder b) {
        if (isDiLink5Vehicle()) {
            b.driftModeKnown(false);
        }
        if (energyDevice == null) return;
        try {
            Object mode = BydDeviceHelper.callGetter(energyDevice, "getEnergyMode");
            if (mode instanceof Number) {
                int em = ((Number) mode).intValue();
                b.energyMode(em);
                // Throttled 1/min. EV/HEV was field-reported broken with NOTHING in the log to
                // show what the car reports, so a device run couldn't distinguish "the HAL
                // refuses our write" from "we mis-decode what it answers".
                long now = System.currentTimeMillis();
                if (now - lastEnergyModeLogMs > 60000) {
                    lastEnergyModeLogMs = now;
                    logger.info("getEnergyMode raw=" + em + " (" + energyModeName(em) + ")");
                }
            }
            // Drive mode is normalized from operation + road-surface readback; the
            // setting-device drive-config getter is only a last fallback.
            int driveConfig = getDriveConfigMode();
            if (driveConfig >= 1 && driveConfig <= 4) {
                b.operationMode(driveConfig);
            }

            if (isDiLink5Vehicle()) {
                Object rawItac = BydDeviceHelper.callGetter(energyDevice, "getiTacMode");
                if (rawItac instanceof Number) {
                    Boolean drift = decodeDiLink5ItacMode(
                            ((Number) rawItac).intValue());
                    if (drift != null) b.driftModeEnabled(drift.booleanValue());
                }
            }
            
            // SOC fallback: EnergyDevice.getElecPercentageValue() — try if statistic didn't provide SOC
            if (Double.isNaN(b.socPercent)) {
                Object elecPct = BydDeviceHelper.callGetter(energyDevice, "getElecPercentageValue");
                if (elecPct instanceof Number) {
                    double soc = ((Number) elecPct).doubleValue();
                    if (soc > 0 && soc <= 100) {
                        b.socPercent(soc);
                        logger.debug("SOC from EnergyDevice: " + soc + "%");
                    }
                }
            }
        } catch (Exception e) {
            logger.debug("collectEnergy error: " + e.getMessage());
        }
    }

    static Boolean decodeDiLink5ItacMode(int rawMode) {
        return rawMode >= 0 && rawMode <= 4
                ? Boolean.valueOf(rawMode == 1) : null;
    }

    static int diLink5ItacCommand(boolean enabled) {
        return enabled ? 4 : 1;
    }

    void collectRadar(BydVehicleData.Builder b) {
        if (radarDevice == null) return;
        try {
            Object distances = BydDeviceHelper.callGetter(radarDevice, "getAllRadarDistance");
            if (distances instanceof int[]) b.radarDistances((int[]) distances);
        } catch (Exception e) {
            logger.debug("collectRadar error: " + e.getMessage());
        }
    }
}
