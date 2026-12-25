package at.greenchili.surfmate.trips;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;

/** 0.1.43.51: Fahrtenbuch mit Zweck über die HTTP-Schicht: Orte nur nach Einschalten, Summen, Lücken, Datei. */
public class FahrtenbuchApiTest {

    private static final long T0 = 1_760_000_000_000L;   // 9.10.2025
    private static final String MONAT = "2025-10";

    private final Map<String, JSONObject> konfig = new HashMap<>();
    private TripDatabase db;
    private int status;
    private String kopf;
    private long a, b, c;

    private final FahrtenbuchApi.Umgebung u = new FahrtenbuchApi.Umgebung() {
        @Override public TripDatabase db() { return db; }
        @Override public JSONObject abschnitt(String n) { return konfig.get(n); }
        @Override public boolean speichern(String n, JSONObject w) {
            JSONObject o = konfig.computeIfAbsent(n, k -> new JSONObject());
            try {
                for (java.util.Iterator<String> i = w.keys(); i.hasNext(); ) {
                    String k = i.next();
                    o.put(k, w.get(k));
                }
            } catch (org.json.JSONException e) {
                return false;
            }
            return true;
        }
        @Override public JSONArray orte() {
            try {
                return new JSONArray().put(new JSONObject().put("name", "Büro").put("lat", 50.1).put("lon", 14.4).put("r", 100))
                        .put(new JSONObject().put("name", "Heimlich").put("lat", 50.2).put("lon", 14.5).put("r", 100)
                                .put("eigenschaften", new JSONObject().put("privat", true)));
            } catch (org.json.JSONException e) {
                throw new AssertionError(e);
            }
        }
        @Override public double km() { return 180; }
        @Override public long jetzt() { return T0 + 86_400_000L; }
        @Override public ZoneId zone() { return ZoneId.of("Europe/Vienna"); }
    };

    private long fahrt(long start, double km, double odoVon, double odoBis) {
        TripRecord t = new TripRecord();
        t.startTime = start;
        t.endTime = start + 600_000;
        t.distanceKm = km;
        t.odometerStartKm = odoVon;
        t.odometerEndKm = odoBis;
        t.startLat = 50.1; t.startLon = 14.4; t.endLat = 50.2; t.endLon = 14.5;
        return db.insertTrip(t);
    }

    @Before
    public void vorbereiten() throws Exception {
        db = new TripDatabase();
        db.initFuerTest("jdbc:h2:mem:fbapi" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        a = fahrt(T0, 10, 100, 110);
        b = fahrt(T0 + 3_600_000, 20, 110, 130);
        c = fahrt(T0 + 7_200_000, 5, 170, 175);
    }

    private String ruf(String m, String p, String body) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        assertTrue(FahrtenbuchApi.zustaendig(p));
        assertTrue(FahrtenbuchApi.handle(m, p, body, o, u));
        String s = o.toString("UTF-8");
        status = Integer.parseInt(s.substring(9, 12));
        int i = s.indexOf("\r\n\r\n");
        kopf = s.substring(0, i);
        return s.substring(i + 4);
    }

    @Test
    public void einTippDienstlichUndSummen() throws Exception {
        ruf("POST", "/api/trips/" + a + "/zweck", "{\"art\":\"dienstlich\",\"zweck\":\" Kunde\\nMaier \"}");
        assertEquals(200, status);
        ruf("POST", "/api/trips/" + b + "/zweck", "{\"art\":\"privat\"}");
        JSONObject l = new JSONObject(ruf("GET", "/api/trips/zweck?monat=" + MONAT, null));
        JSONObject s = l.getJSONObject("summe");
        assertEquals(10, s.getDouble("dienstlich"), 0);
        assertEquals(20, s.getDouble("privat"), 0);
        assertEquals(1, s.getInt("offenAnzahl"));
        assertEquals(5.0, s.getDouble("geld"), 0);   // 10 km × 0,50, die Lücke zählt nicht
        assertEquals(40, s.getDouble("luecke"), 0);
        assertEquals("Kunde Maier", l.getJSONArray("fahrten").getJSONObject(0).getJSONObject("angaben").getString("zweck"));
        assertEquals(1, l.getJSONArray("luecken").length());
    }

