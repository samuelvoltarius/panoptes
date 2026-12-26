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
 * Teil von {@link BydDataCollector}: Karosserie, Tempo, Motor, Statistik, Temperatur- und Spannungswerte.
 *
 * <p>Q-5 (0.1.43.41): Die frühere Riesendatei ist nur aufgeteilt, nicht umgebaut. Die Kette
 * {@code BydDataCollectorBasis} → Teilklassen → {@code BydDataCollector} ist ein einziges Objekt;
 * Zustand liegt in der Basis, statische Felder und Typen im Kern. Keine Logik hier ändern,
 * ohne die Codekarte (Abschnitt byd/) zu lesen.
 */
public abstract class BydDataCollectorAntrieb extends BydDataCollectorSammeln {

    BydDataCollectorAntrieb() {}


    void collectBodywork(BydVehicleData.Builder b) {
        if (bodyworkDevice == null) return;
        try {
            // VIN. Prefer getRealAutoVIN — the real 17-character VIN (e.g.
            // LGXTEST0000000001). getAutoVIN returns a HASHED wrapper string on
            // this trim (see AccOffReaders.getRealAutoVin/getAutoVin), which is
            // not a displayable VIN, so it's only a fallback for trims that
            // don't declare the "Real" getter. Both are cheap bodywork getters
            // and live ACC=OFF, and the value is static per vehicle — once a
            // non-empty VIN lands, toBuilder() carries it forward, so a
            // later read miss never blanks it.
            Object vin = BydDeviceHelper.callGetter(bodyworkDevice, "getRealAutoVIN");
            if (!(vin instanceof String) || ((String) vin).trim().isEmpty()) {
                vin = BydDeviceHelper.callGetter(bodyworkDevice, "getAutoVIN");
            }
            if (vin instanceof String && !((String) vin).trim().isEmpty()) {
                b.vin(((String) vin).trim());
            }

            // 12V auxiliary battery voltage (0-255 → 0-25.5V)
            // NOTE: getBatteryPowerValue() returns 12V battery voltage, NOT traction battery SOC.
            // SOC comes from StatisticDevice.getElecPercentageValue() — see collectStatistic().
            Object battPowerRaw = BydDeviceHelper.callGetter(bodyworkDevice, "getBatteryPowerValue");
            if (battPowerRaw instanceof Number) {
                double rawVal = ((Number) battPowerRaw).doubleValue();
                double voltage12v = rawVal > 100 ? rawVal / 10.0 : rawVal;
                // Only treat as 12V voltage if it's in a plausible range (8-16V)
                if (voltage12v >= 8.0 && voltage12v <= 16.0) {
                    b.voltage12v(voltage12v);
                }
            }

            // Battery remaining energy — try multiple APIs in priority order.
            // PHEV-first: when computeIsPhev() reports PHEV, BodyworkDevice.getBatteryPowerHEV()
            // is the authoritative source. The Power/Statistic getters echo SOC% in the kWh
            // field on Sealion-class PHEVs (the "SOC-as-kWh" firmware bug), so even with
            // SOC-mimic guards they only ever produce rejects on PHEV. Skipping straight
            // to HEV avoids two reflective probe attempts every cycle and removes the
            // window where a freshly-classified-PHEV vehicle could still latch a bogus
            // BEV reading before computeIsPhev() updates.
            //
            // NOTE: We deliberately do NOT gate the priority reads on
            // `Double.isNaN(b.remainKwh)`. Because `b` is built from the previous snapshot
            // via toBuilder(), gating on NaN means we only ever read these getters ONCE
            // (the very first poll after init), and the value freezes thereafter —
            // observable as "Remaining kWh stuck at last seen value when the vehicle is
            // off". The validation block below already protects the cached value from HAL
            // garbage: out-of-range readings are skipped (not written), so the last-known
            // good value is preserved when the BYD HAL goes flaky after ACC OFF.
            //
            // We track whether any priority wrote a fresh kWh this cycle so the
            // capacity fallback (older SDKs only) doesn't clobber it.
            boolean kwhWrittenThisCycle = false;
            boolean isPhevForKwh = isPhev(b);
            double bevNominalKwh = 0;
            if (!isPhevForKwh) {
                try {
                    at.greenchili.surfmate.abrp.SohEstimator soh =
                        at.greenchili.surfmate.monitor.SocHistoryDatabase.getInstance().getSohEstimator();
                    if (soh != null) bevNominalKwh = soh.getNominalCapacityKwh();
                } catch (Throwable ignored) { /* generic implied-capacity gate remains available */ }
            }

            // PHEV: read getBatteryPowerHEV ONLY to populate socHevPercent (telemetry)
            // and STASH it as a last-resort remainKwh fallback — it is not the
            // PHEV-primary energy source. Its frame varies across firmware, so it is resolved
            // against nominal capacity when available and otherwise preserved raw rather than
            // blindly doubled. getBatteryRemainPowerEV (Priority 1 below) remains preferred;
            // HEV is retained so firmwares where that getter echoes SOC% still get some reading.
            double phevHevKwh = Double.NaN;
            boolean phevHevKwhUsable = false;
            if (isPhevForKwh && bodyworkDevice != null) {
                try {
                    Object hev = BydDeviceHelper.callGetter(bodyworkDevice, "getBatteryPowerHEV");
                    if (hev instanceof Number) {
                        double hevVal = ((Number) hev).doubleValue();
                        if (hevVal >= 0) {
                            // socHevPercent telemetry + the SOC-mimic check stay on the
                            // RAW value (the check detects firmware echoing SOC% in the
                            // kWh field — comparing a corrected value to SOC% would break
                            // it). The stashed remainKwh fallback is frame-resolved to the
                            // gross frame (raw vs raw×2 vs nominal anchor — see
                            // phevGrossRemainKwh) so a near-gross HEV reading isn't blindly
                            // doubled.
                            b.socHevPercent(hevVal);
                            double soc = b.socPercent;
                            boolean looksLikeSocPercent = !Double.isNaN(soc)
                                    && soc > 0 && Math.abs(hevVal - soc) < 3.0;
                            double hevKwh = phevGrossRemainKwh(hevVal, soc, false);
                            if (!looksLikeSocPercent && !Double.isNaN(hevKwh)
                                    && hevKwh > 1 && hevKwh < 120) {
                                phevHevKwh = hevKwh;
                                phevHevKwhUsable = true;
                            } else if (looksLikeSocPercent) {
                                logger.debug("getBatteryPowerHEV returned " +
                                    String.format("%.1f", hevVal) + " ≈ SOC " +
                                    String.format("%.1f", soc) + "% — treating as SOC%, not kWh");
                            }
                        }
                    }
                } catch (Exception e) {
                    logger.debug("getBatteryPowerHEV (PHEV socHev/stash) failed: " + e.getMessage());
                }
            }

            // Priority 1 (BEV and PHEV): PowerDevice.getBatteryRemainPowerEV() — the
            // most accurate remaining-energy source on both drivetrains. On PHEVs the
            // HAL reports it at HALF the true gross scale, so we apply the half-scale
            // correction (×2) immediately on read — the gross value then passes the
            // implied-capacity gate below (a half value implies ~9 kWh and would fail
            // it). It may go stale when the ICE is running, which the implied-capacity
            // gate rejects. The SOC-as-kWh guard skips firmwares that echo SOC% here
            // (checked against the RAW value), falling through to the PHEV HEV
            // last-resort fallback further down.
            if (!kwhWrittenThisCycle && powerDevice != null) {
                try {
                    Object evKwh = BydDeviceHelper.callGetter(powerDevice, "getBatteryRemainPowerEV");
                    if (evKwh instanceof Number) {
                        double evRaw = ((Number) evKwh).doubleValue();
                        // Frame-resolve on PHEV (raw may be half OR already gross when
                        // the ICE-running fallback wins). NaN = frame-ambiguous → the
                        // `evVal > 1` guard below skips it, keeping the last good value.
                        double evVal = isPhevForKwh
                                ? phevGrossRemainKwh(evRaw, b.socPercent, true) : evRaw;
                        if (evVal > 1 && evVal < 120) {
                            // Validate: implied capacity should be within 50-150% of any BYD pack
                            double soc = b.socPercent;
                            if (!Double.isNaN(soc) && soc > 5) {
                                // SOC-as-kWh PHEV firmware bug: HAL echoes SOC% in the kWh field.
                                // Reject before the implied-capacity range check, because at
                                // SOC=84 the bogus 84.1 produces impliedCap=100, which falls
                                // inside the 10-130 BEV-friendly window and would otherwise
                                // be accepted. When this is the SOC-mimic bug, let the
                                // slot stay NaN so a later priority / the PHEV HEV
                                // last-resort fallback fills it. Checked against evRaw —
                                // the half-scale ×2 would push a genuine SOC echo out of
                                // the ±5 window and defeat the guard.
                                boolean looksLikeSocMimic = Math.abs(evRaw - soc) < 5.0;
                                double impliedCap = evVal / (soc / 100.0);
                                boolean plausibleFrame = isPhevForKwh
                                        ? impliedCap >= 10 && impliedCap <= 130
                                        : isPlausibleBevRemainKwh(
                                                evVal, soc, bevNominalKwh);
                                if (looksLikeSocMimic) {
                                    logger.debug("getBatteryRemainPowerEV rejected: raw " +
                                        String.format("%.1f", evRaw) + " ≈ SOC " +
                                        String.format("%.0f", soc) + "% — SOC-as-kWh firmware bug");
                                } else if (plausibleFrame) {
                                    b.remainKwh(evVal);
                                    kwhWrittenThisCycle = true;
                                    logger.debug("remainKwh from getBatteryRemainPowerEV: " +
                                        String.format("%.1f", evVal));
                                } else {
                                    logger.debug("getBatteryRemainPowerEV rejected: " +
                                        String.format("%.1f", evVal) + " kWh at " +
                                        String.format("%.0f", soc) + "% SOC → implied " +
                                        String.format("%.1f", impliedCap) + " kWh");
                                }
                            } else if (Double.isNaN(b.remainKwh) && !isPhevForKwh) {
                                // No SOC to validate against (cold boot, SOC read by the
                                // later collectStatistic). Accept the unvalidated reading
                                // ONLY on BEV first-poll — a BEV's getBatteryRemainPowerEV
                                // is its authoritative source and a one-poll seed is safe.
                                // On PHEV we deliberately DON'T accept here: this getter is
                                // PHEV-primary now, and without SOC we cannot run the
                                // SOC-mimic guard — a firmware echoing SOC% would seed a
                                // bogus remainKwh that flows raw into MQTT/trip accounting
                                // before the downstream ratio gates ever see it. Defer one
                                // poll until SOC arrives and the guarded branch can run.
                                b.remainKwh(evVal);
                                kwhWrittenThisCycle = true;
                            } else if (Double.isNaN(b.remainKwh) && isPhevForKwh) {
                                logger.debug("getBatteryRemainPowerEV " +
                                    String.format("%.1f", evVal) + " kWh held on PHEV — no SOC "
                                    + "yet to validate against; deferring one poll");
                            }
                        }
                    }
                } catch (Exception e) {
                    logger.debug("getBatteryRemainPowerEV failed: " + e.getMessage());
                }
            }

            // Priority 2: StatisticDevice.getRemainingBatteryPower() — returns int (0.1 kWh units)
            // Only consulted when Priority 1 did NOT succeed this cycle. Without this guard,
            // both sources race every cycle and last-writer-wins; on Seal we observed
            // Priority 1 reporting 16.5 kWh (correct → 82.5 kWh nominal at 20% SOC) being
            // overwritten by Priority 2 reporting 20.6 kWh (wrong → 103 kWh implied), which
            // poisoned every downstream auto-detection.
            if (!kwhWrittenThisCycle && statisticDevice != null) {
                try {
                    Object rawPower = BydDeviceHelper.callGetter(statisticDevice, "getRemainingBatteryPower");
                    if (rawPower instanceof Number) {
                        int rawVal = ((Number) rawPower).intValue();
                        if (rawVal > 10 && rawVal < maxRestKwh(bevNominalKwh) * 10) {  // 1-120 kWh in 0.1 units, größerer Akku bis 150
                            double kwhRaw = rawVal / 10.0;
                            // Frame-resolve on PHEV (raw may be half OR already gross).
                            // BEV unchanged. NaN = ambiguous → skipped by the impliedCap
                            // gate below, keeping the last good value.
                            double kwh = isPhevForKwh
                                    ? phevGrossRemainKwh(kwhRaw, b.socPercent, false) : kwhRaw;
                            // Validate against SOC
                            double soc = b.socPercent;
                            if (!Double.isNaN(soc) && soc > 5) {
                                // SOC-as-kWh PHEV firmware bug — same guard as Priority 1.
                                // The Sealion 6 DM-i HAL returns raw=841 (84.1 kWh) at 84% SOC;
                                // impliedCap=100 passes a generic [10,130] gate even though
                                // the pack is only 18.3 kWh. Reject so a later priority /
                                // the PHEV HEV last-resort fallback fills this slot. Checked
                                // against the RAW kWh — the ×2 would defeat the ±5 SOC window.
                                boolean looksLikeSocMimic = Math.abs(kwhRaw - soc) < 5.0;
                                double impliedCap = kwh / (soc / 100.0);
                                boolean plausibleFrame = isPhevForKwh
                                        ? impliedCap >= 10 && impliedCap <= 130
                                        : isPlausibleBevRemainKwh(
                                                kwh, soc, bevNominalKwh);
                                if (looksLikeSocMimic) {
                                    logger.debug("getRemainingBatteryPower rejected: raw " +
                                        String.format("%.1f", kwhRaw) + " ≈ SOC " +
                                        String.format("%.0f", soc) + "% — SOC-as-kWh firmware bug (raw=" +
                                        rawVal + ")");
                                } else if (plausibleFrame) {
                                    b.remainKwh(kwh);
                                    kwhWrittenThisCycle = true;
                                    logger.debug("remainKwh from getRemainingBatteryPower: " +
                                        String.format("%.1f", kwh) + " (raw=" + rawVal + ")");
                                }
                            } else if (Double.isNaN(b.remainKwh) && !isPhevForKwh) {
                                // No SOC to validate. BEV first-poll seed only — on PHEV we
                                // defer until SOC arrives so the SOC-mimic guard can run
                                // (see Priority 1 note: raw remainKwh flows into MQTT/trip
                                // accounting ungated, so an unvalidated PHEV seed is unsafe).
                                b.remainKwh(kwh);
                                kwhWrittenThisCycle = true;
                            }
                        }
                    }
                } catch (Exception e) {
                    logger.debug("getRemainingBatteryPower failed: " + e.getMessage());
                }
            }

            // PHEV last-resort fallback: the getBatteryPowerHEV value stashed above
            // (already ×2-corrected to the gross frame). Only used when
            // getBatteryRemainPowerEV (Priority 1) and getRemainingBatteryPower
            // (Priority 2) both failed to produce a usable reading this cycle — e.g.
            // a firmware where the EV getter genuinely echoes SOC% and gets rejected.
            if (isPhevForKwh && !kwhWrittenThisCycle && phevHevKwhUsable
                    && !Double.isNaN(phevHevKwh)) {
                b.remainKwh(phevHevKwh);
                kwhWrittenThisCycle = true;
                logger.debug("remainKwh from getBatteryPowerHEV (PHEV last-resort fallback, "
                    + "may under-report): " + String.format("%.1f", phevHevKwh));
            }

            // BEV-side fallback: BodyworkDevice.getBatteryPowerHEV() also runs for BEVs
            // when Priority 1/2 didn't yield a value, in case a particular BEV firmware
            // exposes remaining kWh here too. Skipped when PHEV-priority above already
            // handled this getter.
            if (!isPhevForKwh && !kwhWrittenThisCycle && bodyworkDevice != null) {
                try {
                    Object hev = BydDeviceHelper.callGetter(bodyworkDevice, "getBatteryPowerHEV");
                    if (hev instanceof Number) {
                        double hevVal = ((Number) hev).doubleValue();
                        if (hevVal >= 0) {
                            b.socHevPercent(hevVal);
                            double soc = b.socPercent;
                            boolean looksLikeSocPercent = !Double.isNaN(soc)
                                    && soc > 0 && Math.abs(hevVal - soc) < 3.0;
                            if (!looksLikeSocPercent
                                    && isPlausibleBevRemainKwh(
                                            hevVal, soc, bevNominalKwh)) {
                                b.remainKwh(hevVal);
                                kwhWrittenThisCycle = true;
                                logger.debug("remainKwh from getBatteryPowerHEV (BEV-fallback): " +
                                    String.format("%.1f", hevVal) + " (soc=" +
                                    String.format("%.1f", soc) + "%)");
                            } else if (looksLikeSocPercent) {
                                logger.debug("getBatteryPowerHEV returned " +
                                    String.format("%.1f", hevVal) + " ≈ SOC " +
                                    String.format("%.1f", soc) + "% — treating as SOC%, not kWh");
                            }
                        }
                    }
                } catch (Exception e) {
                    logger.debug("getBatteryPowerHEV failed: " + e.getMessage());
                }
            }

            // getBatteryCapacity() — semantics vary by model:
            // - Newer models: returns Ah rating (fixed, e.g. 150 for Atto 3)
            // - Older models: returns remaining energy in 0.1 kWh units (changes with SOC)
            // Used as remainKwh fallback when prior priorities haven't filled it.
            Object cap = BydDeviceHelper.callGetter(bodyworkDevice, "getBatteryCapacity");
            if (cap instanceof Number) {
                double capVal = ((Number) cap).doubleValue();
                if (capVal > 0) b.capacityAh(capVal);

                // Fallback for older models where Priorities 1/2 are unavailable:
                // getBatteryCapacity() returns remaining energy in 0.1 kWh units (changes
                // with SOC). Skip when the value looks like a static Ah rating (50-350
                // range, handled by the SOH-feed block above) — otherwise we'd overwrite
                // a real kWh reading with an Ah number scaled by 10. Also skip if
                // priorities 1 or 2 already wrote a fresh validated kWh this cycle, so
                // this fallback truly stays a fallback.
                //
                // No `Double.isNaN(b.remainKwh)` guard here: on the older SDKs that need
                // this fallback, this is the only signal, and gating on NaN would freeze
                // it at the first poll's value (the bug this whole block was rewritten
                // to fix). The 1-120 kWh sanity window protects against junk readings.
                boolean looksLikeAhRating = (capVal >= 50 && capVal <= 350);
                if (!kwhWrittenThisCycle && !looksLikeAhRating && capVal > 0) {
                    // Frame-resolve on PHEV (raw may be half OR already gross).
                    // BEV unchanged. NaN (frame-ambiguous) is excluded by the
                    // 1-120 window below, keeping the last good value.
                    double kwhFromCap = isPhevForKwh
                            ? phevGrossRemainKwh(capVal / 10.0, b.socPercent, false)
                            : (capVal / 10.0);
                    // Plausible remaining energy range for any BYD model: 1-120 kWh
                    if (isPhevForKwh
                            ? kwhFromCap > 1.0 && kwhFromCap < 120.0
                            : isPlausibleBevRemainKwh(
                                    kwhFromCap, b.socPercent, bevNominalKwh)) {
                        b.remainKwh(kwhFromCap);
                    }
                }
            }

            // ── PHEV energy diagnostic (INFO, throttled) ───────────────────
            // Dumps every remaining-energy getter's RAW value side-by-side with
            // SOC and the resolved remainKwh, so a captured log proves which
            // getter tracks SOC live and which goes stale (the frozen-22.4 bug).
            // PHEV-only, ~once/min, never on the hot path otherwise.
            if (isPhevForKwh) {
                long nowDiag = System.currentTimeMillis();
                if (nowDiag - lastPhevEnergyDiagMs >= PHEV_ENERGY_DIAG_INTERVAL_MS) {
                    lastPhevEnergyDiagMs = nowDiag;
                    try {
                        String evStr = "n/a", rbpStr = "n/a", hevStr = "n/a", capStr = "n/a";
                        if (powerDevice != null) {
                            Object o = BydDeviceHelper.callGetter(powerDevice, "getBatteryRemainPowerEV");
                            if (o instanceof Number) evStr = String.format("%.2f", ((Number) o).doubleValue());
                        }
                        if (statisticDevice != null) {
                            Object o = BydDeviceHelper.callGetter(statisticDevice, "getRemainingBatteryPower");
                            if (o instanceof Number) rbpStr = ((Number) o).intValue() + " (raw/10=" + String.format("%.1f", ((Number) o).intValue() / 10.0) + ")";
                        }
                        if (bodyworkDevice != null) {
                            Object o = BydDeviceHelper.callGetter(bodyworkDevice, "getBatteryPowerHEV");
                            if (o instanceof Number) hevStr = String.format("%.2f", ((Number) o).doubleValue());
                            Object c = BydDeviceHelper.callGetter(bodyworkDevice, "getBatteryCapacity");
                            if (c instanceof Number) capStr = String.format("%.2f", ((Number) c).doubleValue());
                        }
                        double socNow = b.socPercent;
                        double nominalNow = 0;
                        try {
                            at.greenchili.surfmate.abrp.SohEstimator se =
                                at.greenchili.surfmate.monitor.SocHistoryDatabase.getInstance().getSohEstimator();
                            if (se != null) nominalNow = se.getNominalCapacityKwh();
                        } catch (Throwable ignored) {}
                        logger.info("[phev-energy] SOC=" + String.format("%.1f", socNow)
                            + "% nominal=" + String.format("%.1f", nominalNow)
                            + " | getBatteryRemainPowerEV=" + evStr
                            + " | getRemainingBatteryPower=" + rbpStr
                            + " | getBatteryPowerHEV=" + hevStr
                            + " | getBatteryCapacity=" + capStr
                            + " | RESOLVED remainKwh=" + (Double.isNaN(b.remainKwh) ? "NaN" : String.format("%.2f", b.remainKwh))
                            + " (impliedCap=" + (socNow > 5 && !Double.isNaN(b.remainKwh)
                                ? String.format("%.1f", b.remainKwh / (socNow / 100.0)) : "n/a") + ")");
                    } catch (Throwable t) {
                        logger.debug("[phev-energy] diagnostic failed: " + t.getMessage());
                    }
                }
            }

            // Power level
            Object pl = BydDeviceHelper.callGetter(bodyworkDevice, "getPowerLevel");
            if (pl instanceof Number) b.powerLevel(((Number) pl).intValue());

            // getEnergyType removed — observed returning 1 on both BEV and PHEV
            // firmwares, so it cannot be trusted as a drivetrain discriminator.
            // PHEV detection now uses live fuel HAL signals (computeIsPhev).

            // Battery temp from bodywork (feature ID 300941320, Double.TYPE)
            Object battTemp = BydDeviceHelper.callGet(bodyworkDevice, BydFeatureIds.BODYWORK_BATTERY_METRIC, Double.class);
            if (battTemp != null) {
                double tempVal = BydDeviceHelper.getDoubleValue(battTemp);
                if (!Double.isNaN(tempVal) && tempVal > -50 && tempVal < 80) b.bodyworkBattTempC(tempVal);
            }

            // Battery range from bodywork (feature ID 300941336).
            // INT-FIRST probe, because the extraction below is getIntValue: the HAL fills only
            // the BYDAutoEventValue field matching the width it was asked for, so requesting
            // Double left intValue at its default 0 — and 0 passed the range check, publishing a
            // hard "0 km" every poll (which fires a "range below X" automation permanently and
            // publishes bodywork_range_km=0 over MQTT). Ask for the width we read.
            Object battRange = BydDeviceHelper.callGetProbing(
                    bodyworkDevice, BydFeatureIds.BODYWORK_BATTERY_RANGE, true);
            if (battRange != null) {
                int rangeVal = BydDeviceHelper.getIntValue(battRange);
                // > 0, not >= 0: 0 is what a failed/absent read yields here, and a real pack
                // reporting exactly 0 km is indistinguishable from it, so treat it as no reading.
                if (rangeVal > 0 && rangeVal <= 1016) b.bodyworkRangeKm((int) Math.round(rangeVal * distanceToKmFactor));
            }

            // Window open percent (positions 1-6). Via readWindowPercent so the 0..100 domain check
            // is applied here too — a rail (65535) or any out-of-domain value published verbatim
            // renders as a window position in the UI and over MQTT. -1 = no reading.
            int[] windows = new int[6];
            for (int i = 0; i < 6; i++) {
                windows[i] = readWindowPercent(i + 1);
            }
            b.windowOpenPercent(windows);

            // Emergency alarm. SENTINEL-GATED, unlike the original write.
            //
            // This read was previously dead (it passed a wrapper Class to a HAL that matches
            // primitives only), so an unvalidated store was harmless. Now that the read can
            // succeed, a trim that answers with a sentinel instead of throwing would store
            // e.g. -10011 — and BydEvent treats "not UNAVAILABLE and not 0" as ALARM ACTIVE,
            // so every user automation with an emergency-alarm trigger would fire spuriously
            // and MQTT would publish the sentinel. A sentinel means "no reading", which for a
            // boolean-ish alarm is the OPPOSITE of what an unguarded store implies, so it must
            // be filtered rather than passed through.
            Object alarm = BydDeviceHelper.callGet(bodyworkDevice, BydFeatureIds.BODYWORK_EMERGENCY_ALARM, Integer.class);
            if (alarm != null) {
                int alarmRaw = BydDeviceHelper.getIntValue(alarm);
                if (alarmRaw != BydFeatureIds.BMS_UNAVAILABLE
                        && alarmRaw != BydFeatureIds.INVALID_VALUE
                        && alarmRaw != BydFeatureIds.INVALID_VALUE_2
                        && alarmRaw != Integer.MIN_VALUE
                        && alarmRaw >= 0) {
                    b.emergencyAlarmState(alarmRaw);
                }
            }

        } catch (Exception e) {
            logger.debug("collectBodywork error: " + e.getMessage());
        }
    }

