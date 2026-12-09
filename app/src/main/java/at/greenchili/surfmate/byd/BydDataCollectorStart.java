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
 * Teil von {@link BydDataCollector}: Initialisierung: Geräte öffnen, Einheiten erkennen, Abfragetakt.
 *
 * <p>Q-5 (0.1.43.41): Die frühere Riesendatei ist nur aufgeteilt, nicht umgebaut. Die Kette
 * {@code BydDataCollectorBasis} → Teilklassen → {@code BydDataCollector} ist ein einziges Objekt;
 * Zustand liegt in der Basis, statische Felder und Typen im Kern. Keine Logik hier ändern,
 * ohne die Codekarte (Abschnitt byd/) zu lesen.
 */
public abstract class BydDataCollectorStart extends BydDataCollectorDiLink5 {

    BydDataCollectorStart() {}


    // ==================== INITIALIZATION ====================

    /**
     * Initialize all BYD devices. Each device is independent — failures are logged and skipped.
     */
    public synchronized void init(Context context) {
        if (initialized && this.context == context) {
            return;
        }
        // A callback queued from the previous context must not publish while its devices are
        // being replaced. Take the same lock hierarchy as stop(): a callback that already passed
        // its optimistic check either finishes before this barrier or carries the prior lifecycle
        // epoch and fails its final validation after reactivation.
        deactivateCallbackPublication();
        pollSchedulerGeneration.incrementAndGet();
        cancelPersistedDaemonEnergyReconciliation(true);
        boolean bridgeConsumer = isDiLink5Vehicle() && !isMainAppProcess();
        diLink5BridgeConsumer = bridgeConsumer;
        diLink5ProducerActive = isDiLink5ProducerProcess();
        this.context = context;
        if (isDiLink5Vehicle()) {
            resetDiLink5TyreFreshness();
            at.greenchili.surfmate.byd.dilink5.Dilink5SdkInjector.ensure(context);
        }
        ChargeSourceClassifier.initializePersistence(context);
        logger.info("=== BYD Data Collector Initializing ===");
        long start = System.currentTimeMillis();

        // Re-init: tear down state that would otherwise accumulate.
        availableDevices.clear();
        unavailableDevices.clear();
        // Manager-channel handles were resolved from the PREVIOUS Context and are latched
        // once-per-process, so without this they survive a re-init. That is exactly wrong for the
        // path that matters: the daemon can start with a broken synthetic context (the observed
        // "0/17 devices" case), latch "no manager available", and then ACC-ON replaces the context
        // and re-inits — devices resolve, but the manager channel would stay permanently dead on
        // precisely the vehicle this feature exists for. Re-probing is cheap (one-shot per handle).
        BydManagerChannel.invalidate();
        // A new Context is genuine new information, so bypass any dead-binder cool-down that
        // invalidate() just armed — it was armed against the OLD context and waiting it out here
        // would delay exactly the recovery this re-init exists to perform.
        BydManagerChannel.allowImmediateReprobe();
        if (pollScheduler != null) {
            pollScheduler.shutdownNow();
            pollScheduler = null;
        }

        // Initialize each device type. Charging-critical listeners are identity/generation-fenced:
        // an old HAL handle can remain registered after re-init, but it must never remain an
        // authorized publisher once a replacement handle is installed.
        Object previousEngineDevice = engineDevice;
        Object previousChargingDevice = chargingDevice;
        Object previousInstrumentDevice = instrumentDevice;
        bodyworkDevice = initDevice("android.hardware.bydauto.bodywork.BYDAutoBodyworkDevice", "Bodywork");
        rearViewMirrorDevice = initDevice(
                BydConstants.REAR_VIEW_MIRROR_DEVICE_CLASS, "RearViewMirror");
        speedDevice = initDevice("android.hardware.bydauto.speed.BYDAutoSpeedDevice", "Speed");
        engineDevice = initDevice("android.hardware.bydauto.engine.BYDAutoEngineDevice", "Engine");
        statisticDevice = initDevice("android.hardware.bydauto.statistic.BYDAutoStatisticDevice", "Statistic");
        chargingDevice = initDevice("android.hardware.bydauto.charging.BYDAutoChargingDevice", "Charging");
        if (chargingDevice != previousChargingDevice) {
            resetChargeCapVerification();
            activeChargingListenerDevice = null;
            activeChargingListenerGeneration = chargingListenerGeneration.incrementAndGet();
        }
        instrumentDevice = initDevice("android.hardware.bydauto.instrument.BYDAutoInstrumentDevice", "Instrument");
        if (instrumentDevice != previousInstrumentDevice) {
            activeInstrumentListenerDevice = null;
            activeInstrumentListenerGeneration = instrumentListenerGeneration.incrementAndGet();
        }
        if (engineDevice != previousEngineDevice) {
            activeEngineListenerDevice = null;
            activeEngineListenerGeneration = engineListenerGeneration.incrementAndGet();
        }
        otaDevice = initDevice("android.hardware.bydauto.ota.BYDAutoOtaDevice", "OTA");
        gearboxDevice = initDevice("android.hardware.bydauto.gearbox.BYDAutoGearboxDevice", "Gearbox");
        acDevice = initDevice("android.hardware.bydauto.ac.BYDAutoAcDevice", "AC");
        pm25Device = initDevice("android.hardware.bydauto.pm2p5.BYDAutoPM2p5Device", "PM2.5");
        lightDevice = initDevice("android.hardware.bydauto.light.BYDAutoLightDevice", "Light");
        wiperDevice = initDevice("android.hardware.bydauto.wiper.BYDAutoWiperDevice", "Wiper");
        adasDevice = initDevice("android.hardware.bydauto.adas.BYDAutoADASDevice", "ADAS");
        // Drop the blind-spot counter baselines on every (re-)init. init() re-runs
        // on the ACC-ON edge, and if the firmware zeroes these per-drive counters
        // across an ACC cycle, a baseline carried over from the previous drive is
        // HIGHER than the fresh reading — the first alert of the new drive then
        // looks like a decrease and is silently dropped. Clearing means the first
        // post-init read only re-establishes the baseline (no false alert) and the
        // next genuine increment is caught.
        bsCounterBaseline.clear();
        // Also re-prove the event path per ACC cycle. The listener is re-registered
        // here, and if that registration now fails (or this firmware stops
        // delivering), an id left marked "proven" would be neither polled nor
        // evented — silently dead. Re-earning the exemption keeps the fallback
        // honest at the cost of a few polls per drive.
        bsEventProvenIds.clear();
        powerDevice = initDevice("android.hardware.bydauto.power.BYDAutoPowerDevice", "Power");
        collectDataDevice = isDiLink5Vehicle()
                ? initDevice(
                        "android.hardware.bydauto.collectdata.BYDAutoCollectDataDevice",
                        "CollectData")
                : null;
        vehicleHealthDevice = isDiLink5Vehicle()
                ? initDevice(
                        "android.hardware.bydauto.vehiclehealth.BYDAutoVehicleHealthDevice",
                        "VehicleHealth")
                : null;
        Object previousSafetyBeltDevice = safetyBeltDevice;
        Object nextSafetyBeltDevice = initDevice(
                "android.hardware.bydauto.safetybelt.BYDAutoSafetyBeltDevice", "SafetyBelt");
        if (previousSafetyBeltDevice != null && previousSafetyBeltDevice != nextSafetyBeltDevice) {
            if (BydDeviceHelper.unregisterSafetyBeltListener(previousSafetyBeltDevice)) {
                registeredHandles.remove(previousSafetyBeltDevice);
            }
            activeSafetyBeltListenerDevice = null;
            activeSafetyBeltListenerGeneration = safetyBeltListenerGeneration.incrementAndGet();
        }
        safetyBeltDevice = nextSafetyBeltDevice;
        if (previousSafetyBeltDevice != nextSafetyBeltDevice) {
            resetPassengerSeatbeltState();
            pollPassengerDoorStateForSeatbeltNow();
        }
        tyreDevice = initDevice("android.hardware.bydauto.tyre.BYDAutoTyreDevice", "Tyre");
        doorLockDevice = initDevice("android.hardware.bydauto.doorlock.BYDAutoDoorLockDevice", "DoorLock");
        sensorDevice = initDevice("android.hardware.bydauto.sensor.BYDAutoSensorDevice", "Sensor");
        Object previousEnergyDevice = energyDevice;
        energyDevice = initDevice("android.hardware.bydauto.energy.BYDAutoEnergyDevice", "Energy");
        if (energyDevice != previousEnergyDevice) {
            lastEnergyModeEvent = -1;
            lastEnergyOperationModeEvent = -1;
            lastEnergyRoadSurfaceEvent = -1;
            lastNormalEcoDriveMode = -1;
            lastModeDiagnosticState = null;
        }
        radarDevice = initDevice("android.hardware.bydauto.radar.BYDAutoRadarDevice", "Radar");
        Object previousSettingDevice = settingDevice;
        settingDevice = initDevice("android.hardware.bydauto.setting.BYDAutoSettingDevice", "Setting");
        if (settingDevice != previousSettingDevice) {
            acChargingCurrentLimitSupported = null;
        }
        if (energyDevice != previousEnergyDevice || settingDevice != previousSettingDevice) {
            resetDriveModeDiagnosticProbes();
        }
        multimediaDevice = initMultimediaDevice();
        // Multimedia resolves through its own multi-strategy path (4 separate accept sites), so it
        // bypasses initDevice() and would otherwise be the ONE device never activated or type-learned
        // — inconsistent with "every telemetry device" and a gap a future reader would trip over.
        // Done once here rather than at each accept site.
        if (multimediaDevice != null) {
            BydManagerChannel.rememberDeviceType(
                    "android.hardware.bydauto.multimedia.BYDAutoMultimediaDevice", multimediaDevice);
            try {
                BydManagerChannel.enableDevice(context, multimediaDevice, "Multimedia");
            } catch (Throwable t) {
                logger.debug("enableDevice[Multimedia] threw: " + t.getMessage());
            }
        }

        logger.info("Devices available: " + availableDevices.size() + "/" +
            (availableDevices.size() + unavailableDevices.size()));
        if (!unavailableDevices.isEmpty()) {
            logger.info("Unavailable: " + String.join(", ", unavailableDevices));
        }

        if (bridgeConsumer) {
            snapshot.set(new BydVehicleData.Builder()
                    .availableDevices(availableDevices.toArray(new String[0]))
                    .unavailableDevices(unavailableDevices.toArray(new String[0]))
                    .build());
            activateCallbackPublication();
            at.greenchili.surfmate.notifications.DoorEventNotifier.start();
            at.greenchili.surfmate.notifications.ChargingEventNotifier.start();
            reconcilePersistedDaemonEnergyState();
            logger.info("=== BYD Data Collector Ready (DI5 bridge consumer) ===");
            return;
        }

        // Detect mileage unit from instrument cluster
        detectMileageUnit();
        refreshDiLink5PressureUnit();

        // Display preference is always loaded independently. Only when hardware distance-unit
        // detection is unavailable do we retain the legacy behavior of using it as a
        // distance-only source fallback; it never influences speed.
        try {
            at.greenchili.surfmate.trips.TripConfig tripConfig =
                    new at.greenchili.surfmate.trips.TripConfig();
            tripConfig.load();
            String savedUnit = tripConfig.getDistanceUnit();
            milesDisplayMode = "mi".equals(savedUnit);
            if (!distanceHwUnitDetected) {
                distanceToKmFactor = milesDisplayMode ? MILES_TO_KM : 1.0;
                unitDetected = true;
                logger.info("Mileage unit: "
                        + (milesDisplayMode ? "MILES" : "KM")
                        + " distance fallback from user config (factor="
                        + distanceToKmFactor + "); speed unchanged");
            }
        } catch (Exception e) {
            logger.info("Could not load distance display unit from TripConfig: "
                    + e.getMessage());
        }

        // Read initial values (full collection including display-only devices)
        collectAllFull();
        // A daemon restart loses the process-local charge-stop proof although
        // the vehicle keeps its configured limit. Reapply the currently-read
        // limit and require matching capacity and switch readback before
        // exposing the controls again; never persist a prior positive result.
        reprobeChargeCapFromCurrentState();
        if (!isDiLink5ProducerActive()) {
            reconcilePersistedDaemonEnergyState();
        }

        // Dump all battery/energy related getter methods on key devices
        // to discover the correct remaining kWh API at runtime
        // Discovery methods removed — getBatteryRemainPowerEV() confirmed as correct BEV API.
        // BYD light/setting APIs have no write access from UID 2000.

        // Register listeners — ONCE PER DISTINCT SET OF HANDLES.
        //
        // init() is re-entered on the ACC-ON path with a fresh Context, and registerAllListeners()
        // has ~22 register call sites with no general unregister pass. The device
        // accessors are singletons (getInstance), so a re-init usually hands back the SAME device
        // objects — re-registering on them stacks a second set of callbacks on the HAL, and the
        // consumers include the door/charging event notifiers, so every push notification would
        // then fire twice (three times after two re-inits, and so on).
        //
        // Tracked PER HANDLE, not as one all-or-nothing fingerprint. A whole-set fingerprint was
        // wrong in both directions:
        //   - it latched PARTIAL FAILURE. Every register* helper returns false on failure (dead
        //     binder, no register method) and the call site merely skips its counter — so a first
        //     init under the broken synthetic Context could fail to attach the bodywork/charging/
        //     instrument listeners, and because the singleton handles were unchanged the re-init
        //     skipped the retry and those callbacks went silent for the process lifetime. That is
        //     strictly worse than the duplicate callbacks the guard was added to prevent: it trades
        //     "fires twice" for "never fires".
        //   - it was all-or-nothing, so ONE changed handle (multimediaDevice is the likeliest, it has
        //     a createPackageContext fallback) forced re-registration on the other 18 unchanged
        //     handles — re-introducing duplicates via a device the guard doesn't even register on.
        // registerAllListeners() consults registeredHandles and skips only the individual devices it
        // has already attached to successfully, so a failed device is retried on the next init and a
        // successful one is never doubled.
        registerAllListeners();

        // Runtime receiver for power-cable plug edges. Manifest receiver
        // BootReceiver already covers cold-boot delivery, but Android
        // delivers POWER_CONNECTED/DISCONNECTED to runtime-registered
        // receivers more reliably while the process is alive — and the
        // ChargingDetector needs these edges within milliseconds of the
        // user plugging in so the fused state doesn't lag a 5s collect
        // cycle waiting for BMS to catch up.
        registerPlugEdgeReceiver();

        // Bridge BYD door-state events to push notifications. Safe to start
        // here — the door listener is only invoked once the bodywork HAL
        // fires onDoorStateChanged, which requires registerAllListeners to
        // have run first.
        if (!isDiLink5ProducerActive()) {
            at.greenchili.surfmate.notifications.DoorEventNotifier.start();
            at.greenchili.surfmate.notifications.ChargingEventNotifier.start();
        }

        // Callbacks are active before the final charging read. A FINISHED edge delivered while
        // listeners were being registered may have been intentionally dropped while initialized=false;
        // this narrow reconciliation closes that handoff without repeating every display-only getter.
        activateCallbackPublication();
        reconcileChargingAfterCallbackActivation();

        // Start periodic polling to keep data fresh (listeners may not fire for all values).
        startPolling();
        if (isDiLink5ProducerActive()) {
            startFastDynamicsPoll();
        }

        long elapsed = System.currentTimeMillis() - start;
        logger.info("=== BYD Data Collector Ready (" + elapsed + "ms) ===");
    }