    @Test
    public void orteAbWerkAusNichtAngenommenNichtGezeigt() throws Exception {
        String r = ruf("POST", "/api/trips/" + a + "/zweck", "{\"art\":\"dienstlich\",\"zweck\":\"Kunde\",\"von\":\"Ortsname A\"}");
        assertFalse(r, r.contains("Ortsname") || r.contains("Büro") || r.contains("vorschlagVon"));
        assertEquals("", FahrtAngabenSpeicher.lesen(db, T0, T0).get(T0).von);

        ruf("POST", "/api/trips/zweck/einstellungen", "{\"orte\":true}");
        r = ruf("POST", "/api/trips/" + a + "/zweck", "{\"von\":\"Ortsname A\",\"nach\":\"Ortsname B\"}");
        assertTrue(r.contains("Ortsname A"));
        JSONObject o = new JSONObject(r);
        assertEquals("Büro", o.getString("vorschlagVon"));
        assertEquals("privater Ort wird nie vorgeschlagen", "", o.getString("vorschlagNach"));
        assertTrue(ruf("GET", "/api/trips/fahrtenbuch?monat=" + MONAT + "&format=druck", null).contains("Ortsname A"));

        // wieder aus: nirgends zu sehen, auch nicht im Protokoll
        ruf("POST", "/api/trips/zweck/einstellungen", "{\"orte\":false}");
        for (String p : new String[]{"/api/trips/" + a + "/zweck", "/api/trips/zweck?monat=" + MONAT,
                "/api/trips/fahrtenbuch?monat=" + MONAT, "/api/trips/fahrtenbuch?monat=" + MONAT + "&format=druck",
                "/api/trips/fahrtenbuch?monat=" + MONAT + "&format=protokoll"}) {
            assertFalse(p, ruf("GET", p, null).contains("Ortsname"));
            assertEquals(200, status);
        }
        ruf("POST", "/api/trips/zweck/orte-loeschen", "");
        assertEquals("", FahrtAngabenSpeicher.lesen(db, T0, T0).get(T0).von);
    }

    @Test
    public void zweckUndOrteNichtInDerFahrtenliste() throws Exception {
        ruf("POST", "/api/trips/zweck/einstellungen", "{\"orte\":true}");
        ruf("POST", "/api/trips/" + a + "/zweck", "{\"art\":\"dienstlich\",\"zweck\":\"Geheimer Zweck\",\"von\":\"Ortsname A\"}");
        // /api/trips und Zusammenfassungen dürfen Kopplungen lesen
        TripRecord t = db.getTrip(a);
        String alles = t.toJson() + "" + t.toSummaryJson();
        assertFalse(alles.contains("Geheim") || alles.contains("Ortsname"));
    }

    @Test
    public void dateiMitZweckLueckeUndSicherenFeldern() throws Exception {
        ruf("POST", "/api/trips/" + a + "/zweck", "{\"art\":\"dienstlich\",\"zweck\":\"=1+1;\\\"x\\\"\"}");
        String csv = ruf("GET", "/api/trips/fahrtenbuch?jahr=2025&sprache=de", null);
        assertTrue(kopf.contains("fahrtenbuch-zweck-2025.csv"));
        String[] z = csv.split("\r\n");
        assertEquals(5, z.length);   // Kopf, drei Fahrten, eine Lücke
        assertTrue(z[1], z[1].contains(";\"'=1+1;\"\"x\"\"\";5,00;"));
        assertTrue(z[1], z[1].contains(";100;110;10;"));
        assertTrue(z[3], z[3].contains(";;;130;170;40;"));   // Lücke ohne Uhrzeit
        String druck = ruf("GET", "/api/trips/fahrtenbuch?monat=" + MONAT + "&format=druck&sprache=en", null);
        assertFalse(druck.contains("<script"));
        assertTrue(druck.contains("5.00 €"));
    }

    @Test
    public void gpxNurMitAufzeichnung() throws Exception {
        assertFalse(new JSONObject(ruf("GET", "/api/trips/" + a + "/zweck", null)).getBoolean("gpx"));
        ruf("GET", "/api/trips/" + a + "/gpx", null);
        assertEquals(410, status);
        ruf("GET", "/api/trips/999/gpx", null);
        assertEquals(404, status);
        ruf("POST", "/api/trips/" + a + "/gpx", "");
        assertEquals(405, status);
    }

