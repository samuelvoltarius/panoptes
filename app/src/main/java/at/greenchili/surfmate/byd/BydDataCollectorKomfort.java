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
 * Teil von {@link BydDataCollector}: Ambientelicht, Sitze, Kinder-Erkennung, Assistenten, ESP.
 *
 * <p>Q-5 (0.1.43.41): Die frühere Riesendatei ist nur aufgeteilt, nicht umgebaut. Die Kette
 * {@code BydDataCollectorBasis} → Teilklassen → {@code BydDataCollector} ist ein einziges Objekt;
 * Zustand liegt in der Basis, statische Felder und Typen im Kern. Keine Logik hier ändern,
 * ohne die Codekarte (Abschnitt byd/) zu lesen.
 */
public abstract class BydDataCollectorKomfort extends BydDataCollectorLadeSteuerung {

    BydDataCollectorKomfort() {}


    // --- Ambient Lighting ---
    //
    // Zoning per the OEM SDK: the Setting-device methods setIALArea(area, 0),
    // setIALBrightness(area, level, 0) and setIALColor(area, value, 0) take an AREA code —
    // FRONT=1, REAR=2, BOTH/ALL=3 — where the "all" one-shot (area 3) falls back to writing
    // FRONT then REAR if the combined call is rejected. Brightness is a 0..5 LEVEL at the SDK
    // (we accept a 0..100 percent from the UI and convert). CRITICAL: the SDK methods are
    // 3-int with a fixed trailing 0 — reflecting a 2-int form NoSuchMethods and silently
    // no-ops (the old ambient-colour bug). The interior on/off main switch is GLOBAL (no
    // per-zone switch exists on this platform).

    /** Map a zone token to a BYD IAL area code: front=1, rear=2, both/all=3 (default both). */
    private static int ambientZoneToArea(String zone) {
        if ("front".equalsIgnoreCase(zone)) return 1;
        if ("rear".equalsIgnoreCase(zone)) return 2;
        return 3; // "both" / null / unknown → all
    }

    /**
     * GLOBAL interior-ambient main switch (no per-zone switch exists on this platform).
     *
     * <p>THREE TIERS, tried in order until one lands — matching the reference app's
     * {@code setAmbientLightEnabled} exactly. A single-tier write was the bug: when the
     * Light-device main switch is refused (it is signature-gated on some trims), "ambient
     * light off" did nothing at all and reported failure with no second attempt.
     *
     * <ol>
     *   <li>Light device {@code ATMOSPHERE_MAIN_SWITCH_SET} — on=1 / off=0.</li>
     *   <li>Bodywork {@code ATMOSPHERE_LIGHT_SWITCH_EXECUTE} — on=1 / <b>off=2</b>. NOTE the
     *       different off value: this is an EXECUTE-style command feature where 2 means off,
     *       not 0 (0 would be "no command"). Confirmed against the reference app.</li>
     *   <li>The carsettings provider's {@code atmosphere_lamp} flag — on=1 / off=0, the same
     *       key BYD's own settings UI writes.</li>
     * </ol>
     *
     * <p>Tier 3 uses the CONFIRMED-only write: an optimistic "true" from a void provider
     * call would let this method claim success when nothing moved.
     */
    public boolean setAmbientLightEnabled(boolean on) {
        boolean ok = false;
        try {
            ok = BydDeviceHelper.sendSetCommand(
                    lightDevice, BydFeatureIds.LIGHT_ATMOSPHERE_MAIN_SWITCH_SET, on ? 1 : 0);
        } catch (Exception e) {
            logger.debug("setAmbientLightEnabled tier1 (light main switch) failed: " + e.getMessage());
        }
        if (!ok) {
            try {
                // on=1 / off=2 — an execute-style feature, NOT the 1/0 of tier 1.
                ok = BydDeviceHelper.sendSetCommand(
                        bodyworkDevice, BydFeatureIds.BODY_ATMOSPHERE_LIGHT_SWITCH, on ? 1 : 2);
            } catch (Exception e) {
                logger.debug("setAmbientLightEnabled tier2 (body execute) failed: " + e.getMessage());
            }
        }
        if (!ok) {
            try {
                ok = BydCarSettings.getInstance()
                        .writeIntConfirmed(BydCarSettings.KEY_ATMOSPHERE_LAMP, on ? 1 : 0);
            } catch (Exception e) {
                logger.debug("setAmbientLightEnabled tier3 (atmosphere_lamp) failed: " + e.getMessage());
            }
        }
        if (!ok) {
            logger.warn("setAmbientLightEnabled(" + on + ") failed across all three tiers");
        }
        return ok;
    }

    /**
     * Interior-ambient main-switch READBACK: 1 = on, 0 = off, {@link BydVehicleData#UNAVAILABLE}
     * when neither source answers. Mirrors the reference app's {@code isAmbientLightEnabled}
     * (Light-device status feature, then the {@code atmosphere_lamp} provider flag).
     *
     * <p>Only an exact 0/1 counts. {@code callGetSingle} returns -1 both for "absent" and for a
     * HAL failure, and the provider read needs a sentinel default for the same reason — so any
     * other value reads UNAVAILABLE rather than being coerced to "off". Without that, a trim
     * that cannot report ambient state would publish a permanent, wrong "ambient off".
     */
    public int getAmbientLightEnabled() {
        try {
            int direct = BydDeviceHelper.callGetSingle(
                    lightDevice, BydFeatureIds.LIGHT_ATMOSPHERE_MAIN_SWITCH_STATUS);
            if (direct == 0 || direct == 1) return direct;
            int flag = BydCarSettings.getInstance()
                    .readInt(BydCarSettings.KEY_ATMOSPHERE_LAMP, Integer.MIN_VALUE);
            if (flag == 0 || flag == 1) return flag;
        } catch (Exception e) {
            logger.debug("getAmbientLightEnabled failed: " + e.getMessage());
        }
        return BydVehicleData.UNAVAILABLE;
    }

    /**
     * Steering-wheel heater READBACK, raw setting-HAL domain: 2 = on, 1 = off,
     * {@link BydVehicleData#UNAVAILABLE} when the trim does not answer. Same domain as
     * {@link #setSteeringWheelHeating}.
     *
     * <p>Only an exact 1/2 counts — 0 (unpopulated) and 65535 (the not-available rail) read
     * UNAVAILABLE rather than being coerced to "off", so a trim without a heated wheel never
     * publishes a confident wrong "off".
     */
    public int getSteeringWheelHeatingState() {
        try {
            Object raw = BydDeviceHelper.callGetter(settingDevice, "getSteeringWheelHeatingState");
            if (raw instanceof Number) {
                int v = ((Number) raw).intValue();
                if (v == 1 || v == 2) return v;
            }
        } catch (Exception e) {
            logger.debug("getSteeringWheelHeatingState failed: " + e.getMessage());
        }
        return BydVehicleData.UNAVAILABLE;
    }

    /**
     * Zoned ambient on/off. "both" uses the real GLOBAL main switch above (all three tiers).
     *
     * <p>A single zone (front/rear) has NO dedicated switch on this platform, so "off" zeroes
     * that zone's brightness and "on" restores the level it had BEFORE the off — read live if
     * the trim supports it, else from the in-memory pre-off level, else full. Restoring to full
     * unconditionally (the earlier behaviour) silently reset anyone running a dimmed cabin.
     *
     * <p>zone: front/rear/both.
     */
    public boolean setAmbientLightEnabledZoned(String zone, boolean on) {
        int area = ambientZoneToArea(zone);
        if (area == 3) return setAmbientLightEnabled(on);
        if (on) {
            // Restore the level this zone had before it was dimmed out, so off→on does not
            // silently reset a user who runs the cabin at level 2 to full brightness. Falls
            // back to full only when there is no remembered/readable level (first-ever use on
            // a trim with no readback), which is the old behaviour.
            int restore = ambientZoneRestoreLevel(area);
            return applyIalBrightness(area, restore);
        }
        // Remember the pre-off level so the matching "on" can restore it. Read it BEFORE
        // zeroing; a failed read leaves the previous memory intact rather than recording 0
        // (which would make the next "on" a no-op). This read is what captures a level the
        // user set in the CAR's own UI (which we never commanded, so applyIalBrightness had no
        // chance to record it); levels we DID command are recorded at write time instead, which
        // is the only tier that works on a trim with no readback.
        int current = readIalBrightness(area);
        if (current > 0) rememberAmbientZoneLevel(area, current);
        return applyIalBrightness(area, 0);
    }

    private void rememberAmbientZoneLevel(int area, int level) {
        if (level >= 1 && level <= 5) ambientZoneLevelMemory.put(area, level);
    }

    /**
     * The level to restore for a zoned "ambient on": the live SDK level if this trim reports
     * one and it is non-zero, else the remembered pre-off level, else full (5).
     *
     * <p>A live read of 0 is ignored on purpose — the zone is currently dimmed out, which is
     * exactly the state we are leaving, so 0 would make "on" a no-op.
     */
    private int ambientZoneRestoreLevel(int area) {
        int live = readIalBrightness(area);
        if (live >= 1 && live <= 5) return live;
        Integer remembered = ambientZoneLevelMemory.get(area);
        if (remembered != null && remembered >= 1 && remembered <= 5) return remembered;
        return 5;
    }

