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
 * Teil von {@link BydDataCollector}: Schlosszustand, Ladegrenze, AC-Ladestrom, lokaler Ladeplan.
 *
 * <p>Q-5 (0.1.43.41): Die frühere Riesendatei ist nur aufgeteilt, nicht umgebaut. Die Kette
 * {@code BydDataCollectorBasis} → Teilklassen → {@code BydDataCollector} ist ein einziges Objekt;
 * Zustand liegt in der Basis, statische Felder und Typen im Kern. Keine Logik hier ändern,
 * ohne die Codekarte (Abschnitt byd/) zu lesen.
 */
public abstract class BydDataCollectorLadeSteuerung extends BydDataCollectorSteuerung {

    BydDataCollectorLadeSteuerung() {}


    /**
     * Publish the central-lock state to the automation engine as a {@code locked}/
     * {@code unlocked} word, sourced from the OTA rail ({@link #readDoorLockState}). Called
     * from {@link #collectAll} on the always-alive poll loop when an automation references
     * {@link at.greenchili.surfmate.automation.condition.BydEvent#LOCK}. {@code Automations.update}
     * is transition-gated + deduped, so a repeated same-state read no-ops; a genuine
     * lock↔unlock edge fires the trigger. An INVALID/unreadable tick is skipped so we never
     * manufacture a false transition. This is the ACC-agnostic counterpart to the
     * surveillance arm-gate's own lock funnel (which stays ACC-off only, by design) — and it
     * shares that funnel's 2-consecutive-read UNLOCK debounce so a transient OTA misread
     * can't fire a spurious "unlocked" automation.
     */
    synchronized void collectLockState() {
        int state = readDoorLockState();
        boolean locked;
        if (state == DOOR_STATE_LOCK) {
            lockUnlockStreak = 0;
            locked = true;
        } else if (state == DOOR_STATE_UNLOCK) {
            // Debounce the UNLOCK direction: need 2 consecutive reads before publishing.
            if (++lockUnlockStreak < 2) return;
            locked = false;
        } else {
            return; // INVALID/unreadable → no false edge, and don't disturb the streak
        }
        at.greenchili.surfmate.surveillance.Warnungen.schloss(locked, "poll");   // 0.1.43.51
        try {
            if (isDiLink5ProducerActive()) {
                if (state != diLink5DoorLockState) {
                    diLink5DoorLockState = state;
                    at.greenchili.surfmate.byd.dilink5.Dilink5TelemetryBridge.publishEvent(
                            "lock", 0, state);
                }
            } else {
                at.greenchili.surfmate.automation.Automations.update(
                        at.greenchili.surfmate.automation.condition.BydEvent.LOCK,
                        locked ? "locked" : "unlocked");
            }
        } catch (Throwable t) {
            logger.debug("collectLockState publish failed: " + t.getMessage());
        }
    }

    // --- Tailgate ---

    public boolean openTailgate() {
        // Method 1: SettingDevice.voiceCtlBackDoor(1)
        if (settingDevice != null) {
            if (drivingSafetyBlocked(DrivingSafetyGuard.GUARD_TRUNK)) return false;
            if (BydDeviceHelper.invokeFirstAvailableIntMethod(
                    settingDevice, 1, "voiceCtlBackDoor")) {
                logger.info("openTailgate voiceCtlBackDoor(1) invoked");
                return true;
            }
            try {
                if (BydDeviceHelper.sendSetCommand(
                        settingDevice,
                        BydFeatureIds.SETTING_VOICE_CTRL_BACK_DOOR_SET,
                        1)) {
                    return true;
                }
            } catch (Exception e) {
                logger.debug("openTailgate sendSetCommand failed: " + e.getMessage());
            }
        }
        // Method 2: Bodywork BACK_DOOR_TRIGGER
        if (drivingSafetyBlocked(DrivingSafetyGuard.GUARD_TRUNK)) return false;
        try {
            return BydDeviceHelper.sendSetCommand(bodyworkDevice, BydFeatureIds.BODY_BACK_DOOR_TRIGGER, 1);
        } catch (Exception e) {
            logger.debug("openTailgate BACK_DOOR_TRIGGER failed: " + e.getMessage());
            return false;
        }
    }

    public boolean closeTailgate() {
        // Values: 1=open, 2=stop, 3=close.

        // Method 1: SettingDevice sendSetCommand with value 3 (close)
        if (settingDevice != null) {
            if (drivingSafetyBlocked(DrivingSafetyGuard.GUARD_TRUNK)) return false;
            try {
                boolean result = BydDeviceHelper.sendSetCommand(settingDevice, 
                    BydFeatureIds.SETTING_VOICE_CTRL_BACK_DOOR_SET, 3);
                logger.info("closeTailgate sendSetCommand(VOICE_CTRL_BACK_DOOR, 3) result: " + result);
                if (result) return true;
            } catch (Exception e) {
                logger.debug("closeTailgate sendSetCommand failed: " + e.getMessage());
            }

            // Method 1b: Try voiceCtlBackDoor(3) directly
            if (drivingSafetyBlocked(DrivingSafetyGuard.GUARD_TRUNK)) return false;
            if (BydDeviceHelper.invokeFirstAvailableIntMethod(
                    settingDevice, 3, "voiceCtlBackDoor")) {
                logger.info("closeTailgate voiceCtlBackDoor(3) invoked");
                return true;
            }
        }

        // Method 2: Bodywork BACK_DOOR_TRIGGER with value 3 (close)
        if (drivingSafetyBlocked(DrivingSafetyGuard.GUARD_TRUNK)) return false;
        try {
            return BydDeviceHelper.sendSetCommand(bodyworkDevice, BydFeatureIds.BODY_BACK_DOOR_TRIGGER, 3);
        } catch (Exception e) {
            logger.debug("closeTailgate BACK_DOOR_TRIGGER(3) failed: " + e.getMessage());
            return false;
        }
    }

    public boolean stopTailgate() {
        // Values: 1=open, 2=stop, 3=close.

        // Method 1: SettingDevice sendSetCommand with value 2 (stop)
        if (settingDevice != null) {
            try {
                boolean result = BydDeviceHelper.sendSetCommand(settingDevice,
                    BydFeatureIds.SETTING_VOICE_CTRL_BACK_DOOR_SET, 2);
                logger.info("stopTailgate sendSetCommand(VOICE_CTRL_BACK_DOOR, 2) result: " + result);
                if (result) return true;
            } catch (Exception e) {
                logger.debug("stopTailgate sendSetCommand failed: " + e.getMessage());
            }

            // Fallback: voiceCtlBackDoor(2)
            if (BydDeviceHelper.invokeFirstAvailableIntMethod(
                    settingDevice, 2, "voiceCtlBackDoor")) {
                return true;
            }
        }
        try {
            return BydDeviceHelper.sendSetCommand(bodyworkDevice, BydFeatureIds.BODY_BACK_DOOR_TRIGGER, 0);
        } catch (Exception e) {
            logger.debug("stopTailgate BACK_DOOR_TRIGGER failed: " + e.getMessage());
            return false;
        }
    }

