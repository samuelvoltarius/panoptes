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
 * Teil von {@link BydDataCollector}: Klima, Licht, Innenraum, ADAS, Einstellungen, Leistung, Gurte, Belegung.
 *
 * <p>Q-5 (0.1.43.41): Die frühere Riesendatei ist nur aufgeteilt, nicht umgebaut. Die Kette
 * {@code BydDataCollectorBasis} → Teilklassen → {@code BydDataCollector} ist ein einziges Objekt;
 * Zustand liegt in der Basis, statische Felder und Typen im Kern. Keine Logik hier ändern,
 * ohne die Codekarte (Abschnitt byd/) zu lesen.
 */
public abstract class BydDataCollectorKabine extends BydDataCollectorLaden {

    BydDataCollectorKabine() {}


    void collectAc(BydVehicleData.Builder b) {
        boolean diLink5 = isDiLink5Vehicle();
        if (diLink5) {
            b.acStartState(BydVehicleData.UNAVAILABLE)
                    .acCycleMode(BydVehicleData.UNAVAILABLE)
                    .acWindMode(BydVehicleData.UNAVAILABLE)
                    .acFanLevel(BydVehicleData.UNAVAILABLE)
                    .tempUnit(BydVehicleData.UNAVAILABLE)
                    .acSetpointDriver(BydVehicleData.UNAVAILABLE)
                    .acSetpointPassenger(BydVehicleData.UNAVAILABLE);
        }
        if (acDevice == null) return;
        try {
            int acState = readAcPowerNow();
            if (acState != BydVehicleData.UNAVAILABLE) b.acStartState(acState);
            Object cycle = BydDeviceHelper.callGetter(acDevice, "getAcCycleMode");
            if (cycle instanceof Number) {
                int value = ((Number) cycle).intValue();
                if (!diLink5 || !isDiLink5UnavailableRail(value)) {
                    b.acCycleMode(value);
                }
            }
            Object wind = BydDeviceHelper.callGetter(acDevice, "getAcWindMode");
            if (wind instanceof Number) {
                int value = ((Number) wind).intValue();
                if (!diLink5 || !isDiLink5UnavailableRail(value)) {
                    b.acWindMode(value);
                }
            }
            Object fanLevel = BydDeviceHelper.callGetter(acDevice, "getAcWindLevel");
            if (fanLevel instanceof Number) {
                int level = ((Number) fanLevel).intValue();
                if (level >= 0 && level <= 7) b.acFanLevel(level);
            }
            Object unit = BydDeviceHelper.callGetter(acDevice, "getTemperatureUnit");
            int observedUnit = unit instanceof Number
                    ? normalizeAcTemperatureUnit(
                            ((Number) unit).intValue(), diLink5)
                    : BydVehicleData.UNAVAILABLE;
            if (observedUnit != BydVehicleData.UNAVAILABLE) {
                b.tempUnit(observedUnit);
            }
            // Dial SETPOINTS (areas 1/2) — the value the user asked for, as opposed to the
            // sensed cabin air. Written only when the read answered, so a miss leaves the
            // carried-forward value rather than fabricating one.
            int spDriver = readAcSetpointNow(AC_TEMP_AREA_DRIVER);
            if (spDriver != BydVehicleData.UNAVAILABLE) b.acSetpointDriver(spDriver);
            int spPassenger = readAcSetpointNow(AC_TEMP_AREA_PASSENGER);
            if (spPassenger != BydVehicleData.UNAVAILABLE) b.acSetpointPassenger(spPassenger);
            if (diLink5 && observedUnit == BydVehicleData.UNAVAILABLE) {
                int inferredUnit = inferUnitFromSetpoint(spDriver);
                if (inferredUnit == BydVehicleData.UNAVAILABLE) {
                    inferredUnit = inferUnitFromSetpoint(spPassenger);
                }
                if (inferredUnit != BydVehicleData.UNAVAILABLE) {
                    b.tempUnit(inferredUnit);
                }
            }
        } catch (Exception e) {
            logger.debug("collectAc error: " + e.getMessage());
        }
    }

    void collectLight(BydVehicleData.Builder b) {
        boolean diLink5 = isDiLink5Vehicle();
        if (diLink5) b.lightKnownMask(BydVehicleData.LIGHT_KNOWN_NONE);
        if (lightDevice == null) return;
        try {
            if (!diLink5) {
                Object left = BydDeviceHelper.callGetter(
                        lightDevice, "getTurnLightState", 1);
                if (left instanceof Number) {
                    b.leftTurnState(((Number) left).intValue());
                }
                Object right = BydDeviceHelper.callGetter(
                        lightDevice, "getTurnLightState", 2);
                if (right instanceof Number) {
                    b.rightTurnState(((Number) right).intValue());
                }
            }
            // Light TYPE indices are the BYDAutoLightDevice constants (SDK javadoc
            // doc/constant-values.html): 1=LIGHT_SIDE, 2=LIGHT_LOW_BEAM, 3=LIGHT_HIGH_BEAM,
            // 4/5=turn signals, 6=LIGHT_FRONT_FOG, 7=LIGHT_REAR_FOG, 8=LIGHT_FOOT.
            //
            // These were previously read one position LOW (1=low, 2=high, …), so every beam
            // and fog readout named the wrong lamp. The visible symptom was "both low AND
            // high beam show on in AUTO mode": with the headlights on, side(1)+low(2) are both
            // lit, which the old mapping reported as low+high. In MANUAL high beam the
            // extra high(3) lamp made the same wrong pair look correct — hence "works in
            // manual, wrong in auto". Fog was swapped front/rear for the same reason, and
            // hazard read LIGHT_FOOT (the footwell lamp) rather than any hazard state.
            // Each lamp is written ONLY when the read actually answered. getLightStatus returns
            // UNAVAILABLE (not 0) on a miss, because a fabricated "0" is indistinguishable from a
            // genuine "off": on a trim that doesn't implement getLightStatus, every poll used to
            // publish a definite lights=off, firing "when low beam turns off" repeatedly. The
            // fast automation path (readBeamNow → BydEvent.pollClimate) already skipped the
            // publish on a miss, so this makes the snapshot path agree with it.
            int lowBeamRaw = getLightStatus(LIGHT_TYPE_LOW_BEAM);
            if (lowBeamRaw != BydVehicleData.UNAVAILABLE) {
                b.lowBeam(lowBeamRaw == 1);
                if (diLink5) {
                    b.markLightKnown(BydVehicleData.LIGHT_KNOWN_LOW_BEAM);
                }
            }
            int highBeamRaw = getLightStatus(LIGHT_TYPE_HIGH_BEAM);
            if (highBeamRaw != BydVehicleData.UNAVAILABLE) {
                b.highBeam(highBeamRaw == 1);
                if (diLink5) {
                    b.markLightKnown(BydVehicleData.LIGHT_KNOWN_HIGH_BEAM);
                }
            }
            int frontFogRaw = getLightStatus(LIGHT_TYPE_FRONT_FOG);
            if (frontFogRaw != BydVehicleData.UNAVAILABLE) {
                b.frontFog(frontFogRaw == 1);
                if (diLink5) {
                    b.markLightKnown(BydVehicleData.LIGHT_KNOWN_FRONT_FOG);
                }
            }
            int rearFogRaw = getLightStatus(LIGHT_TYPE_REAR_FOG);
            if (rearFogRaw != BydVehicleData.UNAVAILABLE) {
                b.rearFog(rearFogRaw == 1);
                if (diLink5) {
                    b.markLightKnown(BydVehicleData.LIGHT_KNOWN_REAR_FOG);
                }
            }
            // Hazard comes from getTurnLightFlashState (states 6/7), not getLightStatus(8):
            // light type 8 is the footwell lamp. The live automation path reads the combined
            // turn enum directly; the snapshot retains the raw current phase for telemetry.
            int turn = readTurnNow();
            if (turn >= 0) {
                if (diLink5) {
                    b.leftTurnState((turn & 0x1) != 0 ? 1 : 0);
                    b.rightTurnState((turn & 0x2) != 0 ? 1 : 0);
                    b.markLightKnown(
                            BydVehicleData.LIGHT_KNOWN_TURN_HAZARD);
                }
                b.hazard((turn & 0x3) == 0x3);
            }
            int drl = readDrlNow();
            if (drl != BydVehicleData.UNAVAILABLE) {
                b.dayTimeLight(drl == 1);
                if (diLink5) {
                    b.markLightKnown(BydVehicleData.LIGHT_KNOWN_DRL);
                }
            }
            int autoLight = readAutoHeadlightNow();
            if (autoLight != BydVehicleData.UNAVAILABLE) b.lightAutoStatus(autoLight);
        } catch (Exception e) {
            logger.debug("collectLight error: " + e.getMessage());
        }
    }
    /**
     * Whether a raw AC_TEMP_INSIDE reading is a usable CABIN temperature in Celsius.
     *
     * <p>The value needs NO decoding — the feature id reports whole degrees Celsius directly
     * (no offset, no scale). Verified against the reference app, which stores the raw int
     * verbatim and renders it as "<i>n</i>℃".
     *
     * <p>The lower bound mirrors the reference app's ({@code <= -128} → reject), which also
     * excludes {@link Integer#MIN_VALUE}, our own read-failed marker, and every negative
     * unavailable sentinel in this file (BMS_UNAVAILABLE, INVALID_VALUE, …).
     *
     * <p>An UPPER bound is required as well, even though the reference app has none: unlike that
     * app — which only renders the value into a text view — this reading fans out to consumers
     * with no band of their own (the MQTT {@code cabin_temp} field, the ABRP {@code car_temp}
     * telemetry, the vehicle-control API/snapshot JSON, and the {@code temperature} automation
     * condition). A positive "not available" sentinel would therefore be published as a real
     * temperature, and because {@link BydVehicleData#toBuilder()} carries the field forward while
     * a later failed read writes nothing, that bad value would LATCH indefinitely — permanently
     * satisfying every "cabin above X" rule. 0xFFFF/0xFF are the classic CAN not-available values
     * (this file already treats them as such elsewhere), and they are positive, so the lower
     * bound alone cannot stop them.
     *
     * <p>90 C is the ceiling: a car parked in direct sun genuinely reaches 60-70 C, so the bound
     * has to sit well above habitable to avoid discarding true extremes — exactly when a
     * heat-warning automation matters most — while still rejecting 255/65535 and any
     * offset/scale decode error.
     *
     * <p>Note 0 is NOT treated as invalid even though {@code AC_TEMP_INVALID == 0}: that constant
     * applies to the {@code getTemprature(area)} setpoint API, whose valid range starts at 17,
     * not to this measured feature id — where 0 C is a genuine winter reading. The reference app
     * accepts 0 on this channel too.
     */
    static boolean isPlausibleCabinTempC(int raw) {
        return raw > -128 && raw <= 90;
    }

