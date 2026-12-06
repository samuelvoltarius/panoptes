package at.greenchili.surfmate.surveillance;

import at.greenchili.surfmate.daemon.CameraDaemon;
import at.greenchili.surfmate.monitor.GpsMonitor;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * SafeLocationManager — Singleton geofence manager.
 *
 * Responsibilities:
 * 1. CRUD for safe location zones (max 10)
 * 2. Haversine distance check against current GPS
 * 3. Zone transition detection (enter/leave) with camera lifecycle control
 * 4. Persistence to config file (cross-UID accessible)
 *
 * GPS Integration:
 * - Called by GpsMonitor.updateFromIpc() on every location update (~2s)
 * - Caches result to avoid redundant Haversine math
 * - On zone transition: enables/disables surveillance via CameraDaemon
 *
 * Thread Safety:
 * - CopyOnWriteArrayList for zone list (reads >> writes)
 * - volatile for cached state
 */
public class SafeLocationManager {

    private static final String TAG = "SafeLocation";
    private static final String CONFIG_FILE = at.greenchili.surfmate.util.DaemonStorage.rebase("/data/user_de/0/com.android.shell/surfmate/safe_locations.json");
    private static final int MAX_ZONES = 10;
    private static final double EARTH_RADIUS_M = 6_371_000.0;
    // Exit-hysteresis margin (m). Once inside a zone, the car must move beyond
    // radius + this to be considered "left", so GPS jitter can't flap enter/leave at
    // the boundary. Sized to cover typical GPS error, which matters most for small
    // (down to 15m) zones. Entry uses the exact radius (no early trigger).
    private static final int HYSTERESIS_M = 20;

    private static volatile SafeLocationManager instance;

    private final CopyOnWriteArrayList<SafeLocation> zones = new CopyOnWriteArrayList<>();
    private volatile boolean featureEnabled = true;
    // Suppression axis: true only when surveillance should be held off here
    // (feature toggle ON + inside a zone whose own switch is ON). Drives the
    // camera lifecycle. See onLocationUpdate for the two-axis contract.
    private volatile boolean cachedInSafeZone = false;
    // Identity axis: name of the zone the car is inside (ANY zone, regardless of
    // either toggle), or null when outside all. Drives the locationZone automation
    // event, notification labels, and hysteresis tracking.
    private volatile String cachedZoneName = null;
    private volatile double cachedDistanceM = Double.MAX_VALUE;

    private SafeLocationManager() {}

    public static SafeLocationManager getInstance() {
        if (instance == null) {
            synchronized (SafeLocationManager.class) {
                if (instance == null) {
                    instance = new SafeLocationManager();
                }
            }
        }
        return instance;
    }

    /** Load zones from config file. Call once at daemon startup. */
    public void init() {
        loadFromFile();
        CameraDaemon.log(TAG + ": Initialized with " + zones.size() + " zones, feature=" + featureEnabled);
        gemerktenStandortPruefen();
    }

    // ========================================================================
    // ZONE CRUD
    // ========================================================================

    public SafeLocation addZone(String name, double lat, double lng, int radiusM) {
        if (zones.size() >= MAX_ZONES) {
            CameraDaemon.log(TAG + ": Max zones reached (" + MAX_ZONES + ")");
            return null;
        }
        SafeLocation zone = new SafeLocation(name, lat, lng, radiusM);
        zones.add(zone);
        saveToFile();
        invalidateGeoCacheNear(lat, lng, radiusM);
        // Re-evaluate immediately — maybe we just added a zone we're inside
        reevaluateZone();
        CameraDaemon.log(TAG + ": Added zone '" + name + "' at " + lat + "," + lng + " r=" + radiusM + "m");
        return zone;
    }

    public boolean updateZone(String id, JSONObject updates) {
        for (SafeLocation zone : zones) {
            if (zone.getId().equals(id)) {
                // Capture pre-edit centroid so we can sweep BOTH the old and
                // new locations from the geocache. A zone moved 5 km away
                // would otherwise leave a stale public-address row at the
                // old centroid.
                double oldLat = zone.getLatitude();
                double oldLng = zone.getLongitude();
                int oldRad = zone.getRadiusMeters();
                if (updates.has("name")) zone.setName(updates.optString("name"));
                if (updates.has("lat")) zone.setLatitude(updates.optDouble("lat"));
                if (updates.has("lng")) zone.setLongitude(updates.optDouble("lng"));
                if (updates.has("radiusM")) zone.setRadiusMeters(updates.optInt("radiusM"));
                if (updates.has("enabled")) zone.setEnabled(updates.optBoolean("enabled"));
                saveToFile();
                invalidateGeoCacheNear(oldLat, oldLng, oldRad);
                invalidateGeoCacheNear(zone.getLatitude(), zone.getLongitude(),
                        zone.getRadiusMeters());
                reevaluateZone();
                return true;
            }
        }
        return false;
    }