    // --- AVAS / Exterior Speaker ---

    /** Get the multimedia device (for direct access by audio test handler). */
    public Object getMultimediaDevice() {
        return multimediaDevice;
    }

    /** Get exterior speaker state: 1=enabled, 0=disabled, null=unavailable or unsupported. */
    public Integer getExteriorSpeakerState() {
        if (multimediaDevice == null) return null;
        try {
            Method m = multimediaDevice.getClass().getMethod("getExteriorSpeakerState");
            Object result = m.invoke(multimediaDevice);
            return (result instanceof Integer) ? (Integer) result : null;
        } catch (NoSuchMethodException e) {
            return null;
        } catch (Exception e) {
            logger.debug("getExteriorSpeakerState failed: " + e.getMessage());
            return null;
        }
    }

    /** Set exterior speaker state: 1=enable, 0=disable. Returns false if unsupported on this device. */
    public boolean setExteriorSpeakerState(int state) {
        if (multimediaDevice == null) return false;
        try {
            Method m = multimediaDevice.getClass().getMethod("setExteriorSpeakerState", int.class);
            if (VehicleActuatorBridge.isDiLink5RequestExpired()) return false;
            m.invoke(multimediaDevice, state);
            return true;
        } catch (NoSuchMethodException e) {
            logger.warn("setExteriorSpeakerState: method not present on multimedia device — exterior speaker routing unsupported on this OEM build");
            return false;
        } catch (Exception e) {
            logger.warn("setExteriorSpeakerState failed: " + e.getMessage());
            return false;
        }
    }

    /** Get AVAS sound source type. Returns null if unsupported. */
    public Integer getAVASSoundSource() {
        if (multimediaDevice == null) return null;
        try {
            Method m = multimediaDevice.getClass().getMethod("getAVASSoundSource");
            Object result = m.invoke(multimediaDevice);
            return (result instanceof Integer) ? (Integer) result : null;
        } catch (NoSuchMethodException e) {
            return null;
        } catch (Exception e) {
            logger.debug("getAVASSoundSource failed: " + e.getMessage());
            return null;
        }
    }

    /** Set AVAS sound source type. Returns false if unsupported on this device. */
    public boolean setAVASSoundSource(int sourceType) {
        if (multimediaDevice == null) return false;
        try {
            Method m = multimediaDevice.getClass().getMethod("setAVASSoundSource", int.class);
            if (VehicleActuatorBridge.isDiLink5RequestExpired()) return false;
            m.invoke(multimediaDevice, sourceType);
            return true;
        } catch (NoSuchMethodException e) {
            logger.warn("setAVASSoundSource: method not present on multimedia device — AVAS routing unsupported on this OEM build");
            return false;
        } catch (Exception e) {
            logger.warn("setAVASSoundSource failed: " + e.getMessage());
            return false;
        }
    }

    /**
     * Probe the multimedia device for any AVAS / exterior-speaker / outside-sound related methods.
     * Returns a list of method signatures (name + param types) whose name matches the regex.
     * Used by the audio test handler to discover what the OEM build actually exposes.
     */
    public java.util.List<String> probeMultimediaMethods(String regex) {
        java.util.List<String> matches = new java.util.ArrayList<>();
        if (multimediaDevice == null) return matches;
        java.util.regex.Pattern p;
        try {
            p = java.util.regex.Pattern.compile(regex, java.util.regex.Pattern.CASE_INSENSITIVE);
        } catch (Exception e) {
            return matches;
        }
        Class<?> cls = multimediaDevice.getClass();
        while (cls != null && cls != Object.class) {
            for (Method m : cls.getDeclaredMethods()) {
                if (!p.matcher(m.getName()).find()) continue;
                StringBuilder sig = new StringBuilder();
                sig.append(m.getReturnType().getSimpleName()).append(' ').append(m.getName()).append('(');
                Class<?>[] params = m.getParameterTypes();
                for (int i = 0; i < params.length; i++) {
                    if (i > 0) sig.append(", ");
                    sig.append(params[i].getSimpleName());
                }
                sig.append(')');
                matches.add(sig.toString());
            }
            cls = cls.getSuperclass();
        }
        java.util.Collections.sort(matches);
        return matches;
    }

    /** Check if multimedia device is available. */
    public boolean isMultimediaAvailable() {
        return multimediaDevice != null;
    }

    /** Last known cap %. -1 if never probed/read or the HAL returned a sentinel. */
    public int getChargeCapPercent() {
        return readChargeStopCapacity();
    }

    /** Effective cap the vehicle holds after the last accepted write; -1 if none. */
    public int getLastAppliedCapPercent() {
        return lastAppliedCapPercent;
    }

    public int getChargeCapMinimumPercent() {
        return chargeCapMinimumPercent;
    }

    public int getChargeCapMaximumPercent() {
        return chargeCapMaximumPercent;
    }

    /** {@code charge_stop} after a verified generic-limit write; {@code unknown} otherwise. */
    public String getChargeCapControlKind() {
        return chargeCapControlKind;
    }

    /** Last known on/off state. -1 if unsupported/read failed or a sentinel. */
    public int getChargeCapEnabled() {
        return readChargeStopSwitch();
    }

    /**
     * Has the BEV charge-cap been observed to actually take effect on this
     * trim? null = not yet probed, true/false = result of the first write.
     * UI uses this to hide the section on no-op trims.
     */
    public Boolean isChargeCapSupported() {
        return chargeCapProbed ? Boolean.valueOf(chargeCapSupported) : null;
    }

    private static boolean isValidAcChargingCurrentLimitState(int state) {
        return state >= AC_CHARGE_CURRENT_6A && state <= AC_CHARGE_CURRENT_MAX;
    }

    /** Human-readable value for REST/MQTT/UI readback. */
    public static String acChargingCurrentLimitLabel(int state) {
        switch (state) {
            case AC_CHARGE_CURRENT_6A: return "6 A";
            case AC_CHARGE_CURRENT_8A: return "8 A";
            case AC_CHARGE_CURRENT_10A: return "10 A";
            case AC_CHARGE_CURRENT_16A: return "16 A";
            case AC_CHARGE_CURRENT_MAX: return "Max";
            default: return null;
        }
    }

    private int readSettingIntFeature(int featureId) {
        if (settingDevice == null || !BydFeatureIds.isResolved(featureId)) {
            return BydVehicleData.UNAVAILABLE;
        }
        try {
            Object value = BydDeviceHelper.callGet(settingDevice, featureId, Integer.TYPE);
            if (value == null) return BydVehicleData.UNAVAILABLE;
            return BydDeviceHelper.getIntValue(value);
        } catch (Exception e) {
            logger.debug("Setting feature 0x" + Integer.toHexString(featureId)
                    + " read failed: " + e.getMessage());
            return BydVehicleData.UNAVAILABLE;
        }
    }