    /**
     * Whether a raw reading is a plausible OUTSIDE/ambient temperature in Celsius.
     *
     * <p>The -50..60 band the HAL read has always used, extracted so the CLOUD fallback shares it.
     * Previously only the HAL producer applied it, so a cloud {@code tempOutCar} sentinel (255,
     * 65535) was published verbatim — and because {@link BydVehicleData#toBuilder()} carries the
     * field forward while a later failed read writes nothing, it LATCHED. That fed
     * {@code OUTSIDE_TEMPERATURE} and, since the smart {@code TEMPERATURE} event falls back to
     * ambient whenever the car is parked, the cabin condition too — permanently satisfying every
     * "above X" rule, plus HA's {@code ext_temp}.
     *
     * <p>Narrower than the cabin band on purpose: ambient air has a much tighter physical range
     * than a sun-baked cabin interior.
     */
    static boolean isPlausibleOutsideTempC(int raw) {
        return raw >= -50 && raw <= 60;
    }

    static double selectDiLink5OutsideTemperatureC(
            Object acValue, Object instrumentValue) {
        if (acValue instanceof Number) {
            int raw = ((Number) acValue).intValue();
            if (isPlausibleOutsideTempC(raw)) return raw;
        }
        if (instrumentValue instanceof Number) {
            int raw = ((Number) instrumentValue).intValue();
            if (raw != 0 && isPlausibleOutsideTempC(raw)) return raw;
        }
        return Double.NaN;
    }

    /**
     * Read the measured cabin temperature in whole degrees Celsius, or {@link Integer#MIN_VALUE}
     * when unavailable. The poll path calls this single reader once and publishes that observation
     * to both cabin fields, so they cannot disagree about the channel, decode, or validity rule.
     *
     * <p>Guards the {@code intValue == 0} type-mismatch signature the same way
     * {@code collectStatTemp} does: {@link BydDeviceHelper#callGet}'s {@code (int,int)} overload
     * branch ignores the requested return type, so on a device exposing only that form the
     * returned event object can carry an unpopulated {@code intValue} — which reads as a
     * perfectly plausible 0 C. A populated {@code doubleValue} alongside a zero {@code intValue}
     * is that mismatch; a genuine 0 C reading arrives with doubleValue at its own default.
     * Without this, a mid-summer cabin could publish 0 C to HA/ABRP and fire a
     * "cabin below 5 C" rule.
     */
    private int readCabinTempC() {
        if (acDevice == null) return Integer.MIN_VALUE;
        Object val = BydDeviceHelper.callGet(acDevice, BydFeatureIds.AC_TEMP_INSIDE, Integer.class);
        if (val == null) return Integer.MIN_VALUE;
        int raw = BydDeviceHelper.getIntValue(val);
        if (raw == 0) {
            double asDouble = BydDeviceHelper.getDoubleValue(val);
            if (!Double.isNaN(asDouble) && asDouble != 0.0) {
                logger.debug("readCabinTempC: intValue=0 but doubleValue=" + asDouble
                        + " — type/field mismatch, discarding");
                return Integer.MIN_VALUE;
            }
        }
        return isPlausibleCabinTempC(raw) ? raw : Integer.MIN_VALUE;
    }

    /**
     * Read and publish the current poll's one AC_TEMP_INSIDE observation.
     *
     * <p>0.1.16: Der Wert ist bei allen Modellen ohne Beleg der Klima-Sollwert (Drehregler), keine Messung
     * ({@link KabinenTemperatur}). Er landet dann nur in {@code klimaSollwertC}; {@code insideTempC} bleibt leer,
     * damit HA, MQTT, Automationen, ABRP und Web keine erfundene Innentemperatur zeigen.
     *
     * @return true only when AC_TEMP_INSIDE answered with a valid raw whole-degree Celsius value
     *         AND counts as a measurement (the cloud fallback is skipped only then)
     */
    boolean collectCabinTemperature(BydVehicleData.Builder b) {
        try {
            int raw = readCabinTempC();
            if (raw == Integer.MIN_VALUE) return false;
            long jetzt = System.currentTimeMillis();
            if (!KabinenTemperatur.acTempInsideIstMessung(KabinenTemperatur.aktuellesModell())) {
                b.klimaSollwertC(raw, jetzt);
                return false;
            }
            b.insideTempC(raw, jetzt);
            return true;
        } catch (Exception e) {
            logger.debug("collectCabinTemperature error: " + e.getMessage());
            return false;
        }
    }

    /**
     * The AC temperature SETPOINT (what the dial is asking for), in whatever unit the head
     * unit displays — NOT {@link #readCabinTempC()}, which is the measured air temperature.
     * Confusing the two is the trap a relative "+1 degree" step falls into: with the dial at
     * 22 and a cold cabin reading 12, stepping from the sensed value would slam the dial to 13.
     *
     * <p>Area 1 = driver (MAIN), 2 = passenger (DEPUTY) — the mapping both reference apps use
     * (the OEM reads area 1 for the dial and treats 1/2/4 as driver/passenger/outside).
     *
     * <p>Returns {@link BydVehicleData#UNAVAILABLE} on a miss rather than a plausible-looking
     * default. Both reference apps fall back to a hardcoded 24, which is exactly the fabricated
     * reading this codebase refuses elsewhere: a step built on a fake 24 would move the dial to
     * 25 regardless of where it actually sat. The value is accepted if it falls in EITHER dial
     * band, so a Fahrenheit dial (64..91) isn't rejected by the Celsius one.
     *
     * @param area {@link #AC_TEMP_AREA_DRIVER} or {@link #AC_TEMP_AREA_PASSENGER}
     */
    public int readAcSetpointNow(int area) {
        if (isDiLink5BridgeConsumer()) {
            BydVehicleData bridge = diLink5AutomationFallback();
            int fallback = bridge == null ? BydVehicleData.UNAVAILABLE
                    : area == AC_TEMP_AREA_DRIVER
                            ? bridge.acSetpointDriver
                            : area == AC_TEMP_AREA_PASSENGER
                                    ? bridge.acSetpointPassenger
                                    : BydVehicleData.UNAVAILABLE;
            return inferUnitFromSetpoint(fallback) != BydVehicleData.UNAVAILABLE
                    ? fallback : BydVehicleData.UNAVAILABLE;
        }
        if (acDevice != null) {
            try {
                Object val = BydDeviceHelper.callGetter(acDevice, "getTemprature", area);
                if (val instanceof Number) {
                    int raw = ((Number) val).intValue();
                    if (raw != AC_TEMP_INVALID
                            && inferUnitFromSetpoint(raw) != BydVehicleData.UNAVAILABLE) {
                        return raw;
                    }
                }
            } catch (Throwable t) {
                logger.debug("readAcSetpointNow error: " + t.getMessage());
            }
        }
        BydVehicleData bridge = diLink5AutomationFallback();
        int fallback = bridge == null ? BydVehicleData.UNAVAILABLE
                : area == AC_TEMP_AREA_DRIVER
                        ? bridge.acSetpointDriver
                        : area == AC_TEMP_AREA_PASSENGER
                                ? bridge.acSetpointPassenger
                                : BydVehicleData.UNAVAILABLE;
        return inferUnitFromSetpoint(fallback) != BydVehicleData.UNAVAILABLE
                ? fallback : BydVehicleData.UNAVAILABLE;
    }

    /**
     * The head unit's display temperature unit, or {@link BydVehicleData#UNAVAILABLE} on a miss.
     * Deliberately NOT defaulted to Celsius: the unit decides both the clamp band and the value
     * the write declares, so guessing it would silently mis-clamp a Fahrenheit dial.
     */
    public int readTempUnitNow() {
        if (isDiLink5BridgeConsumer()) {
            BydVehicleData bridge = diLink5AutomationFallback();
            return bridge != null
                    ? normalizeAcTemperatureUnit(bridge.tempUnit, true)
                    : BydVehicleData.UNAVAILABLE;
        }
        if (acDevice != null) {
            Object unit = BydDeviceHelper.callGetter(acDevice, "getTemperatureUnit");
            if (unit instanceof Number) {
                return normalizeAcTemperatureUnit(
                        ((Number) unit).intValue(), isDiLink5Vehicle());
            }
        }
        BydVehicleData bridge = diLink5AutomationFallback();
        return bridge != null
                ? normalizeAcTemperatureUnit(
                        bridge.tempUnit, isDiLink5Vehicle())
                : BydVehicleData.UNAVAILABLE;
    }

    static int normalizeAcTemperatureUnit(int unit, boolean diLink5) {
        return diLink5 && isDiLink5UnavailableRail(unit)
                ? BydVehicleData.UNAVAILABLE : unit;
    }

    /**
     * The display unit implied by an already-validated setpoint READING, used when
     * {@code getTemperatureUnit()} doesn't answer.
     *
     * <p>Sound because the two dial bands are disjoint — 17..33 C ends far below 64..91 F — so a
     * reading can only belong to one of them. This matters: falling back to Celsius on an
     * unreadable unit would clamp a legitimate 73 F step down to 33, yanking the dial across the
     * scale. Inferring from the value keeps the step correct on a trim whose unit getter is
     * dormant but whose dial reads fine.
     *
     * @return the unit constant, or {@link BydVehicleData#UNAVAILABLE} if [setpoint] is in neither band
     */
    static int inferUnitFromSetpoint(int setpoint) {
        if (setpoint >= AC_SETPOINT_MIN_C && setpoint <= AC_SETPOINT_MAX_C) return 1;  // non-zero = Celsius
        if (setpoint >= AC_SETPOINT_MIN_F && setpoint <= AC_SETPOINT_MAX_F) return TEMP_UNIT_FAHRENHEIT;
        return BydVehicleData.UNAVAILABLE;
    }

    static int resolveAcTemperatureUnit(
            int reportedUnit, int currentSetpoint, boolean diLink5) {
        reportedUnit = normalizeAcTemperatureUnit(reportedUnit, diLink5);
        if (reportedUnit != BydVehicleData.UNAVAILABLE) return reportedUnit;
        return diLink5 ? inferUnitFromSetpoint(currentSetpoint) : 1;
    }

    /** Clamp a setpoint into the dial range for [unit] (mirrors the OEM's own clamp). */
    public static int clampSetpoint(int value, int unit) {
        boolean f = unit == TEMP_UNIT_FAHRENHEIT;
        int min = f ? AC_SETPOINT_MIN_F : AC_SETPOINT_MIN_C;
        int max = f ? AC_SETPOINT_MAX_F : AC_SETPOINT_MAX_C;
        return value < min ? min : value > max ? max : value;
    }

    /**
     * Raw {@code getLightStatus(type)} read, or {@link BydVehicleData#UNAVAILABLE} when the
     * device did not answer. Returning UNAVAILABLE rather than 0 is deliberate: 0 is the SDK's
     * {@code LIGHT_STATE_OFF}, so a miss reported as 0 is a FABRICATED "that lamp is off" —
     * which the callers then publish as a real state transition. Callers must check.
     */
    int getLightStatus(int position) {
        Object val = BydDeviceHelper.callGetter(lightDevice, "getLightStatus", position);
        if (!(val instanceof Number)) return BydVehicleData.UNAVAILABLE;
        int raw = ((Number) val).intValue();
        return (raw == 0 || raw == 1) ? raw : BydVehicleData.UNAVAILABLE;
    }

