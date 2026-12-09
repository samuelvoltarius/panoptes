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
 * Teil von {@link BydDataCollector}: Fahrzeug-Steuerung: Klima, Lüfter, Licht, Fenster, Türschloss lesen.
 *
 * <p>Q-5 (0.1.43.41): Die frühere Riesendatei ist nur aufgeteilt, nicht umgebaut. Die Kette
 * {@code BydDataCollectorBasis} → Teilklassen → {@code BydDataCollector} ist ein einziges Objekt;
 * Zustand liegt in der Basis, statische Felder und Typen im Kern. Keine Logik hier ändern,
 * ohne die Codekarte (Abschnitt byd/) zu lesen.
 */
public abstract class BydDataCollectorSteuerung extends BydDataCollectorRueckrufe {

    BydDataCollectorSteuerung() {}



    // ==================== VEHICLE CONTROL SETTERS ====================
    // All setters call BydDeviceHelper directly from UID 2000.
    // If a setter fails due to UID permissions, it logs the error and returns false.
    // These methods are public and always callable — no config gate needed.

    // --- Climate Control ---

    public boolean setAcPower(boolean on) {
        // Use the named start()/stop() methods on BYDAutoAcDevice — these actually
        // turn the AC system on/off. The previous implementation used AC_AUTO_MODE_SET
        // which only toggles AUTO mode (automatic climate control) without stopping the
        // AC compressor/blower. This caused "turn off" to merely disable auto mode
        // while the AC kept running in manual mode.
        //
        // Per the OEM firmware: the AC state setter calls acDevice.start(0) / acDevice.stop(0)
        // Parameter 0 = default zone (all zones).
        // Return value: 0 = success, 1 = failed, 2 = timeout, 3 = busy, 4 = invalid value
        try {
            String methodName = on ? "start" : "stop";
            Object result = BydDeviceHelper.callGetter(acDevice, methodName, 0);
            boolean success = (result instanceof Integer && ((Integer) result).intValue() == 0);
            // 0.1.16 (Deploy-Test 23.10.): Rückgabecode immer loggen – „0“ heißt nur „angenommen“,
            // bei ausgeschaltetem Auto kommt 0 ohne Wirkung. Die Wirkung prüft warteAufKlimaEcho.
            logger.info("AC " + methodName + "(0) Rückgabe=" + result);
            
            if (!success && result instanceof Integer) {
                int code = ((Integer) result).intValue();
                // Retry once on BUSY (3) — AC controller may be processing a previous command
                if (code == 3) {
                    logger.info("AC " + methodName + " returned BUSY, retrying in 500ms...");
                    Thread.sleep(500);
                    result = BydDeviceHelper.callGetter(acDevice, methodName, 0);
                    success = (result instanceof Integer && ((Integer) result).intValue() == 0);
                }
                if (!success) {
                    logger.warn("AC " + methodName + " failed: result=" + result +
                        " (0=ok, 1=fail, 2=timeout, 3=busy, 4=invalid)");
                }
            }
            
            return success;
        } catch (Exception e) {
            logger.debug("setAcPower(" + on + ") via start/stop failed: " + e.getMessage());
            // Fallback: try the feature ID approach (less reliable but works on some older firmware)
            try {
                // AC_AUTO_MODE_SET with value 0 doesn't truly stop AC on most models,
                // but on some older DiLink 3.0 firmware it's the only available method.
                // Never send UNRESOLVED_ID: newer DiLink 3.0 exposes no single-id auto write.
                if (!BydFeatureIds.isResolved(BydFeatureIds.AC_AUTO_MODE_SET)) {
                    logger.debug("setAcPower fallback unavailable: AC_AUTO_MODE_SET unresolved");
                    return false;
                }
                return BydDeviceHelper.sendSetCommand(acDevice, BydFeatureIds.AC_AUTO_MODE_SET, on ? 1 : 0);
            } catch (Exception e2) {
                logger.debug("setAcPower fallback also failed: " + e2.getMessage());
                return false;
            }
        }
    }

    /**
     * Set the AC temperature. [tempCelsius] is a CELSIUS value from our own API surface; it is
     * converted to the head unit's display unit before the write, because the SDK takes the value
     * in the DISPLAYED unit and declares which one in the 4th argument.
     *
     * <p>The 4th argument used to be the constant 1. That is Celsius by luck, not by derivation:
     * on a head unit set to Fahrenheit the SDK expects 64..91 with unit 0, so the old code's
     * {@code 17..33} pre-check rejected every legitimate write outright — AC temperature simply
     * did nothing on a °F car. The OEM reads {@code getTemperatureUnit()} and clamps to 64..91 or
     * 17..33 accordingly (proven in its bytecode), which is what this now mirrors.
     *
     * <p>On DiLink 5 an unreadable unit is inferred from the live dial's disjoint Celsius or
     * Fahrenheit range; if neither getter answers, the write is refused. Other platforms retain
     * the existing Celsius fallback.
     */
    public boolean setAcTemperature(int zone, double tempCelsius) {
        try {
            // NaN/Inf would survive to Math.round as 0 (or a rail) and then be CLAMPED into a
            // valid-looking setpoint — silently setting the dial to its minimum. Refuse here so
            // every caller is covered, not just the ones that range-check first.
            if (Double.isNaN(tempCelsius) || Double.isInfinite(tempCelsius)) {
                logger.warn("setAcTemperature: refusing non-finite temperature");
                return false;
            }
            int unit = readTempUnitNow();
            int currentSetpoint = BydVehicleData.UNAVAILABLE;
            if (unit == BydVehicleData.UNAVAILABLE && isDiLink5Vehicle()) {
                currentSetpoint = readAcSetpointNow(
                        zone == AC_TEMP_AREA_PASSENGER
                                ? AC_TEMP_AREA_PASSENGER
                                : AC_TEMP_AREA_DRIVER);
            }
            int effectiveUnit = resolveAcTemperatureUnit(
                    unit, currentSetpoint, isDiLink5Vehicle());
            if (effectiveUnit == BydVehicleData.UNAVAILABLE) {
                logger.warn("setAcTemperature: temperature unit is unavailable");
                return false;
            }
            // Convert to the DISPLAY unit, then clamp in that unit's own band.
            int tempInt = (effectiveUnit == TEMP_UNIT_FAHRENHEIT)
                    ? (int) Math.round(tempCelsius * 9.0 / 5.0 + 32.0)
                    : (int) Math.round(tempCelsius);
            int clamped = clampSetpoint(tempInt, effectiveUnit);
            return setAcTemperatureRaw(zone, clamped, effectiveUnit);
        } catch (Exception e) {
            logger.debug("setAcTemperature failed: " + e.getMessage());
            return false;
        }
    }

    /**
     * Write an ALREADY-display-unit, already-clamped setpoint. The single SDK seam for both the
     * absolute setter above and the relative step (which reads the dial in display units and must
     * not round-trip through Celsius — that conversion would lose a degree on a °F car, so
     * "+1 °F" could land back on the same value or skip two).
     *
     * @param displayTemp the value in [unit]'s own scale, pre-clamped by {@link #clampSetpoint}
     * @param unit        {@code getTemperatureUnit()}'s value, passed through to the SDK verbatim
     * @return true only on the SDK's success code (0) — never accept-on-no-throw
     */
    public boolean setAcTemperatureRaw(int zone, int displayTemp, int unit) {
        try {
            // Reject the UNAVAILABLE sentinel specifically. Without this, a Celsius-range value
            // paired with UNAVAILABLE would slip past the clamp check below (clampSetpoint treats
            // any non-zero unit as Celsius, so 22 clamps to itself) and hand Integer.MIN_VALUE to
            // the SDK as its unit argument. Only the sentinel is refused — any other non-zero
            // value is passed through verbatim, because "non-zero == Celsius" is the SDK's own
            // rule and the OEM forwards whatever getTemperatureUnit() returned rather than
            // normalizing it to 1.
            if (normalizeAcTemperatureUnit(
                    unit, isDiLink5Vehicle())
                    == BydVehicleData.UNAVAILABLE) {
                logger.warn("setAcTemperatureRaw: refusing write with unresolved unit");
                return false;
            }
            if (displayTemp != clampSetpoint(displayTemp, unit)) return false;   // caller bug guard
            boolean dilink5 = isDiLink5Vehicle();
            if (dilink5 && !BydDeviceHelper.isDiLink5AdapterReady(
                    context, acDevice, "getHvacAdapterManager")) {
                logger.warn("setAcTemperatureRaw: HVAC adapter is not ready");
                return false;
            }
            // SDK: acDevice.setAcTemperature(zone, temp, 0, unit)
            Object result = BydDeviceHelper.callMethod(acDevice, "setAcTemperature", zone, displayTemp, 0, unit);
            boolean accepted =
                    result instanceof Integer && ((Integer) result).intValue() == 0;
            if (!accepted || !dilink5) return accepted;

            for (int attempt = 0; attempt < 3; attempt++) {
                int driver = zone == AC_TEMP_AREA_PASSENGER
                        ? BydVehicleData.UNAVAILABLE
                        : readAcSetpointNow(AC_TEMP_AREA_DRIVER);
                int passenger = zone == 0 || zone == AC_TEMP_AREA_PASSENGER
                        ? readAcSetpointNow(AC_TEMP_AREA_PASSENGER)
                        : BydVehicleData.UNAVAILABLE;
                if (isAcSetpointReadbackConfirmed(
                        zone, displayTemp, driver, passenger)) {
                    return true;
                }
                if (attempt < 2) SystemClock.sleep(75L);
            }
            logger.warn("setAcTemperatureRaw: accepted write did not reach setpoint "
                    + displayTemp + " in zone " + zone);
            return false;
        } catch (Exception e) {
            logger.debug("setAcTemperatureRaw failed: " + e.getMessage());
            return false;
        }
    }

