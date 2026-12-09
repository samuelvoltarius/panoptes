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
 * Teil von {@link BydDataCollector}: Erweiterte Lesungen, Schlüsselnähe, Cloud-Abgleich, Listener-Anmeldung.
 *
 * <p>Q-5 (0.1.43.41): Die frühere Riesendatei ist nur aufgeteilt, nicht umgebaut. Die Kette
 * {@code BydDataCollectorBasis} → Teilklassen → {@code BydDataCollector} ist ein einziges Objekt;
 * Zustand liegt in der Basis, statische Felder und Typen im Kern. Keine Logik hier ändern,
 * ohne die Codekarte (Abschnitt byd/) zu lesen.
 */
public abstract class BydDataCollectorErweitert extends BydDataCollectorReifen {

    BydDataCollectorErweitert() {}


    // ==================== EXTENDED GETTERS ====================

    /**
     * Extended statistic data: OEM SOH, driving time, key battery level.
     * Called from collectAll() (core telemetry consumers need SOH).
     */
    /**
     * Is this raw OEM state-of-health index a real reading?
     *
     * <p>Extracted so the band is pinned by a test and stated once. It gates FOUR places in the
     * SOH cascade below (three tier entry checks plus the publish), and every one of them has to
     * agree: if a single site accepts 0, a healthy pack is published as "SOH 0%" — which fires
     * the BATTERY_SOH automation trigger (it accepts {@code >= 0}) and publishes {@code soh_oem}
     * as 0 over MQTT. A battery is never 0% healthy, so 0 means "no reading" and is exactly the
     * value every failure mode in the cascade lands on.
     *
     * @param raw boxed so tier gates can pass a not-yet-read value directly; null is not plausible
     */
    static boolean isPlausibleOemSohPercent(Integer raw) {
        return raw != null && raw > 0 && raw <= 100;
    }

    void collectStatisticExtended(BydVehicleData.Builder b) {
        if (statisticDevice == null && vehicleHealthDevice == null) return;

        // OEM SOH. This direct battery-health index is SohEstimator's authoritative
        // source on every drivetrain; capacity-derived routes are fallbacks only.
        //
        // 0 IS REJECTED THROUGHOUT, not just filtered at the far end. A battery is never 0%
        // healthy, so a 0 from this index means "no reading", and it is the value every failure
        // mode here lands on: an absent feature, and (before the int-first ladder fix below) a
        // width mismatch leaving BYDAutoEventValue.intValue at its default. Publishing it is not
        // a cosmetic problem — sohPercent feeds an automation trigger that accepts >= 0
        // (BydEvent's BATTERY_SOH) and an MQTT soh_oem field, so a 0 fires user automations and
        // publishes "0% health" for a healthy pack. Each tier below therefore requires > 0
        // before accepting, which also lets a later tier retry what an earlier one couldn't read.
        try {
            Integer sohValue = null;
            try {
                Object result = BydDeviceHelper.callGetter(statisticDevice, "getStatisticBatteryHealthyIndex");
                if (result instanceof Integer) {
                    sohValue = (Integer) result;
                } else if (result instanceof Double) {
                    sohValue = (int) ((Double) result).doubleValue();
                } else if (result instanceof Float) {
                    sohValue = (int) ((Float) result).floatValue();
                }
            } catch (NoSuchMethodError nsme) {
                // method missing — try feature ID below
            } catch (Exception e) {
                if (!(e.getCause() instanceof NoSuchMethodError)) {
                    logger.debug("SOH getter failed: " + e.getMessage());
                }
            }

            // TIER 2 — the get(deviceType, featureId) form, with the STATISTIC device type
            // (1014). The OEM app tries exactly this pairing as its own second attempt when the
            // named getter comes up empty, so it is the form known to answer on trims where
            // that getter is absent. Our generic callGet prefers the get(int[], Class)
            // signature and only falls back to (int,int) when the array form is missing
            // entirely — so on a device exposing BOTH, this specific pairing was never tried.
            if (!isPlausibleOemSohPercent(sohValue)) {
                try {
                    Object r = BydDeviceHelper.callGetWithDeviceType(
                            statisticDevice, STATISTIC_DEVICE_TYPE,
                            BydFeatureIds.STAT_BATTERY_HEALTHY_INDEX);
                    if (r instanceof Number) {
                        int raw = ((Number) r).intValue();
                        if (isPlausibleOemSohPercent(raw)) sohValue = raw;   // 0 = no reading
                    }
                } catch (Exception e) {
                    logger.debug("SOH get(deviceType,id) failed: " + e.getMessage());
                }
            }

            // TIER 3 — the generic feature-ID read, probing primitive widths. Note this used
            // to pass the WRAPPER Integer.class, which the HAL does not match (it dispatches
            // on the exact primitive Class), so this tier could never produce a value.
            //
            // INT-FIRST ladder, for the same load-bearing reason as collectStatTemp: the
            // extraction below is getIntValue, which reads BYDAutoEventValue.intValue, and the
            // HAL populates only the field for the width it was asked for. A Double-first probe
            // that won here would hand back an object whose intValue is still 0 — and 0 passes
            // the 0..100 range check, so this tier would report a healthy pack as "SOH 0%" and
            // (because the canonical display chain prefers a valid OEM value) it would then be
            // rejected as absent rather than corrected. Ask for the width we extract.
            if (!isPlausibleOemSohPercent(sohValue)) {
                try {
                    Object sohVal = BydDeviceHelper.callGetProbing(
                            statisticDevice, BydFeatureIds.STAT_BATTERY_HEALTHY_INDEX, true);
                    if (sohVal != null) {
                        int raw = BydDeviceHelper.getIntValue(sohVal);
                        if (isPlausibleOemSohPercent(raw)) {   // 0 = no reading, never a real pack
                            sohValue = raw;
                        }
                    }
                } catch (Exception e) {
                    logger.debug("SOH feature ID failed: " + e.getMessage());
                }
            }

            // Log the outcome once so a single device capture answers "does the OEM index
            // actually report on this trim?" — which is the open question behind preferring
            // it for canonical SOH. Without this the value's absence is indistinguishable from a
            // read bug.
            if (!loggedOemSohOutcome) {
                loggedOemSohOutcome = true;
                // Distinguish the two "no value" cases: nothing answered at all, versus a tier
                // answering with an out-of-band number (0 included). They look identical
                // downstream but mean different things when diagnosing a trim.
                String outcome;
                if (sohValue == null) {
                    outcome = "NOT REPORTED on this trim (no tier answered)";
                } else if (!isPlausibleOemSohPercent(sohValue)) {
                    outcome = "REJECTED out-of-band raw=" + sohValue
                            + " (0 or >100 means no reading, not a real pack health)";
                } else {
                    outcome = sohValue + "%";
                }
                logger.info("OEM SOH (STATISTIC_BATTERY_HEALTHY_INDEX) first read -> " + outcome);
            }

            if (isPlausibleOemSohPercent(sohValue)) {
                b.sohPercent(sohValue);
            }
        } catch (Exception e) {
            logger.debug("collectStatisticExtended SOH error: " + e.getMessage());
        }
        if (Double.isNaN(b.sohPercent) && vehicleHealthDevice != null) {
            try {
                Object health = BydDeviceHelper.callGetter(
                        vehicleHealthDevice, "getBatteryHealthStatus");
                if (health instanceof Number) {
                    int value = ((Number) health).intValue();
                    if (value >= 50 && value <= 110) b.sohPercent(value);
                }
            } catch (Exception e) {
                logger.debug("VehicleHealth SOH error: " + e.getMessage());
            }
        }

        // Driving time
        try {
            Object drivingTime = BydDeviceHelper.callGetter(statisticDevice, "getDrivingTimeValue");
            if (drivingTime instanceof Number) {
                double hours = ((Number) drivingTime).doubleValue();
                if (hours >= 0) b.drivingTimeHours(hours);
            }
        } catch (Exception e) {
            logger.debug("collectStatisticExtended drivingTime error: " + e.getMessage());
        }

        // Key battery level
        try {
            Object keyBatt = BydDeviceHelper.callGetter(statisticDevice, "getKeyBatteryLevel");
            if (keyBatt instanceof Number) {
                b.keyBatteryLevel(((Number) keyBatt).intValue());
            }
        } catch (Exception e) {
            logger.debug("collectStatisticExtended keyBattery error: " + e.getMessage());
        }
    }