    void collectAdas(BydVehicleData.Builder b) {
        if (isDiLink5Vehicle()) {
            b.speedLimitWarningKnown(false);
        }
        if (adasDevice == null) return;
        try {
            // Read the SLW state id first (raw 2 = on); if this trim doesn't expose it,
            // fall back to the reference-confirmed ISLA status id (raw 1 = on). Each id
            // has its OWN on-value convention, so we compare against the right one.
            // A bare `>= 0` admitted the 65535 not-available rail, which is neither "on" value and so
            // published a confident "speed-limit warning OFF" from an unset register — and
            // speedLimitWarning is a plain boolean with no unavailable state to fall back to.
            //
            // SLW is 1=off / 2=on, matching the event handler's `iVal > 0 && iVal < 3`.
            int slw = BydDeviceHelper.callGetSingle(adasDevice, BydFeatureIds.ADAS_SLW_FUNC_SWITCH_STATE);
            if (slw == 1 || slw == 2) {
                b.speedLimitWarning(slw == 2);
            } else {
                // ISLA's encoding is UNSETTLED and deliberately left as-is: this read treats 1 as
                // "on", while setSpeedLimitWarning writes 1=off/2=on to the same axis. Only the rail
                // filter is added here (0..2 keeps every value the old `>= 0` accepted as
                // meaningful) — changing the 1/2 interpretation on a guess would silently invert a
                // working trim. Settle it on-device by reading this id after toggling in the OEM UI.
                int isla = BydDeviceHelper.callGetSingle(adasDevice, BydFeatureIds.ADAS_ISLA_SWITCH_STATUS);
                if (isla >= 0 && isla <= 2) b.speedLimitWarning(isla == 1);
            }
        } catch (Exception e) {
            logger.debug("collectAdas error: " + e.getMessage());
        }
    }

    void collectSettings(BydVehicleData.Builder b) {
        boolean diLink5 = isDiLink5Vehicle();
        if (diLink5) {
            b.ambientColourKnown(false);
        }
        int[] seatHeat = new int[2];
        int[] seatCool = new int[2];
        if (diLink5) {
            java.util.Arrays.fill(seatHeat, BydVehicleData.UNAVAILABLE);
            java.util.Arrays.fill(seatCool, BydVehicleData.UNAVAILABLE);
            int[] ventilationSupport = new int[2];
            java.util.Arrays.fill(
                    ventilationSupport, BydVehicleData.UNAVAILABLE);
            for (int i = 0; i < ventilationSupport.length; i++) {
                Boolean supported = probeDiLink5SeatVentilationSupport(i + 1);
                if (supported != null) {
                    ventilationSupport[i] = supported.booleanValue() ? 1 : 0;
                }
            }
            b.seatHeat(seatHeat)
                    .seatCool(seatCool)
                    .seatVentilationSupport(ventilationSupport)
                    .seatClimateAtMs(0L);
        }
        if (settingDevice == null) return;
        try {
            int seatClimateReadCount = 0;
            // SDK returns 1=off, 2=low, 3=high — normalize to 0/1/2 for the wire format.
            // Legacy displays retain their zero fallback; DiLink 5 keeps each unread
            // channel unavailable while allowing the channels that did answer to stay fresh.
            for (int i = 0; i < 2; i++) {
                Object heat = BydDeviceHelper.callGetter(settingDevice, "getSeatHeatingState", i + 1);
                if (heat instanceof Number) {
                    int v = ((Number) heat).intValue() - 1;
                    if (v >= 0 && v <= 2) {
                        seatHeat[i] = v;
                        seatClimateReadCount++;
                    }
                }
                Object cool = BydDeviceHelper.callGetter(settingDevice, "getSeatVentilatingState", i + 1);
                if (cool instanceof Number) {
                    int v = ((Number) cool).intValue() - 1;
                    if (v >= 0 && v <= 2) {
                        seatCool[i] = v;
                        seatClimateReadCount++;
                        if (diLink5 && v > 0) {
                            markDiLink5SeatVentilationSupported(i + 1);
                        }
                    }
                }
            }
            b.seatHeat(seatHeat).seatCool(seatCool);
            boolean seatClimateFresh = diLink5
                    ? seatClimateReadCount > 0
                    : seatClimateReadCount == 4;
            b.seatClimateAtMs(seatClimateFresh ? System.currentTimeMillis() : 0L);
            int wheelHeat = getSteeringWheelHeatingState();
            if (wheelHeat != BydVehicleData.UNAVAILABLE) b.steeringWheelHeat(wheelHeat);
            int childPresenceDetection = diLink5
                    ? readDiLink5ChildPresenceDetection()
                    : BydDeviceHelper.callGetSingle(
                            settingDevice,
                            BydFeatureIds.SETTING_CPD_SWITCH_STATUS);
            // Domain 1=on, 2=off, 3=delay — the SAME range the event handler for this id enforces.
            // A bare `>= 0` also admitted 0 (unpopulated) and 65535 (the not-available rail), and
            // the API then reports "detection disabled" for a car that never answered.
            if (isChildPresenceDetectionValue(childPresenceDetection)) {
                b.childPresenceDetection(childPresenceDetection);
            }
            // Interior ambient colour. The "all area" query does not report reliably;
            // read the FRONT (area 1) colour as the representative value. 1-based index.
            Object ambient = BydDeviceHelper.callGetter(settingDevice, "getIALColor", 1);
            if (ambient instanceof Number) {
                int c = ((Number) ambient).intValue();
                if (c >= 1 && c <= 31) b.ambientColour(c);
            }
            // NOTE: the ambient MAIN SWITCH readback lives in collectLight, not here — it uses
            // lightDevice + the carsettings provider, and this method early-returns when the
            // SETTING device is absent, which would have left it permanently unpublished on
            // such a trim.
        } catch (Exception e) {
            logger.debug("collectSettings error: " + e.getMessage());
        }
    }

    /**
     * 0.1.43.25: powerLevel einmal live vom Gerät (für Abschalt-Befehle am CloudPowerGate), ohne den Speicher zu
     * ändern. {@link BydVehicleData#UNAVAILABLE}, wenn das Gerät fehlt oder nichts liefert.
     */
    public int readPowerLevelLive() {
        try {
            Object pl = BydDeviceHelper.callGetter(bodyworkDevice, "getPowerLevel");
            if (pl instanceof Number) return ((Number) pl).intValue();
        } catch (Throwable ignored) {
            // nicht lesbar
        }
        return BydVehicleData.UNAVAILABLE;
    }

    /** Read the SOC target without polling the rest of the display-only settings. */
    void collectSocTarget(BydVehicleData.Builder b) {
        if (settingDevice == null) return;
        int target = readSocTarget();
        if (target >= SOC_TARGET_MIN && target <= SOC_TARGET_MAX) {
            b.socTargetPercent(target);
        }
    }

    void collectPower(BydVehicleData.Builder b) {
        if (powerDevice == null) return;
        try {
            // BYDAutoPowerDevice is a singleton that may have been initialized by another daemon
            // with a null/stale context. Force-update the internal context before calling methods.
            ensureDeviceContext(powerDevice);
            
            Object mcu = BydDeviceHelper.callGetter(powerDevice, "getMcuStatus");
            if (mcu instanceof Number) b.mcuStatus(((Number) mcu).intValue());
            // NOTE: getBatteryRemainPowerEV() intentionally NOT called here.
            // On PHEVs (Sealion 6 DM-i), the PowerDevice EV subsystem returns stale kWh
            // values when the ICE is running. We rely on Statistic/Bodywork paths for
            // remaining kWh on both BEVs and PHEVs.
        } catch (Exception e) {
            logger.debug("collectPower error: " + e.getMessage());
        }
    }

    boolean isPhev(BydVehicleData.Builder b) {
        return computeIsPhev();
    }

    boolean isPhev(BydVehicleData snapshot) {
        return computeIsPhev();
    }

    /**
     * Public drivetrain accessor for callers outside this class (TripDetector,
     * TripAnalyticsManager, API handlers). Reuses the cached probe with the
     * same {@link #DRIVETRAIN_REPROBE_MS} TTL so a hot path call doesn't hit
     * reflection. Returns true for PHEV/HEV, false for BEV/unknown.
     */
    public boolean isPhevPublic() {
        return computeIsPhev();
    }

    /** Accurate capability name for new callers; HEV and PHEV are intentionally one bucket. */
    public boolean isFuelCapableHybridPublic() {
        return computeIsPhev();
    }

    boolean computeIsPhev() {
        // The cache check and the establishment write are one transaction. Without this lock, two
        // startup callers can both pass the UNKNOWN check, perform the same sentinel-only probe,
        // and let the second caller mistake the first caller's provisional BEV write for an
        // independent confirmation. Keep this off the collector monitor: engine callbacks can
        // probe while holding chargingEdgePublishLock, whereas collectAll takes the collector
        // monitor before that lock.
        synchronized (drivetrainProbeLock) {
            return computeIsPhevLocked();
        }
    }