    static boolean isSettingFeatureUnavailable(int value) {
        return value == BydVehicleData.UNAVAILABLE
                || value == BydFeatureIds.BMS_UNAVAILABLE
                || value == BydFeatureIds.INVALID_VALUE
                || value == BydFeatureIds.INVALID_VALUE_2
                || value == 65535
                || value < 0;
    }

    public static Boolean resolveAcChargingCurrentLimitSupport(
            int configState, int currentState, Boolean previousVerdict) {
        if (isValidAcChargingCurrentLimitState(currentState)) {
            return Boolean.TRUE;
        }
        // Once a real 1..5 readback has proved the hardware, an unavailable state or an
        // inconsistent config byte cannot make that physical capability disappear.
        if (Boolean.TRUE.equals(previousVerdict)) {
            return Boolean.TRUE;
        }
        if (!isSettingFeatureUnavailable(configState)) {
            return Boolean.valueOf(configState == 2);
        }
        return previousVerdict;
    }

    /**
     * Read whether the vehicle advertises the OEM AC current-limit control.
     *
     * <p>The config field equals 2 when this setting is fitted. A framework unavailable sentinel
     * means "cannot read now", not "unsupported"; the last real verdict is retained across that
     * state. The setting's own config and valid 1..5 readback are authoritative, avoiding a false
     * negative from a temporarily ambiguous drivetrain classification.
     */
    public AcChargingCurrentLimitStatus getAcChargingCurrentLimitStatus() {
        int config = readSettingIntFeature(
                BydFeatureIds.SETTING_AC_CHARGING_CURRENT_LIMIT_CONFIG_STATUS);
        boolean configAvailable = !isSettingFeatureUnavailable(config);
        int rawState = readSettingIntFeature(
                BydFeatureIds.SETTING_AC_CHARGING_CURRENT_LIMIT_STATUS);
        int state = isValidAcChargingCurrentLimitState(rawState)
                ? rawState : BydVehicleData.UNAVAILABLE;
        Boolean supported = resolveAcChargingCurrentLimitSupport(
                config, rawState, acChargingCurrentLimitSupported);
        if (configAvailable || isValidAcChargingCurrentLimitState(rawState)) {
            acChargingCurrentLimitSupported = supported;
        }
        boolean available = Boolean.TRUE.equals(supported)
                ? isValidAcChargingCurrentLimitState(state)
                : configAvailable && Boolean.FALSE.equals(supported);
        return new AcChargingCurrentLimitStatus(
                supported, available, config, state);
    }

    public boolean isAcChargingCurrentLimitSupported() {
        return Boolean.TRUE.equals(getAcChargingCurrentLimitStatus().supported);
    }

    /** Current OEM AC current-limit state (1..5), or UNAVAILABLE. */
    public int getAcChargingCurrentLimitState() {
        return getAcChargingCurrentLimitStatus().state;
    }