    void collectSpeed(BydVehicleData.Builder b) {
        if (isDiLink5Vehicle()) {
            int speed = CarSvcTelemetry.INSTANCE.resolvedSpeedKmh();
            int accel = CarSvcTelemetry.INSTANCE.accelPercent();
            int brake = CarSvcTelemetry.INSTANCE.brakePercent();
            if (speed >= 0) b.speedKmh(speed);
            if (accel >= 0) b.accelPercent(accel);
            if (brake >= 0) b.brakePercent(brake);
            return;
        }
        if (speedDevice == null) return;
        try {
            double speedKmh = readSdkSpeedKmh();
            if (!Double.isNaN(speedKmh)) b.speedKmh(speedKmh);
            // Guard the SDK_NOT_AVAILABLE sentinel exactly like getCurrentSpeed above:
            // getAccelerateDeepness/getBrakeDeepness can return it, and it is NOT the
            // BydVehicleData.UNAVAILABLE (Integer.MIN_VALUE) that the automation
            // publish-guard checks — so an unguarded sentinel would flow through as a
            // bogus ~-2.1e9 pedal value and false-fire a "pedal < N" automation.
            Object accel = BydDeviceHelper.callGetter(speedDevice, "getAccelerateDeepness");
            int accelPercent = normalizePedalPercent(accel);
            if (accelPercent != BydVehicleData.UNAVAILABLE) {
                b.accelPercent(accelPercent);
            }
            Object brake = BydDeviceHelper.callGetter(speedDevice, "getBrakeDeepness");
            int brakePercent = normalizePedalPercent(brake);
            if (brakePercent != BydVehicleData.UNAVAILABLE) {
                b.brakePercent(brakePercent);
            }
        } catch (Exception e) {
            logger.debug("collectSpeed error: " + e.getMessage());
        }
    }