    public boolean removeZone(String id) {
        for (SafeLocation zone : zones) {
            if (zone.getId().equals(id)) {
                double zLat = zone.getLatitude();
                double zLng = zone.getLongitude();
                int zRad = zone.getRadiusMeters();
                zones.remove(zone);
                saveToFile();
                invalidateGeoCacheNear(zLat, zLng, zRad);
                reevaluateZone();
                CameraDaemon.log(TAG + ": Removed zone '" + zone.getName() + "'");
                return true;
            }
        }
        return false;
    }

    /**
     * Drop any geocache rows whose centroid is near a SafeLocation we just
     * added/edited/removed so a stale public address can't shadow the new
     * SafeZone label. Reflective dispatch keeps SafeLocationManager free of
     * a hard compile-time dep on the geo package — the resolver may not be
     * loaded in trimmed builds (e.g. unit-test classpath).
     */
    private void invalidateGeoCacheNear(double lat, double lng, int radiusM) {
        try {
            Class<?> cls = Class.forName("at.greenchili.surfmate.geo.GeoCache");
            Object inst = cls.getMethod("getInstance").invoke(null);
            cls.getMethod("invalidateNear", double.class, double.class, double.class)
                    .invoke(inst, lat, lng, (double) radiusM);
        } catch (Throwable ignored) {
            // GeoCache not on classpath / not yet initialised — safe to skip.
        }
    }

    public List<SafeLocation> getZones() {
        return new ArrayList<>(zones);
    }

    // 0.1.19 (ORTE_VERTRAG §5, Leser-Umstellung): die Geofence-Prüfung liest die Ortsliste (Abschnitt "orte" der
    // gemeinsamen Konfiguration, damit in jedem Daemon-Prozess aktuell), nicht mehr die Datei. getZones() bleibt die
    // Datei (alter Speicher, Spiegel und alte API). Noch nicht migriert bzw. unlesbar → Datei wie bisher.
    private static final long ORTE_CACHE_MS = 5_000L;
    private volatile List<SafeLocation> orteZonen;
    private volatile long orteZonenAm;

    /** Zonen für die Geofence-Prüfung (Ortsliste, sonst Datei). */
    List<SafeLocation> geofenceZonen() {
        long jetzt = System.nanoTime() / 1_000_000L;
        List<SafeLocation> c = orteZonen;
        if (c != null && jetzt - orteZonenAm < ORTE_CACHE_MS) return c;
        List<SafeLocation> l = ausOrten(at.greenchili.surfmate.orte.OrteDaemon.abschnittOhneAbgleich(), zones);
        if (l == null) l = new ArrayList<>(zones);
        orteZonen = l;
        orteZonenAm = jetzt;
        return l;
    }

    /** Rein: Zonen aus dem Abschnitt {@code orte} (null = nicht migriert/unlesbar → Datei). */
    static List<SafeLocation> ausOrten(JSONObject orte, List<SafeLocation> datei) {
        try {
            if (orte == null || !orte.optBoolean("migriert", false) || orte.optJSONArray("liste") == null) return null;
            JSONArray alt = new JSONArray();
            for (SafeLocation z : datei) {
                alt.put(new JSONObject().put("id", z.getId()).put("name", z.getName()).put("lat", z.getLatitude())
                        .put("lon", z.getLongitude()).put("r", z.getRadiusMeters()).put("an", z.isEnabled()));
            }
            JSONObject sp = orte.optJSONObject("spiegel");
            JSONArray rz = at.greenchili.surfmate.orte.Orte.ruheZonen(orte.getJSONArray("liste"), alt,
                    sp == null ? null : sp.optJSONArray("ruhe"));
            List<SafeLocation> l = new ArrayList<>();
            for (int i = 0; i < rz.length(); i++) {
                JSONObject z = rz.getJSONObject(i);
                l.add(new SafeLocation(new JSONObject().put("id", z.optString("id")).put("name", z.optString("name"))
                        .put("lat", z.optDouble("lat")).put("lng", z.optDouble("lon")).put("radiusM", z.optInt("r"))
                        .put("enabled", z.optBoolean("an", true))));
            }
            return l;
        } catch (Throwable t) {
            return null;
        }
    }