    /**
     * Publication lock order for lifecycle transitions:
     * collector monitor -> chargingStateTransitionLock -> chargingEdgePublishLock
     * -> passengerOccupancyPublishLock.
     *
     * Callback paths never acquire the collector monitor, and BMS callbacks take transition before
     * edge, so this matches stop() and does not introduce an edge/transition inversion.
     */
    void deactivateCallbackPublication() {
        synchronized (chargingStateTransitionLock) {
            synchronized (chargingEdgePublishLock) {
                synchronized (passengerOccupancyPublishLock) {
                    initialized = false;
                    callbackLifecycleGeneration.incrementAndGet();
                    chargingObservationOrder.discardCounterCallbacks();
                    clearDevicePowerCallbackOriginLocked();
                }
            }
        }
    }

    private void activateCallbackPublication() {
        synchronized (chargingStateTransitionLock) {
            synchronized (chargingEdgePublishLock) {
                synchronized (passengerOccupancyPublishLock) {
                    initialized = true;
                }
            }
        }
    }

    boolean isCallbackLifecycleCurrent(long lifecycleGeneration) {
        return initialized && !isDiLink5DaemonProcess()
                && lifecycleGeneration == callbackLifecycleGeneration.get();
    }

    /**
     * Re-read only the charging device after callback activation. The builder starts from the latest
     * published snapshot, and the normal ordered publication path supplies detector reconciliation.
     */
    private synchronized void reconcileChargingAfterCallbackActivation() {
        if (!initialized) return;
        try (at.greenchili.surfmate.monitor.ChargingDetector.PublicationMutation ignored =
                     at.greenchili.surfmate.monitor.ChargingDetector.beginPublicationMutation()) {
            long pollGeneration = chargingPollGeneration.incrementAndGet();
            BydVehicleData current = snapshot.get();
            BydVehicleData.Builder b =
                    current != null ? current.toBuilder() : new BydVehicleData.Builder();
            ChargingObservationVersions observed = collectChargingOrdered(b);
            publishCollectedSnapshot(b.build(), observed, pollGeneration);
        }
    }