    void collectEngine(BydVehicleData.Builder b) {
        if (engineDevice == null) return;
        try {
            // ==================== ENGINE SPEED ====================
            // Feature ID path first — try ENGINE_SPEED (339738642), then ENGINE_SPEED_GB (282066952)
            try {
                Object val = BydDeviceHelper.callGet(engineDevice, BydFeatureIds.ENGINE_SPEED, Integer.class);
                if (val != null) {
                    int raw = BydDeviceHelper.getIntValue(val);
                    if (raw != BydFeatureIds.BMS_UNAVAILABLE && raw != BydFeatureIds.INVALID_VALUE
                        && raw != BydFeatureIds.INVALID_VALUE_2 && raw >= 0 && raw <= 8000) {
                        b.engineSpeedRpm(raw);
                    }
                }
                // Try alternate signal if primary didn't populate
                if (b.engineSpeedRpm == BydVehicleData.UNAVAILABLE) {
                    Object altVal = BydDeviceHelper.callGet(engineDevice, BydFeatureIds.ENGINE_SPEED_ALT, Integer.class);
                    if (altVal != null) {
                        int altRaw = BydDeviceHelper.getIntValue(altVal);
                        if (altRaw != BydFeatureIds.BMS_UNAVAILABLE && altRaw != BydFeatureIds.INVALID_VALUE
                            && altRaw != BydFeatureIds.INVALID_VALUE_2 && altRaw >= 0 && altRaw <= 8000) {
                            b.engineSpeedRpm(altRaw);
                        }
                    }
                }
            } catch (Exception e) {
                logger.debug("collectEngine engineSpeed feature ID error: " + e.getMessage());
            }
            // Fallback to typed getter if feature ID didn't populate
            if (b.engineSpeedRpm == BydVehicleData.UNAVAILABLE) {
                Object rpm = BydDeviceHelper.callGetter(engineDevice, "getEngineSpeed");
                if (rpm instanceof Number) {
                    int rpmVal = ((Number) rpm).intValue();
                    if (rpmVal >= 0 && rpmVal <= 8000) b.engineSpeedRpm(rpmVal);
                }
            }

            // ==================== ENGINE POWER ====================
            // Net HV-bus power: positive = motor draw, negative = into battery (regen
            // when driving, plug-in charging when parked).
            //
            // Feature ID path returns a Double in mixed units across firmware:
            //   - On most models: kW (range roughly -200..400)
            //   - On some models: deciwatts × 10 (raw > 100 → scale ×0.1)
            // Range-check excludes sentinels (BMS_UNAVAILABLE etc.) and bogus values.
            //
            // IMPORTANT: the builder is seeded from the PREVIOUS snapshot
            // (toBuilder()), so b.enginePowerKw already carries last cycle's
            // value and is almost never NaN. The typed-getter fallback below must
            // therefore NOT gate on isNaN — that would lock the getter out forever
            // once any read succeeds, and the value would freeze ("correct but
            // stuck") on every cycle the flaky feature-ID read returns null.
            // Track whether THIS cycle wrote a live value instead.
            boolean powerWritten = false;
            String powerSource = "carry-forward";
            double powerRaw = Double.NaN;
            try {
                long powerObservedAtMs = System.currentTimeMillis();
                Object val = BydDeviceHelper.callGet(engineDevice, BydFeatureIds.ENGINE_POWER, Double.class);
                if (val != null) {
                    double raw = BydDeviceHelper.getDoubleValue(val);
                    double kw = scaleEnginePowerKw(raw);
                    if (!Double.isNaN(raw) && raw >= -200.0 && raw <= 400.0
                            && !isEnginePowerSentinel(kw)
                            && allowsEnginePowerObservation(
                                    b, kw, powerObservedAtMs)) {
                        b.enginePowerKw(kw).enginePowerAtMs(powerObservedAtMs);
                        powerWritten = true;
                        powerSource = "featureId";
                        powerRaw = raw;
                    }
                }
            } catch (Exception e) {
                logger.debug("collectEngine enginePower feature ID error: " + e.getMessage());
            }
            // Fallback to typed getter whenever the feature-ID read did NOT write a
            // fresh value THIS cycle — a live re-read that keeps the value tracking
            // instead of freezing on the carried-forward number.
            if (!powerWritten) {
                long powerObservedAtMs = System.currentTimeMillis();
                Object power = BydDeviceHelper.callGetter(engineDevice, "getEnginePower");
                if (power instanceof Number) {
                    double kw = ((Number) power).doubleValue();
                    // ACC-OFF sign gate (mirrors the listener path): with the key
                    // removed the only plausible engine-power direction is current
                    // INTO the pack (kw < 0, plug-in charging). Positive readings
                    // are stale ECU residue — reject so this fresh-read path can't
                    // feed the ChargingDetector a spurious "engine running" value.
                    boolean accOffReject = !accIsOn && kw > -ENGINE_POWER_CHARGING_DEADBAND;
                    if (kw >= -200.0 && kw <= 400.0 && !accOffReject
                            && !isEnginePowerSentinel(kw)
                            && allowsEnginePowerObservation(
                                    b, kw, powerObservedAtMs)) {
                        b.enginePowerKw(kw).enginePowerAtMs(powerObservedAtMs);
                        powerWritten = true;
                        powerSource = "getter";
                        powerRaw = kw;
                    }
                }
            }
            // NO LIVE VALUE THIS CYCLE → publish NaN rather than the carried-forward number.
            //
            // The builder is seeded from the previous snapshot via toBuilder(), so without this
            // the field is non-NaN forever after the first successful read. That silently broke
            // ChargingDetector's freshness contract: it stamps enginePowerAtMs inside
            // `if (!Double.isNaN(vd.enginePowerKw))`, so a carried-forward value was re-stamped
            // as fresh on every push and ENGINE_POWER_FRESHNESS_MS (15 s) could never expire —
            // it stamps the timestamp and then recompute()s microseconds later, making
            // engineFresh unconditionally true from the poll path. Consequence: once a genuine
            // negative (e.g. -5 kW regen) was read, every later poll rejected the frozen sentinel,
            // the old value persisted, and the detector kept counting it as "current into pack"
            // for as long as ACC stayed on — phantom L3 CHARGING on a parked car.
            //
            // Clearing here makes that NaN guard load-bearing and lets the freshness window mean
            // what it says (invariant I2: a stuck value is not a measurement). Safe against a
            // one-off flaky read: the detector needs HYSTERESIS_SAMPLES (3) consecutive
            // observations, so a single blank cycle cannot flip a verdict. Distinct from the
            // :1955-1962 warning, which forbids gating the fallback READ on isNaN — not clearing
            // after BOTH reads have failed.
            //
            // EXCEPT when the value we would wipe is a FRESH LISTENER value. onEngineCallback's
            // ENGINE_POWER branch writes enginePowerKw straight into the snapshot between polls,
            // and only the poll path calls pushChargingEvidence — so on the PHEV firmware where
            // the listener is the dominant refresh (90 s parked polls) a blanket clear here would
            // discard the only live reading before the detector ever saw it, and could BREAK
            // charging detection rather than just de-latching a phantom.
            //
            // Freshness is judged from the stamp CARRIED IN THE SNAPSHOT (enginePowerAtMs), and the
            // bound is the detector's own window — not a separate 120 s TTL. A longer TTL here was
            // self-defeating: it kept a value non-NaN for up to 24 five-second polls while the
            // detector re-stamped it fresh each time, reproducing the pre-fix phantom for anything
            // in the 15-120 s band. Aligning to the consumer's window means a value survives here
            // only while the consumer would still call it fresh.
            if (!powerWritten) {
                long liveAt = b.enginePowerAtMs;
                boolean listenerFresh = liveAt > 0
                        && (System.currentTimeMillis() - liveAt) < ENGINE_POWER_LIVE_TTL_MS
                        && allowsEnginePowerObservation(b, b.enginePowerKw, liveAt);
                if (!listenerFresh) {
                    b.enginePowerKw(Double.NaN);   // also zeroes enginePowerAtMs (see the setter)
                    powerSource = "cleared-stale";
                } else {
                    powerSource = "live-recent";
                    powerRaw = b.enginePowerKw;
                }
            }
            // Diagnostic (throttled 1/min, INFO so it lands in default captures):
            // confirms the value is refreshing each poll and which source won. If
            // this logs source=carry-forward repeatedly while driving, BOTH live
            // reads are missing and the value is genuinely stuck at the HAL layer.
            long powerNow = System.currentTimeMillis();
            if (powerNow - lastEnginePowerLogMs > 60_000L) {
                lastEnginePowerLogMs = powerNow;
                logger.info(String.format(java.util.Locale.US,
                    "enginePower resolved=%.2fkW source=%s raw=%.1f",
                    b.enginePowerKw, powerSource, powerRaw));
            }

            // Motor speed / torque. Sentinel-gated for the same reason as the emergency-alarm
            // read above: these stores were unvalidated but harmless while the wrapper-Class
            // read was dead. Now that it can succeed, a sentinel would land in the snapshot
            // (and be NEGATED for the front pair, turning -10011 into a plausible +10011 rpm).
            // Downstream MQTT happens to gate these, but the snapshot is shared and a future
            // consumer without a gate would inherit the bug — so filter at the source.
            //
            // Front motor speed (negated)
            Object fms = BydDeviceHelper.callGet(engineDevice, BydFeatureIds.ENGINE_FRONT_MOTOR_SPEED, Integer.class);
            if (fms != null) {
                int v = BydDeviceHelper.getIntValue(fms);
                if (isPlausibleMotorRpm(v)) b.frontMotorSpeed(-v);
            }

            // Rear motor speed
            Object rms = BydDeviceHelper.callGet(engineDevice, BydFeatureIds.ENGINE_REAR_MOTOR_SPEED, Integer.class);
            if (rms != null) {
                int v = BydDeviceHelper.getIntValue(rms);
                if (isPlausibleMotorRpm(v)) b.rearMotorSpeed(v);
            }

            // Front motor torque (negated double)
            Object fmt = BydDeviceHelper.callGet(engineDevice, BydFeatureIds.ENGINE_FRONT_MOTOR_TORQUE, Double.class);
            if (fmt != null) {
                double t = BydDeviceHelper.getDoubleValue(fmt);
                // ±2000 Nm covers every BYD drivetrain with margin; sentinels are far outside.
                if (!Double.isNaN(t) && Math.abs(t) <= 2000.0) b.frontMotorTorque(-t);
            }
        } catch (Exception e) {
            logger.debug("collectEngine error: " + e.getMessage());
        }
    }

