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
 * Teil von {@link BydDataCollector}: Fahrmodus, Energiemodus mit Setzer-Spur, Rekuperation, Bremsgefühl.
 *
 * <p>Q-5 (0.1.43.41): Die frühere Riesendatei ist nur aufgeteilt, nicht umgebaut. Die Kette
 * {@code BydDataCollectorBasis} → Teilklassen → {@code BydDataCollector} ist ein einziges Objekt;
 * Zustand liegt in der Basis, statische Felder und Typen im Kern. Keine Logik hier ändern,
 * ohne die Codekarte (Abschnitt byd/) zu lesen.
 */
public abstract class BydDataCollectorEnergie extends BydDataCollectorSpiegel {

    BydDataCollectorEnergie() {}


    boolean setDriveConfigModeInternal(int configMode) {
        if (configMode < 1 || configMode > 4) {
            logger.warn("setDriveConfigMode: invalid mode " + configMode);
            return false;
        }

        int energyOperationMode = energyOperationModeForDriveConfig(configMode);
        if (configMode == 2) {
            // Leaving Snow requires restoring the common road surface before selecting Eco.
            setRoadSurfaceMode(1);
        }
        if (energyOperationMode > 0 && setOperationMode(energyOperationMode)) {
            logger.info("setDriveConfigMode(" + configMode
                    + "): applied via energy setOperationMode(" + energyOperationMode + ")");
            return true;
        }

        // Older implementations encode Snow as Eco + a separate road-surface selector.
        if (configMode == 4 && setRoadSurfaceMode(2)) {
            logger.info("setDriveConfigMode(SNOW): applied via energy-device setRoadSurfaceMode(2)");
            return true;
        }

        // Setting-device values match the app axis: 1=normal, 2=eco, 3=sport, 4=snow.
        int apiMode = configMode;

        // Dedicated setting-device method.
        if (settingDevice != null) {
            Method m = null;
            try {
                m = settingDevice.getClass().getMethod("setDriveConfig", int.class);
            } catch (NoSuchMethodException ignored) {
                // fall through to the fallbacks
            } catch (Exception e) {
                logger.debug("setDriveConfig lookup failed: " + e.getMessage());
            }
            if (m != null) {
                try {
                    if (VehicleActuatorBridge.isDiLink5RequestExpired()) return false;
                    Object r = m.invoke(settingDevice, apiMode);
                    logger.info("setDriveConfig(" + apiMode + ") return=" + r);
                    if (awaitDriveMode(configMode)) {
                        logger.info("setDriveConfigMode(" + configMode
                                + "): setDriveConfig(" + apiMode + ") confirmed");
                        return true;
                    }
                    logger.warn("setDriveConfigMode(" + configMode
                            + "): setDriveConfig(" + apiMode
                            + ") returned but no drive-mode axis confirmed it");
                } catch (Exception e) {
                    logger.debug("setDriveConfig(apiMode=" + apiMode + ") failed: " + e.getMessage());
                }
            }
        }

        // Target-mode feature ids use the same API value. Use the device family's
        // COMMAND_SUCCESS constant rather than assuming success is always zero.
        if (settingDevice != null) {
            int r1 = BydDeviceHelper.sendSetCommandRaw(settingDevice, BydFeatureIds.SETTING_TARGET_DRIVING_MODE, apiMode);
            if (isSdkWriteSuccess(settingDevice, r1, "SETTING_TARGET_DRIVING_MODE")) {
                if (awaitDriveMode(configMode)) {
                    logger.info("setDriveConfigMode(" + configMode
                            + "): SETTING_TARGET_DRIVING_MODE(" + apiMode + ") confirmed");
                    return true;
                }
                logger.warn("setDriveConfigMode(" + configMode
                        + "): SETTING_TARGET_DRIVING_MODE(" + apiMode
                        + ") accepted but not confirmed");
            }
            int r2 = BydDeviceHelper.sendSetCommandRaw(settingDevice, BydFeatureIds.SETTING_TARGET_DRIVING_MODE_ALT, apiMode);
            if (isSdkWriteSuccess(settingDevice, r2, "SETTING_TARGET_DRIVING_MODE_ALT")) {
                if (awaitDriveMode(configMode)) {
                    logger.info("setDriveConfigMode(" + configMode
                            + "): SETTING_TARGET_DRIVING_MODE_ALT(" + apiMode + ") confirmed");
                    return true;
                }
                logger.warn("setDriveConfigMode(" + configMode
                        + "): SETTING_TARGET_DRIVING_MODE_ALT(" + apiMode
                        + ") accepted but not confirmed");
            }
        }

        // Deliberately no CarSettings-provider tier. This unit defines power_management, but its
        // row remained 1 while the live HAL reported Sport, so it is preference storage rather
        // than reliable actuation/readback for this command.

        logger.warn("setDriveConfigMode(" + configMode + ", apiMode=" + apiMode + "): no working "
                + "drive-config path on this build (setDriveConfig + target-mode feature-ids rejected"
                + (configMode >= 2 ? " + energy setter rejected" : "")
                + (configMode == 4 ? " + setRoadSurfaceMode(2) rejected" : "")
                + ")");
        return false;
    }

