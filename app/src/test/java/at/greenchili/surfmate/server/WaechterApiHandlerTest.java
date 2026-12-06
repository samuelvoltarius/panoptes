package at.greenchili.surfmate.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.auth.Kopplungen;
import at.greenchili.surfmate.recording.MomentMarke;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** P4 Wächter-API (VERTRAG_P4): Rechte je Weg, Warnung nur mit „einstellungen“, Pfade für Kopplungen richtig offen/zu. */
public class WaechterApiHandlerTest {

    static final class U implements WaechterApiHandler.Umgebung {
        final Set<String> rechte = new HashSet<>();
        final List<String> markiert = new ArrayList<>();
        final List<Map<String, Object>> gespeichert = new ArrayList<>();
        JSONObject surv = new JSONObject();
        boolean handyWeb;
        int stunden = -1;

        public JSONObject radar(int s) throws Exception {
            stunden = s;
            return new JSONObject().put("ok", true).put("geschaetzt", true).put("punkte", new org.json.JSONArray());
        }
        public MomentMarke.Ergebnis markieren(String quelle) {
            markiert.add(quelle);
            return null;
        }
        public JSONObject momente() throws Exception { return new JSONObject().put("ok", true).put("momente", new org.json.JSONArray()); }
        public boolean istHandy(String kid) { return kid != null && kid.startsWith("h"); }
        public boolean hatRecht(String kid, String recht) { return rechte.contains(recht); }
        public JSONObject surveillance() { return surv; }
        public boolean speichern(Map<String, Object> w) {
            gespeichert.add(w);
            try {
                for (Map.Entry<String, Object> e : w.entrySet()) surv.put(e.getKey(), e.getValue());
            } catch (Exception ignored) { }
            return true;
        }
        public void protokoll(String was, String ergebnis, String kid) { }
        public boolean handyWeb() { return handyWeb; }
        public String webKid() { return handyWeb ? "h1" : null; }
    }

    U u;
    WaechterApiHandler.Umgebung vorher;

    @Before
    public void auf() {
        vorher = WaechterApiHandler.umgebung;
        u = new U();
        WaechterApiHandler.umgebung = u;
    }

    @After
    public void ab() {
        WaechterApiHandler.umgebung = vorher;
    }

    static String text(ByteArrayOutputStream o) {
        return new String(o.toByteArray(), StandardCharsets.UTF_8);
    }