    private boolean allowsEnginePowerObservation(BydVehicleData.Builder context,
                                                 double powerKw,
                                                 long observedAtMs) {
        BydVehicleData current = context.build();
        return allowsEnginePowerObservation(
                current.chargingState, current.chargingGunState, current.vtolCharging,
                powerKw, accIsOn, isTerminalChargingBarrierActive(),
                current.chargingStateAtMs, observedAtMs,
                hasCoherentPostFinishedRateProof(current, observedAtMs));
    }

    /**
     * Plausibility gate for a raw motor-RPM reading. Rejects the BYD "no value" sentinels and
     * anything past ±25000 rpm (no BYD motor spins near that), so a sentinel can never be
     * negated into a plausible-looking positive rpm.
     */
    private static boolean isPlausibleMotorRpm(int v) {
        if (v == BydFeatureIds.BMS_UNAVAILABLE || v == BydFeatureIds.INVALID_VALUE
                || v == BydFeatureIds.INVALID_VALUE_2 || v == Integer.MIN_VALUE) return false;
        return Math.abs(v) <= 25000;
    }

    void collectStatistic(BydVehicleData.Builder b) {
        if (statisticDevice == null) return;
        try {
            boolean diLink5 = isDiLink5Vehicle();
            double distanceFactor = statisticDistanceFactor(
                    diLink5, distanceToKmFactor);
            // ==================== TOTAL MILEAGE ====================
            // Named getter primary, feature ID fallback
            Object mileage = BydDeviceHelper.callGetter(statisticDevice, "getTotalMileageValue");
            if (mileage instanceof Number) {
                double raw = ((Number) mileage).doubleValue();
                if (isPlausibleTotalMileage(raw)) {
                    b.totalMileageKm((int) Math.round(
                            normalizeRawTotalMileage(raw) * distanceFactor));
                }
            }
            if (b.totalMileageKm == BydVehicleData.UNAVAILABLE) {
                try {
                    Object val = BydDeviceHelper.callGet(statisticDevice, BydFeatureIds.STAT_TOTAL_MILEAGE, Integer.class);
                    if (val != null) {
                        int raw = BydDeviceHelper.getIntValue(val);
                        if (raw != BydFeatureIds.BMS_UNAVAILABLE && raw != BydFeatureIds.INVALID_VALUE
                            && raw != BydFeatureIds.INVALID_VALUE_2
                            && isPlausibleTotalMileage(raw)) {
                            b.totalMileageKm((int) Math.round(
                                    normalizeRawTotalMileage(raw) * distanceFactor));
                        }
                    }
                } catch (Exception e) {
                    logger.debug("collectStatistic totalMileage feature ID error: " + e.getMessage());
                }
            }

            // ==================== EV MILEAGE ====================
            // Named getter primary, feature ID fallback
            Object evMileage = BydDeviceHelper.callGetter(statisticDevice, "getEVMileageValue");
            if (evMileage instanceof Number) {
                int raw = ((Number) evMileage).intValue();
                if (isUsableMileage(raw, diLink5)) {
                    b.evMileageKm((int) Math.round(raw * distanceFactor));
                }
            }
            if (b.evMileageKm == BydVehicleData.UNAVAILABLE) {
                try {
                    Object val = BydDeviceHelper.callGet(statisticDevice, BydFeatureIds.STAT_MILEAGE_EV, Integer.class);
                    if (val != null) {
                        int raw = BydDeviceHelper.getIntValue(val);
                        if (raw != BydFeatureIds.BMS_UNAVAILABLE && raw != BydFeatureIds.INVALID_VALUE
                            && raw != BydFeatureIds.INVALID_VALUE_2
                            && isUsableMileage(raw, diLink5)) {
                            b.evMileageKm((int) Math.round(raw * distanceFactor));
                        }
                    }
                } catch (Exception e) {
                    logger.debug("collectStatistic evMileage feature ID error: " + e.getMessage());
                }
            }
            if (b.evMileageKm == BydVehicleData.UNAVAILABLE) {
                int raw = readMileageViaManager(BydFeatureIds.STAT_MILEAGE_EV, diLink5);
                if (raw != BydVehicleData.UNAVAILABLE) {
                    b.evMileageKm((int) Math.round(raw * distanceFactor));
                }
            }

            // ==================== HEV MILEAGE ====================
            // Lifetime distance with the engine contributing — the other half of
            // the EV/HEV split. Feature ID only (no named getter is exposed for
            // this register). PHEV-only in practice: a BEV leaves it UNAVAILABLE,
            // which suppresses it everywhere downstream rather than showing 0.
            //
            // Probe-then-stop: on a BEV this register can never answer, and this
            // block runs on every telemetry poll for the life of the daemon. After
            // a few consecutive misses we stop asking rather than paying an
            // allocation and a HAL round-trip forever for a value that will never
            // arrive. Any single success latches the register as present.
            if (diLink5) {
                Object hevMileage = BydDeviceHelper.callGetter(
                        statisticDevice, "getHEVMileageValue");
                if (hevMileage instanceof Number) {
                    int raw = ((Number) hevMileage).intValue();
                    if (isUsableMileage(raw, true)) {
                        b.hevMileageKm((int) Math.round(raw * distanceFactor));
                        hevMileagePresent = true;
                    }
                }
            }
            if (b.hevMileageKm == BydVehicleData.UNAVAILABLE
                    && (hevMileageProbesLeft > 0 || hevMileagePresent)) {
                try {
                    // Manager tier first: on Di 3.0 it is the only path that answers
                    // (see readMileageViaManager), and a hit here must count as a
                    // success so the probe countdown below never retires the register.
                    boolean got = false;
                    int managerRaw = readMileageViaManager(BydFeatureIds.STAT_MILEAGE_HEV, diLink5);
                    if (managerRaw != BydVehicleData.UNAVAILABLE) {
                        b.hevMileageKm((int) Math.round(managerRaw * distanceFactor));
                        got = true;
                    }
                    Object val = got ? null : BydDeviceHelper.callGet(
                            statisticDevice, BydFeatureIds.STAT_MILEAGE_HEV, Integer.class);
                    if (val != null) {
                        int raw = BydDeviceHelper.getIntValue(val);
                        if (raw != BydFeatureIds.BMS_UNAVAILABLE && raw != BydFeatureIds.INVALID_VALUE
                            && raw != BydFeatureIds.INVALID_VALUE_2
                            && isUsableMileage(raw, diLink5)) {
                            b.hevMileageKm((int) Math.round(raw * distanceFactor));
                            got = true;
                        }
                    }
                    if (got) {
                        hevMileagePresent = true;
                    } else if (!hevMileagePresent && --hevMileageProbesLeft == 0) {
                        logger.info("HEV mileage register not reported — no longer polling it");
                    }
                } catch (Exception e) {
                    logger.debug("collectStatistic hevMileage feature ID error: " + e.getMessage());
                    if (!hevMileagePresent && hevMileageProbesLeft > 0) hevMileageProbesLeft--;
                }
            }

            // ============ ELEC CONSUMPTION RATES (kWh/100km) ============
            // The vehicle's own lifetime and last-trip averages, so a displayed
            // rate matches the cluster instead of being re-derived from a coarse
            // SoC delta. Same shape as the fuel PHM reads below. Rail-guarded:
            // outside 0..200 kWh/100km is a sentinel, not data (a road car cannot
            // sustain 200; 0 means the register is unpopulated).
            Object avgElec = BydDeviceHelper.callGetter(statisticDevice, "getTotalElecConPHMValue");
            if (avgElec instanceof Number) {
                double v = ((Number) avgElec).doubleValue();
                if (v > 0 && v <= 200) b.avgElecConPer100Km(v);
            }
            Object lastElec = BydDeviceHelper.callGetter(statisticDevice, "getLastElecConPHMValue");
            if (lastElec instanceof Number) {
                double v = ((Number) lastElec).doubleValue();
                if (v > 0 && v <= 200) b.lastElecConPer100Km(v);
            }

            // ==================== SOC (ELEC PERCENTAGE) ====================
            // Named getter primary, then feature ID fallback
            Object elecPct = BydDeviceHelper.callGetter(statisticDevice, "getElecPercentageValue");
            if (elecPct instanceof Number) {
                double soc = ((Number) elecPct).doubleValue();
                if (isUsablePolledSoc(soc, isDiLink5Vehicle())) {
                    // The on-demand getter returns a COARSE (integer on this trim) SoC,
                    // while the typed onElecPercentageChanged event carries the true
                    // decimal. Don't let an integer poll clobber a fresher decimal that
                    // rounds to the same whole number — otherwise SoC flickers
                    // integer<->decimal every poll cycle. Take the poll only when it
                    // actually moves the rounded value (or nothing has been set yet).
                    double prevSoc = b.socPercent;
                    if (Double.isNaN(prevSoc) || Math.round(prevSoc) != Math.round(soc)) {
                        b.socPercent(soc);
                    }
                }
            }
            if (Double.isNaN(b.socPercent)) {
                try {
                    Object val = BydDeviceHelper.callGet(statisticDevice, BydFeatureIds.STAT_ELEC_PERCENTAGE, Integer.class);
                    if (val != null) {
                        int raw = BydDeviceHelper.getIntValue(val);
                        if (raw != BydFeatureIds.BMS_UNAVAILABLE && raw != BydFeatureIds.INVALID_VALUE
                            && raw != BydFeatureIds.INVALID_VALUE_2
                            && isUsablePolledSoc(raw, isDiLink5Vehicle())) {
                            b.socPercent((double) raw);
                        }
                    }
                } catch (Exception e) {
                    logger.debug("collectStatistic socPercent feature ID error: " + e.getMessage());
                }
            }
            if (isDiLink5Vehicle()) {
                Object remaining = BydDeviceHelper.callGetter(
                        statisticDevice, "getEVRemainingBatteryPower");
                if (remaining instanceof Number) {
                    double kwh = ((Number) remaining).doubleValue();
                    if (kwh >= 0.5 && kwh <= 200.0) b.remainKwh(kwh);
                }
            }

            // ==================== WATER TEMP ====================
            Object waterTemp = BydDeviceHelper.callGetter(statisticDevice, "getWaterTemperature");
            if (waterTemp instanceof Number) {
                int tempC = ((Number) waterTemp).intValue();
                if (isPlausibleWaterTemperature(tempC, isDiLink5Vehicle())) {
                    b.waterTempC(tempC);
                }
            }

            // Fallback: try Engine device if Statistic didn't provide coolant temp.
            // Some firmware only exposes coolant temperature via the Engine device.
            if (b.waterTempC == BydVehicleData.UNAVAILABLE && engineDevice != null) {
                try {
                    String[] coolantGetters = {
                        "getWaterTemperature", "getCoolantTemperature",
                        "getEngineCoolantTemperature", "getEngineWaterTemperature",
                        "getEngineCoolantTemp", "getWaterTemp"
                    };
                    for (String getter : coolantGetters) {
                        Object engineCoolant = BydDeviceHelper.callGetter(engineDevice, getter);
                        if (engineCoolant instanceof Number) {
                            int tempC = ((Number) engineCoolant).intValue();
                            if (tempC >= -50 && tempC <= 200) {
                                b.waterTempC(tempC);
                                break;
                            }
                        }
                    }
                } catch (Exception ignored) {}
            }

            // ==================== TOTAL ELEC CONSUMPTION ====================
            Object totalElec = BydDeviceHelper.callGetter(statisticDevice, "getTotalElecConValue");
            if (totalElec instanceof Number) {
                double value = ((Number) totalElec).doubleValue();
                if (isPlausibleTotalElectricConsumption(value)) {
                    b.totalElecCon(value);
                }
            }

            // ==================== TOTAL FUEL CONSUMPTION ====================
            // Lifetime litres burned. The cumulative statistic register is
            // 0.0..9999.9 L and needs no scaling.
            Object totalFuel = BydDeviceHelper.callGetter(statisticDevice, "getTotalFuelConValue");
            if (totalFuel instanceof Number) {
                double value = ((Number) totalFuel).doubleValue();
                if (isPlausibleTotalFuelConsumption(value, isDiLink5Vehicle())) {
                    b.totalFuelCon(value);
                }
            }

            // ==================== AVG FUEL CONSUMPTION (L/100km) ====================
            // The vehicle's own lifetime average, so our display agrees with the
            // cluster instead of showing a separately-derived figure. SDK range
            // 0.0-51.1, no scaling; anything outside that is a rail, not data.
            // PHEV-gated like the fuel %/range reads below: a BEV whose HAL exposes
            // this getter returns an unpopulated 0.0, and publishing that asserts a
            // real "0.0 L/100km" lifetime average for a car with no engine.
            // 0.0 stays acceptable ON a PHEV (a car that has burned no petrol).
            if (isPhev(b)) {
                Object fuelPhm = BydDeviceHelper.callGetter(statisticDevice, "getTotalFuelConPHMValue");
                if (fuelPhm instanceof Number) {
                    double phm = ((Number) fuelPhm).doubleValue();
                    if (!Double.isNaN(phm) && phm >= 0 && phm <= 51.1) b.avgFuelConPer100Km(phm);
                }
            }

            // ==================== ELECTRIC DRIVING RANGE ====================
            // Named getter primary, feature ID fallback
            // DI5 statistic getters and callbacks report canonical kilometres,
            // independent of the cluster display unit. Legacy generations retain
            // their hardware unit conversion so persisted range history is unchanged.
            Object elecRange = BydDeviceHelper.callGetter(statisticDevice, "getElecDrivingRangeValue");
            if (elecRange instanceof Number) {
                int raw = ((Number) elecRange).intValue();
                if (isPlausibleElectricRange(raw)) {
                    b.elecRangeKm((int) Math.round(raw * distanceFactor));
                }
            }
            if (b.elecRangeKm == BydVehicleData.UNAVAILABLE) {
                try {
                    Object val = BydDeviceHelper.callGet(statisticDevice, BydFeatureIds.STAT_ELEC_DRIVING_RANGE, Integer.class);
                    if (val != null) {
                        int raw = BydDeviceHelper.getIntValue(val);
                        if (raw != BydFeatureIds.BMS_UNAVAILABLE && raw != BydFeatureIds.INVALID_VALUE
                            && raw != BydFeatureIds.INVALID_VALUE_2
                            && isPlausibleElectricRange(raw)) {
                            b.elecRangeKm((int) Math.round(raw * distanceFactor));
                        }
                    }
                } catch (Exception e) {
                    logger.debug("collectStatistic elecRange feature ID error: " + e.getMessage());
                }
            }

            // ==================== FUEL PERCENTAGE & FUEL RANGE (PHEV only) ====================
            // BEVs return bogus CAN bus values for fuel (e.g. constant 62% on a Seal).
            boolean isPhev = isPhev(b);

            // ==================== FUEL DRIVING RANGE (PHEV only) ====================
            // The BYD SDK documents getFuelDrivingRangeValue() as 0..4095 with 4095
            // as the classic invalid rail. Apply the same generation-specific
            // distance factor as electric range so their sum is coherent.
            if (isPhev) {
                // Named getter primary, feature ID fallback
                Object fuelRange = BydDeviceHelper.callGetter(statisticDevice, "getFuelDrivingRangeValue");
                if (fuelRange instanceof Number) {
                    int raw = ((Number) fuelRange).intValue();
                    // Plausibility is checked on the RAW value (the SDK's own
                    // 0..4095 domain), then converted like elecRangeKm.
                    if (isPlausibleFuelRangeKm(raw)) {
                        b.fuelRangeKm((int) Math.round(raw * distanceFactor));
                    }
                }
                if (b.fuelRangeKm == BydVehicleData.UNAVAILABLE) {
                    try {
                        Object val = BydDeviceHelper.callGet(statisticDevice, BydFeatureIds.STAT_FUEL_DRIVING_RANGE, Integer.class);
                        if (val != null) {
                            int raw = BydDeviceHelper.getIntValue(val);
                            if (raw != BydFeatureIds.BMS_UNAVAILABLE && raw != BydFeatureIds.INVALID_VALUE
                                && raw != BydFeatureIds.INVALID_VALUE_2 && isPlausibleFuelRangeKm(raw)) {
                                b.fuelRangeKm((int) Math.round(raw * distanceFactor));
                            }
                        }
                    } catch (Exception e) {
                        logger.debug("collectStatistic fuelRange feature ID error: " + e.getMessage());
                    }
                }
            }

            // ==================== FUEL PERCENTAGE (PHEV only) ====================
            // SDK range is 0..100 inclusive — 0 is a LEGITIMATE reading (empty
            // tank, or a 1%-quantised gauge that has bottomed out), so the data
            // path accepts >= 0. Rejecting 0 here previously blanked the fuel
            // gauge and silently dropped the fuelPct×tank cost fallback exactly
            // when a driver most needs to see it. (computeIsPhev separately still
            // requires > 0 to call a reading "real" — that guard is about not
            // misclassifying a BEV, and is documented there.) Sentinels are
            // filtered on BOTH paths now.
            if (isPhev) {
                // Named getter primary
                Object fuelPct = BydDeviceHelper.callGetter(statisticDevice, "getFuelPercentageValue");
                if (fuelPct instanceof Number) {
                    int pct = ((Number) fuelPct).intValue();
                    if (pct >= 0 && pct <= 100 && !isBevFuelSentinel(pct)) {
                        b.fuelPercent(pct);
                    }
                }
                // Feature ID fallback
                if (Double.isNaN(b.fuelPercent)) {
                    try {
                        Object val = BydDeviceHelper.callGet(statisticDevice, BydFeatureIds.STAT_FUEL_PERCENTAGE, Integer.class);
                        if (val != null) {
                            int raw = BydDeviceHelper.getIntValue(val);
                            if (raw != BydFeatureIds.BMS_UNAVAILABLE && raw != BydFeatureIds.INVALID_VALUE
                                && raw != BydFeatureIds.INVALID_VALUE_2 && raw >= 0 && raw <= 100
                                && !isBevFuelSentinel(raw)) {
                                b.fuelPercent(raw);
                            }
                        }
                    } catch (Exception e) {
                        logger.debug("Fuel percentage feature ID failed: " + e.getMessage());
                    }
                }
            }

            // Battery temps via get() — intValue - 40 = °C
            collectStatTemp(b, BydFeatureIds.STAT_HIGHEST_BATTERY_TEMP, "high");
            collectStatTemp(b, BydFeatureIds.STAT_LOWEST_BATTERY_TEMP, "low");
            collectStatTemp(b, BydFeatureIds.STAT_AVERAGE_BATTERY_TEMP, "avg");

            // Cell voltages via get() — intValue / 1000.0 = V
            double cellHi = collectStatVoltage(b, BydFeatureIds.STAT_HIGHEST_BATTERY_VOLTAGE, "high");
            double cellLo = collectStatVoltage(b, BydFeatureIds.STAT_LOWEST_BATTERY_VOLTAGE, "low");

            // HV pack voltage, derived from the (accurate) per-cell voltage × series cell count.
            // The statistic-device event 1151336480 (formerly read as pack voltage in decivolts)
            // under-reports on some trims — e.g. on the Seal 82.5 kWh it tracks only ~149 cells'
            // worth (~494 V) while the true pack is ~570 V (verified vs an OBD2 reading of 567 V at
            // 3.294 V/cell). The per-cell voltages read correctly, so pack = avg_cell × N, where N
            // is the pack's series cell count from its nominal capacity (cellCountForCapacity, e.g.
            // 82.5 kWh → 172s) — so this stays correct across BYD models. If capacity isn't known
            // yet (cellCount == 0) we skip the override rather than publish a wrong value.
            if (!Double.isNaN(cellHi) && !Double.isNaN(cellLo)) {
                int cellCount = 0;
                try {
                    at.greenchili.surfmate.abrp.SohEstimator soh =
                        at.greenchili.surfmate.monitor.SocHistoryDatabase.getInstance().getSohEstimator();
                    if (soh != null) {
                        cellCount = at.greenchili.surfmate.abrp.SohEstimator
                            .cellCountForCapacity(soh.getNominalCapacityKwh());
                    }
                } catch (Throwable ignored) {}
                if (cellCount > 0) {
                    b.hvPackVoltage(((cellHi + cellLo) / 2.0) * cellCount);
                }
            }
        } catch (Exception e) {
            logger.debug("collectStatistic error: " + e.getMessage());
        }
    }