    /**
     * Read one zone's IAL brightness LEVEL (0..5) via {@code getIALBrightness(area)}, or
     * {@link BydVehicleData#UNAVAILABLE} when the getter is absent or answers out of band.
     * The SDK getter is the 1-arg form (see the reference app); a negative is a HAL failure
     * code, not a level.
     */
    private int readIalBrightness(int area) {
        Object v = BydDeviceHelper.callGetter(settingDevice, "getIALBrightness", area);
        if (!(v instanceof Number)) return BydVehicleData.UNAVAILABLE;
        int level = ((Number) v).intValue();
        return (level >= 0 && level <= 5) ? level : BydVehicleData.UNAVAILABLE;
    }

    /** Whole-cabin ambient brightness (0..100) via the Light-device custom-brightness feature
     *  id — the pre-existing path, kept unchanged for existing callers and as the "both"
     *  fallback below. */
    public boolean setAmbientBrightness(int level) {
        try {
            if (level < 0 || level > 100) return false;
            return BydDeviceHelper.sendSetCommand(lightDevice, BydFeatureIds.LIGHT_ATMOSPHERE_CUSTOM_BRIGHTNESS_SET, level);
        } catch (Exception e) {
            logger.debug("setAmbientBrightness failed: " + e.getMessage());
            return false;
        }
    }

    /**
     * Zoned ambient brightness. {@code percent} 0..100 (converted to the SDK's 0..5 level).
     * zone: front/rear/both. For "both" (area 3), if the IAL path is rejected we
     * fall back to the whole-cabin custom-brightness feature id.
     */
    public boolean setAmbientBrightnessZoned(String zone, int percent) {
        if (percent < 0 || percent > 100) return false;
        int area = ambientZoneToArea(zone);
        int level = Math.round(percent / 100f * 5f); // percent → 0..5 SDK level
        boolean ok = applyIalBrightness(area, level);
        if (!ok && area == 3) {
            ok = setAmbientBrightness(percent);
        }
        return ok;
    }

    /**
     * IAL brightness write: select the area, then {@code setIALBrightness(area, level, 0)}
     * (level 0..5). area 1=front / 2=rear / 3=all; area 3 falls back to front-then-rear if
     * the combined write is rejected. Returns true when the SDK reports success (result == 0).
     */
    private boolean applyIalBrightness(int area, int level) {
        // Record every NON-ZERO level we command, whatever the caller. This is what makes the
        // zoned off→on restore work on a trim with NO readback: readIalBrightness returns
        // UNAVAILABLE there, so remembering only at off-time never populated the map and the
        // restore always fell through to full brightness — defeating the feature on exactly the
        // trims the memory exists for. Recording at write time also captures the level the user
        // actually chose via setAmbientBrightnessZoned. Level 0 is skipped: that IS the off
        // state, and storing it would make the next "on" a no-op.
        if (level > 0) {
            if (area == 3) { rememberAmbientZoneLevel(1, level); rememberAmbientZoneLevel(2, level); }
            else rememberAmbientZoneLevel(area, level);
        }
        boolean areaSelected = prepareAmbientArea(area);
        Object r = BydDeviceHelper.callMethod(settingDevice, "setIALBrightness", area, level, 0);
        // STRICT result == 0, deliberately. A void setIALBrightness would return null here on a
        // successful invoke, so this can under-report success — but the callers TREAT false as
        // "try the next path" (area 3 → front+rear, then the whole-cabin custom-brightness
        // feature id), and those extra attempts are what make ambient control work on this
        // fleet. Loosening this to accept-on-no-throw would stop the fallbacks from running.
        boolean ok = r instanceof Integer && ((Integer) r).intValue() == 0;
        if (!ok && area == 3) {
            ok = applyIalBrightness(1, level);
            ok = applyIalBrightness(2, level) || ok; // run both; OR so either landing = success
        }
        // Per-zone legacy fallback: the IAL setter is absent/refused on some trims, and area 3
        // has already been decomposed into front+rear above, so only areas 1/2 land here.
        if (!ok && area != 3) {
            ok = applyLegacyZoneBrightness(area, ialLevelToPercent(level), areaSelected);
        }
        return ok;
    }

    /** SDK level (0..5) → percent, the inverse of the percent→level conversion above. */
    private static int ialLevelToPercent(int level) {
        int clamped = Math.max(0, Math.min(5, level));
        return Math.round(clamped / 5f * 100f);
    }

    /** Percent (0..100) → the 0..255 byte scale some legacy brightness features expect. */
    private static int ambientPercentToByte(int percent) {
        int clamped = Math.max(0, Math.min(100, percent));
        return Math.round(clamped / 100f * 255f);
    }

    /**
     * Select an ambient zone before a write: {@code setIALArea(area, 0)}, falling back to the
     * legacy Light-device {@code ATMOSPHERE_ADJUST_AREA_SET} (written as {area} then {0}, per
     * the reference app) on trims that lack the SDK method. Returns whether the zone was
     * actually selected — the legacy whole-cabin brightness features below apply to the
     * SELECTED area, so writing them without a confirmed selection would hit the wrong zone.
     */
    private boolean prepareAmbientArea(int area) {
        if (selectIalArea(settingDevice, area)) return true;
        // Legacy selection is defined for the PHYSICAL zones only. The reference app never
        // writes the synthetic "all" code (3) to this feature — it only ever selects FRONT or
        // REAR — so sending 3 here would push an out-of-domain value the HAL has no meaning
        // for. Area 3 simply reports "not selected"; its callers already decompose into
        // front+rear, which each select their own zone properly.
        if (area != 1 && area != 2) return false;
        // The reference app pushes {area} then a trailing {0} to this feature; keep both writes
        // so a trim that needs the pair behaves identically.
        //
        // But ONLY the {area} write decides the return value. The reference ORs both results,
        // which means a HAL that refuses the zone code yet accepts 0 reports "selected" while
        // the selection actually points at area 0 (whole cabin). Our callers use that boolean to
        // decide whether the selected-area-relative brightness features are safe to write, so
        // trusting a 0-only success is precisely how "off front" would dim the rear — the thing
        // the areaSelected guard exists to prevent. Fail closed instead.
        boolean zoneSelected = BydDeviceHelper.sendSetCommand(
                lightDevice, BydFeatureIds.LIGHT_ATMOSPHERE_ADJUST_AREA_SET, area);
        BydDeviceHelper.sendSetCommand(
                lightDevice, BydFeatureIds.LIGHT_ATMOSPHERE_ADJUST_AREA_SET, 0);
        return zoneSelected;
    }

    static boolean selectIalArea(Object device, int area) {
        Object result = BydDeviceHelper.callMethod(device, "setIALArea", area, 0);
        if (result instanceof Integer && ((Integer) result).intValue() == 0) return true;
        result = BydDeviceHelper.callMethod(device, "setIALArea", area);
        return result instanceof Integer && ((Integer) result).intValue() == 0;
    }

    /**
     * Legacy per-zone brightness fallback for trims whose Setting-device IAL setter is missing
     * or refuses the write — the chain the reference app walks, in its order:
     *
     * <ol>
     *   <li>{@code ATMOSPHERE_CUSTOM_BRIGHTNESS_SET} (percent) — applies to the SELECTED area,
     *       so only attempted when the area selection was confirmed.</li>
     *   <li>{@code ATMOSPHERE_VEHICLE_BRIGHTNESS_SET} (percent, then the 0..255 byte scale) —
     *       same selected-area caveat.</li>
     *   <li>The zone's own dedicated feature id (percent), then its {@code _ALT} byte-scaled
     *       twin. These carry the zone in the feature id itself, so they need no selection.</li>
     * </ol>
     *
     * @param areaSelected whether {@link #prepareAmbientArea} confirmed the zone selection;
     *                     when false the selected-area-relative tiers are SKIPPED rather than
     *                     gambled on, so an "off front" cannot silently dim the rear instead.
     */
    private boolean applyLegacyZoneBrightness(int area, int percent, boolean areaSelected) {
        int zoneId = (area == 2)
                ? BydFeatureIds.LIGHT_AMBIENT_REAR_BRIGHTNESS
                : BydFeatureIds.LIGHT_AMBIENT_FRONT_BRIGHTNESS;
        int zoneIdAlt = (area == 2)
                ? BydFeatureIds.LIGHT_AMBIENT_REAR_BRIGHTNESS_ALT
                : BydFeatureIds.LIGHT_AMBIENT_FRONT_BRIGHTNESS_ALT;
        int asByte = ambientPercentToByte(percent);
        if (areaSelected) {
            if (BydDeviceHelper.sendSetCommand(
                    lightDevice, BydFeatureIds.LIGHT_ATMOSPHERE_CUSTOM_BRIGHTNESS_SET, percent)) return true;
            if (BydDeviceHelper.sendSetCommand(
                    lightDevice, BydFeatureIds.LIGHT_ATMOSPHERE_VEHICLE_BRIGHTNESS_SET, percent)) return true;
            if (BydDeviceHelper.sendSetCommand(
                    lightDevice, BydFeatureIds.LIGHT_ATMOSPHERE_VEHICLE_BRIGHTNESS_SET, asByte)) return true;
        }
        if (BydDeviceHelper.sendSetCommand(lightDevice, zoneId, percent)) return true;
        return BydDeviceHelper.sendSetCommand(lightDevice, zoneIdAlt, asByte);
    }

