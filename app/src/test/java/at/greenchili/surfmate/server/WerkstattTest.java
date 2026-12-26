package at.greenchili.surfmate.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 0.1.43.55 Werkstattmodus: wer am Bildschirm was sieht, Ausweg für den Besitzer, stille Warnungen. */
public class WerkstattTest {

    private static final String J = "src/main/java/at/greenchili/surfmate/";
    private static final long H = 3_600_000L;

    @Rule
    public TemporaryFolder ordner = new TemporaryFolder();

    private long uhr = 1_800_000_000_000L, mono = 9_000_000L;
    private final List<String> gemeldet = new ArrayList<>();
    private int zuEnde;
    private int uid = 10_123;
    private IpcAufrufer.Quelle vorher;
    private WerkstattApiHandler.Recht rechtVorher;
    private File datei;

    private final Werkstatt.Umgebung umgebung = new Werkstatt.Umgebung() {
        @Override public long uhr() { return uhr; }
        @Override public long mono() { return mono; }
        @Override public void melden(String titel, String text) { gemeldet.add(titel + "|" + text); }
        @Override public void zuEnde() { zuEnde++; }
    };

    @Before
    public void auf() throws Exception {
        datei = new File(ordner.getRoot(), "werkstatt.json");
        Werkstatt.setzeFuerTest(new Werkstatt(datei, umgebung));
        vorher = IpcAufrufer.quelle;
        IpcAufrufer.quelle = new IpcAufrufer.Quelle() {
            @Override public int uid(int c, int s) { return uid; }
            @Override public boolean gehoertTailscaled(int c, int s) { return false; }
            @Override public int appUid(boolean neu) { return 10_123; }
            @Override public boolean notschalter() { return false; }
        };
        rechtVorher = WerkstattApiHandler.recht;
        WerkstattApiHandler.recht = () -> true;
    }

    @After
    public void ab() {
        IpcAufrufer.quelle = vorher;
        WerkstattApiHandler.recht = rechtVorher;
        WerkstattGuard.setzeFuerTest(null, null);
        Werkstatt.setzeFuerTest(null);
    }

    private static InetSocketAddress von(String ip) throws Exception {
        return new InetSocketAddress(InetAddress.getByName(ip), 40_000);
    }

