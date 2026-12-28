package at.greenchili.surfmate.server;

import at.greenchili.surfmate.logging.DaemonLogger;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.File;
import java.io.FileInputStream;
import java.io.OutputStream;

/**
 * Launcher aggregation API — the stable, public {@code /api/launcher/v1/*} face
 * over SurfMate core's internal handlers.
 *
 * <p>This is Work-Package A of the SurfMate Launcher (see
 * {@code docs/LAUNCHER_SPEC.md} §2). The launcher is a SEPARATE thin APK that
 * reads data over localhost; it must never re-derive vehicle state. These
 * endpoints DO NOT expose internal handlers directly — internal shapes change,
 * whereas the v1 shapes here are frozen. Everything is a thin, defensive
 * aggregation over existing core getters; nothing here collects new data.
 *
 * <p><b>Design invariants (spec §0):</b>
 * <ul>
 *   <li><b>Fail soft.</b> Every sub-aggregation is wrapped so one failing
 *       subsystem yields {@code null} for that sub-object, never a 500. The
 *       whole {@link #handle} is wrapped so nothing throws to the caller
 *       (spec §2.8 error contract).</li>
 *   <li><b>Never fake.</b> A value that isn't readily available from an
 *       existing core method is returned as {@code null} (JSON null), never
 *       omitted and never invented.</li>
 *   <li><b>Core is the source of truth.</b> Vehicle model/colour/driveSide,
 *       trips, charging, range, roadsense, locale, theme all come FROM core.</li>
 * </ul>
 *
 * <p>Endpoints:
 * <ul>
 *   <li>{@code GET  /api/launcher/v1/summary}     — first-paint aggregate (§2.1)</li>
 *   <li>{@code GET  /api/launcher/v1/traffic}     — live actors for drive view (§2.2)</li>
 *   <li>{@code GET  /api/launcher/v1/apps}        — proxy of {@link AppsApiHandler} list (§2.3)</li>
 *   <li>{@code POST /api/launcher/v1/apps/launch} — proxy of app launch (§2.3)</li>
 *   <li>{@code /api/launcher/v1/vehicle/*} — gesperrt, 404 (0.1.37, REGEL A+)</li>
 *   <li>{@code GET  /api/launcher/v1/fahrt?route=<id>} — 0.1.43.52: Position + laufende Route, nur Launcher-APK, nur lesen</li>
 *   <li>{@code POST /api/launcher/v1/klima} — nur Klima, nur Launcher-APK ({@link LauncherKlimaBefehl})</li>
 *   <li>{@code POST /api/launcher/v1/auto} — 0.1.43.63: nur Zusperren und Akku heizen bei ausgeschaltetem Auto, nur Launcher-APK ({@link LauncherAutoBefehl})</li>
 *   <li>{@code POST /api/launcher/v1/fenster} — 0.1.44: nur Fenster auf/zu im Stand, nur Launcher-APK ({@link LauncherFensterBefehl})</li>
 *   <li>{@code GET  /api/launcher/v1/update}, {@code POST …/update/installieren} — Update-Karte (Stufe 4)</li>
 *   <li>{@code GET  /api/launcher/v1/appearance}  — theme + locale + material + launcherMode (§2.5)</li>
 *   <li>{@code GET|PUT /api/launcher/v1/layout}, {@code POST …/layout/standard}, {@code GET …/layout/apps} —
 *       Launcher-Layout im Kern (0.1.38, {@link LauncherLayoutSpeicher})</li>
 * </ul>
 *
 * <p>The WebSocket push channel (spec §2.7) is intentionally NOT implemented in
 * this wave — {@code summary} (~5s) + {@code traffic} (~1s) polling is enough
 * for v1 wave-1. See the report / follow-up note.
 *
 * <p><b>Auth:</b> none required. Core's {@link AuthMiddleware} already trusts a
 * loopback request from {@code 127.0.0.1} with no proxy headers (Tier-2). The
 * launcher runs on the head unit and hits localhost, so it is trusted without a
 * token — exactly like the in-app WebView. No new auth surface is added here.
 */
public final class LauncherApiHandler {

    private static final DaemonLogger logger = DaemonLogger.getInstance("LauncherApi");

    /** Manifest locations, mirroring {@link ModelsApiHandler} (whose readers are
     *  private). Bundled ships in the APK; the remote cache is written by the
     *  updater. Higher {@code version} wins — same precedence as core. */
    private static final String MANIFEST_BUNDLED_PATH = at.greenchili.surfmate.util.DaemonStorage.rebase("/data/user_de/0/com.android.shell/surfmate/web/shared/models/manifest.json");
    private static final String MANIFEST_REMOTE_CACHE = at.greenchili.surfmate.util.DaemonStorage.rebase("/data/user_de/0/com.android.shell/surfmate/surfmate/models/manifest.json");

    private LauncherApiHandler() {}

    // ==================== DISPATCH ====================

    /**
     * Route a {@code /api/launcher/v1/*} request. Always returns {@code true}
     * for any {@code /api/launcher/} path (so it never falls through to the
     * static-file 404 path). Never throws — on any failure it emits the §2.8
     * error envelope ({@code {ok:false,error}}).
     */
    public static boolean handle(String method, String path, String body, OutputStream out) throws Exception {
        return handle(method, path, body, null, out);
    }