    public void setFeatureEnabled(boolean enabled) {
        this.featureEnabled = enabled;
        saveToFile();
        reevaluateZone();
        CameraDaemon.log(TAG + ": Feature " + (enabled ? "enabled" : "disabled"));
    }

    public boolean isFeatureEnabled() { return featureEnabled; }

    // ========================================================================
    // GEOFENCE CHECK — Haversine
    // ========================================================================

    /**
     * Should surveillance be suppressed at the current position? True only when the
     * master feature toggle is ON and the car is inside a zone whose own switch is ON.
     * Uses cached result — updated on every GPS tick via onLocationUpdate(). The
     * redundant featureEnabled guard covers the no-GPS window where a toggle flip
     * can't trigger a recompute (reevaluateZone needs a fix).
     *
     * <p>NOT the same as "is the car at a named location" — use
     * {@link #getCurrentZoneName()} for that; it ignores both toggles.
     */
    public boolean isInSafeZone() {
        return featureEnabled && cachedInSafeZone;
    }

    /**
     * Name of the zone the car is currently inside (any zone, independent of the
     * surveillance feature toggle and the per-zone switch), or null when outside all.
     */
    public String getCurrentZoneName() { return cachedZoneName; }
    public double getDistanceToNearestZone() { return cachedDistanceM; }

    /**
     * Called by GpsMonitor on every IPC location update (~2s).
     * Performs Haversine check and triggers zone transitions.
     *
     * <p>DECOUPLED AXES — one geometry pass feeds two independent consumers:
     * <ul>
     *   <li><b>Zone identity</b> (which zone is the car in?) — computed over ALL
     *       zones, regardless of the surveillance feature toggle AND the per-zone
     *       enabled switch. Drives the {@code locationZone} automation event,
     *       {@link #getCurrentZoneName()} labels, and status JSON. A zone the user
     *       switched off for camera suppression still names the place the car is
     *       parked, and an automation on that zone must keep firing.</li>
     *   <li><b>Surveillance suppression</b> (should the sentry stay off here?) —
     *       requires the master feature toggle ON and the matched zone's own
     *       enabled switch ON. Only this axis touches the camera lifecycle
     *       (onEntered/LeftSafeZone).</li>
     * </ul>
     */
    public void onLocationUpdate(double lat, double lng) {
        final List<SafeLocation> zones = geofenceZonen();
        if (zones.isEmpty()) {
            cachedZoneName = null;
            cachedDistanceM = Double.MAX_VALUE;
            if (cachedInSafeZone) {
                // All zones removed while suppressing here
                cachedInSafeZone = false;
                onLeftSafeZone();
            }
            // No zones = outside every zone. Publish "none" so an automation whose
            // last committed state was a zone name doesn't stay stale forever after
            // the user deletes that zone. Automations.update dedups, so this is free.
            publishLocationEvent(null);
            return;
        }

        String prevZoneName = cachedZoneName;
        SafeLocation matchedEnabled = null;   // preferred: also suppresses surveillance
        SafeLocation matchedDisabled = null;  // identity-only match (per-zone toggle off)
        double nearestDist = Double.MAX_VALUE;

        for (SafeLocation zone : zones) {
            double dist = haversine(lat, lng, zone.getLatitude(), zone.getLongitude());
            if (dist < nearestDist) {
                nearestDist = dist;
            }
            // Exit hysteresis: once inside a zone, keep it "inside" until the car is
            // beyond radius + HYSTERESIS_M. This stops GPS jitter (±5-20m) from
            // flapping enter/leave at the boundary — critical now that the radius can
            // be as small as 15m (≤ typical GPS error), which would otherwise churn
            // the camera lifecycle and spam location automations on every ~2s tick.
            // Entry still uses the exact radius, so a zone never triggers early.
            // Keyed off cachedZoneName (== prevZoneName) alone — a non-null cached zone
            // name already means "we resolved inside that zone last tick", which is the
            // hysteresis precondition. One shared tracker means toggling either the
            // feature or a zone while parked in the hysteresis annulus can't reset it
            // and spuriously fire a leave.
            boolean isCurrent = zone.getName() != null && zone.getName().equals(prevZoneName);
            double effectiveRadius = isCurrent ? zone.getRadiusMeters() + HYSTERESIS_M : zone.getRadiusMeters();
            if (dist <= effectiveRadius) {
                if (zone.isEnabled()) {
                    matchedEnabled = zone;
                    nearestDist = dist;
                    break;  // Inside an enabled zone — that's enough for both axes
                }
                // Overlapping zones: keep scanning for an ENABLED match so a disabled
                // zone can't shadow an enabled one for the suppression axis. First
                // disabled hit still wins identity if no enabled zone matches.
                if (matchedDisabled == null) matchedDisabled = zone;
            }
        }

        SafeLocation current = matchedEnabled != null ? matchedEnabled : matchedDisabled;
        String zoneName = current != null ? current.getName() : null;
        cachedZoneName = zoneName;
        cachedDistanceM = nearestDist;

        // Suppression axis: master toggle AND the matched zone's own switch.
        boolean wasSuppressing = cachedInSafeZone;
        boolean nowSuppressing = featureEnabled && matchedEnabled != null;
        cachedInSafeZone = nowSuppressing;
        if (!wasSuppressing && nowSuppressing) {
            onEnteredSafeZone(zoneName);
        } else if (wasSuppressing && !nowSuppressing) {
            onLeftSafeZone();
        }

        // Identity axis: publish the geofence event for automations on EVERY tick,
        // independent of both toggles. Free/no-op when no automation is enabled.
        publishLocationEvent(zoneName);
    }