    public boolean setAmbientColor(int colorValue) {
        try {
            return BydDeviceHelper.sendSetCommand(lightDevice, BydFeatureIds.LIGHT_ATMOSPHERE_CUSTOM_COLOR_SET, colorValue);
        } catch (Exception e) {
            logger.debug("setAmbientColor failed: " + e.getMessage());
            return false;
        }
    }

    /**
     * Whole-cabin ambient colour by 1-based palette index (1-31). Delegates to the zoned path
     * with "both", so existing callers (vehicle control, MQTT) now cover BOTH zones rather than
     * only the front (the old area-1-only behaviour). See {@link #setAmbientLightZoned}.
     */
    public boolean setAmbientLight(int colour) {
        return setAmbientLightZoned("both", colour);
    }

    /**
     * Zoned ambient colour by 1-based palette index (1-31), via the Setting device's
     * {@code setIALColor(area, colour, 0)} (the OEM 3-arg form; a 2-arg form is
     * tried as a fallback for trims that expose it — the old shipping path). zone:
     * front/rear/both; "both" (area 3) falls back to front-then-rear. Returns true when the SDK
     * reports success (result == 0).
     */
    public boolean setAmbientLightZoned(String zone, int colour) {
        if (colour < 1 || colour > 31) return false;
        return applyIalColor(ambientZoneToArea(zone), colour);
    }

    private boolean applyIalColor(int area, int colour) {
        // Area select with the same SDK-then-legacy fallback the brightness path uses, so a trim
        // without setIALArea still lands the per-zone colour on the intended zone.
        boolean areaSelected = prepareAmbientArea(area);
        // Walk the arities the SDK is known to expose, widest first: 3-arg (area, colour, 0),
        // then 2-arg (area, colour), then the 1-arg (colour) form some trims ship — the last of
        // these was the only working path on those trims, so it stays in the chain. A null means
        // "absent, or void" and simply advances to the next arity; the strict result == 0 keeps
        // the area-3 → front+rear fallback below reachable, same rationale as
        // applyIalBrightness.
        Object r = BydDeviceHelper.callMethod(settingDevice, "setIALColor", area, colour, 0);
        if (r == null) r = BydDeviceHelper.callMethod(settingDevice, "setIALColor", area, colour);
        if (r == null) r = BydDeviceHelper.callMethod(settingDevice, "setIALColor", colour);
        boolean ok = r instanceof Integer && ((Integer) r).intValue() == 0;
        // One retry when the zone selection did NOT take: some trims only accept the colour
        // write on an already-selected area, and the selection can land on the second attempt.
        // Mirrors the reference app's post-selection retry.
        if (!ok && !areaSelected) {
            Object retry = BydDeviceHelper.callMethod(settingDevice, "setIALColor", area, colour, 0);
            ok = retry instanceof Integer && ((Integer) retry).intValue() == 0;
        }
        if (!ok && area == 3) {
            ok = applyIalColor(1, colour);
            ok = applyIalColor(2, colour) || ok; // run both; OR so either landing = success
        }
        // NOTE: deliberately NO fallback to LIGHT_AMBIENT_{FRONT,REAR}_COLOR here. Those
        // features take a 24-bit RGB value, not this 1-31 palette index — writing the index
        // there would command a near-black colour instead of the chosen preset. They are the
        // fallback for a true RGB setter, which this method is not.
        return ok;
    }

    // --- Seats ---

    public boolean setSeatHeating(int position, int level) {
        try {
            if (position < 1 || position > 4) return false;
            if (level < 0 || level > 3) return false;
            boolean dilink5 = isDiLink5Vehicle();
            if (dilink5 && !BydDeviceHelper.isDiLink5AdapterReady(
                    context, settingDevice, "getSettingAdapterManager")) {
                logger.warn("setSeatHeating: setting adapter is not ready");
                return false;
            }
            // SDK method: settingDevice.setSeatHeatingState(position, normalizedLevel)
            // Level normalization: coerceIn(level, 0, 2) + 1 → 0→1(off), 1→2(low), 2→3(high)
            int normalizedLevel = Math.min(level, 2) + 1;
            Object result = BydDeviceHelper.callMethod(settingDevice, "setSeatHeatingState", position, normalizedLevel);
            boolean accepted =
                    result instanceof Integer && ((Integer) result).intValue() == 0;
            if (!accepted) return false;
            if (dilink5) return confirmSeatClimateWrite(true, position, normalizedLevel - 1);
            // 0.1.16.1 (Koordination 23.10.): auch ohne DiLink 5 die Wirkung prüfen – der HAL meldet 0 auch,
            // wenn ein schlafendes Auto den Befehl ignoriert. Lesbar und nicht erreicht = Fehlschlag (der Router
            // weicht dann nur bei nachweislich ausgeschaltetem Auto auf die Cloud aus); nicht lesbar = HAL glauben.
            int echo = warteAufSitzEcho(true, position, normalizedLevel - 1, SITZ_ECHO_MS);
            if (echo == ECHO_AUS) {
                logger.warn("setSeatHeating(" + position + ", " + level + "): keine Wirkung binnen "
                        + SITZ_ECHO_MS + " ms – lokal fehlgeschlagen");
                return false;
            }
            return true;
        } catch (Exception e) {
            logger.debug("setSeatHeating failed: " + e.getMessage());
            return false;
        }
    }

    public boolean setSeatVentilation(int position, int level) {
        try {
            if (position < 1 || position > 4) return false;
            if (level < 0 || level > 3) return false;
            boolean dilink5 = isDiLink5Vehicle();
            if (dilink5 && !BydDeviceHelper.isDiLink5AdapterReady(
                    context, settingDevice, "getSettingAdapterManager")) {
                logger.warn("setSeatVentilation: setting adapter is not ready");
                return false;
            }
            // Level normalization: coerceIn(level, 0, 2) + 1 → 0→1(off), 1→2(low), 2→3(high).
            // Matches the OEM firmware's seat-level normalization.
            int normalizedLevel = Math.min(level, 2) + 1;

            // Capability probe via BYDAutoSettingDevice.hasFeature() — ADVISORY ONLY. A trim
            // without ventilated seats (e.g. Atto 3 base) reports NOT_HAS_THE_FEATURE, which is
            // worth surfacing, but the probe cannot distinguish "no such hardware" from "the
            // method is absent / threw / answered something unexpected", and it may not answer
            // while the car is asleep. It therefore must NOT veto the write: a field log showed
            // 353 seat-vent commands reported as failures on a car that HAS ventilated seats,
            // because a single non-1 probe result was cached for the whole daemon lifetime.
            // Re-probed until it gives a definitive yes so one bad reading isn't permanent.
            if (!dilink5 && !seatVentFeatureProbed) {
                int probe = probeFeatureState(settingDevice, "SEAT_VENTILATING");
                // Latch only a definitive answer; INDETERMINATE leaves it open to re-probe.
                if (probe != FEATURE_INDETERMINATE) {
                    seatVentFeatureProbed = true;
                    seatVentFeatureSupported = (probe == FEATURE_SUPPORTED);
                }
                if (probe != FEATURE_SUPPORTED) {
                    logger.warn("Seat ventilation: hasFeature(\"SEAT_VENTILATING\") → "
                        + describeFeatureState(probe) + " (advisory only; the write still proceeds "
                        + "and the HAL's own return decides). UI may grey out the control only on "
                        + "UNSUPPORTED.");
                }
            }

            // Use the canonical SDK method directly. This matches the OEM
            // firmware's seat-ventilation setter, and the BYD stub SDK at
            // android/hardware/bydauto/setting/BYDAutoSettingDevice.java only
            // defines this name. The previous "fallback chain" of
            // setSeatBlowingState / setSeatCoolingState / etc. was guesswork
            // — none of those exist in the OEM firmware or the
            // stub SDK. Removed.
            Method m;
            try {
                m = settingDevice.getClass().getMethod("setSeatVentilatingState", int.class, int.class);
            } catch (NoSuchMethodException nsme) {
                logger.warn("Seat ventilation: setSeatVentilatingState not present on this firmware "
                    + "(framework-side gap, not hardware) — cannot control ventilation.");
                return false;
            }
            if (VehicleActuatorBridge.isDiLink5RequestExpired()) return false;
            Object result = m.invoke(settingDevice, position, normalizedLevel);
            boolean accepted = result instanceof Integer && ((Integer) result).intValue() == 0;
            if (!accepted) {
                logger.warn("setSeatVentilatingState(" + position + ", " + normalizedLevel
                    + ") returned " + result + " (expected 0)");
                return false;
            }
            // This HAL returns 0 even when an asleep vehicle ignores the write. Give the
            // setting rail a short window to settle and require matching readback whenever
            // that getter is available; a confirmed mismatch lets the router fall through
            // to BYD Cloud instead of reporting a false local success.
            int requestedLevel = normalizedLevel - 1;
            int actualLevel = BydVehicleData.UNAVAILABLE;
            for (int attempt = 0; attempt < 3; attempt++) {
                actualLevel = readSeatClimateNow(false, position);
                if (actualLevel == requestedLevel) {
                    if (dilink5) {
                        markDiLink5SeatVentilationSupported(position);
                    }
                    return true;
                }
                if (attempt < 2) SystemClock.sleep(75L);
            }
            if (actualLevel == BydVehicleData.UNAVAILABLE) {
                if (dilink5) {
                    logger.warn("Seat ventilation readback unavailable after accepted write; "
                            + "reporting failure for position=" + position);
                    return false;
                }
                logger.info("Seat ventilation readback unavailable after accepted write; "
                    + "trusting HAL result for position=" + position);
                return true;
            }
            logger.warn("Seat ventilation write was accepted but did not take: position="
                + position + " requested=" + requestedLevel + " actual=" + actualLevel);
            return false;
        } catch (Exception e) {
            logger.debug("setSeatVentilation failed: " + e.getMessage());
            return false;
        }
    }