    /** Wie {@link #handle(String, String, String, OutputStream)}, mit Range-Kopf für das Hintergrund-Video. */
    public static boolean handle(String method, String path, String body, String rangeHeader, OutputStream out) throws Exception {
        String cleanPath = path.contains("?") ? path.substring(0, path.indexOf("?")) : path;
        try {
            if (cleanPath.equals("/api/launcher/v1/summary") && "GET".equals(method)) {
                // 0.1.44 (P1): ?steigung=1 = eine Steigungs-Anzeige ist sichtbar, Sensor kurz live lesen
                if (path.contains("steigung=1")) at.greenchili.surfmate.byd.SteigungLive.anfordern(System.currentTimeMillis());
                sendSummary(out);
                return true;
            }
            if (cleanPath.equals("/api/launcher/v1/traffic") && "GET".equals(method)) {
                sendTraffic(out);
                return true;
            }
            // Apps list — thin proxy of AppsApiHandler (/api/apps/list).
            if (cleanPath.equals("/api/launcher/v1/apps") && "GET".equals(method)) {
                return AppsApiHandler.handle("GET", "/api/apps/list", body, out);
            }
            // Apps launch — proxy with {package, mode:full|split|pip} → {package, split}.
            // 0.1.38.5: welche Apps können neben dem Launcher laufen? (nur lesen, höchstens 64 Pakete)
            if (cleanPath.equals("/api/launcher/v1/apps/teilbar") && "GET".equals(method)) {
                JSONObject r = new JSONObject();
                String q = path.contains("pakete=") ? path.substring(path.indexOf("pakete=") + 7) : "";
                if (q.contains("&")) q = q.substring(0, q.indexOf('&'));
                int n = 0;
                for (String p : java.net.URLDecoder.decode(q, "UTF-8").split(",")) {
                    if (p.isEmpty() || n++ >= 64) continue;
                    r.put(p, at.greenchili.surfmate.launcher.SplitFaehigkeit.fuer(p));
                }
                HttpResponse.sendJson(out, new JSONObject().put("pakete", r)
                        .put("erzwungen", at.greenchili.surfmate.launcher.SplitFaehigkeit.erzwungen()).toString());
                return true;
            }
            if (cleanPath.equals("/api/launcher/v1/apps/launch") && "POST".equals(method)) {
                sendAppLaunch(out, body);
                return true;
            }
            // 0.1.37 Stufe 4: einziger Fahrzeugweg, nur Klima (an/aus, Sollwert ±1 Stufe, Gebläse ±1), nur von der
            // Launcher-APK mit Panoptes-Signatur (LauncherAufrufer), über die Router-Klimabefehle mit allen Sperren.
            // 0.1.43.3 (Rang 7): Katalog der Sprachbefehle für den Launcher. Nur lesen, kein Mikrofon, kein Netz.
            if (cleanPath.equals(SPRACHE_PFAD) && "GET".equals(method)) {
                if (!launcherDarf(out)) return true;
                HttpResponse.sendJson(out, spracheKatalog().toString());
                return true;
            }
            if (cleanPath.equals(KLIMA_PFAD) && "POST".equals(method)) {
                if (!launcherDarf(out)) return true;
                Object[] r = LauncherKlimaBefehl.ausfuehren(body, System.currentTimeMillis());
                JSONObject o = (JSONObject) r[1];
                if ((int) r[0] == 200) o.put("klima", buildKlima());
                HttpResponse.sendJson(out, (int) r[0], o.toString());
                return true;
            }
            if (cleanPath.equals(AUTO_PFAD) && "POST".equals(method)) {
                if (!launcherDarf(out)) return true;
                Object[] r = LauncherAutoBefehl.ausfuehren(body, System.currentTimeMillis());
                HttpResponse.sendJson(out, (int) r[0], r[1].toString());
                return true;
            }
            // 0.1.44 (D1): Fenster-Schnellknöpfe der Fahrzeug-Startseite – nur vl/vr/hl/hr/dach auf/zu, nur im Stand,
            // nur von der Launcher-APK mit Panoptes-Signatur (LauncherAufrufer), über den Router-Fensterbefehl.
            // 0.1.44 (L1): Live-Umgebung. GET = Kachel sichtbar + letztes Ergebnis (Skizze, keine Bilder);
            // POST {an} = Schalter (ab Werk aus), nur von der Launcher-APK.
            // 0.1.44 (P1): „Wohin?“ – Zuhause/Arbeit aus den Orten, nur für die Launcher-APK am Auto (Koordinaten)
            if (cleanPath.equals(ZIELE_PFAD) && "GET".equals(method)) {
                if (!launcherDarf(out)) return true;
                HttpResponse.sendJson(out, LauncherZiele.aus(at.greenchili.surfmate.orte.OrteDaemon.listeOhneAbgleich()).toString());
                return true;
            }
            if (cleanPath.equals(UMGEBUNG_PFAD)) {
                if ("GET".equals(method)) {
                    // Nur die Launcher-APK haelt die Erkennung wach (jede Abfrage = „Kachel sichtbar“).
                    if (!launcherDarf(out)) return true;
                    HttpResponse.sendJson(out, at.greenchili.surfmate.surveillance.LiveUmgebung.abfrage().toString());
                    return true;
                }
                if ("POST".equals(method)) {
                    if (!launcherDarf(out)) return true;
                    boolean an = new JSONObject(body == null || body.isEmpty() ? "{}" : body).optBoolean("an", false);
                    boolean ok = at.greenchili.surfmate.surveillance.LiveUmgebung.schalten(an);
                    HttpResponse.sendJson(out, ok ? 200 : 500, new JSONObject().put("ok", ok).put("an", an).toString());
                    return true;
                }
            }
            if (cleanPath.equals(FENSTER_PFAD) && "POST".equals(method)) {
                if (!launcherDarf(out)) return true;
                Object[] r = LauncherFensterBefehl.ausfuehren(body, System.currentTimeMillis());
                JSONObject o = (JSONObject) r[1];
                if ((int) r[0] == 200) o.put("koerper", buildKoerper());
                HttpResponse.sendJson(out, (int) r[0], o.toString());
                return true;
            }
            // 0.1.44 (P4): Haus-Kachel (Home Assistant, NUR LESEN) und gespeicherte Sitzposition für Fahrerprofile (NUR LESEN).
            // Beide nur GET und nur von der Launcher-APK mit Panoptes-Signatur (private Namen, Fahrzeugwert).
            // M1 (13.11.): Titel/Interpret der laufenden Musik aus dumpsys media_session (LauncherMusik), NUR LESEN,
            // nur GET und nur von der Launcher-APK – der Launcher braucht so keinen Benachrichtigungszugriff.
            if (cleanPath.equals(LauncherMusik.PFAD)) {
                if (!launcherDarf(out)) return true;
                if (!"GET".equals(method)) {
                    HttpResponse.sendJson(out, 405, "{\"ok\":false,\"grund\":\"nur_lesen\"}");
                    return true;
                }
                String fokus = null;
                if (path.contains("fokus=")) {
                    String q = path.substring(path.indexOf("fokus=") + 6);
                    if (q.contains("&")) q = q.substring(0, q.indexOf('&'));
                    fokus = java.net.URLDecoder.decode(q, "UTF-8");
                    if (fokus.length() > 200) fokus = null;
                }
                HttpResponse.sendJson(out, LauncherMusik.lesen(System.currentTimeMillis(), fokus).toString());
                return true;
            }
            // 0.1.43.52 Vorlage „Fahrt 3D“: Position, Kartenquelle und laufende Panoptes-Route (FahrtRoute). NUR LESEN, nur GET, nur
            // Launcher-APK (genaue Position). Die Führung rechnet nur bei dieser Abfrage weiter, kein eigener Takt.
            // 0.1.43.64 Navigieren im Launcher: Suche, Vorschau, Führung starten/beenden (LauncherNavi); nur Launcher-APK, nur POST
            if (cleanPath.startsWith(LauncherNavi.PFAD)) {
                if (!launcherDarf(out)) return true;
                if (!"POST".equals(method)) {
                    HttpResponse.sendJson(out, 405, "{\"ok\":false,\"grund\":\"nur_post\"}");
                    return true;
                }
                Object[] r = LauncherNavi.ausfuehren(cleanPath.substring(LauncherNavi.PFAD.length()), body, System.currentTimeMillis());
                HttpResponse.sendJson(out, (int) r[0], r[1].toString());
                return true;
            }
            if (cleanPath.equals(FAHRT_PFAD)) {
                if (!launcherDarf(out)) return true;
                if (!"GET".equals(method)) {
                    HttpResponse.sendJson(out, 405, "{\"ok\":false,\"grund\":\"nur_lesen\"}");
                    return true;
                }
                long bekannt = 0;
                int i = path.indexOf("route=");
                if (i >= 0) {
                    String z = path.substring(i + 6).split("&", 2)[0];
                    if (z.matches("[0-9]{1,18}")) bekannt = Long.parseLong(z);
                }
                HttpResponse.sendJson(out, fahrt(bekannt).toString());
                return true;
            }
            // 0.1.43.4 (Kamera im Launcher): Liste der Aufnahmen, NUR LESEN, nur GET, nur Launcher-APK (Anzeigefelder, keine Pfade).
            if (cleanPath.equals(LauncherAufnahmen.PFAD)) {
                if (!launcherDarf(out)) return true;
                if (!"GET".equals(method)) {
                    HttpResponse.sendJson(out, 405, "{\"ok\":false,\"grund\":\"nur_lesen\"}");
                    return true;
                }
                String zeitQ = null, sortQ = null;
                int qi = path.indexOf('?');
                if (qi >= 0) {
                    for (String kv : path.substring(qi + 1).split("&")) {
                        if (kv.startsWith("zeit=")) zeitQ = kv.substring(5);
                        else if (kv.startsWith("sort=")) sortQ = kv.substring(5);
                    }
                }
                long jetzt = System.currentTimeMillis();
                java.util.Calendar mn = java.util.Calendar.getInstance();
                mn.set(java.util.Calendar.HOUR_OF_DAY, 0); mn.set(java.util.Calendar.MINUTE, 0);
                mn.set(java.util.Calendar.SECOND, 0); mn.set(java.util.Calendar.MILLISECOND, 0);
                HttpResponse.sendJson(out, LauncherAufnahmen.lesen(zeitQ, sortQ, jetzt, mn.getTimeInMillis()).toString());
                return true;
            }
            if (cleanPath.equals(LauncherHaus.PFAD) || cleanPath.equals(LauncherSitz.PFAD)) {
                if (!launcherDarf(out)) return true;
                if (!"GET".equals(method)) {
                    HttpResponse.sendJson(out, 405, "{\"ok\":false,\"grund\":\"nur_lesen\"}");
                    return true;
                }
                if (cleanPath.equals(LauncherSitz.PFAD)) {
                    HttpResponse.sendJson(out, LauncherSitz.lesen(System.currentTimeMillis()).toString());
                    return true;
                }
                java.util.List<String> ids = null;
                if (path.contains("ids=")) {
                    String q = path.substring(path.indexOf("ids=") + 4);
                    if (q.contains("&")) q = q.substring(0, q.indexOf('&'));
                    ids = LauncherHaus.ids(java.net.URLDecoder.decode(q, "UTF-8"));
                }
                HttpResponse.sendJson(out, LauncherHaus.antwort(at.greenchili.surfmate.ha.HaGeraeteSpeicher.get().lies(), ids,
                        System.currentTimeMillis()).toString());
                return true;
            }
            // 0.1.37 „Tacho wieder normal“: stoppt jede Projektion am Fahrerdisplay (nur Richtung sicher), nur von der
            // Launcher-APK mit Panoptes-Signatur, wie Klima und Update.
            if (cleanPath.equals(TACHO_NORMAL_PFAD) && "POST".equals(method)) {
                if (!launcherDarf(out)) return true;
                HttpResponse.sendJson(out, at.greenchili.surfmate.tacho.TachoNaviApp.tachoNormal().toString());
                return true;
            }
            // 0.1.41 (LC) „Navi aufs Kombi“: nur der vorhandene Kern-Weg TachoNaviApp.setze mit allen Sperren
            // (LauncherKombi), nur von der Launcher-APK mit Panoptes-Signatur.
            if (cleanPath.equals(LauncherKombi.PFAD)) {
                if (!launcherDarf(out)) return true;
                if ("GET".equals(method)) {
                    String q = path.contains("paket=") ? path.substring(path.indexOf("paket=") + 6) : "";
                    if (q.contains("&")) q = q.substring(0, q.indexOf('&'));
                    HttpResponse.sendJson(out, LauncherKombi.lesen(java.net.URLDecoder.decode(q, "UTF-8")).toString());
                    return true;
                }
                if ("POST".equals(method)) {
                    JSONObject in = body == null || body.trim().isEmpty() ? new JSONObject() : new JSONObject(body);
                    JSONObject r = LauncherKombi.starten(in.optString("paket", ""));
                    HttpResponse.sendJson(out, r.optBoolean("ok") ? 200 : 409, r.toString());
                    return true;
                }
            }
            // 0.1.41 (LC) „Seitenblick beim Blinken“: nur der Schalter der vorhandenen Kern-Funktion blindspot.enabled
            // (LauncherSeitenblick); den Blinker liest der Kern nur, nie wird er bedient (REGEL A+).
            if (cleanPath.equals(LauncherSeitenblick.PFAD)) {
                if (!launcherDarf(out)) return true;
                if ("GET".equals(method)) {
                    HttpResponse.sendJson(out, LauncherSeitenblick.lesen().toString());
                    return true;
                }
                if ("POST".equals(method)) {
                    JSONObject in = body == null || body.trim().isEmpty() ? new JSONObject() : new JSONObject(body);
                    if (!in.has("an")) {
                        HttpResponse.sendJson(out, 400, "{\"ok\":false,\"grund\":\"an_fehlt\"}");
                        return true;
                    }
                    JSONObject r = LauncherSeitenblick.schalten(in.optBoolean("an", false));
                    HttpResponse.sendJson(out, r.optBoolean("ok") ? 200 : 409, r.toString());
                    return true;
                }
            }
            // 0.1.38 Launcher-Layout im Kern (LAUNCHER_LAYOUT_API.md): eine Quelle für Launcher, Web, Handy, Cockpit.
            // Kopplungen nur mit Recht „launcher“ (ExternGuard/WebHandyGuard), Automationen und damit KI nie.
            if (cleanPath.startsWith(LAYOUT_PFAD)) {
                if (HttpServer.isAutomationRequest()) {
                    BefehlsLog.grund("automation");
                    HttpResponse.sendJson(out, 403, "{\"ok\":false,\"grund\":\"automation\"}");
                    return true;
                }
                if (cleanPath.equals(LAYOUT_PFAD) && "GET".equals(method)) {
                    HttpResponse.sendJson(out, LauncherLayoutSpeicher.lesen(layoutDatei(), startAnsicht()).toString());
                    return true;
                }
                if (cleanPath.equals(LAYOUT_PFAD + "/apps") && "GET".equals(method)) {
                    HttpResponse.sendJson(out, new JSONObject().put("ok", true).put("apps", layoutApps()).toString());
                    return true;
                }
                if (cleanPath.equals(LAYOUT_PFAD) && "PUT".equals(method)) {
                    String q = layoutQuelle();
                    LauncherLayoutSpeicher.Antwort a = LauncherLayoutSpeicher.schreiben(layoutDatei(), body,
                            installiertePakete(), q, System.currentTimeMillis());
                    layoutLog(q, a.status == 200 ? "gespeichert" : a.status == 409 ? "veraltet" : "abgelehnt");
                    if (a.status != 200) BefehlsLog.grund(a.koerper.optString("grund", null));
                    HttpResponse.sendJson(out, a.status, a.koerper.toString());
                    return true;
                }
                if (cleanPath.equals(LAYOUT_PFAD + "/standard") && "POST".equals(method)) {
                    String q = layoutQuelle();
                    LauncherLayoutSpeicher.Antwort a = LauncherLayoutSpeicher.standard(layoutDatei(), startAnsicht(), q,
                            System.currentTimeMillis());
                    layoutLog(q, a.status == 200 ? "standard" : "abgelehnt");
                    HttpResponse.sendJson(out, a.status, a.koerper.toString());
                    return true;
                }
                HttpResponse.sendJson(out, 404, "{\"ok\":false,\"error\":\"unknown launcher endpoint\"}");
                return true;
            }
            // 0.1.38.7: Launcher als Standard-Startbildschirm. Lesen ist offen; „Behalten“ und „zurück zum BYD-Startbildschirm“
            // nur von der Launcher-APK (Panoptes-Signatur). Der Wächter im Daemon setzt den Rückfall auch ohne Launcher durch.
            if (cleanPath.equals(HOME_PFAD) && "GET".equals(method)) {
                sendHome(out);
                return true;
            }
            if (cleanPath.equals(HOME_PFAD + "/behalten") && "POST".equals(method)) {
                if (!launcherDarf(out)) return true;
                // „Behalten“: erst jetzt wird der Launcher Standard (set-home-activity), dann gilt der Totmann als erledigt.
                String fehler = at.greenchili.surfmate.launcher.HomeWaechter.wunsch()
                        ? at.greenchili.surfmate.appupdate.LauncherHome.alsStandardSetzen(
                                at.greenchili.surfmate.appupdate.LauncherPaket.SHELL)
                        : "schalter_aus";
                boolean ok = fehler == null && at.greenchili.surfmate.launcher.HomeWaechter.setze(true, true);
                HttpResponse.sendJson(out, new JSONObject().put("ok", ok)
                        .put("fehler", fehler == null ? JSONObject.NULL : fehler).toString());
                return true;
            }
            // 0.1.44 (P1): Schalter „Startbildschirm“ an aus der geführten Einrichtung im Launcher (Totmann bleibt aktiv).
            if (cleanPath.equals(LauncherBedienung.HOME_AN_PFAD) && "POST".equals(method)) {
                if (!launcherDarf(out)) return true;
                HttpResponse.sendJson(out, LauncherBedienung.homeAn().toString());
                return true;
            }
            // 0.1.44 (P1): „Zurück“ / „Letzte App“ als Daemon-Taste, nur diese zwei, nur von der Launcher-APK.
            if (cleanPath.equals(LauncherBedienung.TASTE_PFAD) && "POST".equals(method)) {
                if (!launcherDarf(out)) return true;
                Object[] r = LauncherBedienung.taste(body);
                HttpResponse.sendJson(out, (int) r[0], r[1].toString());
                return true;
            }
            if (cleanPath.equals(HOME_PFAD + "/aus") && "POST".equals(method)) {
                if (!launcherDarf(out)) return true;
                String fehler = at.greenchili.surfmate.launcher.HomeWaechter.rueckfall(
                        at.greenchili.surfmate.launcher.HomeWaechterRegel.Aktion.ZURUECK_SCHALTER_AUS, null);
                HttpResponse.sendJson(out, new JSONObject().put("ok", fehler == null)
                        .put("fehler", fehler == null ? JSONObject.NULL : fehler).toString());
                return true;
            }
            // Update-Karte im Launcher (Stufe 4): Stand von Panoptes und Launcher lesen, installieren nur vom Launcher.
            if (cleanPath.equals(UPDATE_PFAD) && "GET".equals(method)) {
                sendUpdate(out);
                return true;
            }
            if (cleanPath.equals(UPDATE_PFAD + "/installieren") && "POST".equals(method)) {
                if (!launcherDarf(out)) return true;
                sendUpdateInstallieren(out, body);
                return true;
            }
            // Fahrzeugbefehle sind über den Launcher-Weg GESPERRT (0.1.37, REGEL A+): früher reichte
            // dieser Pfad lock/trunk/window/climate/flash/find an VehicleControlApiHandler durch.
            // Keiner davon ist rein lesend, flash/find sind Licht/Hupe. Der Launcher braucht sie
            // nicht; Fahrzeugsteuerung bleibt in der Panoptes-Hauptapp (LAUNCHER_SPEC §3).
            if (cleanPath.startsWith("/api/launcher/v1/vehicle")) {
                HttpResponse.sendJson(out, 404, "{\"ok\":false,\"error\":\"unknown launcher endpoint\"}");
                return true;
            }
            // Eigener Hintergrund (Bild/Video) aus der Dateiablage, nur lesen.
            if (cleanPath.equals(HINTERGRUND_BILD_PFAD) && "GET".equals(method)) {
                sendHintergrund(out, false, rangeHeader);
                return true;
            }
            if (cleanPath.equals(HINTERGRUND_VIDEO_PFAD) && "GET".equals(method)) {
                sendHintergrund(out, true, rangeHeader);
                return true;
            }
            if (cleanPath.equals("/api/launcher/v1/appearance") && "GET".equals(method)) {
                sendAppearance(out);
                return true;
            }
            // Glance history (§8 configurable widgets): compact trip + charging
            // lists for the launcher's history tiles. Detail stays in the core
            // app (the launcher deep-links via the navigate_to extra).
            if (cleanPath.equals("/api/launcher/v1/history") && "GET".equals(method)) {
                sendHistory(out);
                return true;
            }
            // Any other /api/launcher path: honest 404 in the launcher envelope.
            HttpResponse.sendJson(out, 404, "{\"ok\":false,\"error\":\"unknown launcher endpoint\"}");
            return true;
        } catch (Throwable t) {
            // Spec §2.8: never throw to the caller. Emit the error envelope.
            logger.warn("launcher api failed for " + cleanPath + ": " + t.getMessage());
            try {
                HttpResponse.sendJson(out, "{\"ok\":false,\"error\":\"internal error\"}");
            } catch (Exception ignored) {}
            return true;
        }
    }