    static boolean isAcSetpointReadbackConfirmed(
            int zone, int target, int driver, int passenger) {
        if (zone == 0) return driver == target && passenger == target;
        return zone == AC_TEMP_AREA_PASSENGER
                ? passenger == target : driver == target;
    }

    /**
     * Relative temperature step: read the dial, add [delta] (in DISPLAY units — so ±1 is one
     * dial notch whether the car shows °C or °F), clamp, write. Returns the new setpoint, or
     * {@link BydVehicleData#UNAVAILABLE} when the dial couldn't be read or the write failed.
     *
     * <p>Reading the dial is mandatory — there is no safe fallback. If the read misses we refuse
     * rather than assuming a value: stepping from a fabricated 24 (what both reference apps
     * default to) would yank the temperature to 25 from wherever it actually was.
     *
     * <p>Already at the end of the range is reported as SUCCESS with the unchanged value, not a
     * failure: pressing "+" at 33 C is a no-op the user expects, not an error to surface.
     *
     * <p><b>Asymmetric by design, matching both reference apps:</b> [area] is the dial READ
     * (1 = driver), [zone] is the write target, and zone 0 = {@code AC_TEMPERATURE_MAIN_DEPUTY}
     * sets BOTH dials. The OEM does exactly this (reads area 1, writes zone 0), and its
     * setter defaults zone to 0, so zone 0 is the proven "set the cabin temperature" target
     * rather than an oversight. On a dual-zone car with split dials this does move the passenger
     * side to match — which is the single-temperature behaviour these actions advertise. Pass
     * zone = area to step one dial only, once a per-dial setter is verified on real hardware.
     */
    public int stepAcTemperature(int zone, int area, int delta) {
        int current = readAcSetpointNow(area);
        if (current == BydVehicleData.UNAVAILABLE) {
            logger.warn("stepAcTemperature: dial unreadable (area " + area + ") — refusing to step");
            return BydVehicleData.UNAVAILABLE;
        }
        // Unit for the clamp. The value's OWN band decides it, because the value is what we are
        // about to add to and clamp — trusting getTemperatureUnit() over the reading would be
        // trusting a DIFFERENT getter about this one's scale. When the two disagree we refuse
        // rather than pick: a 22 reading with the unit claiming Fahrenheit would clamp 23 into
        // the F band and write 64, dropping the dial ~4 C in response to a "+1" press. Which
        // scale getTemprature actually returns is not device-proven here (the SDK javadoc
        // documents a Celsius range; the OEM's clamp implies display units), so a disagreement
        // means we do not know what we are holding — the one case where doing nothing is right.
        int bandUnit = inferUnitFromSetpoint(current);
        if (bandUnit == BydVehicleData.UNAVAILABLE) {
            logger.warn("stepAcTemperature: setpoint " + current + " matches no known dial band — refusing");
            return BydVehicleData.UNAVAILABLE;
        }
        int reportedUnit = readTempUnitNow();
        if (reportedUnit != BydVehicleData.UNAVAILABLE
                && (reportedUnit == TEMP_UNIT_FAHRENHEIT) != (bandUnit == TEMP_UNIT_FAHRENHEIT)) {
            logger.warn("stepAcTemperature: unit disagreement — getTemperatureUnit()=" + reportedUnit
                    + " but setpoint " + current + " is in the "
                    + (bandUnit == TEMP_UNIT_FAHRENHEIT ? "Fahrenheit" : "Celsius")
                    + " band; refusing rather than guessing the scale");
            return BydVehicleData.UNAVAILABLE;
        }
        int effectiveUnit = bandUnit;
        int target = clampSetpoint(current + delta, effectiveUnit);
        if (target == current) {
            logger.info("stepAcTemperature: already at limit (" + current + ") — no write");
            return current;
        }
        if (!setAcTemperatureRaw(zone, target, effectiveUnit)) return BydVehicleData.UNAVAILABLE;
        logger.info("stepAcTemperature: " + current + " -> " + target + " (delta " + delta
                + ", unit " + effectiveUnit + ")");
        return target;
    }

    public boolean setAcFanLevel(int level) {
        try {
            if (level < 1 || level > 7) return false;
            // Primary: named SDK method acDevice.setAcWindLevel(0, level).
            Object result = BydDeviceHelper.callMethod(acDevice, "setAcWindLevel", 0, level);
            if (result instanceof Integer && ((Integer) result).intValue() == 0) return true;

            // Fallback: on some DiLink 3.0 firmware setAcWindLevel is a no-op
            // (returns null / non-zero). The generic feature write
            // set(1000, AC_WIND_LEVEL_SET, level) drives the fan directly and is
            // verified to work on Dolphin firmware.
            // Only reached when the named path did NOT report success, so the
            // path that already works on other firmware is left untouched.
            logger.debug("setAcWindLevel named path returned " + result + "; trying generic feature write");
            return BydDeviceHelper.sendSetCommand(acDevice, BydFeatureIds.AC_WIND_LEVEL_SET, level);
        } catch (Exception e) {
            logger.debug("setAcFanLevel failed: " + e.getMessage());
            return false;
        }
    }

    /**
     * Live fan level (0..7), or {@link BydVehicleData#UNAVAILABLE} on a miss. Read fresh rather
     * than from the snapshot for the same reason as {@link #readAcSetpointNow}: a step built on a
     * stale level moves the fan to somewhere the user never was. 0 (fan stopped) is returned as 0
     * so the caller can tell "off" from "unreadable"; both refuse a step.
     */
    public int readAcFanLevelNow() {
        if (isDiLink5BridgeConsumer()) {
            BydVehicleData bridge = diLink5AutomationFallback();
            int fallback = bridge == null ? BydVehicleData.UNAVAILABLE : bridge.acFanLevel;
            return fallback >= 0 && fallback <= AC_FAN_LEVEL_MAX ? fallback : BydVehicleData.UNAVAILABLE;
        }
        if (acDevice != null) {
            try {
                Object val = BydDeviceHelper.callGetter(acDevice, "getAcWindLevel");
                if (val instanceof Number) {
                    int raw = ((Number) val).intValue();
                    if (raw >= 0 && raw <= AC_FAN_LEVEL_MAX) return raw;
                }
            } catch (Throwable t) {
                logger.debug("readAcFanLevelNow error: " + t.getMessage());
            }
        }
        BydVehicleData bridge = diLink5AutomationFallback();
        int fallback = bridge == null ? BydVehicleData.UNAVAILABLE : bridge.acFanLevel;
        return fallback >= 0 && fallback <= AC_FAN_LEVEL_MAX ? fallback : BydVehicleData.UNAVAILABLE;
    }

    /**
     * Target level for a relative fan step, or {@link BydVehicleData#UNAVAILABLE} when [current]
     * is not a running fan (0 = stopped, or unreadable). Clamped to 1..7: "slower" at 1 stays at
     * 1 rather than switching the fan off, and "faster" at 7 stays at 7.
     */
    static int nextAcFanLevel(int current, int delta) {
        if (current < AC_FAN_LEVEL_MIN || current > AC_FAN_LEVEL_MAX) return BydVehicleData.UNAVAILABLE;
        long target = (long) current + delta;
        return (int) Math.max(AC_FAN_LEVEL_MIN, Math.min(AC_FAN_LEVEL_MAX, target));
    }