    private boolean confirmSeatClimateWrite(
            boolean heat, int position, int requestedLevel) {
        int actualLevel = BydVehicleData.UNAVAILABLE;
        for (int attempt = 0; attempt < 3; attempt++) {
            actualLevel = readSeatClimateNow(heat, position);
            if (actualLevel == requestedLevel) return true;
            if (attempt < 2) SystemClock.sleep(75L);
        }
        logger.warn("Seat " + (heat ? "heating" : "ventilation")
                + " write did not take: position=" + position
                + " requested=" + requestedLevel + " actual=" + actualLevel);
        return false;
    }

    /**
     * Recall a stored driver-side seat memory position (slot 1 or 2) — moves the
     * seat to whatever was previously saved into that slot.
     *
     * <p>Uses the "WAKE" feature id ({@code SET_LF_MEMORY_LOCATION_WAKE_SET}): on
     * this platform the memory subsystem has two distinct ids per seat — a plain
     * "SET" id that <em>stores</em> the current physical position into a slot, and
     * a "WAKE" id that <em>recalls</em> (activates) a stored slot. This is the
     * recall half; {@link #setSeatMemorySave} is the store half. SDK feature lives
     * on settingDevice — Adas.* IDs do not accept this set.
    */
    public boolean setSeatMemoryPosition(int position) {
        DiLink5Confirmation confirmation = null;
        try {
            if (position < 1 || position > 2) return false;
            if (drivingSafetyBlocked(DrivingSafetyGuard.GUARD_POSITIONING)) return false;
            if (isDiLink5Vehicle()) {
                Boolean requestAccOn =
                        VehicleActuatorBridge.currentDiLink5RequestAccOn();
                Boolean liveAccOn =
                        at.greenchili.surfmate.monitor.AccMonitor
                                .probeDiLink5AccOn(context);
                boolean accReady = VehicleActuatorBridge.hasDiLink5RequestScope()
                        ? !VehicleActuatorBridge.isDiLink5RequestExpired()
                                && Boolean.TRUE.equals(requestAccOn)
                        : at.greenchili.surfmate.monitor.AccMonitor
                                        .isAccStateAuthoritative()
                                && at.greenchili.surfmate.monitor.AccMonitor
                                        .isAccStateFreshForSafety()
                                && at.greenchili.surfmate.monitor.AccMonitor.isAccOn();
                accReady = accReady && !Boolean.FALSE.equals(liveAccOn);
                if (!accReady) {
                    logger.warn("setSeatMemoryPosition: fresh ACC-on state is required");
                    return false;
                }
                if (!BydDeviceHelper.isDiLink5AdapterReady(
                        context, settingDevice, "getSettingAdapterManager")) {
                    logger.warn("setSeatMemoryPosition: setting adapter is not ready");
                    return false;
                }
                confirmation = DiLink5Confirmation.seatMemory(position, 2);
                if (!diLink5SeatMemoryConfirmation.compareAndSet(
                        null, confirmation)) {
                    logger.warn("setSeatMemoryPosition: another seat-memory operation is pending");
                    return false;
                }
            }
            Integer result = setSeatMemoryCommand(
                    BydFeatureIds.SETTING_LF_MEMORY_LOCATION_WAKE_SET, position);
            // The DiLink 5 feature-id dispatcher returns an actual Integer and may
            // use a positive acceptance code. Never manufacture success for a void
            // or otherwise unexpected reflection result.
            boolean accepted = result != null && result.intValue() >= 0;
            if (!accepted || confirmation == null) return accepted;
            long timeoutMs = diLink5CommandConfirmationTimeoutMs(
                    VehicleActuatorBridge.currentDiLink5RequestDeadline(),
                    SystemClock.elapsedRealtime());
            if (!confirmation.await(timeoutMs)) {
                logger.warn("setSeatMemoryPosition: recall result was not confirmed");
                return false;
            }
            return isDiLink5SeatMemorySuccess(confirmation.code);
        } catch (Exception e) {
            logger.debug("setSeatMemoryPosition failed: " + e.getMessage());
        } finally {
            if (confirmation != null) {
                diLink5SeatMemoryConfirmation.compareAndSet(
                        confirmation, null);
            }
        }
        return false;
    }

    void completeDiLink5SeatMemory(
            int position, int location, int state, int resultCode) {
        DiLink5Confirmation confirmation =
                diLink5SeatMemoryConfirmation.get();
        if (confirmation != null
                && confirmation.matchesSeatMemory(position, location, state)
                && diLink5SeatMemoryConfirmation.compareAndSet(
                        confirmation, null)) {
            confirmation.complete(resultCode);
        }
    }

    static boolean isDiLink5SeatMemoryCallback(
            int slot, int expectedState,
            int position, int location, int state) {
        return DiLink5Confirmation.seatMemory(slot, expectedState)
                .matchesSeatMemory(position, location, state);
    }

    static boolean isDiLink5SeatMemorySuccess(int resultCode) {
        return resultCode == 0;
    }

    static long diLink5CommandConfirmationTimeoutMs(
            long requestDeadlineElapsedMs, long nowElapsedMs) {
        if (requestDeadlineElapsedMs <= 0L) {
            return DILINK5_COMMAND_CONFIRM_TIMEOUT_MS;
        }
        return Math.max(0L, Math.min(
                DILINK5_COMMAND_CONFIRM_TIMEOUT_MS,
                requestDeadlineElapsedMs - nowElapsedMs));
    }

    /**
     * Save (store) the driver seat's <em>current</em> physical position into a
     * memory slot (1 or 2) — the mirror of {@link #setSeatMemoryPosition}. This
     * writes to the same slots as the physical door memory buttons, so a save here
     * overwrites what those buttons would recall.
     *
     * <p>Uses the "SET" feature id ({@code SET_LF_MEMORY_LOCATION_SET}), not the
     * "WAKE" recall id. Same signature-permission caveat as every other
     * settingDevice write (CPD, seat heat/vent): the SDK method resolves and rides
     * the identical {@link BydDeviceHelper#callSetSingle} path, but the HAL may
     * reject the write from our UID on a firmware that server-side-gates it
     * (HAL failure = -1 / -2147482648). Returns true when the HAL accepts.
    */
    public boolean setSeatMemorySave(int position) {
        DiLink5Confirmation confirmation = null;
        try {
            if (position < 1 || position > 2) return false;
            if (isDiLink5Vehicle()) {
                if (!BydDeviceHelper.isDiLink5AdapterReady(
                        context, settingDevice, "getSettingAdapterManager")) {
                    logger.warn("setSeatMemorySave: setting adapter is not ready");
                    return false;
                }
                confirmation = DiLink5Confirmation.seatMemory(position, 1);
                if (!diLink5SeatMemoryConfirmation.compareAndSet(
                        null, confirmation)) {
                    logger.warn("setSeatMemorySave: another seat-memory operation is pending");
                    return false;
                }
                Object result = BydDeviceHelper.callMethod(
                        settingDevice, "saveSeatParamsAll", position, 1);
                boolean accepted = result instanceof Integer
                        && ((Integer) result).intValue() >= 0;
                if (!accepted) return false;
                long timeoutMs = diLink5CommandConfirmationTimeoutMs(
                        VehicleActuatorBridge.currentDiLink5RequestDeadline(),
                        SystemClock.elapsedRealtime());
                if (!confirmation.await(timeoutMs)) {
                    logger.warn("setSeatMemorySave: save result was not confirmed");
                    return false;
                }
                return isDiLink5SeatMemorySuccess(confirmation.code);
            }
            int result = setSeatMemoryCommand(
                    BydFeatureIds.SETTING_LF_MEMORY_LOCATION_SET, position);
            // See setSeatMemoryPosition: >= 0 is the correct success test (SDK
            // SUCCESS code is not guaranteed 0; -1/-2147482648 are the failures).
            return result >= 0;
        } catch (Exception e) {
            logger.debug("setSeatMemorySave failed: " + e.getMessage());
        } finally {
            if (confirmation != null) {
                diLink5SeatMemoryConfirmation.compareAndSet(
                        confirmation, null);
            }
        }
        return false;
    }

    private Integer setSeatMemoryCommand(int featureId, int position) {
        return isDiLink5Vehicle()
                ? BydDeviceHelper.sendSetCommandIntegerResult(
                        settingDevice, featureId, position)
                : BydDeviceHelper.callSetSingle(settingDevice, featureId, position);
    }