    private boolean awaitDriveMode(int configMode) {
        long deadline = SystemClock.elapsedRealtime() + DRIVE_MODE_APPLY_TIMEOUT_MS;
        do {
            int energyMode = readEnergyAxisDriveMode();
            int settingMode = readDriveConfigRaw();
            if (energyMode == configMode
                    || configMode == 1 && settingMode == 1
                    || energyMode < 0 && settingMode == configMode) {
                return true;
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
        return false;
    }

    /**
     * Energy-device {@code setRoadSurfaceMode(int)} — compatibility path for implementations
     * that encode SNOW as ECO plus road-surface mode 2. Returns
     * true only on a non-throwing invoke with a success-coded result; false when the method or
     * device is absent so a trim without it never falsely reports success.
     */
    private boolean setRoadSurfaceMode(int mode) {
        if (energyDevice == null) return false;
        try {
            Method m = energyDevice.getClass().getMethod("setRoadSurfaceMode", int.class);
            if (VehicleActuatorBridge.isDiLink5RequestExpired()) return false;
            Object r = m.invoke(energyDevice, mode);
            logger.info("setRoadSurfaceMode(" + mode + ") return=" + r);
            long deadline = SystemClock.elapsedRealtime() + DRIVE_MODE_APPLY_TIMEOUT_MS;
            int seen;
            do {
                seen = readRoadSurfaceMode(energyDevice);
                if (seen == mode) return true;
                long remaining = deadline - SystemClock.elapsedRealtime();
                if (remaining <= 0L) break;
                Thread.sleep(Math.min(DRIVE_MODE_APPLY_POLL_MS, remaining));
            } while (SystemClock.elapsedRealtime() < deadline);
            logger.warn("setRoadSurfaceMode(" + mode
                    + ") accepted but readback stayed " + readRoadSurfaceMode(energyDevice));
            return false;
        } catch (NoSuchMethodException nsme) {
            logger.debug("setRoadSurfaceMode absent on energy device");
            return false;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception e) {
            logger.debug("setRoadSurfaceMode(" + mode + ") failed: " + e.getMessage());
            return false;
        }
    }

    /**
     * Read the drive mode on SurfMate's config axis
     * (1=normal/2=eco/3=sport/4=snow).
     *
     * <p>The live ENERGY axis is authoritative. This trim reports both Normal and Eco as
     * operation 1, so the typed operation callback disambiguates those two; the target-driving-mode
     * property remains the startup fallback. Snow/rain is a road-surface overlay and therefore
     * takes precedence over every base operation mode.
     */
    public int getDriveConfigMode() {
        if (isDiLink5BridgeConsumer()) {
            BydVehicleData bridge = diLink5AutomationFallback();
            return bridge != null && bridge.operationMode >= 1
                    && bridge.operationMode <= 4
                    ? bridge.operationMode : -1;
        }
        int energyMode = readEnergyAxisDriveMode();
        int cached = recentDriveModeCommand(
                lastCommandedDriveMode,
                lastCommandedDriveModeAtMs,
                SystemClock.elapsedRealtime());
        int preferred = chooseDriveModeReadback(energyMode, cached, -1);
        if (preferred >= 1) return preferred;

        int settingRaw = readDriveConfigRaw();
        int settingMode = settingRaw == Integer.MIN_VALUE ? -1 : settingRaw;
        if (settingRaw != Integer.MIN_VALUE) {
            long now = System.currentTimeMillis();
            if (now - lastDriveConfigLogMs > 60000) {
                lastDriveConfigLogMs = now;
                logger.info("drive setting-state raw=" + settingRaw
                        + " (1=normal/2=eco/3=sport/4=snow), commandEcho=" + cached);
            }
        }
        int selected = chooseDriveModeReadback(energyMode, cached, settingMode);
        if (selected >= 1) return selected;
        BydVehicleData bridge = diLink5AutomationFallback();
        return bridge != null && bridge.operationMode >= 1 && bridge.operationMode <= 4
                ? bridge.operationMode : -1;
    }

    /** Select a config-axis mode without allowing stale setting data to override live energy. */
    static int chooseDriveModeReadback(int energyMode, int commandedMode, int settingMode) {
        if (energyMode >= 1 && energyMode <= 4) return energyMode;
        if (commandedMode >= 1 && commandedMode <= 4) return commandedMode;
        if (settingMode >= 1 && settingMode <= 4) return settingMode;
        return -1;
    }

    /**
     * Drive mode derived from the ENERGY device axis, mapped onto the config axis
     * (1=normal/2=eco/3=sport/4=snow), or -1 when that axis can't answer either.
     *
     * <p>The live getter uses 1=eco-or-normal and 2=sport. The typed listener preserves the public
     * 1=eco/3=normal axis when operation 1 is ambiguous; target-driving-mode remains the fallback.
     * Snow/rain is either direct operation 4 or road-surface value 2 over any base mode.
     */
    private int readEnergyAxisDriveMode() {
        if (energyDevice == null) return -1;
        try {
            Object opMode = BydDeviceHelper.callGetter(energyDevice, "getOperationMode");
            if (!(opMode instanceof Number)) return -1;
            int op = ((Number) opMode).intValue();
            int surface = readRoadSurfaceMode(energyDevice);
            int target = op == 1 && surface != 2
                    ? readTargetDrivingMode(settingDevice) : -1;
            int operationEvent = lastEnergyOperationModeEvent;
            int normalized = driveModeFromEnergyAxis(
                    op, surface, target, operationEvent, lastNormalEcoDriveMode);
            if (normalized == 3) lastNormalEcoDriveMode = -1;
            String directProbes = op == 1 && surface != 2
                    ? readDriveModeDiagnosticProbes()
                    : "skipped-unambiguous";
            Object rawEnergyValue = BydDeviceHelper.callGetter(energyDevice, "getEnergyMode");
            int rawEnergy = rawEnergyValue instanceof Number
                    ? ((Number) rawEnergyValue).intValue() : Integer.MIN_VALUE;
            int settingRaw = readDriveConfigRaw();
            String diagnosticState = "energy=" + diagnosticValue(rawEnergy)
                    + (rawEnergy == Integer.MIN_VALUE ? "" : "(" + energyModeName(rawEnergy) + ")")
                    + " operation=" + op
                    + " surface=" + surface
                    + " driveConfig=" + diagnosticValue(settingRaw)
                    + " target=" + target
                    + " callbacks={energy=" + lastEnergyModeEvent
                    + ",operation=" + operationEvent
                    + ",surface=" + lastEnergyRoadSurfaceEvent + "}"
                    + " normalEcoHint=" + lastNormalEcoDriveMode
                    + " direct={" + directProbes + "}"
                    + " normalized=" + normalized;
            long now = System.currentTimeMillis();
            if (!diagnosticState.equals(lastModeDiagnosticState)
                    || now - lastEnergyDriveModeLogMs > 60000) {
                lastModeDiagnosticState = diagnosticState;
                lastEnergyDriveModeLogMs = now;
                logger.info("[mode-diag] snapshot " + diagnosticState);
            }
            return normalized;
        } catch (Exception e) {
            logger.debug("energy-axis drive-mode read failed: " + e.getMessage());
        }
        return -1;
    }

    /** Named SDK getter first, then the same Energy property through the generic feature bus. */
    static int readRoadSurfaceMode(Object device) {
        Object named = BydDeviceHelper.callGetter(device, "getRoadSurfaceMode");
        if (named instanceof Number) return ((Number) named).intValue();
        int generic = BydDeviceHelper.getIntValue(BydDeviceHelper.callGetProbing(
                device, BydFeatureIds.ENERGY_ROAD_SURFACE_MODE, true));
        return generic != Integer.MIN_VALUE ? generic : -1;
    }

    /** Target operation-mode preference used to distinguish Normal from Eco. */
    static int readTargetDrivingMode(Object device) {
        int target = BydDeviceHelper.getIntValue(BydDeviceHelper.callGetProbing(
                device, BydFeatureIds.SETTING_TARGET_DRIVING_MODE, true));
        if (target >= 1 && target <= 5) return target;
        target = BydDeviceHelper.getIntValue(BydDeviceHelper.callGetProbing(
                device, BydFeatureIds.SETTING_TARGET_DRIVING_MODE_ALT, true));
        return target >= 1 && target <= 5 ? target : -1;
    }

    void resetDriveModeDiagnosticProbes() {
        synchronized (driveModeDiagnosticProbeLock) {
            lastDriveModeDiagnosticProbeAtMs = 0L;
            lastDriveModeDiagnosticProbeState = "not-sampled";
        }
    }

    /**
     * Read-only candidate-property dump for the Normal/Eco ambiguity. The one-second cache keeps
     * the fast automation poll from multiplying HAL traffic; the enclosing snapshot logs only when
     * one of these values changes (plus its existing one-minute heartbeat).
     */
    private String readDriveModeDiagnosticProbes() {
        long now = SystemClock.elapsedRealtime();
        synchronized (driveModeDiagnosticProbeLock) {
            if (lastDriveModeDiagnosticProbeAtMs > 0L
                    && now >= lastDriveModeDiagnosticProbeAtMs
                    && now - lastDriveModeDiagnosticProbeAtMs
                    < DRIVE_MODE_DIAGNOSTIC_PROBE_INTERVAL_MS) {
                return lastDriveModeDiagnosticProbeState;
            }
            lastDriveModeDiagnosticProbeState =
                    driveModeDiagnosticProbeState(energyDevice, settingDevice);
            lastDriveModeDiagnosticProbeAtMs = now;
            return lastDriveModeDiagnosticProbeState;
        }
    }

    static String driveModeDiagnosticProbeState(Object energy, Object setting) {
        return diagnosticFeature(
                        "energy.operation", energy, DIAG_ENERGY_OPERATION_MODE)
                + "," + diagnosticFeature(
                        "energy.operation2", energy, DIAG_ENERGY_OPERATION_MODE_SECONDARY)
                + "," + diagnosticFeature(
                        "energy.operationEv", energy, DIAG_ENERGY_OPERATION_MODE_EV)
                + "," + diagnosticFeature(
                        "setting.target", setting, BydFeatureIds.SETTING_TARGET_DRIVING_MODE)
                + "," + diagnosticFeature(
                        "setting.targetLegacy",
                        setting,
                        DIAG_SETTING_TARGET_DRIVING_MODE_LEGACY)
                + "," + diagnosticFeature(
                        "setting.targetAlt",
                        setting,
                        BydFeatureIds.SETTING_TARGET_DRIVING_MODE_ALT);
    }

    private static String diagnosticFeature(String name, Object device, int featureId) {
        int value = BydDeviceHelper.getIntValue(
                BydDeviceHelper.callGet(device, featureId, Integer.TYPE));
        return name + "[0x" + Integer.toHexString(featureId) + "]="
                + diagnosticValue(value);
    }

    /** Raw operation, road surface, and target mode -> app config mode. */
    static int driveModeFromEnergyAxis(
            int rawOperationMode, int roadSurfaceMode, int targetDrivingMode) {
        if (roadSurfaceMode == 2 || rawOperationMode == 4) return 4;
        switch (rawOperationMode) {
            case 1: return targetDrivingMode == 3 ? 1 : 2; // NORMAL or ECO
            case 2: return 3; // SPORT
            case 3: return 1; // NORMAL
            default: return -1;
        }
    }

    /**
     * The operation callback uses the public setter axis and disambiguates the getter's raw value 1.
     */
    static int driveModeFromEnergyAxis(
            int rawOperationMode,
            int roadSurfaceMode,
            int targetDrivingMode,
            int operationModeEvent) {
        if (rawOperationMode == 1
                && (operationModeEvent == 1 || operationModeEvent == 3)) {
            targetDrivingMode = operationModeEvent;
        }
        return driveModeFromEnergyAxis(rawOperationMode, roadSurfaceMode, targetDrivingMode);
    }

    /** Apply the last confirmed base-mode command only when every live Normal/Eco signal is mute. */
    static int driveModeFromEnergyAxis(
            int rawOperationMode,
            int roadSurfaceMode,
            int targetDrivingMode,
            int operationModeEvent,
            int normalEcoHint) {
        int mode = driveModeFromEnergyAxis(
                rawOperationMode, roadSurfaceMode, targetDrivingMode, operationModeEvent);
        return mode == 2
                && rawOperationMode == 1
                && roadSurfaceMode != 2
                && targetDrivingMode < 1
                && operationModeEvent < 1
                && normalEcoHint == 1 ? 1 : mode;
    }

    /**
     * Uncached raw read of the setting-device drive-config axis, for the post-write diagnostic.
     * Returns the value VERBATIM (no 1..4 filtering) so the log can distinguish an out-of-range
     * answer from an absent getter; {@link Integer#MIN_VALUE} means "no answer at all".
     *
     * <p>Must NOT consult {@code lastCommandedDriveMode} the way {@link #getDriveConfigMode()}
     * does — reading our own cache back would confirm every write unconditionally.
     */
    private int readDriveConfigRaw() {
        if (settingDevice == null) return Integer.MIN_VALUE;
        try {
            Object r = BydDeviceHelper.callGetter(settingDevice, "getDriveConfig");
            if (r instanceof Number) return ((Number) r).intValue();
        } catch (Exception e) {
            logger.debug("readDriveConfigRaw failed: " + e.getMessage());
        }
        return Integer.MIN_VALUE;
    }

      /** Resume only rollback work durably owned by the daemon process class. */
      void reconcilePersistedDaemonEnergyState() {
          final long ticket;
          synchronized (daemonEnergyReconcileLock) {
              if (!daemonEnergyReconciliationEnabled) return;
              ticket = ++daemonEnergyReconcileTicket;
              daemonEnergyReconcileFailureCount = 0;
              if (daemonEnergyReconcileFuture != null) {
                  daemonEnergyReconcileFuture.cancel(false);
                  daemonEnergyReconcileFuture = null;
              }
          }
          reconcilePersistedDaemonEnergyState(ticket, 0);
      }

      void rearmPersistedDaemonEnergyReconciliation() {
          final long ticket;
          final int attempt;
          synchronized (daemonEnergyReconcileLock) {
              if (!daemonEnergyReconciliationEnabled) return;
              ticket = ++daemonEnergyReconcileTicket;
              attempt = ++daemonEnergyReconcileFailureCount;
              if (daemonEnergyReconcileFuture != null) {
                  daemonEnergyReconcileFuture.cancel(false);
                  daemonEnergyReconcileFuture = null;
              }
          }
          schedulePersistedDaemonEnergyReconciliation(ticket, attempt);
      }

      void notePersistedDaemonEnergyReconciliationProgress() {
          synchronized (daemonEnergyReconcileLock) {
              daemonEnergyReconcileFailureCount = 0;
          }
      }

      void reconcilePersistedDaemonEnergyState(long ticket, int attempt) {
          synchronized (daemonEnergyReconcileLock) {
              if (!daemonEnergyReconciliationEnabled
                      || ticket != daemonEnergyReconcileTicket || context == null) {
                  return;
              }
              daemonEnergyReconcileFailureCount =
                      Math.max(daemonEnergyReconcileFailureCount, attempt);
          }
          try {
              VehicleActuatorBridge.PublishedEnergyRead read =
                      VehicleActuatorBridge.readPublishedEnergyState(context);
              VehicleActuatorBridge.PublishedEnergyRequest marker = read.request;
              boolean retry = false;
              synchronized (daemonEnergyReconcileLock) {
                  if (!daemonEnergyReconciliationEnabled
                          || ticket != daemonEnergyReconcileTicket) {
                      return;
                  }
                  if (read.status == VehicleActuatorBridge.EnergyReadStatus.VALID
                          && marker != null) {
                      if (marker.cancelled
                              && marker.rollbackPending
                              && marker.rollbackOwner
                              == VehicleActuatorBridge.ENERGY_ACTUATOR_DAEMON
                              && marker.compensationAttempts
                              < VehicleActuatorBridge.MAX_ENERGY_COMPENSATION_ATTEMPTS) {
                          retry = !energySetterLane.reconcileCancellation(marker);
                      } else if (!marker.cancelled && !marker.pending) {
                          retry = !energySetterLane.reconcileDesired(marker);
                      }
                  } else {
                      retry = read.status
                              != VehicleActuatorBridge.EnergyReadStatus.VALID
                              && read.status
                              != VehicleActuatorBridge.EnergyReadStatus.MISSING;
                  }
              }
              if (retry) {
                  schedulePersistedDaemonEnergyReconciliation(ticket, attempt + 1);
              }
          } catch (Throwable failed) {
              logger.warn("daemon energy rollback reconciliation failed: "
                      + failed.getMessage());
              schedulePersistedDaemonEnergyReconciliation(ticket, attempt + 1);
          }
      }

      private void schedulePersistedDaemonEnergyReconciliation(
              long ticket, int attempt) {
          if (attempt > DAEMON_ENERGY_RECONCILE_MAX_ATTEMPTS) {
              logger.warn("daemon energy rollback reconciliation exhausted after "
                      + Math.max(0, attempt - 1) + " retries");
              return;
          }
          long shift = Math.min(4, Math.max(0, attempt - 1));
          long delay = Math.min(
                  DAEMON_ENERGY_RECONCILE_MAX_DELAY_MS,
                  DAEMON_ENERGY_RECONCILE_BASE_DELAY_MS << shift);
          synchronized (daemonEnergyReconcileLock) {
              if (!daemonEnergyReconciliationEnabled
                      || ticket != daemonEnergyReconcileTicket || context == null) {
                  return;
              }
              if (daemonEnergyReconcileExecutor == null
                      || daemonEnergyReconcileExecutor.isShutdown()) {
                  daemonEnergyReconcileExecutor =
                          new java.util.concurrent.ScheduledThreadPoolExecutor(
                                  1,
                                  runnable -> {
                                      Thread worker =
                                              new Thread(
                                                      runnable,
                                                      "DaemonEnergyReconcile");
                                      worker.setDaemon(true);
                                      return worker;
                                  },
                                  new java.util.concurrent.ThreadPoolExecutor.AbortPolicy());
                  daemonEnergyReconcileExecutor.setRemoveOnCancelPolicy(true);
              }
              if (daemonEnergyReconcileFuture != null) {
                  daemonEnergyReconcileFuture.cancel(false);
              }
              try {
                  daemonEnergyReconcileFuture =
                          daemonEnergyReconcileExecutor.schedule(
                                  () -> {
                                      synchronized (daemonEnergyReconcileLock) {
                                          if (!daemonEnergyReconciliationEnabled
                                                  || ticket != daemonEnergyReconcileTicket) {
                                              return;
                                          }
                                          daemonEnergyReconcileFuture = null;
                                      }
                                      reconcilePersistedDaemonEnergyState(
                                              ticket, attempt);
                                  },
                                  delay,
                                  java.util.concurrent.TimeUnit.MILLISECONDS);
              } catch (Throwable unavailable) {
                  daemonEnergyReconcileFuture = null;
                  logger.warn("could not schedule daemon energy reconciliation: "
                          + unavailable.getMessage());
              }
          }
      }

      void cancelPersistedDaemonEnergyReconciliation(boolean shutdown) {
          synchronized (daemonEnergyReconcileLock) {
              daemonEnergyReconciliationEnabled = !shutdown;
              daemonEnergyReconcileTicket++;
              if (daemonEnergyReconcileFuture != null) {
                  daemonEnergyReconcileFuture.cancel(false);
                  daemonEnergyReconcileFuture = null;
              }
              if (shutdown && daemonEnergyReconcileExecutor != null) {
                  daemonEnergyReconcileExecutor.shutdownNow();
                  daemonEnergyReconcileExecutor = null;
              }
          }
      }

    /**
     * Energy/powertrain preference: EV vs HEV. Write the runtime-resolved ENERGY_MODE_SET feature
     * directly and verify the OEM ENERGY_MODE_INSTRUMENT axis through {@code getEnergyMode()}.
     *
     * <p><b>Value guard:</b> {@code 0 = ENERGY_MODE_STOP} is refused — it is not a
     * powertrain preference and commanding it could stop the drivetrain. Only the field-validated
     * EV(1) and HEV(3) values are accepted as user commands. Other valid SDK values remain
     * readable and may be restored internally as cancellation rollback targets.
     */
    public boolean setEnergyMode(int mode) {
        if (mode != ENERGY_MODE_EV && mode != ENERGY_MODE_HEV) {
            logger.warn("setEnergyMode: refusing unproven user mode " + mode
                    + " (valid: 1=EV, 3=HEV)");
            return false;
        }
        if (VehicleActuatorBridge.hasDiLink5RequestScope()) {
            return setEnergyModeDirectVerified(mode);
        }

        // Claim a process-wide monotonic token at ingress, before any device lookup can block.
        // elapsedRealtimeNanos survives daemon process restarts within the same boot, so the app
        // process can reject a delayed shell launch even when either side was recreated.
        final long proposedGeneration = nextEnergyRequestGeneration();
        VehicleActuatorBridge.PublishedEnergyRequest reservation =
                VehicleActuatorBridge.reserveEnergyRequest(
                        context, mode, proposedGeneration);
        if (reservation == null) {
            logger.warn("setEnergyMode(" + mode
                    + ") aborted: global generation reservation failed");
            return false;
        }
        final long generation = reservation.generation;
        lastEnergyRequestGeneration.accumulateAndGet(generation, Math::max);
        final EnergyRequest request = new EnergyRequest(generation, mode);
        EnergyRequest published = energyModeCurrent.updateAndGet(previous ->
                previous == null || request.generation > previous.generation ? request : previous);
        if (published != request) {
            cancelEnergyRequest(request, "superseded at ingress");
            logger.info("setEnergyMode(" + mode + ") generation=" + generation
                    + " superseded at ingress");
            return false;
        }
        synchronized (energyModeWriteLock) {
            if (!isDaemonEnergyRequestCurrent(request)) {
                cancelEnergyRequest(request, "superseded before latest-state publication");
                logger.info("setEnergyMode(" + mode + ") generation=" + generation
                        + " superseded before latest-state publication");
                return false;
            }

            // reserveEnergyRequest already commits and confirms the app-visible marker. Publishing
            // it again races the service: once the service records BEGIN metadata, the original
            // desired-only payload is correctly no longer an exact match.
            final boolean statePublished = true;
            if (!isDaemonEnergyRequestCurrent(request)) {
                cancelEnergyRequest(request, "superseded during latest-state publication");
                logger.info("setEnergyMode(" + mode + ") generation=" + generation
                        + " superseded during latest-state publication");
                return false;
            }

            // Run the OEM-compatible shell app_process path first. It initializes the Energy
            // singleton, validates this generation and physically verifies the axis before exit.
            boolean standaloneConfirmed = false;
            try {
                standaloneConfirmed =
                        VehicleActuatorBridge.dispatchStandaloneEnergyMode(
                                context, mode, generation);
            } catch (Throwable t) {
                logger.warn("setEnergyMode standalone app-process failed: " + t.getMessage());
            }
            if (Thread.currentThread().isInterrupted()) {
                cancelEnergyRequest(request, "interrupted during standalone app-process");
                return false;
            }
            if (!isDaemonEnergyRequestCurrent(request)) {
                cancelEnergyRequest(request, "superseded during standalone app-process");
                return false;
            }

            boolean applied = standaloneConfirmed || awaitEnergyMode(
                    request, ENERGY_LOCAL_APPLY_TIMEOUT_MS, energyDevice);

            // Retain the isolated foreground service as the first fallback for firmware that
            // accepts the same package-context call only from an Android component process.
            boolean appLaunched = false;
            if (!applied) {
                try {
                    appLaunched =
                            VehicleActuatorBridge.dispatchEnergyMode(context, mode, generation);
                } catch (Throwable t) {
                    logger.warn("setEnergyMode app-process launch failed: " + t.getMessage());
                }
                if (Thread.currentThread().isInterrupted()) {
                    cancelEnergyRequest(request, "interrupted during app-process launch");
                    logger.info("setEnergyMode(" + mode + ") generation=" + generation
                            + " canceled during app-process launch");
                    return false;
                }
                if (!isDaemonEnergyRequestCurrent(request)) {
                    cancelEnergyRequest(request, "superseded during app-process launch");
                    logger.info("setEnergyMode(" + mode + ") generation=" + generation
                            + " superseded during app-process launch");
                    return false;
                }
                applied = awaitEnergyMode(
                        request, ENERGY_APP_APPLY_TIMEOUT_MS, energyDevice);
            }
            boolean localAccepted = false;
            if (Thread.currentThread().isInterrupted() || request.cancelled) {
                cancelEnergyRequest(request, "interrupted during app-process verification");
                return false;
            }
            if (!isDaemonEnergyRequestCurrent(request)) {
                cancelEnergyRequest(request, "superseded during app-process verification");
                return false;
            }
            if (!applied && isDaemonEnergyRequestCurrent(request)) {
                VehicleActuatorBridge.PublishedEnergyRead ownerRead =
                        VehicleActuatorBridge.readPublishedEnergyState(context);
                VehicleActuatorBridge.PublishedEnergyRequest marker = ownerRead.request;
                if (ownerRead.status != VehicleActuatorBridge.EnergyReadStatus.VALID
                        || !VehicleActuatorBridge.isEnergyActuatorOwnershipAvailable(
                                marker, VehicleActuatorBridge.ENERGY_ACTUATOR_DAEMON)) {
                    logger.info("setEnergyMode(" + mode + ") generation=" + generation
                            + " daemon fallback skipped: ownership status=" + ownerRead.status
                            + " started=" + (marker != null && marker.actuationStarted)
                            + " owner=" + (marker == null
                            ? VehicleActuatorBridge.ENERGY_ACTUATOR_NONE
                            : marker.rollbackOwner));
                } else {
                    // The daemon may write only while the generation is unclaimed or already
                    // daemon-owned. Transferring an app-owned generation would race its rollback.
                    long deviceResolutionSequence =
                            energyDeviceResolutionSequence.incrementAndGet();
                    Object device = freshEnergyDevice();
                    if (Thread.currentThread().isInterrupted()) {
                        cancelEnergyRequest(request, "interrupted during daemon device lookup");
                        return false;
                    }
                    if (!isDaemonEnergyRequestCurrent(request)) {
                        cancelEnergyRequest(request, "superseded during daemon device lookup");
                        return false;
                    }
                    EnergySetterOutcome setterOutcome = invokeOptionalModeSetterBounded(
                            request, device, "setEnergyMode", mode,
                            "energy/powertrain mode (" + energyModeName(mode) + ")",
                            deviceResolutionSequence);
                    localAccepted = setterOutcome.accepted;
                    // If interruption raced a setter that had already begun, tombstone this
                    // generation. The fixed lane may finish the Binder call, but it must not retain
                    // retries for a command whose caller canceled.
                    if (Thread.currentThread().isInterrupted() || request.cancelled) {
                        cancelEnergyRequest(request, "interrupted during daemon setter");
                        return false;
                    }
                    if (!isDaemonEnergyRequestCurrent(request)) {
                        cancelEnergyRequest(request, "superseded during daemon setter");
                        return false;
                    }
                    // Verify through the same handle that received the fallback write. During
                    // Binder recovery the cached field can be stale while this fresh handle works.
                    // A timed-out setter transfers verification to the fixed lane.
                    if (!setterOutcome.verificationHandedOff) {
                        applied = awaitEnergyMode(
                                request, ENERGY_LOCAL_APPLY_TIMEOUT_MS, device);
                    }
                }
            }
            if (Thread.currentThread().isInterrupted() || request.cancelled) {
                cancelEnergyRequest(request, "after daemon verification");
                return false;
            }
            if (!isDaemonEnergyRequestCurrent(request)) {
                cancelEnergyRequest(request, "superseded after daemon verification");
                return false;
            }

            logger.info("setEnergyMode(" + mode + "=" + energyModeName(mode) + ") generation="
                    + generation + " statePublished=" + statePublished
                    + " standaloneConfirmed=" + standaloneConfirmed
                    + " appLaunched=" + appLaunched
                    + " localAccepted=" + localAccepted + " applied=" + applied);
            // A launch or setter return is not success: this HAL is known to accept ignored writes.
            // Report only generation-aware confirmation of the selected OEM preference.
            return applied;
        }
    }

    /**
     * Invalidate a request both in this process and in the boot-scoped app-service marker.
     * Thread interruption is temporarily cleared only so the bounded marker lane can accept and
     * confirm the tombstone; the exact interrupted status is restored before returning.
     */
    private void cancelEnergyRequest(EnergyRequest request, String stage) {
        if (request == null) return;
        request.cancelled = true;
        energySetterLane.cancelThrough(request.generation);
        boolean restoreInterrupt = Thread.interrupted();
        try {
            boolean markerCancelled =
                    VehicleActuatorBridge.cancelPublishedEnergyRequest(
                            context, request.generation);
            if (!markerCancelled) {
                logger.warn("setEnergyMode(" + request.mode + ") generation="
                        + request.generation + " cancellation at " + stage
                        + " was not synchronously confirmed");
            }
            VehicleActuatorBridge.PublishedEnergyRead read =
                    VehicleActuatorBridge.readPublishedEnergyState(context);
            if (read.status == VehicleActuatorBridge.EnergyReadStatus.VALID
                    && read.request != null
                    && read.request.cancelled
                    && read.request.generation == request.generation) {
                energySetterLane.reconcileCancellation(read.request);
            }
        } finally {
            if (restoreInterrupt) Thread.currentThread().interrupt();
        }
    }

    /**
     * Reconcile process-local ordering with the boot-scoped marker. A daemon left over from an
     * earlier automation process can never use its local reference as authority.
     */
    private boolean isDaemonEnergyRequestCurrent(EnergyRequest request) {
        if (request == null || request.cancelled
                || energyModeCurrent.get() != request) {
            return false;
        }
        VehicleActuatorBridge.PublishedEnergyRead read =
                VehicleActuatorBridge.readPublishedEnergyState(context);
        VehicleActuatorBridge.PublishedEnergyRequest marker = read.request;
        if (read.status != VehicleActuatorBridge.EnergyReadStatus.VALID
                || marker == null) {
            return false;
        }
        if (marker.cancelled) {
            if (marker.generation == request.generation) request.cancelled = true;
            return false;
        }
        if (marker.pending) return false;
        if (marker.generation > request.generation) {
            adoptAuthoritativeEnergyRequest(marker);
            return false;
        }
        return marker.generation == request.generation
                && marker.mode == request.mode
                && energyModeCurrent.get() == request
                && !request.cancelled;
    }

    EnergyRequest adoptAuthoritativeEnergyRequest(
            VehicleActuatorBridge.PublishedEnergyRequest marker) {
        if (marker == null || marker.cancelled || marker.pending
                || marker.mode < 1 || marker.mode > ENERGY_MODE_KEEP) {
            return null;
        }
        lastEnergyRequestGeneration.accumulateAndGet(marker.generation, Math::max);
        while (true) {
            EnergyRequest current = energyModeCurrent.get();
            if (current != null && current.generation >= marker.generation) return current;
            EnergyRequest adopted = new EnergyRequest(marker.generation, marker.mode);
            if (energyModeCurrent.compareAndSet(current, adopted)) return adopted;
        }
    }

    static java.util.concurrent.ExecutorService newEnergyHalExecutor(String threadName) {
        return new java.util.concurrent.ThreadPoolExecutor(
                1, 1, 0L, java.util.concurrent.TimeUnit.MILLISECONDS,
                new java.util.concurrent.ArrayBlockingQueue<>(1),
                runnable -> {
                    Thread worker = new Thread(runnable, threadName);
                    worker.setDaemon(true);
                    return worker;
                },
                new java.util.concurrent.ThreadPoolExecutor.AbortPolicy());
    }

    private long nextEnergyRequestGeneration() {
        final long clock = SystemClock.elapsedRealtimeNanos();
        return lastEnergyRequestGeneration.updateAndGet(
                previous -> Math.max(clock, previous == Long.MAX_VALUE ? previous : previous + 1L));
    }

    /**
     * A freshly-resolved {@code BYDAutoEnergyDevice} handle for a one-shot write, falling back to
     * the one cached at {@link #init} when re-resolution fails.
     *
     * <p>Returned as a LOCAL only — {@link #energyDevice} is deliberately not reassigned. The
     * listener bookkeeping in {@code registerAllListeners} is keyed by handle identity, so
     * swapping the field to a new instance would make it look unregistered and stack a duplicate
     * HAL callback on the next init.
     *
     * <p>A handle that is genuinely NEW (not the process singleton) has never been through
     * {@code init}'s activation step, and on a trim whose HAL requires enabling before it honours
     * commands an un-activated handle accepts the write and ignores it — reproducing the exact
     * symptom this path exists to diagnose. So activate any new instance before returning it;
     * {@code enableDevice} is advisory and its result is deliberately ignored, matching
     * {@code initDevice}. When {@code getInstance} hands back the cached singleton this is skipped
     * entirely, so the common case costs nothing.
     */
    Object freshEnergyDevice() {
        return callEnergyHalBounded(
                ENERGY_DEVICE_LOOKUP_EXECUTOR,
                this::freshEnergyDeviceDirect,
                ENERGY_DEVICE_LOOKUP_TIMEOUT_MS,
                energyDevice,
                ENERGY_LOOKUP_STALLED,
                "energy device lookup/activation");
    }

    private Object freshEnergyDeviceDirect() {
        try {
            Object d = BydDeviceHelper.getDevice(
                    "android.hardware.bydauto.energy.BYDAutoEnergyDevice", context);
            if (d != null && d != energyDevice) {
                try {
                    BydManagerChannel.enableDevice(context, d, "Energy");
                } catch (Throwable t) {
                    logger.debug("freshEnergyDevice activation threw: " + t.getMessage());
                }
                return d;
            }
            if (d != null) return d;
        } catch (Throwable t) {
            logger.debug("freshEnergyDevice failed, using cached handle: " + t.getMessage());
        }
        return energyDevice;
    }

    /** Direct Energy write followed by physical axis readback. */
    private boolean setEnergyModeDirectVerified(int mode) {
        boolean scopedDiLink5 = VehicleActuatorBridge.hasDiLink5RequestScope();
        Object device = scopedDiLink5
                ? freshEnergyDeviceDirect() : freshEnergyDevice();
        if (device == null) return false;
        if (scopedDiLink5 && VehicleActuatorBridge.isDiLink5RequestExpired()) {
            return false;
        }

        int seen = readEnergyModeRawOn(device, ENERGY_READ_TIMEOUT_MS);
        if (scopedDiLink5 && VehicleActuatorBridge.isDiLink5RequestExpired()) {
            return false;
        }
        if (seen == mode) {
            logger.info("setEnergyMode(" + mode + "=" + energyModeName(mode)
                    + ") direct path: axis already at target");
            return true;
        }

        boolean accepted;
        if (isDiLink5Vehicle()) {
            Integer result = scopedDiLink5
                    ? Integer.valueOf(
                            VehicleActuatorBridge.writeEnergyModeRaw(device, mode))
                    : callEnergyHalBounded(
                            ENERGY_DIRECT_SET_EXECUTOR,
                            () -> Integer.valueOf(
                                    VehicleActuatorBridge.writeEnergyModeRaw(
                                            device, mode)),
                            ENERGY_SETTER_TIMEOUT_MS,
                            Integer.valueOf(Integer.MIN_VALUE),
                            ENERGY_DIRECT_SET_STALLED,
                            "direct raw energy-mode setter");
            logger.info("setEnergyModeRaw mode=" + mode
                    + " feature=" + BydFeatureIds.ENERGY_MODE_SET
                    + " raw=" + VehicleActuatorBridge.rawEnergyModeValue(mode)
                    + " return=" + result);
            accepted = result != null && result.intValue() >= 0;
        } else {
            Boolean result = callEnergyHalBounded(
                    ENERGY_DIRECT_SET_EXECUTOR,
                    () -> Boolean.valueOf(
                            invokeModeSetterForReadback(
                                    device, "setEnergyMode", mode)),
                    ENERGY_SETTER_TIMEOUT_MS,
                    Boolean.FALSE,
                    ENERGY_DIRECT_SET_STALLED,
                    "direct energy-mode setter");
            accepted = Boolean.TRUE.equals(result);
        }
        if (!accepted || Thread.currentThread().isInterrupted()) {
            return false;
        }

        long deadline = SystemClock.elapsedRealtime() + ENERGY_APP_APPLY_TIMEOUT_MS;
        do {
            if (scopedDiLink5 && VehicleActuatorBridge.isDiLink5RequestExpired()) {
                return false;
            }
            seen = readEnergyModeRawOn(
                    device,
                    Math.min(ENERGY_READ_TIMEOUT_MS,
                            Math.max(1L, deadline - SystemClock.elapsedRealtime())));
            if (scopedDiLink5 && VehicleActuatorBridge.isDiLink5RequestExpired()) {
                return false;
            }
            if (seen == mode) {
                logger.info("setEnergyMode(" + mode + "=" + energyModeName(mode)
                        + ") direct path confirmed");
                return true;
            }
            long remaining = deadline - SystemClock.elapsedRealtime();
            if (remaining <= 0L) break;
            try {
                Thread.sleep(Math.min(ENERGY_APPLY_POLL_MS, remaining));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return false;
            }
        } while (SystemClock.elapsedRealtime() < deadline);

        logger.warn("setEnergyMode(" + mode + "=" + energyModeName(mode)
                + ") direct setter was accepted but axis remained " + energyModeName(seen));
        return false;
    }

    /** Named Energy setter retained for drive/operation mode. */
    boolean invokeModeSetterForReadback(
            Object device, String methodName, int mode) {
        if (device == null) return false;
        try {
            Method setter = device.getClass().getMethod(methodName, int.class);
            Object result = setter.invoke(device, mode);
            logger.info(methodName + "(" + mode + ") return=" + result);
            return true;
        } catch (NoSuchMethodException absent) {
            logger.warn(methodName + "(int) is absent on " + device.getClass().getName());
        } catch (Throwable failed) {
            Throwable cause = failed instanceof java.lang.reflect.InvocationTargetException
                    && failed.getCause() != null ? failed.getCause() : failed;
            logger.warn(methodName + "(" + mode + ") invoke failed: "
                    + cause.getClass().getSimpleName() + ": " + cause.getMessage());
        }
        return false;
    }

    /**
     * Wait for the real energy axis to reach this request's mode. The request identity check makes
     * the readback an acknowledgement of the current generation rather than a stale earlier write.
     */
    private boolean awaitEnergyMode(EnergyRequest request, long timeoutMs, Object device) {
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        int seen = BydVehicleData.UNAVAILABLE;
        while (isDaemonEnergyRequestCurrent(request)) {
            long remaining = deadline - SystemClock.elapsedRealtime();
            if (remaining <= 0L) break;
            seen = readEnergyModeRawOn(
                    device, Math.min(ENERGY_READ_TIMEOUT_MS, remaining));
            if (!isDaemonEnergyRequestCurrent(request)) return false;
            if (seen == request.mode) {
                boolean committed = VehicleActuatorBridge.completeEnergyActuation(
                        context, request.generation, request.mode);
                if (!committed) {
                    logger.warn("setEnergyMode(" + request.mode + ") generation="
                            + request.generation
                            + " reached target but durable completion was unavailable");
                }
                return committed;
            }
            remaining = deadline - SystemClock.elapsedRealtime();
            if (remaining <= 0L) break;
            try {
                Thread.sleep(Math.min(ENERGY_APPLY_POLL_MS, remaining));
            } catch (InterruptedException e) {
                cancelEnergyRequest(request, "physical verification wait");
                Thread.currentThread().interrupt();
                return false;
            }
        }
        logger.warn("setEnergyMode(" + request.mode + ") generation=" + request.generation
                + " did not reach target; axis=" + energyModeName(seen));
        return false;
    }

    /** Uncached OEM selector readback. */
    private int readEnergyModeRawOn(Object device, long timeoutMs) {
        if (device == null) return BydVehicleData.UNAVAILABLE;
        Integer result = callEnergyHalBounded(
                ENERGY_READ_EXECUTOR,
                () -> readEnergyModeRawOnDirect(device),
                timeoutMs,
                Integer.valueOf(BydVehicleData.UNAVAILABLE),
                ENERGY_READ_STALLED,
                "energy-mode readback");
        return result != null ? result.intValue() : BydVehicleData.UNAVAILABLE;
    }

    private int readEnergyModeRawOnDirect(Object device) {
        if (!isDiLink5Vehicle()) {
            int selected = VehicleActuatorBridge.energyModeForMandatoryElectricState(
                    VehicleActuatorBridge.readMandatoryElectricState(device));
            if (selected > 0) return selected;
        }
        try {
            Object result = BydDeviceHelper.callGetter(device, "getEnergyMode");
            if (result instanceof Number) return ((Number) result).intValue();
        } catch (Exception e) {
            logger.debug("readEnergyModeRawOn failed: " + e.getMessage());
        }
        return BydVehicleData.UNAVAILABLE;
    }

    private EnergySetterOutcome invokeOptionalModeSetterBounded(
            EnergyRequest request,
            Object device,
            String methodName,
            int value,
            String label,
            long deviceResolutionSequence) {
        if (request.cancelled || Thread.currentThread().isInterrupted()) {
            cancelEnergyRequest(request, "before daemon setter submission");
            return new EnergySetterOutcome(false, false);
        }
        EnergySetterTask task =
                energySetterLane.submit(
                        request,
                        device,
                        methodName,
                        value,
                        label,
                        deviceResolutionSequence);
        Boolean result = task.await(ENERGY_SETTER_TIMEOUT_MS);
        if (Thread.currentThread().isInterrupted()) {
            energySetterLane.cancel(task);
            return new EnergySetterOutcome(false, false);
        }
        if (result == null) {
            logger.warn(methodName + "(" + value + ") exceeded "
                    + ENERGY_SETTER_TIMEOUT_MS
                    + "ms; fixed setter lane retains only the latest corrective request");
        }
        return new EnergySetterOutcome(
                Boolean.TRUE.equals(result),
                result == null && task.callerTimedOut());
    }

    boolean isDaemonSetterTaskCurrent(EnergySetterTask task) {
        if (task == null) return false;
        VehicleActuatorBridge.PublishedEnergyRead read =
                VehicleActuatorBridge.readPublishedEnergyState(context);
        VehicleActuatorBridge.PublishedEnergyRequest marker = read.request;
        if (read.status != VehicleActuatorBridge.EnergyReadStatus.VALID
                || marker == null) {
            return false;
        }
        if (task.compensation) {
            return marker.cancelled
                    && marker.rollbackPending
                    && marker.generation == task.request.generation
                    && marker.rollbackMode == task.value
                    && marker.rollbackOwner
                    == VehicleActuatorBridge.ENERGY_ACTUATOR_DAEMON;
        }
        if (marker.cancelled || marker.pending) return false;
        if (!VehicleActuatorBridge.isEnergyActuatorOwnershipAvailable(
                marker, VehicleActuatorBridge.ENERGY_ACTUATOR_DAEMON)) {
            return false;
        }
        if (marker.generation > task.request.generation) {
            adoptAuthoritativeEnergyRequest(marker);
            return false;
        }
        return !task.request.cancelled
                && marker.generation == task.request.generation
                && marker.mode == task.value;
    }

    int readEnergyModeForSetterTask(
            EnergySetterTask task, long timeoutMs) {
        if (!isDaemonSetterTaskCurrent(task)) return BydVehicleData.UNAVAILABLE;
        int mode = readEnergyModeRawOn(task.device, timeoutMs);
        return isDaemonSetterTaskCurrent(task)
                ? mode : BydVehicleData.UNAVAILABLE;
    }

    boolean awaitEnergySetterTask(
            EnergySetterTask task, long timeoutMs) {
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        int seen = BydVehicleData.UNAVAILABLE;
        while (isDaemonSetterTaskCurrent(task)) {
            long remaining = deadline - SystemClock.elapsedRealtime();
            if (remaining <= 0L) break;
            seen = readEnergyModeForSetterTask(
                    task, Math.min(ENERGY_READ_TIMEOUT_MS, remaining));
            if (!isDaemonSetterTaskCurrent(task)) return false;
            if (seen == task.value) return true;
            remaining = deadline - SystemClock.elapsedRealtime();
            if (remaining <= 0L) break;
            try {
                Thread.sleep(Math.min(ENERGY_APPLY_POLL_MS, remaining));
            } catch (InterruptedException interrupted) {
                task.cancel();
                Thread.currentThread().interrupt();
                return false;
            }
        }
        logger.warn("setEnergyMode(" + task.value + ") generation="
                + task.request.generation + " did not reach target in daemon lane; axis="
                + energyModeName(seen));
        return false;
    }

    /**
     * Run one potentially blocking energy HAL call on a process-lifetime, one-thread lane.
     * Binder calls can ignore interruption; a permanently blocked call therefore strands at most
     * that lane. Later calls fail fast while it remains occupied, then resume once it unwinds,
     * instead of leaking another thread or blocking the automation worker beyond its deadline.
     */
    private <T> T callEnergyHalBounded(
            java.util.concurrent.ExecutorService executor,
            java.util.concurrent.Callable<T> task,
            long timeoutMs,
            T fallback,
            java.util.concurrent.atomic.AtomicBoolean stalled,
            String operation) {
        java.util.concurrent.ThreadPoolExecutor lane =
                (java.util.concurrent.ThreadPoolExecutor) executor;
        if (stalled.get()) {
            if (lane.getActiveCount() != 0) {
                logger.debug(operation + " skipped while its bounded HAL lane is stalled");
                return fallback;
            }
            stalled.set(false);
        }
        final java.util.concurrent.Future<T> call;
        try {
            call = executor.submit(task);
        } catch (Throwable unavailable) {
            logger.debug(operation + " skipped while its bounded HAL lane is occupied");
            return fallback;
        }
        try {
            T result = call.get(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS);
            stalled.set(false);
            return result;
        } catch (java.util.concurrent.TimeoutException timeout) {
            call.cancel(true);
            lane.remove((Runnable) call);
            if (stalled.compareAndSet(false, true)) {
                logger.warn(operation + " exceeded " + timeoutMs
                        + "ms; later calls fail fast until the HAL lane unwinds");
            }
        } catch (InterruptedException interrupted) {
            call.cancel(true);
            lane.remove((Runnable) call);
            Thread.currentThread().interrupt();
        } catch (Throwable failed) {
            call.cancel(true);
            lane.remove((Runnable) call);
            stalled.set(false);
            logger.warn(operation + " failed: " + failed.getMessage());
        }
        return fallback;
    }

    /** Stable lowercase word for an energy mode, or "unknown" — shared by telemetry and logs. */
    public static String energyModeName(int mode) {
        switch (mode) {
            case ENERGY_MODE_STOP:     return "stop";
            case ENERGY_MODE_EV:       return "ev";
            case ENERGY_MODE_FORCE_EV: return "force_ev";
            case ENERGY_MODE_HEV:      return "hev";
            case ENERGY_MODE_FUEL:     return "fuel";
            case ENERGY_MODE_KEEP:     return "keep";
            default:                   return "unknown";
        }
    }

    /**
     * Invoke an SDK setter by name, tolerating a firmware that dropped or renamed
     * it. {@code set{Operation,Energy}Mode} ARE real BYDAutoEnergyDevice methods
     * (confirmed in the OEM implementation), but reflecting by name lets a variant
     * that lacks them fail loudly instead of silently. Probes for the method and:
     * <ul>
     *   <li>if present — invokes it and honors the SDK 0=success convention
     *       (a non-zero return is the HAL rejecting the write, e.g. sigperm);</li>
     *   <li>if absent — logs at WARN (so an SDK name/shape mismatch surfaces
     *       loudly in production instead of a silent {@code false}) and returns
     *       false, letting the command router treat the SDK leg as no-path.</li>
     * </ul>
     */
    private boolean invokeOptionalModeSetter(Object device, String methodName, int value, String label) {
        if (device == null) {
            logger.warn(methodName + ": device unavailable — " + label + " cannot be set");
            return false;
        }
        Method m;
        try {
            m = device.getClass().getMethod(methodName, int.class);
        } catch (NoSuchMethodException nsme) {
            logger.warn(methodName + ": method not present on " + device.getClass().getSimpleName()
                + " — " + label + " has no local SDK write path on this build; route via cloud/CAN instead");
            return false;
        } catch (Exception e) {
            logger.warn(methodName + ": lookup failed: " + e.getMessage());
            return false;
        }
        try {
            if (VehicleActuatorBridge.isDiLink5RequestExpired()) return false;
            Object r = m.invoke(device, value);
            return isSdkWriteSuccess(device, r, methodName);
        } catch (Exception e) {
            logger.warn(methodName + "(" + value + ") failed: " + e.getMessage());
            return false;
        }
    }

    /**
     * Judge whether a BYD SDK named-setter result means success.
     *
     * <p>The SDK's setter methods return an int result code documented ONLY by
     * name — {@code <FAMILY>_COMMAND_SUCCESS} (e.g. {@code ENERGY_COMMAND_SUCCESS},
     * {@code SETTING_COMMAND_SUCCESS}) — whose NUMERIC value is NOT published in the
     * SDK docs and is NOT guaranteed to be 0. Sibling constants prove non-zero
     * success values exist on this platform (e.g. {@code CHARGING_SUCCESS=2},
     * {@code MALFUNCTION_OK=19}). So the old hardcoded {@code r == 0} test could
     * report FAILURE on a genuine success if the HAL's SUCCESS constant isn't 0 —
     * which, combined with the wrong enum values, is why drive/energy-mode writes
     * logged FAILED.
     *
     * <p>Resolution order (first that applies):
     * <ol>
     *   <li>Reflect the device class's {@code <FAMILY>_COMMAND_SUCCESS} field and
     *       compare the result to it — correct-by-construction, immune to whatever
     *       value BYD chose. The family prefix is derived from the device's simple
     *       class name (BYDAutoEnergyDevice → ENERGY, BYDAutoSettingDevice →
     *       SETTING).</li>
     *   <li>If that constant can't be resolved, fall back to {@code code >= 0} —
     *       the SAME non-inverting convention the proven-working generic write path
     *       ({@link BydDeviceHelper#sendSetCommand}) uses, whose documented failure
     *       code is a large negative ({@code -2147482648}). This never inverts a
     *       real success the way {@code == 0} can.</li>
     *   <li>A {@code Boolean} result maps true→success. A null/void result is
     *       treated as success (the call returned without throwing) — matching
     *       {@code sendSetCommandRaw}'s "non-null result, assume success".</li>
     * </ol>
     */
    boolean isSdkWriteSuccess(Object device, Object result, String methodName) {
        if (result instanceof Boolean) return (Boolean) result;
        if (!(result instanceof Integer)) {
            // void / null / unexpected type: the invoke didn't throw, so treat as
            // accepted (mirrors BydDeviceHelper.sendSetCommandRaw's assume-success).
            return true;
        }
        int code = (Integer) result;
        int success = resolveCommandSuccess(device.getClass());
        if (success != COMMAND_SUCCESS_UNKNOWN) {
            return code == success;
        }
        // No resolvable SUCCESS constant → use the working generic-path convention.
        return code >= 0;
    }

    /** Resolve and cache {@code <FAMILY>_COMMAND_SUCCESS} for a BYD device class,
     *  or {@link #COMMAND_SUCCESS_UNKNOWN} if none is exposed. */
    private int resolveCommandSuccess(Class<?> deviceClass) {
        Integer cached = COMMAND_SUCCESS_CACHE.get(deviceClass);
        if (cached != null) return cached;
        int resolved = COMMAND_SUCCESS_UNKNOWN;
        try {
            // BYDAutoEnergyDevice → "ENERGY"; BYDAutoSettingDevice → "SETTING".
            String simple = deviceClass.getSimpleName(); // e.g. BYDAutoEnergyDevice
            // Locale.ROOT: a Turkish default locale maps "Setting" to "SETTİNG" (dotted İ), missing
            // the field and silently degrading this judge to its >=0 fallback.
            String family = simple.replaceFirst("^BYDAuto", "").replaceFirst("Device$", "")
                    .toUpperCase(java.util.Locale.ROOT);
            java.lang.reflect.Field f = deviceClass.getField(family + "_COMMAND_SUCCESS");
            Object v = f.get(null);
            if (v instanceof Integer) resolved = (Integer) v;
        } catch (Throwable ignored) {
            // No such constant on this build — fall back to >= 0 (handled by caller).
        }
        COMMAND_SUCCESS_CACHE.put(deviceClass, resolved);
        if (resolved != COMMAND_SUCCESS_UNKNOWN) {
            logger.info("Resolved " + deviceClass.getSimpleName() + " COMMAND_SUCCESS=" + resolved);
        }
        return resolved;
    }

    /**
     * Energy recuperation / regen-braking strength (BYDAutoSettingDevice).
     *
     * <p>Takes a normalized user level 0..2 (0 = standard/low, 1 = high/large,
     * 2 = max) and converts it to the raw MCU value the HAL expects. Per the OEM
     * firmware's regen-level mapping: the SDK's
     * {@code setEnergyFeedback} wants MCU values {@code 2/3/4}, NOT {@code 0/1/2}.
     * The earlier mapping sent {@code standard=1} (below the valid MCU range — a
     * silent no-op) and {@code high=2} (which is the HAL's *standard* MCU value), so
     * "standard did nothing" and "high set standard" — exactly the observed bug.
     */
    public boolean setEnergyFeedback(int level) {
        if (settingDevice == null) {
            logger.warn("setEnergyFeedback: settingDevice unavailable");
            return false;
        }
        // Normalize the user level (0..2) then map to the MCU value: 0->2, 1->3, 2->4.
        int normalized = Math.max(0, Math.min(2, level));
        int mcuValue = normalized + 2;
        // Probe by name (like setSteerAssist) so an SDK rename of
        // "setEnergyFeedback" surfaces at WARN instead of silently returning
        // NOT_SUPPORTED for every regen_level command.
        Method m;
        try {
            m = settingDevice.getClass().getMethod("setEnergyFeedback", int.class);
        } catch (NoSuchMethodException nsme) {
            logger.warn("setEnergyFeedback: method not present on "
                + settingDevice.getClass().getSimpleName()
                + " — regen/energy-recuperation strength unsupported on this OEM build");
            return false;
        } catch (Exception e) {
            logger.warn("setEnergyFeedback lookup failed: " + e.getMessage());
            return false;
        }
        try {
            if (VehicleActuatorBridge.isDiLink5RequestExpired()) return false;
            Object r = m.invoke(settingDevice, mcuValue);
            return isSdkWriteSuccess(settingDevice, r, "setEnergyFeedback");
        } catch (Exception e) {
            logger.warn("setEnergyFeedback(level=" + level + " mcu=" + mcuValue + ") failed: " + e.getMessage());
            return false;
        }
    }

    /** Steering-assist weighting: comfort vs sport (BYDAutoSettingDevice). */
    public boolean setSteerAssist(int mode) {
        if (settingDevice == null) return false;
        // Method name must match the SDK exactly — the earlier target string
        // "setSteerAssist" (with the trailing 't') resolved to nothing, so every
        // steering-mode command silently failed as NOT_SUPPORTED. The real
        // BYDAutoSettingDevice method is `public int setSteerAssis(int value)`
        // (no trailing 't'). Probe the correct name first and fall back to the
        // with-'t' spelling in case a future SDK settles on the other stem, so a
        // genuine rename surfaces at WARN instead of returning false.
        Method m = null;
        try {
            m = settingDevice.getClass().getMethod("setSteerAssis", int.class);
        } catch (NoSuchMethodException nsme) {
            try {
                m = settingDevice.getClass().getMethod("setSteerAssist", int.class);
            } catch (NoSuchMethodException nsme2) {
                logger.warn("setSteerAssis: method not present on "
                    + settingDevice.getClass().getSimpleName()
                    + " — steering-assist weighting unsupported on this OEM build");
                return false;
            } catch (Exception e) {
                logger.warn("setSteerAssist lookup failed: " + e.getMessage());
                return false;
            }
        } catch (Exception e) {
            logger.warn("setSteerAssis lookup failed: " + e.getMessage());
            return false;
        }
        try {
            if (VehicleActuatorBridge.isDiLink5RequestExpired()) return false;
            Object r = m.invoke(settingDevice, mode);
            return isSdkWriteSuccess(settingDevice, r, "setSteerAssis");
        } catch (Exception e) {
            logger.warn("setSteerAssis(" + mode + ") failed: " + e.getMessage());
            return false;
        }
    }

    public boolean setNavigationActive(boolean active) {
        try {
            return BydDeviceHelper.sendSetCommand(instrumentDevice, BydFeatureIds.INSTRUMENT_NAVIGATION_ACTIVATED_SET, active ? 1 : 0);
        } catch (Exception e) {
            logger.debug("setNavigationActive failed: " + e.getMessage());
            return false;
        }
    }

    /**
     * Brake-pedal feel ("comfort" vs "sport"/"strong") via {@code
     * BYDAutoADASDevice.setBrakeFootSenseState(int)}. Value convention per the OEM
     * firmware: the app-level choice {@code 0 = comfort / 1 = sport} maps to HAL
     * values {@code comfort → 2}, {@code sport → 0}. This method takes the app-level
     * 0/1 and applies that mapping, so callers use the same 0=comfort/1=sport
     * convention the UI shows.
     *
     * <p>Probed by name on {@code adasDevice} (same device the SLW/ESP controls use)
     * so an SDK rename surfaces at WARN instead of silently no-opping. Returns false
     * when the ADAS device is unavailable or the write path threw.
     */
    public boolean setBrakeFootSense(int appLevel) {
        if (appLevel != 0 && appLevel != 1) return false;
        Object device = ensureAdasDevice();
        if (device == null) {
            logger.warn("setBrakeFootSense: adasDevice unavailable");
            return false;
        }
        // App-level 0=comfort/1=sport → HAL 2=comfort/0=sport (OEM firmware mapping).
        int mcuValue = (appLevel == 0) ? 2 : 0;
        Method m;
        try {
            m = device.getClass().getMethod("setBrakeFootSenseState", int.class);
        } catch (NoSuchMethodException nsme) {
            logger.warn("setBrakeFootSenseState: method not present on "
                + device.getClass().getSimpleName()
                + " — brake-feel control unsupported on this OEM build");
            return false;
        } catch (Exception e) {
            logger.warn("setBrakeFootSenseState lookup failed: " + e.getMessage());
            return false;
        }
        try {
            // Accept-on-no-throw (matches the OEM vehicle-control app's setBrakeAssistMode and
            // our ADAS-reflection contract) — do NOT gate on the SDK return, which can be a
            // benign non-zero/negative code the isSdkWriteSuccess helper reads as failure.
            if (VehicleActuatorBridge.isDiLink5RequestExpired()) return false;
            m.invoke(device, mcuValue);
            logger.info("setBrakeFootSenseState(app=" + appLevel + " mcu=" + mcuValue + ") invoked");
            return true;
        } catch (Exception e) {
            logger.warn("setBrakeFootSenseState(app=" + appLevel + " mcu=" + mcuValue + ") failed: " + e.getMessage());
            return false;
        }
    }

    // ── Drive-mode readbacks (for toggle/cycle + UI state) ────────────────────
    // These mirror the OEM firmware's own getters so a "toggle" flips the ACTUAL
    // current mode (including one set from the car's own menu), not a stale cache.
    // Each returns the APP-LEVEL value (matching the corresponding setter's input),
    // or a negative sentinel when unavailable so the caller can fall back gracefully.

    /**
     * Current brake-pedal feel as app-level {@code 0=comfort / 1=sport}, or -1 if
     * unavailable. Reads {@code BYDAutoADASDevice.getBrakeFootSenseState()} and applies
     * the OEM firmware's own mapping: HAL {@code 2 → comfort(0)}, anything else {@code
     * → sport(1)} (matching setBrakeFootSense's inverse comfort→2/sport→0).
     */
    public int getBrakeFootSense() {
        Object device = ensureAdasDevice();
        if (device == null) return -1;
        try {
            Method m = device.getClass().getMethod("getBrakeFootSenseState");
            Object r = m.invoke(device);
            if (!(r instanceof Number)) return -1;
            int hal = ((Number) r).intValue();
            if (hal == BydFeatureIds.SDK_NOT_AVAILABLE) return -1;
            // HAL 2 = comfort → app 0; anything else → sport (app 1). Mirrors the OEM.
            return (hal == 2) ? 0 : 1;
        } catch (NoSuchMethodException nsme) {
            return -1; // getter absent on this trim
        } catch (Exception e) {
            logger.debug("getBrakeFootSense failed: " + e.getMessage());
            return -1;
        }
    }

    /**
     * Current energy-recuperation (regen) level as app-level {@code 0=standard / 1=high
     * / 2=max}, or -1 if unavailable. Reads {@code BYDAutoSettingDevice.getEnergyFeedback()}
     * (raw HAL MCU value 2/3/4) and undoes setEnergyFeedback's {@code app+2} mapping.
     */
    public int getEnergyFeedback() {
        if (isDiLink5BridgeConsumer()) {
            return diLink5AutomationFallback() != null
                    ? diLink5EnergyFeedback : -1;
        }
        if (settingDevice == null) return -1;
        try {
            Method m = settingDevice.getClass().getMethod("getEnergyFeedback");
            Object r = m.invoke(settingDevice);
            if (!(r instanceof Number)) return -1;
            int mcu = ((Number) r).intValue();
            if (mcu == BydFeatureIds.SDK_NOT_AVAILABLE) return -1;
            int app = mcu - 2; // inverse of setEnergyFeedback's normalized+2
            return (app >= 0 && app <= 2) ? app : -1;
        } catch (NoSuchMethodException nsme) {
            return -1;
        } catch (Exception e) {
            logger.debug("getEnergyFeedback failed: " + e.getMessage());
            return -1;
        }
    }

    void publishDiLink5EnergyFeedback() {
        if (!isDiLink5ProducerActive()) return;
        int value = getEnergyFeedback();
        if (value < 0 || value > 2 || value == diLink5EnergyFeedback) return;
        diLink5EnergyFeedback = value;
        at.greenchili.surfmate.byd.dilink5.Dilink5TelemetryBridge.publishEvent(
                "regen", 0, value);
    }

    /**
     * Current steering-assist weighting as app-level {@code 0=comfort / 1=sport}, or -1
     * if unavailable. Reads {@code BYDAutoSettingDevice.getSteerAssis()} and applies the
     * OEM firmware's own mapping: HAL {@code 1 → comfort(0)}, HAL {@code 2 → sport(1)}.
     */
    public int getSteerAssist() {
        if (settingDevice == null) return -1;
        try {
            Method m;
            try {
                m = settingDevice.getClass().getMethod("getSteerAssis");
            } catch (NoSuchMethodException nsme) {
                m = settingDevice.getClass().getMethod("getSteerAssist"); // with-'t' fallback
            }
            Object r = m.invoke(settingDevice);
            if (!(r instanceof Number)) return -1;
            int hal = ((Number) r).intValue();
            if (hal == 1) return 0;      // comfort
            if (hal == 2) return 1;      // sport
            return -1;                    // unknown / unavailable
        } catch (NoSuchMethodException nsme) {
            return -1;
        } catch (Exception e) {
            logger.debug("getSteerAssist failed: " + e.getMessage());
            return -1;
        }
    }

    public boolean setNavigationETA(int minutes) {
        try {
            if (minutes < 0) return false;
            return BydDeviceHelper.sendSetCommand(instrumentDevice, BydFeatureIds.INSTRUMENT_NAVI_ESTIMATED_TIME_SET, minutes);
        } catch (Exception e) {
            logger.debug("setNavigationETA failed: " + e.getMessage());
            return false;
        }
    }

    public boolean setNavigationDistance(int meters) {
        try {
            if (meters < 0) return false;
            return BydDeviceHelper.sendSetCommand(instrumentDevice, BydFeatureIds.INSTRUMENT_NAVI_ESTIMATED_MILEAGE_SET, meters);
        } catch (Exception e) {
            logger.debug("setNavigationDistance failed: " + e.getMessage());
            return false;
        }
    }

    /**
     * Log a summary of all current values (for debugging).
     */
    public void logSummary() {
        BydVehicleData d = snapshot.get();
        if (d == null) {
            logger.info("No data collected yet");
            return;
        }
        logger.info("=== BYD Vehicle Data Summary ===");
        if (d.vin != null) logger.info("  VIN: " + d.vin);
        if (!Double.isNaN(d.socPercent)) logger.info("  SOC: " + d.socPercent + "%");
        else logger.warn("  SOC: UNAVAILABLE (statistic/energy devices returned blank)");
        if (!Double.isNaN(d.voltage12v)) logger.info("  12V: " + d.voltage12v + "V");
        if (!Double.isNaN(d.remainKwh)) logger.info("  Remaining: " + d.remainKwh + " kWh");
        if (!Double.isNaN(d.speedKmh)) logger.info("  Speed: " + d.speedKmh + " km/h");
        if (d.gearMode != BydVehicleData.UNAVAILABLE) logger.info("  Gear: " + d.gearMode);
        if (d.totalMileageKm != BydVehicleData.UNAVAILABLE) logger.info("  Odometer: " + d.totalMileageKm + " km");
        if (d.elecRangeKm != BydVehicleData.UNAVAILABLE) logger.info("  EV Range: " + d.elecRangeKm + " km");
        if (!Double.isNaN(d.highCellTempC)) logger.info("  Cell Temp: " + d.highCellTempC + "/" + d.lowCellTempC + "/" + d.avgCellTempC + "°C");
        if (!Double.isNaN(d.highCellVoltage)) logger.info("  Cell Voltage: " + d.highCellVoltage + "/" + d.lowCellVoltage + "V");
        if (!Double.isNaN(d.outsideTempC)) logger.info("  Outside: " + d.outsideTempC + "°C");
        if (d.tyrePressure != null) logger.info("  Tyres: FL=" + d.tyrePressure[0] + " FR=" + d.tyrePressure[1] + " RL=" + d.tyrePressure[2] + " RR=" + d.tyrePressure[3]);
        if (d.powerLevel != BydVehicleData.UNAVAILABLE) logger.info("  Power Level: " + d.powerLevel);
        logger.info("  Devices: " + d.availableDevices.length + " available");
        logger.info("================================");
    }
}
