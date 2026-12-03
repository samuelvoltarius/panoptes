package at.greenchili.surfmate.server;

import at.greenchili.surfmate.BuildConfig;
import at.greenchili.surfmate.config.UnifiedConfigManager;
import at.greenchili.surfmate.rueckmeldung.AutoAngaben;
import at.greenchili.surfmate.rueckmeldung.SupportPaket;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Support-Paket (0.1.43.28). Der Fahrer stellt im Stand (Gang P, 0 km/h) ein Paket zusammen, sieht jeden Teil und gibt
 * es bewusst frei. Kein automatischer Upload, nie. Wege nach draußen nur auf Knopfdruck: ZIP herunterladen oder an den
 * eigenen Telegram-Bot (Besitzer-Chat).
 *
 * <ul>
 *   <li>{@code GET  /api/support/paket} – Stand, Entwurf (falls offen), fertige Pakete</li>
 *   <li>{@code POST /api/support/paket/entwurf {zeit, text}} – Entwurf mit Softwarestand und Protokollauszug</li>
 *   <li>{@code POST /api/support/paket/bildschirm {verzoegerung}} – Bildschirmfoto, nur direkt am Auto</li>
 *   <li>{@code GET  /api/support/paket/bildschirm} – Bild des Entwurfs für die Vorschau</li>
 *   <li>{@code POST /api/support/paket/freigeben {id, teile}} – nur die gewählten Teile als ZIP ablegen</li>
 *   <li>{@code POST /api/support/paket/verwerfen} – Entwurf weg</li>
 *   <li>{@code GET  /api/support/paket/datei/<name>} – ZIP herunterladen</li>
 *   <li>{@code POST /api/support/paket/telegram {name}} – an den eigenen Bot</li>
 *   <li>{@code POST /api/support/paket/loeschen {name}} – ein fertiges Paket löschen</li>
 * </ul>
 *
 * <p>Zugriff ({@link #zugriff}): Autobildschirm und voller Login (Zugangscode) ja; Kopplungen (Handy-App-API, Cockpit,
 * HA …) nie; Web-Sitzung einer Kopplung nur mit Recht {@code support} (Standard aus, nie automatisch); PC-Web nie.
 * Erstellen und Freigeben stehen im Befehlsprotokoll ({@code support.erstellt}, {@code support.freigegeben}).
 */
public final class SupportPaketApiHandler {

    private SupportPaketApiHandler() {}

    public static final String PFAD = "/api/support/paket";
    static final long ENTWURF_MS = 30 * 60_000L;
    static final int VERZOEGERUNG_MAX_S = 10;
    /** Daran wird das Auto als stehend erkannt: Gang P und (gerundet) 0 km/h. */
    static final double STAND_KMH = 0.5;

    static {
        SupportPaket.setzeVorhandeneBereinigung(z -> at.greenchili.surfmate.genai.GenAiContext.schwaerzeZeile(
                at.greenchili.surfmate.logging.LogUploader.schwaerzen(z)));
    }

    private static SupportPaket.Entwurf entwurf;

    /** Für Tests ersetzbar: Gerät (Stand, Logs, Bild, Telegram). */
    interface Geraet {
        boolean gangP();
        double kmh();
        JSONObject software();
        LinkedHashMap<String, List<String>> protokoll(long zeitMs, TimeZone tz);
        /** PNG oder null; {@code grund} bei Fehler in r[0]. */
        byte[] bildschirm(String[] grund);
        /** Datenschutz-Modus für Bildschirmfotos an? */
        boolean datenschutzModus();
        void datenschutzModus(boolean an);
        /** Antwort-Status des Bots: ok, aus, nicht_erreichbar, fehler. */
        String telegram(File zip, String caption);
        File ordner();
    }

    static volatile Geraet geraet = new Echt();

    // ------------------------------------------------------------------ Zugriff

    enum Zugriff { VOLL, OHNE_BILD, VERBOTEN }

    /**
     * Rein: Wer darf? {@code extern} = Kopplungs-JWT, {@code handyWeb} = Web-Sitzung einer Kopplung, {@code pc} =
     * Art pc dahinter, {@code recht} = die Kopplung dahinter hat {@code support}, {@code direkt} = Autobildschirm.
     * Ein Bildschirmfoto nimmt nur der Autobildschirm auf.
     */
    static Zugriff zugriff(boolean extern, boolean handyWeb, boolean pc, boolean recht, boolean direkt) {
        if (extern) return Zugriff.VERBOTEN;
        if (handyWeb) return pc || !recht ? Zugriff.VERBOTEN : Zugriff.OHNE_BILD;
        return direkt ? Zugriff.VOLL : Zugriff.OHNE_BILD;
    }

    /** Rein: steht das Auto (Gang P belegt, 0 km/h)? Ohne Gang-Beleg nein (fail-closed). */
    static boolean standOk(boolean gangP, double kmh) {
        return gangP && kmh >= 0 && kmh < STAND_KMH;
    }

    private static Zugriff zugriffJetzt() {
        boolean web = AuthMiddleware.isHandyWebRequest();
        String kid = web ? AuthMiddleware.requestWebKopplungsId() : null;
        boolean pc = false, recht = false;
        if (kid != null) {
            try {
                at.greenchili.surfmate.auth.Kopplungen k = at.greenchili.surfmate.auth.Kopplungen.get();
                pc = k.istPc(kid);
                recht = k.hatRecht(kid, at.greenchili.surfmate.auth.Kopplungen.RECHT_SUPPORT);
            } catch (Throwable t) {
                recht = false;
            }
        }
        return zugriff(AuthMiddleware.isExternRequest(), web, pc, recht, AuthMiddleware.isDirektAmAuto());
    }

    // ------------------------------------------------------------------ Routen

    public static boolean handle(String method, String path, String body, OutputStream out) throws Exception {
        String p = path.contains("?") ? path.substring(0, path.indexOf('?')) : path;
        if (!p.equals(PFAD) && !p.startsWith(PFAD + "/")) return false;
        Zugriff z = zugriffJetzt();
        if (z == Zugriff.VERBOTEN) {
            BefehlsLog.grund("support_recht_fehlt");
            HttpResponse.sendJson(out, 403, ExternGuard.rechtFehltAntwort(
                    at.greenchili.surfmate.auth.Kopplungen.RECHT_SUPPORT).toString());
            return true;
        }
        return route(method, p, body, out, z, System.currentTimeMillis());
    }

    static boolean route(String method, String p, String body, OutputStream out, Zugriff z, long jetzt) throws Exception {
        String rest = p.length() > PFAD.length() ? p.substring(PFAD.length() + 1) : "";
        JSONObject req = json(body);
        if ("GET".equals(method) && rest.isEmpty()) {
            HttpResponse.sendJson(out, stand(z, jetzt).toString());
            return true;
        }
        if ("GET".equals(method) && rest.equals("bildschirm")) {
            SupportPaket.Entwurf e = aktuell(jetzt);
            if (e == null || e.bild == null) {
                HttpResponse.sendJson(out, 404, "{\"ok\":false,\"grund\":\"kein_bild\"}");
            } else {
                HttpResponse.sendBinaryNoStore(out, "image/png", e.bild, null);
            }
            return true;
        }
        if ("GET".equals(method) && rest.startsWith("datei/")) {
            datei(rest.substring(6), out);
            return true;
        }
        if (!"POST".equals(method)) {
            HttpResponse.sendError(out, 405, "Method Not Allowed");
            return true;
        }
        switch (rest) {
            case "entwurf": erstellen(req, out, jetzt); return true;
            case "bildschirm": bildschirm(req, out, z, jetzt); return true;
            case "freigeben": freigeben(req, out, jetzt); return true;
            case "verwerfen":
                synchronized (SupportPaketApiHandler.class) { entwurf = null; }
                HttpResponse.sendJson(out, "{\"ok\":true}");
                return true;
            case "telegram": telegram(req, out); return true;
            case "loeschen": loeschen(req, out); return true;
            default:
                HttpResponse.sendJson(out, 404, "{\"ok\":false,\"grund\":\"unbekannt\"}");
                return true;
        }
    }

    static JSONObject stand(Zugriff z, long jetzt) throws Exception {
        Geraet g = geraet;
        boolean imStand = standOk(g.gangP(), g.kmh());
        JSONObject o = new JSONObject().put("ok", true).put("imStand", imStand)
                .put("bildErlaubt", z == Zugriff.VOLL).put("datenschutzModus", g.datenschutzModus())
                .put("grenzen", new JSONObject().put("textMax", SupportPaket.TEXT_MAX).put("zipMax", SupportPaket.ZIP_MAX)
                        .put("bildMax", SupportPaket.BILD_MAX).put("protokollMax", SupportPaket.PROTOKOLL_MAX)
                        .put("vorMin", SupportPaket.VOR_MS / 60_000L).put("nachMin", SupportPaket.NACH_MS / 60_000L)
                        .put("pakete", SupportPaket.PAKETE_MAX).put("verzoegerungMax", VERZOEGERUNG_MAX_S));
        SupportPaket.Entwurf e = aktuell(jetzt);
        o.put("entwurf", e == null ? JSONObject.NULL : e.vorschau(TimeZone.getDefault()));
        o.put("pakete", pakete());
        return o;
    }

    private static void erstellen(JSONObject req, OutputStream out, long jetzt) throws Exception {
        Geraet g = geraet;
        if (!standOk(g.gangP(), g.kmh())) {
            BefehlsLog.ereignis("support.erstellt", "nicht_im_stand", null, null);
            HttpResponse.sendJson(out, 409, "{\"ok\":false,\"grund\":\"nicht_im_stand\"}");
            return;
        }
        long zeit = req.optLong("zeit", 0L);
        if (!SupportPaket.zeitOk(zeit, jetzt)) {
            HttpResponse.sendJson(out, 400, "{\"ok\":false,\"grund\":\"zeit\"}");
            return;
        }
        String text = req.optString("text", "");
        if (text.codePointCount(0, text.length()) > SupportPaket.TEXT_MAX) {
            HttpResponse.sendJson(out, 400, "{\"ok\":false,\"grund\":\"text_zu_lang\"}");
            return;
        }
        TimeZone tz = TimeZone.getDefault();
        SupportPaket.Entwurf e = new SupportPaket.Entwurf(UUID.randomUUID().toString(), jetzt, zeit,
                SupportPaket.beschreibung(text), g.software(), g.protokoll(zeit, tz));
        synchronized (SupportPaketApiHandler.class) { entwurf = e; }
        BefehlsLog.ereignis("support.erstellt", "ok", null, null);
        HttpResponse.sendJson(out, new JSONObject().put("ok", true).put("entwurf", e.vorschau(tz)).toString());
    }

    private static void bildschirm(JSONObject req, OutputStream out, Zugriff z, long jetzt) throws Exception {
        if (z != Zugriff.VOLL) {
            HttpResponse.sendJson(out, 403, "{\"ok\":false,\"grund\":\"nur_am_auto\"}");
            return;
        }
        Geraet g = geraet;
        SupportPaket.Entwurf e = aktuell(jetzt);
        if (e == null) {
            HttpResponse.sendJson(out, 409, "{\"ok\":false,\"grund\":\"kein_entwurf\"}");
            return;
        }
        if (!standOk(g.gangP(), g.kmh())) {
            HttpResponse.sendJson(out, 409, "{\"ok\":false,\"grund\":\"nicht_im_stand\"}");
            return;
        }
        int s = Math.max(0, Math.min(VERZOEGERUNG_MAX_S, req.optInt("verzoegerung", 0)));
        // Die vorhandene Screenshot-Filterung (Datenschutz-Modus) für die Aufnahme einschalten, danach wie vorher.
        boolean vorher = g.datenschutzModus();
        String[] grund = new String[1];
        byte[] png;
        try {
            if (!vorher) g.datenschutzModus(true);
            // Seiten fragen den Modus jede Sekunde ab: mindestens 2 s warten, damit die Masken stehen
            Thread.sleep(Math.max(2, s) * 1000L);
            png = mitZeitlimit(g, grund, AUFNAHME_MAX_MS);
        } finally {
            if (!vorher) g.datenschutzModus(false);
        }
        if (png == null || !SupportPaket.istPng(png)) {
            e.bild = null;
            e.bildGrund = grund[0] == null ? "aufnahme_fehlgeschlagen" : grund[0];
            HttpResponse.sendJson(out, 502, new JSONObject().put("ok", false).put("grund", e.bildGrund).toString());
            return;
        }
        if (png.length > SupportPaket.BILD_MAX) {
            e.bild = null;
            e.bildGrund = "zu_gross";
            HttpResponse.sendJson(out, 413, "{\"ok\":false,\"grund\":\"zu_gross\"}");
            return;
        }
        e.bild = png;
        e.bildGrund = null;
        HttpResponse.sendJson(out, new JSONObject().put("ok", true).put("bytes", png.length).toString());
    }

    /** Höchstdauer der Aufnahme selbst; danach gilt sie als fehlgeschlagen und der Datenschutz-Modus geht zurück. */
    static long AUFNAHME_MAX_MS = 15_000L;

    /**
     * Die Aufnahme läuft in einem eigenen Thread: Ein hängender SurfaceFlinger-Aufruf (im Emulator gesehen) darf weder
     * die Anfrage noch den Datenschutz-Modus festhalten. Ein spätes Bild wird verworfen.
     */
    static byte[] mitZeitlimit(Geraet g, String[] grund, long maxMs) {
        java.util.concurrent.FutureTask<byte[]> f = new java.util.concurrent.FutureTask<>(() -> g.bildschirm(grund));
        Thread t = new Thread(f, "SupportPaketBild");
        t.setDaemon(true);
        t.start();
        try {
            return f.get(maxMs, TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.TimeoutException te) {
            f.cancel(true);
            grund[0] = "zeitlimit";
            return null;
        } catch (Throwable x) {
            grund[0] = "aufnahme_fehlgeschlagen";
            return null;
        }
    }

    private static void freigeben(JSONObject req, OutputStream out, long jetzt) throws Exception {
        Geraet g = geraet;
        SupportPaket.Entwurf e = aktuell(jetzt);
        if (e == null || !e.id.equals(req.optString("id", ""))) {
            HttpResponse.sendJson(out, 409, "{\"ok\":false,\"grund\":\"entwurf_alt\"}");
            return;
        }
        if (!standOk(g.gangP(), g.kmh())) {
            BefehlsLog.ereignis("support.freigegeben", "nicht_im_stand", null, null);
            HttpResponse.sendJson(out, 409, "{\"ok\":false,\"grund\":\"nicht_im_stand\"}");
            return;
        }
        List<String> teile = SupportPaket.auswahl(req.optJSONArray("teile"), e);
        if (teile.isEmpty()) {
            HttpResponse.sendJson(out, 400, "{\"ok\":false,\"grund\":\"nichts_gewaehlt\"}");
            return;
        }
        File dir = g.ordner();
        if (dir == null) {
            HttpResponse.sendJson(out, 500, "{\"ok\":false,\"grund\":\"speicher\"}");
            return;
        }
        if (!dir.isDirectory() && !dir.mkdirs()) {
            HttpResponse.sendJson(out, 500, "{\"ok\":false,\"grund\":\"speicher\"}");
            return;
        }
        if (liste(dir).length >= SupportPaket.PAKETE_MAX) {
            HttpResponse.sendJson(out, 409, "{\"ok\":false,\"grund\":\"voll\"}");
            return;
        }
        TimeZone tz = TimeZone.getDefault();
        SupportPaket.Paket paket = SupportPaket.zip(e, teile, jetzt, tz);
        if (paket == null) {
            BefehlsLog.ereignis("support.freigegeben", "zu_gross", null, null);
            HttpResponse.sendJson(out, 413, "{\"ok\":false,\"grund\":\"zu_gross\"}");
            return;
        }
        String name = SupportPaket.name(jetzt, tz);
        File ziel = new File(dir, name);
        File tmp = new File(dir, name + ".tmp");
        Files.write(tmp.toPath(), paket.zip);
        if (!tmp.renameTo(ziel)) {
            tmp.delete();
            HttpResponse.sendJson(out, 500, "{\"ok\":false,\"grund\":\"speicher\"}");
            return;
        }
        synchronized (SupportPaketApiHandler.class) { if (entwurf == e) entwurf = null; }
        BefehlsLog.ereignis("support.freigegeben", "ok", null, null);
        HttpResponse.sendJson(out, new JSONObject().put("ok", true).put("name", name).put("bytes", paket.zip.length)
                .put("teile", new JSONArray(paket.teile)).toString());
    }

    private static void datei(String name, OutputStream out) throws Exception {
        File f = paketDatei(name);
        if (f == null) {
            HttpResponse.sendJson(out, 404, "{\"ok\":false,\"grund\":\"nicht_da\"}");
            return;
        }
        byte[] b = Files.readAllBytes(f.toPath());
        HttpResponse.sendAttachmentNoStoreHeaders(out, "application/zip", name);
        out.write(b);
        out.flush();
    }

    private static void telegram(JSONObject req, OutputStream out) throws Exception {
        String name = req.optString("name", "");
        File f = paketDatei(name);
        if (f == null) {
            HttpResponse.sendJson(out, 404, "{\"ok\":false,\"grund\":\"nicht_da\"}");
            return;
        }
        String st = geraet.telegram(f, "Panoptes Support-Paket " + name);
        BefehlsLog.ereignis("support.telegram", st, null, null);
        HttpResponse.sendJson(out, "ok".equals(st) ? 200 : 502,
                new JSONObject().put("ok", "ok".equals(st)).put("stand", st).toString());
    }

    private static void loeschen(JSONObject req, OutputStream out) throws Exception {
        File f = paketDatei(req.optString("name", ""));
        if (f == null) {
            HttpResponse.sendJson(out, 404, "{\"ok\":false,\"grund\":\"nicht_da\"}");
            return;
        }
        boolean ok = f.delete();
        BefehlsLog.ereignis("support.geloescht", ok ? "ok" : "fehler", null, null);
        HttpResponse.sendJson(out, new JSONObject().put("ok", ok).toString());
    }

    // ------------------------------------------------------------------ Hilfen

    /** Nur Namen nach {@link SupportPaket#NAME}, nur im eigenen Ordner, keine Links. Sonst null. */
    static File paketDatei(String name) {
        if (name == null || !SupportPaket.NAME.matcher(name).matches()) return null;
        File dir = geraet.ordner();
        if (dir == null) return null;
        File f = new File(dir, name);
        try {
            if (!f.isFile() || Files.isSymbolicLink(f.toPath())) return null;
            if (!f.getCanonicalFile().getParentFile().equals(dir.getCanonicalFile())) return null;
        } catch (Exception e) {
            return null;
        }
        return f;
    }

    private static File[] liste(File dir) {
        File[] l = dir == null ? null : dir.listFiles((d, n) -> SupportPaket.NAME.matcher(n).matches());
        if (l == null) return new File[0];
        java.util.Arrays.sort(l, (a, b) -> b.getName().compareTo(a.getName()));
        return l;
    }

    static JSONArray pakete() {
        JSONArray a = new JSONArray();
        for (File f : liste(geraet.ordner())) {
            try {
                a.put(new JSONObject().put("name", f.getName()).put("bytes", f.length()).put("zeit", f.lastModified()));
            } catch (Exception ignored) { }
        }
        return a;
    }

    private static synchronized SupportPaket.Entwurf aktuell(long jetzt) {
        if (entwurf != null && jetzt - entwurf.erstellt > ENTWURF_MS) entwurf = null;
        return entwurf;
    }

    static synchronized void zuruecksetzen() {
        entwurf = null;
    }

    private static JSONObject json(String body) {
        try {
            return new JSONObject(body == null || body.trim().isEmpty() ? "{}" : body);
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    // ------------------------------------------------------------------ Gerät (Daemon)

    static final class Echt implements Geraet {

        public boolean gangP() {
            try {
                return at.greenchili.surfmate.communication.VehicleCommunicationSafety.isParked();
            } catch (Throwable t) {
                return false;
            }
        }

        public double kmh() {
            try {
                return at.greenchili.surfmate.byd.Stillstand.tempoJetzt(
                        at.greenchili.surfmate.byd.BydDataCollector.getInstance().getData());
            } catch (Throwable t) {
                return Double.NaN;
            }
        }

        public JSONObject software() {
            JSONObject root;
            try {
                root = UnifiedConfigManager.loadConfig();
            } catch (Throwable t) {
                root = new JSONObject();
            }
            return SupportPaket.software(BuildConfig.VERSION_NAME, launcherVersion(), AutoAngaben.dilink(),
                    AutoAngaben.firmware(), AutoAngaben.modell(root), android.os.Build.VERSION.RELEASE,
                    android.os.Build.MODEL);
        }

        static String launcherVersion() {
            String aus = shell(new String[]{"dumpsys", "package", at.greenchili.surfmate.appupdate.LauncherPaket.PAKET}, 64 * 1024);
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("versionName=([0-9][0-9A-Za-z.-]{0,30})").matcher(aus);
            return m.find() ? m.group(1) : null;
        }

        public LinkedHashMap<String, List<String>> protokoll(long zeitMs, TimeZone tz) {
            LinkedHashMap<String, List<String>> m = new LinkedHashMap<>();
            // App-Log: die App schreibt über android.util.Log, darum logcat (Zeilen der App-Prozesse)
            String roh = shell(new String[]{"logcat", "-d", "-t", "30000", "-b", "main", "-b", "system", "-b", "crash", "-v", "year"},
                    6 * 1024 * 1024);
            String[] lc = SupportPaket.logcatTeilen(roh, appPids());
            put(m, "app", SupportPaket.fenster(lc[0], zeitMs, SupportPaket.VOR_MS, SupportPaket.NACH_MS,
                    SupportPaket.ZEILEN_JE_QUELLE, tz));
            for (String k : new String[]{"camera", "accsentry", "sentry", "telegram", "launcher", "tailscale", "wireguard"}) {
                try {
                    String pfad = at.greenchili.surfmate.logging.DaemonLogPaths.pathFor(k);
                    if (pfad == null || !new File(pfad).isFile()) continue;
                    String t = at.greenchili.surfmate.logging.LogUploader.readRedactedTail(pfad, 1_500_000L);
                    put(m, k, SupportPaket.fenster(t, zeitMs, SupportPaket.VOR_MS, SupportPaket.NACH_MS,
                            SupportPaket.ZEILEN_JE_QUELLE, tz));
                } catch (Throwable ignored) { }
            }
            put(m, "logcat", SupportPaket.fenster(lc[1], zeitMs, SupportPaket.VOR_MS, SupportPaket.NACH_MS,
                    SupportPaket.ZEILEN_JE_QUELLE, tz));
            return m;
        }

        private static void put(LinkedHashMap<String, List<String>> m, String k, List<String> z) {
            if (z != null && !z.isEmpty()) m.put(k, z);
        }

        static java.util.Set<Integer> appPids() {
            java.util.Set<Integer> s = new java.util.HashSet<>();
            String aus = shell(new String[]{"ps", "-A", "-o", "PID,NAME"}, 256 * 1024);
            for (String z : aus.split("\\r?\\n")) {
                String[] t = z.trim().split("\\s+");
                if (t.length == 2 && (t[1].equals("at.greenchili.surfmate") || t[1].startsWith("at.greenchili.surfmate:"))) {
                    try {
                        s.add(Integer.parseInt(t[0]));
                    } catch (NumberFormatException ignored) { }
                }
            }
            return s;
        }

        public byte[] bildschirm(String[] grund) {
            File f = null;
            try {
                File dir = ordner();
                if (dir == null || (!dir.isDirectory() && !dir.mkdirs())) {
                    grund[0] = "speicher";
                    return null;
                }
                f = new File(dir, "bild_" + System.nanoTime() + ".png.tmp");
                at.greenchili.surfmate.surveillance.DisplayScreenshot.Result r =
                        at.greenchili.surfmate.surveillance.DisplayScreenshot.captureHeadUnit(
                                at.greenchili.surfmate.daemon.CameraDaemon.getAppContext(), f);
                if (!r.ok) {
                    grund[0] = "aufnahme_fehlgeschlagen";
                    return null;
                }
                if (f.length() > SupportPaket.BILD_MAX) {
                    grund[0] = "zu_gross";
                    return null;
                }
                return Files.readAllBytes(f.toPath());
            } catch (Throwable t) {
                grund[0] = "aufnahme_fehlgeschlagen";
                return null;
            } finally {
                if (f != null) f.delete();   // nur die eigene Zwischendatei
            }
        }

        public boolean datenschutzModus() {
            try {
                return UnifiedConfigManager.isScreenshotPrivacyModeEnabled();
            } catch (Throwable t) {
                return false;
            }
        }

        public void datenschutzModus(boolean an) {
            try {
                UnifiedConfigManager.setScreenshotPrivacyModeEnabled(an);
            } catch (Throwable ignored) { }
        }

        public String telegram(File zip, String caption) {
            return at.greenchili.surfmate.telegram.TelegramNotifier.sendeSupportPaket(zip.getAbsolutePath(), caption);
        }

        public File ordner() {
            try {
                return new File(at.greenchili.surfmate.util.DaemonStorage.path("support"));
            } catch (Throwable t) {
                return null;
            }
        }

        /** Shell-Aufruf als Daemon (uid 2000), höchstens 10 s, höchstens {@code max} Bytes. Nie null. */
        static String shell(String[] cmd, int max) {
            Process p = null;
            try {
                p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
                java.io.InputStream in = p.getInputStream();
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[16 * 1024];
                long ende = System.currentTimeMillis() + 10_000L;
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (bos.size() < max) bos.write(buf, 0, Math.min(n, max - bos.size()));
                    if (System.currentTimeMillis() > ende) break;
                }
                p.waitFor(2, TimeUnit.SECONDS);
                return new String(bos.toByteArray(), StandardCharsets.UTF_8);
            } catch (Throwable t) {
                return "";
            } finally {
                if (p != null) p.destroy();
            }
        }
    }
}