    static double distanceToKmFactorForMileageUnit(int unit) {
        if (unit == 0 || unit == 2) return MILES_TO_KM;
        if (unit == 1) return 1.0;
        return Double.NaN;
    }

    static double speedToKmhFactorForMileageUnit(int unit) {
        if (unit == 0) return MILES_TO_KM;
        if (unit == 1 || unit == 2) return 1.0;
        return Double.NaN;
    }

    /**
     * Detect the raw distance and speed unit contracts exposed by this firmware.
     *
     * <p>Known mappings:
     * <ul>
     *   <li>0: distance in miles, speed in mph;</li>
     *   <li>1: distance in km, speed in km/h;</li>
     *   <li>2: distance in miles, but {@code getCurrentSpeed()} in km/h.</li>
     * </ul>
     * Unit 2 is intentionally asymmetric. Treating it as one shared imperial factor caused
     * speeds to be multiplied by 1.60934 and then converted to mph again by the UI.
     */
    private void detectMileageUnit() {
        if (instrumentDevice == null) {
            logger.info("Mileage unit: defaulting to km (no instrument device)");
            return;
        }
        try {
            Object unitVal = BydDeviceHelper.callGetter(instrumentDevice, "getMileageUnit");
            if (unitVal instanceof Number) {
                int unit = ((Number) unitVal).intValue();
                double detectedDistanceFactor = distanceToKmFactorForMileageUnit(unit);
                double detectedSpeedFactor = speedToKmhFactorForMileageUnit(unit);
                if (Double.isFinite(detectedDistanceFactor)
                        && Double.isFinite(detectedSpeedFactor)) {
                    distanceToKmFactor = detectedDistanceFactor;
                    unitDetected = true;
                    distanceHwFactor = detectedDistanceFactor;
                    distanceHwUnitDetected = true;
                    speedHwFactor = detectedSpeedFactor;
                    hwUnitDetected = true;
                    if (unit == 2) {
                        logger.info("Mileage unit: MILES distance + KM/H speed detected"
                                + " (unit=2, distanceFactor=" + MILES_TO_KM
                                + ", speedFactor=1.0)");
                    } else if (unit == 0) {
                        logger.info("Mileage unit: MILES detected (distance/speed factor="
                                + MILES_TO_KM + ")");
                    } else {
                        logger.info("Mileage unit: KM detected (distance/speed factor=1.0)");
                    }
                } else {
                    // Unrecognized / in-band SDK sentinel (getMileageUnit can return a
                    // non-zero garbage value on flaky trims, e.g. SDK_NOT_AVAILABLE).
                    // Do NOT latch a new HARDWARE interpretation. On a fresh init,
                    // hwUnitDetected stays false so the speed badge shows "--" instead
                    // of a possibly-1.6×-wrong number; on re-init, an earlier known-good
                    // interpretation remains intact. readCurrentSpeedKmh never consults
                    // the app override, which cannot disambiguate the raw speed unit.
                    // For the effective distance factor (distanceToKmFactor, used by
                    // odometer/distance reads): default to km ONLY on a FRESH detect. If a PRIOR
                    // init already detected a good unit (unitDetected), PRESERVE it — a
                    // flaky re-init returning garbage must not clobber a known-good MILES
                    // factor back to km and silently halve every distance read.
                    if (!unitDetected) {
                        distanceToKmFactor = 1.0;
                        logger.info("Mileage unit: unrecognized getMileageUnit=" + unit
                                + " — defaulting distance fallback to km, HW unit undetected");
                    } else {
                        logger.info("Mileage unit: unrecognized getMileageUnit=" + unit
                                + " on re-init — preserving prior factor=" + distanceToKmFactor);
                    }
                }
            } else {
                logger.info("Mileage unit: defaulting to km (getMileageUnit returned null)");
            }
        } catch (Exception e) {
            logger.info("Mileage unit: defaulting to km (detection failed: " + e.getMessage() + ")");
        }
    }