    /**
     * Set the AC inlet current limit and require matching HAL readback.
     *
     * <p>This is a configured limit, not measured charging current; it never feeds charging power,
     * delivered energy, or average-power accounting.
     */
    public synchronized boolean setAcChargingCurrentLimitState(int state) {
        if (!isValidAcChargingCurrentLimitState(state)) {
            logger.warn("setAcChargingCurrentLimitState: invalid state " + state);
            return false;
        }
        AcChargingCurrentLimitStatus status = getAcChargingCurrentLimitStatus();
        if (!Boolean.TRUE.equals(status.supported)
                || !status.available
                || !BydFeatureIds.isResolved(
                        BydFeatureIds.SETTING_AC_CHARGING_CURRENT_LIMIT_STATUS_SET)) {
            logger.warn("setAcChargingCurrentLimitState: capability unavailable or unsupported");
            return false;
        }
        boolean daemonAccepted = BydDeviceHelper.sendSetCommand(
                settingDevice,
                BydFeatureIds.SETTING_AC_CHARGING_CURRENT_LIMIT_STATUS_SET,
                state);
        try {
            VehicleActuatorBridge.dispatchAcChargeCurrentLimit(state);
        } catch (Throwable appDispatchFailure) {
            logger.debug("AC charge current app-process dispatch failed: "
                    + appDispatchFailure.getMessage());
        }

        int readBack = BydVehicleData.UNAVAILABLE;
        for (int attempt = 0; attempt < 10; attempt++) {
            try {
                Thread.sleep(200L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
            readBack = readSettingIntFeature(
                    BydFeatureIds.SETTING_AC_CHARGING_CURRENT_LIMIT_STATUS);
            if (readBack == state) break;
        }
        boolean confirmed = readBack == state;
        logger.info("AC charge current limit: requested=" + state
                + " (" + acChargingCurrentLimitLabel(state) + ") readBack=" + readBack
                + " daemonAccepted=" + daemonAccepted + " confirmed=" + confirmed);
        return confirmed;
    }

    void resetChargeCapVerification() {
        synchronized (chargeCapTransactionLock) {
            chargeCapProbed = false;
            chargeCapSupported = false;
            lastAppliedCapPercent = -1;
            chargeCapMinimumPercent = -1;
            chargeCapMaximumPercent = -1;
            chargeCapControlKind = "unknown";
        }
    }

    /**
     * Re-establish process-local charge-limit support after a fresh device
     * initialization without changing the vehicle's requested limit or switch.
     *
     * <p>The SDK provides no reliable read-only support flag. When both
     * registers already have in-range values, write the same capacity back and
     * require the capacity plus unchanged switch to read back exactly. An
     * unavailable reading leaves support unknown so a later explicit command
     * can attempt its normal verified write.
     */
    public Boolean reprobeChargeCapFromCurrentState() {
        synchronized (chargeCapTransactionLock) {
            if (chargeCapProbed) return Boolean.valueOf(chargeCapSupported);

            int capacity = readChargeStopCapacity();
            int enabled = readChargeStopSwitch();
            if (capacity < 50 || capacity > 100 || (enabled != 0 && enabled != 1)) {
                return null;
            }
            if (!setChargeStopCapacityFallback(capacity)) {
                return chargeCapProbed ? Boolean.valueOf(chargeCapSupported) : null;
            }

            int capacityReadBack = readChargeStopCapacity();
            int enabledReadBack = readChargeStopSwitch();
            boolean confirmed = capacityReadBack == capacity && enabledReadBack == enabled;
            if (!confirmed) {
                chargeCapProbed = true;
                chargeCapSupported = false;
                chargeCapMinimumPercent = -1;
                chargeCapMaximumPercent = -1;
                chargeCapControlKind = "unknown";
            }
            logger.info("charge-stop restart re-probe: capacity=" + capacity
                    + " enabled=" + enabled + " capacityReadBack=" + capacityReadBack
                    + " enabledReadBack=" + enabledReadBack + " supported=" + confirmed);
            return Boolean.valueOf(confirmed);
        }
    }

    /**
     * Save a charging schedule locally (SDK fallback for ChargeScheduleCommand).
     *
     * @param startHm  "HH:mm" local start time (required)
     * @param endHm    "HH:mm" local end time, or "full"/null for charge-to-full
     * @param chargeWay cloud day spec ("s" once, "e" daily, or "0,1,..6"); the
     *                  local family expresses only a single next window, so the
     *                  day-of-week set is not applied here (cloud keeps weekly
     *                  precision). Accepted for signature parity.
     * @param enabled  arm (true) or clear (false) the schedule
     * @return true when the register writes were accepted
     */
    public boolean saveChargingScheduleLocal(String startHm, String endHm,
                                             String chargeWay, boolean enabled) {
        if (chargingDevice == null) return false;
        synchronized (chargingScheduleLock) {
            try {
                if (!enabled) {
                    return clearChargingScheduleLocal();
                }
                // Verified live on a Sealion 6 DM-i (Di 3.0), 2026-09-30: a local schedule
                // arms ONLY through OD Charge's exact sequence — setCarPlan(...) FIRST, then
                // the appointment time family, then the timing-enable flag — and ONLY while
                // the car is actively charging (BMS=1). Writes made without setCarPlan, or
                // while unplugged/idle, are accepted (result 0) but silently dropped.
                // The head unit never publishes CHARGING_SCHEDULE_STATE on this trim (stays
                // INVALID), so the only trustworthy success signal is the BMS moving to
                // SCHEDULED (9) — i.e. the pack has deferred charging to the window.
                if (!isChargingNowLocal()) {
                    logger.debug("saveChargingScheduleLocal: car not charging — local schedule "
                            + "writes are dropped by the firmware; not attempting");
                    return false;
                }
                // Recurring schedules are NOT achievable on-device on this gen: probe-verified
                // (2026-10-01) that the weekly-timer HAL (setChargingTimerInfo /
                // CHARGING_TIMER_CYCLE_* registers) accepts writes but never stores them and never
                // defers — it's a cloud-only feature. The local path does ONE-TIME only. So a
                // repeat request (chargeWay other than "s"/empty) is DECLINED here rather than
                // silently armed as a misleading single window; CLOUD_FIRST routing sends it to
                // cloud, and when cloud is unavailable the caller surfaces "recurring needs cloud".
                if (chargeWay != null && !chargeWay.trim().isEmpty()
                        && !"s".equalsIgnoreCase(chargeWay.trim())) {
                    logger.warn("saveChargingScheduleLocal: chargeWay='" + chargeWay
                            + "' is recurring — not supported on-device (cloud-only); declining");
                    return false;
                }
                int[] hmStart = parseHm(startHm);
                if (hmStart == null) {
                    logger.debug("saveChargingScheduleLocal: bad start '" + startHm + "'");
                    return false;
                }
                java.util.Calendar start = nextOccurrence(hmStart[0], hmStart[1]);
                java.util.Calendar end = (java.util.Calendar) start.clone();
                boolean full = endHm == null || "full".equalsIgnoreCase(endHm.trim());
                if (full) {
                    // No user end; leave a wide window so the schedule brackets the charge.
                    end.add(java.util.Calendar.HOUR_OF_DAY, 12);
                } else {
                    int[] hmEnd = parseHm(endHm);
                    if (hmEnd == null) {
                        logger.debug("saveChargingScheduleLocal: bad end '" + endHm + "'");
                        return false;
                    }
                    end.set(java.util.Calendar.HOUR_OF_DAY, hmEnd[0]);
                    end.set(java.util.Calendar.MINUTE, hmEnd[1]);
                    end.set(java.util.Calendar.SECOND, 0);
                    if (!end.after(start)) end.add(java.util.Calendar.DAY_OF_MONTH, 1);
                }
                int[] sf = dateTimeFields(start);
                int[] ef = dateTimeFields(end);
                // Step 1 (REQUIRED first): establish/arm the plan (mode 1). Target 100% = a pure
                // time-window schedule with no SOC cap (charge-cap is a separate feature).
                if (!setCarPlanLocal(1, 100)) {
                    logger.debug("saveChargingScheduleLocal: setCarPlan rejected");
                    return false;
                }
                // Step 2: write BOTH the appointment and schedule time families. Which one the
                // firmware honours is trim-dependent: on the Sealion 6 DM-i (Di 3.0) the
                // APPOINTMENT family is accepted (returns 0) but INEFFECTIVE, while the SCHEDULE
                // family is the one that actually defers the pack — so gating the schedule write
                // behind "appointment failed" (the old `if (!wrote)`) meant it was never written
                // and BMS never moved to SCHEDULED(9). Writing both unconditionally arms reliably
                // and stays correct on trims where appointment is the effective family.
                // Verified on-car via the side-build apptest: appointment-only left BMS=1; adding
                // the schedule family armed BMS->9.
                chargingGroupedSet(APPOINTMENT_START_IDS, sf);
                chargingGroupedSet(APPOINTMENT_END_IDS, ef);
                chargingGroupedSet(SCHEDULE_START_IDS, sf);
                chargingGroupedSet(SCHEDULE_END_IDS, ef);
                // Step 3: arm.
                if (!setTimingStateLocal(true)) return false;
                // Verify by the only honest signal on this trim: BMS -> SCHEDULED (9).
                // ~3.6s budget: live it flips within ~2s.
                boolean armed = awaitBmsState(9, true, 6);
                logScheduleState("saveChargingScheduleLocal verified(BMS->9)=" + armed);
                if (armed) {
                    localScheduleStaged = true;
                } else {
                    // Arming did not take — leave nothing half-staged.
                    clearChargingScheduleLocal();
                }
                return armed;
            } catch (Exception e) {
                logger.debug("saveChargingScheduleLocal failed: " + e.getMessage());
                return false;
            }
        }
    }

    /**
     * Cancel any local plan and let the pack resume normal charging. Mirrors OD Charge's
     * prepareMonitoring cancel (timing flag off), then blanks the appointment window and
     * resets the plan target so no deferral or SOC cap remains. Verified 2026-09-30: BMS
     * leaves SCHEDULED(9) within ~1s and the pack resumes charging.
     */
    private boolean clearChargingScheduleLocal() {
        setTimingStateLocal(false);
        // The arm can land on either family (appointment is rejected on some trims, schedule on
        // others), so blank BOTH — a clear that only sentineled the appointment family left the
        // schedule-family window active and charging never resumed (probe-verified 2026-10-01).
        chargingGroupedSet(APPOINTMENT_START_IDS, SCHEDULE_SENTINEL_FIELDS);
        chargingGroupedSet(APPOINTMENT_END_IDS, SCHEDULE_SENTINEL_FIELDS);
        chargingGroupedSet(SCHEDULE_START_IDS, SCHEDULE_SENTINEL_FIELDS);
        chargingGroupedSet(SCHEDULE_END_IDS, SCHEDULE_SENTINEL_FIELDS);
        setCarPlanLocal(0, 100); // mode 0 = CANCEL the plan (mode 1 would re-arm the defer)
        localScheduleStaged = false;
        // Success = the pack is no longer deferring (BMS != SCHEDULED). Allow a few seconds —
        // the pack can take ~several s to release the defer and spin charging back up.
        boolean cleared = awaitBmsState(9, false, 8);
        if (!cleared) {
            // On the Sealion 6 DM-i (Di 3.0) the mode-0 cancel does NOT release the deferral —
            // BMS stays SCHEDULED(9) and the pack never resumes (on-car verified). Fall back to
            // arming a window that is ACTIVE NOW (started a few minutes ago), which forces the
            // pack to start charging immediately. It's a one-time window that simply elapses.
            java.util.Calendar startCal = java.util.Calendar.getInstance();
            startCal.add(java.util.Calendar.MINUTE, -10);
            java.util.Calendar endCal = java.util.Calendar.getInstance();
            endCal.add(java.util.Calendar.HOUR_OF_DAY, 12);
            int[] nowStart = dateTimeFields(startCal);
            int[] nowEnd = dateTimeFields(endCal);
            setCarPlanLocal(1, 100);
            chargingGroupedSet(APPOINTMENT_START_IDS, nowStart);
            chargingGroupedSet(APPOINTMENT_END_IDS, nowEnd);
            chargingGroupedSet(SCHEDULE_START_IDS, nowStart);
            chargingGroupedSet(SCHEDULE_END_IDS, nowEnd);
            setTimingStateLocal(true);
            cleared = awaitBmsState(9, false, 8);
            logScheduleState("clearChargingScheduleLocal now-window fallback cleared(BMS!=9)=" + cleared);
        }
        logScheduleState("clearChargingScheduleLocal cleared(BMS!=9)=" + cleared);
        return cleared;
    }

    /** BMS reports actively charging (state 1) — the precondition for a local schedule write. */
    private boolean isChargingNowLocal() {
        return bmsStateLocal() == 1;
    }

    /** Current BMS state, or Integer.MIN_VALUE when unreadable. */
    private int bmsStateLocal() {
        try {
            Object bms = BydDeviceHelper.callGetter(chargingDevice, "getBatteryManagementDeviceState");
            return bms instanceof Number ? ((Number) bms).intValue() : Integer.MIN_VALUE;
        } catch (Throwable t) {
            return Integer.MIN_VALUE;
        }
    }

    /**
     * Short, bounded BMS poll (no open-ended loop). Waits up to {@code maxTries} × ~600ms for a
     * READABLE BMS to reach {@code target} (when {@code want}=true) or to leave it (when
     * {@code want}=false). An unreadable BMS (MIN_VALUE) is never counted as satisfying the
     * condition — otherwise a transient read failure would falsely confirm a clear.
     */
    private boolean awaitBmsState(int target, boolean want, int maxTries) {
        for (int i = 0; i < maxTries; i++) {
            int b = bmsStateLocal();
            if (b != Integer.MIN_VALUE && (b == target) == want) return true;
            try {
                Thread.sleep(600L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        int b = bmsStateLocal();
        return b != Integer.MIN_VALUE && (b == target) == want;
    }

    /** setCarPlan(1, 2, targetSoc, 2127, 15, 0, 31, 63) — establishes the plan; result 0 = accepted. */
    /**
     * setCarPlan(mode, 2, targetSoc, sentinel-date). Live-verified on a Sealion 6 DM-i:
     * {@code mode=1} ESTABLISHES/arms the plan (and defers charging), {@code mode=0} CANCELS it.
     * Using mode 1 inside a cancel would re-arm the defer — so clear uses mode 0.
     */
    private boolean setCarPlanLocal(int mode, int targetSoc) {
        try {
            java.lang.reflect.Method m = chargingDevice.getClass().getMethod(
                    "setCarPlan", int.class, int.class, int.class, int.class,
                    int.class, int.class, int.class, int.class);
            Object r = m.invoke(chargingDevice, mode, 2, targetSoc, 2127, 15, 0, 31, 63);
            return r instanceof Number && ((Number) r).intValue() == 0;
        } catch (Throwable t) {
            logger.debug("setCarPlanLocal failed: " + t.getMessage());
            return false;
        }
    }

    /** Enable/disable the smart-charge schedule locally (SDK fallback for the toggle). */
    public boolean setSmartChargingEnabledLocal(boolean enabled) {
        if (chargingDevice == null) return false;
        synchronized (chargingScheduleLock) {
            if (!enabled) {
                // Disable is a full local cancel — always allowed.
                return clearChargingScheduleLocal();
            }
            // A bare enable carries no time window of its own. Only re-arm a window WE staged
            // this session — never blindly flip the timing flag, which could re-arm a stale
            // window the firmware still holds from an earlier plan. Without a staged window
            // there is nothing meaningful to enable locally; let cloud own that.
            if (!localScheduleStaged) {
                logger.debug("setSmartChargingEnabledLocal: no locally-staged window to enable");
                return false;
            }
            if (!isChargingNowLocal()) {
                logger.debug("setSmartChargingEnabledLocal: car not charging — enable dropped by firmware");
                return false;
            }
            if (!setTimingStateLocal(true)) return false;
            boolean armed = awaitBmsState(9, true, 6);
            logScheduleState("setSmartChargingEnabledLocal(true) verified(BMS->9)=" + armed);
            if (!armed) clearChargingScheduleLocal();
            return armed;
        }
    }

    /** Write the single timing-enable flag; skip cleanly when the id is unresolved. */
    private boolean setTimingStateLocal(boolean enabled) {
        if (BydFeatureIds.CHARGING_TIMING_STATE_SET == BydFeatureIds.UNRESOLVED_ID) {
            logger.debug("CHARGING_TIMING_STATE_SET unresolved on this trim");
            return false;
        }
        int code = BydDeviceHelper.sendSetCommandRaw(
                chargingDevice, BydFeatureIds.CHARGING_TIMING_STATE_SET, enabled ? 1 : 0);
        return code == 0;
    }

    /** Grouped write via set(int[], BYDAutoEventValue) — the overload this trim honours. */
    private boolean chargingGroupedSet(int[] ids, int[] values) {
        if (chargingDevice == null || ids.length != values.length) return false;
        for (int id : ids) if (id == BydFeatureIds.UNRESOLVED_ID) return false;
        return BydDeviceHelper.sendSetCommandGroupedRaw(chargingDevice, ids, values) == 0;
    }

    /** Short, non-blocking diagnostic read of the schedule state after a write. */
    private void logScheduleState(String tag) {
        try {
            Object st = BydDeviceHelper.callGet(
                    chargingDevice, BydFeatureIds.CHARGING_SCHEDULE_STATE, Integer.class);
            logger.debug(tag + "; CHARGING_SCHEDULE_STATE="
                    + (st instanceof Number ? ((Number) st).intValue() : st)
                    + " (1=INVALID 2=CANCEL 3=NONE 4=LOCAL 5=REMOTE)");
        } catch (Throwable ignored) {
        }
    }

    private static int[] parseHm(String hm) {
        if (hm == null) return null;
        String[] p = hm.trim().split(":");
        if (p.length != 2) return null;
        try {
            int h = Integer.parseInt(p[0].trim());
            int m = Integer.parseInt(p[1].trim());
            if (h < 0 || h > 23 || m < 0 || m > 59) return null;
            return new int[] { h, m };
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Next local occurrence of h:m — today if still ahead, otherwise tomorrow. */
    private static java.util.Calendar nextOccurrence(int h, int m) {
        java.util.Calendar c = java.util.Calendar.getInstance();
        java.util.Calendar t = (java.util.Calendar) c.clone();
        t.set(java.util.Calendar.HOUR_OF_DAY, h);
        t.set(java.util.Calendar.MINUTE, m);
        t.set(java.util.Calendar.SECOND, 0);
        t.set(java.util.Calendar.MILLISECOND, 0);
        if (!t.after(c)) t.add(java.util.Calendar.DAY_OF_MONTH, 1);
        return t;
    }

    /** {year, month(1-12), day, hour, minute} — the order the *_SET family expects. */
    private static int[] dateTimeFields(java.util.Calendar c) {
        return new int[] {
                c.get(java.util.Calendar.YEAR),
                c.get(java.util.Calendar.MONTH) + 1,
                c.get(java.util.Calendar.DAY_OF_MONTH),
                c.get(java.util.Calendar.HOUR_OF_DAY),
                c.get(java.util.Calendar.MINUTE) };
    }

    /**
     * Set a generic charging cutoff only through the charge-stop backend.
     * SOC target/hold is a PHEV driving feature and is intentionally exposed
     * solely through the explicit SOC-hold commands below.
     */
    public boolean setChargeCapPercent(int percent) {
        synchronized (chargeCapTransactionLock) {
            return setChargeStopCapacityFallback(percent);
        }
    }

    /**
     * Apply both generic charge-stop registers as one SDK transaction.
     *
     * <p>The capacity setter is the proof that this trim supports the generic
     * charge-stop backend, so it always runs before the switch. Holding the
     * same lock used by single-field writes prevents a concurrent API or MQTT
     * update from leaving this request's capacity paired with another request's
     * enabled state. Both registers are read again at the end before success is
     * reported.
     */
    public boolean setChargeCapPercentAndEnabled(int percent, boolean enabled) {
        return setChargeCapPercentAndEnabledWithResult(percent, enabled).fullyApplied;
    }

    /**
     * Apply both generic charge-stop registers and return the final observed state.
     *
     * <p>A safe rollback is not possible when the old value is unreadable or the original setter
     * only partially works. Returning the in-lock readback makes the public API honest about that
     * hardware limitation.
     */
    public ChargeCapUpdateResult setChargeCapPercentAndEnabledWithResult(int percent, boolean enabled) {
        synchronized (chargeCapTransactionLock) {
            boolean capacityApplied = setChargeStopCapacityFallback(percent);
            boolean switchApplied = capacityApplied && setChargeStopSwitchFallback(enabled);
            int capacityReadBack = readChargeStopCapacity();
            int switchReadBack = readChargeStopSwitch();
            boolean confirmed = capacityApplied && switchApplied
                    && capacityReadBack == percent
                    && switchReadBack == (enabled ? 1 : 0);
            logger.info("setChargeCapPercentAndEnabled capacity=" + percent
                    + " enabled=" + enabled
                    + " capacityApplied=" + capacityApplied
                    + " switchApplied=" + switchApplied
                    + " finalCapacityReadBack=" + capacityReadBack
                    + " finalSwitchReadBack=" + switchReadBack
                    + " confirmed=" + confirmed);
            return new ChargeCapUpdateResult(confirmed, capacityReadBack, switchReadBack);
        }
    }

    /**
     * Set the PHEV driving SOC target through BYDAutoSettingDevice.setSOCTarget(percent).
     */
    public boolean setSocTargetPercent(int percent) {
        if (percent < SOC_TARGET_MIN || percent > SOC_TARGET_MAX) {
            logger.warn("setSocTargetPercent: percent must be "
                    + SOC_TARGET_MIN + ".." + SOC_TARGET_MAX + " (got " + percent + ")");
            return false;
        }
        return Boolean.TRUE.equals(trySetSocTarget(percent));
    }

    /**
     * PHEV SOC-target write: BYDAutoSettingDevice.setSOCTarget(percent),
     * clamped to [floor, 70] where floor = getSOCConfig()==2 ? 25 : 15 (matches
     * the OEM). A successful setter return is not enough: several BYD SDK
     * setters acknowledge a no-op, so require a matching readback before
     * reporting the value as applied.
     */
    private Boolean trySetSocTarget(int percent) {
        if (settingDevice == null) return null;
        int floor = socTargetFloor();
        int target = percent;
        if (target < floor) target = floor;
        if (target > SOC_TARGET_MAX) target = SOC_TARGET_MAX;
        // callMethod returns null both when the method is absent and on invoke
        // failure; SOC hold then reports failure without using charge-stop.
        Object result = BydDeviceHelper.callMethod(settingDevice, "setSOCTarget", target);
        if (result == null) return null;
        boolean accepted = (result instanceof Integer) && ((Integer) result).intValue() == 0;
        if (!accepted) return Boolean.FALSE;
        try { Thread.sleep(150L); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
        int readBack = readSocTarget();
        boolean confirmed = readBack == target;
        logger.info("setSOCTarget(" + target + ") [requested=" + percent + " floor=" + floor
                + "] accepted=true readBack=" + readBack + " confirmed=" + confirmed);
        return Boolean.valueOf(confirmed);
    }

    int readSocTarget() {
        try {
            Object v = BydDeviceHelper.callGetter(settingDevice, "getSOCTarget");
            if (v instanceof Number) {
                int value = ((Number) v).intValue();
                return (value >= SOC_TARGET_MIN && value <= SOC_TARGET_MAX) ? value : -1;
            }
        } catch (Exception e) {
            logger.debug("getSOCTarget readback failed: " + e.getMessage());
        }
        return -1;
    }

    /** Read the generic charge-stop capacity directly; never fall through to SOC-hold state. */
    private int readChargeStopCapacity() {
        try {
            Object value = BydDeviceHelper.callGetter(chargingDevice, "getChargeStopCapacityState");
            if (value instanceof Number) {
                int percent = ((Number) value).intValue();
                return (percent >= 50 && percent <= 100) ? percent : -1;
            }
        } catch (Exception e) {
            logger.debug("getChargeStopCapacityState failed: " + e.getMessage());
        }
        return -1;
    }

    /** Read the generic charge-stop master switch directly. */
    private int readChargeStopSwitch() {
        try {
            Object value = BydDeviceHelper.callGetter(chargingDevice, "getChargeStopSwitchState");
            if (value instanceof Number) {
                int state = ((Number) value).intValue();
                return (state == 0 || state == 1) ? state : -1;
            }
        } catch (Exception e) {
            logger.debug("getChargeStopSwitchState failed: " + e.getMessage());
        }
        return -1;
    }

    /**
     * Generic charge-cap write: BYDAutoChargingDevice.setChargeStopCapacityState
     * (50..100%). Probes on every write via read-back; if the framework did not
     * honor it, flip supported=false so the UI hides. Subsequent calls
     * short-circuit if already known to no-op.
     */
    private boolean setChargeStopCapacityFallback(int percent) {
        if (chargingDevice == null) {
            logger.warn("setChargeStopCapacityState: chargingDevice null");
            return false;
        }
        if (percent < 50 || percent > 100) {
            logger.warn("setChargeStopCapacityState: percent must be 50..100 (got " + percent + ")");
            return false;
        }
        if (chargeCapProbed && !chargeCapSupported) {
            logger.debug("setChargeStopCapacityState: known unsupported on this trim");
            return false;
        }
        try {
            Method m;
            try {
                m = chargingDevice.getClass().getMethod("setChargeStopCapacityState", int.class);
            } catch (NoSuchMethodException nsme) {
                logger.warn("setChargeStopCapacityState not present on this firmware");
                chargeCapProbed = true; chargeCapSupported = false;
                return false;
            }
            if (VehicleActuatorBridge.isDiLink5RequestExpired()) return false;
            Object result = m.invoke(chargingDevice, percent);
            boolean accepted = result instanceof Integer && ((Integer) result).intValue() == 0;
            if (!accepted) {
                logger.debug("setChargeStopCapacityState(" + percent + ") returned " + result);
                return false;
            }
            int readBack = -1;
            for (int attempt = 0; attempt < 3; attempt++) {
                try {
                    Thread.sleep(250L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return false;
                }
                readBack = readChargeStopCapacity();
                if (readBack >= 50 && readBack <= 100) break;
            }
            // An unavailable getter is not proof that the setter is a no-op.
            // Keep the support state unknown so the next explicit capacity
            // write can retry instead of permanently hiding a working control.
            if (readBack < 0) {
                logger.info("setChargeStopCapacityState accepted but read-back remained unavailable");
                return false;
            }
            chargeCapProbed = true;
            chargeCapSupported = (readBack == percent);
            logger.info("setChargeStopCapacityState probe: wrote=" + percent
                    + " readBack=" + readBack + " supported=" + chargeCapSupported);
            if (chargeCapSupported) lastAppliedCapPercent = percent;
            if (chargeCapSupported) {
                chargeCapMinimumPercent = 50;
                chargeCapMaximumPercent = 100;
                chargeCapControlKind = "charge_stop";
            }
            return chargeCapSupported;
        } catch (Exception e) {
            logger.debug("setChargeStopCapacityState failed: " + e.getMessage());
            return false;
        }
    }

    /**
     * Set the generic charge-stop master switch after its capacity backend has
     * been verified. This deliberately does not touch PHEV SOC-hold mode.
     */
    public boolean setChargeCapEnabled(boolean enabled) {
        synchronized (chargeCapTransactionLock) {
            if (!chargeCapProbed || !chargeCapSupported) {
                logger.warn("setChargeCapEnabled refused: charge-stop capacity is not verified");
                return false;
            }
            return setChargeStopSwitchFallback(enabled);
        }
    }

    /**
     * Set the SOC-hold (battery-hold) mode. The SOC target says WHERE to hold,
     * while this switch says whether/how to hold it.
     *
     * <p>Modes: 0 = off, 1 = city-style hold, 2 = long-distance hold. It
     * never falls back to the legacy charge-stop switch: that is a charging
     * cutoff with different semantics, not a hold mode.
     *
     * <p><b>UNVERIFIED on device:</b> the behavioural difference between mode 1 and mode 2. Both
     * are proven to be what the OEM writes for its two presets, but no SDK constants document
     * them and SurfMate's daemon UID may not be permitted to write them at all.
     */
    public boolean setSocHoldMode(int mode) {
        if (mode < SOC_HOLD_MODE_OFF || mode > SOC_HOLD_MODE_AT_CURRENT) return false;
        Boolean primary = trySetSocSaveSwitch(mode);
        return primary != null && primary.booleanValue();
    }

    /** Enable battery hold at the already configured SOC target without rewriting it. */
    public boolean enableSocHoldAtSavedTarget() {
        int target = readSocTarget();
        if (target < SOC_TARGET_MIN || target > SOC_TARGET_MAX) {
            logger.warn("SOC hold AT_TARGET: saved target unavailable");
            return false;
        }
        return setSocHoldMode(SOC_HOLD_MODE_AT_CURRENT);
    }

    /**
     * The SOC-target floor this trim enforces: 25 on a DM2.5 platform
     * ({@code getSOCConfig()==2}), else 15. Named after the official SDK constants
     * {@code DM25_SOC_TARGET_MIN} / {@code DM20_SOC_TARGET_MIN}, which is what that magic
     * {@code getSOCConfig()==2} test actually means.
     */
    private int socTargetFloor() {
        try {
            Object cfg = BydDeviceHelper.callGetter(settingDevice, "getSOCConfig");
            if (cfg instanceof Number && ((Number) cfg).intValue() == 2) return SOC_TARGET_FLOOR_ALT;
        } catch (Exception e) {
            logger.debug("getSOCConfig failed, assuming DM2.0 floor: " + e.getMessage());
        }
        return SOC_TARGET_FLOOR_DEFAULT;
    }

    /**
     * "Deplete to floor" preset (the OEM's city mode): target = this trim's floor, hold mode 1.
     * Lets the pack run down to the reserve — what you want for urban EV driving.
     */
    public boolean applySocHoldAtFloor() {
        return applySocHold(socTargetFloor(), SOC_HOLD_MODE_AT_FLOOR);
    }

    /**
     * Apply one SOC-hold preset: set the hold switch, then the target level.
     *
     * <p>Switch first, and the target only if the switch was accepted. The
     * SOC-hold register is separate from the generic charge-stop limit.
     *
     * <p>Uses {@link #trySetSocTarget} / {@link #trySetSocSaveSwitch} directly.
     * A hold exists only on the SOC-target path, so when that path is absent
     * this reports failure rather than actuating the unrelated charge-stop
     * limit.
     */
    private boolean applySocHold(int target, int mode) {
        String label = mode == SOC_HOLD_MODE_AT_CURRENT ? "AT_CURRENT" : "AT_FLOOR";
        // Both legs must be the genuine SOC-hold pair. Probe the real switch
        // directly and bail if the firmware lacks it.
        Boolean switchOk = trySetSocSaveSwitch(mode);
        if (switchOk == null) {
            logger.warn("SOC hold " + label + ": setSocSaveSwitch absent on this firmware — no"
                    + " genuine SOC-hold path, so nothing was written");
            return false;
        }
        if (!switchOk.booleanValue()) {
            logger.warn("SOC hold " + label + ": setSocSaveSwitch(" + mode + ") refused — leaving the"
                    + " SOC target untouched");
            return false;
        }
        Boolean targetOk = trySetSocTarget(target);
        if (targetOk == null) {
            logger.warn("SOC hold " + label + ": setSOCTarget absent on this firmware — the hold"
                    + " switch was set but the level is whatever the car already had");
            return false;
        }
        logger.info("SOC hold " + label + ": setSocSaveSwitch(" + mode + ")=true setSOCTarget("
                + target + ")=" + targetOk);
        return targetOk.booleanValue();
    }

    /**
     * "Hold current charge" preset (the OEM's long-distance mode, the requested Highway
     * behaviour): target = min(current SOC, 50), hold mode 2 — preserve the charge you have
     * for later instead of spending it now.
     *
     * <p>The 50 ceiling is the OEM's, NOT the API max (70): holding above 50 on a PHEV means
     * the engine must generate to reach the target, which is the opposite of "keep what I
     * have". Clamping DOWN to the floor is handled by {@link #trySetSocTarget}. Note the OEM
     * itself has a bug here (an over-max target falls through to the MINIMUM) which is
     * deliberately not reproduced.
     *
     * <p>When the current SOC is BELOW the trim's floor, {@code trySetSocTarget} clamps up to
     * the floor — the HAL's own minimum, so there is nothing lower to ask for. Logged plainly,
     * because the hold then sits slightly above the current charge.
     *
     * @return false when the current SOC can't be read — better to do nothing than to hold at
     *         a guessed level.
     */
    public boolean applySocHoldAtCurrent() {
        int soc = readSocPercentForHold();
        if (soc < 0) {
            logger.warn("SOC hold AT_CURRENT: current SOC unavailable — refusing to guess a target");
            return false;
        }
        int target = Math.min(soc, SOC_HOLD_AT_CURRENT_MAX);
        int floor = socTargetFloor();
        if (target < floor) {
            logger.info("SOC hold AT_CURRENT: soc=" + soc + "% is below this trim's floor (" + floor
                    + "%), so the hold applies at the floor — the lowest the HAL accepts");
        }
        return applySocHold(target, SOC_HOLD_MODE_AT_CURRENT);
    }

    /**
     * Turn any SOC hold off, leaving the target untouched.
     */
    public boolean clearSocHold() {
        boolean ok = setSocHoldMode(SOC_HOLD_MODE_OFF);
        logger.info("SOC hold OFF: setSocSaveSwitch(0)=" + ok);
        return ok;
    }

    /**
     * Current SOC as a whole percent for the hold presets, or -1 if unknown. Prefers the live
     * snapshot (already resolved across several HAL sources) and falls back to the statistic
     * getter the OEM uses.
     */
    private int readSocPercentForHold() {
        BydVehicleData d = snapshot.get();
        if (d != null && !Double.isNaN(d.socPercent) && d.socPercent > 0 && d.socPercent <= 100) {
            return (int) Math.floor(d.socPercent);
        }
        try {
            Object v = BydDeviceHelper.callGetter(statisticDevice, "getElecPercentageValue");
            if (v instanceof Number) {
                double soc = ((Number) v).doubleValue();
                if (soc > 0 && soc <= 100) return (int) Math.floor(soc);
            }
        } catch (Exception e) {
            logger.debug("getElecPercentageValue failed: " + e.getMessage());
        }
        return -1;
    }

    /**
     * SOC-hold enable: BYDAutoChargingDevice.setSocSaveSwitch(mode) — 0=off,
     * 1=city hold, 2=long-distance hold. Returns null when the method is absent.
     */
    private Boolean trySetSocSaveSwitch(int mode) {
        // Direct reflection (via the shared charging-setter judge), NOT callMethod:
        // callMethod collapses a VOID return into null, which applySocHold/
        // setSocHoldMode would read as "method absent" after the switch had
        // physically engaged. This distinguishes absent from void-success.
        Boolean accepted = invokeChargingSetter("setSocSaveSwitch", mode);
        if (accepted == null || !accepted.booleanValue()) return accepted;
        try { Thread.sleep(150L); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
        try {
            Object value = BydDeviceHelper.callGetter(chargingDevice, "getSocSaveSwitch");
            if (value instanceof Number) {
                int readBack = ((Number) value).intValue();
                boolean confirmed = readBack == mode;
                logger.info("setSocSaveSwitch(" + mode + ") readBack=" + readBack
                        + " confirmed=" + confirmed);
                return Boolean.valueOf(confirmed);
            }
        } catch (Exception e) {
            logger.debug("getSocSaveSwitch readback failed: " + e.getMessage());
        }
        return Boolean.FALSE;
    }

    /** Generic charge-stop master switch with direct readback confirmation. */
    private boolean setChargeStopSwitchFallback(boolean enabled) {
        if (chargingDevice == null) {
            logger.warn("setChargeStopSwitchState: chargingDevice null");
            return false;
        }
        if (chargeCapProbed && !chargeCapSupported) {
            return false;
        }
        try {
            Method m;
            try {
                m = chargingDevice.getClass().getMethod("setChargeStopSwitchState", int.class);
            } catch (NoSuchMethodException nsme) {
                logger.warn("setChargeStopSwitchState not present on this firmware");
                return false;
            }
            int v = enabled ? 1 : 0;
            if (VehicleActuatorBridge.isDiLink5RequestExpired()) return false;
            Object result = m.invoke(chargingDevice, v);
            boolean accepted = result instanceof Integer && ((Integer) result).intValue() == 0;
            if (!accepted) {
                logger.debug("setChargeStopSwitchState(" + v + ") returned " + result);
                return false;
            }
            try { Thread.sleep(150L); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
            int readBack = readChargeStopSwitch();
            boolean confirmed = readBack == v;
            logger.info("setChargeStopSwitchState(" + v + ") readBack=" + readBack
                    + " confirmed=" + confirmed);
            return confirmed;
        } catch (Exception e) {
            logger.debug("setChargeStopSwitchState failed: " + e.getMessage());
            return false;
        }
    }
}