    /** 0.1.43.63: Zusperren und Akku heizen ({@link LauncherAutoBefehl}). */
    static final String AUTO_PFAD = "/api/launcher/v1/auto";
    static final String KLIMA_PFAD = "/api/launcher/v1/klima";
    /** 0.1.43.3 (Rang 7): „Was kann ich sagen?“ – Befehle aus den Sprachbefehlen, Schalter, Modell. Nur lesen. */
    static final String SPRACHE_PFAD = "/api/launcher/v1/sprache";
    static final String FENSTER_PFAD = "/api/launcher/v1/fenster";

    /** Katalog + Zustand (Schalter Sprachbefehle/Weckwort, Modell da) in der Panoptes-Sprache. */
    static JSONObject spracheKatalog() throws Exception {
        String sp;
        try { sp = LocaleManager.get(); } catch (Throwable t) { sp = "de"; }
        JSONObject k = at.greenchili.surfmate.sprache.SprachBefehle.katalog(sp);
        boolean an = false, weck = false;
        try {
            JSONObject s = at.greenchili.surfmate.config.UnifiedConfigManager.loadConfig().optJSONObject("sprache");
            an = s != null && s.optBoolean("befehle", false);
            weck = s != null && s.optBoolean("weckwort", false);
        } catch (Throwable ignored) { }
        // 0.1.43.2 (Fix 9f5eacf0): das Modell laedt die App; der Kern kennt nur ihre letzte Meldung
        boolean modell = SprachModellKern.modellDa(k.optString("sprache"));
        String w = at.greenchili.surfmate.sprache.SprachBefehle.WECKWORT.get(k.optString("sprache"));
        // Assistent (freie Fragen): nur Zustände, nie Anbieter, Schlüssel oder Text
        JSONObject a = SprachAgentApiHandler.fuerLauncher();
        return k.put("an", an).put("weckwort", weck && an).put("weckwortSatz", w == null ? "" : w).put("modellDa", modell)
                .put("assistent", a.optBoolean("bereit")).put("zuhoerenCloud", an && a.optBoolean("zuhoerenCloud"))
                .put("fensterErlaubt", a.optBoolean("fensterErlaubt"));
    }
    /** 0.1.44 (L1): Live-Umgebung im Launcher. */
    static final String UMGEBUNG_PFAD = "/api/launcher/v1/umgebung";
    /** 0.1.44 (P1): Schnellziele Zuhause/Arbeit für „Wohin?“ ({@link LauncherZiele}). */
    static final String ZIELE_PFAD = "/api/launcher/v1/ziele";
    static final String UPDATE_PFAD = "/api/launcher/v1/update";
    static final String HOME_PFAD = "/api/launcher/v1/home";
    static final String TACHO_NORMAL_PFAD = "/api/launcher/v1/tacho/normal";
    static final String LAUNCHER_PAKET = at.greenchili.surfmate.appupdate.LauncherPaket.PAKET;
    static final String LAYOUT_PFAD = "/api/launcher/v1/layout";

    // ==================== 0.1.38 LAUNCHER-LAYOUT ====================

    private static File layoutDatei() {
        return new File(at.greenchili.surfmate.util.DaemonStorage.path(LauncherLayoutSpeicher.DATEI));
    }

    /** Wer schreibt: Kopplung (handy/cockpit), Web-Sitzung der Handy-App, Launcher-APK am Auto, sonst Web-Login. */
    static String layoutQuelle() {
        if (AuthMiddleware.isExternRequest()) {
            String art = at.greenchili.surfmate.auth.Kopplungen.get().art(AuthMiddleware.requestKopplungsId());
            return "cockpit".equals(art) ? LauncherLayoutSpeicher.QUELLE_COCKPIT : LauncherLayoutSpeicher.QUELLE_HANDY;
        }
        if (AuthMiddleware.isHandyWebRequest()) return LauncherLayoutSpeicher.QUELLE_HANDY;
        if (AuthMiddleware.isDirektAmAuto() && LauncherAufrufer.pruefe() == null) return LauncherLayoutSpeicher.QUELLE_AUTO;
        return LauncherLayoutSpeicher.QUELLE_WEB;
    }

    /** Befehls-Log ohne Inhalt: nur Quelle und Ergebnis, keine Paket- oder Ordnernamen. */
    private static void layoutLog(String quelle, String ergebnis) {
        BefehlsLog.ereignis("launcher.layout." + quelle, ergebnis, null, null);
    }

    /** Installierte, startbare Apps ohne den Launcher selbst: {paket, name, video}. */
    static JSONArray layoutApps() {
        JSONArray roh;
        try {
            roh = at.greenchili.surfmate.launcher.AppLauncher.listLaunchableApps();
        } catch (Throwable t) {
            roh = new JSONArray();
        }
        return layoutApps(roh);
    }

    static JSONArray layoutApps(JSONArray roh) {
        JSONArray out = new JSONArray();
        for (int i = 0; roh != null && i < roh.length(); i++) {
            JSONObject a = roh.optJSONObject(i);
            if (a == null) continue;
            String p = a.optString("package", "");
            if (LAUNCHER_PAKET.equals(p) || !LauncherLayoutPruefung.gueltigesPaket(p)) continue;
            try {
                out.put(new JSONObject().put("paket", p).put("name", a.optString("label", p))
                        .put("video", a.optBoolean("video", false)
                                || at.greenchili.surfmate.tacho.TachoNaviApp.istVideo(p)));
            } catch (Exception ignored) { }
        }
        return out;
    }

    private static java.util.Set<String> installiertePakete() {
        java.util.Set<String> s = new java.util.HashSet<>();
        JSONArray a = layoutApps();
        for (int i = 0; i < a.length(); i++) s.add(a.optJSONObject(i).optString("paket"));
        return s;
    }

    /** {@code summary.launcherLayout}: nur der Zeitstempel, der Launcher holt bei Änderung neu. */
    static JSONObject buildLauncherLayout() {
        JSONObject o = new JSONObject();
        try {
            o.put("geaendert", LauncherLayoutSpeicher.geaendert(layoutDatei()));
        } catch (Throwable t) {
            try { o.put("geaendert", JSONObject.NULL); } catch (Exception ignored) { }
        }
        return o;
    }

    static final String FAHRT_PFAD = "/api/launcher/v1/fahrt";

    private static JSONObject fahrt(long bekannt) throws Exception {
        long jetzt = System.currentTimeMillis();
        at.greenchili.surfmate.navmap.nav.FahrtRoute.Fix fix = null;
        try {
            at.greenchili.surfmate.monitor.GpsMonitor.GpsFixSnapshot g =
                    at.greenchili.surfmate.monitor.GpsMonitor.getInstance().getFixSnapshot();
            if (g != null) {
                // Alter des echten Fixes, nicht das der Meldung (die Keepalive des Sidecars frischt lastUpdate ohne neuen Fix auf)
                long zeit = g.fixElapsedMs > 0
                        ? jetzt - Math.max(0L, android.os.SystemClock.elapsedRealtime() - g.fixElapsedMs) : g.lastUpdate;
                fix = new at.greenchili.surfmate.navmap.nav.FahrtRoute.Fix(g.latitude, g.longitude, g.heading, g.speed,
                        zeit, g.loadedFromCache);
            }
        } catch (Throwable ignored) { }
        JSONObject o = at.greenchili.surfmate.navmap.nav.FahrtRoute.LAUFZEIT.antwort(fix,
                at.greenchili.surfmate.einstellungen.Kartenquelle.aktuell(), bekannt, jetzt);
        // Tempo: nur ein echter Messwert (wie state.speedKmh), damit die große Zahl jede Sekunde stimmt
        Object kmh = JSONObject.NULL;
        try {
            at.greenchili.surfmate.byd.BydVehicleData vd = at.greenchili.surfmate.byd.BydDataCollector.getInstance().getData();
            kmh = speedOrNull(vd == null ? Double.NaN : vd.speedKmh);
        } catch (Throwable ignored) { }
        o.put("kmh", kmh);
        JSONObject f = LauncherNavi.stand(jetzt);   // 0.1.43.64: startet/laeuft/fehler, offene Zwischenstopps
        o.put("fuehrung", f == null ? JSONObject.NULL : f);
        // Belegtes Limit der Route auch in summary.tempolimit (dieselbe Quelle wie bei offener Karte)
        JSONObject r = o.optJSONObject("route");
        if (r != null && r.optInt("limit") > 0) {
            at.greenchili.surfmate.navmap.nav.TempolimitStand.setze(r.optInt("limit"),
                    at.greenchili.surfmate.navmap.nav.TempolimitStand.QUELLE_OSM, jetzt);
        }
        return o;
    }

    /** Schreibende Launcher-Wege: nur die Launcher-APK mit Panoptes-Signatur, sonst 403 mit Grund im Befehls-Log. */
    private static boolean launcherDarf(OutputStream out) throws Exception {
        String grund = LauncherAufrufer.pruefe();
        if (grund == null) return true;
        BefehlsLog.grund(grund);
        HttpResponse.sendJson(out, 403, new JSONObject().put("ok", false).put("grund", grund).toString());
        return false;
    }

    /**
     * {@code {gewuenscht, behalten, frage, totmannSekunden}}: Schalter „Launcher als Startbildschirm“ (Standard aus), ob
     * der Nutzer „Behalten“ getippt hat, und ob der Launcher jetzt fragen soll (Schalter an, noch nicht bestätigt).
     */
    private static void sendHome(OutputStream out) throws Exception {
        boolean w = at.greenchili.surfmate.launcher.HomeWaechter.wunsch();
        boolean b = at.greenchili.surfmate.launcher.HomeWaechter.behalten();
        HttpResponse.sendJson(out, new JSONObject().put("gewuenscht", w).put("behalten", b).put("frage", w && !b)
                .put("totmannSekunden", at.greenchili.surfmate.launcher.HomeWaechterRegel.TOTMANN_MS / 1000).toString());
    }

    /** {@code {panoptes: <Updater-Status>, launcher: <Launcher-Stand>}}; ohne Updater {@code null} je Teil. */
    private static void sendUpdate(OutputStream out) throws Exception {
        at.greenchili.surfmate.appupdate.AppUpdateDienst d = at.greenchili.surfmate.appupdate.AppUpdateDienst.get();
        JSONObject o = new JSONObject();
        o.put("panoptes", d == null ? JSONObject.NULL : d.status(LocaleManager.get()));
        o.put("launcher", d == null ? JSONObject.NULL : d.launcherStatus());
        HttpResponse.sendJson(out, o.toString());
    }

    /**
     * {@code {paket: "panoptes", version}} wie der Knopf der Update-Karte am Display (sofort bei Auto aus, sonst
     * vorgemerkt; Totmannschalter), {@code {paket: "launcher", versionCode, mobil}} nicht während der Fahrt.
     * {@code mobil} = Einwilligung für genau diesen Download.
     */
    private static void sendUpdateInstallieren(OutputStream out, String body) throws Exception {
        at.greenchili.surfmate.appupdate.AppUpdateDienst d = at.greenchili.surfmate.appupdate.AppUpdateDienst.get();
        if (d == null) {
            HttpResponse.sendJson(out, 503, "{\"ok\":false,\"grund\":\"nicht_bereit\"}");
            return;
        }
        JSONObject b;
        try {
            b = new JSONObject(body == null || body.isEmpty() ? "{}" : body);
        } catch (Exception e) {
            b = new JSONObject();
        }
        String paket = b.optString("paket", "");
        int vc = b.optInt("versionCode", -1);
        boolean mobil = b.optBoolean("mobil", false);
        String grund;
        if ("panoptes".equals(paket)) {
            // wie der Knopf der Update-Karte am Display: sofort, wenn alles passt, sonst vormerken bis „Auto aus“
            JSONObject r = d.hinweisInstallieren(at.greenchili.surfmate.appupdate.FernUpdate.get(),
                    b.optString("version", null), LocaleManager.get());
            BefehlsLog.ereignis("launcher.update.panoptes", r.optBoolean("ok", false) ? "gestartet" : "abgelehnt",
                    null, null);
            HttpResponse.sendJson(out, r.toString());
            return;
        }
        if ("launcher".equals(paket)) grund = d.launcherInstallieren(vc, mobil);
        else grund = "paket";
        BefehlsLog.ereignis("launcher.update.launcher", grund == null ? "gestartet" : "abgelehnt", null, null);
        JSONObject r = new JSONObject().put("ok", grund == null);
        if (grund != null) r.put("grund", grund);
        HttpResponse.sendJson(out, r.toString());
    }

    /**
     * 0.1.38.5: Navi-Kachel und Reiter „Karte“ starten direkt eine Navi-App statt Panoptes. {@code gewaehlt} = die am
     * Tacho gewählte Navi-App (oder null), {@code bekannt} = bekannte Navi-Pakete als Rückfall (der Launcher nimmt das
     * erste installierte). Nur Paketnamen, keine Daten.
     */
    static Object buildNaviApp() {
        try {
            JSONObject o = new JSONObject();
            String g = at.greenchili.surfmate.tacho.TachoNaviApp.gewaehlteNaviApp();
            o.put("gewaehlt", g == null ? JSONObject.NULL : g);
            o.put("bekannt", new JSONArray(at.greenchili.surfmate.tacho.TachoNaviApp.naviPakete()));
            return o;
        } catch (Throwable t) {
            return JSONObject.NULL;
        }
    }

    // ==================== §2.1 SUMMARY ====================