    /**
     * Relative fan step: read the AC power state and the level, add [delta], clamp to 1..7,
     * write through {@link #setAcFanLevel} (named SDK path, then the DiLink 3.0 generic feature
     * write). Local HAL only — never a cloud command. Returns the new level, or
     * {@link BydVehicleData#UNAVAILABLE} when the AC is off/unreadable, the level couldn't be
     * read, or the write failed.
     *
     * <p>Refuses while the AC is off: a fan write can switch the climate on, and a key press
     * meant as "a bit more air" must not start the AC. Already at the end of the range is a
     * SUCCESS with the unchanged level and no write (pressing "slower" at 1 is a no-op, like the
     * temperature step at its limit).
     */
    public int stepAcFanLevel(int delta) {
        return stepAcFanLevel(delta, this::readAcPowerNow, this::readAcFanLevelNow,
                this::setAcFanLevel);
    }

    /** Testable core of {@link #stepAcFanLevel(int)}; the suppliers stand in for the HAL. */
    static int stepAcFanLevel(int delta, java.util.function.IntSupplier acPower,
            java.util.function.IntSupplier fanLevel, java.util.function.IntPredicate write) {
        int power = acPower.getAsInt();
        if (power != 1) {
            logger.warn("stepAcFanLevel: AC is not on (state " + power + ") — refusing to step");
            return BydVehicleData.UNAVAILABLE;
        }
        int current = fanLevel.getAsInt();
        int target = nextAcFanLevel(current, delta);
        if (target == BydVehicleData.UNAVAILABLE) {
            logger.warn("stepAcFanLevel: fan level " + current + " is not a running fan — refusing to step");
            return BydVehicleData.UNAVAILABLE;
        }
        if (target == current) {
            logger.info("stepAcFanLevel: already at limit (" + current + ") — no write");
            return current;
        }
        if (!write.test(target)) return BydVehicleData.UNAVAILABLE;
        logger.info("stepAcFanLevel: " + current + " -> " + target + " (delta " + delta + ")");
        return target;
    }

    public boolean setAcWindMode(int mode) {
        try {
            // SDK method: acDevice.setAcWindMode(0, mode)
            Object result = BydDeviceHelper.callMethod(acDevice, "setAcWindMode", 0, mode);
            return result instanceof Integer && ((Integer) result).intValue() == 0;
        } catch (Exception e) {
            logger.debug("setAcWindMode failed: " + e.getMessage());
            return false;
        }
    }

    public boolean setFrontDefrost(boolean on) {
        return setDefrostFeature(BydFeatureIds.AC_DEFROST_FRONT_SET, on, "front");
    }

    public boolean setRearDefrost(boolean on) {
        return setDefrostFeature(BydFeatureIds.AC_DEFROST_REAR_SET, on, "rear");
    }

    /**
     * Write a defrost feature id, trying each accepted encoding until one lands — mirroring
     * the OEM vehicle-control app, which sends the preferred value first then a fallback ({@code
     * enable → 1 then 2}; {@code disable → 0 then 2}). Some trims accept only one of the
     * encodings, so a single fixed value silently missed. sendSetCommand success = code >= 0.
     */
    private boolean setDefrostFeature(int featureId, boolean on, String label) {
        int[] candidates = on ? new int[]{1, 2} : new int[]{0, 2};
        try {
            for (int v : candidates) {
                if (BydDeviceHelper.sendSetCommand(acDevice, featureId, v)) {
                    logger.info("set_" + label + "_defrost(" + on + ") accepted value=" + v);
                    return true;
                }
            }
            logger.info("set_" + label + "_defrost(" + on + ") refused all encodings");
        } catch (Exception e) {
            logger.debug("set_" + label + "_defrost failed: " + e.getMessage());
        }
        return false;
    }

    public boolean setAcCycleMode(int mode) {
        try {
            return BydDeviceHelper.sendSetCommand(acDevice, BydFeatureIds.AC_CYCLE_MODE_SET, mode);
        } catch (Exception e) {
            logger.debug("setAcCycleMode failed: " + e.getMessage());
            return false;
        }
    }

    /**
     * AC auto mode on/off.
     *
     * <p>Older platforms may publish a single {@code Ac.AUTO_MODE_SET} id. DiLink 3.0 instead
     * requires {@code AC_CTRL_MODE_SET} and {@code AC_CTRL_SOURCE_SET} in one batch, so the
     * legacy write is attempted only when the runtime framework actually resolves it.
     */
    public boolean setAcAutoMode(boolean on) {
        try {
            if (BydFeatureIds.isResolved(BydFeatureIds.AC_AUTO_MODE_SET)) {
                if (on) {
                    if (BydDeviceHelper.sendSetCommand(
                            acDevice, BydFeatureIds.AC_AUTO_MODE_SET, 1)) {
                        return true;
                    }
                } else {
                    // Older SDKs use either 0 or 2 for the manual/off state.
                    if (BydDeviceHelper.sendSetCommand(
                            acDevice, BydFeatureIds.AC_AUTO_MODE_SET, 0)) {
                        return true;
                    }
                    if (BydDeviceHelper.sendSetCommand(
                            acDevice, BydFeatureIds.AC_AUTO_MODE_SET, 2)) {
                        return true;
                    }
                }
                logger.debug(
                        "setAcAutoMode: legacy id write failed, trying control-mode pair");
            }

            int result = BydDeviceHelper.callSetBatch(
                    acDevice,
                    new int[] {
                            BydFeatureIds.AC_CTRL_MODE_SET,
                            BydFeatureIds.AC_CTRL_SOURCE_SET
                    },
                    new int[] {
                            on ? AC_CTRLMODE_AUTO : AC_CTRLMODE_MANUAL,
                            AC_CTRL_SOURCE_UI_KEY
                    });
            if (result >= 0) return true;
            logger.debug("setAcAutoMode: control-mode pair returned " + result);
            return false;
        } catch (Exception e) {
            logger.debug("setAcAutoMode failed: " + e.getMessage());
            return false;
        }
    }

    /** OEM temperature-zone control: SYNC links passenger to driver (mode 0); off restores separate control (mode 1). */
    public boolean setAcTemperatureSync(boolean synced) {
        Object result = BydDeviceHelper.callMethod(
                acDevice, "setAcTemperatureControlMode", 1, synced ? 0 : 1);
        return result instanceof Integer
                && isSdkWriteSuccess(acDevice, result, "setAcTemperatureControlMode");
    }

    /**
     * Air-intake mode on the AC cycle axis: {@code recirculate=true} → RECIRCULATION (cabin
     * air recycled), false → FRESH_AIR (outside air drawn in). Raw values match the OEM
     * enum verified against the reference SDK (FRESH_AIR=0 / RECIRCULATION=1) written via
     * the AC device's {@code AC_CYCLE_MODE_SET} feature-id — the same axis we already READ
     * as {@code getAcCycleMode} in collectAc.
     */
    public boolean setAcRecirculation(boolean recirculate) {
        try {
            return BydDeviceHelper.sendSetCommand(acDevice, BydFeatureIds.AC_CYCLE_MODE_SET,
                    recirculate ? 1 : 0);
        } catch (Exception e) {
            logger.debug("setAcRecirculation failed: " + e.getMessage());
            return false;
        }
    }

    /**
     * Fan-only (ventilation, no compressor) mode on/off. Named-method on acDevice —
     * setAcVentilationState(int); try the 1-arg form, then the 2-arg (0, state) form
     * the OEM SDK also exposes. value = enabled?1:0. Success = Integer result == 0.
     */
    public boolean setFanOnlyMode(boolean on) {
        int state = on ? 1 : 0;
        try {
            Object r = BydDeviceHelper.callMethod(acDevice, "setAcVentilationState", state);
            if (r instanceof Integer && ((Integer) r).intValue() == 0) return true;
        } catch (Exception e) {
            logger.debug("setFanOnlyMode(1-arg) failed: " + e.getMessage());
        }
        try {
            Object r = BydDeviceHelper.callMethod(acDevice, "setAcVentilationState", 0, state);
            return r instanceof Integer && ((Integer) r).intValue() == 0;
        } catch (Exception e) {
            logger.debug("setFanOnlyMode(2-arg) failed: " + e.getMessage());
            return false;
        }
    }