    static boolean isUsablePolledSoc(double soc, boolean diLink5) {
        return soc >= (diLink5 ? 1.0 : 0.0) && soc <= 100.0;
    }

    static double statisticDistanceFactor(boolean diLink5, double legacyFactor) {
        return diLink5 ? 1.0 : legacyFactor;
    }

    static boolean isUsableMileage(int value, boolean diLink5) {
        return value >= (diLink5 ? 0 : 1) && value <= 2_000_000;
    }

    /**
     * Read a lifetime-mileage register (EV / HEV) through the system-service manager
     * tier: {@code BYDAutoManager.getInt(statisticDeviceType, featureId)}.
     *
     * <p>On Di 3.0 the per-device statistic reads ({@code getEVMileageValue()},
     * {@code get(featureId)}) throw {@code SecurityException} — they check the
     * signature-level {@code BYDAUTO_STATISTIC_GET} permission in the caller's
     * process — and the throw is swallowed, so the EV/HEV split never populated. The
     * manager forwards the read to BYD's privileged system service, which answers
     * (verified on a Sealion 6 DM-i: EV 8373 + HEV 2141 = total 10514 km). Same
     * mechanism as {@link #readDoorOpenState}.
     *
     * @return the raw register value in the statistic distance unit, or
     *         {@link BydVehicleData#UNAVAILABLE}
     */
    private int readMileageViaManager(int featureId, boolean diLink5) {
        if (statisticDevice == null) return BydVehicleData.UNAVAILABLE;
        int raw = BydManagerChannel.getInt(context, statisticDevice, featureId);
        return isUsableManagerMileage(raw, diLink5) ? raw : BydVehicleData.UNAVAILABLE;
    }