    int readDiLink5ChildPresenceDetection() {
        if (!isDiLink5Vehicle()
                || !BydDeviceHelper.isDiLink5AdapterReady(
                        context, settingDevice, "getSettingAdapterManager")) {
            return BydVehicleData.UNAVAILABLE;
        }
        Object result = BydDeviceHelper.callGetter(
                settingDevice, "getCpdImsSwitchState");
        if (!(result instanceof Number)) return BydVehicleData.UNAVAILABLE;
        int value = ((Number) result).intValue();
        return isChildPresenceDetectionValue(value)
                ? value : BydVehicleData.UNAVAILABLE;
    }

    static boolean isChildPresenceDetectionValue(int value) {
        return value >= 1 && value <= 3;
    }

    void completeDiLink5ChildPresence(int value) {
        DiLink5Confirmation confirmation = diLink5CpdConfirmation.get();
        if (confirmation != null
                && confirmation.matchesValue(value)
                && diLink5CpdConfirmation.compareAndSet(
                        confirmation, null)) {
            confirmation.complete(0);
        }
    }

    public boolean setChildPresenceDetection(int value) {
        DiLink5Confirmation confirmation = null;
        try {
            if (!isChildPresenceDetectionValue(value)) return false;
            if (!isDiLink5Vehicle()) {
                return BydDeviceHelper.sendSetCommand(
                        settingDevice,
                        BydFeatureIds.SETTING_CPD_SWITCH_STATUS_SET,
                        value);
            }
            if (!BydDeviceHelper.isDiLink5AdapterReady(
                    context, settingDevice, "getSettingAdapterManager")) {
                logger.warn("setChildPresenceDetection: setting adapter is not ready");
                return false;
            }
            confirmation = DiLink5Confirmation.value(value);
            if (!diLink5CpdConfirmation.compareAndSet(
                    null, confirmation)) {
                logger.warn("setChildPresenceDetection: another operation is pending");
                return false;
            }
            Object result = BydDeviceHelper.callMethod(
                    settingDevice, "setCpdImsSwitchState", value);
            if (!(result instanceof Number)
                    || ((Number) result).intValue() < 0) {
                return false;
            }

            long timeoutMs = diLink5CommandConfirmationTimeoutMs(
                    VehicleActuatorBridge.currentDiLink5RequestDeadline(),
                    SystemClock.elapsedRealtime());
            long deadline = SystemClock.elapsedRealtime() + timeoutMs;
            do {
                if (readDiLink5ChildPresenceDetection() == value) return true;
                long remaining = deadline - SystemClock.elapsedRealtime();
                if (remaining <= 0L) return false;
                if (confirmation.await(Math.min(75L, remaining))) {
                    return confirmation.code == 0;
                }
            } while (true);
        } catch (Exception e) {
            logger.debug("setChildPresenceDetection failed: " + e.getMessage());
        } finally {
            if (confirmation != null) {
                diLink5CpdConfirmation.compareAndSet(
                        confirmation, null);
            }
        }
        return false;
    }

    /**
     * Probe (and cache) whether the trim has ventilated seats. Used by the
     * vehicle-control UI to grey out the cool buttons on cars without the
     * hardware (e.g. base-trim Atto 3, Seal without comfort package).
     *
     * <p>FAILS OPEN: an INDETERMINATE probe (method absent / threw / unexpected value, or the
     * device asleep) reports supported and does not latch, so the control stays usable and the
     * probe is retried. Only a definitive NOT_HAS_THE_FEATURE greys the control out.
     */
    public boolean isSeatVentilationSupported() {
        if (isDiLink5Vehicle()) {
            Boolean driver = getSeatVentilationSupport(1);
            Boolean passenger = getSeatVentilationSupport(2);
            return !Boolean.FALSE.equals(driver)
                    || !Boolean.FALSE.equals(passenger);
        }
        return isLegacySeatVentilationSupported();
    }

    public Boolean getSeatVentilationSupport(int position) {
        if (position < 1 || position > 2) return null;
        if (!isDiLink5Vehicle()) {
            return Boolean.valueOf(isLegacySeatVentilationSupported());
        }
        if (isDiLink5BridgeConsumer()) {
            BydVehicleData current = snapshot.get();
            if (current == null
                    || current.seatVentilationSupport == null
                    || current.seatVentilationSupport.length < position) {
                return null;
            }
            int supported = current.seatVentilationSupport[position - 1];
            return supported == 1 ? Boolean.TRUE
                    : supported == 0 ? Boolean.FALSE : null;
        }
        return probeDiLink5SeatVentilationSupport(position);
    }

    Boolean probeDiLink5SeatVentilationSupport(int position) {
        Boolean confirmed = diLink5SeatVentilationSupport.get(position - 1);
        if (Boolean.TRUE.equals(confirmed)) return Boolean.TRUE;

        boolean adapterReady = BydDeviceHelper.isDiLink5AdapterReady(
                context, acDevice, "getHvacAdapterManager");
        String getter = position == 1
                ? "getDriverSeatVentilating2aaConfig"
                : "getPassengerSeatVentilating2aaConfig";
        Object value = adapterReady
                ? BydDeviceHelper.callGetter(acDevice, getter) : null;
        Boolean configured = diLink5SeatVentilationSupportFromConfig(
                value instanceof Number
                        ? ((Number) value).intValue()
                        : BydVehicleData.UNAVAILABLE,
                adapterReady);
        if (Boolean.TRUE.equals(configured)) {
            markDiLink5SeatVentilationSupported(position);
            return Boolean.TRUE;
        }

        BydVehicleData current = snapshot.get();
        if (current != null && current.seatCool != null
                && current.seatCool.length >= position
                && current.seatCool[position - 1] > 0) {
            markDiLink5SeatVentilationSupported(position);
            return Boolean.TRUE;
        }
        return configured;
    }

    private boolean isLegacySeatVentilationSupported() {
        if (!seatVentFeatureProbed) {
            int probe = probeFeatureState(settingDevice, "SEAT_VENTILATING");
            if (probe == FEATURE_INDETERMINATE) return true; // fail open, re-probe next call
            seatVentFeatureProbed = true;
            seatVentFeatureSupported = (probe == FEATURE_SUPPORTED);
        }
        return seatVentFeatureSupported;
    }

    void markDiLink5SeatVentilationSupported(int position) {
        if (position >= 1 && position <= 2) {
            diLink5SeatVentilationSupport.set(position - 1, Boolean.TRUE);
        }
    }

    static Boolean diLink5SeatVentilationSupportFromConfig(
            int config, boolean adapterReady) {
        if (!adapterReady) return null;
        if (config == 0) return Boolean.FALSE;
        return config >= 1 && config <= 7 ? Boolean.TRUE : null;
    }

    /**
     * Capability probe via BYDAutoSettingDevice.hasFeature(String), tri-state.
     *
     * <p>The canonical SDK returns DEVICE_HAS_THE_FEATURE(1) / DEVICE_NOT_HAS_THE_FEATURE(0).
     * Only those two are definitive. A null device, an absent method, a thrown exception or a
     * non-numeric/out-of-domain answer means we genuinely do not know →
     * {@link #FEATURE_INDETERMINATE}.
     *
     * @return {@link #FEATURE_SUPPORTED}, {@link #FEATURE_UNSUPPORTED} or
     *         {@link #FEATURE_INDETERMINATE}
     */
    private static int probeFeatureState(Object settingDevice, String feature) {
        if (settingDevice == null || feature == null) return FEATURE_INDETERMINATE;
        try {
            Method m = settingDevice.getClass().getMethod("hasFeature", String.class);
            Object result = m.invoke(settingDevice, feature);
            if (result instanceof Number) {
                int v = ((Number) result).intValue();
                if (v == 1) return FEATURE_SUPPORTED;
                if (v == 0) return FEATURE_UNSUPPORTED;
            }
            return FEATURE_INDETERMINATE; // unexpected shape/value — don't guess
        } catch (Exception e) {
            return FEATURE_INDETERMINATE;
        }
    }

    /** Human-readable probe state for logs (never a hardcoded value — that hid the real answer). */
    private static String describeFeatureState(int state) {
        switch (state) {
            case FEATURE_SUPPORTED:   return "SUPPORTED(1)";
            case FEATURE_UNSUPPORTED: return "UNSUPPORTED(0)";
            default:                  return "INDETERMINATE (absent/threw/unexpected value)";
        }
    }

    // --- Lights ---

    public boolean setDayTimeLight(boolean enable) {
        try {
            Object result = BydDeviceHelper.callMethod(lightDevice, "setDayTimeLightState", enable ? 1 : 2);
            return result instanceof Integer && ((Integer) result).intValue() == 0;
        } catch (Exception e) {
            logger.debug("setDayTimeLight failed: " + e.getMessage());
        }
        return false;
    }

    static int diLink5HazardCommand(boolean enabled) {
        return enabled ? 1 : 2;
    }