    @Test
    public void tripZaehlerStartUndZurueck() throws Exception {
        JSONObject o = new JSONObject(ruf("GET", "/api/trips/zaehler", null));
        assertEquals(0, o.getJSONObject("trip1").getLong("seit"));
        ruf("POST", "/api/trips/zaehler", "{\"nr\":1,\"was\":\"zurueck\"}");
        assertEquals(409, status);
        o = new JSONObject(ruf("POST", "/api/trips/zaehler", "{\"nr\":2,\"was\":\"start\"}"));
        assertEquals(T0 + 86_400_000L, o.getJSONObject("trip2").getLong("seit"));
        assertEquals(0, o.getJSONObject("trip1").getLong("seit"));
        assertEquals(0, o.getJSONObject("trip2").getDouble("km"), 0);
        ruf("POST", "/api/trips/zaehler", "{\"nr\":2,\"was\":\"start\"}");
        o = new JSONObject(ruf("POST", "/api/trips/zaehler", "{\"nr\":2,\"was\":\"zurueck\"}"));
        assertEquals(200, status);
        assertFalse(o.getJSONObject("trip2").getBoolean("rueckgaengig"));
        for (String f : new String[]{"{\"nr\":3,\"was\":\"start\"}", "{\"nr\":1}", "kaputt"}) {
            ruf("POST", "/api/trips/zaehler", f);
            assertEquals(f, 400, status);
        }
    }

    @Test
    public void satzEinstellbar() throws Exception {
        assertEquals(0.5, FahrtenbuchEinstellung.aus(null).satz, 0);
        assertFalse(FahrtenbuchEinstellung.aus(null).orte);
        ruf("POST", "/api/trips/zweck/einstellungen", "{\"satz\":0.3}");
        ruf("POST", "/api/trips/" + a + "/zweck", "{\"art\":\"dienstlich\"}");
        assertEquals(3.0, new JSONObject(ruf("GET", "/api/trips/zweck?monat=" + MONAT, null)).getJSONObject("summe").getDouble("geld"), 0);
        for (String f : new String[]{"{\"satz\":-1}", "{\"satz\":\"abc\"}", "{\"satz\":1000}", "{\"orte\":\"ja\"}", "{}", "kaputt"}) {
            ruf("POST", "/api/trips/zweck/einstellungen", f);
            assertEquals(f, 400, status);
        }
        assertEquals(0.3, FahrtenbuchEinstellung.aus(konfig.get(FahrtenbuchEinstellung.ABSCHNITT)).satz, 0);
    }

    @Test
    public void fehlerfaelle() throws Exception {
        ruf("GET", "/api/trips/999/zweck", null);
        assertEquals(404, status);
        ruf("POST", "/api/trips/" + a + "/zweck", "{\"art\":\"firma\"}");
        assertEquals(400, status);
        ruf("DELETE", "/api/trips/" + a + "/zweck", null);
        assertEquals(405, status);
        for (String q : new String[]{"", "?monat=2025-13", "?jahr=25", "?von=2025-01-01"}) {
            ruf("GET", "/api/trips/zweck" + q, null);
            assertEquals(q, 400, status);
        }
        db = null;
        ruf("GET", "/api/trips/zweck?monat=" + MONAT, null);
        assertEquals(503, status);
    }

    @Test
    public void protokollZeigtAlteUndNeueWerte() throws Exception {
        ruf("POST", "/api/trips/" + a + "/zweck", "{\"art\":\"dienstlich\",\"zweck\":\"Alt\"}");
        ruf("POST", "/api/trips/" + a + "/zweck", "{\"zweck\":\"Neu\"}");
        ruf("POST", "/api/trips/" + a + "/zweck", "{\"zweck\":\"Neu\"}");   // unverändert: keine Zeile
        String csv = ruf("GET", "/api/trips/fahrtenbuch?monat=" + MONAT + "&format=protokoll", null);
        assertEquals(4, csv.split("\r\n").length);
        assertTrue(csv.contains("Alt;Neu"));
    }

    @Test
    public void lueckeUeberDenMonatswechselZaehltWoSieBemerktWurde() throws Exception {
        long nov = T0 + 30L * 86_400_000;
        fahrt(nov, 10, 200, 210);
        JSONArray okt = new JSONObject(ruf("GET", "/api/trips/zweck?monat=2025-10", null)).getJSONArray("luecken");
        JSONArray n = new JSONObject(ruf("GET", "/api/trips/zweck?monat=2025-11", null)).getJSONArray("luecken");
        assertEquals(1, okt.length());
        assertEquals(1, n.length());
        assertEquals(25, n.getJSONObject(0).getDouble("km"), 0);
    }
}
