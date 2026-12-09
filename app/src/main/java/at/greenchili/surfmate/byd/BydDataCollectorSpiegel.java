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
 * Teil von {@link BydDataCollector}: Systemkontext-Einstellungsgerät, Bildschirm, Spiegel, Kindersicherung, Ladepad, Betriebsmodus.
 *
 * <p>Q-5 (0.1.43.41): Die frühere Riesendatei ist nur aufgeteilt, nicht umgebaut. Die Kette
 * {@code BydDataCollectorBasis} → Teilklassen → {@code BydDataCollector} ist ein einziges Objekt;
 * Zustand liegt in der Basis, statische Felder und Typen im Kern. Keine Logik hier ändern,
 * ohne die Codekarte (Abschnitt byd/) zu lesen.
 */
public abstract class BydDataCollectorSpiegel extends BydDataCollectorKomfort {

    BydDataCollectorSpiegel() {}


    private Object getSystemContextSettingDevice() {
        if (systemCtxSettingResolved) return systemCtxSettingDevice;
        synchronized (this) {
            if (systemCtxSettingResolved) return systemCtxSettingDevice;
            Object dev = null;
            try {
                // Same proven "real system context" acquisition used by the multimedia
                // device fallback, guarded by a timeout thread since getSystemContext can
                // deadlock on some framework states.
                final Object[] result = new Object[1];
                Thread t = new Thread(() -> {
                    try {
                        Class<?> atClass = Class.forName("android.app.ActivityThread");
                        Object at = atClass.getMethod("currentActivityThread").invoke(null);
                        if (at != null) {
                            android.content.Context sysCtx = (android.content.Context)
                                    atClass.getMethod("getSystemContext").invoke(at);
                            if (sysCtx != null) {
                                result[0] = BydDeviceHelper.getDevice(
                                        "android.hardware.bydauto.setting.BYDAutoSettingDevice", sysCtx);
                            }
                        }
                    } catch (Throwable inner) {
                        logger.debug("systemCtx setting device inner: " + inner.getMessage());
                    }
                }, "SettingDevice-SysCtx");
                t.setDaemon(true);
                t.start();
                t.join(3000);
                if (t.isAlive()) { logger.warn("systemCtx setting device timed out"); t.interrupt(); }
                else dev = result[0];
            } catch (Throwable e) {
                logger.debug("getSystemContextSettingDevice failed: " + e.getMessage());
            }
            systemCtxSettingDevice = dev;
            systemCtxSettingResolved = true;
            if (dev != null) logger.info("System-context BYDAutoSettingDevice resolved (cluster-brightness fallback)");
            return dev;
        }
    }

    /**
     * Driver-cluster brightness. Three complementary write paths, best-effort (succeeds if
     * any lands):
     *  1) {@code setDriverDisplayBrightness(0..100)} on the setting HAL (primary handle) —
     *     used by legacy firmware.
     *  2) the same setter on a real system-context handle — the synthetic daemon context can
     *     silently no-op this particular write (see {@link #getSystemContextSettingDevice}).
     *  3) {@code BYDAutoInstrumentDevice.setBacklightBrightness(1..12)} — the driver INSTRUMENT
     *     cluster is served by the instrument device on some trims (DiLink5 / where the
     *     setting-HAL write no-ops). This path uses the SDK's 1-12 gear scale. We map the
     *     incoming 0-100 percent onto 1..12 so a single action reaches whichever HAL this
     *     trim honours.
     */
    public boolean setDriverDisplayBrightness(int level) {
        if (drivingSafetyBlocked(DrivingSafetyGuard.GUARD_DISPLAY_BRIGHTNESS)) return false;
        boolean primary = setBrightnessViaMethod("setDriverDisplayBrightness", level);
        Object systemDevice = getSystemContextSettingDevice();
        if (drivingSafetyBlocked(DrivingSafetyGuard.GUARD_DISPLAY_BRIGHTNESS)) return primary;
        boolean sysCtx = setBrightnessViaMethodOn(
                systemDevice, "setDriverDisplayBrightness", level);
        if (drivingSafetyBlocked(DrivingSafetyGuard.GUARD_DISPLAY_BRIGHTNESS)) {
            return primary || sysCtx;
        }
        boolean instrument = setInstrumentBacklightBrightness(level);
        return primary || sysCtx || instrument;
    }

    /**
     * Fallback driver-cluster path: {@code BYDAutoInstrumentDevice.setBacklightBrightness(int)}
     * on a 1..12 gear scale. Maps the incoming 0..100 percent to 1..12. A missing method /
     * device is a quiet no-op (returns false). Accept-on-no-throw, matching the other
     * reflection setters.
     */
    private boolean setInstrumentBacklightBrightness(int level) {
        if (instrumentDevice == null) return false;
        if (level < 0 || level > 100) return false;
        int gear = Math.max(1, Math.min(12, Math.round(1 + (level / 100f) * 11f)));
        try {
            Method m = instrumentDevice.getClass().getMethod("setBacklightBrightness", int.class);
            if (drivingSafetyBlocked(DrivingSafetyGuard.GUARD_DISPLAY_BRIGHTNESS)) return false;
            if (VehicleActuatorBridge.isDiLink5RequestExpired()) return false;
            m.invoke(instrumentDevice, gear);
            logger.info("setBacklightBrightness(" + gear + ") invoked (from " + level + "%)");
            return true;
        } catch (NoSuchMethodException nsme) {
            logger.debug("setBacklightBrightness absent on instrument device — skipping cluster fallback");
            return false;
        } catch (Exception e) {
            logger.debug("setBacklightBrightness(" + gear + ") failed: " + e.getMessage());
            return false;
        }
    }

    private boolean setHudBrightnessOn(Object device, int level) {
        if (device == null || level < 0 || level > 100) return false;
        if (drivingSafetyBlocked(DrivingSafetyGuard.GUARD_DISPLAY_BRIGHTNESS)) return false;
        boolean invoked = at.greenchili.surfmate.camera.dilink5.DiLink5Platform.isSelected()
                ? BydDeviceHelper.invokeFirstAvailableIntMethod(
                        device, level, "setHudBrightness", "setHUDBrightness")
                : setBrightnessViaMethodOn(device, "setHUDBrightness", level);
        if (invoked) {
            logger.info("HUD brightness setter invoked at " + level);
        } else {
            logger.warn("HUD brightness setter unavailable or failed");
        }
        return invoked;
    }

    public boolean setHudBrightness(int level) {
        if (drivingSafetyBlocked(DrivingSafetyGuard.GUARD_DISPLAY_BRIGHTNESS)) return false;
        // HUD brightness (0..100) uses setHudBrightness(int) on newer firmware and retains
        // setHUDBrightness(int) as the legacy spelling.
        // This is separate from HUD power on/off (see setHudPower, which writes the dedicated
        // SET_HUD_SWITCH_SET feature-id). From the daemon (UID 2000, synthetic context) the
        // named setter accepts the reflection call without throwing but silently no-ops — the
        // same signature-gate that afflicts every setting-family DISPLAY write here. So the
        // ACTUAL actuating path is the app-process dispatch below: it re-issues the identical
        // brightness call from the real app process where the setting HAL honours it. The
        // daemon call is kept only as a harmless best-effort for any firmware where the write is
        // live from UID 2000 (accept-on-no-throw).
        boolean named = setHudBrightnessOn(settingDevice, level);
        // Also write through the SYSTEM-CONTEXT setting handle, exactly as
        // setDriverDisplayBrightness still does. This attempt was dropped when the app-process
        // dispatch was added, but it is a DIFFERENT device handle, not a duplicate of the line
        // above — it is the path that actuates on trims where the synthetic-context handle
        // no-ops, and losing it meant HUD brightness stopped working entirely whenever the app
        // process wasn't up to serve the dispatch.
        Object systemDevice = getSystemContextSettingDevice();
        if (drivingSafetyBlocked(DrivingSafetyGuard.GUARD_DISPLAY_BRIGHTNESS)) return named;
        boolean sysCtx = setHudBrightnessOn(systemDevice, level);
        if (drivingSafetyBlocked(DrivingSafetyGuard.GUARD_DISPLAY_BRIGHTNESS)) {
            return named || sysCtx;
        }

        // The real path: run the compatible HUD setter from the REAL app process — see
        // setMirrorsFolded
        // for the rationale (some setting HALs only actuate from a normal app-process Context,
        // not the daemon's). Async; the app service (VehicleActuatorService) logs its own result.
        try {
            at.greenchili.surfmate.byd.VehicleActuatorBridge.dispatchHud(level);
        } catch (Throwable t) {
            logger.debug("setHudBrightness app-process dispatch failed: " + t.getMessage());
        }
        return named || sysCtx;
    }