    /**
     * Set hazard (double-flash) lights on/off. DI5 exposes a dedicated named setter with
     * 1=on / 2=off; older modes retain the existing feature-id path.
     */
    public boolean setHazardLights(boolean enable) {
        if (lightDevice == null) return false;
        try {
            if (isDiLink5Vehicle()) {
                Object result = BydDeviceHelper.callMethod(
                        lightDevice, "setTurnLightsFlashState",
                        diLink5HazardCommand(enable));
                if (result instanceof Number && ((Number) result).intValue() == 0) {
                    return true;
                }
            }
            int code = BydDeviceHelper.sendSetCommandRaw(
                    lightDevice, HazardLightProbe.LIGHT_CMD_DOUBLE_FLASH, enable ? 1 : 2);
            // sendSetCommandRaw returns the raw SDK code: 0 = accepted. A negative code
            // (e.g. -2147482648 FAILED) means the HAL refused the write.
            return code == 0;
        } catch (Exception e) {
            logger.debug("setHazardLights failed: " + e.getMessage());
        }
        return false;
    }

    // --- ADAS ---

    /**
     * Speed-limit warning on/off. Value convention on=2/off=1 (matches the reference
     * SDK). Two feature ids exist for this on different trims: our original
     * {@code ADAS_SLW_FUNC_SWITCH_STATE_SET} (name absent from the reference SDK — a
     * trim-specific id), and the reference's own {@code ADAS_ISLA_SWITCH_SET} (ISLA,
     * the id its speed-limit-alert control uses). Rather than bet on one, try the SLW id
     * first and, if the HAL refuses it, fall back to the ISLA id — so the control works
     * whichever id this trim honours. Both are writes on adasDevice via callSetSingle
     * (0 = accepted).
     */
    public boolean setSpeedLimitWarning(boolean enable) {
        int v = enable ? 2 : 1;
        try {
            // Route through setAdasFeature → sendSetCommand (success = code >= 0), the SAME
            // path the OEM vehicle-control app's setSpeedLimitAlert uses for the ISLA id and the
            // convention every other feature-id ADAS setter here already uses. The old
            // callSetSingle(...) == 0 used the fragile 3-int set() overload AND an exact-zero
            // test, so a benign non-zero-positive HAL return was read as failure (the
            // reported "speed-limit warning doesn't work"). A refused primary id still
            // returns the large-negative FAILED code, so the ISLA fallback is still tried.
            if (setAdasFeature(BydFeatureIds.ADAS_SLW_FUNC_SWITCH_STATE_SET, v)) {
                return true;
            }
            // Primary id refused → fall back to the reference-confirmed ISLA id.
            logger.info("setSpeedLimitWarning: SLW id refused, trying ISLA id");
            return setAdasFeature(BydFeatureIds.ADAS_ISLA_SWITCH_SET, v);
        } catch (Exception e) {
            logger.debug("setSpeedLimitWarning failed: " + e.getMessage());
        }
        return false;
    }

    /**
     * Lane-assist mode (Lane Departure Warning / Prevention) via the OEM firmware's
     * dedicated {@code BYDAutoADASDevice.setLKSMode(int)} method — NOT the generic
     * {@code set(featureId,value)} path, and NOT the ELKA (emergency) switch the old
     * impl mistakenly wrote to on the wrong (setting) device.
     *
     * <p>Takes an APP-LEVEL mode and maps it to the MCU value the HAL expects, per the
     * OEM firmware: {@code 0→0 (Off), 1→1 (LDW), 2→4 (LDP), 3→3 (LDW+LDP)}. Note the
     * non-contiguous 2→4 — LDP is MCU value 4, so a naive pass-through would set the
     * wrong mode. Probed by name so an SDK rename surfaces at WARN rather than silently
     * writing to a dead device.
     */
    public boolean setLaneAssistMode(int mode) {
        if (ensureAdasDevice() == null) {
            logger.warn("setLaneAssistMode: adasDevice unavailable");
            return false;
        }
        int mcuValue;
        switch (mode) {
            case 1:  mcuValue = 1; break; // LDW
            case 2:  mcuValue = 4; break; // LDP (MCU 4, not 2)
            case 3:  mcuValue = 3; break; // LDW + LDP
            case 0:
            default: mcuValue = 0; break; // Off
        }
        Method m;
        try {
            m = adasDevice.getClass().getMethod("setLKSMode", int.class);
        } catch (NoSuchMethodException nsme) {
            logger.warn("setLKSMode: method not present on "
                + adasDevice.getClass().getSimpleName()
                + " — lane-assist control unsupported on this OEM build");
            return false;
        } catch (Exception e) {
            logger.warn("setLKSMode lookup failed: " + e.getMessage());
            return false;
        }
        try {
            // Accept-on-no-throw (matches the OEM vehicle-control app's setLaneAssistMode and
            // our setAdasReflection/mirror-fold/brightness contract) — do NOT gate on the
            // SDK return, which can be a benign non-zero/negative code read as failure.
            if (VehicleActuatorBridge.isDiLink5RequestExpired()) return false;
            m.invoke(adasDevice, mcuValue);
            logger.info("setLKSMode(mode=" + mode + " mcu=" + mcuValue + ") invoked");
            return true;
        } catch (Exception e) {
            logger.warn("setLKSMode(mode=" + mode + " mcu=" + mcuValue + ") failed: " + e.getMessage());
            return false;
        }
    }

    /**
     * Current lane-assist mode as app-level {@code 0=Off / 1=LDW / 2=LDP / 3=LDW+LDP},
     * or -1 if unavailable. Reads {@code BYDAutoADASDevice.getLKSMode()} and undoes the
     * setter's app→MCU mapping (MCU {@code 0→0, 1→1, 4→2, 3→3}). Used for toggle/cycle
     * readback and UI state.
     */
    public int getLaneAssistMode() {
        if (ensureAdasDevice() == null) return -1;
        try {
            Method m = adasDevice.getClass().getMethod("getLKSMode");
            Object r = m.invoke(adasDevice);
            if (!(r instanceof Number)) return -1;
            int mcu = ((Number) r).intValue();
            if (mcu == BydFeatureIds.SDK_NOT_AVAILABLE) return -1;
            switch (mcu) {
                case 0: return 0; // Off
                case 1: return 1; // LDW
                case 4: return 2; // LDP
                case 3: return 3; // LDW + LDP
                default: return -1;
            }
        } catch (NoSuchMethodException nsme) {
            return -1;
        } catch (Exception e) {
            logger.debug("getLaneAssistMode failed: " + e.getMessage());
            return -1;
        }
    }

    /**
     * Return the ADAS device, re-acquiring it on demand if it is currently null.
     *
     * <p>{@code adasDevice} is normally bound once during {@link #init(Context)}. But if the
     * ADAS HAL binder isn't ready at daemon startup (a boot race), that single bind returns
     * null and — with no re-acquire path — EVERY ADAS control (cross-traffic brake/alert,
     * TLA/DOW/RCW, ISLC/ELKA/FCW, BSD/AEB/TSR, ESP, lane-assist) stays permanently dead for
     * the collector's lifetime. This mirrors the OEM SDK reference's own ensure-device pattern:
     * if already bound, reuse it; otherwise attempt a fresh bind now so a transient startup
     * null self-heals on the next control call. A genuinely absent class on an unsupported
     * trim still returns null, same as before.
     */
    Object ensureAdasDevice() {
        if (adasDevice != null) return adasDevice;
        if (context == null) {
            // init() hasn't run yet — nothing to bind against.
            return null;
        }
        Object device = BydDeviceHelper.getDevice(ADAS_DEVICE_CLASS, context);
        if (device != null) {
            adasDevice = device;
            logger.info("ensureAdasDevice: ADAS device re-acquired on demand (was null at init)");
        } else {
            logger.warn("ensureAdasDevice: ADAS device still unavailable on re-acquire");
        }
        return adasDevice;
    }

    /** Generic ADAS feature-id write on the ADAS device. False if device unavailable. */
    private boolean setAdasFeature(int featureId, int value) {
        if (ensureAdasDevice() == null) {
            logger.warn("setAdasFeature: adasDevice unavailable (id=" + featureId + ")");
            return false;
        }
        try {
            return BydDeviceHelper.sendSetCommand(adasDevice, featureId, value);
        } catch (Exception e) {
            logger.debug("setAdasFeature(id=" + featureId + ",v=" + value + ") failed: " + e.getMessage());
            return false;
        }
    }

    /**
     * Generic ADAS reflection write for functions with a dedicated method and no feature
     * id (BSD/AEB/SLA/…), mirroring {@link #setLaneAssistMode}'s setLKSMode path. False
     * if the device or method is absent on this OEM build.
     *
     * <p>SUCCESS SEMANTICS: accept-on-no-throw — the SAME contract the OEM vehicle-control app
     * app uses for EVERY ADAS reflection setter (it invokes {@code setBSDState/setSLAState/
     * setAEBState/setLKSMode/…} and unconditionally returns true, never inspecting the SDK
     * return). Routing these through {@link #isSdkWriteSuccess} was the reported "most ADAS
     * controls don't work" bug: that helper reports failure when the SDK method returns
     * Boolean {@code false} or a benign NEGATIVE int, so a physically-successful write was
     * misreported as failed and the automation/keymap said it didn't work. This mirrors the
     * fix already applied to {@link #setMirrorsFolded} and {@link #setBrightnessViaMethodOn}.
     * The invoke NOT throwing is the success signal; only a missing method or a thrown
     * invoke is a real failure.
     */
    private boolean setAdasReflection(String method, int value) {
        if (ensureAdasDevice() == null) {
            logger.warn(method + ": adasDevice unavailable");
            return false;
        }
        try {
            Method m = adasDevice.getClass().getMethod(method, int.class);
            if (VehicleActuatorBridge.isDiLink5RequestExpired()) return false;
            m.invoke(adasDevice, value);
            logger.info(method + "(" + value + ") invoked");
            return true;
        } catch (NoSuchMethodException nsme) {
            logger.warn(method + ": not present on " + adasDevice.getClass().getSimpleName()
                    + " — unsupported on this OEM build");
            return false;
        } catch (Exception e) {
            logger.warn(method + "(" + value + ") failed: " + e.getMessage());
            return false;
        }
    }

