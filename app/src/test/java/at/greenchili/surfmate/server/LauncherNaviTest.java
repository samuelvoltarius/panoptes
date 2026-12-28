package at.greenchili.surfmate.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/** 0.1.43.64 Navigieren im Launcher, Kern-Seite. Erfundene Punkte im Nichts (49,9 / 0,1). */
public class LauncherNaviTest {
    private static final long T = 1_800_000_000_000L;

    private static final class Fake implements LauncherNavi.Welt {
        Object[] antwort = {200, "{}"};
        double[] pos = {49.9000012, 0.1000012};
        Double kmh = 0.0;
        boolean verbunden = true, route, weg;
        final List<String> anfragen = new ArrayList<>(), befehle = new ArrayList<>();
        String kennung;
        @Override public Object[] planer(String op, JSONObject k) { anfragen.add(op + k); return antwort; }
        @Override public double[] position() { return pos; }
        @Override public Double ladestand() { return 62.4; }
        @Override public Double tempo(long jetzt) { return kmh; }
        @Override public boolean planerVerbunden() { return verbunden; }
        @Override public void dienst(String aktion, String k) { befehle.add(aktion); kennung = k; }
        @Override public boolean routeAktiv() { return route; }
        @Override public void angekommenWeg() { weg = true; }
    }

    private LauncherNavi.Welt echt;
    private Fake w;

    @Before public void auf() { echt = LauncherNavi.welt; w = new Fake(); LauncherNavi.welt = w; LauncherNavi.leerenFuerTest(); }
    @After public void zu() { LauncherNavi.welt = echt; LauncherNavi.leerenFuerTest(); }

    private static JSONObject ruf(String teil, String body, int code, long t) throws Exception {
        Object[] r = LauncherNavi.ausfuehren(teil, body, t);
        assertEquals(teil + " " + r[1], code, (int) r[0]);
        return (JSONObject) r[1];
    }

    private static final String ZIEL = "{\"ziel\":{\"name\":\"Beispielort\",\"lat\":49.95,\"lon\":0.2}}";

    private static String plan(int stopps) throws Exception {
        JSONArray a = new JSONArray();
        for (int i = stopps; i > 0; i--) a.put(new JSONObject().put("saeule", new JSONObject().put("name", "Säule " + i).put("lat", 49.9 + i * 0.001).put("lon", 0.1)
                .put("kw", 150).put("km_auf_route", i * 100)).put("soc_vorher", 14.2).put("soc_nachher", 60).put("ladedauer_min", 20));
        return new JSONObject().put("route", new JSONObject().put("km", 700.4).put("minuten", 400)).put("soc_ankunft", 18.6).put("plan_id", "p1").put("stopps", a).toString();
    }

    @Test public void sucheNurImStand() throws Exception {
        w.antwort = new Object[]{200, "{\"orte\":[{\"kurz\":\"Beispielort\",\"name\":\"Beispielort, Nirgendwo\",\"lat\":49.95,\"lon\":0.2},{\"name\":\"kaputt\"}]}"};
        w.kmh = 30.0;
        assertEquals("fahrt", ruf("suche", "{\"q\":\"Beispiel\"}", 409, T).getString("grund"));
        assertTrue("während der Fahrt geht nichts hinaus", w.anfragen.isEmpty());
        w.kmh = 0.0;
        ruf("suche", "{\"q\":\"Be\"}", 400, T);
        JSONArray o = ruf("suche", "{\"q\":\"Beispiel\"}", 200, T).getJSONArray("orte");
        assertEquals(1, o.length());
        assertEquals("Beispielort", o.getJSONObject(0).getString("name"));
        assertEquals("Beispielort, Nirgendwo", o.getJSONObject(0).getString("zusatz"));
    }

