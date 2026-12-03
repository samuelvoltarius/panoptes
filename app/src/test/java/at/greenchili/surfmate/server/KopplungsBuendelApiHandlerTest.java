package at.greenchili.surfmate.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.auth.KopplungsBuendel;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/** 0.1.43.28 „Alles verbinden“: wer anlegen und erlauben darf, Antworten ohne Cache, Einhängen im HttpServer. */
public class KopplungsBuendelApiHandlerTest {

    static final long T0 = 9_000_000L;

    static class Stub implements KopplungsBuendelApiHandler.Umgebung {
        boolean direkt, fremd, planer;
        final java.util.List<String> zugestellt = new java.util.ArrayList<>();
        KopplungsBuendel kb = new KopplungsBuendel();

        public boolean direktAmAuto() { return direkt; }
        public boolean fremd() { return fremd; }
        public long jetzt() { return T0; }
        public boolean planerVerbunden() { return planer; }
        public void planerZustellen(KopplungsBuendel kb, String ref, String code, String adresse) {
            zugestellt.add(code + "|" + adresse);
            kb.planerZugestellt(ref, "abgelegt");
        }
        public java.util.Map<String, Integer> vorhanden() { return java.util.Collections.singletonMap("homeassistant", 1); }
        public KopplungsBuendel buendel() { return kb; }
        public JSONObject bruecke(long bis) {
            try {
                return new JSONObject().put("brueckeEin", false).put("brueckeEinmalGrund", "aus");
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
    }

    @After
    public void zurueck() {
        KopplungsBuendelApiHandler.umgebung = new KopplungsBuendelApiHandler.Umgebung() { };
    }

    static Object[] ruf(Stub s, String method, String path, String body) throws Exception {
        KopplungsBuendelApiHandler.umgebung = s;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(KopplungsBuendelApiHandler.handle(method, path, body, out));
        String roh = new String(out.toByteArray(), StandardCharsets.UTF_8);
        int status = Integer.parseInt(roh.split(" ")[1]);
        String kopf = roh.substring(0, roh.indexOf("\r\n\r\n"));
        assertTrue("no-store: " + kopf, kopf.contains("no-store"));
        assertFalse("kein CORS", kopf.contains("Access-Control-Allow-Origin"));
        return new Object[] {status, new JSONObject(roh.substring(roh.indexOf("\r\n\r\n") + 4))};
    }

    @Test
    public void fremdePfadeGehenNichtDurch() throws Exception {
        assertFalse(KopplungsBuendelApiHandler.handle("GET", "/api/kopplung/code", "", new ByteArrayOutputStream()));
        assertFalse(KopplungsBuendelApiHandler.handle("GET", "/api/kopplung/buendelx", "", new ByteArrayOutputStream()));
    }

    @Test
    public void kopplungUndHandyWebBekommenNichts() throws Exception {
        Stub s = new Stub();
        s.fremd = true;
        s.direkt = false;
        for (String[] r : new String[][] {{"GET", "/api/kopplung/buendel/arten"}, {"POST", "/api/kopplung/buendel"},
                {"GET", "/api/kopplung/buendel/wartend"}}) {
            Object[] a = ruf(s, r[0], r[1], "{\"geraete\":{\"handy\":null}}");
            assertEquals(r[1], 403, a[0]);
        }
        assertTrue(s.kb.wartendes(T0) == null);
    }

    @Test
    public void amAutoSofortCodes() throws Exception {
        Stub s = new Stub();
        s.direkt = true;
        Object[] a = ruf(s, "POST", "/api/kopplung/buendel", "{\"geraete\":{\"handy\":null,\"cockpit\":[\"tacho\"]}}");
        assertEquals(200, a[0]);
        JSONObject r = (JSONObject) a[1];
        assertEquals("bereit", r.getString("status"));
        assertFalse(r.has("pruefzahl"));
        JSONObject c = r.getJSONObject("codes");
        assertTrue(c.getString("handy").matches("^[A-Z2-9]{8}$"));
        assertTrue(c.getString("cockpit").matches("^[A-Z2-9]{8}$"));
        assertEquals("aus", r.getString("brueckeEinmalGrund"));
    }

    @Test
    public void vomPcPruefzahlErlaubenNurAmAutoDannEinmalAbholen() throws Exception {
        Stub pc = new Stub();
        pc.direkt = false;
        JSONObject r = (JSONObject) ruf(pc, "POST", "/api/kopplung/buendel", "{\"geraete\":{\"homeassistant\":[]}}")[1];
        assertEquals("wartet", r.getString("status"));
        assertFalse(r.has("codes"));
        String ref = r.getString("ref");
        assertTrue(r.getString("pruefzahl").matches("^[0-9]{4}$"));
        // Login aus der Ferne darf nicht selbst erlauben
        Object[] nein = ruf(pc, "POST", "/api/kopplung/buendel/" + ref + "/erlauben", "");
        assertEquals(403, nein[0]);
        assertEquals("nur_am_auto", ((JSONObject) nein[1]).getString("error"));
        assertEquals("wartet", ((JSONObject) ruf(pc, "GET", "/api/kopplung/buendel/" + ref, "")[1]).getString("status"));
        // am Auto: wartendes Bündel sehen und erlauben
        Stub auto = new Stub();
        auto.direkt = true;
        auto.kb = pc.kb;   // im Daemon ist es eine Instanz
        JSONObject w = ((JSONObject) ruf(auto, "GET", "/api/kopplung/buendel/wartend", "")[1]).getJSONObject("buendel");
        assertEquals(ref, w.getString("ref"));
        assertFalse(w.has("codes"));
        assertEquals(200, ruf(auto, "POST", "/api/kopplung/buendel/" + ref + "/erlauben", "")[0]);
        assertEquals(409, ruf(auto, "POST", "/api/kopplung/buendel/" + ref + "/erlauben", "")[0]);
        JSONObject s1 = (JSONObject) ruf(pc, "GET", "/api/kopplung/buendel/" + ref, "")[1];
        assertNotNull(s1.optJSONObject("codes"));
        assertFalse(((JSONObject) ruf(pc, "GET", "/api/kopplung/buendel/" + ref, "")[1]).has("codes"));
    }

    @Test
    public void verboteneRechteUndKaputterRumpf() throws Exception {
        Stub s = new Stub();
        s.direkt = true;
        Object[] a = ruf(s, "POST", "/api/kopplung/buendel", "{\"geraete\":{\"handy\":[\"aufsperren\"]}}");
        assertEquals(400, a[0]);
        assertEquals("recht", ((JSONObject) a[1]).getString("error"));
        assertEquals(400, ruf(s, "POST", "/api/kopplung/buendel", "{kaputt")[0]);
        assertEquals("leer", ((JSONObject) ruf(s, "POST", "/api/kopplung/buendel", "{}")[1]).getString("error"));
    }

    @Test
    public void artenListeFuerDieKarte() throws Exception {
        Stub s = new Stub();
        s.direkt = false;
        JSONObject r = (JSONObject) ruf(s, "GET", "/api/kopplung/buendel/arten", "")[1];
        assertEquals(3, r.getJSONArray("arten").length());
        assertFalse(r.getBoolean("amAuto"));
        assertEquals("handy", r.getJSONArray("arten").getJSONObject(0).getString("art"));
        assertEquals(0, r.getJSONArray("arten").getJSONObject(0).getInt("vorhanden"));
        assertEquals("schon verbunden wird gemeldet", 1, r.getJSONArray("arten").getJSONObject(2).getInt("vorhanden"));
    }

    @Test
    public void cockpitUeberPlanerKontoNurMitKontoUndErstNachDerBestaetigung() throws Exception {
        Stub s = new Stub();
        s.direkt = true;
        String rumpf = "{\"geraete\":{\"cockpit\":[]},\"cockpitUeberPlaner\":true,\"adresse\":\"https://auto.example:8443\"}";
        Object[] ohne = ruf(s, "POST", "/api/kopplung/buendel", rumpf);
        assertEquals("ohne Planer-Konto kein Postfach", 409, ohne[0]);
        assertEquals("kein_planer_konto", ((JSONObject) ohne[1]).getString("error"));
        s.planer = true;
        assertTrue(((JSONObject) ruf(s, "GET", "/api/kopplung/buendel/arten", "")[1]).getBoolean("planerKonto"));
        JSONObject r = (JSONObject) ruf(s, "POST", "/api/kopplung/buendel", rumpf)[1];
        String code = r.getJSONObject("codes").getString("cockpit");
        assertEquals(java.util.Collections.singletonList(code + "|https://auto.example:8443"), s.zugestellt);
        assertEquals("abgelegt", ((JSONObject) ruf(s, "GET", "/api/kopplung/buendel/" + r.getString("ref"), "")[1]).getString("planer"));
        // vom PC: erst nach dem Erlauben am Auto, genau einmal; Adresse nur in Form http(s)://host[:port]
        Stub pc = new Stub();
        pc.planer = true;
        JSONObject w = (JSONObject) ruf(pc, "POST", "/api/kopplung/buendel",
                "{\"geraete\":{\"cockpit\":[]},\"cockpitUeberPlaner\":true,\"adresse\":\"javascript:alert(1)\"}")[1];
        assertTrue(pc.zugestellt.isEmpty());
        Stub auto = new Stub();
        auto.direkt = true;
        auto.kb = pc.kb;
        assertEquals(200, ruf(auto, "POST", "/api/kopplung/buendel/" + w.getString("ref") + "/erlauben", "")[0]);
        assertEquals(1, auto.zugestellt.size());
        assertTrue(auto.zugestellt.get(0).endsWith("|null"));
        ruf(pc, "GET", "/api/kopplung/buendel/" + w.getString("ref"), "");
        assertEquals("nie ein zweites Mal", 1, auto.zugestellt.size() + pc.zugestellt.size());
    }

    @Test
    public void abbrechenAuchVomPcUndDanachKeineCodes() throws Exception {
        Stub s = new Stub();
        s.direkt = true;
        JSONObject r = (JSONObject) ruf(s, "POST", "/api/kopplung/buendel", "{\"geraete\":{\"cockpit\":[]}}")[1];
        String code = r.getJSONObject("codes").getString("cockpit");
        s.direkt = false;   // Abbruch geht auch am PC mit Login
        assertEquals(200, ruf(s, "POST", "/api/kopplung/buendel/" + r.getString("ref") + "/abbrechen", "")[0]);
        assertEquals(409, ruf(s, "POST", "/api/kopplung/buendel/" + r.getString("ref") + "/abbrechen", "")[0]);
        assertEquals(null, s.kb.einloesen(code, T0));
        assertEquals(404, ruf(s, "POST", "/api/kopplung/buendel/b-0000000000000000/abbrechen", "")[0]);
    }

    @Test
    public void imHttpServerVorDemAllgemeinenKopplungsZweigUndOverlayKenntDenPfad() throws Exception {
        String hs = new String(Files.readAllBytes(Paths.get("src/main/java/at/greenchili/surfmate/server/HttpServer.java")), StandardCharsets.UTF_8);
        int b = hs.indexOf("KopplungsBuendelApiHandler.handle(");
        int e = hs.indexOf("EinstellungenApiHandler.handle(method, path, body, out)");
        assertTrue(b > 0 && b < e);
        String dienst = new String(Files.readAllBytes(Paths.get("src/main/java/at/greenchili/surfmate/overlay/MessageOverlayService.java")), StandardCharsets.UTF_8);
        assertTrue(dienst.contains("\"/api/kopplung/buendel/b-\" + ref"));
        // ExternGuard bleibt Erlaubnisliste: das Bündel steht dort nicht drin
        String eg = new String(Files.readAllBytes(Paths.get("src/main/java/at/greenchili/surfmate/server/ExternGuard.java")), StandardCharsets.UTF_8);
        assertFalse(eg.contains("buendel"));
        assertTrue(ExternGuard.blocks("POST", "/api/kopplung/buendel", "handy"));
        assertTrue(ExternGuard.blocks("GET", "/api/kopplung/buendel/arten", "cockpit"));
        assertTrue(ExternGuard.blocks("POST", "/api/kopplung/buendel/b-0123456789abcdef/erlauben", "homeassistant"));
    }
}