    /**
     * Steering-wheel heating on/off. Named-method on settingDevice —
     * setSteeringWheelHeatingState(int state), value on=2 / off=1 (per the OEM enum).
     * Treat a null or negative/sentinel (-2147482648) result as failure.
     */
    public boolean setSteeringWheelHeating(boolean on) {
        try {
            Object r = BydDeviceHelper.callMethod(settingDevice, "setSteeringWheelHeatingState", on ? 2 : 1);
            if (r instanceof Integer) {
                int v = ((Integer) r).intValue();
                return v >= 0 && v != -2147482648;
            }
            return r != null;
        } catch (Exception e) {
            logger.debug("setSteeringWheelHeating failed: " + e.getMessage());
            return false;
        }
    }

    /**
     * Smart welcome-light on/off. Named-method on settingDevice —
     * setSmartWelcomeLightState(int), value on=1 / off=2. Success = Integer result >= 0.
     */
    public boolean setWelcomeLight(boolean on) {
        try {
            Object r = BydDeviceHelper.callMethod(settingDevice, "setSmartWelcomeLightState", on ? 1 : 2);
            if (r instanceof Integer) return ((Integer) r).intValue() >= 0;
            return r != null;
        } catch (Exception e) {
            logger.debug("setWelcomeLight failed: " + e.getMessage());
            return false;
        }
    }

    /**
     * Headlight (headlamp) level / height. Named-method on settingDevice —
     * setHeadlampLevel(int), clamped 1..11 (the reference coerces into that band).
     * Success = Integer result >= 0.
     */
    public boolean setHeadlightLevel(int level) {
        int clamped = Math.max(1, Math.min(11, level));
        try {
            Object r = BydDeviceHelper.callMethod(settingDevice, "setHeadlampLevel", clamped);
            if (r instanceof Integer) return ((Integer) r).intValue() >= 0;
            return r != null;
        } catch (Exception e) {
            logger.debug("setHeadlightLevel failed: " + e.getMessage());
            return false;
        }
    }

    /**
     * Set the OEM exterior-light selector through the instrument HAL.
     *
     * <p>This is deliberately separate from {@link #setDayTimeLight(boolean)} and
     * {@link #setHeadlightLevel(int)}: the instrument controller writes
     * {@code INSTRUMENT_HEADLIGHT_CONTROL_SET} on {@code BYDAutoInstrumentDevice}, with the
     * exact 1..4 selector domain above. The router applies the OEM Park-only safety rule to
     * {@link #HEADLIGHT_MODE_OFF}; the other modes restore or increase exterior lighting and
     * remain available while driving.
     */
    public boolean setHeadlightMode(int mode) {
        if (!isValidHeadlightMode(mode)) {
            logger.warn("setHeadlightMode: invalid mode " + mode);
            return false;
        }
        if (instrumentDevice == null) {
            logger.warn("setHeadlightMode: instrumentDevice unavailable");
            return false;
        }
        if (mode == HEADLIGHT_MODE_OFF
                && drivingSafetyBlocked(DrivingSafetyGuard.GUARD_HEADLIGHT_OFF)) {
            return false;
        }
        try {
            if (isDiLink5Vehicle()) {
                Object result = BydDeviceHelper.callMethod(
                        instrumentDevice, "setHeadlightControlMode", mode);
                if (result instanceof Number
                        && ((Number) result).intValue() == 0) {
                    return true;
                }
            }
            return BydDeviceHelper.sendSetCommand(
                    instrumentDevice, BydFeatureIds.INSTRUMENT_HEADLIGHT_CONTROL_SET, mode);
        } catch (Exception e) {
            logger.debug("setHeadlightMode failed: " + e.getMessage());
            return false;
        }
    }

    /**
     * Read the OEM exterior-light selector feedback, or {@link BydVehicleData#UNAVAILABLE}.
     */
    public int readHeadlightModeNow() {
        if (instrumentDevice == null) return BydVehicleData.UNAVAILABLE;
        try {
            if (isDiLink5Vehicle()) {
                Object value = BydDeviceHelper.callGetter(
                        instrumentDevice, "getHeadlightControlMode");
                if (value instanceof Number) {
                    int mode = ((Number) value).intValue();
                    if (isValidHeadlightMode(mode)) return mode;
                }
            }
            Object value = BydDeviceHelper.callGet(
                    instrumentDevice,
                    BydFeatureIds.INSTRUMENT_HEADLIGHT_CONTROL_FEEDBACK,
                    Integer.TYPE);
            int mode = BydDeviceHelper.getIntValue(value);
            return isValidHeadlightMode(mode) ? mode : BydVehicleData.UNAVAILABLE;
        } catch (Exception e) {
            logger.debug("readHeadlightModeNow failed: " + e.getMessage());
            return BydVehicleData.UNAVAILABLE;
        }
    }

    private static boolean isValidHeadlightMode(int mode) {
        return mode >= HEADLIGHT_MODE_OFF && mode <= HEADLIGHT_MODE_LOW_BEAM;
    }

    /**
     * Interior cabin / reading light on/off. PARITY with the OEM vehicle-control app's
     * turnInsideLightsOn/Off, which uses a TWO-TIER ladder — we previously only had the
     * second tier, so on a trim where the bodywork feature-id write silently no-ops the
     * cabin light never changed.
     *
     * <p>Tier 1 (PREFERRED, matches OEM vehicle-control app): the named method {@code turnOffInsideLight(int)}
     * on the SETTING device. Note the counter-intuitive name + inverted argument the OEM
     * uses: {@code turnOffInsideLight(2)} turns the light ON, {@code turnOffInsideLight(1)}
     * turns it OFF (OEM vehicle-control app: "Inside lights ON via turnOffInsideLight(state=2)").
     *
     * <p>Tier 2 (FALLBACK): the feature-id write {@code Body.INSIDE_LIGHT_STATE_SET} on the
     * BODYWORK device, value on=1 / off=2 (the original path). Reached only if the named
     * method is absent or fails.
     */
    public boolean setReadingLight(boolean on) {
        // Tier 1 — settingDevice.turnOffInsideLight(on ? 2 : 1). callMethod returns null if
        // the method is absent (→ fall through to the feature-id write); a non-negative
        // Integer / any non-null return counts as accepted (same convention as the other
        // named setting writes, e.g. setWelcomeLight).
        try {
            Object r = BydDeviceHelper.callMethod(settingDevice, "turnOffInsideLight", on ? 2 : 1);
            if (r != null) {
                boolean ok = !(r instanceof Integer) || ((Integer) r).intValue() >= 0;
                if (ok) {
                    logger.info("setReadingLight(" + on + ") via turnOffInsideLight(" + (on ? 2 : 1) + ")");
                    return true;
                }
            }
        } catch (Exception e) {
            logger.debug("turnOffInsideLight failed, trying feature-id: " + e.getMessage());
        }
        // Tier 2 — feature-id write on bodyworkDevice (on=1 / off=2).
        try {
            return BydDeviceHelper.sendSetCommand(bodyworkDevice, BydFeatureIds.BODY_INSIDE_LIGHT_STATE_SET, on ? 1 : 2);
        } catch (Exception e) {
            logger.debug("setReadingLight fallback failed: " + e.getMessage());
            return false;
        }
    }

    /**
     * Ambient-light music mode on/off (ambient lights pulse to audio). Feature-id path
     * (Body.ATMOSPHERE_LIGHT_MUSIC_EXECUTE) on bodyworkDevice, value on=1 / off=2.
     */
    public boolean setAmbientMusicMode(boolean on) {
        try {
            return BydDeviceHelper.sendSetCommand(bodyworkDevice, BydFeatureIds.BODY_ATMOSPHERE_LIGHT_MUSIC, on ? 1 : 2);
        } catch (Exception e) {
            logger.debug("setAmbientMusicMode failed: " + e.getMessage());
            return false;
        }
    }