    /** Extended instrument trip and consumption data consumed by ABRP/MQTT/trips. */
    void collectInstrumentExtended(BydVehicleData.Builder b) {
        // Older SDKs expose per-tyre temperature through Instrument feature
        // IDs. DI5 does not: an unsupported generic read returns a zero-filled
        // event value, which is indistinguishable from 0 °C. Keep DI5 on its
        // dedicated event path so a poll cannot overwrite real temperatures.
        try {
            if (!isDiLink5Vehicle() && instrumentDevice != null) {
                int[] featureIds = BydFeatureIds.INSTRUMENT_TYRE_TEMP_IDS;
                // Order: LF=0, RF=1, LB(RL)=2, RB(RR)=3
                int[] tempResults = new int[4];
                boolean anyValid = false;
                for (int i = 0; i < featureIds.length; i++) {
                    Object result = BydDeviceHelper.callGet(instrumentDevice, featureIds[i], Integer.class);
                    if (result != null) {
                        int raw = BydDeviceHelper.getIntValue(result);
                        if (raw >= -40 && raw <= 125) {
                            tempResults[i] = raw;
                            anyValid = true;
                        } else {
                            tempResults[i] = Integer.MIN_VALUE;
                        }
                    } else {
                        tempResults[i] = Integer.MIN_VALUE;
                    }
                }
                if (anyValid) {
                    // Map: index 0=LF, 1=RF, 2=LB(RL), 3=RB(RR)
                    synchronized (tyreTemperatureCache) {
                        if (tempResults[0] != Integer.MIN_VALUE) tyreTemperatureCache[0] = tempResults[0];
                        if (tempResults[1] != Integer.MIN_VALUE) tyreTemperatureCache[1] = tempResults[1];
                        if (tempResults[2] != Integer.MIN_VALUE) tyreTemperatureCache[2] = tempResults[2];
                        if (tempResults[3] != Integer.MIN_VALUE) tyreTemperatureCache[3] = tempResults[3];
                    }
                    b.tyreTemperature(snapshotTyreTemperatures());
                    if (!loggedInstrumentTyreTemp) {
                        loggedInstrumentTyreTemp = true;
                        logger.info("Tyre temp from InstrumentDevice feature IDs: LF=" + tempResults[0]
                            + " RF=" + tempResults[1] + " RL=" + tempResults[2] + " RR=" + tempResults[3] + "°C");
                    }
                }
            }
        } catch (Exception e) {
            logger.debug("collectInstrumentExtended tyreTemp error: " + e.getMessage());
        }

        // Current trip mileage
        try {
            if (instrumentDevice != null) {
                Object tripMileage = BydDeviceHelper.callGet(instrumentDevice,
                        BydFeatureIds.INSTRUMENT_2IN1_CURRENT_JOURNEY_DRIVE_MILEAGE, Double.class);
                if (tripMileage != null) {
                    double val = BydDeviceHelper.getDoubleValue(tripMileage);
                    if (!Double.isNaN(val) && val >= 0) b.currentTripMileageKm(val * distanceToKmFactor);
                }
            }
        } catch (Exception e) {
            logger.debug("collectInstrumentExtended tripMileage error: " + e.getMessage());
        }

        // Current trip time
        try {
            if (instrumentDevice != null) {
                Object tripTime = BydDeviceHelper.callGet(instrumentDevice,
                        BydFeatureIds.INSTRUMENT_2IN1_CURRENT_JOURNEY_DRIVE_TIME, Double.class);
                if (tripTime != null) {
                    double val = BydDeviceHelper.getDoubleValue(tripTime);
                    if (!Double.isNaN(val) && val >= 0) b.currentTripTimeHours(val);
                }
            }
        } catch (Exception e) {
            logger.debug("collectInstrumentExtended tripTime error: " + e.getMessage());
        }

        // This trip electricity consumption from statistic device
        try {
            if (statisticDevice != null) {
                Object tripElec = BydDeviceHelper.callGet(statisticDevice,
                        BydFeatureIds.STAT_THIS_TRIP_ELEC_CONSUMPTION, Double.class);
                if (tripElec != null) {
                    double val = BydDeviceHelper.getDoubleValue(tripElec);
                    if (!Double.isNaN(val) && val >= 0) b.currentTripConsumptionKwh(val);
                }
            }
        } catch (Exception e) {
            logger.debug("collectInstrumentExtended tripElecConsumption error: " + e.getMessage());
        }

        // Last 50km power consumption
        try {
            if (instrumentDevice != null) {
                Object last50km = BydDeviceHelper.callGetter(instrumentDevice, "getLast50KmPowerConsume");
                if (last50km instanceof Number) {
                    double val = ((Number) last50km).doubleValue();
                    if (val >= 0) b.last50KmConsumption(val);
                }
            }
        } catch (Exception e) {
            logger.debug("collectInstrumentExtended last50km error: " + e.getMessage());
        }
    }

    void collectKeyProximity(BydVehicleData.Builder b) {
        int startState = readKeyInt(settingDevice, "getStartKeyState");
        int missingInd = readKeyInt(settingDevice, "getMissKeyInd");
        int btLowPower = readKeyInt(settingDevice, "getIKEYBTLowPowerMode");
        int powerLow = readKeyInt(settingDevice, "getKeyPowerLowInd");
        int detectionRem = readKeyInt(instrumentDevice, "getKeyDetectionReminder");
        int warnState = readKeyInt(instrumentDevice, "getSmartKeySysWarnLightState");

        if (startState != BydVehicleData.UNAVAILABLE) b.keyStartState(startState);
        if (missingInd != BydVehicleData.UNAVAILABLE) b.keyMissingInd(missingInd);
        if (btLowPower != BydVehicleData.UNAVAILABLE) b.keyBtLowPowerMode(btLowPower);
        if (powerLow != BydVehicleData.UNAVAILABLE) b.keyPowerLowInd(powerLow);
        if (detectionRem != BydVehicleData.UNAVAILABLE) b.keyDetectionReminder(detectionRem);
        if (warnState != BydVehicleData.UNAVAILABLE) b.smartKeyWarnState(warnState);

        boolean changed =
            startState != lastKeyStartState
            || missingInd != lastKeyMissingInd
            || btLowPower != lastKeyBtLowPowerMode
            || powerLow != lastKeyPowerLowInd
            || detectionRem != lastKeyDetectionReminder
            || warnState != lastSmartKeyWarnState;

        long now = System.currentTimeMillis();
        boolean heartbeat = now - lastKeyProbeLogMs > 300_000;

        if (changed || heartbeat) {
            lastKeyStartState = startState;
            lastKeyMissingInd = missingInd;
            lastKeyBtLowPowerMode = btLowPower;
            lastKeyPowerLowInd = powerLow;
            lastKeyDetectionReminder = detectionRem;
            lastSmartKeyWarnState = warnState;
            lastKeyProbeLogMs = now;
            logger.info("KeyProbe: startState=" + fmtKeyVal(startState)
                + " missingInd=" + fmtKeyVal(missingInd)
                + " btLowPower=" + fmtKeyVal(btLowPower)
                + " powerLow=" + fmtKeyVal(powerLow)
                + " detectionReminder=" + fmtKeyVal(detectionRem)
                + " smartKeyWarn=" + fmtKeyVal(warnState)
                + " accIsOn=" + accIsOn
                + (changed ? " [CHANGE]" : " [hb]"));
        }
    }