    /**
     * HUD POWER on/off — the DEDICATED switch, distinct from {@link #setHudBrightness}. On the
     * newer OEM firmware the HUD on/off state is its own Setting feature-id
     * ({@link BydFeatureIds#SETTING_HUD_SWITCH_SET}), written as a {@code BYDAutoEventValue} via
     * the standard {@code set(int[], EventValue)} path — value 1 = on, 2 = off (NOT 0). Driving
     * brightness to 0 does NOT toggle this switch, which is why a brightness-only "HUD off" left
     * the HUD lit. Like brightness, the write only actuates from a real app process, so the
     * daemon attempt is a best-effort and the app-process dispatch is the load-bearing path.
     */
    public boolean setHudPower(boolean on) {
        if (!on && drivingSafetyBlocked(DrivingSafetyGuard.GUARD_DISPLAY_POWER)) return false;
        int val = on ? 1 : 2; // OEM contract: 1=on, 2=off
        boolean daemonOk = false;
        try {
            daemonOk = BydDeviceHelper.sendSetCommand(settingDevice, BydFeatureIds.SETTING_HUD_SWITCH_SET, val);
            logger.info("setHudPower: SET_HUD_SWITCH_SET(" + val + ") daemon accepted=" + daemonOk);
        } catch (Throwable t) {
            logger.debug("setHudPower daemon write failed: " + t.getMessage());
        }
        if (!on && drivingSafetyBlocked(DrivingSafetyGuard.GUARD_DISPLAY_POWER)) {
            return daemonOk;
        }
        // Load-bearing path: run the identical switch write from the REAL app process.
        try {
            at.greenchili.surfmate.byd.VehicleActuatorBridge.dispatchHudPower(on);
        } catch (Throwable t) {
            logger.debug("setHudPower app-process dispatch failed: " + t.getMessage());
        }
        return daemonOk;
    }