    /** Nur lesend: läuft gerade etwas am Fahrerdisplay? Dann zeigt der Launcher „Tacho wieder normal“. */
    static JSONObject buildTacho() {
        JSONObject t = new JSONObject();
        try {
            t.put("aktiv", at.greenchili.surfmate.launcher.ClusterCast.isActive()
                    || at.greenchili.surfmate.tacho.TachoNaviApp.istAn());
        } catch (Throwable e) {
            try { t.put("aktiv", false); } catch (Exception ignored) { }
        }
        // 0.1.38.1: der EINE Haftungshinweis „Verstanden, ich entscheide selbst“ (derselbe wie am Tacho). Nur lesend;
        // setzen geht nur in Panoptes mit Login (/api/tacho/navi/fahrt/hinweis), nie vom Launcher, KI oder Automation.
        try {
            t.put("fahrtHinweis", at.greenchili.surfmate.tacho.TachoNaviApp.fahrtHinweisBestaetigt());
        } catch (Throwable e) {
            try { t.put("fahrtHinweis", false); } catch (Exception ignored) { }
        }
        return t;
    }

    /** Einstellung {@code launcher.tempoWarnung} (Katalog, Standard aus). */
    static boolean tempoWarnung() {
        try {
            JSONObject l = at.greenchili.surfmate.config.UnifiedConfigManager.loadConfig().optJSONObject("launcher");
            return l != null && l.optBoolean("tempoWarnung", false);
        } catch (Throwable t) {
            return false;
        }
    }

    private static void sendSummary(OutputStream out) throws Exception {
        JSONObject root = new JSONObject();
        root.put("ts", System.currentTimeMillis());
        root.put("vehicle",   buildVehicle());
        root.put("state",     buildState());
        root.put("range",     buildRange());
        root.put("battery",   buildBattery());
        root.put("charging",  buildCharging());
        root.put("trip",      buildTrip());
        root.put("roadsense", buildRoadsense());
        root.put("tyres",     buildTyres());
        root.put("air",       buildAir());
        root.put("media",     JSONObject.NULL);   // no daemon-side MediaSession source (see report)
        root.put("env",       buildEnv());
        root.put("navi",      buildNavi());
        root.put("fuehrung",  LauncherNavi.aktiv());   // 0.1.43.64: läuft eine Panoptes-Führung? (nur ja/nein)
        root.put("waechter",  buildWaechter());
        root.put("klima",     buildKlima());
        root.put("tacho",     buildTacho());
        root.put("naviApp",   buildNaviApp());
        root.put("launcherLayout", buildLauncherLayout());
        root.put("koerper",   buildKoerper());   // 0.1.44 (D1): Türen, Fenster, Dach für die Fahrzeug-Ansicht
        root.put("gurt",      buildGurt());      // 0.1.43.4 (Rang 4): Gurt nur lesen, für die Warnplaketten
        root.put("bydCloud",  buildBydCloud());  // 0.1.43.25: Ladegrenze/-ende, Wochenschnitt, Fahrzeugbild (nur Speicher)
        // 0.1.44 (P3): Tempolimit nur belegt und frisch (TempolimitStand), sonst null; leise Warnung ab Werk aus
        Object limit = at.greenchili.surfmate.navmap.nav.TempolimitStand.json(System.currentTimeMillis());
        root.put("tempolimit", limit == null ? JSONObject.NULL : limit);
        root.put("tempoWarnung", tempoWarnung());
        // 0.1.44 (P1): Live-Steigung nur frisch (SteigungLive), sonst null; keine Koordinaten
        root.put("steigung", at.greenchili.surfmate.byd.SteigungLive.stand(System.currentTimeMillis()));
        WerkstattGuard.launcherKuerzen(root);
        HttpResponse.sendJson(out, root.toString());
    }

    /** vehicle: modelId/color/driveSide from UnifiedConfigManager.getVehicle();
     *  name/isPhev from the models manifest entry for the selected modelId. */
    private static Object buildVehicle() {
        try {
            JSONObject v = at.greenchili.surfmate.config.UnifiedConfigManager.getVehicle();
            // 0.1.21: ohne Wahl wie /api/models/selected – Platzhalter = Manifest-Standard, name null, modellGewaehlt false
            String gewaehlt = at.greenchili.surfmate.config.VehicleModelSelection.gewaehlt(v);
            String modelId = gewaehlt;
            if (modelId == null) {
                JSONObject mf = readBestManifest();
                modelId = mf != null ? mf.optString("default", v.optString("modelId", "")) : v.optString("modelId", "");
            }
            JSONObject o = new JSONObject();
            o.put("modelId", modelId);
            o.put("modellGewaehlt", gewaehlt != null);
            o.put("color", v.optString("color", "#E8E8EC"));
            o.put("driveSide", v.optString("driveSide", "rhd"));
            JSONObject model = findManifestModel(modelId);
            if (model != null) {
                o.put("name", model.optString("nameEu", model.optString("name", modelId)));
                o.put("isPhev", model.optBoolean("phev", false));
                // 0.1.20: offizieller Lack (manifest paints), null bei eigener Farbe / Modell ohne Liste
                JSONObject lack = ModelsApiHandler.lackFuer(new JSONObject().put("models",
                        new org.json.JSONArray().put(model)), modelId, v.optString("paintId", ""), v.optString("color", ""));
                o.put("paint", lack != null ? lack : JSONObject.NULL);
            } else {
                // Manifest unreadable — name unknown, but probe live drivetrain.
                o.put("name", JSONObject.NULL);
                boolean phev = false;
                try { phev = at.greenchili.surfmate.monitor.VehicleDataMonitor.getInstance().isPhev(); }
                catch (Throwable ignored) {}
                o.put("isPhev", phev);
            }
            if (gewaehlt == null) o.put("name", JSONObject.NULL);   // 0.1.21: kein geratener Name
            return o;
        } catch (Throwable t) {
            return JSONObject.NULL;
        }
    }

    /** state.acc from AccMonitor + ChargingDetector; gear from GearMonitor;
     *  locked from the local SDK door array (base layer only — no cloud refresh
     *  on this hot poll); parked = gear==P. */
    private static Object buildState() {
        try {
            JSONObject o = new JSONObject();

            // acc: charging > on > off.
            boolean charging = false;
            try { charging = at.greenchili.surfmate.monitor.ChargingDetector.getInstance().isCharging(); }
            catch (Throwable ignored) {}
            // Include the CV taper, so this agrees with charging.active in the same response. Reporting
            // acc="off" while charging.active=true is an internal contradiction the launcher then has to
            // arbitrate, and it picked the wrong one.
            try {
                at.greenchili.surfmate.monitor.VehicleDataMonitor vm =
                        at.greenchili.surfmate.monitor.VehicleDataMonitor.getInstance();
                if (!charging && vm != null) {
                    at.greenchili.surfmate.monitor.ChargingStateData cs = vm.getChargingState();
                    if (cs != null && cs.isTaperCharging) charging = true;
                }
            } catch (Throwable ignored) {}
            boolean accOn = false;
            try { accOn = at.greenchili.surfmate.monitor.AccMonitor.isAccOn(); } catch (Throwable ignored) {}
            o.put("acc", charging ? "charging" : (accOn ? "on" : "off"));

            // gear (0.1.38.13): nur mit Zündung an. Läuft der Poller, nur sein frischer Wert (GearMonitor.gangFrisch,
            // eine Quelle); sonst der BydVehicleData-Schnappschuss. Zündung aus → null (die Handy-App blendet den
            // Chip aus) – vorher blieb hier der letzte Wert stehen („Gang R“ im geparkten Seal U).
            String gear = null;
            boolean gangPoller = false;
            try {
                at.greenchili.surfmate.monitor.GearMonitor gm = at.greenchili.surfmate.monitor.GearMonitor.getInstance();
                if (accOn && gm != null && gm.isRunning()) {
                    gangPoller = true;
                    int g = at.greenchili.surfmate.monitor.GearMonitor.gangFrisch();
                    if (g != at.greenchili.surfmate.byd.BydVehicleData.UNAVAILABLE) {
                        gear = at.greenchili.surfmate.monitor.GearMonitor.gearToString(g);
                    }
                }
            } catch (Throwable ignored) {}
            if (gear == null && accOn && !gangPoller) {
                try {
                    at.greenchili.surfmate.byd.BydVehicleData vd =
                            at.greenchili.surfmate.byd.BydDataCollector.getInstance().getData();
                    if (vd != null && vd.gearMode != at.greenchili.surfmate.byd.BydVehicleData.UNAVAILABLE) {
                        gear = at.greenchili.surfmate.monitor.GearMonitor.gearToString(vd.gearMode);
                    }
                } catch (Throwable ignored) {}
            }
            o.put("gear", gear == null ? JSONObject.NULL : gear);

            // locked: base SDK door-lock array only (index 6 = derived overall).
            // Normalize the DiLink 5 encoding without changing the legacy API contract
            // (1=locked, 2=unlocked). Deliberately does NOT trigger
            // the cloud-lock REST refresh VehicleControlApiHandler.handleGetState
            // does — that spawns threads and is too heavy for a ~5s poll. Often
            // null on trims that report INVALID(0) at ACC-off; the launcher tile
            // renders an unknown state (honest).
            Object locked = JSONObject.NULL;
            try {
                at.greenchili.surfmate.byd.BydVehicleData vd =
                        at.greenchili.surfmate.byd.BydDataCollector.getInstance().getData();
                if (vd != null && vd.doorLockStatus != null && vd.doorLockStatus.length >= 7) {
                    int overall = VehicleControlApiHandler.localLockToApi(
                            vd.doorLockStatus[6],
                            at.greenchili.surfmate.camera.dilink5.DiLink5Platform.isSelected());
                    if (overall == 1) locked = Boolean.TRUE;
                    else if (overall == 2) locked = Boolean.FALSE;
                }
            } catch (Throwable ignored) {}
            o.put("locked", locked);

            // parked: gear == P.
            o.put("parked", gear != null && "P".equals(gear));
            // speedKmh (0.1.37, Launcher-Fahrzeugfeld): nur ein echter Messwert, sonst null.
            Object speed = JSONObject.NULL;
            try {
                at.greenchili.surfmate.byd.BydVehicleData vd =
                        at.greenchili.surfmate.byd.BydDataCollector.getInstance().getData();
                speed = speedOrNull(vd == null ? Double.NaN : vd.speedKmh);
            } catch (Throwable ignored) {}
            o.put("speedKmh", speed);
            return o;
        } catch (Throwable t) {
            return JSONObject.NULL;
        }
    }

    /**
     * 0.1.44 (D1) koerper: {@code {tueren:{lf,rf,lr,rr,hood,trunk}, fenster:{vl,vr,hl,hr,dach}, dach}} – nur bekannte
     * Werte (Tür offen true/false, Fenster 0..100 %), nie geraten. Dieselben Lesewege wie vehicle-control
     * ({@link VehicleControlApiHandler#tuerOffenStand}, {@link VehicleControlApiHandler#fensterStand}).
     */
    private static Object buildKoerper() {
        try {
            at.greenchili.surfmate.byd.BydDataCollector c = at.greenchili.surfmate.byd.BydDataCollector.getInstance();
            at.greenchili.surfmate.byd.BydVehicleData vd = c.getData();
            JSONObject tueren = VehicleControlApiHandler.tuerOffenStand(c);
            JSONObject fenster = vd == null ? new JSONObject() : VehicleControlApiHandler.fensterStand(c, vd)[0];
            return koerper(tueren, fenster);
        } catch (Throwable t) {
            return JSONObject.NULL;
        }
    }

    /** 0.1.43.25: Cloud-Zusatz für den Launcher, nur belegte Werte, nie Roh-Felder; holt nichts aus dem Netz. */
    private static Object buildBydCloud() {
        try {
            long jetzt = System.currentTimeMillis();
            at.greenchili.surfmate.byd.cloud.CloudTagesAbruf t =
                    at.greenchili.surfmate.byd.cloud.CloudTagesAbruf.standard();
            return at.greenchili.surfmate.byd.cloud.CloudZusatz.launcherBlock(
                    at.greenchili.surfmate.byd.cloud.BydCloudDataProvider.getInstance().getSnapshot(),
                    t.kurve(jetzt), t.bildDa(), jetzt);
        } catch (Throwable e) {
            return JSONObject.NULL;
        }
    }

    /**
     * 0.1.43.4 (Rang 4, Warnplaketten): Gurtstatus nur lesen. {@code {fahrer, beifahrer}} je true = angelegt,
     * false = nicht angelegt; nur bekannte Werte, der Beifahrer nur bei belegtem Sitz. Kein Wert = Feld fehlt.
     */
    private static Object buildGurt() {
        try {
            at.greenchili.surfmate.byd.BydVehicleData vd = at.greenchili.surfmate.byd.BydDataCollector.getInstance().getData();
            if (vd == null) return JSONObject.NULL;
            return gurt(vd.seatbeltStatus, vd.passengerDetection);
        } catch (Throwable t) {
            return JSONObject.NULL;
        }
    }

    /** Reine Umsetzung (im Test belegt): [0] Fahrer, [1] Beifahrer, 1 = angelegt, 0 = nicht; Belegung [0] 1 = besetzt. */
    static JSONObject gurt(int[] gurt, int[] belegt) throws Exception {
        JSONObject o = new JSONObject();
        if (gurt != null && gurt.length > 0 && (gurt[0] == 0 || gurt[0] == 1)) o.put("fahrer", gurt[0] == 1);
        boolean besetzt = belegt != null && belegt.length > 0 && belegt[0] == 1;
        if (besetzt && gurt != null && gurt.length > 1 && (gurt[1] == 0 || gurt[1] == 1)) o.put("beifahrer", gurt[1] == 1);
        return o;
    }