    /**
     * Reflective single-int getter that filters BYD sentinel values
     * (BMS_UNAVAILABLE=65535, INVALID_VALUE=-10011, INVALID_VALUE_2=-10013).
     * Returns BydVehicleData.UNAVAILABLE if the method is missing, the device is
     * null, or the value is a known sentinel.
     */
    private static int readKeyInt(Object device, String methodName) {
        if (device == null) return BydVehicleData.UNAVAILABLE;
        try {
            java.lang.reflect.Method m = device.getClass().getMethod(methodName);
            Object result = m.invoke(device);
            if (!(result instanceof Number)) return BydVehicleData.UNAVAILABLE;
            int v = ((Number) result).intValue();
            if (v == 65535 || v == -10011 || v == -10013) return BydVehicleData.UNAVAILABLE;
            return v;
        } catch (NoSuchMethodException e) {
            return BydVehicleData.UNAVAILABLE;
        } catch (Exception e) {
            return BydVehicleData.UNAVAILABLE;
        }
    }

    private static String fmtKeyVal(int v) {
        return v == BydVehicleData.UNAVAILABLE ? "n/a" : Integer.toString(v);
    }

    /**
     * Extended charging data: charging rest time (time-to-full).
     * Called from collectAll() (every poll, so a live charge keeps it fresh)
     * and collectAllFull(). Acts as the fallback when the instrument feature-ID
     * read in collectInstrument() leaves rest time UNAVAILABLE.
     */
    void collectChargingExtended(BydVehicleData.Builder b) {
        if (chargingDevice == null) return;

        // Fallback: chargingDevice.getChargingRestTime() when instrument feature IDs
        // didn't populate in collectInstrument(). Checks gun state first — if NONE, skip.
        if (b.chargingRestTimeHours == BydVehicleData.UNAVAILABLE) {
            try {
                if (b.chargingGunState != 1) {
                    Object restTime = BydDeviceHelper.callGetter(chargingDevice, "getChargingRestTime");
                    if (restTime instanceof int[]) {
                        int[] times = (int[]) restTime;
                        if (times.length >= 2) {
                            int hours = times[0];
                            int minutes = times[1];
                            if (hours != 255 && minutes != 255 && hours >= 0 && hours <= 23 && minutes >= 0 && minutes <= 59) {
                                b.chargingRestTimeHours(hours);
                                b.chargingRestTimeMinutes(minutes);
                            }
                        }
                    }
                }
            } catch (Exception e) {
                logger.debug("collectChargingExtended restTime error: " + e.getMessage());
            }
        }
    }

    /**
     * Extended bodywork data: steering angle, auto system state, 12V level, sunroof, sunshade.
     * Called from collectAllFull() only (display-only, on-demand).
     */
    /**
     * Read the live steering-wheel angle into the builder. Extracted so the periodic
     * poll ({@link #collectAll}) can refresh it every cycle — {@code
     * collectBodyworkExtended} runs ONLY at init ({@code collectAllFull}), and the
     * live listener {@code handleSteeringAngleChanged} is unwired, so without this the
     * angle was seeded once at boot (wheel centered → 0) and carried forward forever:
     * the "steeringAngle" automation event never saw a transition and could never
     * fire. Guards the SDK sentinel + the same ±780° sanity range the listener uses.
     */
    void collectSteeringAngle(BydVehicleData.Builder b) {
        if (bodyworkDevice == null) return;
        try {
            Object steering = BydDeviceHelper.callGetter(bodyworkDevice, "getSteeringWheelValue", 1);
            if (steering instanceof Number) {
                double angle = ((Number) steering).doubleValue();
                // Guard the SDK not-available sentinel and clamp to the physical range
                // (mirrors handleSteeringAngleChanged): a bogus value would false-fire
                // a steering-angle automation.
                if (angle != BydFeatureIds.SDK_NOT_AVAILABLE && angle >= -780 && angle <= 780) {
                    b.steeringAngleDegrees(angle);
                }
            }
        } catch (Exception e) {
            logger.debug("collectSteeringAngle error: " + e.getMessage());
        }
    }

    void collectBodyworkExtended(BydVehicleData.Builder b) {
        if (isDiLink5Vehicle()) {
            b.wiperState(BydVehicleData.UNAVAILABLE);
            b.autoWiperState(BydVehicleData.UNAVAILABLE);
        }
        if (bodyworkDevice == null) return;

        // Steering wheel angle (shared with the periodic poll via collectSteeringAngle).
        collectSteeringAngle(b);

        // Auto system state (0=normal, 1=set_secure, 2=start_secure)
        try {
            Object autoState = BydDeviceHelper.callGetter(bodyworkDevice, "getAutoSystemState");
            if (autoState instanceof Number) {
                b.autoSystemState(((Number) autoState).intValue());
            }
        } catch (Exception e) {
            logger.debug("collectBodyworkExtended autoSystemState error: " + e.getMessage());
        }

        // 12V battery voltage level (LOW/NORMAL/INVALID)
        try {
            Object battLevel = BydDeviceHelper.callGetter(bodyworkDevice, "getBatteryVoltageLevel");
            if (battLevel instanceof Number) {
                b.battery12vLevel(((Number) battLevel).intValue());
            }
        } catch (Exception e) {
            logger.debug("collectBodyworkExtended battery12vLevel error: " + e.getMessage());
        }

        // Sunroof state (if available)
        try {
            Object sunroof = BydDeviceHelper.callGetter(bodyworkDevice, "getSunroofState");
            if (sunroof instanceof Number) {
                b.sunroofState(((Number) sunroof).intValue());
            }
        } catch (Exception e) {
            logger.debug("collectBodyworkExtended sunroofState error: " + e.getMessage());
        }

        if (!isDiLink5Vehicle()) {
            // Legacy bodywork rail: raw state retained for existing consumers.
            try {
                Object wiper = BydDeviceHelper.callGetter(bodyworkDevice, "getFrontWiperState");
                if (wiper instanceof Number) {
                    b.wiperState(((Number) wiper).intValue());
                }
            } catch (Exception e) {
                logger.debug("collectBodyworkExtended frontWiperState error: " + e.getMessage());
            }
            try {
                Object autoWiper = BydDeviceHelper.callGetter(bodyworkDevice, "getAutoWiperState");
                if (autoWiper instanceof Number) {
                    b.autoWiperState(((Number) autoWiper).intValue());
                }
            } catch (Exception e) {
                logger.debug("collectBodyworkExtended autoWiperState error: " + e.getMessage());
            }
        }

        // Sunroof position (if available)
        try {
            Object sunroofPos = BydDeviceHelper.callGetter(bodyworkDevice, "getSunroofPosition");
            if (sunroofPos instanceof Number) {
                b.sunroofPosition(((Number) sunroofPos).intValue());
            }
        } catch (Exception e) {
            logger.debug("collectBodyworkExtended sunroofPosition error: " + e.getMessage());
        }

        // Sunshade panel percent
        try {
            Object sunshade = BydDeviceHelper.callGet(bodyworkDevice, BydFeatureIds.BODY_SUNSHADE_PANEL_PERCENT, Integer.class);
            if (sunshade != null) {
                int val = BydDeviceHelper.getIntValue(sunshade);
                if (val >= 0 && val <= 100) b.sunshadePercent(val);
            }
        } catch (Exception e) {
            logger.debug("collectBodyworkExtended sunshade error: " + e.getMessage());
        }
    }