    // --- Windows ---
    public boolean setSunWindowCommand(int area, int command) {
        try {
            // area: 5=Sunroof, 6=Sunshade
            if (area < 5 || area > 6) return false;
            // incoming command: 1=open, 2=close, 3=stop, 4=half, (5=breath only for sunroof)
            // Remap to these values to match windows (3 and 4 are swapped)
            // SDK command: 1=open, 2=close, 3=half, 4=stop, (5=breath only for sunroof)
            int voiceCommand = sunWindowVoiceCommand(command);
            if (voiceCommand < 0) return false;
            // SDK method: bodyworkDevice.voiceCtlMoonRoof(cmd) or bodyworkDevice.voiceCtlSunshadePanel(cmd)
            String cmd = area == 5 ? "voiceCtlMoonRoof" : "voiceCtlSunshadePanel";
            Object result = BydDeviceHelper.callMethod(bodyworkDevice, cmd, voiceCommand);
            boolean ok = result instanceof Integer && ((Integer) result).intValue() == 0;
            // Log the ACTUAL HAL return at info level so the field-reported "sunroof is
            // hit and miss" is diagnosable: distinguishes a rejected write (non-zero /
            // non-Integer result) from an accepted-but-ineffective one (returns 0 yet the
            // roof doesn't move). voiceCtl* is a momentary command with no confirmed
            // success contract on this firmware, so we surface the raw result rather than
            // guessing a retry that could double-actuate a moving roof.
            logger.info("setSunWindow " + (area == 5 ? "Sunroof" : "Sunshade")
                    + " cmd=" + command + " via " + cmd + "(" + voiceCommand + ")"
                    + " -> result=" + result + " (ok=" + ok + ")");
            return ok;
        } catch (Exception e) {
            logger.warn("Set " + (area == 5 ? "Sunroof" : "Sunshade") +  " failed: " + e.getMessage());
            return false;
        }
    }

    static int sunWindowVoiceCommand(int command) {
        if (command < 1 || command > 5) return -1;
        return command == 3 ? 4 : command == 4 ? 3 : command;
    }

    private boolean writeSideWindowCommands(
            int lf, int rf, int lr, int rr, String reason) {
        Object result;
        synchronized (sideWindowHalCommandLock) {
            result = BydDeviceHelper.callMethod(
                    bodyworkDevice, "setAllWindowState", lf, rf, lr, rr);
        }
        boolean accepted =
                result instanceof Integer && ((Integer) result).intValue() == 0;
        logger.info("setAllWindowState reason=" + reason
                + " commands=[LF=" + lf
                + ", RF=" + rf
                + ", LR=" + lr
                + ", RR=" + rr
                + "] result=" + result
                + (accepted ? " ACCEPTED" : " REFUSED"));
        return accepted;
    }

    private boolean writeSideWindowCommandsWithRetry(
            int[] commands, int attempts, long retryDelayMs, String reason) {
        if (commands == null || commands.length < 4) return false;
        boolean wasInterrupted = Thread.interrupted();
        try {
            for (int attempt = 1; attempt <= attempts; attempt++) {
                if (writeSideWindowCommands(
                        commands[0], commands[1], commands[2], commands[3],
                        reason + " attempt=" + attempt + "/" + attempts)) {
                    return true;
                }
                if (attempt < attempts && retryDelayMs > 0L) {
                    java.util.concurrent.locks.LockSupport.parkNanos(
                            java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(
                                    retryDelayMs));
                }
            }
            return false;
        } finally {
            if (wasInterrupted) Thread.currentThread().interrupt();
        }
    }

    private boolean stopAllSideWindowsReliably(String reason) {
        return writeSideWindowCommandsWithRetry(
                new int[] {3, 3, 3, 3}, 4, 60L, reason);
    }

    private boolean writeSingleSideWindowCommand(
            int area, int command, String reason) {
        if (area < 1 || area > 4) return false;
        return writeSideWindowCommands(
                area == 1 ? command : 0,
                area == 2 ? command : 0,
                area == 3 ? command : 0,
                area == 4 ? command : 0,
                reason);
    }

    private boolean stopWindowAreaRaw(int area, String reason) {
        if (area >= 1 && area <= 4) {
            return writeSingleSideWindowCommand(area, 3, reason);
        }
        if (area >= 5 && area <= 6) {
            return setSunWindowCommand(area, 3);
        }
        return false;
    }

    public boolean setWindowCommand(int area, int command) {
        try {
            // area: 1=LF, 2=RF, 3=LR, 4=RR, 5=Sunroof, 6=Sunshade
            // command: 1=open, 2=close, 3=stop, 4=half, 5=breath
            // Sunshade and Sunroof have different command for set
            if (area >= 5 && area <= 6) {
                synchronized (sideWindowMotionLifecycleLock) {
                    if (!cancelSingleWindowMotion(
                            area - 1,
                            "area-" + area + "-command-" + command)) {
                        return false;
                    }
                    return setSunWindowCommand(area, command);
                }
            }
            if (area < 1 || area > 4) return false;
            synchronized (sideWindowMotionLifecycleLock) {
                if (!cancelAllSideWindowBatchMotion(
                        "area-" + area + "-command-" + command)) {
                    return false;
                }
                if (!cancelSingleWindowMotion(
                        area - 1, "area-" + area + "-command-" + command)) {
                    return false;
                }
                // SDK method: bodyworkDevice.setAllWindowState(lf, rf, lr, rr).
                // Only the target area gets the command; the other slots get 0.
                return writeSingleSideWindowCommand(
                        area, command,
                        "area-" + area + "-command-" + command);
            }
        } catch (Exception e) {
            logger.debug("setWindowCommand failed: " + e.getMessage());
            return false;
        }
    }

    public boolean setAllWindowsCommand(int command) {
        // Bound here as well as at the HTTP edge: MQTT and the keymap build the command directly,
        // and 0 is the HAL's "no command for this area" filler — a silent no-op that returns 0 and
        // so reads as success. Anything outside 1..3 is undefined for a 4-window write.
        if (command < 1 || command > 3) {
            logger.warn("setAllWindowsCommand: refusing out-of-domain command " + command
                    + " (1=open, 2=close, 3=stop)");
            return false;
        }
        try {
            synchronized (sideWindowMotionLifecycleLock) {
                if (!cancelAndStopSideWindowMotions()) return false;
                // command: 1=open, 2=close, 3=stop
                // SDK method: bodyworkDevice.setAllWindowState(cmd, cmd, cmd, cmd)
                return writeSideWindowCommands(
                        command, command, command, command,
                        "all-command-" + command);
            }
        } catch (Exception e) {
            logger.debug("setAllWindowsCommand failed: " + e.getMessage());
            return false;
        }
    }

    private synchronized java.util.concurrent.ThreadPoolExecutor getWindowExecutor(int areaIdx) {
        java.util.concurrent.ThreadPoolExecutor ex = windowExecutors[areaIdx];
        if (ex == null) {
            ex = new java.util.concurrent.ThreadPoolExecutor(
                    1,
                    1,
                    0L,
                    java.util.concurrent.TimeUnit.MILLISECONDS,
                    new java.util.concurrent.ArrayBlockingQueue<>(1),
                    r -> {
                        Thread t = new Thread(r, "WinMove-" + (areaIdx + 1));
                        t.setDaemon(true);
                        return t;
                    },
                    new java.util.concurrent.ThreadPoolExecutor.AbortPolicy());
            windowExecutors[areaIdx] = ex;
        }
        return ex;
    }

    private synchronized java.util.concurrent.ThreadPoolExecutor
            getAllSideWindowExecutor() {
        if (allSideWindowExecutor == null) {
            allSideWindowExecutor = new java.util.concurrent.ThreadPoolExecutor(
                    1,
                    1,
                    0L,
                    java.util.concurrent.TimeUnit.MILLISECONDS,
                    new java.util.concurrent.ArrayBlockingQueue<>(1),
                    r -> {
                        Thread t = new Thread(r, "WinMove-All");
                        t.setDaemon(true);
                        return t;
                    },
                    new java.util.concurrent.ThreadPoolExecutor.AbortPolicy());
        }
        return allSideWindowExecutor;
    }

    int readWindowPercent(int area) {
        try {
            Object wp = BydDeviceHelper.callGetter(bodyworkDevice, "getWindowOpenPercent", area);
            if (wp instanceof Number) {
                int pct = ((Number) wp).intValue();
                // Only 0..100 is a position. Returning a rail (65535/65534) or any out-of-domain
                // value verbatim would be read as a real reading by every caller: the closed-loop
                // task would compute its direction from it and the "already at target" test could
                // short-circuit, while the UI would render it as a window position.
                if (pct >= 0 && pct <= 100) return pct;
            }
        } catch (Exception ignored) {}
        return -1;
    }

    static boolean hasCompleteSideWindowPositionFeedback(int[] positions) {
        if (positions == null || positions.length < 4) return false;
        for (int i = 0; i < 4; i++) {
            if (positions[i] < 0 || positions[i] > 100) return false;
        }
        return true;
    }

    static int sideWindowCommandTowardTarget(
            int currentPercent, int targetPercent, int tolerance) {
        if (currentPercent < 0 || currentPercent > 100
                || targetPercent < 0 || targetPercent > 100
                || tolerance < 0) {
            return -1;
        }
        if (Math.abs(currentPercent - targetPercent) <= tolerance) return 0;
        return targetPercent > currentPercent ? 1 : 2;
    }