    /**
     * Get the effective distance-to-km conversion factor applied to collector snapshots.
     * Returns 1.0 if km, 1.60934 if miles.
     * Hardware detection supplies it when available; otherwise it is the distance-only
     * compatibility fallback selected by TripConfig.
     */
    public double getDistanceToKmFactor() {
        return distanceToKmFactor;
    }

    /**
     * Factor for interpreting a raw BYD distance register.
     *
     * <p>Hardware detection wins. If it is unavailable, preserve the existing distance-only
     * TripConfig fallback so imperial odometers and ranges do not regress. This fallback is
     * deliberately separate from speed.
     */
    public double getRawDistanceToKmFactor() {
        return distanceHwUnitDetected ? distanceHwFactor : distanceToKmFactor;
    }

    /**
     * The distance factor the collector ACTUALLY applied to raw statistic-device registers
     * when building the current snapshot.
     *
     * <p>Deliberately NOT {@link #getDistanceToKmFactor()}: on DiLink 5 the statistic path is
     * pinned to 1.0 by {@link #statisticDistanceFactor}, so on a DiLink 5 car whose display
     * preference is miles the two disagree by 1.60934x. Anything re-basing a snapshot distance
     * back onto the raw register must divide by THIS, or it un-applies a factor that was never
     * applied.
     */
    public double getAppliedStatisticDistanceFactor() {
        return statisticDistanceFactor(isDiLink5Vehicle(), distanceToKmFactor);
    }