    /**
     * Extended engine data: coolant level, oil level, engine code.
     * Called from collectAllFull() only (display-only, on-demand).
     */
    /**
     * Air quality PM2.5 (µg/m³) from {@code BYDAutoPM2p5Device.getPM2p5Value()}, which returns
     * an {@code int[]} of {inside, outside} — the same call the reference apps make.
     *
     * <p>Previously PM2.5 came ONLY from the BYD cloud snapshot, so the local reading (and the
     * {@code pm25} automation signal) were empty whenever the car was offline or no cloud
     * account was configured. The cloud merge already defers to the SDK value when present
     * ("only if SDK returned UNAVAILABLE"), so populating it here makes local the primary
     * source and leaves cloud as the fallback, with no change to that merge.
     *
     * <p>Negative slots are left UNAVAILABLE rather than published: the HAL fills an unreadable
     * sensor with a sentinel, and 0 µg/m³ is a legitimate reading that must not be invented.
     */
    void collectPm25(BydVehicleData.Builder b) {
        if (pm25Device == null) return;
        try {
            Object raw = BydDeviceHelper.callGetter(pm25Device, "getPM2p5Value");
            if (!(raw instanceof int[])) return;
            int[] pm = (int[]) raw;
            if (pm.length > 0 && pm[0] >= 0) b.pm25Inside(pm[0]);
            if (pm.length > 1 && pm[1] >= 0) b.pm25Outside(pm[1]);
        } catch (Exception e) {
            logger.debug("collectPm25 error: " + e.getMessage());
        }
    }

    void collectEngineExtended(BydVehicleData.Builder b) {
        if (engineDevice == null) return;

        // Engine coolant level. BYD SDK constants: 0=NORMAL, 1=LOW.
        // Some firmwares return -1 or sentinel when the value is unavailable.
        Integer coolantRaw = null;
        try {
            Object coolant = BydDeviceHelper.callGetter(engineDevice, "getEngineCoolantLevel");
            if (coolant instanceof Number) {
                coolantRaw = ((Number) coolant).intValue();
                b.engineCoolantLevel(coolantRaw);
            }
        } catch (Exception e) {
            logger.debug("collectEngineExtended coolant error: " + e.getMessage());
        }

        // Oil level from Engine device. SDK range 0-254 (dipstick scale).
        // 0 may be a "no value" sentinel rather than empty tank — needs
        // verification against the cluster's own oil-level UI.
        Integer engineOilRaw = null;
        try {
            Object oil = BydDeviceHelper.callGetter(engineDevice, "getOilLevel");
            if (oil instanceof Number) {
                engineOilRaw = ((Number) oil).intValue();
                b.oilLevel(engineOilRaw);
            }
        } catch (Exception e) {
            logger.debug("collectEngineExtended oilLevel error: " + e.getMessage());
        }

        // Parallel reading from the Setting device (different code path).
        // Setting.getEngineOilLevel exists on most BYD firmwares — pulling it
        // alongside the Engine device version lets us cross-check which one
        // is actually populated on this car. Logged for diagnostics only;
        // not surfaced on the snapshot until we know which is canonical.
        Integer settingOilRaw = null;
        try {
            if (settingDevice != null) {
                Object oil = BydDeviceHelper.callGetter(settingDevice, "getEngineOilLevel");
                if (oil instanceof Number) settingOilRaw = ((Number) oil).intValue();
            }
        } catch (Exception ignored) {}

        // "Low oil indicator" lamp from Setting device — when this is set, the
        // dashboard is already showing the warning. Useful as a sanity check.
        Integer lowOilIndRaw = null;
        try {
            if (settingDevice != null) {
                Object ind = BydDeviceHelper.callGetter(settingDevice, "getLowOilInd");
                if (ind instanceof Number) lowOilIndRaw = ((Number) ind).intValue();
            }
        } catch (Exception ignored) {}

        logEngineFluidsIfChanged(coolantRaw, engineOilRaw, settingOilRaw, lowOilIndRaw);

        // Engine code (e.g. "BYD473QF")
        try {
            Object code = BydDeviceHelper.callGetter(engineDevice, "getEngineCode");
            if (code instanceof String) {
                b.engineCode((String) code);
            } else if (code != null) {
                String codeStr = BydDeviceHelper.getStringValue(code);
                if (codeStr != null && !codeStr.isEmpty()) b.engineCode(codeStr);
            }
        } catch (Exception e) {
            logger.debug("collectEngineExtended engineCode error: " + e.getMessage());
        }
    }

    private void logEngineFluidsIfChanged(Integer coolantRaw, Integer engineOilRaw,
                                          Integer settingOilRaw, Integer lowOilIndRaw) {
        boolean changed = firstEngineFluidsLog
                || !java.util.Objects.equals(coolantRaw, lastCoolantRaw)
                || !java.util.Objects.equals(engineOilRaw, lastEngineOilRaw)
                || !java.util.Objects.equals(settingOilRaw, lastSettingOilRaw)
                || !java.util.Objects.equals(lowOilIndRaw, lastLowOilIndRaw);
        long now = System.currentTimeMillis();
        boolean heartbeat = now - lastEngineFluidsLogMs > 300_000;
        if (!changed && !heartbeat) return;
        firstEngineFluidsLog = false;
        lastCoolantRaw = coolantRaw;
        lastEngineOilRaw = engineOilRaw;
        lastSettingOilRaw = settingOilRaw;
        lastLowOilIndRaw = lowOilIndRaw;
        lastEngineFluidsLogMs = now;
        logger.info("EngineFluids: coolant=" + fmtFluid(coolantRaw)
                + " (0=NORMAL,1=LOW)"
                + " engineOil=" + fmtFluid(engineOilRaw) + " (0-254)"
                + " settingOil=" + fmtFluid(settingOilRaw)
                + " lowOilInd=" + fmtFluid(lowOilIndRaw)
                + (changed ? " [CHANGE]" : " [hb]"));
    }

    private static String fmtFluid(Integer v) {
        return v == null ? "n/a" : v.toString();
    }

    // ==================== CLOUD DATA MERGE ====================