    private boolean computeIsPhevLocked() {
        long now = System.currentTimeMillis();
        if (cachedDrivetrain != DRIVETRAIN_UNKNOWN
                && (now - lastDrivetrainProbeMs) < DRIVETRAIN_REPROBE_MS) {
            if (cachedDrivetrain == DRIVETRAIN_PHEV) {
                establishedDrivetrain = DRIVETRAIN_PHEV;
            }
            return cachedDrivetrain == DRIVETRAIN_PHEV;
        }

        // ── Pre-probe: capacity-based PHEV gate ────────────────────────────
        // If the daemon has already locked in a known small (<30 kWh) nominal
        // pack — typically because the user picked a Sealion 6 / Song / Tang
        // DM-i in the model selector — that signal is far stronger than the
        // live fuel HAL probes. The fuel HAL on these PHEVs goes through a
        // warm-up period where getFuelPercentageValue / getFuelDrivingRangeValue
        // can BOTH return BMS sentinels (255/2046/etc), which the
        // sentinel-AND-sentinel branch below would incorrectly latch as BEV
        // for 60s. That regression dropped fuel-percent display on PHEVs in
        // v17. Restoring the v12-era capacity-first behaviour: small known
        // nominal → PHEV verdict, full TTL.
        //
        // Inverse risk (BEV with <30 kWh nominal) is ~zero — the smallest BYD
        // BEV is the Atto 3 at 49.9 kWh. Capacity sub-30 kWh uniquely names a
        // PHEV pack across the catalog.
        double knownNominal = 0;
        try {
            at.greenchili.surfmate.abrp.SohEstimator sohEst =
                at.greenchili.surfmate.monitor.SocHistoryDatabase.getInstance().getSohEstimator();
            if (sohEst != null) knownNominal = sohEst.getNominalCapacityKwh();
        } catch (Exception ignored) {}
        if (knownNominal > 0 && knownNominal < 30.0) {
            cachedDrivetrain = DRIVETRAIN_PHEV;
            establishedDrivetrain = DRIVETRAIN_PHEV;
            lastDrivetrainProbeMs = now;
            logger.info("computeIsPhev → PHEV (capacity-gate, nominal="
                + String.format("%.1f", knownNominal) + " kWh)");
            return true;
        }

        boolean fuelPctSentinel = false;
        boolean fuelRangeSentinel = false;
        boolean fuelPctReal = false;
        boolean fuelRangeReal = false;
        int fuelPctRaw = Integer.MIN_VALUE;
        int fuelRangeRaw = Integer.MIN_VALUE;
        if (statisticDevice != null) {
            try {
                Object fp = BydDeviceHelper.callGetter(statisticDevice, "getFuelPercentageValue");
                if (fp instanceof Number) {
                    int v = ((Number) fp).intValue();
                    fuelPctRaw = v;
                    if (isBevFuelSentinel(v)) fuelPctSentinel = true;
                    // 0 is intentionally NOT counted as "real" — a BEV that
                    // happens to return 0 instead of a sentinel would falsely
                    // classify as PHEV. PHEVs with truly empty tanks will be
                    // caught by fuelRangeReal once driven, or by the capacity
                    // fallback in the meantime.
                    else if (v > 0 && v <= 100) fuelPctReal = true;
                }
            } catch (Exception ignored) {}
            try {
                Object fr = BydDeviceHelper.callGetter(statisticDevice, "getFuelDrivingRangeValue");
                if (fr instanceof Number) {
                    int v = ((Number) fr).intValue();
                    fuelRangeRaw = v;
                    if (isBevFuelSentinel(v)) fuelRangeSentinel = true;
                    else if (v > 0 && v < 1500) fuelRangeReal = true;
                }
            } catch (Exception ignored) {}
        }
        // PHEV: at least one fuel signal returns a real, non-zero, non-sentinel
        // value AND the other is either real or at a sentinel (i.e. NOT a real
        // value claiming the opposite — that would indicate firmware lying).
        // BEV: both signals at sentinel.
        // Otherwise: defer to capacity heuristic, don't cache.
        if (fuelPctReal && fuelRangeReal) {
            cachedDrivetrain = DRIVETRAIN_PHEV;
            establishedDrivetrain = DRIVETRAIN_PHEV;
            lastDrivetrainProbeMs = now;
            logger.info("computeIsPhev → PHEV (fuelPct=" + fuelPctRaw
                + ", fuelRange=" + fuelRangeRaw + ")");
            return true;
        }
        if (fuelPctSentinel && fuelRangeSentinel) {
            boolean repeatedBevProbe = cachedDrivetrain == DRIVETRAIN_BEV
                    && lastDrivetrainProbeMs > 0L;
            cachedDrivetrain = DRIVETRAIN_BEV;
            if (establishedDrivetrain != DRIVETRAIN_PHEV && repeatedBevProbe) {
                establishedDrivetrain = DRIVETRAIN_BEV;
            }
            lastDrivetrainProbeMs = now;
            logger.info("computeIsPhev → BEV (both fuel signals at sentinel: pct="
                + fuelPctRaw + ", range=" + fuelRangeRaw + "; raw-power verdict="
                + (establishedDrivetrain == DRIVETRAIN_BEV
                    ? "established" : "provisional") + ")");
            return false;
        }
        // One real + one sentinel is the "PHEV with empty tank or 0 km" case.
        // Cache as PHEV with a SHORTER TTL so a transient HAL miss self-heals
        // quickly. Without the cache, every isPhev() call re-runs both
        // reflection probes — onFuelPercentageChanged fires at HAL rate.
        if ((fuelPctReal && fuelRangeSentinel) || (fuelRangeReal && fuelPctSentinel)) {
            cachedDrivetrain = DRIVETRAIN_PHEV;
            establishedDrivetrain = DRIVETRAIN_PHEV;
            // 5s TTL via lastDrivetrainProbeMs offset trick: pretend the probe
            // happened (DRIVETRAIN_REPROBE_MS - 5000) ms ago, so the next call
            // in >5s will re-probe.
            lastDrivetrainProbeMs = now - (DRIVETRAIN_REPROBE_MS - 5_000);
            logger.info("computeIsPhev → PHEV (mixed signals: pct=" + fuelPctRaw
                + ", range=" + fuelRangeRaw + ") — short TTL re-probe");
            return true;
        }
        // Capacity gate already ran above with knownNominal < 30. Fall through
        // here only when nominal isn't known yet OR is >=30 (BEV-sized) — both
        // resolve to BEV verdict, deliberately uncached so the next probe can
        // re-evaluate once SohEstimator picks up a real nominal.
        logger.info("computeIsPhev → BEV (no fuel signals, no small nominal: "
            + "pct=" + fuelPctRaw + ", range=" + fuelRangeRaw
            + ", nominal=" + String.format("%.1f", knownNominal) + " kWh) — uncached");
        return false;
    }

    static boolean isBevFuelSentinel(int v) {
        return v == 255 || v == 254 || v == 511 || v == 1023
            || v == 2046 || v == 2047 || v == 4095
            || v == 65534 || v == 65535;
    }

    /**
     * True when a raw {@code getFuelDrivingRangeValue()} reading is a real range
     * rather than a sentinel/rail. Zero is accepted — an empty tank genuinely has
     * no petrol range, and reporting that is more honest than blanking the field.
     */
    static boolean isPlausibleFuelRangeKm(int raw) {
        // Bound only. Do NOT consult isBevFuelSentinel here: that set is for the
        // 0..100 PERCENT domain, and it contains 254/255/511/1023 — all ordinary
        // petrol ranges in km for a DM-i tank. Rejecting them dropped real
        // readings. The rails that matter for a range field (2046/2047/4095 and
        // the 16-bit ones) are already excluded by the 1200 km bound.
        return raw >= 0 && raw <= MAX_PLAUSIBLE_FUEL_RANGE_KM;
    }

    private void ensureDeviceContext(Object device) {
        if (device == null || context == null) return;
        try {
            // Walk up to AbsBYDAutoDevice and set mContext
            Class<?> cls = device.getClass();
            while (cls != null && cls != Object.class) {
                try {
                    java.lang.reflect.Field contextField = cls.getDeclaredField("mContext");
                    contextField.setAccessible(true);
                    Object currentCtx = contextField.get(device);
                    if (currentCtx == null) {
                        contextField.set(device, context);
                        logger.info("Fixed null context on " + device.getClass().getSimpleName());
                    }
                    return;
                } catch (NoSuchFieldException e) {
                    cls = cls.getSuperclass();
                }
            }
        } catch (Exception e) {
            logger.debug("ensureDeviceContext failed: " + e.getMessage());
        }
    }

    /**
     * 0.1.22 (Koordination, Gurtsensor-Log-Spam): Die Gurt-Diagnosen schrieben bisher stur alle 30 s eine Zeile, auch
     * wenn sich nichts änderte (≈ 5800 Zeilen/Tag). Jetzt nur bei geänderten Werten (frühestens nach 30 s) und sonst
     * höchstens alle 30 min als Lebenszeichen.
     */
    static boolean gurtLogFaellig(String neu, String alt, long jetzt, long letzt) {
        if (jetzt - letzt < GURT_LOG_MIN_MS) return false;
        return !neu.equals(alt) || jetzt - letzt >= GURT_LOG_HERZSCHLAG_MS;
    }

    private Method resolveSeatbeltStatusMethod() {
        if (seatbeltStatusMethodResolved) return seatbeltStatusMethod;
        Method m = null;
        try {
            if (instrumentDevice != null) {
                m = instrumentDevice.getClass().getMethod("getSafetyBeltStatus", int.class);
            }
        } catch (Throwable ignored) { /* absent on this trim → fall back to feature-id */ }
        seatbeltStatusMethod = m;
        seatbeltStatusMethodResolved = true;
        if (m != null) logger.info("collectSafetyBelt: using BYDAutoInstrumentDevice.getSafetyBeltStatus(int) (telemetry-overlay path)");
        return m;
    }

    /**
     * Read one seat's raw seatbelt state by AREA (1 = driver / main, 2 = passenger / deputy).
     *
     * <p>PRIMARY: the dedicated {@code BYDAutoInstrumentDevice.getSafetyBeltStatus(int area)}
     * method — the exact call the telemetry-recording overlay uses and which is confirmed to
     * return LIVE per-seat state on this firmware. The prior automation read used the generic
     * {@code get(int[],Class)} feature-id channel (INSTRUMENT_DD_*_SAFETYBELT_STATE) instead,
     * which does NOT return a live value here, so the seatbelt state never transitioned and an
     * "On Change Seatbelt" automation never fired (while the test/play button, which bypasses
     * the trigger, worked). FALLBACK: the feature-id read, for a trim where the named method is
     * absent. Returns {@link Integer#MIN_VALUE} on any miss (→ sanitizeSeatbelt → UNAVAILABLE). */
    private int readInstrumentSeatbelt(int area, int featureId) {
        Method m = resolveSeatbeltStatusMethod();
        if (m != null) {
            try {
                Object r = m.invoke(instrumentDevice, area);
                if (r instanceof Number) return ((Number) r).intValue();
            } catch (Throwable t) {
                logger.debug("getSafetyBeltStatus(area=" + area + ") failed: " + t.getMessage());
            }
        }
        // Fallback: generic feature-id read.
        return BydDeviceHelper.getIntValue(
                BydDeviceHelper.callGet(instrumentDevice, featureId, Integer.class));
    }

    /** Read the dedicated belt device. A real 0/1 here is authoritative. */
    static int readDedicatedSeatbeltState(Object device, int area) {
        Object value = BydDeviceHelper.callGetter(device, "getSafetyBeltStatus", area);
        return value instanceof Number
                ? sanitizeSeatbelt(((Number) value).intValue(), false)
                : BydVehicleData.UNAVAILABLE;
    }

    /**
     * Read per-seat seatbelt buckled/unbuckled state.
     *
     * <p>Prefers the dedicated SafetyBelt device's {@code getSafetyBeltStatus(area)} result.
     * If unavailable, falls back to the Instrument getter used by the recording overlay, then
     * to the instrument feature ID. Areas are 1 = driver/main and 2 = passenger/deputy.
     *
     * <p>Each raw read is sanitized (mask low 16 bits, drop failure codes + INVALID(2)) to
     * a 2-slot array: index 0 = driver, index 1 = passenger, each {@code 0 = unbuckled},
     * {@code 1 = buckled}, or {@link BydVehicleData#UNAVAILABLE} when unknown/dropped — so a
     * consumer can tell "unbuckled" from "no reading".
     */
    void collectSafetyBelt(BydVehicleData.Builder b) {
        // Either device can provide belt state; occupancy still comes from SafetyBelt.
        if (safetyBeltDevice != null || instrumentDevice != null) {
            try {
                // Single shared read (see readSeatbeltPair): authoritative dedicated source,
                // with the guarded Instrument path as fallback.
                // Only publish when at least one seat gave a real reading, so a trim that doesn't
                // expose these feature-ids leaves seatbeltStatus null (unseeded) rather than a pair
                // of UNAVAILABLE sentinels.
                int[] belts = readSeatbeltPair();
                if (belts != null) {
                    b.seatbeltStatus(belts);
                }
            } catch (Exception e) {
                logger.debug("collectSafetyBelt error: " + e.getMessage());
            }
        }
        // Seat occupancy (someone present) — separate from belt state. Shared read with the
        // fast poll (see readOccupantsNow); null when no seat gave a real reading, so the
        // snapshot field stays unseeded rather than holding a pair of sentinels.
        int[] occupants = readOccupantsNow();
        if (occupants != null) {
            b.passengerDetection(occupants);
        }
    }

