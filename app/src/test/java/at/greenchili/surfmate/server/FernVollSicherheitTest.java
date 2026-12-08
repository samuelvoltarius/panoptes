package at.greenchili.surfmate.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.auth.FernVollzugriff;
import at.greenchili.surfmate.auth.Kopplungen;
import at.greenchili.surfmate.auth.WebSitzung;
import at.greenchili.surfmate.testutil.Quelltext;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Paths;

/**
 * Fern-Vollzugriff (07.12.2026): Sicherheitsgrenzen je neuer Freigabe. Vollzugriff ist nie „direkt am Auto“, kann
 * sich nicht selbst verlängern oder den Bestätigungsweg übernehmen, Kopplungen und Web-Sitzungen bleiben wie bisher.
 */
public class FernVollSicherheitTest {

    @After
    public void aufraeumen() {
        AuthMiddleware.setRequestScopeForTest(null);
        AuthMiddleware.setRequestKopplungForTest(null);
        AuthMiddleware.setRequestSidForTest(null);
        AuthMiddleware.setRequestPeerForTest(null);
        FernVollzugriff.setzenFuerTest(null);
        BesitzerSignatur.fehlLeeren();
    }

    private static FernVollzugriff fv() {
        return new FernVollzugriff(new FernVollzugriff.Speicher() {
            JSONObject s;

            public JSONObject lade() {
                return s;
            }

            public boolean speichere(JSONObject x) {
                s = x;
                return true;
            }
        });
    }

    private static Kopplungen kopplungen() {
        return new Kopplungen(new Kopplungen.Speicher() {
            JSONArray a = new JSONArray();

            public JSONArray lade() {
                return a;
            }

            public boolean speichere(JSONArray g) {
                a = g;
                return true;
            }
        });
    }