    /**
     * Speed-unit factor for INTERPRETING a raw {@code getCurrentSpeed()} reading
     * (recording overlay + trip telemetry path). The raw reading's unit is fixed
     * by the CLUSTER hardware ({@code getMileageUnit}), NOT the app's km/mi display
     * preference — so this returns the HARDWARE factor ({@link #speedHwFactor}) when
     * hardware detection succeeded, mirroring {@link #readCurrentSpeedKmh()}.
     *
     * <p>Using {@link #distanceToKmFactor} here (as the telemetry path historically
     * did) is a bug: on trims where hardware detection is unavailable it can carry a
     * distance-only compatibility fallback derived from the user's display preference.
     * That preference is ambiguous about the raw speed unit and must never scale speed.
     *
     * <p>When hardware detection is unavailable, the compatibility default is 1.0. Crucially,
     * this never falls back to {@link #distanceToKmFactor}: changing the Trips display unit
     * must not change the canonical speed sent to ABRP, trip recording, MQTT, or automations.
     */
    public double getSpeedToKmhFactor() {
        return speedHwFactor;
    }

    /** Convert one raw speed reading to km/h, rejecting every non-reading consistently. */
    static double convertRawSpeedToKmh(double raw, double factor) {
        if (raw == BydFeatureIds.SDK_NOT_AVAILABLE
                || Double.isNaN(raw) || Double.isInfinite(raw) || raw < 0.0
                || Double.isNaN(factor) || Double.isInfinite(factor) || factor <= 0.0) {
            return Double.NaN;
        }
        double kmh = raw * factor;
        return kmh <= 400.0 ? kmh : Double.NaN;
    }