    /** Blind-Spot Detection on/off — reflection setBSDState (on=1/off=0). */
    public boolean setBlindSpotDetection(boolean enabled) {
        return setAdasReflection("setBSDState", enabled ? 1 : 0);
    }

    /**
     * Automatic Emergency Braking. SAFETY-CRITICAL and ENABLE-ONLY — enforced HERE, at
     * the single chokepoint, not just in the automation action. A disable request from
     * ANY entry point (automation, key mapping, MQTT/Home Assistant, cloud) is refused,
     * so no path can silently switch off collision braking. The automation action only
     * offers "on"; but the keymap catalog + MQTT switch could pass false, so we reject
     * it defensively here. (The HAL/ECU also re-arms AEB each ignition regardless.)
     * Returns true only on a successful ENABLE; false for a refused disable or a failed
     * write. Reflection setAEBState, on=1.
     */
    public boolean setEmergencyBraking(boolean enabled) {
        if (!enabled) {
            logger.warn("setEmergencyBraking: refusing to DISABLE AEB — enable-only safety control");
            return false;
        }
        return setAdasReflection("setAEBState", 1);
    }

    /** Traffic Sign Recognition on/off — reflection setSLAState (on=1/off=0). */
    public boolean setTrafficSignRecognition(boolean enabled) {
        return setAdasReflection("setSLAState", enabled ? 1 : 0);
    }

    /** Rear Cross Traffic Alert on/off (RCTA id, on=1/off=0). */
    public boolean setRearCrossTrafficAlert(boolean enabled) {
        return setAdasFeature(BydFeatureIds.ADAS_RCTA_STATE_SET, enabled ? 1 : 0);
    }

    /** Rear Cross Traffic BRAKE on/off (ECTB id, on=1/off=0). SAFETY (auto-brake). */
    public boolean setRearCrossTrafficBraking(boolean enabled) {
        return setAdasFeature(BydFeatureIds.ADAS_ECTB_STATE_SET, enabled ? 1 : 0);
    }

    /**
     * Front cross-traffic switch encoding. Both alert and brake controls use
     * 2=on / 1=off; their user-facing on/off payloads must not be passed through.
     */
    static int frontCrossTrafficSwitchValue(boolean enabled) {
        return enabled ? 2 : 1;
    }

    /** Front Cross Traffic Alert on/off (FCTA id, on=2/off=1). */
    public boolean setFrontCrossTrafficAlert(boolean enabled) {
        return setAdasFeature(BydFeatureIds.ADAS_FCTA_SWITCH_SET, frontCrossTrafficSwitchValue(enabled));
    }

    /** Front Cross Traffic BRAKE on/off (FCTB id, on=2/off=1). SAFETY (auto-brake). */
    public boolean setFrontCrossTrafficBraking(boolean enabled) {
        return setAdasFeature(BydFeatureIds.ADAS_FCTB_SWITCH_SET, frontCrossTrafficSwitchValue(enabled));
    }

    /** Traffic Light Attention on/off (TLA id, on=1/off=0). */
    public boolean setTrafficLightAttention(boolean enabled) {
        return setAdasFeature(BydFeatureIds.ADAS_TLA_SWITCH_SET, enabled ? 1 : 0);
    }

    /** Open-Door Warning on/off (DOW id, on=1/off=0). */
    public boolean setOpenDoorWarning(boolean enabled) {
        return setAdasFeature(BydFeatureIds.ADAS_DOW_STATE_SET, enabled ? 1 : 0);
    }

    /** Rear Collision Warning on/off (RCW id, on=1/off=0). */
    public boolean setRearCollisionWarning(boolean enabled) {
        return setAdasFeature(BydFeatureIds.ADAS_RCW_STATE_SET, enabled ? 1 : 0);
    }

    /** Speed Limit Control (ISLC) on/off (on=2/off=1, per OEM convention). */
    public boolean setSpeedLimitControl(boolean enabled) {
        return setAdasFeature(BydFeatureIds.ADAS_ISLC_SWITCH_SET, enabled ? 2 : 1);
    }

    /** Emergency / Urgent Lane Keeping (ELKA) on/off (on=2/off=1). SAFETY (auto-steer). */
    public boolean setEmergencyLaneKeeping(boolean enabled) {
        return setAdasFeature(BydFeatureIds.ADAS_ELKA_SWITCH_SET, enabled ? 2 : 1);
    }

    /**
     * Forward Collision Warning sensitivity LEVEL (not on/off): 0=off, 1=low, 2=med,
     * 3=high mapped to the OEM's 1/2/3/4. SAFETY — lowering the level delays warnings.
     */
    public boolean setFcwLevel(int level) {
        int mcu;
        switch (level) {
            case 1:  mcu = 2; break; // low
            case 2:  mcu = 3; break; // medium
            case 3:  mcu = 4; break; // high
            case 0:
            default: mcu = 1; break; // off
        }
        return setAdasFeature(BydFeatureIds.ADAS_FCW_LEVEL_SET, mcu);
    }

    /**
     * Set Electronic Stability Program (ESP/ESC) on/off. SAFETY-CRITICAL, so this does
     * NOT trust a hard-coded polarity: the OEM SDK's {@code setESPState(int)} uses an
     * INVERTED convention (0=ON / 1=OFF) on {@code adasDevice}, but that is unverified
     * on every trim, and getting it backwards would DISABLE stability control when the
     * user asked to enable it. So we write the desired state, then READ IT BACK via
     * {@link #getEspState()} and, if the car reports the opposite of what was asked,
     * retry with the flipped value. The method returns true only when a readback
     * confirms the requested state actually took (or, if no readback is available on
     * this trim, when the primary write's SDK code was success — best effort).
     *
     * <p>Uses the dedicated {@code setESPState} reflection method on {@code adasDevice}
     * (the same BYD SDK surface family as our working {@code setLKSMode}), NOT the old
     * mis-wired {@code ADAS_ESP_STATE_SET} feature-id write on {@code settingDevice}
     * (wrong device + guessed id + wrong polarity — it was effectively inert/inverted).
     */
    public boolean setEspState(boolean enabled) {
        if (ensureAdasDevice() == null) {
            logger.warn("setEspState: adasDevice unavailable");
            return false;
        }
        Method m;
        try {
            m = adasDevice.getClass().getMethod("setESPState", int.class);
        } catch (NoSuchMethodException nsme) {
            logger.warn("setESPState: method not present on "
                    + adasDevice.getClass().getSimpleName() + " — ESP control unsupported on this OEM build");
            return false;
        } catch (Exception e) {
            logger.warn("setESPState lookup failed: " + e.getMessage());
            return false;
        }
        // Primary polarity per the OEM SDK: ESP ON = 0, OFF = 1 (INVERTED). Try it,
        // then verify by readback; flip on mismatch so a wrong-polarity trim self-heals.
        int primary = enabled ? 0 : 1;
        int flipped = enabled ? 1 : 0;
        boolean wrote = invokeEspWrite(m, primary);
        Boolean now = readEspOn();
        if (now != null) {
            if (now == enabled) return true;                  // confirmed correct
            logger.warn("setEspState: readback shows " + now + " after writing " + primary
                    + " for enabled=" + enabled + " — retrying flipped value " + flipped);
            invokeEspWrite(m, flipped);
            Boolean after = readEspOn();
            // Confirmed after flip, or (no second readback) assume the flip took.
            return after == null ? true : after == enabled;
        }
        // No readback on this trim — can't verify; report the primary write's result.
        return wrote;
    }

    /** Invoke setESPState(value) on adasDevice; true on no-throw. The caller
     *  ({@link #setEspState}) prefers a getESPState readback to confirm; this raw result is
     *  only used on trims with no readback, so it uses the same accept-on-no-throw contract
     *  as the OEM vehicle-control app's setESPEnabled (which never inspects the SDK return) —
     *  rather than isSdkWriteSuccess, which can read a benign non-zero/negative code as a
     *  failure and make the no-readback fallback wrongly report ESP as unchanged. */
    private boolean invokeEspWrite(Method m, int value) {
        try {
            if (VehicleActuatorBridge.isDiLink5RequestExpired()) return false;
            m.invoke(adasDevice, value);
            return true;
        } catch (Exception e) {
            logger.warn("setESPState(" + value + ") failed: " + e.getMessage());
            return false;
        }
    }

    /** ESP state as a resolved boolean (true=on/false=off), or null if unreadable. */
    private Boolean readEspOn() {
        int raw = getEspState();
        if (raw == 0) return Boolean.TRUE;   // SDK inverted: 0 = ON
        if (raw == 1) return Boolean.FALSE;  // 1 = OFF
        return null;                          // -1 / unknown encoding → can't verify
    }