    static int[] planSideWindowCommands(
            int[] positions, int targetPercent, int tolerance) {
        if (!hasCompleteSideWindowPositionFeedback(positions)
                || targetPercent < 0 || targetPercent > 100
                || tolerance < 0) {
            return null;
        }
        int[] commands = new int[4];
        for (int i = 0; i < commands.length; i++) {
            commands[i] = sideWindowCommandTowardTarget(
                    positions[i], targetPercent, tolerance);
        }
        return commands;
    }

    static boolean hasReachedSideWindowTarget(
            int currentPercent, int targetPercent, int direction, int tolerance) {
        if (currentPercent < 0 || currentPercent > 100
                || targetPercent < 0 || targetPercent > 100
                || tolerance < 0) {
            return false;
        }
        if (direction == 1) {
            return currentPercent >= targetPercent - tolerance;
        }
        if (direction == 2) {
            return currentPercent <= targetPercent + tolerance;
        }
        return Math.abs(currentPercent - targetPercent) <= tolerance;
    }

    /**
     * Move all four side windows to the same intermediate position.
     *
     * <p>Intermediate positioning is safe only when every side window has
     * percentage readback. The method therefore preflights all four and then
     * uses one controller for the shared four-slot HAL transaction. Starting
     * four per-window workers races setAllWindowState against itself: one
     * command can be rejected as BUSY while another pane's STOP is lost.
     */
    public boolean moveAllSideWindowsToPercent(int targetPercent) {
        synchronized (sideWindowMotionLifecycleLock) {
            return moveAllSideWindowsToPercentLocked(targetPercent);
        }
    }

    private boolean moveAllSideWindowsToPercentLocked(int targetPercent) {
        if (targetPercent < 0 || targetPercent > 100) return false;
        final long requestDeadline =
                VehicleActuatorBridge.currentDiLink5RequestDeadline();
        if (VehicleActuatorBridge.isDiLink5RequestExpired(requestDeadline)) {
            return false;
        }

        if (!cancelAndStopSideWindowMotions()) return false;

        int[] initial = new int[4];
        for (int area = 1; area <= 4; area++) {
            initial[area - 1] = readWindowPercent(area);
        }
        if (!hasCompleteSideWindowPositionFeedback(initial)) {
            logger.warn("All-window target " + targetPercent
                    + "% refused: incomplete LF/RF/LR/RR percentage feedback "
                    + java.util.Arrays.toString(initial));
            return false;
        }

        final int tolerance =
                (targetPercent == 0 || targetPercent == 100) ? 0 : 2;
        int[] planned = planSideWindowCommands(
                initial, targetPercent, tolerance);
        if (planned == null) return false;
        boolean needsMotion = false;
        for (int command : planned) {
            if (command != 0) {
                needsMotion = true;
                break;
            }
        }
        if (!needsMotion) {
            logger.info("All-window target " + targetPercent
                    + "% already satisfied at "
                    + java.util.Arrays.toString(initial));
            return true;
        }

        java.util.concurrent.ThreadPoolExecutor executor =
                getAllSideWindowExecutor();
        executor.getQueue().clear();
        executor.purge();
        Runnable task = () -> runAllSideWindowsToPercent(
                targetPercent, tolerance, initial, requestDeadline);
        try {
            allSideWindowMotionTask = executor.submit(task);
            return true;
        } catch (java.util.concurrent.RejectedExecutionException busy) {
            logger.warn("All-window target " + targetPercent
                    + "% could not be queued");
            stopAllSideWindowsReliably("all-target-queue-rejected");
            return false;
        }
    }

    private void runAllSideWindowsToPercent(
            int targetPercent,
            int tolerance,
            int[] preflightPositions,
            long requestDeadline) {
        final long pollIntervalMs = 75L;
        final long maxRunMs = 8_000L;
        final long stallWindowMs = 1_500L;
        int[] positions = preflightPositions.clone();
        int[] fresh = new int[4];
        for (int area = 1; area <= 4; area++) {
            fresh[area - 1] = readWindowPercent(area);
        }
        if (hasCompleteSideWindowPositionFeedback(fresh)) {
            positions = fresh;
        }

        int[] directions = planSideWindowCommands(
                positions, targetPercent, tolerance);
        if (directions == null) {
            logger.warn("All-window target " + targetPercent
                    + "% aborted before start: invalid positions "
                    + java.util.Arrays.toString(positions));
            return;
        }

        boolean[] active = new boolean[4];
        int activeCount = 0;
        for (int i = 0; i < active.length; i++) {
            active[i] = directions[i] == 1 || directions[i] == 2;
            if (active[i]) activeCount++;
        }
        if (activeCount == 0) return;

        if (!writeSideWindowCommandsWithRetry(
                directions, 3, 80L, "all-target-" + targetPercent + "-start")) {
            logger.warn("All-window target " + targetPercent
                    + "% start was rejected — stopping all");
            stopAllSideWindowsReliably("all-target-start-rejected");
            return;
        }

        logger.info("All-window target " + targetPercent
                + "% started positions=" + java.util.Arrays.toString(positions)
                + " commands=" + java.util.Arrays.toString(directions));

        long startMs = System.currentTimeMillis();
        long[] lastProgressMs = new long[] {
                startMs, startMs, startMs, startMs
        };
        int[] lastSeen = positions.clone();
        int[] missingReadStreak = new int[4];
        boolean mustStop = true;

        try {
            while (!Thread.currentThread().isInterrupted() && activeCount > 0) {
                try {
                    Thread.sleep(pollIntervalMs);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }

                if (VehicleActuatorBridge.isDiLink5RequestExpired(
                        requestDeadline)) {
                    logger.warn("All-window target " + targetPercent
                            + "% request deadline expired — stopping all");
                    break;
                }

                long nowMs = System.currentTimeMillis();
                int[] stopCommands = new int[4];
                boolean unsafeFeedbackLoss = false;
                boolean anyStop = false;

                for (int i = 0; i < active.length; i++) {
                    if (!active[i]) continue;
                    int now = readWindowPercent(i + 1);
                    if (now < 0) {
                        if (++missingReadStreak[i] >= 3) {
                            unsafeFeedbackLoss = true;
                            logger.warn("All-window target " + targetPercent
                                    + "% lost feedback for area " + (i + 1));
                        }
                        continue;
                    }
                    missingReadStreak[i] = 0;
                    positions[i] = now;

                    if (hasReachedSideWindowTarget(
                            now, targetPercent, directions[i], tolerance)) {
                        stopCommands[i] = 3;
                        anyStop = true;
                        continue;
                    }

                    if (Math.abs(now - lastSeen[i]) >= 1) {
                        lastSeen[i] = now;
                        lastProgressMs[i] = nowMs;
                    } else if (nowMs - lastProgressMs[i] > stallWindowMs) {
                        stopCommands[i] = 3;
                        anyStop = true;
                        logger.warn("All-window target " + targetPercent
                                + "% area " + (i + 1)
                                + " stalled at " + now + "%");
                    }
                }

                if (unsafeFeedbackLoss) {
                    logger.warn("All-window target " + targetPercent
                            + "% aborted at "
                            + java.util.Arrays.toString(positions)
                            + " because feedback became incomplete");
                    return;
                }

                if (anyStop) {
                    if (!writeSideWindowCommandsWithRetry(
                            stopCommands, 3, 50L,
                            "all-target-" + targetPercent + "-stop")) {
                        logger.warn("All-window target " + targetPercent
                                + "% could not stop selected panes — "
                                + "emergency stopping all");
                        return;
                    }
                    for (int i = 0; i < active.length; i++) {
                        if (stopCommands[i] == 3 && active[i]) {
                            active[i] = false;
                            activeCount--;
                            logger.info("All-window target " + targetPercent
                                    + "% stopped area " + (i + 1)
                                    + " at " + positions[i] + "%");
                        }
                    }
                }

                if (nowMs - startMs > maxRunMs) {
                    logger.warn("All-window target " + targetPercent
                            + "% timed out at "
                            + java.util.Arrays.toString(positions));
                    break;
                }
            }

            if (activeCount == 0) {
                // Even accepted per-slot STOP writes deserve one final grouped
                // STOP. It is cheap, leaves no pane moving, and protects
                // against firmware that acknowledges a sparse vector without
                // applying one of its slots.
                if (!stopAllSideWindowsReliably(
                        "all-target-" + targetPercent + "-complete-stop")) {
                    logger.warn("All-window target " + targetPercent
                            + "% final grouped stop was rejected");
                    return;
                }
                mustStop = false;
                java.util.concurrent.locks.LockSupport.parkNanos(
                        java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(
                                150L));
                int[] finals = new int[4];
                for (int area = 1; area <= 4; area++) {
                    finals[area - 1] = readWindowPercent(area);
                }
                logger.info("All-window target " + targetPercent
                        + "% complete final="
                        + java.util.Arrays.toString(finals));
            }
        } finally {
            if (mustStop) {
                stopAllSideWindowsReliably(
                        "all-target-" + targetPercent + "-final-safety-stop");
            }
        }
    }