    /**
     * {@link BydManagerChannel#getInt} performs no sentinel filtering, so reject the
     * HAL's not-available encodings (including the 16-bit {@code 65535}) before the
     * plausibility range check.
     */
    static boolean isUsableManagerMileage(int raw, boolean diLink5) {
        return raw != BydFeatureIds.BMS_UNAVAILABLE
                && raw != BydFeatureIds.INVALID_VALUE
                && raw != BydFeatureIds.INVALID_VALUE_2
                && raw != 65535
                && isUsableMileage(raw, diLink5);
    }

    static boolean isPlausibleTotalMileage(double value) {
        return Double.isFinite(value) && value > 0.0 && value <= 9_999_999.9;
    }

    /**
     * Normalize a raw total-distance register to WHOLE cluster units.
     *
     * <p>Some trims report this register in 0.1 units. There is no unit flag to read, so the
     * only available signal is magnitude — see {@link #RAW_TOTAL_MILEAGE_FINE_THRESHOLD}.
     *
     * <p><b>Known limit.</b> Below 100,000 real units a 0.1-unit register is indistinguishable
     * from a whole-unit one and passes through 10x high; the threshold only rescues the high
     * end. This exists so every consumer of the register applies the SAME rule instead of each
     * repeating its own copy — the state this replaced, where the collector applied no rule and
     * the MQTT/ABRP payloads each re-tested the already-converted km value. The calibrated fine
     * register in {@code OdometerReader} is the only path that establishes the unit independently.
     */
    public static double normalizeRawTotalMileage(double raw) {
        return raw >= RAW_TOTAL_MILEAGE_FINE_THRESHOLD ? raw / 10.0 : raw;
    }

    static boolean isPlausibleElectricRange(int value) {
        // 0.1.43.28: 1023/2046/2047 sind Schienen-Platzhalter, keine Reichweite (dann Feature-ID-Rückfall bzw. alter Wert)
        return value >= 0 && value <= 2_000 && !BydVehicleData.reichweitePlatzhalter(value);
    }

    static boolean isPlausibleWaterTemperature(int value, boolean diLink5) {
        return value >= (diLink5 ? 1 : 0) && value <= 200;
    }

    static boolean isPlausibleTotalElectricConsumption(double value) {
        return Double.isFinite(value) && value >= -1_000.0 && value <= 1_676_721.4;
    }

    static boolean isPlausibleTotalFuelConsumption(double value, boolean diLink5) {
        return Double.isFinite(value) && value >= 0.0
                && value <= (diLink5 ? 9_999.9 : 104_857.4);
    }

    private void collectStatTemp(BydVehicleData.Builder b, int featureId, String which) {
        // Probe the primitive widths, INT FIRST. This used to be "try Integer.TYPE, then
        // Integer.class"; callGet now normalizes a wrapper to its primitive (the HAL matches
        // primitives only), which made the second call an identical retry of the first.
        //
        // The intFirst flag is load-bearing, not a preference: BYDAutoEventValue carries
        // independent intValue/doubleValue fields, the HAL fills only the requested one, and
        // getIntValue below always reads intValue. A Double-first ladder that won here would
        // leave intValue at its default 0 — and 0 is IN BAND for this scale (raw 0 → -40 °C),
        // so it would sail through the range check and publish -40 °C for a perfectly normal
        // pack, which also silently blocks SOH calibration (it needs 15-35 °C).
        Object val = BydDeviceHelper.callGetProbing(statisticDevice, featureId, true);
        if (val == null) return;
        int raw = BydDeviceHelper.getIntValue(val);
        if (raw == BydFeatureIds.BMS_UNAVAILABLE || raw == BydFeatureIds.INVALID_VALUE
            || raw == BydFeatureIds.INVALID_VALUE_2 || raw == Integer.MIN_VALUE) return;
        if (raw < 0 || raw > 120) return;
        // Belt-and-braces against the type/field mismatch described above: if a Double-first
        // probe ever wins here again, intValue reads its default 0, which maps to exactly
        // -40 °C — in band, so the range check would pass it through.
        //
        // Deliberately NOT a blanket `raw == 0 → drop`: -40 °C is the low end of a real
        // reporting range (the MQTT gate below accepts >= -40), so an extreme-cold pack could
        // legitimately read 0 and dropping it would be silent data loss. Instead, only treat 0
        // as suspect when the CORROBORATING evidence says the value never came from intValue:
        // a populated doubleValue alongside a zero intValue is the mismatch signature, whereas
        // a genuine -40 °C reading arrives with doubleValue at its own default.
        if (raw == 0) {
            double asDouble = BydDeviceHelper.getDoubleValue(val);
            if (!Double.isNaN(asDouble) && asDouble != 0.0) {
                logger.debug("collectStatTemp " + which + ": intValue=0 but doubleValue="
                        + asDouble + " — type/field mismatch, discarding");
                return;
            }
        }
        double tempC = raw - 40;
        switch (which) {
            case "high": b.highCellTempC(tempC); break;
            case "low": b.lowCellTempC(tempC); break;
            case "avg": b.avgCellTempC(tempC); break;
        }
        b.cellTempAtMs(System.currentTimeMillis());
    }

    /**
     * True when an ENGINE_POWER reading is the HAL's "no data" placeholder rather than a real
     * power flow, so it must not reach {@code enginePowerKw}.
     *
     * <p><b>Why {@code -1} specifically.</b> A device capture on a Sealion-class DM-i PHEV
     * (log_X5RRX996, 2026-07-28) reported {@code enginePower resolved=-1.00kW source=featureId
     * raw=-1.0} on ALL 148 samples across 3h41m — spanning a full charge (SOC 97→100%), the
     * charge finishing, and hours of idle. A genuine mechanical power flow cannot hold exactly
     * -1.0 kW to the bit across that; it is an idle/unavailable placeholder. It also sits
     * INSIDE the plausible {@code [-200, 400]} band, so the range check cannot reject it.
     *
     * <p>Why that matters beyond display: {@code -1.0} is more negative than
     * {@code -ENGINE_POWER_DEADBAND} (0.3), so {@link at.greenchili.surfmate.monitor.ChargingDetector}
     * counted it as "current flowing INTO the pack" — permanent phantom charging evidence that
     * could latch L3 on a parked car. Filtering it here fixes the display AND the detector,
     * because both read this one field.
     *
     * <p>Deliberately EXACT equality on a small denylist, not a band: a real engine can
     * legitimately produce -1 kW of regen momentarily, and rejecting a whole band would lose
     * genuine light-regen data. Exact-match on the observed placeholder loses at most one
     * sample per crossing of that value, and the reference OEM app (reference app B) likewise accepts
     * the full signed band with no low-magnitude carve-out. {@code 0.0} is NOT filtered — a
     * genuine idle engine reads exactly 0 and callers already treat 0 as "no flow".
     *
     * @param kw the scaled kW reading (post {@code ×0.1} deciwatt correction)
     */
    static boolean isEnginePowerSentinel(double kw) {
        return kw == -1.0;
    }

    /**
     * Apply the OEM engine-power register's signed scaling rule. Only positive raw values above 100
     * use the 0.1 multiplier; a negative value is already kW and may legitimately be below -100.
     */
    static double scaleEnginePowerKw(double raw) {
        return raw > 100.0 ? raw * 0.1 : raw;
    }