    /**
     * On-demand LIVE per-seat seatbelt read for the fast automation poll ({@link
     * at.greenchili.surfmate.automation.condition.SeatbeltEvent}) — the belt equivalent of
     * {@link #readTurnNow()}. Reads both seats through the same dedicated-first source selection
     * as {@link #collectSafetyBelt}, so the fast path and the 5s poll agree exactly. Returns a
     * 2-slot array {index 0 = driver, 1 = passenger}, each {@code 0=unbuckled / 1=buckled /
     * }{@link BydVehicleData#UNAVAILABLE}, or {@code null} when neither device reports a value.
     *
     * <p>Called on the SeatbeltEvent poll thread (not the BydDataPoll thread). Passenger state is
     * resolved by the synchronized {@link PassengerSeatbeltTracker}: an ambiguous {@code 1} is
     * withheld until a closed-door {@code 0} establishes the passenger session. A working
     * occupancy source may block that session when it positively reports an empty seat; an
     * unavailable source fails open. Opening the passenger door ends the session before the getter
     * can rebound to a false buckle.
     */
    public int[] readSeatbeltsNow() {
        if (isDiLink5BridgeConsumer()) {
            BydVehicleData bridge = diLink5AutomationFallback();
            return bridge != null && bridge.seatbeltStatus != null
                    ? java.util.Arrays.copyOf(
                            bridge.seatbeltStatus, bridge.seatbeltStatus.length)
                    : null;
        }
        int[] direct = readSeatbeltPair();
        if (direct != null) return direct;
        BydVehicleData bridge = diLink5AutomationFallback();
        return bridge != null && bridge.seatbeltStatus != null
                ? java.util.Arrays.copyOf(bridge.seatbeltStatus, bridge.seatbeltStatus.length)
                : null;
    }

    /**
     * THE single seatbelt read — shared by the 5s telemetry poll ({@link #collectSafetyBelt})
     * and the 500ms fast poll ({@link #readSeatbeltsNow} → {@code SeatbeltEvent}) so both paths
     * publish identical edges. Prefers the dedicated belt device; only its Instrument fallback
     * needs the ambiguity guards below.
     *
     * <ol>
     *   <li><b>Driver best-effort mapping</b> ({@link #sanitizeSeatbelt(int, boolean)} with
     *       {@code driverBestEffort=true}): the driver's unbuckle → cooling-OFF (the ELSE) never
     *       fired because the strict sanitize dropped the driver's off-code to UNAVAILABLE, so no
     *       "off" edge published. Treating driver INVALID(2) as unbuckled surfaces that edge.</li>
     *   <li><b>Passenger occupancy gate</b>: the front-passenger belt sensor floats 0↔1 on an
     *       EMPTY seat, which strobed a passenger-belt automation on/off. When the seat is
     *       confirmed empty ({@code getPassengerStatus(1) == NOBODY} — area 1 is the front
     *       passenger, see {@link #OCCUPANT_AREA_FRONT_PASSENGER}; 2 would be second-row LEFT)
     *       we force the passenger belt
     *       to a stable UNBUCKLED(0) — no one is there to buckle, so it can't flap. Only a real,
     *       occupied-seat transition drives the automation. When occupancy is unknown we don't
     *       gate (fail-open), so a trim without the occupancy getter behaves as before.</li>
     *   <li><b>Passenger de-glitch</b>: on affected firmware the passenger getter's {@code 1} is
     *       ambiguous. Withhold it until a closed-door {@code 0} establishes the current passenger
     *       session. A confirmed-empty occupancy reading blocks or revokes that trust, while an
     *       unavailable occupancy source fails open so trims without the sensor can still detect
     *       {@code 0→1}. Opening the passenger door also ends that trust.
     *       A typed SDK callback is an observed edge and temporarily overrides a lagging getter.</li>
     * </ol>
     *
     * Returns a 2-slot array {index 0 = driver, 1 = passenger}, each {@code 0=unbuckled /
     * 1=buckled /} {@link BydVehicleData#UNAVAILABLE}, or {@code null} when neither seat gave a
     * real reading.
     */
    public int[] readSeatbeltPair() {
        // The lock covers ONLY the memo check and the store — never the HAL read. Three threads
        // reach here (the 5s/90s BydDataPoll, the 500ms SeatbeltEvent poll, and the belt-status
        // binder callback); holding a monitor across three reflective binder calls would let one
        // wedged HAL read stall the fast safety poll, and risks lock inversion against the SDK's
        // own monitors on the callback thread. Two threads racing the same expiry can therefore
        // both read and each advance a debounce streak once — the pre-existing benign race these
        // counters are already documented to tolerate (a one-tick skew, never a wrong state).
        // What the memo removes is the SAME-THREAD double read (pollSeatbelts then
        // pollDriverOccupant within one tick), which is the actual waste and the actual
        // double-advance. The store is guarded so the loser of such a race can never overwrite
        // the newer sample.
        long startedAtMs;
        long startedGen;
        synchronized (seatbeltPairLock) {
            int[] memo = memoIfFresh(System.currentTimeMillis());
            // Copy out: callers must not be able to mutate the shared memo. null is a real
            // result ("no reading") and is memoized as such.
            if (memo != null) return memo.length == 0 ? null : memo.clone();
            // Stamp taken BEFORE the read so the store below can tell whose sample is newer.
            // Stamping after would let a slow reader overwrite a newer sample with its older
            // one, serving stale belt state for a further TTL.
            startedAtMs = System.currentTimeMillis();
            startedGen = seatbeltPairGeneration;
        }
        int[] fresh = readSeatbeltPairUncached();
        synchronized (seatbeltPairLock) {
            // Store only if (a) no invalidation happened while we were reading — otherwise a read
            // that began before an edge-driven invalidate would resurrect its pre-edge value —
            // and (b) our sample started no earlier than the one already held.
            if (startedGen == seatbeltPairGeneration && startedAtMs >= seatbeltPairMemoAtMs) {
                // EMPTY_SEATBELT_PAIR encodes a memoized null so "no entry" and "null was read"
                // stay distinguishable without a second flag.
                seatbeltPairMemo = (fresh == null) ? EMPTY_SEATBELT_PAIR : fresh;
                seatbeltPairMemoAtMs = startedAtMs;
            }
        }
        return fresh == null ? null : fresh.clone();
    }

    /** The memoized pair when still inside the TTL, else null. Caller must hold
     *  {@link #seatbeltPairLock}. A zero-length array means "null was memoized". */
    private int[] memoIfFresh(long now) {
        if (seatbeltPairMemoAtMs == 0 || seatbeltPairMemo == null) return null;
        // now < stamp guards a backwards clock jump (NTP/RTC set), which would otherwise freeze
        // the memo until wall-clock caught up.
        if (now < seatbeltPairMemoAtMs) return null;
        return (now - seatbeltPairMemoAtMs < SEATBELT_PAIR_MEMO_TTL_MS) ? seatbeltPairMemo : null;
    }

    /**
     * Drop the seatbelt memo so the next {@link #readSeatbeltPair} does a real HAL read.
     *
     * <p>For the belt-status binder callback, whose entire purpose is to beat the 500ms poll: an
     * edge landing just after a poll read would otherwise be served the pre-edge memo and wait
     * for the next tick, losing the instant path.
     */
    public void invalidateSeatbeltPairMemo() {
        synchronized (seatbeltPairLock) {
            seatbeltPairMemoAtMs = 0;
            seatbeltPairMemo = null;
            // Bump so an in-flight read that started before this cannot store its pre-edge value.
            seatbeltPairGeneration++;
        }
    }

    /** Accept only the documented passenger area and 0=unbuckled / 1=buckled states. */
    static int normalizePassengerSeatbeltCallback(Object areaValue, Object stateValue) {
        if (!(areaValue instanceof Number) || !(stateValue instanceof Number)) {
            return BydVehicleData.UNAVAILABLE;
        }
        double area = ((Number) areaValue).doubleValue();
        double state = ((Number) stateValue).doubleValue();
        if (area != SEATBELT_AREA_FRONT_PASSENGER || (state != 0.0d && state != 1.0d)) {
            return BydVehicleData.UNAVAILABLE;
        }
        return (int) state;
    }

    static long monotonicGurtMs() {
        return System.nanoTime() / 1_000_000L;
    }

    /** Logzeile schreiben und einen neu geltenden Zustand übernehmen (Tracker, DiLink5, Automationen). */
    void gurtAusgabe(GurtEntpreller.Ausgabe a) {
        if (a.logZeile != null) logger.info(a.logZeile);
        if (!a.zustandGeaendert()) return;
        int state = a.neuerZustand;
        passengerSeatbeltTracker.recordCallback(state);
        invalidateSeatbeltPairMemo();
        try {
            if (isDiLink5ProducerActive()) {
                at.greenchili.surfmate.byd.dilink5.Dilink5TelemetryBridge.publishEvent(
                        "seatbeltPassenger", 0, state);
            } else if (anyReferenced(
                    at.greenchili.surfmate.automation.condition.BydEvent.SEATBELT_PASSENGER)) {
                at.greenchili.surfmate.automation.condition.BydEvent
                        .publishPassengerSeatbeltEdge(state);
            }
        } catch (Throwable t) {
            logger.debug("passenger seatbelt callback publish error: " + t.getMessage());
        }
    }

    /**
     * Nachlauf ohne neuen Callback: nach der Haltezeit den Wert übernehmen, nach dem Ruhefenster das Flattern beenden.
     * Jeder Callback ersetzt die geplanten Läufe (ein eigener, schlafender Thread; kein Takt im Leerlauf).
     */
    void planeGurtNachlauf() {
        try {
            java.util.concurrent.ScheduledExecutorService ex = gurtNachlauf;
            if (ex == null) {
                synchronized (gurtEntpreller) {
                    ex = gurtNachlauf;
                    if (ex == null) {
                        ex = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                            Thread th = new Thread(r, "GurtNachlauf");
                            th.setDaemon(true);
                            return th;
                        });
                        gurtNachlauf = ex;
                    }
                }
            }
            Runnable lauf = () -> {
                try {
                    gurtAusgabe(gurtEntpreller.takt(monotonicGurtMs()));
                } catch (Throwable t) {
                    logger.debug("GurtNachlauf: " + t.getMessage());
                }
            };
            java.util.concurrent.ScheduledFuture<?> alt = gurtNachlaufHalten;
            if (alt != null) alt.cancel(false);
            alt = gurtNachlaufRuhe;
            if (alt != null) alt.cancel(false);
            gurtNachlaufHalten = ex.schedule(lauf, GurtEntpreller.HALTE_MS + 50, java.util.concurrent.TimeUnit.MILLISECONDS);
            gurtNachlaufRuhe = ex.schedule(lauf, GurtEntpreller.FENSTER_MS + 50, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (Throwable t) {
            logger.debug("GurtNachlauf planen: " + t.getMessage());
        }
    }