    private boolean cancelAllSideWindowBatchMotion(String supersedingReason) {
        java.util.concurrent.Future<?> task = allSideWindowMotionTask;
        if (task == null || task.isDone()) return true;

        task.cancel(true);
        java.util.concurrent.ThreadPoolExecutor executor =
                allSideWindowExecutor;
        if (executor == null) {
            stopAllSideWindowsReliably(
                    "batch-cancel-no-executor-" + supersedingReason);
            return false;
        }
        executor.getQueue().clear();
        executor.purge();

        java.util.concurrent.Future<?> barrier;
        try {
            barrier = executor.submit(() -> {});
        } catch (java.util.concurrent.RejectedExecutionException rejected) {
            stopAllSideWindowsReliably(
                    "batch-cancel-barrier-rejected-" + supersedingReason);
            return false;
        }
        try {
            barrier.get(1_500L, java.util.concurrent.TimeUnit.MILLISECONDS);
            return true;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            stopAllSideWindowsReliably(
                    "batch-cancel-interrupted-" + supersedingReason);
            return false;
        } catch (Exception incomplete) {
            logger.warn("All-window motion did not quiesce before "
                    + supersedingReason + ": "
                    + incomplete.getClass().getSimpleName());
            stopAllSideWindowsReliably(
                    "batch-cancel-incomplete-" + supersedingReason);
            return false;
        }
    }

    private boolean cancelSingleWindowMotion(
            int areaIdx, String supersedingReason) {
        if (areaIdx < 0 || areaIdx >= 6) return false;
        java.util.concurrent.Future<?> task = windowMotionTasks[areaIdx];
        if (task == null || task.isDone()) return true;

        task.cancel(true);
        java.util.concurrent.ThreadPoolExecutor executor =
                windowExecutors[areaIdx];
        if (executor == null) {
            stopWindowAreaRaw(
                    areaIdx + 1,
                    "single-cancel-no-executor-" + supersedingReason);
            return false;
        }
        executor.getQueue().clear();
        executor.purge();

        java.util.concurrent.Future<?> barrier;
        try {
            barrier = executor.submit(() -> {});
        } catch (java.util.concurrent.RejectedExecutionException rejected) {
            stopWindowAreaRaw(
                    areaIdx + 1,
                    "single-cancel-barrier-rejected-" + supersedingReason);
            return false;
        }
        try {
            barrier.get(1_500L, java.util.concurrent.TimeUnit.MILLISECONDS);
            return true;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            stopWindowAreaRaw(
                    areaIdx + 1,
                    "single-cancel-interrupted-" + supersedingReason);
            return false;
        } catch (Exception incomplete) {
            logger.warn("Window " + (areaIdx + 1)
                    + " motion did not quiesce before "
                    + supersedingReason + ": "
                    + incomplete.getClass().getSimpleName());
            stopWindowAreaRaw(
                    areaIdx + 1,
                    "single-cancel-incomplete-" + supersedingReason);
            return false;
        }
    }

    private boolean cancelAndStopSideWindowMotions() {
        boolean hadActiveMotion = false;
        java.util.List<java.util.concurrent.Future<?>> barriers =
                new java.util.ArrayList<>();

        java.util.concurrent.Future<?> allTask = allSideWindowMotionTask;
        java.util.concurrent.ThreadPoolExecutor allExecutor =
                allSideWindowExecutor;
        if (allTask != null && !allTask.isDone()) {
            hadActiveMotion = true;
            allTask.cancel(true);
            if (allExecutor != null) {
                allExecutor.getQueue().clear();
                allExecutor.purge();
                try {
                    barriers.add(allExecutor.submit(() -> {}));
                } catch (java.util.concurrent.RejectedExecutionException ignored) {
                    stopAllSideWindowsReliably(
                            "all-motion-cancel-barrier-rejected");
                    return false;
                }
            }
        }

        for (int areaIdx = 0; areaIdx < 4; areaIdx++) {
            java.util.concurrent.Future<?> task = windowMotionTasks[areaIdx];
            boolean taskWasActive = task != null && !task.isDone();
            if (taskWasActive) {
                hadActiveMotion = true;
                task.cancel(true);
            }
            java.util.concurrent.ThreadPoolExecutor executor = windowExecutors[areaIdx];
            if (executor != null) {
                executor.getQueue().clear();
                executor.purge();
                if (taskWasActive) {
                    try {
                        barriers.add(executor.submit(() -> {}));
                    } catch (java.util.concurrent.RejectedExecutionException ignored) {
                        stopAllSideWindowsReliably(
                                "motion-cancel-barrier-rejected");
                        return false;
                    }
                }
            }
        }

        if (!hadActiveMotion) return true;

        long waitDeadline = System.nanoTime()
                + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(1_500L);
        for (java.util.concurrent.Future<?> barrier : barriers) {
            long remaining = waitDeadline - System.nanoTime();
            if (remaining <= 0L) {
                logger.warn("Window motion cancellation timed out");
                stopAllSideWindowsReliably("motion-cancel-timeout");
                return false;
            }
            try {
                barrier.get(
                        remaining, java.util.concurrent.TimeUnit.NANOSECONDS);
            } catch (Exception incomplete) {
                logger.warn("Window motion cancellation did not quiesce: "
                        + incomplete.getClass().getSimpleName());
                stopAllSideWindowsReliably("motion-cancel-incomplete");
                return false;
            }
        }
        return stopAllSideWindowsReliably("motion-cancelled-before-new-target");
    }

    /**
     * Coarse side-window readback used when percentage feedback is unavailable.
     *
     * @return 0=closed, 1=open, -1=unknown
     */
    public int readWindowOpenState(int area) {
        if (bodyworkDevice == null || area < 1 || area > 4) return -1;
        Object raw = BydDeviceHelper.callGetter(bodyworkDevice, "getWindowState", area);
        if (!(raw instanceof Number)) return -1;
        int state = ((Number) raw).intValue();
        return state == 0 || state == 1 ? state : -1;
    }

    /**
     * Closed-loop window positioning: drives the window towards {@code targetPercent}
     * and stops when it reaches the target (within tolerance), the motor stalls,
     * or a safety timeout elapses. Returns immediately; motion runs on a
     * per-window background thread so a fresh target cancels the previous one.
     *
     * @param area     1=LF, 2=RF, 3=LR, 4=RR
     * @param targetPercent 0 (closed) through 100 (fully open)
     * @return true if motion was scheduled, false if inputs were invalid or
     *         the window is already at the target.
     */
    public boolean moveWindowToPercent(int area, int targetPercent) {
        synchronized (sideWindowMotionLifecycleLock) {
            return moveWindowToPercentLocked(area, targetPercent);
        }
    }