    /**
     * Drive the main Android display brightness via {@code settings put system}. The
     * daemon is UID 2000 (shell), so {@code settings put} writes System settings
     * directly — the same mechanism used elsewhere for Secure settings. Turns
     * auto-brightness OFF first ({@code screen_brightness_mode 0}) so a manual level
     * isn't instantly overridden by the ambient sensor, then sets the 0..255 value
     * scaled from the 0..100 input. Bounded exec so a stuck {@code settings} can never
     * park the caller. Returns true when the write command completes without error.
     */
    boolean setAndroidScreenBrightness(int percent) {
        int v255 = Math.max(0, Math.min(255, Math.round(percent / 100f * 255f)));
        String script = "settings put system screen_brightness_mode 0; "
                + "settings put system screen_brightness " + v255;
        try {
            if (drivingSafetyBlocked(DrivingSafetyGuard.GUARD_DISPLAY_BRIGHTNESS)) return false;
            Process p = new ProcessBuilder("sh", "-c", script)
                    .redirectErrorStream(true).start();
            // Drain + bound so the child can't wedge on a full pipe or outlive the call.
            final java.io.InputStream is = p.getInputStream();
            Thread drain = new Thread(() -> {
                byte[] buf = new byte[512];
                try { while (is.read(buf) != -1) { /* discard */ } } catch (Throwable ignored) {}
            }, "screen-brightness-drain");
            drain.setDaemon(true);
            drain.start();
            boolean done = p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS);
            if (!done) { p.destroyForcibly(); logger.warn("setAndroidScreenBrightness: settings put timed out"); return false; }
            try { is.close(); } catch (Throwable ignored) {}
            boolean ok = p.exitValue() == 0;
            logger.info("setAndroidScreenBrightness: " + percent + "% (=" + v255 + "/255) shell ok=" + ok);
            return ok;
        } catch (Throwable t) {
            logger.warn("setAndroidScreenBrightness failed: " + t.getMessage());
            return false;
        }
    }

    public boolean setScreenPower(boolean on) {
        if (drivingSafetyBlocked(DrivingSafetyGuard.GUARD_DISPLAY_POWER)) return false;
        logger.info("setScreenPower: " + (on ? "ON" : "OFF"));
        // An explicit screen-ON while parked must not be undone within 10s by the
        // ACC-sentry keep-alive in the OTHER process (which darkens the panel on
        // dilink4). Publish a short grace it honours. Also escalate the wake
        // through StealthPanel: the tiers below have no *WithLock variant, so on
        // firmware where the panel was darkened via TurnBacklightOffWithLock they
        // may not light it at all. Both are no-ops on legacy units.
        if (on) {
            try {
                at.greenchili.surfmate.power.StealthPanel.requestUserOverride();
                if (drivingSafetyBlocked(DrivingSafetyGuard.GUARD_DISPLAY_POWER)) return false;
                at.greenchili.surfmate.power.StealthPanel.turnOn(context);
            } catch (Throwable t) {
                logger.debug("setScreenPower: verified wake failed: " + t.getMessage());
            }
        } else {
            // Explicit screen-OFF: the tiers below change the panel outside
            // StealthPanel, which is unobservable on firmware with no
            // getPowerScreenStatus(). Declare it so its latch doesn't later skip
            // a genuinely-needed write.
            try {
                at.greenchili.surfmate.power.StealthPanel.notePanelStateChangedExternally();
            } catch (Throwable ignored) {}
        }
        if (drivingSafetyBlocked(DrivingSafetyGuard.GUARD_DISPLAY_POWER)) return false;
        // Tier 1 + 2: PowerManager backlight reflection (the primary path).
        Context ctx = context;
        if (ctx != null) {
            try {
                android.os.PowerManager pm =
                        (android.os.PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
                if (pm != null) {
                    Class<?> pmClass = pm.getClass();
                    long now = android.os.SystemClock.uptimeMillis();
                    // Tier 1 — lowercase turnBacklightOn/Off(long).
                    if (!screenBacklightLowerProbed) {
                        try { screenBacklightLowerOn = pmClass.getMethod("turnBacklightOn", long.class); } catch (Throwable ignored) {}
                        try { screenBacklightLowerOff = pmClass.getMethod("turnBacklightOff", long.class); } catch (Throwable ignored) {}
                        screenBacklightLowerProbed = true;
                    }
                    Method lower = on ? screenBacklightLowerOn : screenBacklightLowerOff;
                    if (lower != null) {
                        try {
                            if (drivingSafetyBlocked(
                                    DrivingSafetyGuard.GUARD_DISPLAY_POWER)) return false;
                            if (VehicleActuatorBridge.isDiLink5RequestExpired()) return false;
                            lower.invoke(pm, now);
                            logger.info("setScreenPower: PowerManager." + (on ? "turnBacklightOn" : "turnBacklightOff") + " OK");
                            return true;
                        } catch (Throwable t) {
                            logger.debug("PowerManager backlight (lower) invoke failed: " + t.getMessage());
                        }
                    }
                    // Tier 2 — PascalCase TurnBacklightOn/Off(long).
                    if (drivingSafetyBlocked(DrivingSafetyGuard.GUARD_DISPLAY_POWER)) {
                        return false;
                    }
                    if (!screenBacklightPascalProbed) {
                        try { screenBacklightPascalOn = pmClass.getMethod("TurnBacklightOn", long.class); } catch (Throwable ignored) {}
                        try { screenBacklightPascalOff = pmClass.getMethod("TurnBacklightOff", long.class); } catch (Throwable ignored) {}
                        screenBacklightPascalProbed = true;
                    }
                    Method pascal = on ? screenBacklightPascalOn : screenBacklightPascalOff;
                    if (pascal != null) {
                        try {
                            if (drivingSafetyBlocked(
                                    DrivingSafetyGuard.GUARD_DISPLAY_POWER)) return false;
                            if (VehicleActuatorBridge.isDiLink5RequestExpired()) return false;
                            pascal.invoke(pm, now);
                            logger.info("setScreenPower: PowerManager." + (on ? "TurnBacklightOn" : "TurnBacklightOff") + " OK");
                            return true;
                        } catch (Throwable t) {
                            logger.debug("PowerManager backlight (pascal) invoke failed: " + t.getMessage());
                        }
                    }
                }
            } catch (Throwable t) {
                logger.debug("setScreenPower PowerManager path failed: " + t.getMessage());
            }
        }
        // Tier 3 — BYDAutoSettingDevice.turnBacklightOn/turnBacklightOff() (no-arg).
        if (drivingSafetyBlocked(DrivingSafetyGuard.GUARD_DISPLAY_POWER)) return false;
        if (settingDevice != null) {
            try {
                Method m = settingDevice.getClass().getMethod(on ? "turnBacklightOn" : "turnBacklightOff");
                if (drivingSafetyBlocked(DrivingSafetyGuard.GUARD_DISPLAY_POWER)) return false;
                if (VehicleActuatorBridge.isDiLink5RequestExpired()) return false;
                m.invoke(settingDevice);
                logger.info("setScreenPower: BYDAutoSettingDevice." + (on ? "turnBacklightOn" : "turnBacklightOff") + " OK");
                return true;
            } catch (NoSuchMethodException nsme) {
                logger.debug("setScreenPower: BYDAutoSettingDevice backlight method absent");
            } catch (Throwable t) {
                logger.debug("setScreenPower BYD path failed: " + t.getMessage());
            }
        }
        // Tier 4 — shell fallback: set brightness then WAKEUP/SLEEP keyevent.
        if (drivingSafetyBlocked(DrivingSafetyGuard.GUARD_DISPLAY_POWER)) return false;
        return setScreenPowerViaShell(on);
    }

    /**
     * Shell fallback for screen power (daemon is UID 2000 / shell). Mirrors the
     * ACC-sentry daemon's fallback: nudge brightness (128 on / 0 off) then inject
     * KEYCODE_WAKEUP (224) / KEYCODE_SLEEP (223). Bounded exec so a stuck child
     * never parks the caller. Returns true when the command completes cleanly.
     */
    private boolean setScreenPowerViaShell(boolean on) {
        int brightness = on ? 128 : 0;
        int keyevent = on ? 224 : 223; // 224=WAKEUP, 223=SLEEP
        String script = "settings put system screen_brightness " + brightness + "; "
                + "input keyevent " + keyevent;
        try {
            if (drivingSafetyBlocked(DrivingSafetyGuard.GUARD_DISPLAY_POWER)) return false;
            Process p = new ProcessBuilder("sh", "-c", script)
                    .redirectErrorStream(true).start();
            final java.io.InputStream is = p.getInputStream();
            Thread drain = new Thread(() -> {
                byte[] buf = new byte[512];
                try { while (is.read(buf) != -1) { /* discard */ } } catch (Throwable ignored) {}
            }, "screen-power-drain");
            drain.setDaemon(true);
            drain.start();
            boolean done = p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS);
            if (!done) { p.destroyForcibly(); logger.warn("setScreenPowerViaShell: timed out"); return false; }
            try { is.close(); } catch (Throwable ignored) {}
            boolean ok = p.exitValue() == 0;
            logger.info("setScreenPowerViaShell: " + (on ? "ON" : "OFF") + " (kev " + keyevent + ") shell ok=" + ok);
            return ok;
        } catch (Throwable t) {
            logger.warn("setScreenPowerViaShell failed: " + t.getMessage());
            return false;
        }
    }

    // --- Miscellaneous ---

    /**
     * Fold/unfold the exterior mirrors from the UID-2000 daemon.
     *
     * <p>The connected vehicle's DiCar write profile maps the manual fold command to
     * {@code BYDAutoSettingDevice} (device type 1023), feature {@code 0x4C10A028}, with
     * 1=fold / 2=unfold. The older bodywork API uses 1/0 and remains below only as a
     * compatibility fallback for firmware that actually exposes {@code setMirrorFoldState(int)}.
     */
    public boolean setMirrorsFolded(boolean folded) {
        if (folded && drivingSafetyBlocked(DrivingSafetyGuard.GUARD_MIRROR_FOLD)) {
            return false;
        }
        int settingValue = BydConstants.mirrorFoldCommand(folded);
        if (isDiLink5Vehicle() && setDiLink5MirrorsFolded(settingValue, folded)) return true;
        if (setMirrorsFoldedOnSettingDevice(settingValue, folded)) return true;
        if (folded && drivingSafetyBlocked(DrivingSafetyGuard.GUARD_MIRROR_FOLD)) {
            return false;
        }

        // Legacy bodywork API encoding. Do not reuse the dedicated device's 1/2 values here.
        int val = folded ? 1 : 0;

        // Capability probe — ADVISORY ONLY, deliberately NOT a gate.
        //
        // It would be tempting to bail out when this reads 0 ("no power-folding mirrors"),
        // but a 0 here is not trustworthy enough to block the actuator: the named getter is
        // absent on many trims, and the feature-id read is CROSS-FAMILY (0x4070001A is a
        // Mirror-namespace id being read off the bodywork device, whose deviceType
        // callGetSingle derives from the device itself) — a HAL that doesn't recognise the
        // pair can answer 0 for "no data" rather than "not fitted", indistinguishable from a
        // real negative. Gating on that would newly break fold on cars where it works.
        // So we only LOG it: combined with the per-path outcome logs below, one device run
        // still tells us whether the trim lacks the actuator or the HAL refused the write.
        Integer capable = readMirrorAutoFoldCapability();
        if (capable != null) {
            logger.info("setMirrorsFolded: HAVE_REARVIEW_MIRROR_AUTO_FOLD=" + capable
                    + (capable == 0 ? " (trim may not have power-folding mirrors —"
                                    + " attempting anyway, see per-path results below)" : ""));
        }
        if (folded && drivingSafetyBlocked(DrivingSafetyGuard.GUARD_MIRROR_FOLD)) {
            return false;
        }

        // Path 1 — the OEM's own call: BYDAutoBodyworkDevice.setMirrorFoldState(int).
        // This is exactly what the reference app does, and now its result is CHECKED.
        //
        // Three distinguishable outcomes, and the distinction matters: an explicit 0/true is
        // a real ACCEPT; an explicit failure code is a real REFUSE; a void/null return is NO
        // SIGNAL. The old code collapsed all three into "success", which is precisely how a
        // refusal became a false confirmation. A no-signal result must NOT short-circuit —
        // we fall through to path 2, which does return a code, and only claim success on a
        // no-signal call if nothing else produced a definite answer.
        boolean firedWithoutSignal = false;
        if (bodyworkDevice != null) {
            try {
                Method m = bodyworkDevice.getClass().getMethod("setMirrorFoldState", int.class);
                if (folded && drivingSafetyBlocked(
                        DrivingSafetyGuard.GUARD_MIRROR_FOLD)) return false;
                if (VehicleActuatorBridge.isDiLink5RequestExpired()) return false;
                Object r = m.invoke(bodyworkDevice, val);
                if (r instanceof Integer) {
                    boolean ok = ((Integer) r) == 0;   // BODYWORK_COMMAND_SUCCESS
                    logger.info("setMirrorsFolded: setMirrorFoldState(" + val + ") -> code=" + r
                            + (ok ? " ACCEPTED" : " REFUSED"));
                    if (ok) return true;
                } else if (r instanceof Boolean) {
                    boolean ok = (Boolean) r;
                    logger.info("setMirrorsFolded: setMirrorFoldState(" + val + ") -> " + r
                            + (ok ? " ACCEPTED" : " REFUSED"));
                    if (ok) return true;
                } else {
                    // Declared void on this trim — it returned without throwing, but that is
                    // NOT evidence the mirrors moved.
                    firedWithoutSignal = true;
                    logger.info("setMirrorsFolded: setMirrorFoldState(" + val
                            + ") returned no value (void) — no accept/refuse signal");
                }
            } catch (NoSuchMethodException nsme) {
                logger.info("setMirrorsFolded: setMirrorFoldState absent on bodywork device");
            } catch (Exception e) {
                logger.debug("setMirrorsFolded setMirrorFoldState failed: " + e.getMessage());
            }
        }

        // Path 2 — legacy compatibility: call the protected bodywork base-class setter directly
        // with BODYWORK_REARVIEW_MIRROR_SET (0x4EF32010). Newer-device SDK wrappers use this
        // three-int base setter. Unlike the public event-value API below, this path is not rejected
        // merely because the bodywork device's advertised feature list omits the command.
        //
        // SKIPPED when path 1 already fired without a signal. Two reasons, both concrete:
        //  * If that void call DID move the mirrors, this second write lands mid-travel and
        //    the HAL answers BODYWORK_COMMAND_BUSY — which we would log as "REFUSED" on a car
        //    where fold actually worked. This method's whole purpose is to make one device run
        //    conclusive, so a self-inflicted misleading log is the worst possible outcome.
        //  * It also avoids commanding the same actuator twice per press for no benefit (the
        //    value is identical, so it is not a fold/unfold conflict, just pointless).
        // A trim that reports a real code from path 1 (ACCEPT or REFUSE) still reaches here on
        // refusal, which is exactly where a genuine second candidate is worth trying.
        if (bodyworkDevice != null && !firedWithoutSignal) {
            if (folded && drivingSafetyBlocked(DrivingSafetyGuard.GUARD_MIRROR_FOLD)) {
                return false;
            }
            try {
                int code = BydDeviceHelper.callSetSingle(
                        bodyworkDevice, BydFeatureIds.MIRROR_REARVIEW_SET, val);
                boolean ok = isBodyworkCommandSuccess(code);
                logger.info("setMirrorsFolded: direct bodywork set("
                        + "BODYWORK_REARVIEW_MIRROR_SET, " + val + ") -> code=" + code
                        + (ok ? " ACCEPTED" : " REFUSED"));
                if (ok) return true;
            } catch (Exception e) {
                logger.debug("setMirrorsFolded direct bodywork write failed: " + e.getMessage());
            }
        }

        // Path 3 — retain the standard public event-value API for firmware that advertises the
        // mirror command through its feature list but does not expose the protected base setter.
        if (bodyworkDevice != null && !firedWithoutSignal) {
            if (folded && drivingSafetyBlocked(DrivingSafetyGuard.GUARD_MIRROR_FOLD)) {
                return false;
            }
            try {
                int code = BydDeviceHelper.sendSetCommandRaw(
                        bodyworkDevice, BydFeatureIds.MIRROR_REARVIEW_SET, val);
                boolean ok = isBodyworkCommandSuccess(code);
                logger.info("setMirrorsFolded: public bodywork event("
                        + "BODYWORK_REARVIEW_MIRROR_SET, " + val + ") -> code=" + code
                        + (ok ? " ACCEPTED" : " REFUSED"));
                if (ok) return true;
            } catch (Exception e) {
                logger.debug("setMirrorsFolded public bodywork event failed: " + e.getMessage());
            }
        }

        // Do not substitute the named setting methods here. setRearViewMirrorFlip controls
        // reverse dip, while setAutoExternalRearMirrorFollowUpSwitch controls the persistent
        // automatic-fold preference. The manual actuator is the raw Setting feature attempted
        // before these legacy bodywork paths.

        // No daemon path returned a definite accept. Last resort, ALWAYS attempted from here:
        // run the same write from the REAL app process (UID 10xxx, real Context) via the
        // app-process actuator, in case this HAL only honours it from a normal app process.
        // Fire-and-forget — the service logs its own outcome under the VehicleActuator tag.
        // Exactly one dispatch per call (this is the only dispatch site; every accepting path
        // above returned before reaching it).
        if (folded && drivingSafetyBlocked(DrivingSafetyGuard.GUARD_MIRROR_FOLD)) {
            return false;
        }
        try {
            at.greenchili.surfmate.byd.VehicleActuatorBridge.dispatchMirror(folded);
        } catch (Throwable t) {
            logger.debug("setMirrorsFolded app-process dispatch failed: " + t.getMessage());
        }

        if (firedWithoutSignal) {
            // The OEM's own named call went through and returned nothing to contradict it.
            // There is no better evidence available for a void API, so report it as sent —
            // this is the single case where the old accept-on-no-throw behaviour was
            // defensible. The per-path logs above identify this case exactly.
            logger.info("setMirrorsFolded: reporting success on the void setMirrorFoldState "
                    + "call (no accept/refuse signal available); app-process attempt also sent");
            return true;
        }

        // Every path that CAN report a result reported refusal (or was unavailable). Say so:
        // a false confirmation here is what made this look like a working feature.
        logger.warn("setMirrorsFolded: no daemon path accepted the write (fold=" + folded
                + "); app-process attempt dispatched — see VehicleActuator log");
        return false;
    }

    private boolean setDiLink5MirrorsFolded(int value, boolean folded) {
        Context bydContext = BydDeviceHelper.withBydPermissionBypass(context);
        Object mirrorDevice = rearViewMirrorDevice;
        if (mirrorDevice == null && bydContext != null) {
            mirrorDevice = BydDeviceHelper.getDevice(
                    BydConstants.REAR_VIEW_MIRROR_DEVICE_CLASS, bydContext);
            if (mirrorDevice != null) rearViewMirrorDevice = mirrorDevice;
        }

        if (folded && drivingSafetyBlocked(DrivingSafetyGuard.GUARD_MIRROR_FOLD)) {
            return false;
        }
        Object result = BydDeviceHelper.callMethod(
                mirrorDevice, "setAutoExternalRearMirrorFoldState", value);
        if (result instanceof Number && ((Number) result).intValue() == 0) {
            logManualMirrorReadback(value);
            return true;
        }

        Object bodywork = bodyworkDevice;
        if (bodywork == null && bydContext != null) {
            bodywork = BydDeviceHelper.getDevice(
                    "android.hardware.bydauto.bodywork.BYDAutoBodyworkDevice", bydContext);
            if (bodywork != null) bodyworkDevice = bodywork;
        }
        if (folded && drivingSafetyBlocked(DrivingSafetyGuard.GUARD_MIRROR_FOLD)) {
            return false;
        }
        result = BydDeviceHelper.callMethod(
                bodywork, "setAutoExternalRearMirrorFoldState", value);
        if (result instanceof Number && ((Number) result).intValue() == 0) {
            logManualMirrorReadback(value);
            return true;
        }
        return false;
    }

    static boolean drivingSafetyBlocked(String guardKey) {
        try {
            return DrivingSafetyGuard.isActionBlocked(guardKey);
        } catch (Throwable unavailable) {
            return true;
        }
    }

    /** Use the connected model's write-profile Setting command before legacy bodywork APIs. */
    private boolean setMirrorsFoldedOnSettingDevice(int value, boolean folded) {
        Context bydContext = BydDeviceHelper.withBydPermissionBypass(context);
        Object device = settingDevice;
        if (device == null && bydContext != null) {
            device = BydDeviceHelper.getDevice(
                    BydConstants.MIRROR_FOLD_SETTING_DEVICE_CLASS, bydContext);
            if (device != null) settingDevice = device;
        }

        int code = Integer.MIN_VALUE;
        if (device != null) {
            // Match the OEM DiCar HalSetter first: BYDAutoSettingDevice.set(int[], EventValue).
            if (folded && drivingSafetyBlocked(DrivingSafetyGuard.GUARD_MIRROR_FOLD)) {
                return false;
            }
            code = BydDeviceHelper.sendSetCommandRaw(
                    device, BydFeatureIds.SETTING_OUTSIDE_REARVIEW_MIRROR_FOLD_SET, value);
            boolean accepted = isBodyworkCommandSuccess(code);
            logger.info("setMirrorsFolded: setting event("
                    + "device=1023, SET_OUTSIDE_REARVIEW_MIRROR_FOLD_SET, " + value
                    + ") -> code="
                    + code + (accepted ? " ACCEPTED" : " REFUSED"));
            if (accepted) {
                logManualMirrorReadback(value);
                return true;
            }

            // Some SDK builds reject unadvertised feature ids in the public set(...) wrapper.
            // Its protected base setter is the same manager-level write without that local list
            // validation, so retain it as the second form of the same Setting command.
            if (folded && drivingSafetyBlocked(DrivingSafetyGuard.GUARD_MIRROR_FOLD)) {
                return false;
            }
            code = BydDeviceHelper.callSetSingle(
                    device, BydFeatureIds.SETTING_OUTSIDE_REARVIEW_MIRROR_FOLD_SET, value);
            accepted = isBodyworkCommandSuccess(code);
            logger.info("setMirrorsFolded: direct setting set("
                    + "device=1023, SET_OUTSIDE_REARVIEW_MIRROR_FOLD_SET, " + value
                    + ") -> code="
                    + code + (accepted ? " ACCEPTED" : " REFUSED"));
            if (accepted) {
                logManualMirrorReadback(value);
                return true;
            }
        }

        // callSetSingle is already manager.setInt. Use the manager directly only when no singleton
        // exists or reflection could not reach the inherited protected setter.
        if ((device == null || code == -1 || code == Integer.MIN_VALUE) && bydContext != null) {
            if (folded && drivingSafetyBlocked(DrivingSafetyGuard.GUARD_MIRROR_FOLD)) {
                return false;
            }
            int managerCode = BydDeviceHelper.callManagerSetInt(
                    bydContext,
                    BydConstants.MIRROR_FOLD_SETTING_DEVICE_TYPE,
                    BydFeatureIds.SETTING_OUTSIDE_REARVIEW_MIRROR_FOLD_SET,
                    value);
            boolean accepted = isBodyworkCommandSuccess(managerCode);
            logger.info("setMirrorsFolded: setting manager set("
                    + "device=1023, SET_OUTSIDE_REARVIEW_MIRROR_FOLD_SET, " + value
                    + ") -> code="
                    + managerCode + (accepted ? " ACCEPTED" : " REFUSED"));
            if (accepted) {
                logManualMirrorReadback(value);
                return true;
            }
        }
        return false;
    }

    private void logManualMirrorReadback(int expected) {
        Object stateDevice = rearViewMirrorDevice;
        if (stateDevice == null) {
            Context bydContext = BydDeviceHelper.withBydPermissionBypass(context);
            stateDevice = BydDeviceHelper.getDevice(
                    BydConstants.REAR_VIEW_MIRROR_DEVICE_CLASS, bydContext);
            if (stateDevice != null) rearViewMirrorDevice = stateDevice;
        }
        Object state = BydDeviceHelper.callGetter(
                stateDevice, "getAutoExternalRearMirrorState");
        if (state instanceof Number) {
            logger.info("setMirrorsFolded: mirror state="
                    + ((Number) state).intValue() + " expectedCommand=" + expected);
        } else {
            logger.info("setMirrorsFolded: mirror state unavailable after accepted write");
        }
    }

    /**
     * Enable or disable the OEM's persistent exterior-mirror follow-up setting.
     *
     * <p>This is intentionally distinct from {@link #setMirrorsFolded(boolean)}. The latter is
     * an immediate mirror actuator and is not available once the car is off on this platform.
     * The setting device exposes {@code setAutoExternalRearMirrorFollowUpSwitch(int)} as an
     * on/off preference with a documented result code and readback. Once enabled, the vehicle
     * itself owns folding and unfolding across its power lifecycle.
     *
     * <p>Some firmware accepts settings only from a device handle created with a real system
     * context. Try the collector's normal handle first, then its system-context setting handle,
     * and finally the app-process actuator before reporting failure. Each synchronous handle
     * verifies the matching getter when it is available, so an accepted-but-ignored setting
     * write can progress to the next context. This does not fall back to
     * {@code auto_mirror_for_lock}: that provider key is a separate lock-trigger preference and
     * must not be substituted for power-state mirror behavior.
     */
    public boolean setAutoExternalRearMirrorFollowUp(boolean enabled) {
        final int value = enabled ? 1 : 0; // BYDAutoSettingDevice.SET_ON / SET_OFF
        if (setAutoExternalRearMirrorFollowUpOn(settingDevice, value, "daemon")) return true;

        Object systemDevice = getSystemContextSettingDevice();
        if (systemDevice != null && systemDevice != settingDevice
                && setAutoExternalRearMirrorFollowUpOn(systemDevice, value, "system-context")) {
            return true;
        }

        // Last retry from the real app process. The dispatch is asynchronous, so it cannot
        // honestly turn this synchronous command into SUCCESS; its own verified result is logged
        // by VehicleActuatorService. This is still worth trying because the OEM setting HAL can
        // bind a write to the caller's Context/package.
        try {
            at.greenchili.surfmate.byd.VehicleActuatorBridge
                    .dispatchAutoExternalRearMirrorFollowUp(enabled);
        } catch (Throwable t) {
            logger.debug("setAutoExternalRearMirrorFollowUp app-process dispatch failed: "
                    + t.getMessage());
        }
        logger.warn("setAutoExternalRearMirrorFollowUp(" + enabled
                + "): no daemon setting write was confirmed; app-process retry dispatched");
        return false;
    }

    /** Invoke the OEM mirror follow-up setter on one setting-device handle. */
    private boolean setAutoExternalRearMirrorFollowUpOn(Object device, int value, String source) {
        if (device == null) {
            logger.debug("setAutoExternalRearMirrorFollowUp: " + source
                    + " setting device unavailable");
            return false;
        }
        try {
            Method method = device.getClass().getMethod(
                    "setAutoExternalRearMirrorFollowUpSwitch", int.class);
            if (VehicleActuatorBridge.isDiLink5RequestExpired()) return false;
            Object result = method.invoke(device, value);
            boolean accepted = isSdkWriteSuccess(
                    device, result, "setAutoExternalRearMirrorFollowUpSwitch");
            logger.info("setAutoExternalRearMirrorFollowUpSwitch(" + value + ") via " + source
                    + " -> " + result + (accepted ? " ACCEPTED" : " REFUSED"));
            if (!accepted) return false;

            // The setter's documented companion getter lets us distinguish an accepted result
            // from a context-bound write that the HAL silently ignores. An absent getter is not
            // treated as refusal: the setter is present and its explicit success result remains
            // the best available evidence on that firmware.
            Object readback = BydDeviceHelper.callGetter(
                    device, "getAutoExternalRearMirrorFollowUpSwitch");
            if (readback instanceof Number) {
                int actual = ((Number) readback).intValue();
                if (actual != value) {
                    logger.warn("setAutoExternalRearMirrorFollowUpSwitch(" + value + ") via "
                            + source + " read back " + actual + " — retrying another context");
                    return false;
                }
                logger.info("setAutoExternalRearMirrorFollowUpSwitch(" + value + ") via "
                        + source + " CONFIRMED");
            } else {
                logger.info("setAutoExternalRearMirrorFollowUpSwitch(" + value + ") via "
                        + source + " accepted; getter unavailable for confirmation");
            }
            return true;
        } catch (NoSuchMethodException e) {
            logger.info("setAutoExternalRearMirrorFollowUpSwitch absent on "
                    + device.getClass().getSimpleName() + " (" + source + ")");
            return false;
        } catch (Exception e) {
            logger.warn("setAutoExternalRearMirrorFollowUpSwitch(" + value + ") via "
                    + source + " failed: " + e.getMessage());
            return false;
        }
    }

    /**
     * Whether this trim has power-folding mirrors, via the OEM's named
     * {@code hasMirrorAutoFoldCapability()} getter on the bodywork device — the same probe the
     * reference app makes before offering the control. Returns 1/0 when the trim answers, or
     * null when the getter is absent (the common case), meaning UNKNOWN.
     *
     * <p>Deliberately does NOT fall back to a {@code MIRROR_HAVE_AUTO_FOLD} (0x4070001A)
     * feature-id read. That id is in a SETTING-family block (its only sibling in this repo is
     * {@code Setting.SET_REMOTE_CONTROL_UNLOCKING_SET} = 0x40700016), so reading it off the
     * bodywork device — whose deviceType {@code callGetSingle} derives from the device itself —
     * forms a (bodyworkDeviceType, setting-id) pair the HAL does not recognise. It would answer
     * 0 or -1 on essentially every car, and a 0 logged as "may not have power-folding mirrors"
     * would systematically mis-diagnose cars whose mirrors fold perfectly well. Since this
     * probe exists purely to make a device run conclusive, a leg that reliably lies is worse
     * than no leg at all.
     */
    private Integer readMirrorAutoFoldCapability() {
        if (bodyworkDevice == null) return null;
        try {
            Object r = BydDeviceHelper.callGetter(bodyworkDevice, "hasMirrorAutoFoldCapability");
            if (r instanceof Boolean) return ((Boolean) r) ? 1 : 0;
            if (r instanceof Integer) return (Integer) r;
        } catch (Throwable ignored) {}
        return null;
    }

    /**
     * The OEM's success predicate for a bodywork write: {@code BODYWORK_COMMAND_SUCCESS} is 0
     * and every documented failure ({@code _FAILED} -2147482648, {@code _BUSY},
     * {@code _TIMEOUT}, {@code _INVALID_VALUE}) is a large negative. The reference app's own
     * {@code interpret()} tests equality with 0, so a non-zero code is NOT success — the
     * generic {@code sendSetCommand}'s looser {@code code >= 0} is what let refused mirror
     * writes read as accepted. {@link Integer#MIN_VALUE} is sendSetCommandRaw's
     * "threw before producing a code" sentinel and is correctly rejected here.
     *
     * <p>Caveat this deliberately accepts: {@code sendSetCommandRaw} also returns 0 from its
     * "non-null result, assume success" branch when the HAL's {@code set()} is declared
     * {@code void}. That is the same no-signal case the named-method path handles explicitly,
     * and there is no better evidence available for a void API — so a 0 here means "accepted,
     * or returned nothing to contradict it". The per-path log records the raw code, so a
     * device run still shows which of the two it was.
     */
    private static boolean isBodyworkCommandSuccess(int code) {
        return code == 0;
    }

    static int diLink5ChildLockArea(boolean left) {
        return left ? 6 : 7;
    }

    static int diLink5ChildLockState(boolean enabled) {
        return enabled ? 1 : 2;
    }

    /** Child lock on/off for one rear door, with DI5 and legacy SDK encodings isolated. */
    public boolean setChildLock(boolean left, boolean enable) {
        if (isDiLink5Vehicle() && doorLockDevice != null) {
            int area = diLink5ChildLockArea(left);
            int state = diLink5ChildLockState(enable);
            try {
                Method method = doorLockDevice.getClass().getMethod(
                        "setDoorLockStatus", int.class, int.class);
                if (VehicleActuatorBridge.isDiLink5RequestExpired()) return false;
                Object result = method.invoke(doorLockDevice, area, state);
                return isSdkWriteSuccess(
                        doorLockDevice, result, "setDoorLockStatus");
            } catch (NoSuchMethodException absent) {
                logger.info("DI5 setDoorLockStatus absent; trying legacy child-lock paths");
            } catch (Exception e) {
                logger.debug("DI5 setDoorLockStatus failed: " + e.getMessage());
                return false;
            }
        }

        int area = left ? 1 : 2;
        int val = enable ? 1 : 0;
        if (bodyworkDevice != null) {
            try {
                Method m = bodyworkDevice.getClass().getMethod("setChildLockState", int.class, int.class);
                if (VehicleActuatorBridge.isDiLink5RequestExpired()) return false;
                Object r = m.invoke(bodyworkDevice, area, val);
                return isSdkWriteSuccess(bodyworkDevice, r, "setChildLockState");
            } catch (NoSuchMethodException nsme) {
                logger.info("setChildLockState absent — falling back to doorlock feature-id write");
            } catch (Exception e) {
                logger.debug("setChildLockState failed: " + e.getMessage());
                return false;
            }
        }
        // Legacy fallback (older SDK): feature-id write on the doorlock device.
        try {
            int featureId = left ? BydFeatureIds.DOORLOCK_CHILDLOCK_LEFT_SET : BydFeatureIds.DOORLOCK_CHILDLOCK_RIGHT_SET;
            return BydDeviceHelper.sendSetCommand(doorLockDevice, featureId, val);
        } catch (Exception e) {
            logger.debug("setChildLock fallback failed: " + e.getMessage());
            return false;
        }
    }

    /**
     * Turn the phone wireless charging pad on/off. The feature id matches the OEM SDK,
     * but the OFF value convention is NOT trustworthy across trims: several sibling BYD
     * toggles (iTAC, CPD) documented that the HAL IGNORES {@code 0} and the real "off"
     * is {@code 2}, so a plain {@code enabled?1:0} write can leave the pad ON when the
     * user asked OFF (the reported "on/off doesn't work"). So we write {@code 1/0},
     * READ BACK via {@link #getWirelessChargingState()}, and if the car didn't reach the
     * requested state, retry with the {@code 1/2} convention. Returns true once a
     * readback confirms the requested state (or, if no readback is available on this
     * trim, when the primary write's SDK code was success — best effort).
     */
    public boolean setWirelessCharging(boolean enabled) {
        boolean wrote = writeWirelessCharging(enabled ? 1 : 0);
        Boolean now = readWirelessOn();
        if (now != null) {
            if (now == enabled) return true;               // confirmed
            // Off wasn't honoured by the 0 convention (or on didn't take) — retry with
            // the 1/2 convention that iTAC/CPD proved is the real one on some trims.
            logger.warn("setWirelessCharging: readback=" + now + " after 1/0 write for enabled="
                    + enabled + " — retrying 1/2 convention");
            boolean fallbackWrote = writeWirelessCharging(enabled ? 1 : 2);
            Boolean after = readWirelessOn();
            return after == null ? fallbackWrote : after == enabled;
        }
        return wrote; // no readback on this trim — report the primary write
    }

    /** One wireless-charging switch write; true iff the SDK reports success. */
    private boolean writeWirelessCharging(int value) {
        try {
            return BydDeviceHelper.sendSetCommand(chargingDevice, BydFeatureIds.CHARGING_WIRELESS_SWITCH_SET, value);
        } catch (Exception e) {
            logger.debug("writeWirelessCharging(" + value + ") failed: " + e.getMessage());
            return false;
        }
    }

    static int wirelessPadPrimaryCode(int pad, boolean enabled) {
        if (pad == WIRELESS_PAD_LEFT) return enabled ? 1 : 2;
        if (pad == WIRELESS_PAD_RIGHT) return enabled ? 4 : 5;
        throw new IllegalArgumentException("invalid wireless pad " + pad);
    }

    /** OEM fallback exists only for the right pad. */
    static int wirelessPadFallbackFeatureId(int pad) {
        if (pad == WIRELESS_PAD_RIGHT) return BydFeatureIds.CHARGING_WIRELESS_RIGHT_SWITCH_DIRECT;
        throw new IllegalArgumentException("no OEM fallback for wireless pad " + pad);
    }

    static int wirelessPadFallbackValue(int pad, boolean enabled) {
        if (pad == WIRELESS_PAD_RIGHT) return enabled ? 1 : 2;
        throw new IllegalArgumentException("no OEM fallback for wireless pad " + pad);
    }

    static boolean shouldFallbackWirelessPad(int pad, WirelessPrimaryOutcome primary) {
        // The OEM right-pad fallback runs only after the named method explicitly returned a
        // negative Integer. Null/non-Integer results, missing/throwing methods, and all left-pad
        // failures are returned directly.
        return pad == WIRELESS_PAD_RIGHT && primary == WirelessPrimaryOutcome.REJECTED;
    }

    static boolean isOemWirelessResultAccepted(Object result) {
        return result instanceof Integer && ((Integer) result).intValue() >= 0;
    }

    /**
     * Turn ONE wireless-charging pad on/off.
     *
     * <p>Primary path is the OEM's own {@code BYDAutoChargingDevice.setWirelessChargingSwitchState(int)},
     * which encodes the pad AND the state in one code — proven from the reference implementation:
     * <b>left on=1, left off=2, right on=4, right off=5</b>. The OEM has no left-pad fallback.
     * For the right pad, it falls back only when an invoked primary explicitly returns a negative
     * Integer, using {@code WIRELESS_CHARGING_RIGHT_SWITCH_DIRECT} with 1/2. A null/non-Integer,
     * missing, or throwing primary returns failure directly.
     *
     * @param pad {@link #WIRELESS_PAD_LEFT} or {@link #WIRELESS_PAD_RIGHT}
     */
    public boolean setWirelessChargingPad(int pad, boolean enabled) {
        if (pad != WIRELESS_PAD_LEFT && pad != WIRELESS_PAD_RIGHT) {
            logger.warn("setWirelessChargingPad: invalid pad " + pad);
            return false;
        }
        int code = wirelessPadPrimaryCode(pad, enabled);
        WirelessPrimaryOutcome primary = tryWirelessSwitchState(code);
        logger.info("wireless pad " + pad + " primary code=" + code + " outcome="
                + primary);
        if (primary == WirelessPrimaryOutcome.ACCEPTED) {
            // Any nonnegative OEM result is accepted (including success codes 0 and 2). The
            // readback is only a diagnostic: the *_STATE registers report CHARGING activity
            // (1 = a phone is charging), so an enabled-but-empty pad reads non-1, and treating that
            // as failure would report a genuine enable as failed. Log the discrepancy, don't act.
            logReadbackDiscrepancy(
                    "wireless pad " + pad, enabled, readWirelessPadOn(pad), true);
            return true;
        }
        if (!shouldFallbackWirelessPad(pad, primary)) {
            logReadbackDiscrepancy(
                    "wireless pad " + pad, enabled, readWirelessPadOn(pad), false);
            return false;
        }

        int featureId = wirelessPadFallbackFeatureId(pad);
        int value = wirelessPadFallbackValue(pad, enabled);
        Integer rawResult =
                BydDeviceHelper.sendSetCommandIntegerResult(chargingDevice, featureId, value);
        boolean wrote = isOemWirelessResultAccepted(rawResult);
        logger.info("wireless pad " + pad + " fallback featureId=0x"
                + Integer.toHexString(featureId) + " value=" + value + " rawResult=" + rawResult
                + " accepted=" + wrote);
        logReadbackDiscrepancy(
                "wireless pad " + pad + " (feature-id)", enabled, readWirelessPadOn(pad), wrote);
        return wrote;
    }

    /** Log when a pad's charging-activity readback disagrees with what we just commanded — a hint
     *  for a device run, never a gate (the readback reflects charging, not switch position). */
    private void logReadbackDiscrepancy(String what, boolean commanded, Boolean readback, boolean accepted) {
        if (readback != null && readback.booleanValue() != commanded) {
            logger.info(what + ": commanded " + (commanded ? "on" : "off") + " accepted=" + accepted
                    + " but activity readback=" + (readback ? "charging" : "idle/off")
                    + " (advisory — an enabled empty pad reads idle)");
        }
    }

    /**
     * Invoke {@code setWirelessChargingSwitchState(code)} with the OEM's exact result judge.
     * Returns an explicit outcome so a returned rejection cannot be confused with an unavailable
     * or throwing method. A nonnegative Integer is accepted, a negative Integer is rejected, and
     * null/non-Integer results are errors that must not trigger the feature-ID fallback.
     *
     * <p>Reflects directly rather than via {@link BydDeviceHelper#callMethod} because that helper
     * collapses a void return into null and cannot distinguish it from an unavailable method. The
     * OEM accepts every nonnegative Integer, including both charging success codes 0 and 2.
     */
    private WirelessPrimaryOutcome tryWirelessSwitchState(int code) {
        if (chargingDevice == null) return WirelessPrimaryOutcome.ABSENT;
        final Method method;
        try {
            method = chargingDevice.getClass()
                    .getMethod("setWirelessChargingSwitchState", int.class);
        } catch (NoSuchMethodException e) {
            return WirelessPrimaryOutcome.ABSENT;
        } catch (Exception e) {
            logger.debug("setWirelessChargingSwitchState lookup failed: " + e.getMessage());
            return WirelessPrimaryOutcome.ERROR;
        }
        try {
            if (VehicleActuatorBridge.isDiLink5RequestExpired()) {
                return WirelessPrimaryOutcome.ERROR;
            }
            Object result = method.invoke(chargingDevice, code);
            if (!(result instanceof Integer)) {
                logger.warn("setWirelessChargingSwitchState(" + code
                        + ") returned unexpected result type: "
                        + (result == null ? "null" : result.getClass().getName()));
                return WirelessPrimaryOutcome.ERROR;
            }
            boolean accepted = ((Integer) result).intValue() >= 0;
            logger.info("setWirelessChargingSwitchState(" + code + ") rawResult=" + result
                    + " accepted=" + accepted);
            return accepted
                    ? WirelessPrimaryOutcome.ACCEPTED : WirelessPrimaryOutcome.REJECTED;
        } catch (Exception e) {
            logger.warn("setWirelessChargingSwitchState(" + code + ") failed: " + e.getMessage());
            return WirelessPrimaryOutcome.ERROR;
        }
    }

    /**
     * Invoke a named int-arg setter on the charging device, distinguishing "absent" from
     * "refused" for a caller that has a fallback path. Returns:
     * <ul>
     *   <li>{@code null} — the method is absent on this trim (or the device is null): the caller
     *       should fall back to another mechanism;</li>
     *   <li>{@code TRUE} — accepted: a {@code Boolean.TRUE}, a void/non-Integer return (the invoke
     *       did not throw), or an Integer {@code >= 0};</li>
     *   <li>{@code FALSE} — refused: a {@code Boolean.FALSE}, an Integer {@code < 0}, or a throwing
     *       invoke. The caller decides whether a refusal should trigger another mechanism.</li>
     * </ul>
     *
     * <p>Reflects directly rather than via {@link BydDeviceHelper#callMethod}, which collapses a
     * VOID return into null and so cannot tell "absent" from "returned void" — a distinction that
     * matters because some of these setters are void on some trims.
     *
     * <p>The Integer bar is {@code >= 0}, not {@code == 0}: the charging family has TWO success
     * codes ({@code CHARGING_COMMAND_SUCCESS = 0} and {@code CHARGING_SUCCESS = 2}) while every
     * failure is a large negative, so {@code == 0} would reject a genuine {@code 2} accept. The
     * {@code Boolean.FALSE} case is honoured explicitly — the canonical {@link #isSdkWriteSuccess}
     * and {@link BydDeviceHelper#sendSetCommandRaw} both treat a Boolean false as failure, and a
     * hand-rolled judge that omitted it would report a refusal as success.
     */
    Boolean invokeChargingSetter(String methodName, int arg) {
        if (chargingDevice == null) return null;
        java.lang.reflect.Method m;
        try {
            m = chargingDevice.getClass().getMethod(methodName, int.class);
        } catch (NoSuchMethodException nsme) {
            return null;   // absent on this trim → caller falls back
        } catch (Exception e) {
            logger.debug(methodName + " lookup failed: " + e.getMessage());
            return null;
        }
        try {
            if (VehicleActuatorBridge.isDiLink5RequestExpired()) return false;
            Object result = m.invoke(chargingDevice, arg);
            boolean accepted;
            if (result instanceof Boolean) {
                accepted = (Boolean) result;
            } else if (result instanceof Integer) {
                accepted = ((Integer) result).intValue() >= 0;
            } else {
                accepted = true;   // void / non-Integer, and the invoke didn't throw
            }
            logger.info(methodName + "(" + arg + ") result=" + result + " accepted=" + accepted);
            return Boolean.valueOf(accepted);
        } catch (Exception e) {
            logger.warn(methodName + "(" + arg + ") failed: " + e.getMessage());
            return Boolean.FALSE;   // present but threw → a real failure, NOT a fall-back trigger
        }
    }

    /** One pad's state as a boolean, or null if unreadable. */
    private Boolean readWirelessPadOn(int pad) {
        try {
            int id = (pad == WIRELESS_PAD_LEFT)
                    ? BydFeatureIds.CHARGING_WIRELESS_LEFT_STATE
                    : BydFeatureIds.CHARGING_WIRELESS_RIGHT_STATE;
            Object v = BydDeviceHelper.callGet(chargingDevice, id, Integer.class);
            if (v == null) return null;
            int raw = BydDeviceHelper.getIntValue(v);
            if (raw == BydFeatureIds.BMS_UNAVAILABLE || raw == BydFeatureIds.INVALID_VALUE || raw < 0) return null;
            return raw == 1;
        } catch (Exception e) {
            logger.debug("readWirelessPadOn(" + pad + ") failed: " + e.getMessage());
            return null;
        }
    }

    /** Wireless pad state as a boolean (true=on/false=off), or null if unreadable. */
    private Boolean readWirelessOn() {
        int raw = getWirelessChargingState();
        // Combined status: 1 = on/charging, 0 = off. (2 also appears as "off/idle" on
        // some trims — treat anything non-1 as off.) -1/sentinel → can't verify.
        if (raw < 0) return null;
        return raw == 1;
    }

    /** Raw combined wireless-charging state (CHARGING_WIRELESS_STATE), or -1 if unreadable. */
    public int getWirelessChargingState() {
        if (chargingDevice == null) return -1;
        try {
            Object v = BydDeviceHelper.callGet(chargingDevice, BydFeatureIds.CHARGING_WIRELESS_STATE, Integer.class);
            if (v == null) return -1;
            int raw = BydDeviceHelper.getIntValue(v);
            if (raw == BydFeatureIds.BMS_UNAVAILABLE || raw == BydFeatureIds.INVALID_VALUE) return -1;
            return raw;
        } catch (Exception e) {
            logger.debug("getWirelessChargingState failed: " + e.getMessage());
            return -1;
        }
    }

    public boolean wakeUpMcu() {
        try {
            Object result = BydDeviceHelper.callGetter(powerDevice, "wakeUpMcu");
            return result instanceof Number && ((Number) result).intValue() >= 0;
        } catch (Exception e) {
            logger.debug("wakeUpMcu failed: " + e.getMessage());
            return false;
        }
    }

    /**
     * Set the centre infotainment panel orientation using this unit's documented setting-device
     * API: 1=horizontal, 2=vertical.
     */
    public boolean setPadRotation(int rotation) {
        if (rotation != PAD_ROTATION_HORIZONTAL && rotation != PAD_ROTATION_VERTICAL) {
            logger.warn("setPadRotation: invalid rotation " + rotation);
            return false;
        }
        if (settingDevice == null) {
            logger.warn("setPadRotation: settingDevice unavailable");
            return false;
        }
        try {
            Method method = settingDevice.getClass().getMethod("setPadRotation", int.class);
            if (VehicleActuatorBridge.isDiLink5RequestExpired()) return false;
            Object result = method.invoke(settingDevice, rotation);
            boolean accepted = isSdkWriteSuccess(settingDevice, result, "setPadRotation");
            logger.info("setPadRotation(" + rotation + ") result=" + result
                    + " accepted=" + accepted);
            return accepted;
        } catch (NoSuchMethodException e) {
            // Older SDK wrappers may expose only the feature-id route.
            return BydDeviceHelper.sendSetCommand(
                    settingDevice, BydFeatureIds.SETTING_PAD_ROTATION_SET, rotation);
        } catch (Exception e) {
            logger.warn("setPadRotation(" + rotation + ") failed: " + e.getMessage());
            return false;
        }
    }

    /** Legacy caller compatibility; horizontal was the old hard-coded behavior. */
    @Deprecated
    public boolean rotatePad() {
        return setPadRotation(PAD_ROTATION_HORIZONTAL);
    }

    /**
     * Switch the view shown by the OEM native panorama camera application.
     *
     * <p>This only sends the OEM {@code AUTO_VIDEO_BUTTON} view command; it never opens
     * the panorama application. Key mapping separately verifies that the native camera
     * window is active before consuming a physical key. It does not touch SurfMate's
     * AVM capture/viewpoint pipeline.
     */
    public boolean setNativeCameraView(int viewCode) {
        if (!isNativeCameraViewCode(viewCode)) {
            logger.warn("setNativeCameraView: invalid view code " + viewCode);
            return false;
        }
        Context currentContext = context;
        if (currentContext == null) {
            logger.warn("setNativeCameraView: context unavailable");
            return false;
        }
        return NativeCameraViewController.show(currentContext, viewCode);
    }

    static boolean isNativeCameraViewCode(int viewCode) {
        switch (viewCode) {
            case NATIVE_CAMERA_VIEW_FRONT:
            case NATIVE_CAMERA_VIEW_REAR:
            case NATIVE_CAMERA_VIEW_LEFT:
            case NATIVE_CAMERA_VIEW_RIGHT:
            case NATIVE_CAMERA_VIEW_FRONT_WIDE:
            case NATIVE_CAMERA_VIEW_REAR_WIDE:
            case NATIVE_CAMERA_VIEW_LEFT_RIGHT:
                return true;
            default:
                return false;
        }
    }

    /** Drift mode on/off, using the DI5 Energy iTAC API before legacy SDK paths. */
    public boolean setDriftMode(boolean enabled) {
        if (isDiLink5Vehicle() && energyDevice != null) {
            try {
                Method method = energyDevice.getClass()
                        .getMethod("setiTacMode", int.class);
                if (VehicleActuatorBridge.isDiLink5RequestExpired()) return false;
                Object result = method.invoke(
                        energyDevice, diLink5ItacCommand(enabled));
                return isSdkWriteSuccess(energyDevice, result, "setiTacMode");
            } catch (NoSuchMethodException absent) {
                logger.info("DI5 setiTacMode absent; trying legacy drift-mode path");
            } catch (Exception e) {
                logger.debug("DI5 setiTacMode failed: " + e.getMessage());
                return false;
            }
        }

        if (settingDevice == null) {
            logger.warn("setDriftMode: settingDevice unavailable");
            return false;
        }
        try {
            Method m = settingDevice.getClass().getMethod("setDriftModeState", int.class);
            if (VehicleActuatorBridge.isDiLink5RequestExpired()) return false;
            Object r = m.invoke(settingDevice, enabled ? 1 : 0);
            return isSdkWriteSuccess(settingDevice, r, "setDriftModeState");
        } catch (NoSuchMethodException nsme) {
            logger.warn("setDriftModeState: not present on this OEM build");
            return false;
        } catch (Exception e) {
            logger.debug("setDriftMode failed: " + e.getMessage());
            return false;
        }
    }

    // --- Drive / energy modes ---
    // energy-feedback / steer-assist are written via BYDAutoSettingDevice SDK
    // setters (HAL device methods, not the CarSettings ContentProvider; SDK
    // convention: setter returns 0 on success). BYDAutoEnergyDevice exposes both
    // get{Operation,Energy}Mode (see collectEnergy) AND the matching setters
    // set{Operation,Energy}Mode(int) — confirmed present in the OEM implementation
    // and invoked below via invokeOptionalModeSetter, which surfaces a genuinely
    // absent method at WARN rather than a silent false. The writes are still gated
    // by the BYD signature-permission wall (the HAL may reject from our UID), so a
    // non-zero result is treated as failure by isSdkWriteSuccess.

    /** Drive/operation mode using the public Energy enum: economy=1, sport=2, normal=3, snow/rain=4. */
    public boolean setOperationMode(int mode) {
        if (!invokeModeSetterForReadback(energyDevice, "setOperationMode", mode)) return false;

        long deadline = SystemClock.elapsedRealtime() + DRIVE_MODE_APPLY_TIMEOUT_MS;
        boolean answered = false;
        int raw = -1;
        int surface = -1;
        int target = -1;
        do {
            Object value = BydDeviceHelper.callGetter(energyDevice, "getOperationMode");
            if (value instanceof Number) {
                answered = true;
                raw = ((Number) value).intValue();
                surface = readRoadSurfaceMode(energyDevice);
                target = raw == 1 && surface != 2
                        ? readTargetDrivingMode(settingDevice) : -1;
                if (operationModeMatchesSetter(mode, raw, surface, target)) {
                    if (mode == 3 && raw == 1 && surface != 2 && target < 1) {
                        logger.info("setOperationMode(3) accepted on shared Normal/Eco readback");
                    }
                    return true;
                }
            }
            long remaining = deadline - SystemClock.elapsedRealtime();
            if (remaining <= 0L) break;
            try {
                Thread.sleep(Math.min(DRIVE_MODE_APPLY_POLL_MS, remaining));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return false;
            }
        } while (SystemClock.elapsedRealtime() < deadline);

        if (!answered) {
            logger.warn("setOperationMode(" + mode
                    + ") accepted but operation readback is unavailable");
            return false;
        }
        logger.warn("setOperationMode(" + mode + ") accepted but readback stayed operation="
                + raw + " surface=" + surface + " target=" + target);
        return false;
    }

    /** Public setter enum -> the same normalized live axis used by triggers. */
    static boolean operationModeMatchesSetter(
            int setterMode,
            int rawOperationMode,
            int roadSurfaceMode,
            int targetDrivingMode) {
        // This head unit reports the same live operation value for Normal and Eco. A successful
        // Normal setter followed by that shared value is the strongest acknowledgement available.
        if (setterMode == 3
                && rawOperationMode == 1
                && roadSurfaceMode != 2
                && targetDrivingMode < 1) {
            return true;
        }
        int expectedConfigMode;
        switch (setterMode) {
            case 1: expectedConfigMode = 2; break; // ECO
            case 2: expectedConfigMode = 3; break; // SPORT
            case 3: expectedConfigMode = 1; break; // NORMAL
            case 4: expectedConfigMode = 4; break; // SNOW
            default: return false;
        }
        return driveModeFromEnergyAxis(
                rawOperationMode, roadSurfaceMode, targetDrivingMode) == expectedConfigMode;
    }

    /**
     * Drive mode exposed to SurfMate on the config-axis convention:
     * <pre>NORMAL = 1, ECO = 2, SPORT = 3, SNOW = 4</pre>
     *
     * <p>Fallback chain (first physically confirmed path wins):
     * <ol>
     *   <li>NORMAL/ECO/SPORT/SNOW: energy-device {@code setOperationMode(3/1/2/4)};</li>
     *   <li>SNOW compatibility fallback: {@code setRoadSurfaceMode(2)};</li>
     *   <li>Remaining fallbacks: {@code settingDevice.setDriveConfig(int)};</li>
     *   <li>generic target-driving-mode feature ids.</li>
     * </ol>
     *
     * @param configMode drive mode on the config axis (1=normal, 2=eco, 3=sport, 4=snow)
    * @return true if any path reported success
     */
    public boolean setDriveConfigMode(int configMode) {
        boolean ok = configMode >= 1 && configMode <= 4
                && VehicleActuatorBridge.dispatchStandaloneDriveMode(context, configMode);
        if (ok) {
            logger.info("setDriveConfigMode(" + configMode
                    + ") confirmed by standalone app_process");
        } else {
            ok = setDriveConfigModeInternal(configMode);
        }
        if (ok) {
            lastCommandedDriveMode = configMode;
            lastCommandedDriveModeAtMs = SystemClock.elapsedRealtime();
            if (configMode == 1 || configMode == 2) {
                lastNormalEcoDriveMode = configMode;
            } else if (configMode == 3) {
                lastNormalEcoDriveMode = -1;
            }
        }
        return ok;
    }

    static int recentDriveModeCommand(int mode, long commandedAtMs, long nowMs) {
        long age = nowMs - commandedAtMs;
        return mode >= 1 && mode <= 4 && commandedAtMs > 0L
                && age >= 0L && age <= DRIVE_MODE_COMMAND_ECHO_MS ? mode : -1;
    }

    /**
     * App config mode -> BYDAutoEnergyDevice public setter value used by the working 42.0 path.
     * The SDK remaps these setter values onto a different getter axis.
     */
    static int energyOperationModeForDriveConfig(int configMode) {
        switch (configMode) {
            case 1: return 3; // ENERGY_OPERATION_NORMAL
            case 2: return 1; // ENERGY_OPERATION_ECONOMY
            case 3: return 2; // ENERGY_OPERATION_SPORT
            case 4: return 4; // ENERGY_OPERATION_SNOW_RAIN
            default: return -1;
        }
    }
}