    /**
     * Opening the passenger door starts a new occupancy lifecycle, so evidence from the previous
     * passenger cannot make a later ambiguous 1 trustworthy.
     */
    void notePassengerDoorStateForSeatbelt(int area, int state) {
        if (area != BODYWORK_AREA_FRONT_PASSENGER
                || (state != BodyworkConstants.STATE_OPEN
                    && state != BodyworkConstants.STATE_CLOSED)) {
            return;
        }
        boolean open = state == BodyworkConstants.STATE_OPEN;
        if (!passengerSeatbeltTracker.onPassengerDoorState(open)) return;

        if (open) {
            passengerEmptyStreak = 0;
            logger.info("Passenger door opened: re-arming seatbelt detection to suppress "
                    + "the empty-seat buckled rebound");
        }
        invalidateSeatbeltPairMemo();
    }

    /**
     * Read only the physical front-passenger door for the passenger-belt session tracker.
     *
     * <p>The regular door fallback is gated by door-automation references. A passenger-belt rule
     * still needs this lifecycle edge, so its 500ms fast poll calls this method before reading the
     * belt. This deliberately does not fan the sample out to door notifications or door
     * automations; it exists only to disambiguate the empty-seat belt getter.
     */
    public void pollPassengerDoorStateForSeatbeltNow() {
        if (isDiLink5BridgeConsumer()) return;
        if (bodyworkDevice == null) return;
        try {
            int state = readDoorOpenState(
                    BODYWORK_AREA_FRONT_PASSENGER, isRightHandDriveForDoorMapping());
            if (!isValidDoorOpenState(state)) return;
            notePassengerDoorStateForSeatbelt(BODYWORK_AREA_FRONT_PASSENGER, state);
        } catch (Throwable t) {
            logger.debug("passenger door state read for seatbelt failed: " + t.getMessage());
        }
    }

    void resetPassengerSeatbeltState() {
        passengerSeatbeltTracker.reset();
        passengerEmptyStreak = 0;
        invalidateSeatbeltPairMemo();
    }

    /** The real HAL read behind {@link #readSeatbeltPair}. Call that, not this — it applies the
     *  per-tick memo that keeps the de-glitch streaks advancing once per tick. */
    private int[] readSeatbeltPairUncached() {
        if (safetyBeltDevice == null && instrumentDevice == null) return null;
        try {
            int driverRaw = Integer.MIN_VALUE;
            int driver = readDedicatedSeatbeltState(safetyBeltDevice, 1);
            boolean driverDedicated = driver != BydVehicleData.UNAVAILABLE;
            // Driver best-effort INVALID(2)→UNBUCKLED mapping, DEBOUNCED. sanitizeSeatbelt with
            // driverBestEffort=true differs from the strict result ONLY in the INVALID(2) case
            // (best→0, strict→UNAVAILABLE), so driverBest != driverStrict precisely identifies an
            // INVALID driver read. Guard the "off" edge behind DRIVER_INVALID_UNBUCKLE_STREAK
            // consecutive INVALID reads: a SINGLE transient INVALID reports UNAVAILABLE (no edge)
            // rather than publishing a spurious unbuckle, while a SUSTAINED INVALID still surfaces
            // the unbuckle edge — preserving the author's premise that INVALID is the driver's
            // genuine off-code (returning UNAVAILABLE outright would reintroduce the original bug).
            if (driver != BydVehicleData.UNAVAILABLE) {
                driverInvalidStreak = 0;
            } else {
                driverRaw = instrumentDevice != null
                        ? readInstrumentSeatbelt(
                                1, BydFeatureIds.INSTRUMENT_DD_MAIN_SAFETYBELT_STATE)
                        : Integer.MIN_VALUE;
                int driverStrict = sanitizeSeatbelt(driverRaw, false);
                int driverBest = sanitizeSeatbelt(driverRaw, true);
                if (driverBest != driverStrict) {                      // driver INVALID(2)
                    if (driverInvalidStreak < DRIVER_INVALID_UNBUCKLE_STREAK) {
                        driverInvalidStreak++;
                    }
                    driver = (driverInvalidStreak >= DRIVER_INVALID_UNBUCKLE_STREAK)
                            ? driverBest : BydVehicleData.UNAVAILABLE;
                } else {
                    driverInvalidStreak = 0;
                    driver = driverStrict;
                }
            }

            int passengerRaw = Integer.MIN_VALUE;
            int passenger = readDedicatedSeatbeltState(safetyBeltDevice, 2);
            boolean passengerDedicated = passenger != BydVehicleData.UNAVAILABLE;
            int passengerOccupant = BydVehicleData.UNAVAILABLE;
            PassengerSeatbeltTracker.Reading passengerReading = null;
            if (passenger != BydVehicleData.UNAVAILABLE) {
                passengerEmptyStreak = 0;
            } else if (instrumentDevice != null) {
                passengerRaw = readInstrumentSeatbelt(
                        2, BydFeatureIds.INSTRUMENT_DD_DEPUTY_SAFETYBELT_STATE);
                int directPassengerOccupant = directFrontPassengerOccupancy();
                boolean passengerReminder = seatbeltReminderActive(REMINDER_BIT_PASSENGER);
                int independentPassengerOccupancy = resolvePassengerOccupancy(
                        directPassengerOccupant,
                        passengerReminder,
                        BydVehicleData.UNAVAILABLE,
                        false);
                passengerReading = passengerSeatbeltTracker.resolveGetter(
                        sanitizeSeatbelt(passengerRaw, false),
                        independentPassengerOccupancy);
                int passengerBelt = passengerReading.beltState;
                passenger = passengerReading.automationState;

                // The instrument fallback can conflate an empty seat with a buckled belt. The
                // tracker uses independent occupancy when available; when it is unavailable, a
                // door-bounded 0 is the only safe evidence that can arm a later 1.
                passengerOccupant = resolvePassengerOccupancy(
                        directPassengerOccupant,
                        passengerReminder,
                        passengerBelt,
                        passengerReading.buckledGetterTrusted);
                if (passengerOccupant == 0) {
                    if (passengerEmptyStreak < PASSENGER_EMPTY_STREAK) passengerEmptyStreak++;
                    if (passengerEmptyStreak >= PASSENGER_EMPTY_STREAK) {
                        passenger = 0;
                    }
                } else {
                    passengerEmptyStreak = 0;
                }
            }

            // Diagnostic (throttled 30s): pin the EXACT raw driver/passenger codes on-device so
            // the best-effort driver mapping above can be replaced with an exact rule once seen.
            long nowMs = System.currentTimeMillis();
            String seatbeltKey = driver + "|" + driverRaw + "|" + driverDedicated + "|" + passenger + "|" + passengerRaw
                    + "|" + passengerDedicated + "|" + passengerOccupant;
            if (gurtLogFaellig(seatbeltKey, lastSeatbeltRawLogKey, nowMs, lastSeatbeltRawLogMs)) {
                lastSeatbeltRawLogMs = nowMs;
                lastSeatbeltRawLogKey = seatbeltKey;
                logger.info("seatbelt: driver=" + driver + " (source="
                        + (driverDedicated ? "dedicated"
                            : instrumentDevice != null ? "instrument" : "unavailable")
                        + ", raw=" + driverRaw + "), passenger=" + passenger + " (source="
                        + (passengerDedicated ? "dedicated"
                            : passengerReading == null ? "unavailable"
                            : passengerReading.callbackAuthoritative ? "callback" : "instrument")
                        + ", raw=" + passengerRaw + ", tracker="
                        + passengerSeatbeltTracker.diagnosticState() + "), passengerOccupant="
                        + passengerOccupant + " (driverInvalidStreak=" + driverInvalidStreak
                        + ", passengerEmptyStreak=" + passengerEmptyStreak + ")");
            }

            if (driver == BydVehicleData.UNAVAILABLE && passenger == BydVehicleData.UNAVAILABLE) {
                return null; // nothing real this tick — don't publish a pair of sentinels
            }
            return new int[]{ driver, passenger };
        } catch (Throwable t) {
            logger.debug("readSeatbeltPair error: " + t.getMessage());
            return null;
        }
    }

    /**
     * Read one seat's occupancy via {@code getPassengerStatus(area)}: 1=SOMEBODY, 0=NOBODY,
     * else {@link BydVehicleData#UNAVAILABLE} (INVALID/unknown).
     *
     * <p>Only an exact 1 or 0 is accepted; every other code (INVALID=2, the 255/254/65535
     * "not available" sentinels, the negative HAL failure codes) reads UNAVAILABLE, so a
     * sentinel can never publish a spurious "occupied"/"empty" edge. No masking here, unlike
     * {@link #sanitizeSeatbelt(int)} — masking would turn Integer.MIN_VALUE into a firm 0.
     *
     * <p>Pass an {@code OCCUPANT_AREA_*} constant — NOT a {@code SAFETY_BELT_AREA_*} one.
     * getPassengerStatus and getSafetyBeltStatus take DIFFERENT area numberings (see
     * {@link #OCCUPANT_AREA_FRONT_PASSENGER}), which is easy to miss because both hang off the
     * same device.
     */
    private int occupantOf(int area) {
        Object s = BydDeviceHelper.callGetter(safetyBeltDevice, "getPassengerStatus", area);
        return normalizePassengerStatus(s);
    }

    /** Map the documented passenger-state domain to an automation-safe occupancy value. */
    static int normalizePassengerStatus(Object value) {
        if (!(value instanceof Number)) return BydVehicleData.UNAVAILABLE;
        double raw = ((Number) value).doubleValue();
        if (raw == 1.0d) return 1;
        if (raw == 0.0d) return 0;
        return BydVehicleData.UNAVAILABLE;
    }

    /**
     * Direct front-passenger occupancy sensor: 1 = someone, 0 = nobody,
     * {@link BydVehicleData#UNAVAILABLE} when it gives no real reading.
     *
     * <p>Reads ONLY {@code getPassengerStatus(}{@link #OCCUPANT_AREA_FRONT_PASSENGER}{@code )} —
     * see that constant for why probing any other area is wrong rather than a fallback.
     *
     * <p><b>No OMS fallback, deliberately.</b> The ADAS
     * {@code OMS_PASSENGER_DETECTION_RESULT} feature looked like a free extra tier, but
     * {@code callGetSingle} cannot distinguish "this HAL does not implement the pair" from a
     * genuine 0: an unrecognised {@code get(deviceType, featureId)} can answer 0, and the SDK's
     * own {@code STATUS_SUCCESS} is 0 (the same trap documented on the mirror-fold read, which
     * only LOGS such a 0 rather than acting on it). Acting on it would hand the seatbelt gate
     * below a confident, fabricated NOBODY on trims that previously published nothing — turning
     * "no data, belt drives directly" into "seat is empty, suppress the belt signal". A silent
     * wrong answer is strictly worse here than no answer.
     *
     * <p>Accepts ONLY an exact 0/1, so a HAL failure code (-1), INVALID(2) or a "not available"
     * sentinel can never publish a spurious occupied/empty edge — the property both the
     * automation events and the passenger seatbelt gate depend on.
     */
    int directFrontPassengerOccupancy() {
        if (safetyBeltDevice == null) return BydVehicleData.UNAVAILABLE;
        int direct = occupantOf(OCCUPANT_AREA_FRONT_PASSENGER);
        noteOccupancySensorReading(direct);
        return direct;
    }