    /**
     * Publish the current geofence zone to automations. Uses the zone name, or "none"
     * when outside every zone. Called on every location tick, independent of the
     * surveillance feature toggle and the per-zone enabled switch.
     *
     * <p>We deliberately do NOT keep a local "last value" dedup latch here.
     * {@link at.greenchili.surfmate.automation.Automations#update} is the single source of
     * truth: it is a no-op when no automation is enabled, and it commits + fires ONLY
     * on a real value transition (atomic compare-and-set on the shared state map). A
     * local latch in front of it was subtly wrong — it advanced even while update()
     * early-returned on the disabled feature, so the state map never got seeded and the
     * FIRST real transition after a location automation was enabled got swallowed by
     * the null→X seed guard. Re-publishing the same value every tick (exactly what the
     * WiFi/Bluetooth events do) is free — update() dedups — and correct across the
     * disabled→enabled boundary. Best-effort — never let an automation-layer hiccup
     * disturb the surveillance geofence.
     */
    private void publishLocationEvent(String zoneName) {
        String value = zoneName != null ? zoneName : "none";
        try {
            at.greenchili.surfmate.automation.Automations.update(
                    at.greenchili.surfmate.automation.condition.BydEvent.LOCATION_ZONE, value);
        } catch (Throwable ignored) {}
    }

    /** Force re-evaluation with current GPS (after zone add/remove/toggle). */
    private void reevaluateZone() {
        GpsMonitor gps = GpsMonitor.getInstance();
        if (gps.hasLocation()) {
            onLocationUpdate(gps.getLatitude(), gps.getLongitude());
        }
    }

    /**
     * P4 ({@link RuhezonePause}): Nachprüfung. Steht das Auto in einer aktiven Ruhezone, der Wächter ist aber scharf
     * (Kante kam während des Scharfschaltens oder ein anderer Weg schaltete scharf), wird er genau wie beim Eintritt in
     * die Zone pausiert. Die Absicht des Nutzers bleibt (Schalter unverändert), beim Verlassen schaltet die Zone wieder
     * scharf.
     *
     * @return true, wenn pausiert wurde
     */
    public boolean nachpruefen(String quelle) {
        boolean scharf;
        try {
            at.greenchili.surfmate.surveillance.GpuSurveillancePipeline p = CameraDaemon.getGpuPipeline();
            scharf = p != null && p.isSurveillanceMode();
        } catch (Throwable t) {
            return false;
        }
        if (!RuhezonePause.mussPausieren(isInSafeZone(), scharf)) return false;
        CameraDaemon.log(TAG + ": NACHPRUEFUNG (" + quelle + ") — Wächter scharf in Ruhezone, pausiere");
        onEnteredSafeZone(cachedZoneName);
        return true;
    }