    /**
     * Merge cloud data as FALLBACK — only fills fields where SDK returned no value.
     * SDK is always primary (real-time 5s poll). Cloud fills gaps only.
     */
    void mergeCloudData(BydVehicleData.Builder b, boolean cabinTempHalSucceeded) {
        try {
            at.greenchili.surfmate.byd.cloud.BydCloudConfig config =
                    at.greenchili.surfmate.byd.cloud.BydCloudConfig.fromUnifiedConfig();
            if (!config.cloudDataMerge) return;

            at.greenchili.surfmate.byd.cloud.BydCloudDataProvider provider =
                    at.greenchili.surfmate.byd.cloud.BydCloudDataProvider.getInstance();
            if (!provider.isTelemetryFresh()) return;

            at.greenchili.surfmate.byd.cloud.VehicleCloudSnapshot cs = provider.getSnapshot();
            if (cs == null) return;

            // SOC — only if SDK didn't provide it
            if (Double.isNaN(b.socPercent) && cs.hasSoc()) b.socPercent(cs.socPercent);

            // EV range — only if SDK returned UNAVAILABLE
            if (b.elecRangeKm == BydVehicleData.UNAVAILABLE && cs.hasElecRange()) b.elecRangeKm(cs.elecRangeKm);

            // Fuel range / percent (PHEV) — only if SDK has nothing
            if (b.fuelRangeKm == BydVehicleData.UNAVAILABLE && cs.hasFuelRange()) b.fuelRangeKm(cs.fuelRangeKm);
            if (Double.isNaN(b.fuelPercent) && cs.hasFuelPercent()) b.fuelPercent(cs.fuelPercent);

            // Charging state — only if SDK returned UNAVAILABLE
            if (b.chargingState == BydVehicleData.UNAVAILABLE && cs.hasChargingState()) {
                int sdkState = cs.getChargingStateAsSdk();
                if (sdkState >= 0) b.chargingState(sdkState);
            }

            // Charge ETA — only if SDK has nothing
            if (b.chargingRestTimeHours == BydVehicleData.UNAVAILABLE && cs.hasRemainingHours())
                b.chargingRestTimeHours(cs.remainingHours);
            if (b.chargingRestTimeMinutes == BydVehicleData.UNAVAILABLE && cs.hasRemainingMinutes())
                b.chargingRestTimeMinutes(cs.remainingMinutes);

            // Temperatures — cabin cloud data may replace a carried-forward HAL value when this
            // poll's HAL read failed. Presence alone is insufficient because toBuilder() carries
            // the previous value and observation timestamp forward.
            // The cloud cabin value gets the SAME validity band as the HAL one
            // (isPlausibleCabinTempC): hasInsideTemp() only rejects a low sentinel and has no
            // UPPER bound, so a cloud tempInCar of 255/65535 would otherwise be published
            // verbatim as inside_temp / climate.insideTempC and into the `temperature` automation
            // event — where it latches and permanently satisfies every "cabin above X" rule.
            // Validating here (rather than re-adding a clip at each consumer) keeps ONE definition
            // of a plausible cabin temperature for both sources.
            // 0.1.16: tempInCar nur, wenn er beim Modell nachweislich misst (Surf: -129 = kein Fühler).
            if (!cabinTempHalSucceeded && cs.insideTempObservedAt > b.insideTempReadAt
                    && KabinenTemperatur.cloudTempInCarIstMessung(KabinenTemperatur.aktuellesModell())
                    && cs.hasFreshInsideTemp()
                    && isPlausibleCabinTempC((int) Math.round(cs.insideTempC))) {
                b.insideTempC(cs.insideTempC, cs.insideTempObservedAt);
            }
            // Same band for the cloud OUTSIDE value, for exactly the reason above: hasOutsideTemp()
            // has no bounds at all, and tempOutCar is parsed two lines from tempInCar in the very
            // same payload — so the sentinel the cabin gate blocks would otherwise walk in here.
            // A latched 255 would drive OUTSIDE_TEMPERATURE and permanently satisfy every
            // "outside above X" rule, plus HA's ext_temp. Cabin temperature remains separate
            // and is never synthesized from ambient data.
            if (Double.isNaN(b.outsideTempC) && cs.hasOutsideTemp()
                    && isPlausibleOutsideTempC((int) Math.round(cs.outsideTempC))) {
                b.outsideTempC(cs.outsideTempC);
            }

            // Odometer — only if SDK returned UNAVAILABLE
            if (b.totalMileageKm == BydVehicleData.UNAVAILABLE && cs.hasTotalMileage())
                b.totalMileageKm(cs.totalMileageKm);

            // Air quality — only if SDK returned UNAVAILABLE
            if (b.pm25Inside == BydVehicleData.UNAVAILABLE && cs.hasPm25Inside())
                b.pm25Inside((int) cs.pm25Inside);
            if (b.pm25Outside == BydVehicleData.UNAVAILABLE && cs.hasPm25Outside())
                b.pm25Outside((int) cs.pm25Outside);

        } catch (Exception e) {
            logger.debug("Cloud data merge error: " + e.getMessage());
        }
    }

    // ==================== LISTENER REGISTRATION ====================