    @Test
    public void vollzugriffIstNieDirektAmAuto() throws Exception {
        AuthMiddleware.RelayProbe original = AuthMiddleware.relayProbe;
        AuthMiddleware.AufruferProbe aufAlt = AuthMiddleware.aufruferProbe;
        AuthMiddleware.aufruferProbe = (aufC, aufS) -> true;   // Rundgang C-3: eigene App
        AuthMiddleware.relayProbe = (c, s) -> false;
        try {
            AuthMiddleware.setRequestPeerForTest(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 50000));
            AuthMiddleware.setRequestScopeForTest(null);
            assertTrue("Vergleich: Autobildschirm", AuthMiddleware.isDirektAmAuto());
            AuthMiddleware.setRequestScopeForTest(FernVollzugriff.SCOPE);
            AuthMiddleware.setRequestKopplungForTest("k1");
            AuthMiddleware.setRequestSidForTest("s1");
            assertTrue(AuthMiddleware.isFernVollRequest());
            assertFalse(AuthMiddleware.isDirektAmAuto());
            assertFalse(AuthMiddleware.isLoopbackAmAuto());
            assertFalse("kein Zugangscode-Login", AuthMiddleware.isVollerLoginOhneBindung());
            assertFalse("keine Web-Sitzung (WebHandyGuard greift nicht)", AuthMiddleware.isHandyWebRequest());
            assertFalse("keine Kopplung", AuthMiddleware.isExternRequest());
            assertNull(AuthMiddleware.requestKopplungsId());
            assertNull(AuthMiddleware.requestWebKopplungsId());
            assertEquals("k1", AuthMiddleware.requestFernVollKopplungsId());
            assertEquals("s1", AuthMiddleware.requestFernVollSid());
        } finally {
            AuthMiddleware.relayProbe = original;
            AuthMiddleware.aufruferProbe = aufAlt;
        }
    }

    @Test
    public void sperrlisteGegenSelbstVerlaengerungUndBestaetigungsweg() {
        String[] zu = {"/api/backup/export", "/api/backup/import", "/api/backup/import/preview",
                "/api/telegram/token", "/api/telegram/owner", "/api/telegram/owner/clear", "/api/telegram/clear",
                "/api/telegram/pin", "/api/telegram-anmeldung/0123456789abcdef/erlauben",
                "/api/telegram-anmeldung/0123456789abcdef/zahl/42", "/api/cloud-uebergabe/x",
                "/api/kopplung/weiteres-geraet/y", "/api/x/../backup/export"};
        for (String p : zu) assertTrue(p, FernVollGuard.blocks("POST", p, null));
        for (String a : new String[]{"auth", "kopplungen", "telegram", "fernvoll", "Fernvoll", "nativeShell", ""}) {
            assertTrue(a, FernVollGuard.blocks("POST", "/api/settings/unified", "{\"section\":\"" + a + "\",\"data\":{}}"));
        }
        assertTrue("kaputter Rumpf", FernVollGuard.blocks("POST", "/api/settings/unified", "{kaputt"));
        // was der Besitzer aus der Ferne will: Updates, Netz, Kopplungen, Einrichtung, Tacho, Apps …
        String[] offen = {"/api/appupdate/installieren", "/api/update/x", "/api/tailscale/https", "/api/wireguard",
                "/api/notzugang/an", "/api/hotspot/enable", "/api/kopplung/code", "/api/kopplungen",
                "/api/einrichtung", "/api/tacho/eigen", "/api/display", "/api/apps/verwaltung", "/api/apk",
                "/api/telegram/status", "/api/vehicle/lock", "/api/fernvoll/schalter"};
        for (String p : offen) assertFalse(p, FernVollGuard.blocks("POST", p, "{}"));
        assertFalse(FernVollGuard.blocks("GET", "/api/settings/unified", null));
        assertFalse(FernVollGuard.blocks("POST", "/api/settings/unified", "{\"section\":\"recording\",\"data\":{}}"));
        assertFalse(FernVollGuard.blocks("POST", "/api/settings/unified", "{\"section\":\"update\",\"data\":{}}"));
    }

    private static FernVollzugriffApiHandler.Wer login() {
        return new FernVollzugriffApiHandler.Wer(true, false, false, null);
    }

    private static FernVollzugriffApiHandler.Wer voll(String sid) {
        return new FernVollzugriffApiHandler.Wer(false, true, false, sid);
    }

    private static FernVollzugriffApiHandler.Wer web() {
        return new FernVollzugriffApiHandler.Wer(false, false, true, null);
    }

    private static FernVollzugriffApiHandler.Antwort post(String p, String body, FernVollzugriffApiHandler.Wer wer,
                                                          FernVollzugriff f, Kopplungen k) throws Exception {
        return FernVollzugriffApiHandler.bearbeite("POST", FernVollzugriffApiHandler.PRAEFIX + p, new JSONObject(body),
                wer, f, k, true, 10L);
    }

    private static FernVollzugriffApiHandler.Wer display(boolean imStand) {
        FernVollzugriffApiHandler.Wer w = login();
        w.amAuto = true;
        w.imStand = imStand;
        return w;
    }

    /** 0.1.43.36 Einmal-Frage: nur direkt am Autobildschirm und im Stand – nie aus der Ferne, nie während der Fahrt. */
    @Test
    public void einmalFrageNurAmAutoUndImStand() throws Exception {
        FernVollzugriff f = fv();
        Kopplungen k = kopplungen();
        java.util.function.Function<FernVollzugriffApiHandler.Wer, Boolean> zeigen = w -> {
            try {
                return FernVollzugriffApiHandler.bearbeite("GET", "/api/fernvoll/frage", new JSONObject(), w, f, k, true, 10L)
                        .json.getBoolean("zeigen");
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        };
        assertTrue(zeigen.apply(display(true)));
        assertFalse("während der Fahrt nicht", zeigen.apply(display(false)));
        assertFalse("Login aus der Ferne nicht", zeigen.apply(login()));
        assertFalse(zeigen.apply(web()));
        assertFalse(zeigen.apply(voll("x")));

        // Antworten: nur am Auto und im Stand
        for (FernVollzugriffApiHandler.Wer w : new FernVollzugriffApiHandler.Wer[]{login(), web(), voll("x")}) {
            assertEquals(403, post("frage", "{\"ja\":true}", w, f, k).code);
        }
        assertEquals(409, post("frage", "{\"ja\":true}", display(false), f, k).code);
        assertFalse("nichts eingeschaltet", f.schalter());

        assertEquals(200, post("frage", "{\"ja\":false}", display(true), f, k).code);
        assertFalse(f.schalter());
        assertFalse("später: erst in 7 Tagen wieder", zeigen.apply(display(true)));

        FernVollzugriff g = fv();
        FernVollzugriffApiHandler.Antwort a = FernVollzugriffApiHandler.bearbeite("POST", "/api/fernvoll/frage",
                new JSONObject("{\"ja\":true}"), display(true), g, k, true, 10L);
        assertEquals(200, a.code);
        assertTrue(a.json.getBoolean("schalter"));
        assertTrue(g.schalter());
    }

    @Test
    public void standOhneSperreFeld() throws Exception {
        FernVollzugriff f = fv();
        JSONObject st = FernVollzugriffApiHandler.bearbeite("GET", "/api/fernvoll/stand", new JSONObject(), web(), f,
                kopplungen(), true, 10L).json;
        assertFalse(st.has("gesperrtBis"));
    }

    @Test
    public void schalterEinNurAmAutoOderMitZugangscode() throws Exception {
        FernVollzugriff f = fv();
        Kopplungen k = kopplungen();
        assertEquals(403, post("schalter", "{\"an\":true}", web(), f, k).code);
        assertFalse(f.schalter());
        // auch eine (alte) Vollzugriff-Sitzung kann ihn nicht wieder einschalten
        assertEquals(403, post("schalter", "{\"an\":true}", voll("s"), f, k).code);
        assertFalse(f.schalter());
        assertEquals(200, post("schalter", "{\"an\":true}", login(), f, k).code);
        assertTrue(f.schalter());
        String kid = k.anlegen("Telegram", Kopplungen.ART_WEB, 1L);
        String sid = f.anlegen(kid, FernVollzugriff.WEG_TELEGRAM, 2L);
        // Web-Sitzung darf weder ausschalten noch widerrufen
        assertEquals(403, post("schalter", "{\"an\":false}", web(), f, k).code);
        assertEquals(403, post("widerrufen", "{\"alle\":true}", web(), f, k).code);
        assertTrue(f.pruefe(sid, kid, 3L));
        // Vollzugriff darf sich selbst und alle beenden
        assertEquals(200, post("schalter", "{\"an\":false}", voll(sid), f, k).code);
        assertFalse(f.schalter());
        assertFalse(f.pruefe(sid, kid, 4L));
    }

    @Test
    public void standUndWiderrufUndAbmelden() throws Exception {
        FernVollzugriff f = fv();
        Kopplungen k = kopplungen();
        f.schalterSetzen(true, 1L);
        String k1 = k.anlegen("Telegram", Kopplungen.ART_WEB, 1L);
        String k2 = k.anlegen("Telegram 2", Kopplungen.ART_WEB, 1L);
        String s1 = f.anlegen(k1, FernVollzugriff.WEG_TELEGRAM, 2L);
        String s2 = f.anlegen(k2, FernVollzugriff.WEG_TELEGRAM, 2L);

        JSONObject stWeb = FernVollzugriffApiHandler.bearbeite("GET", "/api/fernvoll/stand", new JSONObject(), web(), f, k,
                true, 3L).json;
        assertTrue(stWeb.getBoolean("anfragbar"));
        assertFalse("Web-Sitzung sieht keine Sitzungsliste", stWeb.has("sitzungen"));
        JSONObject stVoll = FernVollzugriffApiHandler.bearbeite("GET", "/api/fernvoll/stand", new JSONObject(), voll(s1),
                f, k, true, 3L).json;
        assertEquals(2, stVoll.getJSONArray("sitzungen").length());
        assertEquals("telegram", stVoll.getJSONObject("ich").getString("weg"));
        assertFalse(stVoll.getBoolean("darfEinschalten"));

        assertEquals(200, post("widerrufen", "{\"sid\":\"" + s2 + "\"}", voll(s1), f, k).code);
        assertFalse(f.pruefe(s2, k2, 4L));
        assertEquals(404, post("widerrufen", "{\"sid\":\"gibtsnicht\"}", login(), f, k).code);

        FernVollzugriffApiHandler.Antwort ab = post("abmelden", "{}", voll(s1), f, k);
        assertEquals(200, ab.code);
        assertTrue("Cookie wird gelöscht", ab.cookieLoeschen);
        assertFalse(f.pruefe(s1, k1, 5L));
        assertEquals(400, post("abmelden", "{}", web(), f, k).code);
    }

    @Test
    public void kopplungenBleibenAusgesperrt() {
        for (String art : new String[]{"handy", "cockpit", "homeassistant", "pc", "dienst", null}) {
            for (String p : new String[]{"/api/fernvoll/stand", "/api/fernvoll/schalter", "/api/fernvoll/widerrufen"}) {
                assertTrue(art + " " + p, ExternGuard.blocks("GET", p, art));
                assertTrue(art + " " + p, ExternGuard.blocks("POST", p, art));
            }
        }
    }

    @Test
    public void webSitzungKannAbschnittNichtSchreiben() {
        assertTrue(WebHandyGuard.blocksEinstellungsAbschnitt("POST", "/api/settings/unified",
                "{\"section\":\"fernvoll\",\"data\":{\"schalter\":true}}"));
        boolean drin = false;
        for (String a : WebHandyGuard.GEHEIME_ABSCHNITTE) if (a.equals(FernVollzugriff.ABSCHNITT)) drin = true;
        assertTrue(drin);
    }

    @Test
    public void besitzerHandyNurMitSignaturUndSchalter() throws Exception {
        Kopplungen k = kopplungen();
        FernVollzugriff f = fv();
        FernVollzugriff.setzenFuerTest(f);
        long t = 1_000_000L;
        String besitzer = k.anlegen("Mein Handy", Kopplungen.ART_HANDY, t, true);
        String fremd = k.anlegen("Fremd", Kopplungen.ART_HANDY, t, false);
        JSONObject req = new JSONObject().put("voll", true);
        // Schlüssel im Koppel-Fenster hinterlegen (bestätigt)
        BesitzerSignaturHilfe.paar(k, besitzer);
        BesitzerSignaturHilfe.paar(k, fremd);

        assertEquals("nicht_besitzer", HandyApiHandler.vollzugriffGrund(k, fremd, req, t + 10));
        assertEquals("Schalter ab Werk aus", "vollzugriff_aus", HandyApiHandler.vollzugriffGrund(k, besitzer, req, t + 10));
        f.schalterSetzen(true, t);
        assertEquals(BesitzerSignatur.GRUND_NOETIG, HandyApiHandler.vollzugriffGrund(k, besitzer, req, t + 10));
        // Signatur für einen anderen Zweck gilt nicht
        JSONObject fremdZweck = BesitzerSignaturHilfe.signiert(k, besitzer, BesitzerApiHandler.ABGEBEN, req, t + 20);
        assertNotNull(HandyApiHandler.vollzugriffGrund(k, besitzer, fremdZweck, t + 20));
        JSONObject ok = BesitzerSignaturHilfe.signiert(k, besitzer, BesitzerSignatur.PFAD_WEBVOLL, req, t + 30);
        assertNull(HandyApiHandler.vollzugriffGrund(k, besitzer, ok, t + 30));
        assertEquals("besitzer.webvoll:voll=1", BesitzerSignatur.zweck(BesitzerSignatur.PFAD_WEBVOLL, req));
    }

    @Test
    public void erneuernMachtAusWebSitzungKeinenVollenLogin() throws Exception {
        // Lücke bis 0.1.43.34: /api/sitzung/erneuern stellte einer Web-Sitzung einen JWT ohne scope aus.
        String q = Quelltext.normal(Quelltext.lies(Paths.get(
                "src/main/java/at/greenchili/surfmate/server/EinstellungenApiHandler.java")));
        int i = q.indexOf("pathOnly.equals(\"/api/sitzung/erneuern\")");
        assertTrue(i > 0);
        String block = q.substring(i, q.indexOf("return true;", i));
        int web = block.indexOf("isHandyWebRequest()");
        int voll = block.indexOf("isFernVollRequest()");
        int frei = block.indexOf("AuthManager.generateJwt();");
        assertTrue("Web-Sitzung eigener Zweig", web > 0 && block.indexOf("WebSitzung.SCOPE", web) > web);
        assertTrue("Vollzugriff eigener Zweig mit sid", voll > 0 && block.indexOf("requestFernVollSid()", voll) > voll);
        assertTrue("voller JWT nur im letzten Zweig", frei > web && frei > voll);
    }

    @Test
    public void webSitzungsCodeTraegtVollNurWennVerlangt() {
        WebSitzung w = new WebSitzung();
        String c1 = w.erzeugen("k1", 1L);
        String c2 = w.erzeugen("k1", 1L, true);
        assertEquals("web", w.einloesenMitArt(c1, 2L)[1]);
        assertEquals("voll", w.einloesenMitArt(c2, 2L)[1]);
        assertNull("einmal", w.einloesenMitArt(c2, 3L));
    }

    /** Telegram /vollzugriff (IPC FERNVOLL): Stand, alle beenden (Schalter bleibt), aus (Schalter AUS) – nie an. */
    @Test
    public void telegramBefehlBeendetUndSchaltetAusNieAn() throws Exception {
        FernVollzugriff f = fv();
        Kopplungen k = kopplungen();
        f.schalterSetzen(true, 1L);
        String k1 = k.anlegen("Telegram", Kopplungen.ART_WEB, 1L);
        String k2 = k.anlegen("Telegram 2", Kopplungen.ART_WEB, 1L);
        String s1 = f.anlegen(k1, FernVollzugriff.WEG_TELEGRAM, 2L);
        String s2 = f.anlegen(k2, FernVollzugriff.WEG_TELEGRAM, 2L);

        JSONObject st = FernVollzugriffApiHandler.telegram("status", f, k, 3L);
        assertTrue(st.getBoolean("success"));
        assertTrue(st.getBoolean("schalter"));
        assertEquals(2, st.getJSONArray("sitzungen").length());
        assertFalse("keine sid nach Telegram", st.toString().contains(s1));
        assertTrue(f.pruefe(s1, k1, 4L));

        JSONObject be = FernVollzugriffApiHandler.telegram("beenden", f, k, 5L);
        assertEquals(2, be.getInt("beendet"));
        assertTrue("Schalter bleibt an", be.getBoolean("schalter"));
        assertFalse(f.pruefe(s1, k1, 6L));
        assertFalse(f.pruefe(s2, k2, 6L));

        String s3 = f.anlegen(k1, FernVollzugriff.WEG_TELEGRAM, 7L);
        JSONObject aus = FernVollzugriffApiHandler.telegram("aus", f, k, 8L);
        assertEquals(1, aus.getInt("beendet"));
        assertFalse(aus.getBoolean("schalter"));
        assertFalse(f.schalter());
        assertFalse(f.pruefe(s3, k1, 9L));
        assertNull("aus: keine neue Sitzung", f.anlegen(k1, FernVollzugriff.WEG_TELEGRAM, 10L));

        // „an“ oder Unbekanntes ist nur Stand – schaltet nie ein
        for (String a : new String[]{"an", "on", "ein", "schalter_an", ""}) {
            JSONObject r = FernVollzugriffApiHandler.telegram(a, f, k, 11L);
            assertEquals("status", r.getString("aktion"));
            assertFalse(a, f.schalter());
        }
    }

    @Test
    public void telegramBefehlNurUeberIpcDesKerns() throws Exception {
        String ipc = Quelltext.normal(Quelltext.lies(Paths.get(
                "src/main/java/at/greenchili/surfmate/server/SurveillanceIpcServer.java")));
        int i = ipc.indexOf("case \"FERNVOLL\"");
        assertTrue(i > 0);
        String block = ipc.substring(i, ipc.indexOf("break;", i));
        assertTrue(block.contains("FernVollzugriffApiHandler.telegram("));
        assertFalse("nie einschalten", block.contains("schalterSetzen(true"));
    }

    /** Handy-App erkennt am Flag fernvoll.v in /api/system/capabilities, dass das Auto den Vollzugriff kann. */
    @Test
    public void capabilityFlagFuerDieHandyApp() throws Exception {
        String q = Quelltext.normal(Quelltext.lies(Paths.get(
                "src/main/java/at/greenchili/surfmate/server/SystemApiHandler.java")));
        assertTrue(q.contains("c.put(\"fernvoll\", new JSONObject().put(\"v\", 1)"));
        assertTrue("capabilities dürfen Kopplungen lesen", ExternGuard.LESEN.contains("/api/system/capabilities"));
        assertTrue(BesitzerSignatur.pflicht(BesitzerSignatur.PFAD_WEBVOLL, new JSONObject()));
        assertEquals("besitzer.webvoll:voll=1", BesitzerSignatur.zweck(BesitzerSignatur.PFAD_WEBVOLL, new JSONObject()));
    }
}