    private int frage(String methode, String pfad, String ip, boolean tunnel) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        boolean zu = WerkstattGuard.sperrt(methode, pfad, von(ip), InetAddress.getByName("192.0.2.7"), tunnel, false, o);
        if (zu) {
            String s = o.toString("UTF-8");
            assertTrue(s, s.startsWith("HTTP/1.1 423") && s.contains("\"grund\":\"werkstatt\""));
        }
        return zu ? 423 : 200;
    }

    private JSONObject api(String methode, String pfad, String rumpf) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        assertTrue(WerkstattApiHandler.handle(methode, "/api/werkstatt" + pfad, rumpf, o));
        String s = o.toString("UTF-8");
        return new JSONObject(s.substring(s.indexOf("\r\n\r\n") + 4)).put("status", Integer.parseInt(s.substring(9, 12)));
    }

    private void einschalten() throws Exception {
        assertTrue(api("POST", "/an", "{\"pin\":\"4711\",\"minuten\":480}").getBoolean("aktiv"));
    }

    // ---------------- Freigabeprüfung ----------------

    @Test
    public void ohneModusIstAllesWieBisher() throws Exception {
        assertEquals(200, frage("GET", "/api/trips", "127.0.0.1", false));
        assertEquals(200, frage("GET", "/video/a.mp4", "127.0.0.1", false));
        assertFalse(WerkstattGuard.versteckt());
    }

    @Test
    public void amBildschirmIstPrivatesZuUndBedienungOffen() throws Exception {
        einschalten();
        for (String p : new String[] {"/api/trips", "/api/trips/12/gps", "/api/recordings", "/api/events/x", "/video/a.mp4",
                "/thumb/a.jpg", "/api/gps", "/api/orte", "/api/orte/favoriten", "/api/navi/orte", "/api/navmap/status",
                "/api/roadsense/hazards", "/api/parking", "/parking/asset/x", "/api/einstellungen", "/api/settings/unified",
                "/api/kopplungen", "/api/kopplung/code", "/api/bruecke", "/api/telegram/status", "/api/zugang/code",
                "/api/bydcloud", "/api/backup/export", "/api/charging", "/api/notifications", "/api/genai/chat", "/ws/genai",
                "/ws/cabin-audio", "/api/launcher/v1/fahrt", "/api/launcher/v1/ziele", "/api/launcher/v1/history",
                "/api/surveillance/safe-locations", "/api/gibt-es-noch-nicht"}) {
            assertEquals(p, 423, frage("GET", p, "127.0.0.1", false));
        }
        for (String p : new String[] {"/", "/index.html", "/local/trips.html", "/shared/app-shell.js", "/i18n/de.json", "/status",
                "/ws", "/snapshot/1", "/api/vehicle/state", "/api/camping", "/api/tiermodus", "/api/stream", "/api/bs/status",
                "/api/camview/x", "/api/appupdate/status", "/api/fernansicht/stand", "/api/werkstatt", "/api/surveillance/status",
                "/api/launcher/v1/summary", "/api/launcher/v1/klima", "/api/tacho/auswahl", "/api/einstellungen/anzeige"}) {
            assertEquals(p, 200, frage("GET", p, "127.0.0.1", false));
        }
        for (String p : new String[] {"/api/vehicle/climate", "/api/appupdate/start", "/api/bs/enable", "/api/keymap/fire",
                "/api/surveillance/prepare-restart", "/api/surveillance/abort-restart", "/api/navi/fahrt"}) {
            assertEquals(p, 200, frage("POST", p, "127.0.0.1", false));
        }
        for (String p : new String[] {"/api/surveillance/config", "/api/surveillance/disable", "/api/recording/mode",
                "/api/surveillance/abschlepp-pause", "/api/performance/soh/reset", "/api/launcher/v1/layout"}) {
            assertEquals("ändern: " + p, 423, frage("POST", p, "127.0.0.1", false));
        }
    }

    @Test
    public void fernzugangUndEigeneDiensteBetrifftEsNie() throws Exception {
        einschalten();
        assertEquals("Heimnetz", 200, frage("GET", "/api/trips", "192.0.2.50", false));
        assertEquals("Tunnel oder Brücke", 200, frage("GET", "/api/trips", "127.0.0.1", true));
        uid = 2000;
        assertEquals("Tailscale, Telegram-Dienst", 200, frage("GET", "/api/trips", "127.0.0.1", false));
        uid = 1000;
        assertEquals(200, frage("GET", "/api/trips", "127.0.0.1", false));
        uid = 10_200;
        assertEquals("andere App am Gerät", 423, frage("GET", "/api/trips", "127.0.0.1", false));
        assertEquals("über die eigene Adresse des Autos", 423, frage("GET", "/api/trips", "192.0.2.7", false));
        uid = -1;
        assertEquals("unklar = zu", 423, frage("GET", "/api/trips", "127.0.0.1", false));
    }

    @Test
    public void pinOeffnetFuerZehnMinuten() throws Exception {
        einschalten();
        WerkstattGuard.setzeFuerTest(true, null);
        assertEquals("falsch", api("POST", "/entsperren", "{\"pin\":\"1111\"}").getString("grund"));
        JSONObject auf = api("POST", "/entsperren", "{\"pin\":\"4711\"}");
        assertFalse(auf.getBoolean("gesperrt"));
        assertEquals(600, auf.getInt("freiS"));
        assertEquals(200, frage("GET", "/api/trips", "127.0.0.1", false));
        mono += 10 * 60_000L;
        assertEquals(423, frage("GET", "/api/trips", "127.0.0.1", false));
        api("POST", "/entsperren", "{\"pin\":\"4711\"}");
        api("POST", "/sperren", "");
        assertEquals(423, frage("GET", "/api/trips", "127.0.0.1", false));
    }

    @Test
    public void launcherUebersichtOhneFahrtZielUndOrt() throws Exception {
        einschalten();
        frage("GET", "/api/launcher/v1/summary", "127.0.0.1", false);
        JSONObject s = new JSONObject().put("trip", 1).put("env", 1).put("navi", 1).put("naviApp", 1).put("klima", 1);
        WerkstattGuard.launcherKuerzen(s);
        assertTrue(s.isNull("trip") && s.isNull("env") && s.isNull("navi") && s.isNull("naviApp"));
        assertEquals(1, s.getInt("klima"));
        frage("GET", "/api/launcher/v1/summary", "192.0.2.50", false);
        s.put("trip", 1);
        WerkstattGuard.launcherKuerzen(s);
        assertEquals("aus der Ferne vollständig", 1, s.getInt("trip"));
    }

    /** Jeder Weg des Servers ist bewusst eingeordnet: offen, nur lesend offen oder hier als privat genannt. */
    @Test
    public void jederWegIstEingeordnet() throws Exception {
        Set<String> privat = new HashSet<>(Arrays.asList(("/api/abrp /api/action-groups /api/apk /api/apps /api/aufnahmen "
                + "/api/aufnahmen/behalten /api/aufnahmen/freigeben /api/automations /api/backup /api/bericht /api/ble "
                + "/api/ble/handys /api/bruecke /api/bydcloud /api/charging /api/cloud-uebergabe /api/communicate /api/community "
                + "/api/dateien /api/debug/adas /api/debug/autoservice /api/debug/bs-spike /api/debug/car-property "
                + "/api/debug/light /api/debug/seat /api/debug/telenav /api/dev-view /api/einstellungen /api/ereignisse "
                + "/api/events /api/genai /api/gewohnheiten /api/gps /api/ha/geraete /api/ha/v1 /api/handy/v1 /api/hotspot "
                + "/api/kopplung /api/kopplung/weiteres-geraet /api/kopplungen /api/laden /api/ladeplan /api/launcher "
                + "/api/models /api/mqtt /api/navi /api/navmap /api/notifications /api/notzugang /api/oem-dashcam /api/orte "
                + "/api/parking /api/planer /api/push /api/recordings /api/roadsense /api/rueckmeldung /api/settings /api/sitzung "
                + "/api/sprache /api/stopall /api/storage/external /api/support/paket /api/surveillance "
                + "/api/surveillance/safe-locations /api/system /api/tailscale/https /api/telegram /api/telenav "
                + "/api/test/blitzer /api/trips /api/uebernahme /api/wallbox /api/wireguard").split(" ")));
        Matcher m = Pattern.compile("path\\.(?:startsWith|equals)\\(\"(/api/[^\"]*)\"\\)").matcher(lies(J + "server/HttpServer.java"));
        Set<String> fehlt = new TreeSet<>();
        int n = 0;
        while (m.find()) {
            n++;
            String p = m.group(1).replaceAll("[/?]$", "");
            if (WerkstattGuard.privat("GET", p) != privat.contains(p)) fehlt.add(p);
        }
        assertTrue("Wege gefunden: " + n, n > 80);
        assertTrue("in WerkstattGuard oder hier einordnen: " + fehlt, fehlt.isEmpty());
    }

    // ---------------- schalten ----------------

    @Test
    public void beendenAmBildschirmNurMitPin() throws Exception {
        einschalten();
        WerkstattGuard.setzeFuerTest(true, null);
        assertEquals(403, api("POST", "/aus", "{\"bestaetigt\":true}").getInt("status"));
        assertTrue(Werkstatt.get().aktiv());
        assertFalse(api("POST", "/aus", "{\"pin\":\"4711\"}").getBoolean("aktiv"));
        assertEquals(1, zuEnde);
        WerkstattGuard.setzeFuerTest(null, null);
        einschalten();
        assertEquals("ohne Angabe gilt die strengere Regel", 403, api("POST", "/aus", "{\"bestaetigt\":true}").getInt("status"));
    }

    @Test
    public void vergessenePinBesitzerBeendetAusDerFerne() throws Exception {
        einschalten();
        WerkstattGuard.setzeFuerTest(false, null);
        assertEquals("erst fragen", 409, api("POST", "/aus", "{}").getInt("status"));
        WerkstattApiHandler.recht = () -> false;
        assertEquals("nicht der Besitzer", 403, api("POST", "/aus", "{\"bestaetigt\":true}").getInt("status"));
        assertEquals(403, api("POST", "/an", "{\"pin\":\"4711\",\"minuten\":480}").getInt("status"));
        assertTrue(api("GET", "", "").getBoolean("aktiv"));
        WerkstattApiHandler.recht = () -> true;
        assertFalse(api("POST", "/aus", "{\"bestaetigt\":true}").getBoolean("aktiv"));
    }

    @Test
    public void falscheEingabenSchaltenNichtsEin() throws Exception {
        assertEquals("pin_ungueltig", api("POST", "/an", "{\"pin\":\"1\",\"minuten\":480}").getString("grund"));
        assertEquals("dauer_ungueltig", api("POST", "/an", "{\"pin\":\"4711\"}").getString("grund"));
        assertEquals("dauer_ungueltig", api("POST", "/an", "{\"pin\":\"4711\",\"minuten\":99999999999}").getString("grund"));
        assertEquals(400, api("POST", "/an", "kaputt").getInt("status"));
        assertEquals(405, api("GET", "/an", "").getInt("status"));
        assertEquals(404, api("POST", "/anders", "{}").getInt("status"));
        assertFalse(Werkstatt.get().aktiv());
        assertTrue(gemeldet.isEmpty());
    }

    // ---------------- Ende, Neustart, Zusammenfassung ----------------

    @Test
    public void warnungenStillDanachEineZusammenfassung() throws Exception {
        Werkstatt w = Werkstatt.get();
        assertFalse("ohne Modus wird gemeldet", w.schluckt("vehicle.security.towed"));
        einschalten();
        gemeldet.clear();
        assertTrue(w.schluckt("vehicle.security.towed"));
        assertTrue(w.schluckt("vehicle.security.towed"));
        assertTrue(w.schluckt("surveillance.shock"));
        assertTrue(gemeldet.isEmpty());
        // Neustart des Dienstes mittendrin
        mono = 1_000;
        uhr += 2 * H;
        w = new Werkstatt(datei, umgebung);
        assertTrue(w.aktiv());
        uhr += 6 * H;
        mono += 6 * H;
        w.takt();
        w.takt();
        assertEquals("genau eine", 1, gemeldet.size());
        assertEquals(1, zuEnde);
        assertFalse("danach wird wieder gemeldet", w.schluckt("vehicle.security.towed"));
        assertFalse("auch nach dem nächsten Neustart aus", new Werkstatt(datei, umgebung).aktiv());
    }

    @Test
    public void ohneWarnungKommtTrotzdemBescheid() throws Exception {
        einschalten();
        assertEquals("Bescheid beim Einschalten", 1, gemeldet.size());
        uhr += 9 * H;
        assertFalse(Werkstatt.get().aktiv());
        assertEquals(2, gemeldet.size());
    }

    @Test
    public void kaputteDateiMachtDenWaechterNichtStumm() throws Exception {
        Files.write(datei.toPath(), "{kaputt".getBytes(StandardCharsets.UTF_8));
        assertFalse(new Werkstatt(datei, umgebung).aktiv());
    }

    // ---------------- Verdrahtung, Texte ----------------

    private static String lies(String rel) throws Exception {
        return new String(Files.readAllBytes(Paths.get(rel)), StandardCharsets.UTF_8);
    }

    @Test
    public void pruefungLiegtImServerVorDenHandlern() throws Exception {
        String s = lies(J + "server/HttpServer.java");
        int ws = s.indexOf("WerkstattGuard.sperrt(\"GET\", wsPathOnly"), http = s.indexOf("WerkstattGuard.sperrt(method, pathOnly");
        assertTrue(ws > 0 && ws < s.indexOf("RemoteDevViewWebSocketStream.handle("));
        assertTrue(http > s.indexOf("AuthMiddleware.checkAuth(path") && http < s.indexOf("else if (routeToHandlers("));
        int auto = s.indexOf("boolean isAutomationAllowed(");
        assertTrue(auto > 0);
        assertFalse("keine Automation", s.substring(auto, s.indexOf("\n    }", auto)).contains("werkstatt"));
        // 0.1.43.56: das Handy (Recht prüft der nächste Schritt), sonst keine Kopplung; Bildschirm auf/zu nur am Auto
        for (String[] w : new String[][]{{"GET", ""}, {"POST", "/an"}, {"POST", "/aus"}}) {
            assertFalse(w[1], ExternGuard.blocks(w[0], "/api/werkstatt" + w[1], "handy"));
            for (String art : new String[]{"cockpit", "homeassistant", "dienst", null}) {
                assertTrue(art + w[1], ExternGuard.blocks(w[0], "/api/werkstatt" + w[1], art));
            }
        }
        for (String p : new String[]{"/entsperren", "/sperren", "/neu", "/an/x"}) {
            assertTrue(p, ExternGuard.blocks("POST", "/api/werkstatt" + p, "handy"));
        }
        assertTrue("PC schreibt nicht", WebHandyGuard.pcBlocks("POST", "/api/werkstatt/aus"));
        assertTrue(lies(J + "surveillance/ShockMonitor.java").contains("Werkstatt.get().takt()"));
        assertTrue(lies(J + "surveillance/Warnungen.java").contains("Werkstatt.get().schluckt(kategorie)"));
        String gpu = lies(J + "surveillance/SurveillanceEngineGpu.java");
        assertTrue(gpu.contains("StossMeldung.still(stoppingStossMs"));
        assertTrue(lies(J + "navmap/RoadSenseMapActivity.kt").contains("WerkstattSperre.schliesseWennGesperrt(this)"));
    }

    @Test
    public void texteInAllenSprachen() throws Exception {
        String js = lies("src/main/assets/web/shared/werkstatt.js");
        for (String l : new String[] {"de", "en", "fr", "it", "nl"}) {
            JSONObject n = new JSONObject(lies("src/main/assets/server-i18n/" + l + ".json"));
            for (String k : new String[] {"an_titel", "an_text", "aus_titel", "aus_nichts", "aus_text", "aus_zeile", "pin_titel", "pin_text"}) {
                String t = n.getJSONObject("notifications").optString("werkstatt_" + k);
                assertTrue(l + ":" + k, t.length() > 0 && !t.contains("'"));
            }
            JSONObject reg = n.getJSONObject("notifications").getJSONObject("registry");
            for (String k : new String[] {"surveillance_shock", "vehicle_security_towed", "vehicle_security_unlocked",
                    "vehicle_security_left_open", "vehicle_security_foreign_drive", "display_werkstatt"}) {
                assertTrue(l + ":" + k, reg.getJSONObject(k).optString("label").length() > 0);
            }
            JSONObject d = new JSONObject(lies("src/main/assets/web/i18n/" + l + ".json")).getJSONObject("display");
            Matcher m = Pattern.compile("T\\('([a-z_]+)'").matcher(js);
            int z = 0;
            while (m.find()) {
                z++;
                assertTrue(l + ":" + m.group(1), d.optString(m.group(1)).length() > 0);
            }
            assertTrue(z > 20);
        }
    }
}