    static int normalizePedalPercent(Object value) {
        if (!(value instanceof Number)) return BydVehicleData.UNAVAILABLE;
        int percent = ((Number) value).intValue();
        return percent >= 0 && percent <= 100
                ? percent : BydVehicleData.UNAVAILABLE;
    }

    double readSdkSpeedKmh() {
        if (speedDevice == null) return Double.NaN;
        boolean dilink5 = isDiLink5Vehicle();
        Object speed = BydDeviceHelper.callGetter(
                speedDevice, dilink5 ? "getSpeedValue" : "getCurrentSpeed");
        if (!(speed instanceof Number) && dilink5) {
            speed = BydDeviceHelper.callGetter(speedDevice, "getCurrentSpeed");
        }
        if (!(speed instanceof Number)) return Double.NaN;
        return convertRawSpeedToKmh(
                ((Number) speed).doubleValue(),
                dilink5 ? 1.0 : getSpeedToKmhFactor());
    }

    /**
     * Update the distance display unit from user settings.
     *
     * <p>When hardware distance-unit detection succeeded, this is display-only. When it did not,
     * preserve the historical distance-source fallback so imperial odometers/ranges continue to
     * work on trims where {@code getMileageUnit()} is unavailable. Speed is never changed.
     *
     * @param unit "mi" for miles or "km" for kilometres
     */
    public void setDistanceUnitOverride(String unit) {
        milesDisplayMode = "mi".equals(unit);
        if (!distanceHwUnitDetected) {
            distanceToKmFactor = milesDisplayMode ? MILES_TO_KM : 1.0;
            unitDetected = true;
            logger.info("Distance display: " + (milesDisplayMode ? "MILES" : "KM")
                    + "; using distance-only fallback factor=" + distanceToKmFactor
                    + "; speed unchanged");
        } else {
            logger.info("Distance display: " + (milesDisplayMode ? "MILES" : "KM")
                    + "; hardware distance factor=" + distanceHwFactor
                    + "; speed unchanged");
        }
    }

    /**
     * Returns the user's app display preference, independent of the raw vehicle units.
     */
    public boolean isMilesMode() {
        return milesDisplayMode;
    }

    static long pollIntervalMs(boolean accOn, boolean diLink5Producer) {
        return pollIntervalMs(accOn, diLink5Producer, POLL_INTERVAL_PARKED_MS);
    }

    /** 0.1.33: {@code parkedMs} = Takt aus {@code energie.parkLeseSekunden}; wirkt ab dem nächsten Takt-Neustart. */
    static long pollIntervalMs(boolean accOn, boolean diLink5Producer, long parkedMs) {
        return accOn || diLink5Producer ? POLL_INTERVAL_MS : parkedMs;
    }

    static long parkedPollMs() {
        try {
            return at.greenchili.surfmate.einstellungen.Energie.parkLeseSekunden(
                    at.greenchili.surfmate.config.UnifiedConfigManager.loadConfig()) * 1000L;
        } catch (Throwable t) {
            return POLL_INTERVAL_PARKED_MS;
        }
    }
}