    void registerAllListeners() {
        logger.info("Registering listeners...");
        int count = 0;
        registerOkThisPass.clear();   // per-pass; markRegistered() consults it at the end
        // PER-HANDLE RE-ENTRY GUARD. init() is re-entered on the ACC-ON path and there is no
        // unregister path in this class, so re-registering on a handle we are already attached to
        // stacks a duplicate HAL callback — and the consumers include the door/charging notifiers,
        // so pushes would fire twice. Rather than guard each of the ~25 call sites below (easy to
        // miss one, as the speedDevice fingerprint omission showed), null out the locals for handles
        // already registered: every helper null-checks and returns false, so those sites become
        // no-ops while any handle that FAILED last time is retried normally.
        //
        // Deliberately snapshot into locals instead of mutating the fields — the fields must keep
        // pointing at the real devices for the polling reads.
        Object bodyworkDevice = alreadyRegistered(this.bodyworkDevice) ? null : this.bodyworkDevice;
        Object speedDevice = alreadyRegistered(this.speedDevice) ? null : this.speedDevice;
        Object engineDevice = alreadyRegistered(this.engineDevice) ? null : this.engineDevice;
        Object statisticDevice = alreadyRegistered(this.statisticDevice) ? null : this.statisticDevice;
        Object chargingDevice = alreadyRegistered(this.chargingDevice) ? null : this.chargingDevice;
        Object instrumentDevice = alreadyRegistered(this.instrumentDevice) ? null : this.instrumentDevice;
        Object doorLockDevice = alreadyRegistered(this.doorLockDevice) ? null : this.doorLockDevice;
        Object tyreDevice = alreadyRegistered(this.tyreDevice) ? null : this.tyreDevice;
        Object energyDevice = alreadyRegistered(this.energyDevice) ? null : this.energyDevice;
        Object otaDevice = alreadyRegistered(this.otaDevice) ? null : this.otaDevice;
        Object sensorDevice = alreadyRegistered(this.sensorDevice) ? null : this.sensorDevice;
        Object acDevice = alreadyRegistered(this.acDevice) ? null : this.acDevice;
        Object lightDevice = alreadyRegistered(this.lightDevice) ? null : this.lightDevice;
        Object adasDevice = alreadyRegistered(this.adasDevice) ? null : this.adasDevice;
        Object radarDevice = alreadyRegistered(this.radarDevice) ? null : this.radarDevice;
        Object powerDevice = alreadyRegistered(this.powerDevice) ? null : this.powerDevice;
        Object settingDevice = alreadyRegistered(this.settingDevice) ? null : this.settingDevice;
        Object collectDataDevice = alreadyRegistered(this.collectDataDevice)
                ? null : this.collectDataDevice;
        Object safetyBeltDevice = alreadyRegistered(this.safetyBeltDevice)
                ? null : this.safetyBeltDevice;

        // Bodywork: use the typed listener so onDoorStateChanged /
        // onWindowStateChanged / onWindowOpenPercentChanged actually dispatch.
        // The generic IBYDAutoListener registration succeeds but never fires
        // those device-specific callbacks.
        if (noteRegisterOk(bodyworkDevice, BydDeviceHelper.registerBodyworkListener(bodyworkDevice, this::onBodyworkCallback))) {
            logger.info("  Bodywork listener registered (typed)");
            count++;
        } else if (noteRegisterOk(bodyworkDevice, BydDeviceHelper.registerListener(bodyworkDevice, this::onBodyworkCallback))) {
            // Fallback for stub/older firmwares that only expose the generic interface.
            logger.info("  Bodywork listener registered (generic fallback — door/window callbacks may not fire)");
            count++;
        }
        if (isDiLink5Vehicle()) {
            if (noteRegisterOk(speedDevice,
                    BydDeviceHelper.registerSpeedListener(
                            speedDevice, this::onGenericCallback))) {
                logger.info("  Speed listener registered (DiLink 5 typed)");
                count++;
            } else if (noteRegisterOk(speedDevice,
                    BydDeviceHelper.registerListener(
                            speedDevice, this::onGenericCallback))) {
                logger.info("  Speed listener registered (generic fallback)");
                count++;
            }
        } else if (noteRegisterOk(speedDevice,
                BydDeviceHelper.registerListener(speedDevice, this::onGenericCallback))) {
            logger.info("  Speed listener registered");
            count++;
        }
        if (isDiLink5Vehicle()
                && noteRegisterOk(collectDataDevice,
                        BydDeviceHelper.registerCollectDataListener(
                                collectDataDevice, this::onCollectDataCallback))) {
            logger.info("  CollectData listener registered (DiLink 5 typed)");
            count++;
        }
        // SKIP gearbox listener — BYDAutoGearboxDevice.learningEPB() crashes with
        // "Given calling package android does not match caller's uid 2000" when running
        // as shell (UID 2000). The crash kills the BYD device manager's HandlerThread,
        // which cascades into GL thread hang → watchdog kill → daemon restart loop.
        // Gear data is collected via polling (collectAll) and GearMonitor handles gear changes.
        // if (noteRegisterOk(gearboxDevice, BydDeviceHelper.registerListener(gearboxDevice, this::onGenericCallback))) {
        //     logger.info("  Gearbox listener registered");
        //     count++;
        // }
        // Charging: prefer typed registration. The generic IBYDAutoListener
        // proxy used to register here misses onBatteryManagementDeviceStateChanged
        // on some PHEV firmwares, which is the root of the inconsistent
        // charging-detection bug (BMS state would freeze at 15 IDLE while
        // charging). Typed listener guarantees AC-charging start is seen.
        if (chargingDevice != null) {
            final Object listenerDevice = chargingDevice;
            final long listenerGeneration = chargingListenerGeneration.incrementAndGet();
            BydDeviceHelper.ListenerCallback callback = (method, args) ->
                    onChargingCallback(listenerDevice, listenerGeneration, method, args);
            if (noteRegisterOk(chargingDevice,
                    BydDeviceHelper.registerChargingListener(chargingDevice, callback))) {
                activeChargingListenerDevice = listenerDevice;
                activeChargingListenerGeneration = listenerGeneration;
                logger.info("  Charging listener registered (typed)");
                count++;
            } else if (noteRegisterOk(chargingDevice,
                    BydDeviceHelper.registerListener(chargingDevice, callback))) {
                activeChargingListenerDevice = listenerDevice;
                activeChargingListenerGeneration = listenerGeneration;
                logger.info("  Charging listener registered (generic fallback)");
                count++;
            }
        }
        // Engine listener: typed for onEngineCoolantLevelChanged /
        // onOilLevelChanged. Without this, engine fluid status is only
        // refreshed by the one-shot collectAllFull at init.
        if (engineDevice != null) {
            final Object listenerDevice = engineDevice;
            final long listenerGeneration = engineListenerGeneration.incrementAndGet();
            BydDeviceHelper.ListenerCallback callback = (method, args) ->
                    onEngineCallback(listenerDevice, listenerGeneration, method, args);
            if (noteRegisterOk(engineDevice,
                    BydDeviceHelper.registerEngineListener(engineDevice, callback))) {
                activeEngineListenerDevice = listenerDevice;
                activeEngineListenerGeneration = listenerGeneration;
                logger.info("  Engine listener registered (typed)");
                count++;
            } else if (noteRegisterOk(engineDevice,
                    BydDeviceHelper.registerListener(engineDevice, callback))) {
                activeEngineListenerDevice = listenerDevice;
                activeEngineListenerGeneration = listenerGeneration;
                logger.info("  Engine listener registered (generic fallback)");
                count++;
            }
        }
        // Instrument listener: MUST be typed. onExternalChargingPowerChanged
        // (live charging power in kW) is a concrete method on
        // AbsBYDAutoInstrumentListener, not on the IBYDAutoListener marker
        // interface — the generic Proxy path can never receive it (the HAL
        // dispatches it only to typed AbsBYDAutoInstrumentListener subscribers),
        // so charging power silently never arrived and the UI fell back to a
        // nominal estimate. Typed first; generic fallback kept for any firmware
        // that only exposes the bare 1-arg registerListener.
        if (instrumentDevice != null) {
            final Object listenerDevice = instrumentDevice;
            final long listenerGeneration = instrumentListenerGeneration.incrementAndGet();
            BydDeviceHelper.ListenerCallback callback = (method, args) ->
                    onInstrumentCallback(listenerDevice, listenerGeneration, method, args);
            if (noteRegisterOk(instrumentDevice,
                    BydDeviceHelper.registerInstrumentListener(instrumentDevice, callback))) {
                activeInstrumentListenerDevice = listenerDevice;
                activeInstrumentListenerGeneration = listenerGeneration;
                logger.info("  Instrument listener registered (typed — external charging power)");
                count++;
            } else if (noteRegisterOk(instrumentDevice,
                    BydDeviceHelper.registerListener(instrumentDevice, callback))) {
                activeInstrumentListenerDevice = listenerDevice;
                activeInstrumentListenerGeneration = listenerGeneration;
                logger.info("  Instrument listener registered (generic fallback)");
                count++;
            }
        }
        // Passenger occupancy is a concrete SafetyBelt listener callback, not a method on the
        // generic IBYDAutoListener interface. It remains useful on trims where the synchronous
        // getPassengerStatus getter returns INVALID.
        final Object listenerDevice = safetyBeltDevice;
        if (listenerDevice != null) {
            final long listenerGeneration = safetyBeltListenerGeneration.incrementAndGet();
            if (noteRegisterOk(listenerDevice, BydDeviceHelper.registerSafetyBeltListener(listenerDevice,
                    (method, args) -> onSafetyBeltCallback(listenerDevice, listenerGeneration, method, args)))) {
                activeSafetyBeltListenerDevice = listenerDevice;
                activeSafetyBeltListenerGeneration = listenerGeneration;
                logger.info("  SafetyBelt listener registered (typed — passenger occupancy)");
                count++;
            }
        }
        // Statistic listener MUST be typed to receive onElecPercentageChanged(double)
        // — the DECIMAL display SoC. It's a concrete method on
        // AbsBYDAutoStatisticListener, not on the bare IBYDAutoListener marker
        // interface, so the generic Proxy path can never deliver it (same class of
        // bug as onExternalChargingPowerChanged above): SoC then only advanced on the
        // slow getElecPercentageValue() poll (integer on this trim). Typed first;
        // generic fallback kept for firmware exposing only the bare registerListener.
        if (noteRegisterOk(statisticDevice, BydDeviceHelper.registerStatisticListener(statisticDevice, this::onGenericCallback))) {
            logger.info("  Statistic listener registered (typed — decimal SoC)");
            count++;
        } else if (noteRegisterOk(statisticDevice, BydDeviceHelper.registerListener(statisticDevice, this::onGenericCallback))) {
            logger.info("  Statistic listener registered (generic fallback)");
            count++;
        }
        if (noteRegisterOk(lightDevice, BydDeviceHelper.registerListener(lightDevice, this::onLightsCallback))) {
            logger.info("  Light listener registered");
            count++;
        }
        // ADAS listener registered WITH a feature-ID filter: on this HAL family
        // onDataEventChanged only carries feature ids when an int[] filter is
        // supplied, so the bare registration never delivered the blind-spot
        // warnings. The filter includes SLW so the previously-working switch event
        // is unaffected. registerListener(ids,…) falls back internally to the
        // unfiltered form on firmware lacking the 2-arg overload, so a trim that
        // only supports the old path behaves exactly as before.
        if (noteRegisterOk(adasDevice, BydDeviceHelper.registerListener(adasDevice, resolvedIds(ADAS_EVENT_FILTER), this::onAdasCallback))) {
            logger.info("  Adas listener registered (filtered — blind-spot warnings)");
            count++;
        }
        if (isDiLink5Vehicle()) {
            if (noteRegisterOk(settingDevice,
                    BydDeviceHelper.registerSettingListener(
                            settingDevice, this::onSettingsCallback))) {
                logger.info("  Settings listener registered (DiLink 5 typed)");
                count++;
            } else if (noteRegisterOk(settingDevice,
                    BydDeviceHelper.registerListener(
                            settingDevice, this::onSettingsCallback))) {
                logger.info("  Settings listener registered (generic fallback)");
                count++;
            }
        } else if (noteRegisterOk(settingDevice,
                BydDeviceHelper.registerListener(
                        settingDevice, this::onSettingsCallback))) {
            logger.info("  Settings listener registered");
            count++;
        }
        if (noteRegisterOk(radarDevice, BydDeviceHelper.registerListener(radarDevice, this::onGenericCallback))) {
            logger.info("  Radar listener registered");
            count++;
        }
        if (noteRegisterOk(otaDevice, BydDeviceHelper.registerListener(otaDevice, this::onOtaCallback))) {
            logger.info("  OTA listener registered");
            count++;
        }

        // Display-only devices — no periodic polling, listener-driven only.
        // These update the snapshot when BYD HAL pushes CAN bus state changes.
        //
        // DoorLock requires the typed AbsBYDAutoDoorLockListener — the generic
        // IBYDAutoListener registration succeeds but never receives
        // onDoorLockStatusChanged. This was the root cause of stale lock data.
        if (noteRegisterOk(doorLockDevice, BydDeviceHelper.registerDoorLockListener(doorLockDevice, this::onDoorLockCallback))) {
            logger.info("  DoorLock listener registered (typed)");
            count++;
        } else if (noteRegisterOk(doorLockDevice, BydDeviceHelper.registerListener(doorLockDevice, this::onDoorLockCallback))) {
            logger.info("  DoorLock listener registered (generic fallback — lock callbacks may not fire)");
            count++;
        }
        if (noteRegisterOk(tyreDevice, BydDeviceHelper.registerTyreListener(tyreDevice, this::onTyreCallback))) {
            logger.info("  Tyre listener registered (typed)");
            count++;
        } else if (noteRegisterOk(tyreDevice, BydDeviceHelper.registerListener(tyreDevice, this::onDisplayCallback))) {
            logger.info("  Tyre listener registered (generic fallback)");
            count++;
        }
        if (noteRegisterOk(acDevice, BydDeviceHelper.registerListener(acDevice, this::onDisplayCallback))) {
            logger.info("  AC listener registered");
            count++;
        }
        if (noteRegisterOk(sensorDevice, BydDeviceHelper.registerListener(sensorDevice, this::onDisplayCallback))) {
            logger.info("  Sensor listener registered");
            count++;
        }
        if (energyDevice != null) {
            final Object energyListenerDevice = energyDevice;
            if (noteRegisterOk(energyDevice, BydDeviceHelper.registerEnergyListener(
                    energyDevice,
                    (method, args) -> onEnergyCallback(energyListenerDevice, method, args)))) {
                logger.info("  Energy listener registered (typed)");
                count++;
            } else if (noteRegisterOk(energyDevice,
                    BydDeviceHelper.registerListener(energyDevice,
                            (method, args) -> onEnergyCallback(
                                    energyListenerDevice, method, args)))) {
                logger.info("  Energy listener registered (generic diagnostic fallback)");
                count++;
            }
        }
        if (noteRegisterOk(powerDevice, BydDeviceHelper.registerListener(powerDevice, this::onDisplayCallback))) {
            logger.info("  Power listener registered");
            count++;
        }

        // Record which handles are now attached, so a re-init skips exactly these and retries the
        // rest. A handle whose registration FAILED is deliberately not recorded — it must be
        // retried, which is the whole point of tracking per handle rather than per batch.
        //
        // NOTE: this marks a handle as registered if it was non-null on entry (i.e. not already
        // skipped) and at least one register attempt for it ran. The helpers return false on
        // failure, but the call sites above discard that boolean in several branches, so this is
        // intentionally conservative in the SAFE direction: it can only over-record a handle that
        // was genuinely attempted while non-null, and the alternative (re-attempting everything
        // every init) is the duplicate-callback bug.
        markRegistered(this.bodyworkDevice, bodyworkDevice);
        markRegistered(this.speedDevice, speedDevice);
        markRegistered(this.engineDevice, engineDevice);
        markRegistered(this.statisticDevice, statisticDevice);
        markRegistered(this.chargingDevice, chargingDevice);
        markRegistered(this.instrumentDevice, instrumentDevice);
        markRegistered(this.doorLockDevice, doorLockDevice);
        markRegistered(this.tyreDevice, tyreDevice);
        markRegistered(this.energyDevice, energyDevice);
        markRegistered(this.otaDevice, otaDevice);
        markRegistered(this.sensorDevice, sensorDevice);
        markRegistered(this.acDevice, acDevice);
        markRegistered(this.lightDevice, lightDevice);
        markRegistered(this.adasDevice, adasDevice);
        markRegistered(this.radarDevice, radarDevice);
        markRegistered(this.powerDevice, powerDevice);
        markRegistered(this.settingDevice, settingDevice);
        markRegistered(this.collectDataDevice, collectDataDevice);
        markRegistered(this.safetyBeltDevice, safetyBeltDevice);
        if (isDiLink5ProducerActive()) {
            lastDiLink5ListenerEventElapsedMs = SystemClock.elapsedRealtime();
            lastDiLink5ListenerRecoveryElapsedMs = 0L;
        }
        logger.info("Listeners registered: " + count
                + " (tracked handles: " + registeredHandles.size() + ")");
    }