    /**
     * P4: Gemerkter Standort nach dem Kern-Neustart. Bisher wusste die Zone bis zum ersten Live-Fix nichts; jetzt zählt der
     * gemerkte Standort, wenn er frisch genug ist ({@link RuhezonePause#cacheBrauchbar}). Ohne Zonen oder zu alt: nichts.
     */
    public void ausGemerktemStandort(double lat, double lng, long fixZeitMs) {
        if (!RuhezonePause.cacheBrauchbar(fixZeitMs, System.currentTimeMillis())) return;
        if (lat == 0.0 && lng == 0.0) return;
        if (geofenceZonen().isEmpty()) return;
        CameraDaemon.log(TAG + ": gemerkter Standort nach Start geprüft (Alter "
                + Math.max(0, (System.currentTimeMillis() - fixZeitMs) / 60_000L) + " min)");
        onLocationUpdate(lat, lng);
    }

    /** P4: nach dem Laden der Zonen den gemerkten Standort prüfen (Reihenfolge der Inits egal). */
    private void gemerktenStandortPruefen() {
        try {
            GpsMonitor.GpsFixSnapshot fix = GpsMonitor.getInstance().getFixSnapshot();
            if (fix != null && fix.hasLocation() && fix.loadedFromCache) {
                ausGemerktemStandort(fix.latitude, fix.longitude, fix.lastUpdate);
            }
        } catch (Throwable ignored) {
        }
    }

    // ========================================================================
    // ZONE TRANSITIONS — Camera Lifecycle Control
    // ========================================================================

    private void onEnteredSafeZone(String zoneName) {
        CameraDaemon.log(TAG + ": ENTERED safe zone '" + zoneName + "' — suppressing surveillance");
        // Only act when the pipeline is actually in SURVEILLANCE mode. The
        // pipeline is shared with CONTINUOUS / DRIVE_MODE / PROXIMITY_GUARD
        // recording — driving home with ACC ON + CONTINUOUS recording would
        // otherwise have its recording torn down here.
        at.greenchili.surfmate.surveillance.GpuSurveillancePipeline pipeline = CameraDaemon.getGpuPipeline();
        if (pipeline != null && pipeline.isSurveillanceMode()) {
            // OEM-PARITY: dilink4 keeps the pipeline alive on safe-zone
            // entry — only flip sentry off. oem has no safe-zone feature
            // but its analogous "pause sentry" logic never closes the
            // AVMCamera. Closing the camera here triggers the same
            // close+reopen race that produces all-zero frames on byd_apa.
            //
            // disableSurveillance() (GpuSurveillancePipeline) only sets
            // sentry.disable() + currentMode=Mode.IDLE; it does not touch
            // the camera handle. The pipeline stays alive; the next
            // safe-zone exit re-arms sentry on the live pipeline.
            pipeline.disableSurveillance();
            boolean dilink4 = false;
            try {
                dilink4 = at.greenchili.surfmate.daemon.CameraDaemon.isDilink4ModeActiveStatic();
            } catch (Throwable ignored) {}
            if (!dilink4) {
                pipeline.stop();
            } else {
                CameraDaemon.log(TAG + ": dilink4 oem-parity — keeping pipeline alive on safe-zone entry");
            }
            CameraDaemon.setSafeZoneSuppressed(true);
        } else {
            // Pipeline is busy with continuous / drive recording, or idle. Just
            // mark the suppression flag so when ACC eventually turns off and
            // would have armed sentry, CameraDaemon's ACC-OFF handler skips it.
            CameraDaemon.setSafeZoneSuppressed(true);
        }
        // OEM Dashcam: surv-axis suppression just changed. The OEM resolver
        // reads SafeLocationManager.isInSafeZone() into survSuppressed, so
        // a recalc will re-evaluate keepWarmSurv / surv=continuous and tear
        // down the pipeline here if surveillance was the only consumer.
        // Recording-axis (rec=continuous/smart) is unaffected by safe zones,
        // matching pano dashcam recording behavior.
        try {
            at.greenchili.surfmate.server.OemDashcamApiHandler.scheduleLifecycleRecalc();
        } catch (Throwable ignored) {}
    }