    private boolean moveWindowToPercentLocked(int area, int targetPercent) {
        if (area < 1 || area > 6) return false;
        if (targetPercent < 0 || targetPercent > 100) return false;
        final long requestDeadline =
                VehicleActuatorBridge.currentDiLink5RequestDeadline();
        if (VehicleActuatorBridge.isDiLink5RequestExpired(requestDeadline)) {
            return false;
        }
        int areaIdx = area - 1;

        if (area <= 4) {
            if (!cancelAllSideWindowBatchMotion(
                    "area-" + area + "-target-" + targetPercent)) {
                return false;
            }
        }
        if (!cancelSingleWindowMotion(
                areaIdx, "area-" + area + "-target-" + targetPercent)) {
            return false;
        }

        final int target = targetPercent;
        // Set the tolerance to 0 when fully open or closed requested to prevent windows being slightly open
        final int tolerance = (targetPercent == 100 || targetPercent == 0) ? 0 : 5; // ±5 % is the realistic floor (motor coast)
        final long pollIntervalMs = 200;  // SDK getter is cheap; tight loop = clean stop
        final long maxRunMs = 12_000;     // window full-travel ≈ 4–6 s; cap at 12 s
        final long stallWindowMs = 1_200; // no progress for this long → stall / pinch

        // Cancel any in-flight motion for this window FIRST. Deciding "already at target" before
        // cancelling silently dropped the user's newest request: a window sweeping past 50% on its
        // way to 100% reads as already-at-50, so a fresh "50%" tap returned without cancelling and
        // the old task kept driving to 100. The cancelled task's own `if (!stopped)` path issues the
        // stop, and the per-area single-thread executor runs it before the new task starts.
        java.util.concurrent.ThreadPoolExecutor executor =
                getWindowExecutor(areaIdx);
        executor.getQueue().clear();
        executor.purge();

        int initial = readWindowPercent(area);
        if (initial >= 0 && Math.abs(initial - target) <= tolerance) {
            // TRUE: the requested position is already the actual one, so the command is satisfied.
            // Returning false reported "window move FAILED" to the caller — the keymap and
            // automation surfaces both branch on that outcome, so asking for a position the window
            // already holds looked like a broken control.
            logger.debug("Window " + area + " already near target (" + initial + "% vs " + target + "%)");
            return true;
        }

        // No position readback on this slot (common for sunroof/sunshade): closed-loop positioning
        // is impossible, because `reached` and the stall detector both sit inside `now >= 0` so the
        // only brake left is the 12s cap — and the direction would be GUESSED from an assumed
        // mid-travel, so "half open" could drive the pane fully shut and hold the motor for 12s.
        //
        // Only the two unambiguous endpoints are safe without feedback: 0 can only mean close, 100
        // can only mean open, and the pane's own limit stops it. Anything between is refused here,
        // synchronously, so the caller gets a real failure instead of a silent wrong movement.
        if (initial < 0) {
            if (target != 0 && target != 100) {
                logger.warn("Window " + area + ": no position readback — refusing target " + target
                        + "% (only 0/100 are safe without feedback)");
                return false;
            }
            int endpointDir = (target == 100) ? 1 : 2;
            logger.info("Window " + area + ": no position readback — driving to the "
                    + (endpointDir == 1 ? "open" : "closed") + " endpoint");
            if (VehicleActuatorBridge.isDiLink5RequestExpired(requestDeadline)) {
                return false;
            }
            boolean ok = area <= 4
                    ? writeSingleSideWindowCommand(
                            area, endpointDir,
                            "area-" + area + "-endpoint-start")
                    : setSunWindowCommand(area, endpointDir);
            if (!ok) {
                try {
                    if (area <= 4) {
                        writeSingleSideWindowCommand(
                                area, 3,
                                "area-" + area + "-endpoint-failed-stop");
                    } else {
                        setSunWindowCommand(area, 3);
                    }
                } catch (Exception ignored) {}
            }
            return ok;
        }

        Runnable task = () -> {
            try {
                if (VehicleActuatorBridge.isDiLink5RequestExpired(requestDeadline)) {
                    return;
                }
                int start = readWindowPercent(area);
                // Re-read can still fail between the check above and here; fall back to the value
                // that passed the gate rather than guessing mid-travel.
                if (start < 0) start = initial;

                int direction = target > start ? 1 : 2; // 1=open, 2=close
                boolean issued = area <= 4
                        ? writeSingleSideWindowCommand(
                                area, direction,
                                "area-" + area + "-target-start")
                        : setSunWindowCommand(area, direction);
                if (!issued) {
                    // Do NOT return here. A false result only means the HAL did not answer the
                    // success code — on this firmware a momentary window/roof command can be
                    // accepted and MOVE while returning non-zero. Returning would skip every stop
                    // path below and leave the pane travelling to its mechanical limit. Issue one
                    // stop and give up instead.
                    logger.warn("Window " + area + ": initial command returned failure — issuing a"
                            + " stop in case it moved anyway, then aborting");
                    try {
                        if (area <= 4) {
                            writeSingleSideWindowCommand(
                                    area, 3,
                                    "area-" + area + "-target-start-failed-stop");
                        } else {
                            setSunWindowCommand(area, 3);
                        }
                    } catch (Exception ignored) {}
                    return;
                }

                long startMs = System.currentTimeMillis();
                long lastProgressMs = startMs;
                int lastSeenPercent = start;
                boolean stopped = false;

                while (!Thread.currentThread().isInterrupted()) {
                    try { Thread.sleep(pollIntervalMs); } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }

                    if (VehicleActuatorBridge.isDiLink5RequestExpired(requestDeadline)) {
                        logger.warn("Window " + area + " request deadline expired — stopped");
                        break;
                    }
                    int now = readWindowPercent(area);
                    long elapsed = System.currentTimeMillis() - startMs;

                    if (now >= 0) {
                        // Stop once we've crossed the target in the direction we
                        // were moving. Crossing-based comparison avoids stopping
                        // early on a noisy reading near the boundary.
                        boolean reached = direction == 1
                                ? now >= target - tolerance
                                : now <= target + tolerance;
                        if (reached) {
                            if (area <= 4) {
                                writeSingleSideWindowCommand(
                                        area, 3,
                                        "area-" + area + "-target-reached-stop");
                            } else {
                                setSunWindowCommand(area, 3);
                            }
                            stopped = true;
                            logger.info("Window " + area + " reached target=" + target
                                    + "% (final=" + now + "%)");
                            break;
                        }

                        if (Math.abs(now - lastSeenPercent) >= 1) {
                            lastSeenPercent = now;
                            lastProgressMs = System.currentTimeMillis();
                        } else if (System.currentTimeMillis() - lastProgressMs > stallWindowMs) {
                            if (area <= 4) {
                                writeSingleSideWindowCommand(
                                        area, 3,
                                        "area-" + area + "-target-stall-stop");
                            } else {
                                setSunWindowCommand(area, 3);
                            }
                            stopped = true;
                            logger.warn("Window " + area + " stalled at " + now
                                    + "% (target=" + target + "%) — stopped");
                            break;
                        }
                    }

                    if (elapsed > maxRunMs) {
                        if (area <= 4) {
                            writeSingleSideWindowCommand(
                                    area, 3,
                                    "area-" + area + "-target-timeout-stop");
                        } else {
                            setSunWindowCommand(area, 3);
                        }
                        stopped = true;
                        logger.warn("Window " + area + " motion timed out at "
                                + (now >= 0 ? now : -1) + "% — stopped");
                        break;
                    }
                }

                if (!stopped) {
                    if (area <= 4) {
                        writeSingleSideWindowCommand(
                                area, 3,
                                "area-" + area + "-target-final-stop");
                    } else {
                        setSunWindowCommand(area, 3);
                    }
                }
            } catch (Exception e) {
                logger.warn("Window " + area + " motion task error: " + e.getMessage());
                try {
                    if (area <= 4) {
                        writeSingleSideWindowCommand(
                                area, 3,
                                "area-" + area + "-target-error-stop");
                    } else {
                        setSunWindowCommand(area, 3);
                    }
                } catch (Exception ignored) {}
            }
        };

        try {
            windowMotionTasks[areaIdx] = executor.submit(task);
            return true;
        } catch (java.util.concurrent.RejectedExecutionException busy) {
            logger.warn("Window " + area + " latest request could not be queued");
            return false;
        }
    }

    /**
     * Read the driver's-door (LF) lock state via the OTA device.
     *
     * <p>This is the same local rail AccSentry/CameraDaemon use
     * ({@code BYDAutoOtaDevice.getLFDoorLockState}) — it works ACC=OFF with
     * sub-second latency on DiLink 3.0. The legacy
     * {@code BYDAutoDoorLockDevice.getDoorLockStatus(area)} path returns
     * INVALID to user-UID processes on every field firmware and is not used.
     *
     * @return {@link #DOOR_STATE_INVALID}(0), {@link #DOOR_STATE_UNLOCK}(1),
     *         or {@link #DOOR_STATE_LOCK}(2).
     */
    public int readDoorLockState() {
        if (isDiLink5BridgeConsumer()) {
            return diLink5AutomationFallback() != null
                    ? diLink5DoorLockState : DOOR_STATE_INVALID;
        }
        if (otaDevice == null) return DOOR_STATE_INVALID;
        try {
            Object v = BydDeviceHelper.callGetter(otaDevice, "getLFDoorLockState");
            if (v instanceof Number) {
                int state = ((Number) v).intValue();
                if (state == DOOR_STATE_UNLOCK || state == DOOR_STATE_LOCK) {
                    return state;
                }
            }
        } catch (Exception e) {
            logger.debug("readDoorLockState error: " + e.getMessage());
        }
        return DOOR_STATE_INVALID;
    }
}