    /**
     * Read the raw ESP/ESC state via the {@code getESPState()} reflection method on
     * {@code adasDevice} (matching the {@code setESPState} write path). Returns the raw
     * SDK int (INVERTED convention: 0=on / 1=off), or -1 when unreadable. NOTE: raw
     * semantics differ from the old setting-HAL reader — callers use {@link #readEspOn()}
     * for the resolved boolean. Kept public for on-device verification via
     * {@code GET /api/vehicle/adas}.
     */
    public int getEspState() {
        if (ensureAdasDevice() == null) return -1;
        try {
            Method m = adasDevice.getClass().getMethod("getESPState");
            Object r = m.invoke(adasDevice);
            return (r instanceof Number) ? ((Number) r).intValue() : -1;
        } catch (Exception e) {
            logger.debug("getEspState failed: " + e.getMessage());
            return -1;
        }
    }

    /**
     * iTAC (Intelligent Torque Adaption Control) on/off via the setting HAL
     * ({@code SETTING_ITAC_STATE_SET}). Unlike ESP this is a performance/traction
     * feature, not a stability-safety interlock. Returns false if the write path
     * threw. The feature ids are decoded from the DiLink APK (see BydFeatureIds);
     * verify with {@link #getItacState()} on-car before trusting the toggle.
     *
     * <p>Value convention per the OEM firmware's
     * {@code setItacEnabled}: the HAL wants {@code on=1 / off=2} (the same 1=on/2=off
     * convention as CPD), NOT {@code off=0}. Sending 0 was ignored by the HAL, which
     * is why the toggle appeared to do nothing.
     */
    public boolean setItacState(boolean enabled) {
        try {
            return BydDeviceHelper.sendSetCommand(settingDevice, BydFeatureIds.SETTING_ITAC_STATE_SET, enabled ? 1 : 2);
        } catch (Exception e) {
            logger.debug("setItacState failed: " + e.getMessage());
            return false;
        }
    }

    /**
     * Read the raw iTAC state via the setting HAL ({@code SETTING_ITAC_STATE}).
     * Returns the raw SDK int (typically 1=on / 0=off), or -1 when the read fails /
     * device is unavailable. Exposed for on-device verification of the iTAC feature
     * ids before the toggle is trusted (mirrors {@link #getEspState()}).
     */
    public int getItacState() {
        try {
            return BydDeviceHelper.callGetSingle(settingDevice, BydFeatureIds.SETTING_ITAC_STATE);
        } catch (Exception e) {
            logger.debug("getItacState failed: " + e.getMessage());
            return -1;
        }
    }

    // NOTE: setIslaSwitch / setIslcSwitch removed — they were dead (no callers) and
    // carried the wrong-device/wrong-value bug (settingDevice + 1:0). The LIVE speed-
    // limit paths are setSpeedLimitWarning (ISLA, adasDevice, 2:1) and
    // setSpeedLimitControl (ISLC, adasDevice, 2:1), which are correct per the OEM SDK.

    // --- Media ---

    /**
     * Send media info (artist + title) to the instrument cluster display.
     * Encodes the string as UTF-16LE bytes for the BYD instrument cluster.
     */
    public boolean sendMediaInfo(String artistAndTitle) {
        try {
            if (artistAndTitle == null) return false;
            String formatted = "  " + artistAndTitle + "  ";
            byte[] bytes = formatted.getBytes("UTF-16LE");
            byte[] finalBytes;
            if (bytes.length > 255) {
                // Truncate to 253 bytes + 2-byte null terminator
                finalBytes = new byte[255];
                System.arraycopy(bytes, 0, finalBytes, 0, 253);
                finalBytes[253] = 0;
                finalBytes[254] = 0;
            } else {
                finalBytes = bytes;
            }
            int result = BydDeviceHelper.callSetBuffer(instrumentDevice, 1140527112, finalBytes);
            return result >= 0;
        } catch (Exception e) {
            logger.debug("sendMediaInfo failed: " + e.getMessage());
            return false;
        }
    }

    public boolean setMusicSource(int source) {
        try {
            if (source < 0 || source > 14) return false;
            return BydDeviceHelper.sendSetCommand(instrumentDevice, BydFeatureIds.INSTRUMENT_MUSIC_SOURCE_SET, source);
        } catch (Exception e) {
            logger.debug("setMusicSource failed: " + e.getMessage());
            return false;
        }
    }

    public boolean setMusicState(int state) {
        try {
            if (state < 1 || state > 2) return false;
            return BydDeviceHelper.sendSetCommand(instrumentDevice, BydFeatureIds.INSTRUMENT_MUSIC_STATE_SET, state);
        } catch (Exception e) {
            logger.debug("setMusicState failed: " + e.getMessage());
            return false;
        }
    }

    public boolean setMusicPlaybackProgress(int currentSeconds, int totalSeconds) {
        try {
            if (currentSeconds < 0 || totalSeconds < 0) return false;
            // Pack current and total into the feature ID call
            // Progress is sent as a single int: current seconds (the cluster calculates percentage)
            return BydDeviceHelper.sendSetCommand(instrumentDevice, BydFeatureIds.INSTRUMENT_MUSIC_PLAYBACK_PROGRESS_SET, currentSeconds);
        } catch (Exception e) {
            logger.debug("setMusicPlaybackProgress failed: " + e.getMessage());
            return false;
        }
    }

    // --- Display ---

    /**
     * Invoke a dedicated {@code BYDAutoSettingDevice.<methodName>(int)} brightness
     * method (0..100) by reflection. Per the OEM firmware:
     * screen brightness is driven through dedicated methods
     * ({@code setInfotainmentBrightness} / {@code setDriverDisplayBrightness} /
     * {@code setHudBrightness}), NOT the generic {@code set(SET_BRIGHTNESS_GEAR_SET,
     * EventValue)} feature-id path — that feature id is dead code in the SDK and
     * writing to it does nothing. Probed by name so an SDK rename surfaces at WARN.
     *
     * <p>SUCCESS SEMANTICS: the OEM firmware's own brightness setters INVOKE and then
     * return their own {@code true} on no-exception — they DO NOT inspect the SDK
     * method's return value. We match that: {@code isSdkWriteSuccess} was
     * mis-rejecting physically-successful writes for these void/int-returning setters
     * (a non-zero-but-benign return read as failure), which is why the control
     * reported failure even when it worked. So here: if the invoke does not throw, the
     * write was accepted → return {@code true}. Only a missing method or a thrown
     * invoke is a real failure.
     */
    boolean setBrightnessViaMethod(String methodName, int level) {
        return setBrightnessViaMethodOn(settingDevice, methodName, level);
    }

    /** Invoke a {@code setXBrightness(int)} on a SPECIFIC setting-device handle. Factored
     *  out of setBrightnessViaMethod so the cluster path can also target the system-context
     *  handle. A null device is a quiet no-op (returns false) — used when the system-context
     *  fallback device couldn't be obtained. */
    boolean setBrightnessViaMethodOn(Object dev, String methodName, int level) {
        if (dev == null) return false;
        if (level < 0 || level > 100) return false;
        Method m;
        try {
            m = dev.getClass().getMethod(methodName, int.class);
        } catch (NoSuchMethodException nsme) {
            logger.warn(methodName + ": method not present on "
                + dev.getClass().getSimpleName()
                + " — brightness control unsupported on this OEM build");
            return false;
        } catch (Exception e) {
            logger.warn(methodName + " lookup failed: " + e.getMessage());
            return false;
        }
        if (drivingSafetyBlocked(DrivingSafetyGuard.GUARD_DISPLAY_BRIGHTNESS)) return false;
        try {
            if (VehicleActuatorBridge.isDiLink5RequestExpired()) return false;
            m.invoke(dev, level);
            // Accept on no-exception (mirrors the OEM firmware's own setter contract);
            // do NOT gate on the return value — these setters return a non-success-coded
            // int/void that isSdkWriteSuccess wrongly treated as failure.
            logger.info(methodName + "(" + level + ") invoked");
            return true;
        } catch (Exception e) {
            logger.warn(methodName + "(" + level + ") failed: " + e.getMessage());
            return false;
        }
    }

    /**
     * Infotainment (centre) screen brightness. The centre screen is the MAIN Android
     * display, so besides the BYD SDK setter we ALSO drive the Android
     * {@code Settings.System.SCREEN_BRIGHTNESS} via the shell (the daemon runs as UID
     * 2000 / shell, which holds WRITE_SETTINGS). This is the lever that actually moves
     * the panel when the SDK setter is a no-op on a trim, and it also disables
     * auto-brightness first (otherwise the ambient-light sensor immediately overrides
     * a manual set — the observed "brightness does nothing" symptom). The 0..100
     * percentage maps onto the Android 0..255 range. Best-effort: succeeds if EITHER
     * path is accepted.
     */
    public boolean setInfotainmentBrightness(int level) {
        if (level < 0 || level > 100) return false;
        if (drivingSafetyBlocked(DrivingSafetyGuard.GUARD_DISPLAY_BRIGHTNESS)) return false;
        boolean sdkOk = setBrightnessViaMethod("setInfotainmentBrightness", level);
        if (drivingSafetyBlocked(DrivingSafetyGuard.GUARD_DISPLAY_BRIGHTNESS)) return sdkOk;
        boolean shellOk = setAndroidScreenBrightness(level);
        return sdkOk || shellOk;
    }
}