    /**
     * Identity. The cluster charge readout is stored RAW.
     *
     * <p>This used to divide anything above 22 by 100, inferring the unit from the magnitude.
     * That guess is unsound in both directions: the ambiguous band contains both a genuine
     * DC-charging rate (60-500 kW) and a plausible counter value, so no threshold separates
     * them. It was contained by consuming the field on one drivetrain only, which meant the
     * other drivetrain simply lost access to the vehicle's own dash figure.
     *
     * <p>The unit question is now answered by {@link ChargeSourceClassifier} from how the value
     * MOVES across a charge, which is drivetrain-independent and needs no per-trim table. Kept as
     * a named identity function so the intent — "deliberately unscaled" — stays explicit at the
     * call site and in the pinned test.
     */
    static double scaleClusterChargePowerKw(double raw) {
        return raw;
    }

    /** @return the cell voltage in V, or NaN if unavailable/out-of-range. */
    private double collectStatVoltage(BydVehicleData.Builder b, int featureId, String which) {
        // Same as collectStatTemp, including the INT-FIRST ladder — getIntValue below reads
        // BYDAutoEventValue.intValue, so the probe must request the width it will extract.
        // (This method already rejects raw <= 0, so it degraded safely even before that fix.)
        Object val = BydDeviceHelper.callGetProbing(statisticDevice, featureId, true);
        if (val == null) return Double.NaN;
        int raw = BydDeviceHelper.getIntValue(val);
        if (raw == BydFeatureIds.BMS_UNAVAILABLE || raw == BydFeatureIds.INVALID_VALUE
            || raw == BydFeatureIds.INVALID_VALUE_2 || raw == Integer.MIN_VALUE || raw <= 0) return Double.NaN;
        double volts = raw / 1000.0;
        if (volts < 1.0 || volts > 5.0) return Double.NaN;
        switch (which) {
            case "high": b.highCellVoltage(volts); break;
            case "low": b.lowCellVoltage(volts); break;
        }
        return volts;
    }

    /** True when the gun reports DISCONNECTED — a counter's value then stops belonging to this session. */
    static boolean gunOutForSource(BydVehicleData.Builder b) {
        return b.chargingGunState == 1;
    }

    static boolean isPowerExportContext(int gunState, boolean vtolCharging) {
        return vtolCharging || gunState == 5;
    }

    /**
     * Whether a raw charging channel may be offered to the detector.
     *
     * <p>The builder can contain a current synchronous gun-out observation before that same poll is
     * atomically delivered to ChargingDetector. Rejecting here prevents stale source reads later in
     * the poll from briefly reviving L3 against the detector's previous connected-gun snapshot.
     */
    static boolean allowsRawChargingEvidence(int gunState, boolean vtolCharging) {
        return gunState != 1 && !isPowerExportContext(gunState, vtolCharging);
    }

    static boolean isChargingCallbackLifecycleCurrent(
            long bmsVersionAtDispatch, long bmsVersionNow,
            long gunVersionAtDispatch, long gunVersionNow,
            long typeVersionAtDispatch, long typeVersionNow) {
        return bmsVersionAtDispatch == bmsVersionNow
                && gunVersionAtDispatch == gunVersionNow
                && typeVersionAtDispatch == typeVersionNow;
    }

    static boolean allowsEnginePowerCallback(BydVehicleData current, double powerKw,
                                             boolean accOn,
                                             long gunVersionAtDispatch, long gunVersionNow,
                                             long rateClearVersionAtDispatch,
                                             long rateClearVersionNow) {
        return allowsEnginePowerCallback(
                current, powerKw, accOn,
                0L, 0L,
                gunVersionAtDispatch, gunVersionNow,
                0L, 0L,
                rateClearVersionAtDispatch, rateClearVersionNow);
    }

    static boolean allowsEnginePowerCallback(
            BydVehicleData current, double powerKw, boolean accOn,
            long bmsVersionAtDispatch, long bmsVersionNow,
            long gunVersionAtDispatch, long gunVersionNow,
            long typeVersionAtDispatch, long typeVersionNow,
            long rateClearVersionAtDispatch, long rateClearVersionNow) {
        return allowsEnginePowerCallback(
                current, powerKw, accOn,
                bmsVersionAtDispatch, bmsVersionNow,
                gunVersionAtDispatch, gunVersionNow,
                typeVersionAtDispatch, typeVersionNow,
                rateClearVersionAtDispatch, rateClearVersionNow,
                0L, false);
    }

    static boolean allowsEnginePowerCallback(
            BydVehicleData current, double powerKw, boolean accOn,
            long bmsVersionAtDispatch, long bmsVersionNow,
            long gunVersionAtDispatch, long gunVersionNow,
            long typeVersionAtDispatch, long typeVersionNow,
            long rateClearVersionAtDispatch, long rateClearVersionNow,
            long observedAtMs, boolean coherentPostFinishedRateProof) {
        if (current == null) return false;
        if (powerKw >= 0.0) return true;
        if (!isChargingCallbackLifecycleCurrent(
                    bmsVersionAtDispatch, bmsVersionNow,
                    gunVersionAtDispatch, gunVersionNow,
                    typeVersionAtDispatch, typeVersionNow)
                || rateClearVersionAtDispatch != rateClearVersionNow) {
            return false;
        }
        return allowsEnginePowerObservation(
                current.chargingState, current.chargingGunState, current.vtolCharging,
                powerKw, accOn, isTerminalChargingBarrierActive(),
                current.chargingStateAtMs, observedAtMs,
                coherentPostFinishedRateProof);
    }

    /**
     * A negative engine-power level is charging evidence only while the matching charging lifecycle
     * is still live. FINISHED with the gun left connected is especially important: affected PHEVs
     * keep returning the final -3 kW register level, and writing it through the builder would give it
     * a new timestamp on every poll even though no new power observation occurred.
     */
    static boolean allowsEnginePowerObservation(
            int chargingState, int chargingGunState, boolean vtolCharging,
            double powerKw, boolean accOn, boolean terminalBarrierActive) {
        return allowsEnginePowerObservation(
                chargingState, chargingGunState, vtolCharging,
                powerKw, accOn, terminalBarrierActive,
                0L, 0L, false);
    }

    static boolean allowsEnginePowerObservation(
            int chargingState, int chargingGunState, boolean vtolCharging,
            double powerKw, boolean accOn, boolean terminalBarrierActive,
            long chargingStateAtMs, long observedAtMs,
            boolean coherentPostFinishedRateProof) {
        if (powerKw >= 0.0) return true;
        boolean chargingConnection = chargingGunState == 2
                || chargingGunState == 3 || chargingGunState == 4;
        boolean chargingContext = chargingConnection || !accOn;
        if (chargingContext
                && (terminalBarrierActive || isTerminalChargingState(chargingState))) {
            // FINISHED can precede the physical end of a connected PHEV taper. The terminal edge
            // clears every pre-FINISHED rate first; only an engine observation that began strictly
            // afterward and has a separate fresh post-FINISHED rate observation may re-enter.
            return chargingState == 2
                    && chargingConnection
                    && !vtolCharging
                    && powerKw < -ENGINE_POWER_CHARGING_DEADBAND
                    && chargingStateAtMs > 0L
                    && observedAtMs > chargingStateAtMs
                    && coherentPostFinishedRateProof;
        }
        // Negative power with ACC on and no charging connection is ordinary regenerative driving.
        // With ACC off it must still have a non-disconnected, non-export charging context.
        return accOn || allowsRawChargingEvidence(chargingGunState, vtolCharging);
    }

    static boolean isCoherentPostFinishedRateProof(
            double rate, long rateObservedAtMs,
            long finishedAtMs, long engineObservedAtMs, long nowMs) {
        return Double.isFinite(rate) && rate > 0.1
                && finishedAtMs > 0L
                && rateObservedAtMs > finishedAtMs
                && engineObservedAtMs > finishedAtMs
                && nowMs >= rateObservedAtMs
                && nowMs >= engineObservedAtMs
                && nowMs - rateObservedAtMs <= POST_FINISHED_RATE_PROOF_FRESHNESS_MS
                && nowMs - engineObservedAtMs <= POST_FINISHED_RATE_PROOF_FRESHNESS_MS
                && Math.abs(engineObservedAtMs - rateObservedAtMs)
                        <= POST_FINISHED_RATE_PROOF_FRESHNESS_MS;
    }

    static boolean hasCoherentPostFinishedRateProof(
            BydVehicleData current, long engineObservedAtMs) {
        if (current == null || current.chargingState != 2
                || current.chargingStateAtMs <= 0L) {
            return false;
        }
        long nowMs = System.currentTimeMillis();
        return ChargeSourceClassifier.isRate(ChargeSourceClassifier.SRC_CLUSTER)
                        && isCoherentPostFinishedRateProof(
                                current.clusterChargePowerKw,
                                current.clusterChargePowerAtMs,
                                current.chargingStateAtMs, engineObservedAtMs, nowMs)
                || ChargeSourceClassifier.isRate(ChargeSourceClassifier.SRC_DEVICE)
                        && isCoherentPostFinishedRateProof(
                                current.chargingPowerKw,
                                current.chargingPowerAtMs,
                                current.chargingStateAtMs, engineObservedAtMs, nowMs)
                || ChargeSourceClassifier.isRate(ChargeSourceClassifier.SRC_EXTERNAL)
                        && isCoherentPostFinishedRateProof(
                                current.externalChargingPowerKw,
                                current.externalChargingPowerAtMs,
                                current.chargingStateAtMs, engineObservedAtMs, nowMs)
                || isCoherentPostFinishedRateProof(
                        current.chargePowerKw,
                        current.chargePowerAtMs,
                        current.chargingStateAtMs, engineObservedAtMs, nowMs);
    }

    /** Explicit BMS states during which source behavior must not train the rate/counter classifier. */
    static boolean shouldClassifyChargingSource(int chargingState) {
        return chargingState != 0
                && chargingState != 2
                && chargingState != 3
                && chargingState != 4
                && chargingState != 5
                && chargingState != 6
                && chargingState != 7
                && chargingState != 8
                && chargingState != 10
                && chargingState != 11
                && chargingState != 12;
    }

    static boolean shouldClassifyChargingSource(int chargingState,
                                                boolean terminalBarrierActive) {
        return !terminalBarrierActive && shouldClassifyChargingSource(chargingState);
    }

    /** Shared raw-domain validation for every ambiguous charging rate/counter accessor. */
    static boolean isRawChargingSourceValueAdmissible(double raw) {
        return Double.isFinite(raw)
                && raw >= 0
                && raw <= RAW_RATE_ENVELOPE_MAX
                && !isChargePowerSentinel(raw);
    }

    /** Drivetrain-aware admission applied before detector/classifier/resolver state can be mutated. */
    static boolean isRawChargingSourceValueAdmissible(double raw, boolean phev) {
        return isRawChargingSourceValueAdmissible(raw)
                && !at.greenchili.surfmate.monitor.ChargeRateResolver
                        .isKnownPhevRawPowerJunk(raw, phev);
    }

    /**
     * Tri-state drivetrain admission for captured PHEV junk signatures. UNKNOWN is intentionally
     * treated like PHEV, not BEV: during startup a PHEV fuel HAL can return BEV sentinels for the
     * entire 60-second cache window, and a persisted RATE/divisor would otherwise turn 359.4 into a
     * plausible measured 3.594 kW before the drivetrain is recognized.
     */
    static boolean isRawChargingSourceValueAdmissible(double raw, int establishedDrivetrain) {
        boolean signatureMustRemainUntrusted =
                establishedDrivetrain != DRIVETRAIN_BEV;
        return isRawChargingSourceValueAdmissible(raw)
                && !at.greenchili.surfmate.monitor.ChargeRateResolver
                        .isKnownPhevRawPowerJunk(raw, signatureMustRemainUntrusted);
    }