    @Test
    public void handyRadarBrauchtStandbildOderKamera() throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        assertTrue(WaechterApiHandler.handyRadar("GET", "/api/handy/v1/waechter/radar", o, "h1"));
        assertTrue(text(o).contains(" 403 ") && text(o).contains("nicht_erlaubt"));
        u.rechte.add(Kopplungen.RECHT_STANDBILD);
        o = new ByteArrayOutputStream();
        assertTrue(WaechterApiHandler.handyRadar("GET", "/api/handy/v1/waechter/radar?stunden=3", o, "h1"));
        assertTrue(text(o).contains("\"geschaetzt\":true"));
        assertEquals(3, u.stunden);
        u.rechte.clear();
        u.rechte.add(Kopplungen.RECHT_KAMERA);
        o = new ByteArrayOutputStream();
        WaechterApiHandler.handyRadar("GET", "/api/handy/v1/waechter/radar", o, "h1");
        assertEquals(24, u.stunden);
        o = new ByteArrayOutputStream();
        WaechterApiHandler.handyRadar("GET", "/api/handy/v1/waechter/radar", o, "c1");
        assertTrue("nur Handy", text(o).contains("nur_handy"));
        assertFalse(WaechterApiHandler.handyRadar("GET", "/api/handy/v1/waechter", new ByteArrayOutputStream(), "h1"));
    }

    @Test
    public void momentBrauchtStandbild() throws Exception {
        JSONObject r = WaechterApiHandler.handyAktion("moment_markieren", new JSONObject(), "h1");
        assertEquals("nicht_erlaubt", r.getString("fehler"));
        assertTrue(u.markiert.isEmpty());
        assertEquals("nicht_erlaubt", WaechterApiHandler.handyAktion("momente_stand", new JSONObject(), "h1").getString("fehler"));
    }

    @Test
    public void warnungStandFuerJedeKopplungSchaltenNurMitEinstellungen() throws Exception {
        JSONObject s = WaechterApiHandler.handyAktion("waechter_warnung_stand", new JSONObject(), "h1");
        assertTrue(s.getBoolean("ok"));
        assertFalse("ab Werk aus", s.getBoolean("an"));
        assertFalse(s.getBoolean("darf"));
        assertEquals("aus", s.getJSONArray("bedingungen").getString(0));
        JSONObject r = WaechterApiHandler.handyAktion("waechter_warnung", new JSONObject().put("an", true), "h1");
        assertEquals("nicht_erlaubt", r.getString("fehler"));
        assertTrue(u.gespeichert.isEmpty());
        u.rechte.add(Kopplungen.RECHT_EINSTELLUNGEN);
        r = WaechterApiHandler.handyAktion("waechter_warnung",
                new JSONObject().put("an", true).put("text", "  Hallo\n\tdu   da " + new String(new char[200]).replace('\0', 'x')), "h1");
        assertTrue(r.getBoolean("ok"));
        assertTrue(r.getBoolean("an"));
        String t = r.getString("text");
        assertTrue(t.startsWith("Hallo du da x"));
        assertTrue(t.length() <= WaechterApiHandler.TEXT_MAX);
        assertEquals(Boolean.TRUE, u.gespeichert.get(0).get("screenDeterrentEnabled"));
        assertEquals("werte", WaechterApiHandler.handyAktion("waechter_warnung", new JSONObject(), "h1").getString("fehler"));
    }

    @Test
    public void fremdeAktionGehtWeiter() throws Exception {
        assertNull(WaechterApiHandler.handyAktion("klima_an", new JSONObject(), "h1"));
    }

    @Test
    public void webSitzungDesHandysBrauchtStandbild() throws Exception {
        u.handyWeb = true;
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        assertTrue(WaechterApiHandler.handle("GET", "/api/waechter/radar", null, o));
        assertTrue(text(o).contains(" 403 "));
        u.handyWeb = false;
        o = new ByteArrayOutputStream();
        assertTrue(WaechterApiHandler.handle("GET", "/api/waechter/radar", null, o));
        assertTrue(text(o).contains("\"ok\":true"));
        assertFalse(WaechterApiHandler.handle("GET", "/api/waechter/standbild/x", null, new ByteArrayOutputStream()));
    }

    @Test
    public void kopplungenNurDerRadarLesepfad() {
        assertTrue(ExternGuard.handyErlaubt("GET", "/api/handy/v1/waechter/radar", "handy"));
        assertFalse(ExternGuard.handyErlaubt("POST", "/api/handy/v1/waechter/radar", "handy"));
        assertFalse(ExternGuard.handyErlaubt("GET", "/api/handy/v1/waechter/radar", "cockpit"));
        assertFalse("Web-Pfade bleiben für Kopplungen zu", ExternGuard.erlaubt("GET", "/api/waechter/radar"));
        assertFalse(ExternGuard.erlaubt("POST", "/api/waechter/moment"));
    }

    @Test
    public void verdrahtungUndFaehigkeiten() throws Exception {
        String h = new String(Files.readAllBytes(Paths.get(
                "src/main/java/at/greenchili/surfmate/server/HandyApiHandler.java")), StandardCharsets.UTF_8);
        assertTrue(h.contains("WaechterApiHandler.handyRadar(method, path, out, kopplungId)"));
        int a = h.indexOf("WaechterApiHandler.handyAktion(aktion, req, kid)");
        int recht = h.indexOf("String recht = WebSitzungRechte.fuerHandyAktion(aktion);");
        assertTrue("vor der allgemeinen Rechte-/Ratenlimit-Prüfung", a > 0 && a < recht);
        String s = new String(Files.readAllBytes(Paths.get(
                "src/main/java/at/greenchili/surfmate/server/SystemApiHandler.java")), StandardCharsets.UTF_8);
        assertTrue(s.contains("ha.put(\"momentMarkieren\", 1).put(\"waechterWarnung\", 1);"));
        assertTrue(s.contains("c.put(\"waechterRadar\", 1);"));
    }
}