    /** Reine Umsetzung (im Test belegt): API-Schlüssel lf/rf/lr/rr/sunroof → vl/vr/hl/hr/dach, nur 0..100. */
    static JSONObject koerper(JSONObject tuerOffen, JSONObject fenster) throws Exception {
        JSONObject t = new JSONObject();
        for (String k : new String[]{"lf", "rf", "lr", "rr", "hood", "trunk"}) {
            if (tuerOffen != null && tuerOffen.has(k) && !tuerOffen.isNull(k)) t.put(k, tuerOffen.optBoolean(k));
        }
        JSONObject f = new JSONObject();
        String[][] paare = {{"lf", "vl"}, {"rf", "vr"}, {"lr", "hl"}, {"rr", "hr"}, {"sunroof", "dach"}};
        for (String[] p : paare) {
            if (fenster == null || !fenster.has(p[0]) || fenster.isNull(p[0])) continue;
            int v = fenster.optInt(p[0], -1);
            if (v >= 0 && v <= 100) f.put(p[1], v);
        }
        return new JSONObject().put("tueren", t).put("fenster", f).put("dach", f.has("dach"));
    }

    /** range: total/elec/fuel km + socPct + fuelPct from VehicleDataMonitor. */
    private static Object buildRange() {
        try {
            at.greenchili.surfmate.monitor.VehicleDataMonitor vm =
                    at.greenchili.surfmate.monitor.VehicleDataMonitor.getInstance();
            at.greenchili.surfmate.monitor.DrivingRangeData r = vm.getDrivingRange();
            at.greenchili.surfmate.monitor.BatterySocData soc = vm.getBatterySoc();
            if (r == null && soc == null) return JSONObject.NULL;
            JSONObject o = new JSONObject();
            if (r != null) {
                o.put("totalKm", r.totalRangeKm);
                o.put("elecKm", r.elecRangeKm);
                o.put("fuelKm", r.fuelRangeKm);
                o.put("fuelPct", r.hasFuelPercent() ? round1(r.fuelPercent) : (Object) JSONObject.NULL);
            } else {
                o.put("totalKm", JSONObject.NULL);
                o.put("elecKm", JSONObject.NULL);
                o.put("fuelKm", JSONObject.NULL);
                o.put("fuelPct", JSONObject.NULL);
            }
            o.put("socPct", soc != null ? round1(soc.socPercent) : (Object) JSONObject.NULL);
            return o;
        } catch (Throwable t) {
            return JSONObject.NULL;
        }
    }

    /** battery: socPct + usableKwh (nominal × displaySoh) + healthPct (SOH) +
     *  tempC (pack thermal). */
    private static Object buildBattery() {
        try {
            at.greenchili.surfmate.monitor.VehicleDataMonitor vm =
                    at.greenchili.surfmate.monitor.VehicleDataMonitor.getInstance();
            JSONObject o = new JSONObject();
            boolean any = false;

            at.greenchili.surfmate.monitor.BatterySocData soc = vm.getBatterySoc();
            if (soc != null) { o.put("socPct", round1(soc.socPercent)); any = true; }
            else o.put("socPct", JSONObject.NULL);

            // usableKwh + healthPct from the SOH estimator: usable = nominal × SOH.
            Object usableKwh = JSONObject.NULL;
            Object healthPct = JSONObject.NULL;
            // 0.1.38.8: wie die Web-Akku-Karte beide Werte, BYD-Index und eigene Schätzung (null = keiner)
            Object sohAutoPct = JSONObject.NULL;
            Object sohSchaetzungPct = JSONObject.NULL;
            try {
                at.greenchili.surfmate.abrp.SohEstimator soh =
                        at.greenchili.surfmate.monitor.SocHistoryDatabase.getInstance().getSohEstimator();
                if (soh != null) {
                    double nominal = soh.getNominalCapacityKwh();
                    boolean hasSoh = soh.hasDisplaySoh();
                    double sohPct = hasSoh ? soh.getDisplaySoh() : 100.0;
                    if (nominal > 0) {
                        usableKwh = round1(nominal * (sohPct / 100.0));
                        any = true;
                    }
                    if (hasSoh) { healthPct = (int) Math.round(sohPct); any = true; }
                    double auto = soh.getOemSohPercent();
                    if (auto > 0) { sohAutoPct = round1(auto); any = true; }
                    double schaetzung = soh.getSchaetzungNebenSoh();
                    if (schaetzung > 0) { sohSchaetzungPct = round1(schaetzung); any = true; }
                }
            } catch (Throwable ignored) {}
            o.put("usableKwh", usableKwh);
            o.put("healthPct", healthPct);
            o.put("sohAutoPct", sohAutoPct);
            o.put("sohSchaetzungPct", sohSchaetzungPct);

            // tempC: pack thermal (avg / best available cell temp).
            Object tempC = JSONObject.NULL;
            try {
                at.greenchili.surfmate.monitor.BatteryThermalData th = vm.getBatteryThermal();
                if (th != null) {
                    double t = th.getBestTemperature();
                    if (!Double.isNaN(t)) { tempC = (int) Math.round(t); any = true; }
                }
            } catch (Throwable ignored) {}
            o.put("tempC", tempC);

            return any ? o : JSONObject.NULL;
        } catch (Throwable t) {
            return JSONObject.NULL;
        }
    }

    /** charging: active/kw from the fused detector + charging state; targetPct
     *  from the BEV charge cap; etaMin from the open session; lossPct null (no
     *  source); schedule from the BYD smart-charge cache. */
    private static Object buildCharging() {
        try {
            JSONObject o = new JSONObject();

            boolean active = false;
            try { active = at.greenchili.surfmate.monitor.ChargingDetector.getInstance().isCharging(); }
            catch (Throwable ignored) {}
            // A CV taper IS charging. The fused verdict is intentionally false during it (the BMS calls
            // the session FINISHED while current still flows), so on its own this published
            // active=false alongside a positive MEASURED kw in the same object. Fifth outbound surface
            // to need this — the dashboard, ABRP, MQTT and the charging API all honour it.
            try {
                at.greenchili.surfmate.monitor.VehicleDataMonitor vm =
                        at.greenchili.surfmate.monitor.VehicleDataMonitor.getInstance();
                if (!active && vm != null) {
                    at.greenchili.surfmate.monitor.ChargingStateData cs = vm.getChargingState();
                    if (cs != null && cs.isTaperCharging) active = true;
                }
            } catch (Throwable ignored) {}
            o.put("active", active);

            // MEASURED only, matching every other outbound surface. getChargingState() substitutes a
            // nominal placeholder (3.3/7.0 kW) flagged isEstimated whenever the detector says
            // CHARGING but nothing has resolved a real rate yet — routine at the start of a charge,
            // and permanent on a trim where no rate source resolves. Publishing it here showed the
            // launcher widget a confident round number that has nothing to do with the actual charge.
            // MEASURED only, matching every other outbound surface. getChargingState() substitutes a
            // nominal placeholder (3.3/7.0 kW) flagged isEstimated whenever the detector says
            // CHARGING but nothing has resolved a real rate yet — routine early in a charge, and
            // permanent on a trim where no accessor ever resolves. Publishing it showed the widget a
            // confident round number unrelated to the actual charge.
            //
            // `kwEstimated` is published alongside so the widget can render a dash rather than a
            // fabricated figure. Without it, suppressing the value would make the widget read
            // "0.0 kW" while charging, which looks broken rather than unknown.
            double kw = 0;
            boolean kwEstimated = false;
            try {
                at.greenchili.surfmate.monitor.ChargingStateData cs =
                        at.greenchili.surfmate.monitor.VehicleDataMonitor.getInstance().getChargingState();
                if (cs != null && Double.isFinite(cs.chargingPowerKW)
                        && cs.chargingPowerKW >= 0
                        && cs.chargingPowerKW <= 500) {
                    if (cs.isEstimated) {
                        kwEstimated = true;
                    } else {
                        kw = cs.chargingPowerKW;
                    }
                }
            } catch (Throwable ignored) {}
            o.put("kw", round1(kw));
            o.put("kwEstimated", kwEstimated);

            // targetPct: verified generic charge-stop limit (valid 50..100), else null.
            Object targetPct = JSONObject.NULL;
            try {
                at.greenchili.surfmate.byd.BydDataCollector collector =
                        at.greenchili.surfmate.byd.BydDataCollector.getInstance();
                int pct = collector.getChargeCapPercent();
                if (Boolean.TRUE.equals(collector.isChargeCapSupported())
                        && pct >= 50 && pct <= 100) {
                    targetPct = pct;
                }
            } catch (Throwable ignored) {}
            o.put("targetPct", targetPct);

            // etaMin: time-to-full of the open charging session, else null.
            Object etaMin = JSONObject.NULL;
            try {
                at.greenchili.surfmate.monitor.SocHistoryDatabase db =
                        at.greenchili.surfmate.monitor.SocHistoryDatabase.getInstance();
                if (db != null && db.getOpenChargingSessionStart() > 0) {
                    int ttf = db.getOpenChargingSessionTimeToFullMin();
                    if (ttf > 0) etaMin = ttf;
                }
            } catch (Throwable ignored) {}
            o.put("etaMin", etaMin);

            // lossPct: no charge-loss accounting source exists in core → null.
            o.put("lossPct", JSONObject.NULL);

            // schedule: BYD smart-charge cache (enabled + start time). startHhmm
            // is the cache's stored start time string (HH:mm) when present.
            JSONObject schedule = new JSONObject();
            try {
                String vin = at.greenchili.surfmate.byd.cloud.BydCloudConfig
                        .fromUnifiedConfig().vin;
                JSONObject cached = at.greenchili.surfmate.byd.cloud.SmartChargeCache.getSnapshot(vin);
                Boolean en = cached.has("enabled") && !cached.isNull("enabled")
                        ? Boolean.valueOf(cached.optBoolean("enabled")) : null;
                String start = cached.optString("startChargeTime", null);
                schedule.put("enabled", en == null ? JSONObject.NULL : en.booleanValue());
                schedule.put("startHhmm", (start == null || start.isEmpty()) ? JSONObject.NULL : start);
            } catch (Throwable ignored) {
                schedule.put("enabled", JSONObject.NULL);
                schedule.put("startHhmm", JSONObject.NULL);
            }
            o.put("schedule", schedule);

            return o;
        } catch (Throwable t) {
            return JSONObject.NULL;
        }
    }

    /** trip: the live trip when one is active, else the most recent completed
     *  trip. dna from the trip's own 5-axis scores (pace = speedDiscipline),
     *  falling back to the 30-day average when the trip has no scored axes yet.
     *  route is null (TripRecord carries no place-name endpoints). */
    private static Object buildTrip() {
        try {
            at.greenchili.surfmate.trips.TripAnalyticsManager tam =
                    at.greenchili.surfmate.daemon.CameraDaemon.getTripAnalyticsManager();
            if (tam == null) return JSONObject.NULL;
            at.greenchili.surfmate.trips.TripDatabase db = tam.getDatabase();

            boolean live = false;
            at.greenchili.surfmate.trips.TripRecord trip = null;
            try {
                live = tam.isTripActive();
                if (live) trip = tam.getActiveTrip();
            } catch (Throwable ignored) {}
            if (trip == null && db != null) {
                try {
                    java.util.List<at.greenchili.surfmate.trips.TripRecord> recent = db.getTrips(365, 1, 0);
                    if (recent != null && !recent.isEmpty()) trip = recent.get(0);
                } catch (Throwable ignored) {}
            }
            if (trip == null) return JSONObject.NULL;

            JSONObject o = new JSONObject();
            o.put("phase", live ? "live" : "past");
            o.put("distanceKm", round1(trip.distanceKm));
            o.put("durationMin", trip.durationSeconds / 60);
            // whPerKm from kWh/km × 1000; null when no energy figure exists.
            o.put("whPerKm", trip.energyPerKm > 0 ? (int) Math.round(trip.energyPerKm * 1000.0) : (Object) JSONObject.NULL);
            o.put("cost", trip.tripCost > 0 ? round1(trip.tripCost) : (Object) JSONObject.NULL);
            o.put("currency", (trip.currency != null && !trip.currency.isEmpty()) ? trip.currency : (Object) JSONObject.NULL);
            // route: no start/end place-name fields on TripRecord → null (honest).
            o.put("route", JSONObject.NULL);

            // dna: the trip's own axis scores; if unscored (live/recovered trip),
            // fall back to the 30-day average DNA.
            JSONObject dna = new JSONObject();
            int overall = trip.getOverallScore();
            if (overall > 0) {
                dna.put("overall", overall);
                dna.put("anticipation", trip.anticipationScore);
                dna.put("smoothness", trip.smoothnessScore);
                dna.put("efficiency", trip.efficiencyScore);
                dna.put("consistency", trip.consistencyScore);
                dna.put("pace", trip.speedDisciplineScore);
                o.put("dna", dna);
            } else {
                Object avg = JSONObject.NULL;
                try {
                    if (db != null) {
                        at.greenchili.surfmate.trips.DnaScores s = db.getAverageDna(30);
                        if (s != null) {
                            dna.put("overall", s.getOverall());
                            dna.put("anticipation", s.anticipation);
                            dna.put("smoothness", s.smoothness);
                            dna.put("efficiency", s.efficiency);
                            dna.put("consistency", s.consistency);
                            dna.put("pace", s.speedDiscipline);
                            avg = dna;
                        }
                    }
                } catch (Throwable ignored) {}
                o.put("dna", avg);
            }
            return o;
        } catch (Throwable t) {
            return JSONObject.NULL;
        }
    }