    private void noteOccupancySensorReading(int direct) {
        if (direct == BydVehicleData.UNAVAILABLE) {
            if (occupancyInvalidStreak < OCCUPANCY_DEAD_SENSOR_STREAK) {
                occupancyInvalidStreak++;
            } else if (!occupancyDeadSensorLogged) {
                occupancyDeadSensorLogged = true;
                logger.warn("Front-passenger occupancy sensor returns no valid reading ("
                        + OCCUPANCY_DEAD_SENSOR_STREAK + " consecutive invalid reads) — this trim "
                        + "does not expose getPassengerStatus. 'Seat occupancy (passenger)' "
                        + "automations cannot fire; passenger seatbelt rules use the dedicated "
                        + "belt source when available, otherwise closed-door 0→1 session tracking.");
            }
        } else {
            occupancyInvalidStreak = 0;
        }
    }

    /** Read the passenger belt through the same evidence tracker used by automation publication. */
    private PassengerSeatbeltTracker.Reading readPassengerBeltForOccupancy(
            int independentPassengerOccupancy) {
        int dedicated = readDedicatedSeatbeltState(safetyBeltDevice, 2);
        if (dedicated != BydVehicleData.UNAVAILABLE) {
            return new PassengerSeatbeltTracker.Reading(
                    dedicated, dedicated, true, false);
        }
        int state = BydVehicleData.UNAVAILABLE;
        if (instrumentDevice != null) {
            int raw = readInstrumentSeatbelt(
                    2, BydFeatureIds.INSTRUMENT_DD_DEPUTY_SAFETYBELT_STATE);
            state = sanitizeSeatbelt(raw, false);
        }
        return passengerSeatbeltTracker.resolveGetter(
                state, independentPassengerOccupancy);
    }

    /**
     * User-selected passenger estimate for trims lacking a real occupancy sensor.
     *
     * <p>An active reminder means an unbelted passenger is present. A buckled belt is also
     * treated as present only after the passenger session tracker has established that the
     * getter's buckled value is trustworthy. Before then the firmware can leave an empty seat at
     * the same value. When neither is true, a valid unbuckled belt reports empty. An unknown belt
     * remains unknown so a missing instrument signal cannot manufacture an empty edge.
     */
    static int resolvePassengerOccupancy(int direct, boolean reminderActive, int passengerBelt,
                                         boolean beltEstablished) {
        if (direct != BydVehicleData.UNAVAILABLE) return direct;
        if (reminderActive || (passengerBelt == 1 && beltEstablished)) return 1;
        if (passengerBelt == 0) return 0;
        return BydVehicleData.UNAVAILABLE;
    }

    private int frontPassengerOccupancy() {
        int direct = directFrontPassengerOccupancy();
        boolean reminderActive = seatbeltReminderActive(REMINDER_BIT_PASSENGER);
        int independentPassengerOccupancy = resolvePassengerOccupancy(
                direct,
                reminderActive,
                BydVehicleData.UNAVAILABLE,
                false);
        PassengerSeatbeltTracker.Reading reading =
                readPassengerBeltForOccupancy(independentPassengerOccupancy);
        return resolvePassengerOccupancy(
                direct,
                reminderActive,
                reading.beltState,
                reading.buckledGetterTrusted);
    }

    /**
     * Is the seatbelt-not-fastened reminder ACTIVE for this seat? A firing reminder means the
     * belt is unfastened AND the car believes someone is there to fasten it — so it is a
     * high-confidence "occupied".
     *
     * <p><b>POSITIVE-ONLY, deliberately</b> — mirrors the reference app's
     * {@code seatbeltReminderIndicatesOccupant}, which returns {@code active ? true : null} and
     * never {@code false}. A silent reminder does NOT mean the seat is empty: it is equally
     * silent when the belt is fastened, when the chime has timed out, while parked/ACC-off, and
     * on a trim that never populates the mask. Reporting "empty" from silence would fabricate a
     * firm NOBODY — exactly the failure mode the OMS fallback was rejected for
     * ({@link #frontPassengerOccupancy()}).
     *
     * <p>{@code callGetSingle} collapses every failure to -1, and the SDK's own failure codes are
     * negative, so any negative reading is treated as "no data" rather than a mask of all-ones.
     * A mask of 0 is a legitimate "nothing reminding" and simply yields false (= no positive
     * evidence), never "empty".
     *
     * @return true only when the mask is readable AND this seat's bit is set
     */
    private boolean seatbeltReminderActive(int bitIndex) {
        // Bounds-checked before the read (the reference app checks the same 0..31 range): a shift
        // by a negative or >=32 count in Java silently wraps (n & 31) and would test a bit of a
        // different seat rather than failing.
        if (bitIndex < 0 || bitIndex >= 32) return false;
        if (safetyBeltDevice == null) return false;
        int mask = BydDeviceHelper.callGetSingle(safetyBeltDevice, BydFeatureIds.SAFETYBELT_REMINDER_MASK);
        // Diagnostic (throttled 30s, same idiom as the raw-seatbelt log): the bit LAYOUT is an
        // inference from the reference app's mapPassengerArea (driver=bit 0). Read this on-device
        // with the driver seated + unbelted to confirm bit 0 is the one that lights up.
        long nowMs = System.currentTimeMillis();
        if (gurtLogFaellig(String.valueOf(mask), lastReminderMaskLogKey, nowMs, lastReminderMaskLogMs)) {
            lastReminderMaskLogMs = nowMs;
            lastReminderMaskLogKey = String.valueOf(mask);
            logger.info("seatbelt reminder mask: raw=" + mask
                    + (mask < 0 ? " (unreadable)" : " bits=0b" + Integer.toBinaryString(mask))
                    + " driverBit" + REMINDER_BIT_DRIVER + "="
                    + (mask >= 0 ? ((mask >> REMINDER_BIT_DRIVER) & 1) : -1)
                    + " passengerBit" + REMINDER_BIT_PASSENGER + "="
                    + (mask >= 0 ? ((mask >> REMINDER_BIT_PASSENGER) & 1) : -1));
        }
        // Negative == unreadable/failure (callGetSingle's -1, or a raw SDK failure code). Never
        // bit-test it: Integer.MIN_VALUE and friends would light up arbitrary seat bits.
        //
        // 65535/65534 must be rejected EXPLICITLY: they are the CAN not-available rails, they are
        // POSITIVE (so `mask < 0` misses them) and they are absent from SEATBELT_FAILURE_CODES.
        // Bit-testing 0xFFFF sets every seat bit, so an unset rail would report the driver present
        // and belted forever — and driver occupancy is positive-only, so nothing retracts it. The
        // belt-status path and readKeyInt already filter this rail; only this mask did not.
        if (mask < 0 || mask == 65535 || mask == 65534 || SEATBELT_FAILURE_CODES.contains(mask)) {
            return false;
        }
        return ((mask >> bitIndex) & 1) == 1;
    }

    // Driver presence is inferred, in this order, mirroring the reference app:
    //  tier 1 — reminder mask bit 0 active ⇒ OCCUPIED (seatbeltReminderIndicatesOccupant)
    //  tier 2 — driver belt BUCKLED ⇒ OCCUPIED (inferPresenceFromSeatbelt: beltState==1 → 1)
    //  tier 3 — belt UNBUCKLED ⇒ the reference app says 0, but an unbuckled-yet-present driver
    //           reads identically, so we withhold it entirely (see readDriverOccupancyNow).
    // The ladder lives inline in readDriverOccupancyNow because tier 1 must run even when the
    // instrument device (tier 2's source) is missing.

    /**
     * Live seat-occupancy read — shared by the 5s telemetry poll ({@link #collectSafetyBelt})
     * and the fast occupancy poll, so both publish identical edges. Uses the direct passenger
     * sensor when it supplies 0/1; otherwise the passenger belt/reminder estimate selected for
     * this vehicle (unbuckled=empty, buckled/reminder=occupied).
     *
     * <p><b>SHAPE IS FROZEN AT ONE SLOT.</b> Index 0 = front passenger, from its physical sensor
     * when available or the disclosed belt/reminder estimate otherwise. The driver seat has no
     * sensor and is NOT added here even though
     * {@link #readDriverOccupancyNow()} can now infer it: this array is serialized POSITIONALLY
     * and wholesale by two external consumers — {@code BydVehicleData.toJson}'s
     * {@code extendedSafety.passengerDetection} and the MQTT {@code passenger_detection} topic —
     * so appending a slot would silently redefine an existing published contract for every
     * Home-Assistant/API consumer. The inferred driver value is published only as its own
     * automation event ({@code BydEvent.OCCUPANT_DRIVER}), which is additive.
     *
     * @return a 1-slot array {index 0 = front passenger}, {@code 1=occupied / 0=empty}, or
     *         {@code null} when neither the direct sensor nor belt fallback can read a valid
     *         state. Never contains a sentinel: an unreadable seat yields null rather than an
     *         UNAVAILABLE slot, so the serializers that dump this array wholesale cannot publish
     *         Integer.MIN_VALUE as a seat state.
     */
    public int[] readOccupantsNow() {
        if (isDiLink5BridgeConsumer()) {
            BydVehicleData bridge = diLink5AutomationFallback();
            return bridge != null && bridge.passengerDetection != null
                    ? java.util.Arrays.copyOf(
                            bridge.passengerDetection, bridge.passengerDetection.length)
                    : null;
        }
        if (safetyBeltDevice != null || instrumentDevice != null) {
            try {
                int passenger = frontPassengerOccupancy();
                if (passenger != BydVehicleData.UNAVAILABLE) {
                    return new int[]{ passenger };
                }
            } catch (Throwable t) {
                logger.debug("readOccupantsNow error: " + t.getMessage());
            }
        }
        BydVehicleData bridge = diLink5AutomationFallback();
        return bridge != null && bridge.passengerDetection != null
                ? java.util.Arrays.copyOf(
                        bridge.passengerDetection, bridge.passengerDetection.length)
                : null;
    }

    /**
     * Sample and publish the front-passenger occupancy event from the direct getter.
     *
     * <p>The getter and the typed listener callback share one publication lock. This makes their
     * order explicit: a callback cannot finish after a later direct sample and republish its
     * older value. An unavailable getter remains a no-op, preserving the typed callback as the
     * fallback on trims where the synchronous API only returns INVALID.
     */
    public void pollPassengerOccupancyEvent() {
        synchronized (passengerOccupancyPublishLock) {
            if (!initialized) return;
            int[] occupants = readOccupantsNow();
            if (occupants == null || occupants.length == 0) return;
            long sampleGeneration = passengerOccupancySampleGeneration.incrementAndGet();
            publishPassengerOccupancySample(sampleGeneration, occupants[0]);
        }
    }