    @Test public void vorschauOhneKoordinatenUndLadezeitInDerDauer() throws Exception {
        w.antwort = new Object[]{200, plan(2)};
        JSONObject p = ruf("plan", ZIEL, 200, T);
        assertEquals(700.4, p.getDouble("km"), 0.01);
        assertEquals("Fahrzeit und Ladezeit", 440, p.getDouble("min"), 0.01);
        assertEquals(40, p.getInt("lade_min"));
        assertEquals("Säule 1", p.getJSONArray("stopps").getJSONObject(0).getString("name"));
        assertFalse("keine Lage der Säulen", p.toString().contains("lat"));
        assertTrue("Start gerundet, Ladestand vom Auto", w.anfragen.get(0).contains("\"_soc_jetzt\":62") && !w.anfragen.get(0).contains("49.9000012"));
    }

    @Test public void akkuReichtNichtWirdGesagt() throws Exception {
        JSONObject d = new JSONObject(plan(1));
        assertTrue(LauncherNavi.vorschau(d.put("nicht_fahrbar", JSONObject.NULL)).getBoolean("fahrbar"));
        JSONObject v = LauncherNavi.vorschau(d.put("nicht_fahrbar", new JSONObject().put("text", "Beispiel")));
        assertFalse(v.getBoolean("fahrbar")); assertTrue("keine Zahl, die nicht stimmt", v.isNull("akku_an"));
    }

    @Test public void ladestoppsWerdenZwischenzieleHoechstensFuenf() throws Exception {
        w.antwort = new Object[]{200, plan(7)};
        JSONObject p = ruf("plan", ZIEL, 200, T);
        assertEquals(5, p.getInt("gefuehrt")); assertEquals(7, p.getJSONArray("stopps").length());
        ruf("start", "{\"nr\":\"" + p.getString("nr") + "\"}", 200, T + 1000);
        assertEquals("START", w.befehle.get(0));
        assertTrue(w.kennung.matches("[0-9a-f]{32}"));
        String roh = LauncherNavi.auftragAbholen(w.kennung, T + 2000);
        JSONArray e = new JSONObject(roh).getJSONArray("etappen");
        assertEquals(5, e.length());
        assertEquals("zwischenziel", e.getJSONObject(0).getString("art"));
        assertEquals("Säule 1", e.getJSONObject(0).getString("name"));
        assertNull("Kennung gilt genau einmal", LauncherNavi.auftragAbholen(w.kennung, T + 2000));
    }

    @Test public void kennungLaeuftAbUndFalscheZaehltNicht() throws Exception {
        ruf("start", ZIEL, 200, T);
        assertNull(LauncherNavi.auftragAbholen("0", T));
        assertNull(LauncherNavi.auftragAbholen(w.kennung, T + LauncherNavi.KENNUNG_GILT_MS + 1));
    }

    @Test public void startSagtWarumNicht() throws Exception {
        assertEquals("plan_alt", ruf("start", "{\"nr\":\"gibtesnicht\"}", 409, T).getString("grund"));
        w.verbunden = false;
        assertEquals("planer_verbinden", ruf("start", ZIEL, 409, T).getString("grund"));
        w.verbunden = true; w.pos = null;
        assertEquals("keine_position", ruf("start", ZIEL, 409, T).getString("grund"));
        assertEquals("keine_position", ruf("plan", ZIEL, 409, T).getString("grund"));
        assertEquals("ziel", ruf("start", "{\"ziel\":{\"lat\":0,\"lon\":0}}", 400, T).getString("grund"));
        assertTrue(w.befehle.isEmpty());
    }

    @Test public void planFehlerMitTextDesPlaners() throws Exception {
        w.antwort = new Object[]{400, "{\"fehler\":\"Bitte zuerst Auto wählen.\"}"};
        JSONObject p = ruf("plan", ZIEL, 502, T);
        assertEquals("kein_plan", p.getString("grund")); assertEquals("Bitte zuerst Auto wählen.", p.getString("text"));
    }

    @Test public void ratenlimit() throws Exception {
        for (int i = 0; i < 6; i++) ruf("start", ZIEL, 200, T + i);
        assertEquals("zu_oft", ruf("start", ZIEL, 429, T + 10).getString("grund"));
        ruf("start", ZIEL, 200, T + 61_000);
    }