    private void onSafetyBeltCallback(Object sourceDevice, long generation, String method, Object[] args) {
        long lifecycleGeneration = callbackLifecycleGeneration.get();
        if (!isActiveSafetyBeltListener(sourceDevice, generation, lifecycleGeneration)) {
            return;
        }

        if ("onSafetyBeltStatusChanged".equals(method)) {
            int passengerState = args != null && args.length >= 2
                    ? normalizePassengerSeatbeltCallback(args[0], args[1])
                    : BydVehicleData.UNAVAILABLE;
            if (passengerState != BydVehicleData.UNAVAILABLE) {
                // 0.1.23: entprellt (GurtEntpreller) – ein flatternder Callback erreicht weder Tracker noch
                // Automationen noch DiLink5 und loggt höchstens eine Zusammenfassung je Minute.
                gurtAusgabe(gurtEntpreller.roh(passengerState, monotonicGurtMs()));
                planeGurtNachlauf();
            }
            return;
        }

        if (!"onPassengerStatusChanged".equals(method) || args == null || args.length < 2
                || !(args[0] instanceof Number) || !(args[1] instanceof Number)) {
            return;
        }
        double area = ((Number) args[0]).doubleValue();
        int state = normalizePassengerStatus(args[1]);
        if (area != OCCUPANT_AREA_FRONT_PASSENGER || state == BydVehicleData.UNAVAILABLE) {
            return;
        }

        synchronized (passengerOccupancyPublishLock) {
            if (!isActiveSafetyBeltListener(
                    sourceDevice, generation, lifecycleGeneration)) return;

            // Prefer a live direct-sensor read when this trim exposes it, but keep the documented
            // callback state when the getter returns INVALID/UNAVAILABLE. Do NOT replace a
            // callback with the belt/reminder estimate: the callback is an actual sensor value.
            try {
                int live = directFrontPassengerOccupancy();
                if (live != BydVehicleData.UNAVAILABLE) state = live;
            } catch (Throwable t) {
                logger.debug("onPassengerStatusChanged live re-read failed: " + t.getMessage());
            }

            if (!isActiveSafetyBeltListener(
                    sourceDevice, generation, lifecycleGeneration)) return;
            long sampleGeneration = passengerOccupancySampleGeneration.incrementAndGet();
            publishPassengerOccupancySample(sampleGeneration, state);
        }
    }