    boolean isRawChargingSourceValueAdmissibleForCurrentDrivetrain(double raw) {
        // Refresh/probe first, then consult only the independently established verdict. The ordinary
        // cached boolean can be a provisional startup BEV result and is not sufficient for this gate.
        computeIsPhev();
        return isRawChargingSourceValueAdmissible(raw, establishedDrivetrain);
    }

    /**
     * Source-aware admission. The dedicated charging-device channel has a fixed framework contract
     * and must not inherit the instrument field's captured PHEV junk signatures.
     */
    boolean isRawChargingSourceValueAdmissibleForCurrentDrivetrain(String source, double raw) {
        if (ChargeSourceClassifier.SRC_DEVICE.equals(source)) {
            return Double.isFinite(raw)
                    && raw >= 0.0
                    && raw <= 500.0
                    && !isChargePowerSentinel(raw);
        }
        return isRawChargingSourceValueAdmissibleForCurrentDrivetrain(raw);
    }

    static boolean isValidChargingBmsState(int raw) {
        return raw >= 0 && raw <= 15
                && raw != BydFeatureIds.BMS_UNAVAILABLE
                && raw != BydFeatureIds.INVALID_VALUE
                && raw != BydFeatureIds.INVALID_VALUE_2;
    }

    /**
     * Callback-only BMS levels cannot create a new lifecycle epoch after an authoritative stop.
     * A versioned synchronous poll owns the evidence needed to release that detector barrier.
     */
    static boolean shouldPublishBmsCallbackTransition(
            int previousState, int nextState, boolean terminalBarrierActive) {
        return previousState == nextState || !terminalBarrierActive;
    }

    static boolean isValidChargingGunState(int raw) {
        return raw >= 1 && raw <= 5;
    }

    /** Decode only the documented boolean encodings; non-zero HAL sentinels are unavailable. */
    static Boolean decodePowerIsCharging(Object value) {
        if (value instanceof Boolean) return (Boolean) value;
        if (!(value instanceof Number)) return null;
        double numeric = ((Number) value).doubleValue();
        if (!Double.isFinite(numeric)) return null;
        if (numeric == 0.0) return Boolean.FALSE;
        if (numeric == 1.0) return Boolean.TRUE;
        return null;
    }

    static boolean isChargingPowerCallbackPayload(double power) {
        return Double.isFinite(power)
                && Math.abs(power) <= 500.0
                && !isChargePowerSentinel(power);
    }

    static boolean shouldRetainFreshDevicePowerCallback(
            BydVehicleData current, boolean callbackOwned, long callbackAtMs, long nowMs,
            int chargingState, int gunState, boolean vtolCharging,
            boolean sessionLive, boolean terminalBarrierActive) {
        if (!callbackOwned || current == null
                || !isChargingPowerCallbackPayload(current.chargingPowerKw)
                || current.chargingPowerKw <= 0.1
                || callbackAtMs <= 0L
                || current.chargingPowerAtMs != callbackAtMs
                || nowMs < callbackAtMs
                || nowMs - callbackAtMs > DEVICE_POWER_CALLBACK_MAX_AGE_MS
                || !allowsRawChargingEvidence(gunState, vtolCharging)) {
            return false;
        }
        boolean gunCharging = gunState == 2 || gunState == 3 || gunState == 4;
        if (isTerminalChargingState(chargingState)) {
            return chargingState == 2 && gunCharging;
        }
        return shouldClassifyChargingSource(chargingState, terminalBarrierActive)
                && (gunCharging || sessionLive);
    }

    void clearDevicePowerCallbackOriginLocked() {
        latestDevicePowerCameFromCallback = false;
        lastPositiveDevicePowerCallbackAtMs = 0L;
    }

    boolean retainFreshDevicePowerCallback(BydVehicleData.Builder b) {
        BydVehicleData current = snapshot.get();
        boolean sessionLive = false;
        try {
            sessionLive = at.greenchili.surfmate.monitor.ChargingDetector.getInstance().isCharging();
        } catch (Throwable ignored) {}
        if (!shouldRetainFreshDevicePowerCallback(
                current, latestDevicePowerCameFromCallback,
                lastPositiveDevicePowerCallbackAtMs, System.currentTimeMillis(),
                b.chargingState, b.chargingGunState, b.vtolCharging,
                sessionLive, isTerminalChargingBarrierActive())) {
            clearDevicePowerCallbackOriginLocked();
            return false;
        }
        b.chargingPowerKw(current.chargingPowerKw)
                .chargingPowerAtMs(current.chargingPowerAtMs)
                .chargingPowerChangedAtMs(current.chargingPowerChangedAtMs)
                .chargingPowerLastObservedKw(current.chargingPowerLastObservedKw);
        return true;
    }

    static boolean isExplicitExternalRateStop(
            double power, ChargeSourceClassifier.Kind sourceKind) {
        return sourceKind == ChargeSourceClassifier.Kind.RATE
                && isChargingPowerCallbackPayload(power)
                && power <= 0.1;
    }

    static boolean canPreserveFinishedConnectedRate(String source) {
        return SRC_PACK_SIDE_DIRECT.equals(source) || ChargeSourceClassifier.isRate(source);
    }

    static boolean isTerminalChargingState(int chargingState) {
        return !shouldClassifyChargingSource(chargingState);
    }

    static boolean allowsTerminalCounterTail(int chargingState) {
        return chargingState == 0 || chargingState == 2 || chargingState == 4;
    }

    static boolean shouldObserveRawChargingSignal(int chargingState,
                                                  boolean finishedConnectedRate) {
        return !isTerminalChargingState(chargingState) || finishedConnectedRate;
    }

    static boolean shouldObserveClusterRawChargingSignal(
            int chargingState, int gunState, ChargeSourceClassifier.Kind sourceKind) {
        boolean gunCharging = gunState == 2 || gunState == 3 || gunState == 4;
        boolean finishedConnectedRate = chargingState == 2
                && gunCharging
                && sourceKind == ChargeSourceClassifier.Kind.RATE;
        return shouldObserveRawChargingSignal(chargingState, finishedConnectedRate);
    }

    static boolean isFinalEnergyCounterSource(String source) {
        return ChargeSourceClassifier.SRC_CAPACITY.equals(source)
                || (ChargeSourceClassifier.SRC_EXTERNAL.equals(source)
                    && ChargeSourceClassifier.isCounter(source));
    }

    /**
     * Narrow post-unplug admission for the manager's bounded final-counter drain.
     *
     * <p>This is accounting-only. Callers must return immediately after forwarding so the value
     * cannot reach detector evidence, source classification, or the generic rate slope.
     */
    static boolean allowsFinalCounterDuringLifecycleHold(String source, double raw,
                                                         int gunState, boolean vtolCharging,
                                                         boolean lifecycleHoldActive) {
        ChargeSourceClassifier.Kind sourceKind =
                ChargeSourceClassifier.SRC_CAPACITY.equals(source)
                        ? ChargeSourceClassifier.Kind.COUNTER
                        : ChargeSourceClassifier.kindOf(source);
        return allowsFinalCounterDuringLifecycleHold(
                source, sourceKind, raw, gunState, vtolCharging, lifecycleHoldActive);
    }

    /** Pure overload for pinning source-kind boundaries without persisted classifier state. */
    static boolean allowsFinalCounterDuringLifecycleHold(
            String source, ChargeSourceClassifier.Kind sourceKind, double raw,
            int gunState, boolean vtolCharging, boolean lifecycleHoldActive) {
        boolean finalCounter = ChargeSourceClassifier.SRC_CAPACITY.equals(source)
                || (ChargeSourceClassifier.SRC_EXTERNAL.equals(source)
                    && sourceKind == ChargeSourceClassifier.Kind.COUNTER);
        if (!lifecycleHoldActive || gunState != 1 || vtolCharging
                || !finalCounter) {
            return false;
        }
        if (!Double.isFinite(raw) || raw < 0 || isChargePowerSentinel(raw)) return false;
        if (ChargeSourceClassifier.SRC_CAPACITY.equals(source)) {
            return raw <= CHARGING_CAPACITY_MAX_KWH;
        }
        // The external counter has a wider captured register, but values above 500 are outside the
        // DB/resolver counter domain and must not enter an open row merely because a hold exists.
        return raw <= 500.0;
    }

    private static boolean isChargingLifecycleHoldActive() {
        try {
            return at.greenchili.surfmate.monitor.SocHistoryDatabase.getInstance()
                    .isChargingLifecycleHoldActive();
        } catch (Throwable ignored) {
            return false;
        }
    }

    static boolean isTerminalChargingBarrierActive() {
        try {
            return at.greenchili.surfmate.monitor.ChargingDetector.getInstance()
                    .isTerminalSessionBarrierActive();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Feed an accounting-only final counter directly to the open DB row. */
    static void forwardFinalEnergyCounterToDatabase(String source, double raw) {
        try {
            at.greenchili.surfmate.monitor.SocHistoryDatabase.getInstance()
                    .onChargeCounterObserved(source, raw);
        } catch (Throwable ignored) {}
    }

    static boolean forwardFinalCounterAfterGunOut(String source, double raw,
                                                          int gunState, boolean vtolCharging) {
        if (!allowsFinalCounterDuringLifecycleHold(
                source, raw, gunState, vtolCharging, isChargingLifecycleHoldActive())) {
            return false;
        }
        forwardFinalEnergyCounterToDatabase(source, raw);
        return true;
    }

    /** Feed a known kWh counter to the scale yardstick and the open session, without classification. */
    static void forwardEnergyCounterObservation(String source, double raw) {
        try {
            at.greenchili.surfmate.monitor.ChargeRateResolver.observeCounterForScale(source, raw);
        } catch (Throwable ignored) {}
        forwardFinalEnergyCounterToDatabase(source, raw);
    }

    static CounterObservationRoute counterObservationRoute(
            String source, ChargeSourceClassifier.Kind sourceKind) {
        if (ChargeSourceClassifier.SRC_CAPACITY.equals(source)) {
            return CounterObservationRoute.SCALE_AND_DATABASE;
        }
        if (!ChargeSourceClassifier.SRC_EXTERNAL.equals(source)) {
            return CounterObservationRoute.NONE;
        }
        // UNKNOWN is provisional only, and RATE must reach the DB once so it can discard any held
        // provisional baseline. Neither may enter the counter scale/energy path.
        return sourceKind == ChargeSourceClassifier.Kind.COUNTER
                ? CounterObservationRoute.SCALE_AND_DATABASE
                : CounterObservationRoute.DATABASE_ONLY;
    }

    static void forwardCounterObservation(
            String source, ChargeSourceClassifier.Kind sourceKind, double raw) {
        CounterObservationRoute route = counterObservationRoute(source, sourceKind);
        if (route == CounterObservationRoute.SCALE_AND_DATABASE) {
            forwardEnergyCounterObservation(source, raw);
        } else if (route == CounterObservationRoute.DATABASE_ONLY) {
            forwardFinalEnergyCounterToDatabase(source, raw);
        }
    }
}