    private void onLeftSafeZone() {
        CameraDaemon.log(TAG + ": LEFT safe zone — resuming surveillance");
        if (CameraDaemon.isSafeZoneSuppressed()) {
            CameraDaemon.setSafeZoneSuppressed(false);
            // Check persisted config — only restart if user actually wants surveillance
            if (at.greenchili.surfmate.config.UnifiedConfigManager.isSurveillanceEnabled()) {
                CameraDaemon.enableSurveillance();   // fires OEM recalc internally
            }
        }
        // OEM Dashcam: SAME recalc that onEnteredSafeZone does, regardless of
        // whether enableSurveillance fired (it early-returns when ACC is ON or
        // master toggle is off). Symmetric with the entered-zone path so the
        // OEM resolver is guaranteed to re-evaluate inSafeZone on every
        // boundary crossing — driving out of zone with ACC still ON would
        // otherwise leave OEM resolver state stale until the next ACC OFF.
        try {
            at.greenchili.surfmate.server.OemDashcamApiHandler.scheduleLifecycleRecalc();
        } catch (Throwable ignored) {}
    }

    // ========================================================================
    // HAVERSINE FORMULA
    // ========================================================================

    /**
     * Calculate great-circle distance between two GPS coordinates.
     * @return distance in meters
     */
    public static double haversine(double lat1, double lng1, double lat2, double lng2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLng = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                 + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                 * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        double c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
        return EARTH_RADIUS_M * c;
    }

    // ========================================================================
    // PERSISTENCE
    // ========================================================================

    private void saveToFile() {
        orteZonen = null;   // 0.1.19: eigene Schreibvorgänge sofort in der Geofence-Prüfung
        try {
            JSONObject root = new JSONObject();
            root.put("enabled", featureEnabled);
            JSONArray arr = new JSONArray();
            for (SafeLocation z : zones) {
                arr.put(z.toJson());
            }
            root.put("zones", arr);

            File tmp = new File(CONFIG_FILE + ".tmp");
            try (FileWriter w = new FileWriter(tmp)) {
                w.write(root.toString(2));
            }
            File target = new File(CONFIG_FILE);
            if (!tmp.renameTo(target)) {
                // Fallback: direct write
                try (FileWriter w = new FileWriter(target)) {
                    w.write(root.toString(2));
                }
                tmp.delete();
            }
            target.setReadable(true, false);
            target.setWritable(true, false);
        } catch (Exception e) {
            CameraDaemon.log(TAG + ": Failed to save: " + e.getMessage());
        }
    }

    private void loadFromFile() {
        orteZonen = null;
        try {
            File file = new File(CONFIG_FILE);
            if (!file.exists()) return;

            StringBuilder sb = new StringBuilder();
            try (FileReader r = new FileReader(file)) {
                char[] buf = new char[4096];
                int n;
                while ((n = r.read(buf)) > 0) sb.append(buf, 0, n);
            }

            JSONObject root = new JSONObject(sb.toString());
            featureEnabled = root.optBoolean("enabled", true);
            JSONArray arr = root.optJSONArray("zones");
            if (arr != null) {
                zones.clear();
                for (int i = 0; i < arr.length() && i < MAX_ZONES; i++) {
                    zones.add(new SafeLocation(arr.getJSONObject(i)));
                }
            }
        } catch (Exception e) {
            CameraDaemon.log(TAG + ": Failed to load: " + e.getMessage());
        }
    }

    // ========================================================================
    // STATUS (for API responses)
    // ========================================================================

    public JSONObject getStatusJson() {
        JSONObject json = new JSONObject();
        try {
            json.put("featureEnabled", featureEnabled);
            json.put("inSafeZone", cachedInSafeZone);
            json.put("currentZone", cachedZoneName);
            json.put("nearestDistanceM", Math.round(cachedDistanceM));
            json.put("zoneCount", zones.size());

            GpsMonitor gps = GpsMonitor.getInstance();
            json.put("hasGps", gps.hasLocation());
            if (gps.hasLocation()) {
                json.put("lat", gps.getLatitude());
                json.put("lng", gps.getLongitude());
                json.put("accuracy", gps.getAccuracy());
            }

            JSONArray arr = new JSONArray();
            for (SafeLocation z : zones) arr.put(z.toJson());
            json.put("zones", arr);
        } catch (Exception ignored) {}
        return json;
    }
}
