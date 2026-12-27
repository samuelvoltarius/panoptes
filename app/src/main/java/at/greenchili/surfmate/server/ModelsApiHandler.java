package at.greenchili.surfmate.server;

import at.greenchili.surfmate.battery.BatteryChemistryMetadata;
import at.greenchili.surfmate.config.UnifiedConfigManager;
import at.greenchili.surfmate.config.VehicleModelSelection;
import at.greenchili.surfmate.daemon.CameraDaemon;
import at.greenchili.surfmate.logging.DaemonLogger;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Models API Handler — manages 3D vehicle models for the vehicle-control page.
 *
 * The default model (seagull.glb = Dolphin Surf, eigenes Modell) ships inside the APK. Other BYD models are
 * downloaded on demand from a public GitHub release and persisted to
 * {@link #MODELS_DIR} so subsequent loads are offline.
 *
 * Endpoints:
 *   GET  /api/models/list              — manifest entries + per-model download status
 *   POST /api/models/download?id=ID    — start a background download (idempotent)
 *   GET  /api/models/status?id=ID      — poll progress for an in-flight download
 *
 * Downloads run on a small dedicated pool. Progress state lives in {@link #downloads}
 * and is keyed by model id. Files are written to a .tmp sibling first and renamed
 * atomically only after the SHA-256 matches the manifest, so a half-download never
 * pollutes the cache and a hash mismatch never replaces a good file.
 */
public class ModelsApiHandler {

    private static final String TAG = "ModelsApiHandler";
    private static final DaemonLogger logger = DaemonLogger.getInstance(TAG);

    public static final String MODELS_DIR = at.greenchili.surfmate.util.DaemonStorage.rebase("/data/user_de/0/com.android.shell/surfmate/surfmate/models");

    // Manifest path inside the extracted web assets — bundled copy ships with the APK
    // and is the offline-safe baseline.
    private static final String MANIFEST_BUNDLED_PATH = at.greenchili.surfmate.util.DaemonStorage.rebase("/data/user_de/0/com.android.shell/surfmate/web/shared/models/manifest.json");
    // Cached remote manifest. Persisted across app updates so an offline boot still
    // shows the most recently-seen model list. Promoted in front of the bundled copy
    // by readManifest() whenever its top-level "version" is newer.
    private static final String MANIFEST_REMOTE_CACHE = at.greenchili.surfmate.util.DaemonStorage.rebase("/data/user_de/0/com.android.shell/surfmate/surfmate/models/manifest.json");
    // GitHub release manifest URL — same baseUrl convention as the GLBs themselves.
    private static final String MANIFEST_REMOTE_URL =
            "https://byd.serveone.at/tiles/models/manifest.json"; // eigene Modelle, Details in assets/licenses/MODELLE_LIZENZEN.md

    // Two concurrent downloads is plenty — the BYD AVN's storage and LTE both serialize anyway.
    private static final ExecutorService downloadExec = Executors.newFixedThreadPool(2);

    // Per-model download state. Concurrent because handler threads read while downloader writes.
    static final ConcurrentHashMap<String, DownloadState> downloads = new ConcurrentHashMap<>();
    // Avoid re-hashing every cached GLB on repeated /list and /status calls.
    // The key includes file metadata plus the manifest hash, so either an APK
    // manifest update or an on-disk replacement forces a fresh validation.
    private static final ConcurrentHashMap<String, Boolean> cachedModelValidations =
            new ConcurrentHashMap<>();
    private static final Object MODEL_SELECTION_LOCK = new Object();
    private static final Object MODEL_ASSET_LOCK = new Object();
    private static final AtomicLong downloadGeneration = new AtomicLong();

    public static final class SelectedModelConfigUnavailableException
            extends IllegalStateException {
        SelectedModelConfigUnavailableException(Throwable cause) {
            super("Durable selected-model config is unavailable", cause);
        }
    }

    // Last successful manifest fetch's ETag — used to send If-None-Match on subsequent
    // refreshes. In-memory only; lost on process restart, which just means one extra
    // full fetch on the next refresh (still cheap, ~3KB body). Volatile because the
    // refresh handler can run concurrently from multiple WebView clients.
    private static volatile String lastManifestEtag = null;
    private static volatile long lastSuccessfulRefreshMs = 0;

    static final class DownloadState {
        volatile String state = "idle";        // idle | downloading | done | stale | error
        volatile long bytesDownloaded = 0;
        volatile long totalBytes = 0;
        volatile String error = null;
        final long generation;
        final int manifestVersion;
        final String fileName;
        final long expectedSize;
        final String expectedSha;

        DownloadState(JSONObject entry, int version) {
            generation = downloadGeneration.incrementAndGet();
            manifestVersion = version;
            fileName = entry != null ? entry.optString("file", "") : "";
            expectedSize = entry != null ? entry.optLong("sizeBytes", 0) : 0;
            expectedSha = entry != null
                    ? entry.optString("sha256", "").toLowerCase(java.util.Locale.ROOT)
                    : "";
            totalBytes = expectedSize;
        }

        boolean matches(JSONObject entry, int version) {
            return entry != null
                    && manifestVersion == version
                    && fileName.equals(entry.optString("file", ""))
                    && expectedSize == entry.optLong("sizeBytes", 0)
                    && expectedSha.equals(entry.optString("sha256", "")
                            .toLowerCase(java.util.Locale.ROOT));
        }

        JSONObject toJson() throws Exception {
            JSONObject j = new JSONObject();
            j.put("state", state);
            j.put("bytesDownloaded", bytesDownloaded);
            j.put("totalBytes", totalBytes);
            int pct = totalBytes > 0 ? (int) ((bytesDownloaded * 100) / totalBytes) : 0;
            j.put("percent", pct);
            if (error != null) j.put("error", error);
            return j;
        }
    }

    public static boolean handle(String method, String path, String body, OutputStream out) throws Exception {
        // Strip query string for matching, keep raw `path` for parsing ?id=
        String pathOnly = path.contains("?") ? path.substring(0, path.indexOf("?")) : path;

        if (pathOnly.equals("/api/models/list") && method.equals("GET")) {
            handleList(out);
            return true;
        }
        // Accept GET as well as POST. The endpoint is idempotent (in-flight
        // downloads return {ok:true,inFlight:true} on subsequent calls) and
        // making it method-agnostic protects against stale cached JS, browser
        // prefetchers, and ad-hoc curl debugging.
        if (pathOnly.equals("/api/models/download")
                && (method.equals("POST") || method.equals("GET"))) {
            handleDownload(out, queryParam(path, "id"));
            return true;
        }
        if (pathOnly.equals("/api/models/status") && method.equals("GET")) {
            handleStatus(out, queryParam(path, "id"));
            return true;
        }
        // User's persisted model + color selection. Stored in unified config so the
        // same selection follows the user across AVN and phone-over-tunnel access.
        if (pathOnly.equals("/api/models/selected") && method.equals("GET")) {
            handleGetSelected(out);
            return true;
        }
        if (pathOnly.equals("/api/models/selected") && method.equals("POST")) {
            handleSetSelected(out, body);
            return true;
        }
        // Vehicle render for a model id — the same drawable the native Dashboard uses.
        if (pathOnly.equals("/api/models/art") && method.equals("GET")) {
            // 0.1.43.5: zuerst dasselbe Bild wie der Launcher (Rendering in Lackfarbe bzw. freigestelltes Foto)
            if (!eigenesBildSenden(out, queryParam(path, "id"), queryParam(path, "farbe"))) {
                handleGetArt(out, queryParam(path, "id"));
            }
            return true;
        }
        // Effective manifest (cached-remote if newer, else bundled). The JS calls this
        // instead of reading the bundled .json directly so users with a remote-cached
        // copy see the up-to-date model list across reloads.
        if (pathOnly.equals("/api/models/manifest") && method.equals("GET")) {
            handleGetManifest(out);
            return true;
        }
        // Fire-and-forget revalidate. JS calls this on every page load; we fetch
        // the remote manifest, replace the cache if version > current, and respond
        // with whichever wins. Network failures fall through to the cached/bundled
        // copy so this never blocks the UI.
        if (pathOnly.equals("/api/models/manifest/refresh") && method.equals("POST")) {
            handleRefreshManifest(out);
            return true;
        }
        return false;
    }

    private static void handleGetManifest(OutputStream out) throws Exception {
        JSONObject manifest = readManifest();
        if (manifest == null) {
            HttpResponse.sendJsonError(out, Messages.get("errors.models_no_manifest"));
            return;
        }
        HttpResponse.sendJson(out, manifest.toString());
    }

    /** Outcome of one remote-manifest fetch attempt. */
    private static class RemoteFetchResult {
        enum Status { OK, NOT_MODIFIED, FAILED }
        final Status status;
        final JSONObject manifest;  // populated only on OK
        final String etag;          // populated when server returned one (OK or NOT_MODIFIED)
        RemoteFetchResult(Status s, JSONObject m, String e) { status = s; manifest = m; etag = e; }
    }

    private static void handleRefreshManifest(OutputStream out) throws Exception {
        JSONObject before = readManifest();
        int beforeVersion = before != null ? before.optInt("version", 0) : 0;
        RemoteFetchResult result = fetchRemoteManifest(lastManifestEtag);
        boolean updated = false;
        boolean stale = false;

        if (result.status == RemoteFetchResult.Status.OK && result.manifest != null) {
            int remoteVersion = result.manifest.optInt("version", 0);
            // Strictly-newer rule: equal versions mean no-op, older means someone rolled
            // the release back and we shouldn't clobber a locally-cached newer copy.
            if (remoteVersion > beforeVersion) {
                boolean written;
                synchronized (MODEL_ASSET_LOCK) {
                    written = writeRemoteCache(result.manifest);
                }
                if (written) {
                    updated = true;
                    logger.info(TAG + ": manifest updated v" + beforeVersion + " -> v" + remoteVersion);
                }
            }
            if (result.etag != null) lastManifestEtag = result.etag;
            lastSuccessfulRefreshMs = System.currentTimeMillis();
        } else if (result.status == RemoteFetchResult.Status.NOT_MODIFIED) {
            // 304 — server confirmed our cached copy is current. No body transferred,
            // no cache write. Successful refresh, just nothing to update.
            lastSuccessfulRefreshMs = System.currentTimeMillis();
        } else {
            // FAILED — network down, GitHub unreachable, malformed response, etc.
            // Surface to the JS so the dropdown can show a stale indicator. The user
            // still has a working app; this just means new models may not be visible.
            stale = true;
        }

        JSONObject response = new JSONObject();
        response.put("updated", updated);
        response.put("stale", stale);
        response.put("version", updated ? result.manifest.optInt("version", 0) : beforeVersion);
        response.put("lastSuccessfulRefreshMs", lastSuccessfulRefreshMs);
        // Return the manifest only when it actually changed — saves payload on the
        // common no-change path. JS already has the current manifest from /api/models/manifest.
        if (updated) response.put("manifest", result.manifest);
        HttpResponse.sendJson(out, response.toString());
    }

    private static RemoteFetchResult fetchRemoteManifest(String ifNoneMatch) {
        if (MANIFEST_REMOTE_URL.isEmpty()) return new RemoteFetchResult(RemoteFetchResult.Status.NOT_MODIFIED, null, null);
        HttpURLConnection conn = null;
        try {
            conn = openWithRedirects(MANIFEST_REMOTE_URL, 5, ifNoneMatch);
            int code = conn.getResponseCode();

            if (code == 304) {
                // Caller's cached copy is current. No body to read.
                return new RemoteFetchResult(RemoteFetchResult.Status.NOT_MODIFIED, null, ifNoneMatch);
            }
            if (code / 100 != 2) {
                logger.warn(TAG + ": remote manifest HTTP " + code);
                return new RemoteFetchResult(RemoteFetchResult.Status.FAILED, null, null);
            }

            String etag = conn.getHeaderField("ETag");
            try (InputStream in = conn.getInputStream();
                 java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream()) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) != -1) baos.write(buf, 0, n);
                String json = new String(baos.toByteArray(), "UTF-8");
                JSONObject parsed = (JSONObject) new JSONTokener(json).nextValue();
                if (!parsed.has("version") || parsed.optJSONArray("models") == null) {
                    logger.warn(TAG + ": remote manifest missing required fields");
                    return new RemoteFetchResult(RemoteFetchResult.Status.FAILED, null, null);
                }
                return new RemoteFetchResult(RemoteFetchResult.Status.OK, parsed, etag);
            }
        } catch (Exception e) {
            logger.warn(TAG + ": remote manifest fetch failed: " + e.getMessage());
            return new RemoteFetchResult(RemoteFetchResult.Status.FAILED, null, null);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static boolean writeRemoteCache(JSONObject manifest) {
        File cache = new File(MANIFEST_REMOTE_CACHE);
        File parent = cache.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();

        File tmp = new File(parent, cache.getName() + ".tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            fos.write(manifest.toString(2).getBytes("UTF-8"));
            fos.getFD().sync();
            if (cache.exists()) cache.delete();
            if (!tmp.renameTo(cache)) {
                tmp.delete();
                return false;
            }
            cache.setReadable(true, false);
            return true;
        } catch (Exception e) {
            logger.warn(TAG + ": writeRemoteCache failed: " + e.getMessage());
            tmp.delete();
            return false;
        }
    }

    private static void handleGetSelected(OutputStream out) throws Exception {
        JSONObject vehicle = UnifiedConfigManager.getVehicle();
        // Validate modelId against the manifest — if a previously-saved model has been
        // removed in a later release, fall back to the manifest's default rather than
        // returning a dead id that will fail at load time.
        JSONObject manifest = readManifest();
        String defaultId = manifest != null ? manifest.optString("default", "seal") : "seal";
        String rawModelId = vehicle.optString("modelId", "");
        String modelSource = VehicleModelSelection.normalizeSource(
                vehicle.optString("modelSource", ""), rawModelId);
        String selectedModelId = VehicleModelSelection.resolvedModelId(
                rawModelId, modelSource);
        if (selectedModelId != null
                && manifest != null
                && findModel(manifest, selectedModelId) == null) {
            selectedModelId = null;
            modelSource = VehicleModelSelection.SOURCE_UNSET;
        }
        String modelId = selectedModelId != null ? selectedModelId : defaultId;
        JSONObject response = new JSONObject();
        response.put("modelId", modelId);
        response.put("selectedModelId",
                selectedModelId != null ? selectedModelId : JSONObject.NULL);
        response.put("modelSource", modelSource);
        // 0.1.21: modelId ist ohne Wahl nur der Platzhalter fürs 3D-Bild; ob gewählt, sagt dieses Feld (wie profile)
        response.put("modellGewaehlt", selectedModelId != null);
        response.put("color", vehicle.optString("color", "#E8E8EC"));
        // 0.1.20: offizieller Lack (manifest paints des Modells), null bei eigener Farbe oder Modell ohne Liste
        JSONObject lack = lackFuer(manifest, modelId, vehicle.optString("paintId", ""), vehicle.optString("color", ""));
        response.put("paintId", lack != null ? lack.optString("id") : JSONObject.NULL);
        response.put("paint", lack != null ? lack : JSONObject.NULL);
        // driveSide controls which front-axis door each BYD HAL area code
        // labels as "Front-left" vs "Front-right" in notifications. The
        // notifications page reads this field to paint the LHD/RHD picker.
        response.put("driveSide", vehicle.optString("driveSide", "rhd"));
        HttpResponse.sendJson(out, response.toString());
    }

    /**
     * Stream the vehicle render for {@code id} as image/webp. Ids without their
     * own picture (including null) get the generic drawable vehicle_fallback,
     * so this only 404s when our resource table can't be reached at all.
     */
    /** Kopfzeile mit der Namensnennung des gelieferten Bildes (URL-kodiert, UTF-8); leer = keine nötig. */
    static final String NENNUNG_KOPF = "X-Panoptes-Namensnennung";
    /** Rundgang U-7 (08.12.2026): „1“ = geliefert wurde nur das Ersatzbild (kein Bild für dieses Modell). */
    static final String PLATZHALTER_KOPF = "X-Panoptes-Platzhalter";
    /** Lackfarbe ohne gespeicherte Wahl: dieselbe neutrale Farbe wie im Launcher (FahrzeugStart.lack, hell). */
    static final int LACK_OHNE_WAHL = 0xC9D1D6;

    private static final Object ART_LOCK = new Object();
    private static String artSchluessel;
    private static byte[] artBytes;

    /**
     * 0.1.43.5 (Paket A): dasselbe Bild wie der Launcher ({@link FahrzeugArt}): Rendering des eigenen Modells in der
     * Lackfarbe (Parameter {@code farbe}, sonst die gespeicherte Fahrzeugfarbe) bzw. das freigestellte Foto, mit der
     * Namensnennung in {@link #NENNUNG_KOPF}. false = kein eigenes Bild (dann wie bisher das Kern-Bild).
     */
    private static boolean eigenesBildSenden(OutputStream out, String id, String farbeParam) {
        Object[] b = eigenesBild(id, farbeParam);
        if (b == null) return false;
        try {
            String nennung = b[1] == null ? "" : java.net.URLEncoder.encode((String) b[1], "UTF-8").replace("+", "%20");
            HttpResponse.sendImageBytes(out, (byte[]) b[0], "image/webp", "no-cache",
                    NENNUNG_KOPF + ": " + nennung + "\r\nAccess-Control-Expose-Headers: " + NENNUNG_KOPF + "\r\n");
            return true;
        } catch (Throwable t) {
            logger.warn(TAG + ": eigenes Fahrzeugbild für " + id + " nicht gesendet: " + t.getMessage());
            return false;
        }
    }

    /** 0.1.43.60: Kennung des vom Nutzer gewählten Autos, wenn es ein eigenes Bild hat; sonst null. */
    static String gewaehltesMitBild() {
        try {
            JSONObject v = UnifiedConfigManager.getVehicle();
            String roh = v.optString("modelId", "");
            String id = VehicleModelSelection.resolvedModelId(roh, VehicleModelSelection.normalizeSource(v.optString("modelSource", ""), roh));
            FahrzeugArt.Wahl w = id == null ? null : FahrzeugArt.waehle(readManifest(), id);
            if (w == null) return null;
            File ordner = new File(new File(MANIFEST_BUNDLED_PATH).getParentFile(), "bilder");
            return new File(ordner, w.id + "_grund.webp").isFile() && new File(ordner, w.id + "_lack.webp").isFile() ? w.id : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** {Bytes (WebP), Namensnennung oder null} des eigenen Bildes in der Lackfarbe; null = kein eigenes Bild. */
    static Object[] eigenesBild(String id, String farbeParam) {
        try {
            FahrzeugArt.Wahl w = FahrzeugArt.waehle(readManifest(), id);
            if (w == null) {   // alter gespeicherter Name: über die gemeinsame Fahrzeugliste (V-3)
                at.greenchili.surfmate.planer.FahrzeugKatalog k = at.greenchili.surfmate.planer.FahrzeugKatalog.standard();
                w = k == null ? null : FahrzeugArt.waehle(readManifest(), k.modellId(id));
            }
            if (w == null) return null;
            File ordner = new File(MANIFEST_BUNDLED_PATH).getParentFile();
            byte[] bytes;
            if (FahrzeugArt.FOTO.equals(w.art)) {
                File f = new File(ordner, "fotos/" + w.id + ".webp");
                if (!f.isFile()) return null;
                bytes = java.nio.file.Files.readAllBytes(f.toPath());
            } else {
                File g = new File(ordner, "bilder/" + w.id + "_grund.webp");
                File l = new File(ordner, "bilder/" + w.id + "_lack.webp");
                if (!g.isFile() || !l.isFile()) return null;
                Integer farbe = FahrzeugArt.hex(farbeParam);
                if (farbe == null) farbe = FahrzeugArt.hex(UnifiedConfigManager.getVehicle().optString("color", ""));
                if (farbe == null) farbe = LACK_OHNE_WAHL;
                String schluessel = w.id + "#" + Integer.toHexString(farbe);
                synchronized (ART_LOCK) {
                    if (schluessel.equals(artSchluessel)) {
                        bytes = artBytes;
                    } else {
                        bytes = rendering(g, l, farbe);
                        if (bytes == null) return null;
                        artSchluessel = schluessel;
                        artBytes = bytes;
                    }
                }
            }
            return new Object[] {bytes, w.nennung};
        } catch (Throwable t) {
            logger.warn(TAG + ": eigenes Fahrzeugbild für " + id + " nicht möglich: " + t.getMessage());
            return null;
        }
    }

    /** Grund + Lack × Farbe (wie der Launcher), als WebP mit Alpha; null bei Fehler. */
    private static byte[] rendering(File grund, File lack, int farbe) {
        android.graphics.BitmapFactory.Options opt = new android.graphics.BitmapFactory.Options();
        opt.inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888;
        android.graphics.Bitmap g = android.graphics.BitmapFactory.decodeFile(grund.getAbsolutePath(), opt);
        android.graphics.Bitmap l = android.graphics.BitmapFactory.decodeFile(lack.getAbsolutePath(), opt);
        if (g == null || l == null || g.getWidth() != l.getWidth() || g.getHeight() != l.getHeight()) return null;
        int w = g.getWidth(), h = g.getHeight();
        int[] gp = new int[w * h];
        int[] lp = new int[w * h];
        g.getPixels(gp, 0, w, 0, 0, w, h);
        l.getPixels(lp, 0, w, 0, 0, w, h);
        g.recycle();
        l.recycle();
        FahrzeugArt.mische(gp, lp, farbe);
        android.graphics.Bitmap erg = android.graphics.Bitmap.createBitmap(gp, w, h, android.graphics.Bitmap.Config.ARGB_8888);
        java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
        @SuppressWarnings("deprecation")
        boolean ok = erg.compress(android.graphics.Bitmap.CompressFormat.WEBP, 90, b);
        erg.recycle();
        return ok ? b.toByteArray() : null;
    }

    private static void handleGetArt(OutputStream out, String id) throws Exception {
        android.content.res.Resources res = appResources();
        if (res == null) {
            HttpResponse.sendError(out, 503, "App resources unavailable");
            return;
        }
        int drawableId = at.greenchili.surfmate.R.drawable.vehicle_fallback;   // 0.1.43.60: alle eigenen Bilder liegen in models/bilder
        java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
        try (InputStream in = res.openRawResource(drawableId)) {
            byte[] chunk = new byte[8192];
            int count;
            while ((count = in.read(chunk)) != -1) {
                buffer.write(chunk, 0, count);
            }
        } catch (Exception e) {
            logger.warn(TAG + ": art read failed for id=" + id + ": " + e.getMessage());
            HttpResponse.sendError(out, 404, "Art not found");
            return;
        }
        // Rundgang U-7 (08.12.2026): Das Ersatzbild (Umriss mit „?“) ist markiert; die Steuerung zeigt dann statt des
        // großen Umrisses eine kleine Karte „Noch kein Fahrzeugbild“ mit Modellwahl.
        if (drawableId == at.greenchili.surfmate.R.drawable.vehicle_fallback) {
            HttpResponse.sendImageBytes(out, buffer.toByteArray(), "image/webp", "public, max-age=86400",
                    PLATZHALTER_KOPF + ": 1\r\nAccess-Control-Expose-Headers: " + PLATZHALTER_KOPF + "\r\n");
            return;
        }
        HttpResponse.sendImageBytes(out, buffer.toByteArray(), "image/webp");
    }

    private static volatile android.content.res.Resources appResources = null;

    /**
     * Our own resource table.
     *
     * <p>In the app process the shared context already owns it. In the uid-2000
     * daemon it does not: its context is created for com.android.shell, so
     * {@code getResources()} returns SHELL's table and every
     * {@code R.drawable.*} lookup throws NotFoundException. Wrapping the
     * daemon's APK-backed AssetManager in a Resources gives the real table.
     */
    private static android.content.res.Resources appResources() {
        android.content.res.Resources cached = appResources;
        if (cached != null) return cached;

        // Probe rather than compare package names: the daemon's context wrapper
        // reports our package even when its resources belong to shell.
        android.content.Context ctx = CameraDaemon.getAppContext();
        if (ctx != null) {
            try {
                android.content.res.Resources direct = ctx.getResources();
                direct.getResourceName(at.greenchili.surfmate.R.drawable.vehicle_fallback);
                appResources = direct;
                return direct;
            } catch (Throwable ignored) {
                // Not our table — fall through to the APK-backed one.
            }
        }

        android.content.res.AssetManager assets =
                at.greenchili.surfmate.daemon.CameraDaemon.getApkAssets();
        if (assets == null) return null;
        try {
            android.util.DisplayMetrics metrics = new android.util.DisplayMetrics();
            metrics.setToDefaults();
            android.content.res.Configuration config = new android.content.res.Configuration();
            config.setToDefaults();
            android.content.res.Resources built =
                    new android.content.res.Resources(assets, metrics, config);
            appResources = built;
            return built;
        } catch (Throwable t) {
            logger.warn(TAG + ": could not build APK resources: " + t.getMessage());
            return null;
        }
    }

    private static void handleSetSelected(OutputStream out, String body) throws Exception {
        if (body == null || body.isEmpty()) {
            HttpResponse.sendJsonError(out, Messages.get("errors.models_empty_body"));
            return;
        }
        JSONObject incoming;
        try {
            incoming = (JSONObject) new JSONTokener(body).nextValue();
        } catch (Exception e) {
            HttpResponse.sendJsonError(out, Messages.get("errors.models_invalid_json"));
            return;
        }
        JSONObject patch = new JSONObject();
        boolean modelSelectionChanged = false;
        boolean selectedModelPhev = false;
        if (incoming.has("modelId")) {
            String id = incoming.optString("modelId");
            // Validate against manifest so a typo or stale client can't poison the config.
            JSONObject manifest = readManifest();
            JSONObject selectedModel = manifest != null ? findModel(manifest, id) : null;
            if (manifest != null && selectedModel == null) {
                HttpResponse.sendJsonError(out, Messages.get("errors.models_unknown_id_with_id", id));
                return;
            }
            patch.put("modelId", id);
            patch.put("modelSource", VehicleModelSelection.SOURCE_USER);
            modelSelectionChanged = true;
            selectedModelPhev =
                selectedModel != null && selectedModel.optBoolean("phev", false);
        } else if (incoming.optBoolean("clearModelSelection", false)) {
            JSONObject manifest = readManifest();
            String defaultId = manifest != null
                    ? manifest.optString("default", "seal")
                    : "seal";
            patch.put("modelId", defaultId);
            patch.put("modelSource", VehicleModelSelection.SOURCE_UNSET);
            modelSelectionChanged = true;
        }
        boolean nominalChangeRequested =
            incoming.has("nominalKwh") && !incoming.isNull("nominalKwh");
        double requestedNominalKwh = Double.NaN;
        if (nominalChangeRequested) {
            if (!modelSelectionChanged) {
                HttpResponse.sendJsonError(
                    out, "nominalKwh requires a model selection");
                return;
            }
            try {
                requestedNominalKwh = incoming.getDouble("nominalKwh");
            } catch (Exception invalidNominal) {
                HttpResponse.sendJsonError(out, "nominalKwh must be a number");
                return;
            }
            double floor = selectedModelPhev ? 5.0 : 15.0;
            if (!Double.isFinite(requestedNominalKwh)
                    || requestedNominalKwh < floor
                    || requestedNominalKwh > at.greenchili.surfmate.abrp.SohEstimator.MAX_PLAUSIBLE_KWH) {
                HttpResponse.sendJsonError(
                    out, "nominalKwh must be between " + (int) floor + " and 150");
                return;
            }
            patch.put("nominalKwh", requestedNominalKwh);
        }
        if (incoming.has("color")) {
            String color = incoming.optString("color", "");
            // Sanity-check: must be a 7-char hex color (#RRGGBB). Anything else gets rejected
            // so the value going to localStorage callers is always renderable.
            if (!color.matches("^#[0-9A-Fa-f]{6}$")) {
                HttpResponse.sendJsonError(out, Messages.get("errors.models_invalid_color"));
                return;
            }
            patch.put("color", color);
            // 0.1.20: Lack-Kennung aus manifest paints; eine Farbe ohne paintId ist eine eigene Farbe
            String paintId = incoming.optString("paintId", "");
            patch.put("paintId", paintId.matches("^[a-z0-9-]{1,40}$") ? paintId : "");
        }
        if (incoming.has("driveSide")) {
            String side = incoming.optString("driveSide", "").toLowerCase(java.util.Locale.ROOT);
            if (!side.equals("lhd") && !side.equals("rhd")) {
                HttpResponse.sendJsonError(out, Messages.get("errors.models_invalid_drive_side"));
                return;
            }
            patch.put("driveSide", side);
        }
        if (patch.length() == 0) {
            HttpResponse.sendJsonError(out, Messages.get("errors.models_nothing_to_update"));
            return;
        }
        final boolean changesModelSelection = modelSelectionChanged;
        final boolean changesNominal = nominalChangeRequested;
        final double replacementNominal = requestedNominalKwh;
        final double selectedModelNominal = changesModelSelection
            ? nominalKwhForModelId(patch.optString("modelId", ""))
            : 0;
        synchronized (MODEL_SELECTION_LOCK) {
            at.greenchili.surfmate.abrp.SohEstimator modelChangeEstimator = null;
            if (changesModelSelection) {
                at.greenchili.surfmate.monitor.SocHistoryDatabase socDb =
                    at.greenchili.surfmate.monitor.SocHistoryDatabase.getInstance();
                modelChangeEstimator =
                    socDb != null ? socDb.getSohEstimator() : null;
            }

            final at.greenchili.surfmate.abrp.SohEstimator estimator =
                modelChangeEstimator;
            final boolean ok;
            try {
                // ConfigBackupService establishes the global lock order as
                // config -> estimator. Hold both through reset, config commit,
                // and reseed so no old-model estimator mutation can land in
                // either crash window.
                ok = UnifiedConfigManager.runUnderConfigLock(() -> {
                    if (!changesModelSelection) {
                        return UnifiedConfigManager.setVehicle(patch);
                    }
                    if (estimator == null) {
                        throw new IllegalStateException(
                            "SOH estimator is unavailable for model invalidation");
                    }
                    // Capture all config-derived estimator inputs before
                    // acquiring its mutation lock. The stable order is always
                    // config -> estimator.
                    final double configuredUserNominal =
                        changesNominal
                            ? replacementNominal
                            : UnifiedConfigManager.readVehicleNominalKwhStrict();
                    final boolean[] configSaved = {false};
                    estimator.runWithEstimatorLock(() -> {
                        if (!estimator.isInitializationReady()) {
                            throw new IllegalStateException(
                                "SOH estimator is unavailable for model invalidation");
                        }
                        // Establish the durable invalidation before publishing
                        // the new model. A crash can therefore leave either the
                        // old model with cleared SOH or the new model with
                        // cleared SOH, never the new model with old-pack state.
                        estimator.resetFromConfigSnapshot(configuredUserNominal);
                        configSaved[0] = UnifiedConfigManager.setVehicle(patch);
                        if (!configSaved[0]) return;
                        try {
                            android.content.Context appCtx =
                                at.greenchili.surfmate.daemon.CameraDaemon.getAppContext();
                            estimator.autoDetectCarModelFromConfigSnapshot(
                                appCtx, selectedModelNominal,
                                at.greenchili.surfmate.charging.KapazitaetPlausibel.varianten(
                                        modellEintrag(patch.optString("modelId", ""))));
                            estimator.seedInitialEstimate();
                        } catch (Throwable t) {
                            logger.warn(TAG + ": SOH re-seed after model change deferred: "
                                + t.getMessage());
                        }
                    });
                    return configSaved[0];
                });
            } catch (Throwable t) {
                logger.warn(TAG + ": model change transaction failed: "
                    + t.getMessage());
                HttpResponse.sendJsonError(
                    out, Messages.get("errors.models_persist_failed"));
                return;
            }
            if (!ok) {
                HttpResponse.sendJsonError(out, Messages.get("errors.models_persist_failed"));
                return;
            }
        }

        HttpResponse.sendJson(out, "{\"ok\":true}");
    }

    /** Returns true when the GLB exists in the persistent download cache. */
    public static File cachedModelFile(String fileName) {
        if (fileName == null || fileName.contains("/") || fileName.contains("..")) return null;
        File f = new File(MODELS_DIR, fileName);
        return f.exists() && f.isFile() ? f : null;
    }

    /**
     * Returns a cached GLB only when it still matches the effective manifest.
     *
     * <p>This matters across app updates: model releases can replace a GLB
     * without changing its filename. An existence-only cache hit would keep
     * serving the old geometry forever even after the APK ships a newer
     * manifest. Size and SHA-256 validation make the next model load download
     * the replacement automatically.
     */
    private static File validatedCachedModelFile(JSONObject entry) {
        if (entry == null) return null;
        String fileName = entry.optString("file", "");
        File file = cachedModelFile(fileName);
        if (file == null) return null;

        long expectedSize = entry.optLong("sizeBytes", 0);
        String expectedSha = entry.optString("sha256", "");
        String validationKey = file.getAbsolutePath()
                + "|" + file.length()
                + "|" + file.lastModified()
                + "|" + expectedSize
                + "|" + expectedSha.toLowerCase(java.util.Locale.ROOT);
        Boolean cachedResult = cachedModelValidations.get(validationKey);
        if (cachedResult == null) {
            boolean valid = cacheMatchesManifest(
                    file, expectedSize, expectedSha);
            if (cachedModelValidations.size() > 128) {
                cachedModelValidations.clear();
            }
            cachedModelValidations.put(validationKey, valid);
            cachedResult = valid;
            if (!valid) {
                logger.warn(TAG + ": cached model is stale or corrupt: "
                        + fileName);
            }
        }
        return cachedResult ? file : null;
    }

    /** Package-visible for upgrade/cache validation tests. */
    static boolean cacheMatchesManifest(
            File file, long expectedSize, String expectedSha) {
        if (file == null || !file.exists() || !file.isFile()) return false;
        if (expectedSize > 0 && file.length() != expectedSize) return false;
        if (expectedSha == null || expectedSha.isEmpty()) return true;

        try (InputStream in = new FileInputStream(file)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[16384];
            int count;
            while ((count = in.read(buffer)) != -1) {
                md.update(buffer, 0, count);
            }
            return bytesToHex(md.digest()).equalsIgnoreCase(expectedSha);
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Look up the canonical pack capacity (kWh) for the user-selected
     * vehicle model from the bundled/cached manifest. Returns 0 when the
     * user hasn't picked a model, the model has no capacity declared,
     * or the manifest can't be read. Used by SohEstimator as a stronger-
     * than-heuristic capacity hint.
     *
     * <p>This is always the GROSS nameplate ({@code nominalKwh}) for every
     * drivetrain. The PHEV {@code remainKwh} is corrected to the gross frame at
     * the read boundary (see {@code BydDataCollector.PHEV_ENERGY_HALF_SCALE_CORRECTION}
     * — the BYD HAL reports PHEV energy at half scale), so the SOH/live formula's
     * {@code remainKwh / SOC} is already gross-framed and its nominal must be gross
     * too. (There is no separate "usable frame" — that was a rationalization of the
     * same half-scale HAL artifact and has been removed.)
     */
    public static double nominalKwhForSelectedModel() {
        final String modelId;
        try {
            modelId = UnifiedConfigManager.getSelectedVehicleModelIdStrict();
        } catch (Exception unavailable) {
            throw new SelectedModelConfigUnavailableException(unavailable);
        }
        return nominalKwhForModelId(modelId);
    }

    /** Best-effort drivetrain hint for capacity validation. Unknown stays false. */
    public static boolean isSelectedModelPhev() {
        try {
            String modelId = UnifiedConfigManager.getSelectedVehicleModelIdStrict();
            if (modelId == null || modelId.isEmpty()) return false;
            JSONObject manifest = readManifest();
            JSONObject model = manifest != null ? findModel(manifest, modelId) : null;
            return model != null && model.optBoolean("phev", false);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Katalog-Eintrag eines Modells (manifest, gebündelt bzw. Cache) oder null – für Varianten/Prüfungen. */
    /** 0.1.11: Katalogvarianten des gewählten Modells (leer, wenn keine oder nichts gewählt). */
    public static org.json.JSONArray variantenForSelectedModel() {
        try {
            return at.greenchili.surfmate.charging.KapazitaetPlausibel.varianten(
                    modellEintrag(UnifiedConfigManager.getSelectedVehicleModelIdStrict()));
        } catch (Exception e) {
            return new org.json.JSONArray();
        }
    }

    public static JSONObject modellEintrag(String modelId) {
        if (modelId == null || modelId.isEmpty()) return null;
        JSONObject manifest = readManifest();
        return manifest == null ? null : findModel(manifest, modelId);
    }

    private static double nominalKwhForModelId(String modelId) {
        if (modelId == null || modelId.isEmpty()) return 0;
        JSONObject manifest = readManifest();
        if (manifest == null) return 0;
        JSONObject m = findModel(manifest, modelId);
        if (m == null) return 0;
        return m.optDouble("nominalKwh", 0);
    }

    /**
     * Gross nameplate capacity (kWh) for the selected model — the {@code nominalKwh}
     * field. Identical to {@link #nominalKwhForSelectedModel()} now that the SOH
     * pipeline is gross-framed on every drivetrain; kept as a distinct name for
     * call sites (e.g. the capacity-Ah anchor) that explicitly mean "gross
     * nameplate for the physical coulomb-count comparison".
     */
    public static double grossNameplateKwhForSelectedModel() {
        return nominalKwhForSelectedModel();
    }

    /**
     * Manufacturer-sourced battery chemistry for the resolved physical vehicle
     * model. A bare manifest label is insufficient: the resolver also verifies
     * official-BYD provenance and the represented nominal-capacity scope. The
     * renderer's cosmetic default is ignored by
     * {@link UnifiedConfigManager#getSelectedVehicleModelId()}, so an unconfigured
     * install returns {@code unknown} rather than assuming its battery is LFP.
     */
    public static String batteryChemistryForSelectedModel() {
        try {
            String modelId = UnifiedConfigManager.getSelectedVehicleModelId();
            if (modelId == null || modelId.isEmpty()) return "unknown";
            JSONObject manifest = readManifest();
            if (manifest == null) return "unknown";
            JSONObject model = findModel(manifest, modelId);
            if (model == null) return "unknown";
            return BatteryChemistryMetadata.resolve(manifest, model);
        } catch (Throwable ignored) {
            return "unknown";
        }
    }

    private static void handleList(OutputStream out) throws Exception {
        JSONObject manifest = readManifest();
        if (manifest == null) {
            HttpResponse.sendJsonError(out, Messages.get("errors.models_manifest_unavailable"));
            return;
        }
        JSONArray models = manifest.optJSONArray("models");
        if (models == null) models = new JSONArray();

        JSONArray result = new JSONArray();
        for (int i = 0; i < models.length(); i++) {
            JSONObject m = models.getJSONObject(i);
            JSONObject o = new JSONObject();
            String id = m.optString("id");
            String file = m.optString("file");
            o.put("id", id);
            o.put("name", m.optString("name", id));
            o.put("file", file);
            o.put("sizeBytes", m.optLong("sizeBytes", 0));
            o.put("bundled", m.optBoolean("bundled", false));
            o.put("verfuegbar", m.optBoolean("verfuegbar", true));

            File cached = validatedCachedModelFile(m);
            o.put("downloaded", m.optBoolean("bundled", false) || cached != null);
            o.put("cachedSizeBytes", cached != null ? cached.length() : 0);

            DownloadState ds = downloads.get(id);
            if (ds != null) o.put("status", ds.toJson());

            result.put(o);
        }

        JSONObject response = new JSONObject();
        response.put("models", result);
        response.put("default", manifest.optString("default", "seal"));
        HttpResponse.sendJson(out, response.toString());
    }

    private static void handleStatus(OutputStream out, String id) throws Exception {
        if (id == null || id.isEmpty()) {
            HttpResponse.sendJsonError(out, Messages.get("errors.models_id_required"));
            return;
        }
        DownloadState ds = downloads.get(id);
        JSONObject response = new JSONObject();
        if (ds == null) {
            // No record — either never started or evicted; report as idle.
            response.put("state", "idle");
            response.put("percent", 0);
        } else {
            response = ds.toJson();
        }
        // Always include up-to-date downloaded flag so JS doesn't have to call /list separately.
        JSONObject manifest = readManifest();
        if (manifest != null) {
            JSONObject entry = findModel(manifest, id);
            if (entry != null) {
                File cached = validatedCachedModelFile(entry);
                boolean downloaded = entry.optBoolean("bundled", false) || cached != null;
                response.put("downloaded", downloaded);
                if (ds != null && "done".equals(ds.state)
                        && (!downloaded || !ds.matches(entry, manifest.optInt("version", 0)))) {
                    response.put("state", "stale");
                }
            }
        }
        HttpResponse.sendJson(out, response.toString());
    }

    private static void handleDownload(OutputStream out, String id) throws Exception {
        if (id == null || id.isEmpty()) {
            HttpResponse.sendJsonError(out, Messages.get("errors.models_id_required"));
            return;
        }
        JSONObject manifest = readManifest();
        if (manifest == null) {
            HttpResponse.sendJsonError(out, Messages.get("errors.models_manifest_unavailable"));
            return;
        }
        JSONObject entry = findModel(manifest, id);
        if (entry == null || !entry.optBoolean("verfuegbar", true)) {
            HttpResponse.sendJsonError(out, Messages.get("errors.models_unknown_id_with_id", id));
            return;
        }

        // Already-cached short-circuit — surface as "done" so the JS poller can resolve immediately
        // even if it bypassed the /list check (e.g. user mashed the dropdown).
        File cached = validatedCachedModelFile(entry);
        if (cached != null || entry.optBoolean("bundled", false)) {
            DownloadState ds = new DownloadState(entry, manifest.optInt("version", 0));
            ds.state = "done";
            ds.totalBytes = cached != null ? cached.length() : entry.optLong("sizeBytes", 0);
            ds.bytesDownloaded = ds.totalBytes;
            downloads.put(id, ds);
            HttpResponse.sendJson(out, "{\"ok\":true,\"alreadyCached\":true}");
            return;
        }

        // Idempotency: if a download is already in flight for this id, just acknowledge.
        DownloadState existing = downloads.get(id);
        int manifestVersion = manifest.optInt("version", 0);
        if (existing != null && "downloading".equals(existing.state)
                && existing.matches(entry, manifestVersion)) {
            HttpResponse.sendJson(out, "{\"ok\":true,\"inFlight\":true}");
            return;
        }

        DownloadState fresh = new DownloadState(entry, manifestVersion);
        fresh.state = "downloading";
        fresh.totalBytes = entry.optLong("sizeBytes", 0);
        downloads.put(id, fresh);

        String baseUrl = manifest.optString("baseUrl", "");
        String fileName = entry.optString("file");
        String expectedSha = entry.optString("sha256", "");
        long expectedSize = entry.optLong("sizeBytes", 0);

        downloadExec.execute(() -> doDownload(id, baseUrl + fileName, fileName, expectedSize, expectedSha, fresh));

        HttpResponse.sendJson(out, "{\"ok\":true,\"started\":true}");
    }

    private static void doDownload(String id, String url, String fileName, long expectedSize,
                                   String expectedSha, DownloadState ds) {
        File modelsDir = new File(MODELS_DIR);
        if (!modelsDir.exists() && !modelsDir.mkdirs()) {
            ds.state = "error";
            ds.error = "Cannot create " + MODELS_DIR;
            logger.warn(TAG + ": mkdir failed for " + MODELS_DIR);
            return;
        }

        File tmp = new File(modelsDir, fileName + "." + ds.generation + ".tmp");
        File dest = new File(modelsDir, fileName);

        HttpURLConnection conn = null;
        try {
            // Follow GitHub's redirect (releases hand off to objects.githubusercontent.com).
            conn = openWithRedirects(url, 5);
            if (conn.getResponseCode() / 100 != 2) {
                ds.state = "error";
                ds.error = "HTTP " + conn.getResponseCode();
                return;
            }
            long contentLength = conn.getContentLengthLong();
            if (contentLength > 0) ds.totalBytes = contentLength;

            MessageDigest md = MessageDigest.getInstance("SHA-256");

            try (InputStream in = conn.getInputStream();
                 FileOutputStream fos = new FileOutputStream(tmp)) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) != -1) {
                    fos.write(buf, 0, n);
                    md.update(buf, 0, n);
                    ds.bytesDownloaded += n;
                }
                fos.getFD().sync();
            }

            // Verify size + hash before promoting the tmp file. Either failure is treated
            // as a corrupted download — the partial file is dropped and the user can retry.
            if (expectedSize > 0 && tmp.length() != expectedSize) {
                ds.state = "error";
                ds.error = "Size mismatch (got " + tmp.length() + ", expected " + expectedSize + ")";
                tmp.delete();
                return;
            }
            if (expectedSha != null && !expectedSha.isEmpty()) {
                String actualSha = bytesToHex(md.digest());
                if (!actualSha.equalsIgnoreCase(expectedSha)) {
                    ds.state = "error";
                    ds.error = "SHA-256 mismatch";
                    logger.warn(TAG + ": hash mismatch for " + id + ": got=" + actualSha + " want=" + expectedSha);
                    tmp.delete();
                    return;
                }
            }

            synchronized (MODEL_ASSET_LOCK) {
                JSONObject currentManifest = readManifest();
                if (!mayPublishDownload(id, ds, currentManifest)) {
                    ds.state = "stale";
                    ds.error = "Manifest changed during download";
                    tmp.delete();
                    return;
                }
                if (dest.exists()) dest.delete();
                if (!tmp.renameTo(dest)) {
                    ds.state = "error";
                    ds.error = "Rename failed";
                    tmp.delete();
                    return;
                }
            }
            dest.setReadable(true, false);
            cachedModelValidations.clear();
            ds.state = "done";
            logger.info(TAG + ": downloaded " + id + " -> " + dest.getAbsolutePath() + " (" + dest.length() + " bytes)");
        } catch (Exception e) {
            ds.state = "error";
            ds.error = e.getClass().getSimpleName() + ": " + e.getMessage();
            logger.warn(TAG + ": download failed for " + id + ": " + e.getMessage());
            tmp.delete();
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** Package-visible: generation guard used by the real download race test. */
    static boolean mayPublishDownload(String id, DownloadState state, JSONObject manifest) {
        if (state == null || manifest == null || downloads.get(id) != state) return false;
        JSONObject currentEntry = findModel(manifest, id);
        return state.matches(currentEntry, manifest.optInt("version", 0));
    }

    private static HttpURLConnection openWithRedirects(String urlStr, int maxRedirects) throws Exception {
        return openWithRedirects(urlStr, maxRedirects, null);
    }

    /**
     * Manual redirect chain. We resend If-None-Match on every hop because GitHub
     * 302s to release-assets.githubusercontent.com which is the host that actually
     * checks the ETag — the github.com origin doesn't see that header otherwise.
     */
    private static HttpURLConnection openWithRedirects(String urlStr, int maxRedirects,
                                                       String ifNoneMatch) throws Exception {
        // HttpURLConnection only follows redirects within the same protocol;
        // GitHub releases redirect from https://github.com/... to
        // https://release-assets.githubusercontent.com/... — same protocol, but
        // some Android versions still drop the hop. Follow them manually for safety.
        for (int i = 0; i < maxRedirects; i++) {
            URL url = new URL(urlStr);
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(60000);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestProperty("User-Agent", "Panoptes/" + at.greenchili.surfmate.BuildConfig.VERSION_NAME);
            if (ifNoneMatch != null && !ifNoneMatch.isEmpty()) {
                conn.setRequestProperty("If-None-Match", ifNoneMatch);
            }
            int code = conn.getResponseCode();
            if (code == HttpURLConnection.HTTP_MOVED_PERM
                    || code == HttpURLConnection.HTTP_MOVED_TEMP
                    || code == HttpURLConnection.HTTP_SEE_OTHER
                    || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || loc.isEmpty()) {
                    throw new Exception("Redirect with no Location");
                }
                urlStr = loc;
                continue;
            }
            return conn;
        }
        throw new Exception("Too many redirects");
    }

    /**
     * Effective manifest = whichever has the higher "version" between the
     * APK-bundled copy and the remote-cached copy. This way an APK update that
     * ships a newer bundled manifest still wins over an older cache, and a
     * remote update wins over the bundled baseline. If both fail to parse we
     * return null so callers know to fail gracefully.
     */
    private static JSONObject readManifest() {
        JSONObject bundled = readManifestFile(new File(MANIFEST_BUNDLED_PATH));
        JSONObject cached  = readManifestFile(new File(MANIFEST_REMOTE_CACHE));
        if (bundled == null) return cached;
        if (cached  == null) return bundled;
        int bv = bundled.optInt("version", 0);
        int cv = cached.optInt("version", 0);
        return cv > bv ? cached : bundled;
    }

    private static JSONObject readManifestFile(File f) {
        if (!f.exists()) return null;
        try (FileInputStream fis = new FileInputStream(f)) {
            byte[] buf = new byte[(int) f.length()];
            int totalRead = 0;
            while (totalRead < buf.length) {
                int n = fis.read(buf, totalRead, buf.length - totalRead);
                if (n == -1) break;
                totalRead += n;
            }
            String json = new String(buf, 0, totalRead, "UTF-8");
            JSONObject parsed = (JSONObject) new JSONTokener(json).nextValue();
            // Reject manifests that don't declare a version — without one we can't
            // make the bundled-vs-cached precedence call.
            if (!parsed.has("version") || parsed.optJSONArray("models") == null) {
                logger.warn(TAG + ": manifest at " + f.getAbsolutePath() + " missing required fields");
                return null;
            }
            return parsed;
        } catch (Exception e) {
            logger.warn(TAG + ": failed to read manifest at " + f.getAbsolutePath() + ": " + e.getMessage());
            return null;
        }
    }

    /**
     * 0.1.20: Lack {id, name, hex} aus {@code paints} des Modells oder null (keine Liste, unbekannte Kennung,
     * eigene Farbe). Nur lesen; Hex ist eine Näherung (manifest.paintsHinweis).
     */
    public static JSONObject lackFuer(JSONObject manifest, String modelId, String paintId) {
        return lackFuer(manifest, modelId, paintId, null);
    }

    /** RGB-Abstand, bis zu dem eine alte Farbwahl ohne paintId als „nächster Ton“ gilt (sonst eigene Farbe/Beispiel). */
    static final double NAECHSTER_TON_MAX = 60.0;

    /**
     * 0.1.20 (Koordination): Wie {@link #lackFuer(JSONObject, String, String)}; hat die gespeicherte Wahl noch keine
     * paintId (Stand vor 0.1.20), wird die Farbe auf den nächsten offiziellen Ton des Modells abgebildet
     * ({@code abgebildet: true}), wenn er nah genug liegt. Die gespeicherte Farbe selbst bleibt unverändert.
     */
    public static JSONObject lackFuer(JSONObject manifest, String modelId, String paintId, String farbe) {
        if (manifest == null || modelId == null) return null;
        JSONObject model = findModel(manifest, modelId);
        org.json.JSONArray paints = model == null ? null : model.optJSONArray("paints");
        if ((paintId == null || paintId.isEmpty()) && farbe != null && farbe.matches("^#[0-9A-Fa-f]{6}$") && paints != null) {
            JSONObject best = null;
            double bestD = Double.MAX_VALUE;
            for (int i = 0; i < paints.length(); i++) {
                JSONObject p = paints.optJSONObject(i);
                String h = p == null || p.isNull("hex") ? "" : p.optString("hex", "");
                if (!h.matches("^#[0-9A-Fa-f]{6}$")) continue;
                double d = rgbAbstand(farbe, h);
                if (d < bestD) { bestD = d; best = p; }
            }
            if (best == null || bestD > NAECHSTER_TON_MAX) return null;
            try {
                return new JSONObject().put("id", best.optString("id")).put("name", best.optString("name"))
                        .put("hex", best.opt("hex")).put("abgebildet", true);
            } catch (Exception e) {
                return null;
            }
        }
        if (paintId == null || paintId.isEmpty()) return null;
        for (int i = 0; paints != null && i < paints.length(); i++) {
            JSONObject p = paints.optJSONObject(i);
            if (p != null && paintId.equals(p.optString("id"))) {
                try {
                    return new JSONObject().put("id", p.optString("id")).put("name", p.optString("name"))
                            .put("hex", p.isNull("hex") ? JSONObject.NULL : p.opt("hex"));
                } catch (Exception e) {
                    return null;
                }
            }
        }
        return null;
    }

    static double rgbAbstand(String a, String b) {
        int dr = Integer.parseInt(a.substring(1, 3), 16) - Integer.parseInt(b.substring(1, 3), 16);
        int dg = Integer.parseInt(a.substring(3, 5), 16) - Integer.parseInt(b.substring(3, 5), 16);
        int db = Integer.parseInt(a.substring(5, 7), 16) - Integer.parseInt(b.substring(5, 7), 16);
        return Math.sqrt(dr * dr + dg * dg + db * db);
    }

    /** 0.1.20: Modell + Lack für Kopplungen (nur lesen): {modelId, name, paint|null}. */
    public static JSONObject fahrzeugAussehen() {
        try {
            JSONObject vehicle = UnifiedConfigManager.getVehicle();
            JSONObject manifest = readManifest();
            String id = VehicleModelSelection.resolvedModelId(vehicle.optString("modelId", ""),
                    VehicleModelSelection.normalizeSource(vehicle.optString("modelSource", ""), vehicle.optString("modelId", "")));
            if (id == null || id.isEmpty() || (manifest != null && findModel(manifest, id) == null)) return null;
            JSONObject model = manifest == null ? null : findModel(manifest, id);
            JSONObject lack = lackFuer(manifest, id, vehicle.optString("paintId", ""), vehicle.optString("color", ""));
            return new JSONObject().put("modelId", id)
                    .put("name", model != null ? model.optString("nameEu", model.optString("name", id)) : id)
                    .put("color", vehicle.optString("color", ""))
                    .put("paint", lack != null ? lack : JSONObject.NULL);
        } catch (Throwable t) {
            return null;
        }
    }

    private static JSONObject findModel(JSONObject manifest, String id) {
        JSONArray arr = manifest.optJSONArray("models");
        if (arr == null) return null;
        String canonical = VehicleModelSelection.canonicalModelId(id);
        if (canonical == null) return null;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject m = arr.optJSONObject(i);
            if (m != null && canonical.equals(m.optString("id"))) return m;
        }
        return null;
    }

    private static String queryParam(String path, String key) {
        int q = path.indexOf('?');
        if (q < 0) return null;
        String query = path.substring(q + 1);
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq < 0) continue;
            if (key.equals(pair.substring(0, eq))) {
                try {
                    return java.net.URLDecoder.decode(pair.substring(eq + 1), "UTF-8");
                } catch (Exception e) {
                    return null;
                }
            }
        }
        return null;
    }

    private static String bytesToHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }
}
