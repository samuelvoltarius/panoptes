package at.greenchili.surfmate.server;

import at.greenchili.surfmate.config.UnifiedConfigManager;
import at.greenchili.surfmate.logging.DaemonLogger;
import at.greenchili.surfmate.ui.model.DaemonType;
import at.greenchili.surfmate.util.DaemonStorage;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileWriter;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * System settings that used to exist only on the head-unit screen: which optional
 * daemons and tunnels run, and the Tailscale node itself.
 *
 * <p>Runs inside the camera daemon (shell uid), so it can read the process table,
 * write the cross-uid stop sentinels and talk to tailscaled's local socket directly.
 * The desired on/off state is written to the unified-config section
 * {@code daemons}; the app's 30 s health check reads that section and starts what is
 * enabled. Switching something off is applied here immediately (sentinel + kill), so
 * it does not depend on the app process being alive.
 *
 * <p>Routes (all behind the normal web login; not reachable from automations):
 * <ul>
 *   <li>{@code GET  /api/system/status} — daemons with enabled/running/stopped</li>
 *   <li>{@code POST /api/system/daemon} — {@code {"type":"TAILSCALE_TUNNEL","enabled":true}}</li>
 *   <li>{@code GET  /api/system/tailscale} — backend state, IPs, host and DNS name</li>
 *   <li>{@code POST /api/system/tailscale/hostname} — {@code {"hostname":"surfmate"}}</li>
 *   <li>{@code GET  /api/system/capabilities} — was dieses Auto kann (Tacho-Anzeige, Head-up-Anzeige)</li>
 *   <li>{@code GET  /api/system/profile} — Anrede und Fahrzeugname für die Kopfzeile</li>
 *   <li>{@code POST /api/system/profile} — {@code {"displayName":"…","vehicleName":"…"}}</li>
 *   <li>{@code GET|POST /api/system/manual-vehicle} — unbekanntes Fahrzeug mit Name,
 *       Akkugröße und manuellem SoC erfassen</li>
 * </ul>
 */
public class SystemApiHandler {

    private static final String TAG = "SystemApiHandler";
    private static final DaemonLogger logger = DaemonLogger.getInstance(TAG);

    private static final String DAEMONS_SECTION = "daemons";
    private static final String TAILSCALE_CLI =
            DaemonStorage.rebase("/data/user_de/0/com.android.shell/surfmate/.tailscale") + "/tailscale";
    private static final String TAILSCALE_SOCKET = "127.0.0.1:8632";
    private static final Pattern HOSTNAME = Pattern.compile("^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$");

    /** Daemons the web may switch. The camera daemon hosts this very server, so it is not one of them. */
    private static final DaemonType[] SWITCHABLE = {
            DaemonType.TAILSCALE_TUNNEL,
            DaemonType.TELEGRAM_DAEMON,
            DaemonType.WIREGUARD_TUNNEL,
    };

    /** Shown read-only, so the page gives the whole picture. */
    private static final DaemonType[] CORE = {
            DaemonType.CAMERA_DAEMON,
            DaemonType.SENTRY_DAEMON,
            DaemonType.ACC_SENTRY_DAEMON,
    };

    /**
     * Fallback für Typen ohne Eintrag im Abschnitt: leer (Koordination 0.1.9: Tailscale bei Neuinstallation aus).
     * Die App schreibt beim ersten Start den wirksamen Zustand fest (Bestand an, PreferencesManager), danach
     * steht jeder schaltbare Typ im Abschnitt.
     */
    private static final Set<DaemonType> DEFAULT_ON = new HashSet<>();