    /**
     * Live DRIVER-seat presence, inferred (no occupancy sensor exists for that seat).
     *
     * <p>Returns only the two tiers that are safe to publish as a positive:
     * {@code 1} when the reminder mask says someone is sitting there unbelted, or when the
     * driver belt is buckled. Otherwise {@link BydVehicleData#UNAVAILABLE} — <b>never 0</b>.
     *
     * <p><b>Why "empty" is withheld.</b> An unbuckled driver who is present and an empty seat
     * produce the identical reading (belt 0, reminder silent), so a 0 here would be a guess
     * dressed as a fact. Publishing it would let {@code occupant{seat:driver} == empty} fire
     * while someone is sitting in the seat — worse than the condition simply never matching.
     * The reference app's {@code inferPresenceFromSeatbelt} does return 0 for this case, but it
     * feeds an internal presence heuristic, not a user-visible automation trigger; its
     * reminder tier is likewise positive-only ({@code active ? true : null}).
     *
     * <p>Shares {@link #readSeatbeltPair()}'s sanitized driver reading, so it cannot disagree
     * with the {@code seatbelt{seat:driver}} event and adds at most ONE extra HAL read (the
     * reminder mask) per call.
     *
     * <p><b>The two tiers are independent on purpose.</b> The reminder mask can remain readable
     * even when neither belt getter returns a value, so it is checked first.
     *
     * @return 1 = driver present, or UNAVAILABLE when there is no positive evidence
     */
    public int readDriverOccupancyNow() {
        if (isDiLink5BridgeConsumer()) {
            BydVehicleData bridge = diLink5AutomationFallback();
            return bridge != null && bridge.seatbeltStatus != null
                    && bridge.seatbeltStatus.length > 0
                    && bridge.seatbeltStatus[0] == 1
                    ? 1 : BydVehicleData.UNAVAILABLE;
        }
        try {
            // Tier 1 first, and unconditionally: it needs only the safety-belt device, so it must
            // still run when the instrument device (and therefore the belt tier) is unavailable.
            if (seatbeltReminderActive(REMINDER_BIT_DRIVER)) return 1;
            if (safetyBeltDevice != null || instrumentDevice != null) {
                int[] belts = readSeatbeltPair();
                int driverBelt = belts != null && belts.length > 0
                        ? belts[0] : BydVehicleData.UNAVAILABLE;
                if (driverBelt == 1) return 1;
            }
        } catch (Throwable t) {
            logger.debug("readDriverOccupancyNow error: " + t.getMessage());
        }
        BydVehicleData bridge = diLink5AutomationFallback();
        return bridge != null && bridge.seatbeltStatus != null
                && bridge.seatbeltStatus.length > 0 && bridge.seatbeltStatus[0] == 1
                ? 1 : BydVehicleData.UNAVAILABLE;
    }

    /** Strict sanitize (used for the passenger + every non-driver caller): a raw instrument
     *  seatbelt read → 0 (unbuckled) / 1 (buckled) / {@link BydVehicleData#UNAVAILABLE} (unknown).
     *  Mirrors the OEM firmware's sanitizeSeatbeltState: drop failure codes, then mask &0xFFFF and
     *  drop INVALID(2). See {@link #sanitizeSeatbelt(int, boolean)} for the driver best-effort variant.
     *
     *  <p>ORDER MATTERS: the failure codes are RAW 32-bit negatives (e.g.
     *  Integer.MIN_VALUE, -1, -10011), so they must be tested against the RAW value
     *  BEFORE masking. If tested after &0xFFFF, Integer.MIN_VALUE would mask to 0 and be
     *  mis-reported as "unbuckled" — a spurious belt-off trigger. */
    private static int sanitizeSeatbelt(int raw) {
        return sanitizeSeatbelt(raw, false);
    }

    /**
     * As {@link #sanitizeSeatbelt(int)}, with a per-seat {@code driverBestEffort} switch.
     *
     * <p>Confirmed on this firmware: {@code masked == 1} is BUCKLED (the buckle → seat-cooling
     * "THEN" automation fires reliably for both seats, so a 1 genuinely reaches the engine),
     * and {@code masked == 0} is UNBUCKLED.
     *
     * <p><b>Driver best-effort (driverBestEffort=true).</b> The reported defect: the driver's
     * "unbuckle → cooling OFF" (the ELSE) never fires, while the passenger's does. Since the
     * write path is symmetric and the passenger proves the ELSE mechanism works, the driver's
     * unbuckle raw code is evidently one this strict sanitize was dropping to UNAVAILABLE
     * (INVALID(2) or another non-0/1 masked value) — so no "off" transition was ever published.
     * For the DRIVER channel only we therefore treat INVALID(2) as UNBUCKLED(0): the driver
     * belt idles at a stable BUCKLED(1) while fastened, so its off-state surfacing as INVALID
     * is the most probable dropped code on this trim. This is an inference made without a
     * device reading (see the throttled raw log in {@link #readSeatbeltPair}, which will pin
     * the EXACT code on the next drive); the passenger keeps the strict mapping (its problem
     * is empty-seat oscillation, handled by the occupancy gate, not a stuck-on state).
     */
    private static int sanitizeSeatbelt(int raw, boolean driverBestEffort) {
        if (SEATBELT_FAILURE_CODES.contains(raw)) return BydVehicleData.UNAVAILABLE;
        int masked = raw & 0xFFFF;
        if (masked == 1) return 1;   // buckled (confirmed on this firmware)
        if (masked == 0) return 0;   // unbuckled
        if (masked == 2) {           // INVALID
            // Best-effort: the driver's off-state is dropped here today (the ELSE never
            // fires). Treat driver INVALID as unbuckled so the OFF edge publishes; keep it
            // UNAVAILABLE for the passenger so its empty-seat noise stays "no reading".
            return driverBestEffort ? 0 : BydVehicleData.UNAVAILABLE;
        }
        return BydVehicleData.UNAVAILABLE;
    }

    void refreshDiLink5PressureUnit() {
        if (!isDiLink5Vehicle() || instrumentDevice == null) return;
        try {
            Object value = BydDeviceHelper.callGetEventValue(
                    instrumentDevice, DILINK5_PRESSURE_UNIT_FEATURE_ID);
            if (value == null) {
                value = BydDeviceHelper.callGet(
                        instrumentDevice,
                        DILINK5_PRESSURE_UNIT_FEATURE_ID,
                        Integer.TYPE);
            }
            int unit = BydDeviceHelper.getIntValue(value);
            if (unit >= 1 && unit <= 3) dilink5PressureUnit = unit;
        } catch (Throwable ignored) {}
    }

    static int decodeDiLink5TyrePressureKpa(float raw, int unit) {
        if (Float.isNaN(raw) || Float.isInfinite(raw) || raw <= 0) {
            return BydVehicleData.UNAVAILABLE;
        }
        double kpa;
        switch (unit) {
            case 1: kpa = raw * 10.0; break;       // raw/10 bar
            case 2: kpa = raw * 0.689476; break;   // raw/10 psi
            case 3: kpa = raw; break;              // raw kPa
            default: return BydVehicleData.UNAVAILABLE;
        }
        return kpa >= 100.0 && kpa <= 500.0
                ? (int) Math.round(kpa)
                : BydVehicleData.UNAVAILABLE;
    }

    static int retainFreshDiLink5TyreValue(
            int current, int polled, long nowElapsedMs, long observedAtElapsedMs) {
        return retainFreshDiLink5TyreValue(
                current, polled, nowElapsedMs, observedAtElapsedMs,
                DILINK5_TYRE_MAX_AGE_MS);
    }

    static int retainFreshDiLink5TyreValue(
            int current, int polled, long nowElapsedMs,
            long observedAtElapsedMs, long maxAgeMs) {
        if (polled != BydVehicleData.UNAVAILABLE) return polled;
        long age = nowElapsedMs - observedAtElapsedMs;
        return observedAtElapsedMs > 0L && age >= 0L
                && age <= maxAgeMs
                ? current : BydVehicleData.UNAVAILABLE;
    }

    static int selectDiLink5ChargingGear(
            int snapshotGear, int freshMonitoredGear) {
        if (isValidGearMode(snapshotGear)) return snapshotGear;
        return isValidGearMode(freshMonitoredGear)
                ? freshMonitoredGear : BydVehicleData.UNAVAILABLE;
    }

    static boolean isValidGearMode(int gear) {
        return gear >= at.greenchili.surfmate.monitor.GearMonitor.GEAR_P
                && gear <= at.greenchili.surfmate.monitor.GearMonitor.GEAR_S;
    }

    static boolean isValidTyreTemperatureC(int temperatureC) {
        return temperatureC >= -40 && temperatureC <= 125;
    }

    static int normalizeDiLink5DriveMode(int raw) {
        switch (raw) {
            case 1: return 2; // Eco
            case 2: return 3; // Sport
            case 3: return 1; // Normal
            case 4: return 4; // Snow
            default: return BydVehicleData.UNAVAILABLE;
        }
    }

    static int normalizeDiLink5TyreLeakState(int raw) {
        switch (raw) {
            case 0: return 0;
            case 1: return 2;
            case 2: return 1;
            default: return BydVehicleData.UNAVAILABLE;
        }
    }

    static int normalizeDiLink5TyreStatus(int raw) {
        return !isDiLink5UnavailableRail(raw)
                ? raw : BydVehicleData.UNAVAILABLE;
    }

    int readDiLink5TyrePressureKpa(int area) {
        Object value = BydDeviceHelper.callGetter(
                tyreDevice, "getTyrePressureValueByType", area);
        return value instanceof Number
                ? decodeDiLink5TyrePressureKpa(
                        ((Number) value).floatValue(), dilink5PressureUnit)
                : BydVehicleData.UNAVAILABLE;
    }

    static int[] fourWheelValues(int[] current) {
        if (current != null && current.length >= 4) return current.clone();
        int[] values = new int[4];
        java.util.Arrays.fill(values, BydVehicleData.UNAVAILABLE);
        return values;
    }

    static void clearDiLink5TyreSnapshot(BydVehicleData.Builder b) {
        int[] unavailable = fourWheelValues(null);
        b.tyrePressure(unavailable)
                .tyrePressureState(unavailable.clone())
                .tyreAirLeakState(unavailable.clone())
                .tyreSignalState(unavailable.clone())
                .tyreTemperature(unavailable.clone())
                .tyreSystemState(BydVehicleData.UNAVAILABLE)
                .tyreTemperatureState(BydVehicleData.UNAVAILABLE);
    }

    void resetDiLink5TyreFreshness() {
        for (int i = 0; i < 4; i++) {
            diLink5TyrePressureAt.set(i, 0L);
            diLink5TyrePressureStateAt.set(i, 0L);
            diLink5TyreAirLeakStateAt.set(i, 0L);
            diLink5TyreSignalStateAt.set(i, 0L);
            diLink5TyreTemperatureAt.set(i, 0L);
        }
        diLink5TyreSystemStateAt.set(0L);
        diLink5TyreTemperatureStateAt.set(0L);
    }
}