    /** roadsense: active from the user toggle (roadSense.enabled in the unified
     *  config); cameras from the available-camera set. alerts has no live
     *  counter in core → 0 (see report). */
    private static Object buildRoadsense() {
        try {
            JSONObject o = new JSONObject();
            boolean enabled = false;
            try {
                JSONObject cfg = at.greenchili.surfmate.config.UnifiedConfigManager.loadConfig()
                        .optJSONObject("roadSense");
                enabled = cfg != null && cfg.optBoolean("enabled", false);
            } catch (Throwable ignored) {}
            o.put("active", enabled);
            // alerts: core exposes no live "current alert count" accessor; the
            // RoadSense store holds persisted hazards, not a live alert tally.
            // Report 0 (neutral) rather than inventing a number.
            o.put("alerts", 0);
            // cameras: number of cameras the surveillance layer can serve (1..4).
            int cams = 0;
            try {
                JSONArray avail = at.greenchili.surfmate.server.TcpCommandServer.getAvailableCameras();
                if (avail != null) cams = avail.length();
            } catch (Throwable ignored) {}
            o.put("cameras", cams);
            return o;
        } catch (Throwable t) {
            return JSONObject.NULL;
        }
    }

    /**
     * tyres: per-corner pressure in bar (kPa / 100), indices [FL,FR,RL,RR],
     * plus the user's configured advisory band so the launcher widget tints
     * against the SAME limits as notifications and Vehicle Control instead of
     * its own hardcoded 2.1–2.9 bar defaults.
     *
     * <p>The widget shows one band for all four wheels, so we send the widest
     * span across both axles: min(lows) .. max(highs). Narrowing it would tint
     * an in-spec wheel as out-of-band on a car with different front/rear
     * placard pressures.
     *
     * <p>The BAND is emitted at full precision — deliberately NOT through
     * {@link #round1}, which is a 1-decimal DISPLAY rounder for readings. The
     * default low of 234 kPa would round to 2.3 bar, and since wheel readings
     * round the same way, wheels at 230-233 kPa (2.3 bar) would compare as
     * in-band against a 2.3 low while the notification path warns on them
     * (230 < 234). That dead zone made the widget silently under-warn on the
     * safety-relevant under-inflation side, and was strictly worse than the
     * omit-the-band fallback (2.34). Both keys are ALWAYS emitted (JSON null on
     * failure) per the launcher's never-omit wire contract.
     */
    private static Object buildTyres() {
        try {
            at.greenchili.surfmate.byd.BydVehicleData vd =
                    at.greenchili.surfmate.byd.BydDataCollector.getInstance().getData();
            if (vd == null || vd.tyrePressure == null || vd.tyrePressure.length < 4) return JSONObject.NULL;
            int[] p = vd.tyrePressure;
            JSONObject o = new JSONObject();
            o.put("flBar", barOrNull(p[0]));
            o.put("frBar", barOrNull(p[1]));
            o.put("rlBar", barOrNull(p[2]));
            o.put("rrBar", barOrNull(p[3]));
            // All-unknown → whole object null so the tile shows an empty state.
            if (o.get("flBar") == JSONObject.NULL && o.get("frBar") == JSONObject.NULL
                    && o.get("rlBar") == JSONObject.NULL && o.get("rrBar") == JSONObject.NULL) {
                return JSONObject.NULL;
            }
            Object loBar = JSONObject.NULL;
            Object hiBar = JSONObject.NULL;
            try {
                JSONObject th = at.greenchili.surfmate.config.UnifiedConfigManager.getTyreThresholds();
                int low = Math.min(th.optInt("frontLow"), th.optInt("rearLow"));
                int high = Math.max(th.optInt("frontHigh"), th.optInt("rearHigh"));
                // Exact kPa/100 — see the band-precision note in the javadoc.
                loBar = low / 100.0;
                hiBar = high / 100.0;
            } catch (Throwable ignored) {
                // Leave both null — the client falls back to its own defaults.
            }
            o.put("loBar", loBar);
            o.put("hiBar", hiBar);
            // 0.1.41 (LK): Warnung je Rad aus den TPMS-Zuständen (nur lesen); null = keine oder unbekannt
            JSONObject warn = new JSONObject();
            String[] rad = {"fl", "fr", "rl", "rr"};
            for (int i = 0; i < 4; i++) {
                String w = ReifenWarnung.rad(vd.tyrePressureState, vd.tyreAirLeakState, vd.tyreSignalState, i);
                warn.put(rad[i], w != null ? w : JSONObject.NULL);
            }
            o.put("warn", warn);
            return o;
        } catch (Throwable t) {
            return JSONObject.NULL;
        }
    }

    private static Object buildAir() {
        try {
            at.greenchili.surfmate.byd.BydVehicleData vd =
                    at.greenchili.surfmate.byd.BydDataCollector.getInstance().getData();
            if (vd == null) return JSONObject.NULL;
            JSONObject o = new JSONObject();
            // Always emit every key (never-omit contract); JSON null when unavailable.
            o.put("pm25Inside", vd.pm25Inside != at.greenchili.surfmate.byd.BydVehicleData.UNAVAILABLE
                    ? vd.pm25Inside : JSONObject.NULL);
            o.put("pm25Outside", vd.pm25Outside != at.greenchili.surfmate.byd.BydVehicleData.UNAVAILABLE
                    ? vd.pm25Outside : JSONObject.NULL);
            // No PM2.5 reading available → whole object null so the tile shows an empty state.
            if (o.get("pm25Inside") == JSONObject.NULL && o.get("pm25Outside") == JSONObject.NULL) {
                return JSONObject.NULL;
            }
            return o;
        } catch (Throwable t) {
            return JSONObject.NULL;
        }
    }

    /**
     * kPa → bar for the launcher tyre tile. Exact (kPa/100), NOT round1'd: the
     * widget compares this against the advisory band and formats its own display
     * string via formatOneDecimal, so rounding here only corrupts the
     * comparison. With round1 on both sides, 230-233 kPa collapsed to 2.3 and
     * compared as in-band against a 2.3 low (under-warn); with round1 on the
     * reading alone, 234 kPa (2.3) compared as BELOW an exact 2.34 low
     * (over-warn). Reading and band must share the same precision.
     */
    private static Object barOrNull(int kPa) {
        if (kPa == at.greenchili.surfmate.byd.BydVehicleData.UNAVAILABLE || kPa <= 0) return JSONObject.NULL;
        return kPa / 100.0;   // 1 bar = 100 kPa
    }

    /** env: tempC from weather cache (fallback: cabin-external instrument temp);
     *  condition derived from precip probability (clear|rain only — no snow/fog
     *  classifier); place from the reverse-geocode cache; area null (no OSM
     *  landuse classifier reachable); isNight from the solar calculator. */
    private static Object buildEnv() {
        try {
            JSONObject o = new JSONObject();
            boolean any = false;

            // Location first — several env fields depend on it.
            double lat = 0, lon = 0;
            boolean hasLoc = false;
            try {
                at.greenchili.surfmate.monitor.GpsMonitor gps = at.greenchili.surfmate.monitor.GpsMonitor.getInstance();
                if (gps != null && gps.hasLocation()) {
                    lat = gps.getLatitude();
                    lon = gps.getLongitude();
                    hasLoc = true;
                }
            } catch (Throwable ignored) {}

            // tempC: shared weather cache, else the BYD instrument external temp.
            Object tempC = JSONObject.NULL;
            try {
                double wt = at.greenchili.surfmate.weather.WeatherTemperature.getCached();
                if (!Double.isNaN(wt)) { tempC = (int) Math.round(wt); any = true; }
                else if (hasLoc) {
                    // Nudge a background refresh so the next poll has a value; never blocks.
                    at.greenchili.surfmate.weather.WeatherTemperature.refreshAsync(lat, lon);
                }
            } catch (Throwable ignored) {}
            if (tempC == JSONObject.NULL) {
                // NORMALIZED TELEMETRY FIRST (R25): the collector snapshot is
                // process-correct on every generation (DI5 bridges it; legacy
                // reads the same instrument device). The reflection fallback
                // replaces the previous DIRECT compile-time SDK reference,
                // which threw NoClassDefFoundError on class-absent firmware.
                try {
                    at.greenchili.surfmate.byd.BydDataCollector collector =
                            at.greenchili.surfmate.byd.BydDataCollector.getInstance();
                    if (collector.isInitialized()) {
                        at.greenchili.surfmate.byd.BydVehicleData data = collector.getData();
                        if (data != null && !Double.isNaN(data.outsideTempC)) {
                            int t = (int) Math.round(data.outsideTempC);
                            if (t > -60 && t < 80) { tempC = t; any = true; }
                        }
                    }
                } catch (Throwable ignored) {}
            }
            if (tempC == JSONObject.NULL) {
                try {
                    Class<?> instrumentClass = Class.forName("android.hardware.bydauto.instrument.BYDAutoInstrumentDevice");
                    java.lang.reflect.Method getInst = instrumentClass.getMethod("getInstance", android.content.Context.class);
                    Object inst = getInst.invoke(null, (android.content.Context) null);
                    if (inst != null) {
                        java.lang.reflect.Method getTemp = instrumentClass.getMethod("getOutCarTemperature");
                        int t = (Integer) getTemp.invoke(inst);
                        if (t > -60 && t < 80) { tempC = t; any = true; }
                    }
                } catch (Throwable ignored) {}
            }
            o.put("tempC", tempC);

            // condition: only clear/rain are derivable (from precip probability).
            // snow/fog need a real weather classifier core doesn't have → left
            // out of the mapping (never faked).
            Object condition = JSONObject.NULL;
            try {
                int precip = at.greenchili.surfmate.weather.WeatherTemperature.getCachedPrecipProbability();
                if (precip >= 0) { condition = precip >= 50 ? "rain" : "clear"; any = true; }
            } catch (Throwable ignored) {}
            o.put("condition", condition);

            // place: reverse-geocode cache (no network on this path). Null when
            // nothing is cached for the current location.
            Object place = JSONObject.NULL;
            if (hasLoc) {
                try {
                    at.greenchili.surfmate.geo.PlaceResult pr =
                            at.greenchili.surfmate.geo.GeocodingResolver.getInstance().resolveCachedOnly(lat, lon);
                    if (pr != null) {
                        String label = pr.mediumLabel();
                        if (label != null && !label.isEmpty()) { place = label; any = true; }
                    }
                } catch (Throwable ignored) {}
            }
            o.put("place", place);

            // area: urban|residential|highway|rural needs an OSM landuse lookup
            // core does not expose → null (never faked). See report.
            o.put("area", JSONObject.NULL);

            // isNight: solar calculator against the current location + local time.
            Object isNight = JSONObject.NULL;
            if (hasLoc) {
                try {
                    java.time.ZoneId zone = java.time.ZoneId.systemDefault();
                    java.time.LocalDate today = java.time.LocalDate.now(zone);
                    at.greenchili.surfmate.automation.condition.SolarCalculator.SunTimes st =
                            at.greenchili.surfmate.automation.condition.SolarCalculator.compute(today, lat, lon, zone);
                    if (st != null) {
                        if (st.alwaysUp) { isNight = Boolean.FALSE; }
                        else if (st.alwaysDown) { isNight = Boolean.TRUE; }
                        else {
                            java.time.LocalTime now = java.time.LocalTime.now(zone);
                            int nowMin = now.getHour() * 60 + now.getMinute();
                            isNight = (nowMin < st.sunriseMinute || nowMin >= st.sunsetMinute)
                                    ? Boolean.TRUE : Boolean.FALSE;
                        }
                        any = true;
                    }
                } catch (Throwable ignored) {}
            }
            o.put("isNight", isNight);

            return any ? o : JSONObject.NULL;
        } catch (Throwable t) {
            return JSONObject.NULL;
        }
    }

    // ==================== §2.2 TRAFFIC ====================

    /** Live actors from the surveillance engine's last actor snapshot, mapped to
     *  the honest quad + proximity-band + trend shape (NO metric X/Z — verified
     *  {@code Actor.java}: "no metric distance"). Traffic-light signals are
     *  empty: core's YOLO tracker collapses COCO into 5 groups (person / vehicle
     *  / bike / animal / unknown) with no traffic-light class, so there is no
     *  presence source and {@code state} would be unknown at best. */
    // ==================== §8 GLANCE HISTORY ====================