    @Test public void verloreneMeldungIstKeinFehler() throws Exception {
        ruf("start", ZIEL, 200, T);
        w.route = true;
        assertEquals("laeuft", LauncherNavi.stand(T + LauncherNavi.START_MAX_MS + 1).getString("zustand"));
    }

    @Test public void standVonStartBisFehler() throws Exception {
        assertNull(LauncherNavi.stand(T)); assertFalse(LauncherNavi.aktiv());
        ruf("start", ZIEL, 200, T);
        assertEquals("startet", LauncherNavi.stand(T + 1000).getString("zustand")); assertTrue(LauncherNavi.aktiv());
        assertFalse("nur Kennwörter", LauncherNavi.melden(new JSONObject().put("zustand", "fehler").put("grund", "49.9, 0.1"), T));
        JSONObject s = LauncherNavi.stand(T + LauncherNavi.START_MAX_MS + 1);
        assertEquals("fehler", s.getString("zustand")); assertEquals("keine_antwort", s.getString("grund"));
        assertNull(LauncherNavi.stand(T + LauncherNavi.START_MAX_MS + LauncherNavi.FEHLER_ZEIGEN_MS + 2));
        assertTrue(LauncherNavi.melden(new JSONObject().put("zustand", "laeuft").put("zwischen", 2), T));
        assertEquals(2, LauncherNavi.stand(T).getInt("zwischen"));
        LauncherNavi.routeWeg(); assertNull(LauncherNavi.stand(T));
    }

    @Test public void beendenGehtImmer() throws Exception {
        ruf("start", ZIEL, 200, T);
        ruf("ende", "", 200, T);
        assertNull(LauncherNavi.stand(T)); assertTrue(w.weg);
        assertEquals("ENDE", w.befehle.get(1));
        ruf("unbekannt", "{}", 404, T);
        ruf("suche", "{kaputt", 400, T);
    }

    @Test public void befehlszeileOhneZielUndNurFuerDenDienst() {
        String z = String.join(" ", LauncherNavi.befehl("START", "00ff"));
        assertTrue(z.contains("/at.greenchili.surfmate.navmap.NaviDienst -a at.greenchili.surfmate.navi.START --es kennung 00ff"));
        assertFalse(String.join(" ", LauncherNavi.befehl("ENDE", null)).contains("--es"));
    }

    @Test public void httpAntwortZerlegen() {
        Object[] r = LauncherNavi.zerlege("HTTP/1.1 429 X\r\nA: b\r\n\r\n{\"a\":1}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertEquals(429, (int) r[0]); assertEquals("{\"a\":1}", r[1]);
        assertEquals(502, (int) LauncherNavi.zerlege(new byte[0])[0]);
    }

    @Test public void sperrlisten() {
        assertNotNull(DemoProfil.LESE_POSTS.get("/api/launcher/v1/navi/suche"));
        assertNotNull(DemoProfil.LESE_POSTS.get("/api/launcher/v1/navi/plan"));
        assertNull("Starten bleibt im Demo gesperrt", DemoProfil.LESE_POSTS.get("/api/launcher/v1/navi/start"));
    }

    @Test public void zieleMitOrtenOhneDoppelte() throws Exception {
        JSONArray o = new JSONArray();
        o.put(new JSONObject().put("name", "Zuhause").put("lat", 49.9).put("lon", 0.1).put("eigenschaften", new JSONArray().put("zuhause")));
        for (int i = 0; i < 20; i++) o.put(new JSONObject().put("name", "Ort " + i).put("lat", 49.8).put("lon", 0.1 + i * 0.01));
        JSONObject z = LauncherZiele.aus(o);
        assertEquals(LauncherZiele.MAX_ORTE, z.getJSONArray("orte").length());
        if (!z.isNull("zuhause")) assertFalse(z.getJSONArray("orte").toString().contains("Zuhause"));
    }
}