    /** 0.1.13: aktueller Wert, gesicherter Ursprung, Doze-Zustand (nur lesen). */
    static JSONObject eingriffeStand() throws Exception {
        String aktuell = shellText("settings get global stay_on_while_plugged_in").trim();
        String ursprung = "", wlanUrsprung = "";
        try {
            for (String z : new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(
                    at.greenchili.surfmate.power.SystemEingriffe.URSPRUNG_DATEI)), "UTF-8").split("\n")) {
                if (z.startsWith("global.stay_on_while_plugged_in=") && ursprung.isEmpty()) ursprung = z.substring(z.indexOf('=') + 1).trim();
                if (z.startsWith("global.wifi_on=") && wlanUrsprung.isEmpty()) wlanUrsprung = z.substring(z.indexOf('=') + 1).trim();
            }
        } catch (Exception ignored) {
        }
        String doze = shellText("dumpsys deviceidle enabled 2>/dev/null").trim();
        return new JSONObject().put("stayOnWhilePluggedIn", aktuell).put("stayOnUrsprung", ursprung.isEmpty() ? JSONObject.NULL : ursprung)
                .put("stayOnVonPanoptes", "7".equals(aktuell))
                .put("doze", doze.isEmpty() ? JSONObject.NULL : doze)
                .put("wifiOn", nullWennLeer(shellText("settings get global wifi_on").trim()))
                .put("wifiUrsprung", nullWennLeer(wlanUrsprung))
                .put("wifiKeepAliveAus", at.greenchili.surfmate.config.UnifiedConfigManager.isWifiKeepAliveSuppressed())
                .put("weg2Waechter", at.greenchili.surfmate.power.Weg2Waechter.stand());
    }

    private static Object nullWennLeer(String s) {
        return s == null || s.isEmpty() ? JSONObject.NULL : s;
    }

    private static String shellText(String cmd) {
        try {
            Process p = new ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).start();
            byte[] b = new byte[4096];
            int n = p.getInputStream().read(b);
            if (!p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) p.destroyForcibly();
            return n > 0 ? new String(b, 0, n, "UTF-8") : "";
        } catch (Exception e) {
            return "";
        }
    }

    public static boolean handle(String method, String path, String body, OutputStream out)
            throws Exception {
        // 0.1.13: globale Eingriffe – Stand und ausdrückliches Zurücksetzen (nicht über die Kopplung)
        if (path.equals("/api/system/eingriffe") && method.equals("GET")) {
            HttpResponse.sendJson(out, eingriffeStand().toString());
            return true;
        }
        if (path.equals("/api/system/eingriffe/zuruecksetzen") && method.equals("POST")) {
            if (AuthMiddleware.requestKopplungsId() != null) {
                HttpResponse.sendJson(out, 403, "{\"success\":false,\"error\":\"nur_im_auto\"}");
                return true;
            }
            String r = shellText(at.greenchili.surfmate.power.SystemEingriffe.zuruecksetzenSkript());
            HttpResponse.sendJson(out, eingriffeStand().put("success", r.contains("ok")).toString());
            return true;
        }
        // 0.1.33: Abrufe je Gerät und Minute (ExternGuard sperrt den Pfad für Kopplungen)
        if (path.equals("/api/system/zugriffe") && method.equals("GET")) {
            HttpResponse.sendJson(out, ZugriffsLog.alsJson().toString());
            return true;
        }
        // 0.1.34 Befehls-Log: wer hat was wann gemacht – ganz nur am Auto oder mit Login (ExternGuard sperrt den Pfad
        // für Kopplungen); die Web-Sitzung der Handy-App sieht wie das Handy selbst nur die eigenen Einträge, alle nur
        // mit Recht „protokoll“
        if ((path.equals("/api/system/befehle") || path.startsWith("/api/system/befehle?")) && method.equals("GET")) {
            if (AuthMiddleware.isExternRequest()) {
                HttpResponse.sendJson(out, 403, "{\"success\":false,\"error\":\"nur_im_auto\"}");
                return true;
            }
            if (AuthMiddleware.isHandyWebRequest()) {
                String kid = AuthMiddleware.requestWebKopplungsId();
                if (kid == null) {
                    HttpResponse.sendJson(out, 403, "{\"success\":false,\"error\":\"nur_im_auto\"}");
                    return true;
                }
                HandyApiHandler.protokoll(path, kid, out);
                return true;
            }
            int max = 500;
            int q = path.indexOf("max=");
            if (q > 0) {
                try {
                    max = Math.max(1, Math.min(5000, Integer.parseInt(path.substring(q + 4).replaceAll("[^0-9].*$", ""))));
                } catch (NumberFormatException ignored) {
                }
            }
            HttpResponse.sendJson(out, BefehlsLog.alsJson(max, System.currentTimeMillis()).toString());
            return true;
        }
        if (path.equals("/api/system/status") && method.equals("GET")) {
            sendStatus(out);
            return true;
        }
        if (path.equals("/api/system/daemon") && method.equals("POST")) {
            setDaemon(body, out);
            return true;
        }
        if (path.equals("/api/system/tailscale") && method.equals("GET")) {
            HttpResponse.sendJson(out, tailscaleStatus().toString());
            return true;
        }
        if (path.equals("/api/system/tailscale/hostname") && method.equals("POST")) {
            setHostname(body, out);
            return true;
        }
        if (path.equals("/api/system/capabilities") && method.equals("GET")) {
            HttpResponse.sendJson(out, capabilities().toString());
            return true;
        }
        if (path.equals("/api/system/profile") && method.equals("GET")) {
            HttpResponse.sendJson(out, profile().toString());
            return true;
        }
        // 0.1.43.7 (Paket E): ausgelieferte ?v=-Zähler; die Seite lädt einmal neu, wenn ihre eigenen veraltet sind
        if (path.equals("/api/system/webstand") && method.equals("GET")) {
            try {
                HttpResponse.sendJson(out, WebStand.json().toString());
            } catch (Exception e) {
                HttpResponse.sendJson(out, "{\"kennung\":\"\",\"zaehler\":{}}");
            }
            return true;
        }
        if (path.equals("/api/system/profile") && method.equals("POST")) {
            setProfile(body, out);
            return true;
        }
        if (path.equals("/api/system/manual-vehicle") && method.equals("GET")) {
            HttpResponse.sendJson(out, manualVehicle().toString());
            return true;
        }
        if (path.equals("/api/system/manual-vehicle") && method.equals("POST")) {
            setManualVehicle(body, out);
            return true;
        }
        return false;
    }

    // ---------------------------------------------------------------- status

    private static void sendStatus(OutputStream out) throws Exception {
        Set<String> running = runningProcessNames();
        JSONObject desired = UnifiedConfigManager.forceReload().optJSONObject(DAEMONS_SECTION);

        JSONArray list = new JSONArray();
        for (DaemonType t : SWITCHABLE) list.put(describe(t, running, desired, true));
        for (DaemonType t : CORE) list.put(describe(t, running, desired, false));

        JSONObject res = new JSONObject();
        res.put("success", true);
        res.put("daemons", list);
        HttpResponse.sendJson(out, res.toString());
    }

    private static JSONObject describe(DaemonType t, Set<String> running, JSONObject desired,
                                       boolean switchable) throws Exception {
        JSONObject o = new JSONObject();
        o.put("type", t.name());
        o.put("name", t.getDisplayName());
        o.put("process", t.getProcessName());
        o.put("switchable", switchable);
        o.put("running", running.contains(t.getProcessName()));
        o.put("stopped", new File(t.getSentinelPath()).exists());
        if (switchable) {
            boolean enabled = desired != null && desired.has(t.name())
                    ? desired.optBoolean(t.name(), false)
                    : DEFAULT_ON.contains(t);
            o.put("enabled", enabled);
        }
        return o;
    }

    // ---------------------------------------------------------------- switch

    private static void setDaemon(String body, OutputStream out) throws Exception {
        JSONObject req = new JSONObject(body == null || body.isEmpty() ? "{}" : body);
        DaemonType type = switchable(req.optString("type", ""));
        if (type == null) {
            HttpResponse.sendJson(out, 400, error("unknown or non-switchable daemon").toString());
            return;
        }
        if (!req.has("enabled")) {
            HttpResponse.sendJson(out, 400, error("missing 'enabled'").toString());
            return;
        }
        boolean enabled = req.optBoolean("enabled");

        // Turning Tailscale off from a page that is most likely reached over Tailscale
        // cuts the owner off the car. Require an explicit second confirmation.
        if (!enabled && type == DaemonType.TAILSCALE_TUNNEL && !req.optBoolean("confirm", false)) {
            JSONObject res = error("confirm required");
            res.put("needsConfirm", true);
            HttpResponse.sendJson(out, 409, res.toString());
            return;
        }

        boolean saved = UnifiedConfigManager.updateSection(DAEMONS_SECTION,
                new JSONObject().put(type.name(), enabled));
        File sentinel = new File(type.getSentinelPath());
        if (enabled) {
            // Lift a previous stop; the app's health check starts it within ~30 s.
            if (sentinel.exists() && !sentinel.delete()) {
                run("rm -f '" + type.getSentinelPath() + "'", 5);
            }
        } else {
            try (FileWriter w = new FileWriter(sentinel)) {
                w.write("user stop via web\n");
            }
            sentinel.setReadable(true, false);
            sentinel.setWritable(true, false);
            run(at.greenchili.surfmate.launcher.EigeneProzesse.beenden(type.getProcessName()), 5);
        }
        logger.info(TAG + ": " + type.name() + " -> " + (enabled ? "on" : "off") + " (saved=" + saved + ")");

        JSONObject res = new JSONObject();
        res.put("success", saved);
        res.put("type", type.name());
        res.put("enabled", enabled);
        res.put("note", enabled ? "starts within about 30 seconds" : "stopped");
        HttpResponse.sendJson(out, res.toString());
    }

    /**
     * 0.1.38.8 Besitzer-Handy (Telegram-Gleichstand {@code /dienst camera|acc|sentry start}): Stopp-Sperre eines
     * Kerndienstes aufheben, die Gesundheitsprüfung startet ihn binnen ~30 s. Nur START, nur diese drei; Tunnel
     * (Tailscale, WireGuard) und Stoppen bleiben Display/Telegram.
     */
    static DaemonType kernDienst(String name) {
        if ("camera".equals(name)) return DaemonType.CAMERA_DAEMON;
        if ("sentry".equals(name)) return DaemonType.SENTRY_DAEMON;
        if ("acc".equals(name)) return DaemonType.ACC_SENTRY_DAEMON;
        return null;
    }

    static boolean kernDienstFreigeben(String name) {
        DaemonType t = kernDienst(name);
        if (t == null) return false;
        try {
            UnifiedConfigManager.updateSection(DAEMONS_SECTION, new JSONObject().put(t.name(), true));
        } catch (Exception ignored) {
        }
        File sentinel = new File(t.getSentinelPath());
        if (sentinel.exists() && !sentinel.delete()) run("rm -f '" + t.getSentinelPath() + "'", 5);
        logger.info(TAG + ": " + t.name() + " -> freigegeben (Besitzer-Handy)");
        return !sentinel.exists();
    }

    private static DaemonType switchable(String name) {
        for (DaemonType t : SWITCHABLE) if (t.name().equals(name)) return t;
        return null;
    }

    // ------------------------------------------------------------- tailscale

    private static JSONObject tailscaleStatus() {
        JSONObject res = new JSONObject();
        try {
            String raw = run("'" + TAILSCALE_CLI + "' --socket " + TAILSCALE_SOCKET + " status --json", 10);
            int start = raw.indexOf('{');
            if (start < 0) {
                res.put("success", false);
                res.put("error", raw.trim().isEmpty() ? "tailscaled not running" : raw.trim());
                return res;
            }
            JSONObject st = new JSONObject(raw.substring(start));
            JSONObject self = st.optJSONObject("Self");
            res.put("success", true);
            res.put("backendState", st.optString("BackendState", "unknown"));
            res.put("authUrl", st.optString("AuthURL", ""));
            if (self != null) {
                res.put("hostName", self.optString("HostName", ""));
                res.put("dnsName", self.optString("DNSName", "").replaceAll("\\.$", ""));
                res.put("online", self.optBoolean("Online", false));
                res.put("ips", self.optJSONArray("TailscaleIPs") != null
                        ? self.optJSONArray("TailscaleIPs") : new JSONArray());
            }
            JSONObject peers = st.optJSONObject("Peer");
            res.put("peers", peers != null ? peers.length() : 0);
        } catch (Exception e) {
            try {
                res.put("success", false);
                res.put("error", e.getMessage());
            } catch (Exception ignored) { }
        }
        return res;
    }

    private static void setHostname(String body, OutputStream out) throws Exception {
        JSONObject req = new JSONObject(body == null || body.isEmpty() ? "{}" : body);
        String name = req.optString("hostname", "").trim().toLowerCase(java.util.Locale.ROOT);
        if (!HOSTNAME.matcher(name).matches()) {
            HttpResponse.sendJson(out, 400, error("hostname: a-z, 0-9 and '-', max 63").toString());
            return;
        }
        String result = run("'" + TAILSCALE_CLI + "' --socket " + TAILSCALE_SOCKET
                + " set --hostname " + name + " 2>&1; echo EXIT=$?", 15);
        boolean ok = result.contains("EXIT=0");
        logger.info(TAG + ": tailscale hostname -> " + name + " ok=" + ok);
        JSONObject res = new JSONObject();
        res.put("success", ok);
        res.put("hostname", name);
        if (!ok) res.put("error", result.replace("EXIT=", "exit ").trim());
        HttpResponse.sendJson(out, res.toString());
    }

    // --------------------------------------------------------------- helpers

    private static Set<String> runningProcessNames() {
        Set<String> names = new HashSet<>();
        for (String line : run("ps -A -o NAME", 8).split("\n")) {
            String n = line.trim();
            if (!n.isEmpty()) names.add(n);
        }
        return names;
    }

    private static String run(String cmd, int timeoutSec) {
        Process p = null;
        try {
            p = new ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).start();
            StringBuilder sb = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = r.readLine()) != null) sb.append(line).append('\n');
            }
            p.waitFor(timeoutSec, TimeUnit.SECONDS);
            return sb.toString();
        } catch (Exception e) {
            logger.warn(TAG + ": command failed: " + e.getMessage());
            return "";
        } finally {
            if (p != null) p.destroy();
        }
    }

    // ---------------------------------------------------------------- capabilities

    // Eine Stelle für „kann dieses Auto das?“ – Logik in VehicleCapabilities, damit der
    // Regel-Katalog dieselbe Antwort nutzt. Die Oberfläche blendet Tacho/HUD nur bei true ein.
    private static JSONObject capabilities() {
        JSONObject c = VehicleCapabilities.get();
        // 0.1.25 Brücke: Handy schickt v2/LIVE nur, wenn das Auto es kann (BRUECKE_MEDIEN §2)
        try {
            c = new JSONObject(c.toString());
            c.put("bruecke", new JSONObject().put("innen", 2).put("live", true).put("medienKanal", true));
            // 0.1.43.30 Handy-App komplett: LIVE mit Kamerawahl (0–4) und Innenraum-Ton (BrueckeTon)
            c.getJSONObject("bruecke").put("kamera", 1).put("ton", 1);
            // 0.1.26 Klima-Sollwert als Stufe 1–17: Cockpit/Handy senden „stufe“ nur, wenn sie das hier sehen.
            // anzeige: „stufe“ nur bei belegten Modellen (Dolphin Surf), sonst „grad“ wie bisher
            c.put("klima", new JSONObject().put("stufe", 1)
                    .put("anzeige", at.greenchili.surfmate.byd.KlimaStufe.stufenModell() ? "stufe" : "grad")
                    // 0.1.28 (P2): Cloud-Skala gemessen? Bis dahin zeigt der Cloud-Weg nur „Heizen“/„Kühlen“
                    .put("cloudSkala", at.greenchili.surfmate.byd.KlimaStufe.cloudSkalaBelegt() ? "gemessen" : "annahme"));
            // 0.1.26.1 Update von außen (HANDY_API_VERTRAG §8): GET /api/handy/v1/update + Aktion update_starten
            c.put("update", new JSONObject().put("fern", 1));
            // 0.1.33 Web-Aufsperren: Passkey, Prüfung im Auto
            c.put("aufsperren", new JSONObject().put("webauthn", 1)
                    .put("rpId", at.greenchili.surfmate.handy.WebAuthn.RP_ID));
        } catch (Exception ignored) { }
        // 0.1.43.28 (03.12.): neue Handy-Aktionen – die Apps zeigen die Knöpfe nur, wenn sie hier stehen.
        // Ob das Handy sie nutzen darf, entscheidet weiter das Recht der Kopplung (Auto prüft jede Anfrage).
        try {
            c.put("handyAktionen", new JSONObject().put("komfort", 1).put("fenster", 1).put("kofferraum", 1)
                    .put("ladegrenze", 1).put("statistik", 1)
                    .put("fensterAlle", 1));   // 0.1.43.30: fenster:"alle" mit auf/zu/spalt
            int[] b = HandyApiHandler.umgebungLadegrenze();
            Boolean geht = null;
            try {
                geht = at.greenchili.surfmate.byd.BydDataCollector.getInstance().isChargeCapSupported();
            } catch (Throwable ignored) { }
            c.put("ladegrenze", new JSONObject().put("min", b[0]).put("max", b[1])
                    .put("unterstuetzt", geht == null ? JSONObject.NULL : (Object) geht));
        } catch (Exception ignored) { }
        // 06.12.2026 Vertrag agent/1: Apps zeigen den Assistenten nur, wenn hier agent >= 1 steht.
        try {
            c.put("agent", 1);
            c.put("agentMax", 2);   // 26.12.2026 agent/2: KI-Vorschläge für Haupt-Handy und Browser mit Vollzugriff
        } catch (Exception ignored) { }
        // 06.12.2026 Vertrag p3/1: Handy liest GET /api/handy/v1/p3 nur, wenn hier p3 >= 1 steht.
        try {
            c.put("p3", 1);
        } catch (Exception ignored) { }
        // Fern-Vollzugriff (VERTRAG_FERNVOLL): Handy zeigt „Vollzugriff im Browser“ nur, wenn hier fernvoll.v >= 1 steht.
        // schalter = „Fernvollzugriff erlauben“ (nur am Auto einschaltbar); aus → Knopf mit Hinweis statt Anfrage.
        try {
            c.put("fernvoll", new JSONObject().put("v", 1)
                    .put("schalter", at.greenchili.surfmate.auth.FernVollzugriff.get().schalter()));
        } catch (Throwable ignored) { }
        // P4 Wächter (VERTRAG_P4 §1): eigener Block, damit das Zusammenführen mit anderen Paketen leicht bleibt.
        try {
            JSONObject ha = c.optJSONObject("handyAktionen");
            if (ha == null) {
                ha = new JSONObject();
                c.put("handyAktionen", ha);
            }
            ha.put("momentMarkieren", 1).put("waechterWarnung", 1);
            c.put("waechterRadar", 1);
        } catch (Exception ignored) { }
        // 0.1.26.1 (HANDY_API_VERTRAG §4): öffentlicher VAPID-Schlüssel für UnifiedPush mit FCM-Verteiler.
        // Eigener Block, damit ein Fehler oben das Feld nicht verschluckt. Nie der private Teil.
        try {
            String vapid = NotificationApiHandler.vapidOeffentlich();
            // 0.1.32: apple = Web-Push am iPhone möglich (VapidSigner schickt den Kontakt, den Apple verlangt)
            if (vapid != null) c.put("push", new JSONObject().put("vapid", vapid).put("apple", 1));
        } catch (Exception ignored) { }
        return c;
    }

    // guardStop: Einstellungen nur noch über /api/einstellungen (Schema); /api/system/guardstop
    // entfernt, nachdem 0.1.5 am Auto bestätigt war (Koordination 21.10.2026).

    // ---------------------------------------------------------------- profile

    private static final String PROFILE_SECTION = "profile";
    private static final int PROFILE_MAX = 40;

    /** Anrede und Fahrzeugname sind Einstellungen der Nutzerin/des Nutzers, nie fest im Code. */
    private static JSONObject profile() {
        JSONObject res = new JSONObject();
        try {
            JSONObject cfg = UnifiedConfigManager.loadConfig();
            JSONObject p = cfg.optJSONObject(PROFILE_SECTION);
            JSONObject v = cfg.optJSONObject("vehicle");
            res.put("success", true);
            res.put("displayName", p != null ? p.optString("displayName", "") : "");
            res.put("vehicleName", p != null ? p.optString("vehicleName", "") : "");
            // 0.1.21: nur ein wirklich gewähltes Modell, sonst "" + modellGewaehlt=false (kein geratenes „seal“)
            String gewaehlt = at.greenchili.surfmate.config.VehicleModelSelection.gewaehlt(v);
            res.put("modelId", gewaehlt != null ? gewaehlt : "");
            res.put("modellGewaehlt", gewaehlt != null);
            res.put("color", v != null ? v.optString("color", "") : "");
            // E4 (0.1.44): Modus „Einfach / Alle Funktionen“ für die Leiste (app-shell); ohne Wert „alle“.
            // Fixrunde E2E 0.1.43.2 (M1): frische Neuinstallation ohne Wert → der Kern schreibt „einfach“ selbst fest
            // (die App kam beim ersten Start zu früh). Ein vorhandener Wert und ein Bestand bleiben unberührt.
            if (Erststart.umfangFestschreiben(cfg)) {
                try {
                    UnifiedConfigManager.updateSection("anzeige", new JSONObject()
                            .put("umfang", at.greenchili.surfmate.einstellungen.Katalog.UMFANG_EINFACH));
                } catch (Throwable ignored) { }
            }
            res.put("umfang", Erststart.umfang(cfg));
            // 0.1.43.6: Aussehen der Weboberfläche (panoptes | launcher) für jede Seite; ohne Wert „panoptes“
            res.put("stil", at.greenchili.surfmate.einstellungen.Katalog.stil(cfg));
            // 0.1.43.7 (Paket E): Kennung der ausgelieferten Web-Dateien (Seite vergleicht beim Start)
            try { res.put("webStand", WebStand.kennung()); } catch (Throwable ignored) { }
            if (v != null && v.has("nominalKwh") && !v.isNull("nominalKwh")) {
                res.put("batteryKwh", v.optDouble("nominalKwh", 0));
            }
        } catch (Exception e) {
            return error("profile unavailable");
        }
        return res;
    }

    private static void setProfile(String body, OutputStream out) throws Exception {
        JSONObject req = new JSONObject(body == null || body.isEmpty() ? "{}" : body);
        JSONObject current = UnifiedConfigManager.loadConfig().optJSONObject(PROFILE_SECTION);
        JSONObject next = current != null ? new JSONObject(current.toString()) : new JSONObject();
        String[] keys = {"displayName", "vehicleName"};
        for (String k : keys) {
            if (!req.has(k)) continue;
            String val = req.optString(k, "").replaceAll("[\\p{Cntrl}<>]", "").trim();
            if (val.length() > PROFILE_MAX) val = val.substring(0, PROFILE_MAX);
            next.put(k, val);
        }
        if (!UnifiedConfigManager.updateSection(PROFILE_SECTION, next)) {
            HttpResponse.sendJson(out, 500, error("could not save").toString());
            return;
        }
        HttpResponse.sendJson(out, profile().toString());
    }

    /**
     * Profil für Fahrzeuge, die noch nicht im Modellkatalog stehen. Der manuelle SoC ist
     * ausdrücklich nur ein Ersatzwert: echte Fahrzeugtelemetrie hat immer Vorrang.
     */
    private static JSONObject manualVehicle() {
        JSONObject res = new JSONObject();
        try {
            JSONObject cfg = UnifiedConfigManager.loadConfig();
            JSONObject p = cfg.optJSONObject(PROFILE_SECTION);
            JSONObject v = cfg.optJSONObject("vehicle");
            res.put("success", true);
            res.put("name", p != null ? p.optString("vehicleName", "") : "");
            res.put("batteryKwh", v != null ? v.optDouble("nominalKwh", 0) : 0);
            res.put("manualSoc", v != null && v.has("manualSoc")
                    ? v.optDouble("manualSoc", Double.NaN) : JSONObject.NULL);
            res.put("manualSocUpdatedAt", v != null ? v.optLong("manualSocUpdatedAt", 0) : 0);
            at.greenchili.surfmate.monitor.BatterySocData live =
                    at.greenchili.surfmate.monitor.VehicleDataMonitor.getInstance().getBatterySoc();
            res.put("liveSoc", live != null ? live.socPercent : JSONObject.NULL);
            res.put("socSource", live != null ? "vehicle" :
                    (manualSocFallback() != null ? "manual" : "none"));
        } catch (Exception e) {
            return error("manual vehicle unavailable");
        }
        return res;
    }

    private static void setManualVehicle(String body, OutputStream out) throws Exception {
        JSONObject req;
        try {
            req = new JSONObject(body == null || body.isEmpty() ? "{}" : body);
        } catch (Exception e) {
            HttpResponse.sendJson(out, 400, error("invalid json").toString());
            return;
        }
        String name = req.optString("name", "").replaceAll("[\\p{Cntrl}<>]", " ")
                .replaceAll("\\s+", " ").trim();
        if (name.isEmpty() || name.length() > PROFILE_MAX) {
            HttpResponse.sendJson(out, 400, error("name must contain 1 to 40 characters").toString());
            return;
        }
        double kwh;
        double soc;
        try {
            kwh = req.getDouble("batteryKwh");
            soc = req.getDouble("soc");
        } catch (Exception e) {
            HttpResponse.sendJson(out, 400, error("batteryKwh and soc must be numbers").toString());
            return;
        }
        if (!Double.isFinite(kwh) || kwh < 5 || kwh > at.greenchili.surfmate.abrp.SohEstimator.MAX_PLAUSIBLE_KWH) {
            HttpResponse.sendJson(out, 400, error("batteryKwh must be between 5 and 150").toString());
            return;
        }
        if (!Double.isFinite(soc) || soc < 0 || soc > 100) {
            HttpResponse.sendJson(out, 400, error("soc must be between 0 and 100").toString());
            return;
        }

        JSONObject cfg = UnifiedConfigManager.loadConfig();
        JSONObject profile = cfg.optJSONObject(PROFILE_SECTION);
        profile = profile != null ? new JSONObject(profile.toString()) : new JSONObject();
        profile.put("vehicleName", name);
        JSONObject vehicle = cfg.optJSONObject("vehicle");
        vehicle = vehicle != null ? new JSONObject(vehicle.toString()) : new JSONObject();
        vehicle.put("nominalKwh", Math.round(kwh * 10.0) / 10.0);
        vehicle.put("manualSoc", Math.round(soc * 10.0) / 10.0);
        vehicle.put("manualSocUpdatedAt", System.currentTimeMillis());
        vehicle.put("manualProfile", true);

        if (!UnifiedConfigManager.updateSection(PROFILE_SECTION, profile)
                || !UnifiedConfigManager.setVehicle(vehicle)) {
            HttpResponse.sendJson(out, 500, error("could not save").toString());
            return;
        }
        HttpResponse.sendJson(out, manualVehicle().toString());
    }

    /** Manual SoC while no real vehicle value exists. Null means no usable manual value. */
    static Double manualSocFallback() {
        try {
            JSONObject v = UnifiedConfigManager.loadConfig().optJSONObject("vehicle");
            if (v == null || !v.optBoolean("manualProfile", false) || !v.has("manualSoc")) return null;
            double soc = v.optDouble("manualSoc", Double.NaN);
            return Double.isFinite(soc) && soc >= 0 && soc <= 100 ? soc : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static JSONObject error(String msg) {
        JSONObject o = new JSONObject();
        try {
            o.put("success", false);
            o.put("error", msg);
        } catch (Exception ignored) { }
        return o;
    }
}