    /**
     * {@code GET /api/launcher/v1/history} — compact recent trip + charging
     * lists for the launcher's glance widgets. Deliberately SMALL (5 rows each,
     * pre-rounded display fields only): the launcher shows a glance, then
     * deep-links into the core app for full detail. Same fail-soft rules as the
     * summary — a broken store yields an empty array, never an error.
     *
     * Shape:
     * {@code { ts, trips:[{startTime, distanceKm, durationMin, whPerKm, cost,
     *   currency, score}], charging:[{startTime, endSoc, startSoc, kwh, kw,
     *   cost, currency, durationMin, dc}] }}
     */
    private static void sendHistory(OutputStream out) throws Exception {
        JSONObject root = new JSONObject();
        root.put("ts", System.currentTimeMillis());

        JSONArray trips = new JSONArray();
        try {
            at.greenchili.surfmate.trips.TripAnalyticsManager tam =
                    at.greenchili.surfmate.daemon.CameraDaemon.getTripAnalyticsManager();
            at.greenchili.surfmate.trips.TripDatabase db = (tam != null) ? tam.getDatabase() : null;
            if (db != null) {
                java.util.List<at.greenchili.surfmate.trips.TripRecord> recent = db.getTrips(365, 5, 0);
                if (recent != null) {
                    for (at.greenchili.surfmate.trips.TripRecord t : recent) {
                        if (t == null) continue;
                        JSONObject j = new JSONObject();
                        j.put("startTime", t.startTime);
                        j.put("distanceKm", round1(t.distanceKm));
                        j.put("durationMin", t.durationSeconds / 60);
                        j.put("whPerKm", t.energyPerKm > 0
                                ? (int) Math.round(t.energyPerKm * 1000.0) : (Object) JSONObject.NULL);
                        j.put("cost", t.tripCost > 0 ? round1(t.tripCost) : (Object) JSONObject.NULL);
                        j.put("currency", (t.currency != null && !t.currency.isEmpty())
                                ? t.currency : (Object) JSONObject.NULL);
                        int score = t.getOverallScore();
                        j.put("score", score > 0 ? score : (Object) JSONObject.NULL);
                        trips.put(j);
                    }
                }
            }
        } catch (Throwable t) {
            logger.debug("history trips unavailable: " + t.getMessage());
        }
        root.put("trips", trips);

        JSONArray charging = new JSONArray();
        try {
            at.greenchili.surfmate.monitor.SocHistoryDatabase db =
                    at.greenchili.surfmate.monitor.SocHistoryDatabase.getInstance();
            JSONArray sessions = (db != null) ? db.getChargingSessionsV2(365, 5, 0) : null;
            if (sessions != null) {
                for (int i = 0; i < sessions.length(); i++) {
                    JSONObject s = sessions.optJSONObject(i);
                    if (s == null) continue;
                    JSONObject j = new JSONObject();
                    j.put("startTime", s.optLong("startTime"));
                    j.put("startSoc", s.opt("startSoc"));
                    j.put("endSoc", s.opt("endSoc"));
                    j.put("kwh", s.opt("energyAdded"));
                    j.put("energyIncomplete",
                            s.optBoolean(
                                    "energyIncomplete",
                                    false));
                    j.put("energyEstimated",
                            s.optBoolean(
                                    "energyEstimated",
                                    !s.has("energySource")
                                            || s.isNull("energySource")));
                    j.put("energySource",
                            s.opt("energySource"));
                    j.put("kw", s.opt("avgPower"));
                    j.put("cost", s.opt("cost"));
                    j.put("currency", s.opt("currency"));
                    j.put("durationMin", s.opt("durationMinutes"));
                    j.put("dc", s.has("isDc")
                            ? s.opt("isDc") : JSONObject.NULL);
                    charging.put(j);
                }
            }
        } catch (Throwable t) {
            logger.debug("history charging unavailable: " + t.getMessage());
        }
        root.put("charging", charging);

        HttpResponse.sendJson(out, root.toString());
    }

    private static void sendTraffic(OutputStream out) throws Exception {
        JSONObject root = new JSONObject();
        root.put("ts", System.currentTimeMillis());
        JSONArray actors = new JSONArray();
        try {
            at.greenchili.surfmate.surveillance.GpuSurveillancePipeline pipe =
                    at.greenchili.surfmate.daemon.CameraDaemon.getGpuPipeline();
            at.greenchili.surfmate.surveillance.SurveillanceEngineGpu engine =
                    (pipe != null) ? pipe.getSentry() : null;
            if (engine != null) {
                java.util.List<at.greenchili.surfmate.surveillance.Actor> live = engine.getLastActors();
                if (live != null) {
                    for (at.greenchili.surfmate.surveillance.Actor a : live) {
                        if (a == null) continue;
                        String cls = classLabel(a.classGroup);
                        if (cls == null) continue;   // UNKNOWN group — skip, don't invent
                        JSONObject j = new JSONObject();
                        j.put("id", a.actorId);
                        j.put("cls", cls);
                        j.put("quad", quadLabel(a.lastCamera));
                        j.put("prox", a.lastProximity != null ? a.lastProximity.name() : "UNKNOWN");
                        j.put("trend", trendLabel(a.trend));
                        j.put("laneHint", -1);   // no lane-matching in v1 (spec §13) → sentinel
                        actors.put(j);
                    }
                }
            }
        } catch (Throwable t) {
            // Fail soft: on any error the actors list stays empty.
            logger.debug("traffic actors unavailable: " + t.getMessage());
        }
        root.put("actors", actors);
        // signals: no traffic-light presence/colour source (see doc above).
        root.put("signals", new JSONArray());
        HttpResponse.sendJson(out, root.toString());
    }

    /** Actor.ClassGroup → spec {@code cls}. VEHICLE maps to "car" (the coarse
     *  group can't separate car from truck — honest widening). UNKNOWN → null so
     *  the caller skips it rather than mislabelling. */
    private static String classLabel(at.greenchili.surfmate.surveillance.Actor.ClassGroup g) {
        if (g == null) return null;
        switch (g) {
            case PERSON:  return "person";
            case VEHICLE: return "car";
            case BIKE:    return "bike";
            case ANIMAL:  return "animal";
            default:      return null;   // UNKNOWN
        }
    }

    /** Quadrant index (0=front,1=right,2=rear,3=left — per Actor.cameraMask). */
    private static String quadLabel(int cameraIdx) {
        switch (cameraIdx) {
            case 0: return "front";
            case 1: return "right";
            case 2: return "rear";
            case 3: return "left";
            default: return "front";
        }
    }

    private static String trendLabel(at.greenchili.surfmate.surveillance.Actor.Trend t) {
        if (t == null) return "steady";
        switch (t) {
            case APPROACHING: return "approaching";
            case RECEDING:    return "receding";
            default:          return "steady";   // STABLE / UNKNOWN
        }
    }

    // ==================== §2.3 APPS (launch proxy) ====================

