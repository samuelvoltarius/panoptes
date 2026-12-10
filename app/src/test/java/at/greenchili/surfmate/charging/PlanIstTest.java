package at.greenchili.surfmate.charging;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.testutil.Quelltext;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.file.Paths;

/**
 * 0.1.43.44 „Geplant gegen tatsächlich“: angenommene Planer-Route (meine-route, panoptes-gemeinsam d3dcfa8) 48 h
 * merken und am Ladeende per Säulen-Kennung, sonst per Nähe ≤ 150 m einem Stopp zuordnen.
 */
public class PlanIstTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    static final long T0 = 1_765_000_000_000L;
    static final long STUNDE = 3_600_000L;
    static final String PLAN_ID = "p_0123456789abcdef0123456789abcdef";

    /** Zwei Stopps; Stopp 2 hat eine Säulen-Kennung. Orte frei erfunden (Ostösterreich). */
    static JSONObject plan(boolean neueFelder) throws Exception {
        JSONObject s1 = new JSONObject().put("lat", 48.1).put("lon", 14.6).put("name", "Ladepark Nord").put("kw", 150)
                .put("soc_an", 24.0).put("soc_ab", 70.0).put("dauer_min", 25).put("kwh", 18.4).put("preis", 9.8);
        JSONObject s2 = new JSONObject().put("lat", 48.2).put("lon", 15.6).put("name", "Ladepark Ost").put("kw", 300)
                .put("soc_an", 20.0).put("soc_ab", 60.0).put("dauer_min", 18).put("kwh", 16.0);
        if (neueFelder) {
            s1.put("saeule_id", JSONObject.NULL);
            s2.put("saeule_id", "AT*ABC*E1234").put("preis", 7.2);
        }
        JSONObject p = new JSONObject().put("titel", "Start → Ziel").put("erstellt", "2026-12-08T09:00:00+00:00")
                .put("stopps", new JSONArray().put(s1).put(s2));
        if (neueFelder) p.put("plan_id", PLAN_ID);
        return p;
    }

    static JSONObject sitzung(long id, long ende, String stationId, double lat, double lng) throws Exception {
        return new JSONObject().put("id", id).put("startTime", ende - 30 * 60_000L).put("endTime", ende)
                .put("inProgress", false)
                .put("stationId", stationId == null ? JSONObject.NULL : stationId)
                .put("lat", Double.isNaN(lat) ? JSONObject.NULL : (Object) lat)
                .put("lng", Double.isNaN(lng) ? JSONObject.NULL : (Object) lng)
                .put("energyAdded", 17.9).put("durationMinutes", 31).put("cost", 10.2).put("currency", "EUR")
                .put("startSoc", 23.0).put("endSoc", 71.0);
    }

    static final class Speicher implements PlanIst.Ablage {
        String inhalt;
        int geschrieben;
        public String lies() { return inhalt; }
        public boolean schreibe(String s) { inhalt = s; geschrieben++; return true; }
    }

    /** ~ Meter nach Norden versetzt. */
    static double nord(double lat, double m) {
        return lat + m / 111_195.0;
    }

    // ------------------------------------------------------------------ Zuordnung

    @Test
    public void zuordnungPerSaeulenId() throws Exception {
        PlanIst p = new PlanIst(new Speicher());
        assertTrue(p.merke(plan(true), T0));
        // Säulen-Kennung passt, Position absichtlich weit weg (Kennung gewinnt)
        JSONObject e = p.nachLadeende(sitzung(7, T0 + 2 * STUNDE, "AT*ABC*E1234", 47.0, 13.0));
        assertNotNull(e);
        assertEquals(PlanIst.PER_ID, e.getString("art"));
        assertEquals(2, e.getInt("stopp"));
        assertEquals(PLAN_ID, e.getString("planId"));
        assertEquals("Ladepark Ost", e.getString("name"));
        JSONObject g = e.getJSONObject("geplant");
        assertEquals(16.0, g.getDouble("kwh"), 1e-9);
        assertEquals(18.0, g.getDouble("dauerMin"), 1e-9);
        assertEquals(7.2, g.getDouble("preis"), 1e-9);
        assertEquals("EUR", g.getString("waehrung"));
        assertEquals(20.0, g.getDouble("socAn"), 1e-9);
        assertEquals(60.0, g.getDouble("socAb"), 1e-9);
        JSONObject i = e.getJSONObject("ist");
        assertEquals(17.9, i.getDouble("kwh"), 1e-9);
        assertEquals(31.0, i.getDouble("dauerMin"), 1e-9);
        assertEquals(10.2, i.getDouble("preis"), 1e-9);
        assertEquals(23.0, i.getDouble("socAn"), 1e-9);
        assertEquals(71.0, i.getDouble("socAb"), 1e-9);
    }

    @Test
    public void zuordnungPerNaeheBis150m() throws Exception {
        PlanIst p = new PlanIst(new Speicher());
        p.merke(plan(true), T0);
        // andere Säulen-Kennung (z. B. Nachbarsäule), aber 120 m neben Stopp 1
        JSONObject e = p.nachLadeende(sitzung(8, T0 + STUNDE, "AT*XYZ*E9", nord(48.1, 120), 14.6));
        assertNotNull(e);
        assertEquals(PlanIst.PER_NAEHE, e.getString("art"));
        assertEquals(1, e.getInt("stopp"));
        long m = e.getLong("abstandM");
        assertTrue("Abstand " + m, m >= 115 && m <= 125);
        assertEquals(9.8, e.getJSONObject("geplant").getDouble("preis"), 1e-9);
        // genau an der Grenze (149 m) zählt noch
        PlanIst q = new PlanIst(new Speicher());
        q.merke(plan(true), T0);
        assertNotNull(q.nachLadeende(sitzung(9, T0 + STUNDE, null, nord(48.1, 149), 14.6)));
    }

    @Test
    public void ueber150mKeineZuordnung() throws Exception {
        PlanIst p = new PlanIst(new Speicher());
        p.merke(plan(true), T0);
        assertNull(p.nachLadeende(sitzung(10, T0 + STUNDE, null, nord(48.1, 160), 14.6)));
        assertNull(p.nachLadeende(sitzung(11, T0 + STUNDE, "", nord(48.1, 400), 14.6)));
        assertNull("ohne Position und ohne passende Kennung nichts", p.nachLadeende(sitzung(12, T0 + STUNDE, "AT*XYZ*E9", Double.NaN, Double.NaN)));
        assertNull(p.fuer(sitzung(10, T0 + STUNDE, null, nord(48.1, 160), 14.6)));
    }

    @Test
    public void nach48StundenAbgelaufen() throws Exception {
        PlanIst p = new PlanIst(new Speicher());
        p.merke(plan(true), T0);
        assertNotNull(p.nachLadeende(sitzung(20, T0 + 48 * STUNDE, "AT*ABC*E1234", 48.2, 15.6)));
        assertNull(p.nachLadeende(sitzung(21, T0 + 48 * STUNDE + 1, "AT*ABC*E1234", 48.2, 15.6)));
        assertNull(p.nachLadeende(sitzung(22, T0 + 72 * STUNDE, null, 48.2, 15.6)));
        // Ladung, die vor dem Annehmen endete, gehört nicht zur Route
        assertNull(p.nachLadeende(sitzung(23, T0 - 1, "AT*ABC*E1234", 48.2, 15.6)));
    }

    @Test
    public void alteAntwortOhneNeueFelder() throws Exception {
        PlanIst p = new PlanIst(new Speicher());
        assertTrue(p.merke(plan(false), T0));
        JSONObject r = p.route();
        assertTrue(r.isNull("plan_id"));
        assertTrue(r.getJSONArray("stopps").getJSONObject(1).isNull("saeule_id"));
        // keine Zuordnung per Kennung möglich …
        assertNull(p.nachLadeende(sitzung(30, T0 + STUNDE, "AT*ABC*E1234", Double.NaN, Double.NaN)));
        // … per Nähe schon
        JSONObject e = p.nachLadeende(sitzung(31, T0 + STUNDE, "AT*ABC*E1234", 48.2, 15.6));
        assertNotNull(e);
        assertEquals(PlanIst.PER_NAEHE, e.getString("art"));
        assertTrue(e.isNull("planId"));
        // Stopp 2 hatte in der alten Antwort keinen Preis → geplant ohne Preis
        assertTrue(e.getJSONObject("geplant").isNull("preis"));
        assertTrue(e.getJSONObject("geplant").isNull("waehrung"));
    }

    @Test
    public void ohneStoppsMitOrtNichtsGemerkt() throws Exception {
        Speicher sp = new Speicher();
        PlanIst p = new PlanIst(sp);
        assertFalse(p.merke(new JSONObject().put("stopps", new JSONArray()), T0));
        assertFalse(p.merke(new JSONObject().put("titel", "x"), T0));
        assertFalse(p.merke(null, T0));
        assertFalse(p.merke(new JSONObject().put("stopps", new JSONArray().put(new JSONObject().put("name", "ohne Ort"))), T0));
        assertNull(p.route());
        assertEquals(0, sp.geschrieben);
    }

    @Test
    public void ungueltigeKennungenWerdenNull() {
        assertEquals(PLAN_ID, PlanIst.planId(PLAN_ID));
        assertEquals(JSONObject.NULL, PlanIst.planId("p_<32 hex>"));
        assertEquals(JSONObject.NULL, PlanIst.planId("x_0123"));
        assertEquals(JSONObject.NULL, PlanIst.planId(17));
        assertEquals("OSM*n123", PlanIst.saeuleId("OSM*n123"));
        assertEquals(JSONObject.NULL, PlanIst.saeuleId("mit leerzeichen"));
        assertEquals(JSONObject.NULL, PlanIst.saeuleId(""));
        assertEquals(JSONObject.NULL, PlanIst.saeuleId(new String(new char[65]).replace('\0', 'a')));
        assertEquals(JSONObject.NULL, PlanIst.saeuleId(JSONObject.NULL));
    }

    @Test
    public void neueRouteErsetztDieAlte() throws Exception {
        PlanIst p = new PlanIst(new Speicher());
        p.merke(plan(true), T0);
        JSONObject nur1 = plan(false);
        nur1.getJSONArray("stopps").remove(1);
        p.merke(nur1, T0 + STUNDE);
        assertNull(p.nachLadeende(sitzung(40, T0 + 2 * STUNDE, "AT*ABC*E1234", 48.2, 15.6)));
    }

    // ------------------------------------------------------------------ Persistenz und Anzeige

    @Test
    public void persistenzUeberNeustart() throws Exception {
        Speicher sp = new Speicher();
        new PlanIst(sp).merke(plan(true), T0);
        // „Neustart“: neue Instanz, gleiche Ablage
        PlanIst nachStart = new PlanIst(sp);
        JSONObject e = nachStart.nachLadeende(sitzung(50, T0 + 3 * STUNDE, "AT*ABC*E1234", 48.2, 15.6));
        assertNotNull(e);
        // Ergebnis zur Ladung überlebt ebenfalls
        PlanIst nochmal = new PlanIst(sp);
        JSONObject f = nochmal.fuer(sitzung(50, T0 + 3 * STUNDE, "AT*ABC*E1234", 48.2, 15.6));
        assertNotNull(f);
        assertEquals(PlanIst.PER_ID, f.getString("art"));
        assertEquals(PLAN_ID, f.getString("planId"));
    }

    @Test
    public void persistenzInDateiUeberNeustart() throws Exception {
        File d = new File(tmp.getRoot(), "plan_ist.json");
        new PlanIst(new PlanIst.DateiAblage(d)).merke(plan(true), T0);
        assertTrue(d.isFile());
        assertFalse(new File(d.getPath() + ".tmp").exists());
        PlanIst nachStart = new PlanIst(new PlanIst.DateiAblage(d));
        assertNotNull(nachStart.nachLadeende(sitzung(51, T0 + STUNDE, null, 48.1, 14.6)));
        assertNotNull(new PlanIst(new PlanIst.DateiAblage(d)).fuer(sitzung(51, T0 + STUNDE, null, 48.1, 14.6)));
        // kaputte Datei → leer, kein Absturz
        java.nio.file.Files.write(d.toPath(), "{kaputt".getBytes("UTF-8"));
        assertNull(new PlanIst(new PlanIst.DateiAblage(d)).route());
    }

    @Test
    public void anzeigeNimmtIstAusDerLadungWieSieJetztIst() throws Exception {
        PlanIst p = new PlanIst(new Speicher());
        p.merke(plan(true), T0);
        p.nachLadeende(sitzung(60, T0 + STUNDE, "AT*ABC*E1234", 48.2, 15.6));
        JSONObject jetzt = sitzung(60, T0 + STUNDE, "AT*ABC*E1234", 48.2, 15.6).put("cost", 11.5);
        JSONObject f = p.fuer(jetzt);
        assertEquals(11.5, f.getJSONObject("ist").getDouble("preis"), 1e-9);
        // laufende Ladung oder andere Ladung: nichts
        assertNull(p.fuer(new JSONObject(jetzt.toString()).put("inProgress", true)));
        assertNull(p.fuer(sitzung(61, T0 + STUNDE, null, 48.2, 15.6)));
        // fehlende Werte bleiben null, nie eine erfundene 0
        JSONObject leer = new JSONObject().put("id", 60).put("energyAdded", JSONObject.NULL).put("cost", JSONObject.NULL);
        JSONObject i = p.fuer(leer).getJSONObject("ist");
        assertTrue(i.isNull("kwh"));
        assertTrue(i.isNull("preis"));
        assertTrue(i.isNull("waehrung"));
    }

    @Test
    public void ergebnisseBegrenzt() throws Exception {
        Speicher sp = new Speicher();
        PlanIst p = new PlanIst(sp);
        p.merke(plan(true), T0);
        for (int i = 0; i < PlanIst.MAX_SITZUNGEN + 5; i++) {
            assertNotNull(p.nachLadeende(sitzung(1000 + i, T0 + STUNDE, null, 48.1, 14.6)));
        }
        assertEquals(PlanIst.MAX_SITZUNGEN, new JSONObject(sp.inhalt).getJSONArray("sitzungen").length());
        assertNull("älteste fällt weg", p.fuer(sitzung(1000, T0 + STUNDE, null, 48.1, 14.6)));
        assertNotNull(p.fuer(sitzung(1000 + PlanIst.MAX_SITZUNGEN + 4, T0 + STUNDE, null, 48.1, 14.6)));
        // gleiche Ladung zweimal → ein Eintrag
        p.nachLadeende(sitzung(1000 + PlanIst.MAX_SITZUNGEN + 4, T0 + STUNDE, null, 48.1, 14.6));
        assertEquals(PlanIst.MAX_SITZUNGEN, new JSONObject(sp.inhalt).getJSONArray("sitzungen").length());
    }

    // ------------------------------------------------------------------ Verdrahtung (Quelltext)

    @Test
    public void verdrahtung() throws Exception {
        String l = Quelltext.lies(Paths.get("src/main/java/at/greenchili/surfmate/charging/LadesaeuleDienst.java"));
        int speichern = l.indexOf("speichere(db, z.id, e);");
        int planIst = l.indexOf("PlanIst.nachLadeendeEcht(db, z.id);");
        assertTrue("Plan/Ist erst nach der Säule (station_id)", speichern > 0 && planIst > speichern);
        String c = Quelltext.lies(Paths.get("src/main/java/at/greenchili/surfmate/charging/ChargingApiHandler.java"));
        assertTrue(c.contains("PlanIst.anreichern(session);"));
        String r = Quelltext.lies(Paths.get("src/main/java/at/greenchili/surfmate/planer/PlanerRoute.java"));
        assertTrue(r.indexOf("env.planMerken(plan, now);") > r.indexOf("env.merke(\"routeAngenommen\", id);"));
        // Logs ohne Orte
        String s = Quelltext.lies(Paths.get("src/main/java/at/greenchili/surfmate/charging/PlanIst.java"));
        for (String zeile : s.split("\n")) {
            if (!zeile.contains("logger.")) continue;
            assertFalse(zeile, zeile.contains("lat") || zeile.contains("lon") || zeile.contains("name"));
        }
    }
}