    /**
     * Publish one ordered, validated passenger sample. The caller may already hold this
     * reentrant lock; keeping the guard here makes future sources safe by default.
     */
    void publishPassengerOccupancySample(long sampleGeneration, int state) {
        synchronized (passengerOccupancyPublishLock) {
            if (sampleGeneration != passengerOccupancySampleGeneration.get()) return;
            if (isDiLink5ProducerActive()) {
                at.greenchili.surfmate.byd.dilink5.Dilink5TelemetryBridge.publishEvent(
                        "occupantPassenger", 0, state);
                return;
            }
            if (!anyReferenced(
                    at.greenchili.surfmate.automation.condition.BydEvent.OCCUPANT_PASSENGER)) return;
            try {
                at.greenchili.surfmate.automation.condition.BydEvent.publishPassengerOccupancy(state);
            } catch (Throwable t) {
                logger.debug("passenger occupancy publish error: " + t.getMessage());
            }
        }
    }

    private boolean isActiveSafetyBeltListener(Object sourceDevice, long generation,
                                               long lifecycleGeneration) {
        return isCallbackLifecycleCurrent(lifecycleGeneration)
                && sourceDevice != null && sourceDevice == safetyBeltDevice
                && sourceDevice == activeSafetyBeltListenerDevice
                && generation == activeSafetyBeltListenerGeneration;
    }

    boolean isActiveChargingListener(Object sourceDevice, long generation,
                                             long lifecycleGeneration) {
        return isCallbackLifecycleCurrent(lifecycleGeneration)
                && sourceDevice != null && sourceDevice == chargingDevice
                && sourceDevice == activeChargingListenerDevice
                && generation == activeChargingListenerGeneration;
    }

    boolean isActiveInstrumentListener(Object sourceDevice, long generation,
                                               long lifecycleGeneration) {
        return isCallbackLifecycleCurrent(lifecycleGeneration)
                && sourceDevice != null && sourceDevice == instrumentDevice
                && sourceDevice == activeInstrumentListenerDevice
                && generation == activeInstrumentListenerGeneration;
    }

    boolean isActiveEngineListener(Object sourceDevice, long generation,
                                           long lifecycleGeneration) {
        return isCallbackLifecycleCurrent(lifecycleGeneration)
                && sourceDevice != null && sourceDevice == engineDevice
                && sourceDevice == activeEngineListenerDevice
                && generation == activeEngineListenerGeneration;
    }

    private void onBodyworkCallback(String method, Object[] args) {
        if (!initialized || isDiLink5DaemonProcess()) return;
        // The generic channel is handled first and on its own, and returns before any collection.
        //
        // registerBodyworkListener subscribes to it for the fob unlock edge only, and the HAL
        // ignores the id filter and delivers EVERY bodywork event through it — a steady stream
        // while driving. Falling through to the full refresh below cost a whole round of blocking
        // HAL getters (six window reads, doors, locks) per event, on the main looper, which is
        // where the BYD device manager posts these. The app process was ANR-killed 1-2 minutes
        // into every trip and every ~6.5 minutes after that, 14 of 22 main-thread dumps inside this
        // path entered via onDataEventChanged (2026-09-23). Before that registration
        // existed these events never reached here, so returning early restores the old snapshot
        // behaviour exactly; the typed door/window callbacks still refresh it.
        if ("onDataEventChanged".equals(method)) {
            onBodyworkDataEvent(args);
            return;
        }
        BydVehicleData current = snapshot.get();
        if (current == null) return;
        BydVehicleData.Builder b = current.toBuilder();
        // Bodywork events also affect window/door-open state (separate from
        // lock state) and trunk position. Refresh both the bodywork view and
        // the lock view — door open/close on the bodywork bus is often the
        // first signal of an upcoming lock event, and refreshing locks here
        // means consumers see consistent state regardless of which side fires.
        collectBodywork(b);
        collectDoorLock(b);
        BydVehicleData updated = publishNonChargingSnapshot(b.build());

        // If a typed onDoorStateChanged event arrived, fan it out specifically
        // so consumers that want raw door-open events (not lock state) can
        // subscribe without polling the snapshot.
        if ("onDoorStateChanged".equals(method) && args != null && args.length >= 2) {
            int area = (args[0] instanceof Integer) ? (Integer) args[0] : -1;
            int state = (args[1] instanceof Integer) ? (Integer) args[1] : -1;
            notifyDoorStateListeners(area, state);
        }

        notifyLockSnapshotListeners(updated);
    }

    /**
     * Unlock-source events. Arrive only on the generic channel (no typed callback exists) and only
     * because registerBodyworkListener also registers the 2-arg overload. The HAL ignores its
     * int[] filter and delivers EVERY bodywork event here, so only the mapped id is handled;
     * everything else is dropped without logging and without touching the HAL. Runs on the main
     * looper — keep it that cheap.
     */
    private void onBodyworkDataEvent(Object[] args) {
        if (args != null && args.length >= 2) {
            int eventId = (args[0] instanceof Integer) ? (Integer) args[0] : Integer.MIN_VALUE;
            if (eventId == BydFeatureIds.BODYWORK_REMOTE_CONTROL_UNLOCK) {
                int intValue = BydDeviceHelper.getIntValue(args[1]);
                // Proven on-car (2026-09-03): fires intValue=1 then clears
                // to a sentinel/0 after ~240ms. Only the transition INTO 1 is a
                // real fob-button press; the clear-back must never re-arm.
                boolean isPressEdge = intValue == 1 && lastFobRawIntValue != 1;
                lastFobRawIntValue = intValue;
                if (isPressEdge) {
                    onFobUnlockEvent();
                }
            }
            // BODYWORK_CARD_NFC_KEY_STATE (0x40334013) and BODYWORK_REMOTE_CONTROL_LOCK
            // are declared in BydFeatureIds but deliberately not handled: the NFC event
            // fires on both lock and unlock with the card (ambiguous without more logic),
            // and app/keyless unlocks have no bodywork event at all.
        }
    }
}