    /** Translate {@code {package, mode:full|split|pip}} → AppsApiHandler's
     *  {@code {package, split}} and delegate. PIP is delivered by WP-E; here it
     *  degrades to a full launch (split=false). */
    private static void sendAppLaunch(OutputStream out, String body) throws Exception {
        String pkg = null;
        String mode = "full";
        try {
            JSONObject req = new JSONObject(body == null ? "{}" : body);
            pkg = req.optString("package", null);
            mode = req.optString("mode", "full");
        } catch (Throwable ignored) {}
        JSONObject fwd = new JSONObject();
        if ("split_ende".equals(mode)) {
            // 0.1.39 (L1-Nachbesserung): „Start“ neben der Karte – geteilten Bildschirm verlassen, Launcher im Vollbild.
            // Nur der eigene Launcher, die Navi läuft dahinter weiter.
            // Nur die Launcher-APK mit Panoptes-Signatur (LauncherAufrufer) wie Klima/Tacho: kein Web-Login, keine
            // Web-Handy-Sitzung, keine Automation; Extern/Kopplung/Brücke sperrt ExternGuard ohnehin (POST nicht erlaubt).
            if (!launcherDarf(out)) return;
            boolean ok = at.greenchili.surfmate.launcher.AppLauncher.splitBeenden(LAUNCHER_PAKET);
            BefehlsLog.ereignis("launcher.split_ende", ok ? "ok" : "kein_split", null, null);
            HttpResponse.sendJson(out, ok ? "{\"success\":true}" : "{\"success\":false,\"error\":\"kein_split\"}");
            return;
        }
        if ("neben".equals(mode)) {
            // 0.1.37: „Apps neben dem Launcher öffnen“ – Launcher links (primär), die App rechts, über den
            // belegten Weg AppLauncher.launchSplitPair (fail-closed, kein Vollbild-Rückfall im Kern; den macht
            // der Launcher selbst mit Hinweis).
            if (pkg == null || pkg.isEmpty() || LAUNCHER_PAKET.equals(pkg)) {
                HttpResponse.sendJson(out, 400, "{\"success\":false,\"error\":\"package\"}");
                return;
            }
            // 0.1.38.5: vorher ehrlich prüfen (resizeMode / force_resizable_activities), statt still zu scheitern
            String teilbar = at.greenchili.surfmate.launcher.SplitFaehigkeit.fuer(pkg);
            String logName = "launcher.neben." + pkg.replaceAll("[^A-Za-z0-9._]", "");
            if (at.greenchili.surfmate.launcher.SplitFaehigkeit.NEIN.equals(teilbar)) {
                BefehlsLog.ereignis(logName, "abgelehnt", null, null);
                BefehlsLog.grund("nicht_teilbar");
                HttpResponse.sendJson(out, 409, "{\"success\":false,\"error\":\"nicht_teilbar\"}");
                return;
            }
            fwd.put("package", LAUNCHER_PAKET);
            fwd.put("secondaryPackage", pkg);
            fwd.put("split", true);
            java.io.ByteArrayOutputStream puffer = new java.io.ByteArrayOutputStream();
            AppsApiHandler.handle("POST", "/api/apps/launch", fwd.toString(), puffer);
            String antwort = new String(puffer.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
            boolean ok = antwort.contains("\"success\":true");
            if (!ok && antwort.contains("\"grund\":\"nicht_aufloesbar\"")) {
                // 0.1.38.8 (Autotest 0.1.38.6, Spotify): nichts wurde angedockt → sauber im Vollbild öffnen statt Fehler
                boolean voll = at.greenchili.surfmate.launcher.AppLauncher.launch(pkg, false);
                BefehlsLog.ereignis(logName, voll ? "vollbild" : "fehler", null, null);
                if (!voll) BefehlsLog.grund("nicht_aufloesbar");
                HttpResponse.sendJson(out, voll
                        ? "{\"success\":true,\"modus\":\"vollbild\",\"grund\":\"nicht_aufloesbar\"}"
                        : "{\"success\":false,\"error\":\"nicht_aufloesbar\"}");
                return;
            }
            BefehlsLog.ereignis(logName, ok ? "ok" : "fehler", null, null);
            // Player-/Video-Activities in neuen Tasks (YouTube, Netflix, CarPlay) in den Secondary-Stack nachführen
            if (ok) at.greenchili.surfmate.launcher.AppLauncher.haltePaarImSplit(pkg,
                    n -> { if (n > 0) BefehlsLog.ereignis(logName + ".nachgefuehrt", "ok", null, null); });
            if (!ok) BefehlsLog.grund(at.greenchili.surfmate.launcher.SplitFaehigkeit.UNBEKANNT.equals(teilbar)
                    ? "split_unbekannt" : "split_fehlgeschlagen");
            out.write(puffer.toByteArray());
            out.flush();
            return;
        }
        fwd.put("package", pkg == null ? "" : pkg);
        fwd.put("split", "split".equals(mode));
        // Delegate to the real handler (writes the {success,...} response).
        AppsApiHandler.handle("POST", "/api/apps/launch", fwd.toString(), out);
    }

    // ==================== §2.5 APPEARANCE ====================

    /** theme + material + launcherMode from the web-shell appearance config;
     *  locale from LocaleManager. Core stores a web theme (dark/light/auto);
     *  the launcher's four named themes (polar/glacier/ember/signal) live in the
     *  launcher, so we only echo a value here if it already names a launcher
     *  theme, otherwise "auto" (follow core) — never a fabricated mapping. */
    private static void sendAppearance(OutputStream out) throws Exception {
        JSONObject o = new JSONObject();
        try {
            JSONObject app = at.greenchili.surfmate.config.UnifiedConfigManager.getAppearance();

            // theme: accept a launcher theme name if one has been stored,
            // otherwise "auto".
            String theme = app.optString("theme", "auto");
            // modus: Hell/Dunkel wie die Panoptes-Weboberfläche (appearance.theme dark|light|auto,
            // Standard dark wie getAppearance()). Der Launcher zeichnet damit dieselben Tokens.
            // 0.1.38.7: das Hell/Dunkel für das Auto-Display (anzeige.thema dark|light) geht vor dem Web-Thema
            String modusQuelle = app.optString("theme", "dark");
            try {
                JSONObject an = at.greenchili.surfmate.config.UnifiedConfigManager.loadConfig().optJSONObject("anzeige");
                String at0 = an == null ? "" : an.optString("thema", "");
                if ("dark".equals(at0) || "light".equals(at0)) modusQuelle = at0;
            } catch (Throwable ignored) {
            }
            o.put("modus", modusPruefen(modusQuelle));
            if (!("polar".equals(theme) || "glacier".equals(theme)
                    || "ember".equals(theme) || "signal".equals(theme) || "auto".equals(theme))) {
                theme = "auto";
            }
            o.put("theme", theme);

            // locale: the persisted user pick, "auto", or (unset) → "auto".
            String locale;
            try {
                String raw = at.greenchili.surfmate.server.LocaleManager.getRaw();
                locale = (raw == null || raw.isEmpty()) ? "auto" : raw;
            } catch (Throwable t) {
                locale = "auto";
            }
            o.put("locale", locale);

            // material: crystal|smoke (glass blur/opacity), default crystal.
            String material = app.optString("material", "crystal");
            if (!("crystal".equals(material) || "smoke".equals(material))) material = "crystal";
            o.put("material", material);

            // launcherMode: whether the launcher HOME role is enabled. No core
            // side-effect tracks it; default false until the launcher sets it.
            o.put("launcherMode", app.optBoolean("launcherMode", false));
            o.put("startAnsicht", startAnsicht());
            o.put("hintergrund", buildHintergrund());
        } catch (Throwable t) {
            // Safe, spec-valid defaults on total failure.
            o = new JSONObject();
            o.put("theme", "auto");
            o.put("locale", "auto");
            o.put("material", "crystal");
            o.put("launcherMode", false);
            o.put("modus", "dark");
            o.put("startAnsicht", "panoptes");
            o.put("hintergrund", new JSONObject().put("bild", false).put("video", false));
        }
        HttpResponse.sendJson(out, o.toString());
    }

    // ==================== 0.1.37 WIDGETS / LAYOUT / HINTERGRUND ====================

    static final String HINTERGRUND_BILD_PFAD = "/api/launcher/v1/hintergrund/bild";
    static final String HINTERGRUND_VIDEO_PFAD = "/api/launcher/v1/hintergrund/video";
    /** Feste Dateinamen in der Dateiablage (Handy → Auto, dateien.html). Keine freien Pfade. */
    static final String[] HINTERGRUND_BILDER = {"launcher-hintergrund.jpg", "launcher-hintergrund.png"};
    static final String HINTERGRUND_VIDEO = "launcher-hintergrund.mp4";
    static final String[] START_ANSICHTEN = {"panoptes", "fahren", "fahrzeug", "kompakt", "cockpit"};

    /** anzeige.startAnsicht (Kern-Einstellung der Weboberfläche), nur bekannte Werte, sonst panoptes. */
    static String startAnsicht() {
        try {
            JSONObject a = at.greenchili.surfmate.config.UnifiedConfigManager.loadConfig().optJSONObject("anzeige");
            return startAnsichtPruefen(a == null ? null : a.optString("startAnsicht", null));
        } catch (Throwable t) {
            return "panoptes";
        }
    }

    static Object speedOrNull(double kmh) {
        if (Double.isNaN(kmh) || Double.isInfinite(kmh) || kmh < 0 || kmh > 400) return JSONObject.NULL;
        return Math.round(kmh);
    }

    static String modusPruefen(String roh) {
        if ("light".equals(roh) || "auto".equals(roh)) return roh;
        return "dark";
    }

    static String startAnsichtPruefen(String roh) {
        if (roh != null) for (String s : START_ANSICHTEN) if (s.equals(roh)) return s;
        return "panoptes";
    }

    /** anzeige.launcherVideo, Standard aus. */
    static boolean videoErlaubt() {
        try {
            JSONObject a = at.greenchili.surfmate.config.UnifiedConfigManager.loadConfig().optJSONObject("anzeige");
            return a != null && a.optBoolean("launcherVideo", false);
        } catch (Throwable t) {
            return false;
        }
    }

    /** Nur reguläre Dateien direkt im Ablageordner, keine Verknüpfungen, nicht leer. */
    static File ablageDatei(File ordner, String name) {
        if (ordner == null) return null;
        File f = new File(ordner, name);
        try {
            java.nio.file.Path p = f.toPath();
            if (!java.nio.file.Files.isRegularFile(p, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return null;
            if (f.length() <= 0) return null;
        } catch (Throwable t) {
            return null;
        }
        return f;
    }

    private static File ablageOrdner() {
        try {
            return new File(at.greenchili.surfmate.util.DaemonStorage.path("dateien"));
        } catch (Throwable t) {
            return null;
        }
    }

    static File hintergrundBild(File ordner) {
        for (String n : HINTERGRUND_BILDER) {
            File f = ablageDatei(ordner, n);
            if (f != null) return f;
        }
        return null;
    }

    /** {bild, video}: was der Launcher abrufen darf. Video nur mit Schalter UND Datei.
     *  Ob es läuft (nur in P), entscheidet zusätzlich der Launcher anhand von state.gear. */
    static JSONObject buildHintergrund() throws Exception {
        File ordner = ablageOrdner();
        return new JSONObject()
                .put("bild", hintergrundBild(ordner) != null)
                .put("video", videoErlaubt() && ablageDatei(ordner, HINTERGRUND_VIDEO) != null);
    }

    private static void sendHintergrund(OutputStream out, boolean video, String rangeHeader) throws Exception {
        File ordner = ablageOrdner();
        File f = video ? (videoErlaubt() ? ablageDatei(ordner, HINTERGRUND_VIDEO) : null) : hintergrundBild(ordner);
        if (f == null) {
            HttpResponse.sendJson(out, 404, "{\"ok\":false,\"error\":\"kein_hintergrund\"}");
            return;
        }
        String typ = video ? "video/mp4" : (f.getName().endsWith(".png") ? "image/png" : "image/jpeg");
        HttpResponse.sendMediaFileRanged(out, f, typ, rangeHeader);
    }

    /** Navi-Kachel: Stand von „Reicht es noch?“ (RangeWatchDienst), nur lesen und gekürzt. */
    static Object buildNavi() {
        try {
            return naviAus(at.greenchili.surfmate.reichweite.RangeWatchDienst.status());
        } catch (Throwable t) {
            return JSONObject.NULL;
        }
    }

    static Object naviAus(JSONObject s) throws Exception {
        if (s == null) return JSONObject.NULL;
        JSONObject o = new JSONObject();
        boolean aktiv = s.optBoolean("aktiv", false);
        o.put("aktiv", aktiv);
        o.put("grund", s.has("grund") ? s.optString("grund") : JSONObject.NULL);
        JSONObject n = s.optJSONObject("naechsterStopp");
        if (aktiv && n != null) {
            o.put("naechsterStopp", n.has("name") ? n.optString("name") : JSONObject.NULL);
            o.put("naechsterKm", n.has("km") ? (Object) n.optDouble("km") : JSONObject.NULL);
            o.put("istZiel", n.optBoolean("istZiel", false));
            o.put("eControl", n.optBoolean("eControl", false));   // Launcher zeigt „Datenquelle: E-Control“
        } else {
            o.put("naechsterStopp", JSONObject.NULL);
            o.put("naechsterKm", JSONObject.NULL);
            o.put("istZiel", false);
        }
        o.put("prognoseProzent", aktiv && s.has("prognoseProzent") ? (Object) s.optDouble("prognoseProzent") : JSONObject.NULL);
        return o;
    }

    /** Klima-Anzeige im Dock: NUR LESEN (Sollwert, Gebläsestufe, Innenraum). Gleiche Regeln wie
     *  VehicleControlApiHandler (Sollwert/Gebläse nur bei Zündung an). Bedienen bleibt in Panoptes. */
    static Object buildKlima() {
        try {
            at.greenchili.surfmate.byd.BydVehicleData vd =
                    at.greenchili.surfmate.byd.BydDataCollector.getInstance().getData();
            if (vd == null) return JSONObject.NULL;
            boolean an = false;
            try { an = at.greenchili.surfmate.monitor.AccMonitor.isAccOn(); } catch (Throwable ignored) {}
            int u = at.greenchili.surfmate.byd.BydVehicleData.UNAVAILABLE;
            JSONObject o = new JSONObject();
            // 0.1.38.5: Stufen-Modelle (Surf) stellen keine Grad ein – dann keine Gradzahl, sondern die Stufe 1..17
            boolean stufen = at.greenchili.surfmate.byd.KlimaStufe.stufenModell();
            // 0.1.38.6: weder Stufen- noch Grad-Modell bestätigt: keine Gradzahl, der Launcher zeigt „—“ und sperrt die Tasten
            String tempArt = at.greenchili.surfmate.byd.KlimaStufe.temperaturArt();
            o.put("tempArt", tempArt);
            int tempStufe = an && vd.acSetpointDriver != u ? at.greenchili.surfmate.byd.KlimaStufe.ausSdk(vd.acSetpointDriver) : -1;
            o.put("stufenModell", stufen);
            o.put("tempStufe", stufen && tempStufe > 0 ? (Object) tempStufe : JSONObject.NULL);
            o.put("sollC", at.greenchili.surfmate.byd.KlimaStufe.ART_GRAD.equals(tempArt) && an && vd.acSetpointDriver != u
                    ? (Object) VehicleControlApiHandler.climateSetpointToCelsius(vd.acSetpointDriver) : JSONObject.NULL);
            o.put("stufe", an && vd.acFanLevel != u ? (Object) vd.acFanLevel : JSONObject.NULL);
            o.put("innenC", vd.hasFreshCabinTemperature() && !Double.isNaN(vd.insideTempC)
                    ? (Object) round1(vd.insideTempC) : JSONObject.NULL);
            // 0.1.37 Stufe 4: läuft die Klimaanlage? (für den An/Aus-Knopf im Dock; gleiche Regel wie acOn)
            o.put("an", an && vd.acStartState != u ? (Object) (vd.acStartState == 1) : JSONObject.NULL);
            // 0.1.38.6 Komfort: nur was wirklich lesbar ist (sonst null, der Launcher zeigt dann keine Kachel)
            o.put("sitzFahrer", stufeOderNull(LauncherKlimaBefehl.sitzStufe(vd, true, 0)));
            o.put("sitzBeifahrer", stufeOderNull(LauncherKlimaBefehl.sitzStufe(vd, true, 1)));
            o.put("lueftungFahrer", stufeOderNull(LauncherKlimaBefehl.sitzStufe(vd, false, 0)));
            o.put("lueftungBeifahrer", stufeOderNull(LauncherKlimaBefehl.sitzStufe(vd, false, 1)));
            int lenkrad = LauncherKlimaBefehl.lenkradStand(vd);
            int umluft = LauncherKlimaBefehl.umluftStand(vd);
            o.put("lenkrad", lenkrad < 0 ? JSONObject.NULL : (Object) (lenkrad == 1));
            o.put("umluft", umluft < 0 ? JSONObject.NULL : (Object) (umluft == 1));
            // 0.1.38.7: letzter Fern-Start laut Befehl (läuft noch / beendet), nie ein Messwert des Autos
            JSONObject fern = at.greenchili.surfmate.byd.KlimaZustand.fernJson();
            o.put("fern", fern == null ? JSONObject.NULL : fern);
            if (o.isNull("sollC") && o.isNull("tempStufe") && o.isNull("stufe") && o.isNull("innenC")
                    && o.isNull("sitzFahrer") && o.isNull("sitzBeifahrer") && o.isNull("lenkrad") && o.isNull("umluft")
                    && o.isNull("fern")) return JSONObject.NULL;
            return o;
        } catch (Throwable t) {
            return JSONObject.NULL;
        }
    }

    private static Object stufeOderNull(int s) {
        return s < 0 ? JSONObject.NULL : (Object) s;
    }

    /** Wächter-Kachel: eingeschaltet, scharf, nimmt auf, Zustand. Nur lesen. */
    static Object buildWaechter() {
        try {
            return waechterAus(at.greenchili.surfmate.daemon.CameraDaemon.getSurveillanceStatus());
        } catch (Throwable t) {
            return JSONObject.NULL;
        }
    }

    static Object waechterAus(java.util.Map<String, Object> m) throws Exception {
        if (m == null) return JSONObject.NULL;
        JSONObject o = new JSONObject();
        // 0.1.43 (S2b): „an“ = eingeschaltet wie Chip und Startkarte (Feld gewollt = Einstellung); „enabled“ allein ist
        // bei Zündung an immer false und zeigte dann „aus“, obwohl der Wächter eingeschaltet ist
        Object en = m.get("enabled"), gw = m.get("gewollt");
        if (Boolean.TRUE.equals(en) || Boolean.TRUE.equals(gw)) o.put("an", true);
        else if (en instanceof Boolean || gw instanceof Boolean) o.put("an", false);
        else o.put("an", JSONObject.NULL);
        o.put("scharf", m.get("active") instanceof Boolean ? m.get("active") : JSONObject.NULL);
        o.put("aufnahme", m.get("recording") instanceof Boolean ? m.get("recording") : JSONObject.NULL);
        Object z = m.get("zustand");
        o.put("zustand", z == null ? JSONObject.NULL : String.valueOf(z));
        return o;
    }

    // ==================== HELPERS ====================

    /** Round to one decimal place. */
    private static double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }

    /** Find the selected model's manifest entry (bundled vs remote-cache, higher
     *  {@code version} wins — mirrors {@link ModelsApiHandler}'s private reader). */
    private static JSONObject findManifestModel(String modelId) {
        if (modelId == null || modelId.isEmpty()) return null;
        JSONObject manifest = readBestManifest();
        if (manifest == null) return null;
        JSONArray arr = manifest.optJSONArray("models");
        if (arr == null) return null;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject m = arr.optJSONObject(i);
            if (m != null && modelId.equals(m.optString("id"))) return m;
        }
        return null;
    }

    private static JSONObject readBestManifest() {
        JSONObject bundled = readManifestFile(new File(MANIFEST_BUNDLED_PATH));
        JSONObject cached = readManifestFile(new File(MANIFEST_REMOTE_CACHE));
        if (bundled == null) return cached;
        if (cached == null) return bundled;
        return cached.optInt("version", 0) > bundled.optInt("version", 0) ? cached : bundled;
    }

    private static JSONObject readManifestFile(File f) {
        if (f == null || !f.exists()) return null;
        try (FileInputStream fis = new FileInputStream(f)) {
            byte[] buf = new byte[(int) f.length()];
            int total = 0;
            while (total < buf.length) {
                int n = fis.read(buf, total, buf.length - total);
                if (n == -1) break;
                total += n;
            }
            JSONObject parsed = (JSONObject) new JSONTokener(new String(buf, 0, total, "UTF-8")).nextValue();
            if (parsed.optJSONArray("models") == null) return null;
            return parsed;
        } catch (Throwable t) {
            return null;
        }
    }

}
