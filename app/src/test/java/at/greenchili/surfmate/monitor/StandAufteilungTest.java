package at.greenchili.surfmate.monitor;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.bericht.Monatsbericht;
import at.greenchili.surfmate.logging.DaemonLogger;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.BeforeClass;
import org.junit.Test;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** 0.1.43.57: Aufteilung im Stand. Summe = gemessener Verlust, Anteile nur aus eigenen Messungen und immer geschätzt. */
public class StandAufteilungTest {

    private static final long H = 3_600_000L;
    private static final long T0 = 20_000L * 86_400_000L;

    @BeforeClass
    public static void leise() {
        DaemonLogger.configure(DaemonLogger.Config.defaults()
                .withConsoleLog(false).withFileLog(false).withStdoutLog(false));
    }

    private static StandAufteilung.Phase ph(double von, double bis, String k, Double a, Double b) {
        return new StandAufteilung.Phase(T0 + (long) (von * H), T0 + (long) (bis * H), k, a, b);
    }

    /** Ruhe 0,01 kWh/h, wach 0,02 kWh/h, Wächter 0,04 kWh/h, gelernt aus Abschnitten vor T0. */
    private static List<StandAufteilung.Phase> gelernt(boolean ruhe) {
        List<StandAufteilung.Phase> l = new ArrayList<>();
        if (ruhe) {
            l.add(ph(-500, -480, StandPhasen.RUHE, 30.0, 29.8));
            l.add(ph(-470, -450, StandPhasen.RUHE, 29.8, 29.6));
        }
        l.add(ph(-400, -380, StandPhasen.WACH, 30.0, 29.6));
        l.add(ph(-370, -350, StandPhasen.WACH, 29.6, 29.2));
        l.add(ph(-300, -280, StandPhasen.WAECHTER, 30.0, 29.2));
        l.add(ph(-270, -250, StandPhasen.WAECHTER, 29.2, 28.4));
        return l;
    }

    private static JSONObject teile(double stunden, Double verlust, List<StandAufteilung.Phase> l) {
        return StandAufteilung.aufteilen(T0, T0 + (long) (stunden * H), verlust, l,
                StandAufteilung.saetze(l, Collections.<long[]>emptyList()));
    }

    private static JSONObject posten(JSONObject t, String art) throws Exception {
        JSONArray p = t.getJSONArray("posten");
        for (int i = 0; i < p.length(); i++) if (art.equals(p.getJSONObject(i).getString("art"))) return p.getJSONObject(i);
        return null;
    }

    private static void summePasst(JSONObject t) throws Exception {
        double s = 0;
        JSONArray p = t.getJSONArray("posten");
        for (int i = 0; i < p.length(); i++) {
            JSONObject o = p.getJSONObject(i);
            if (o.isNull("kwh")) continue;
            assertTrue(o.toString(), o.getDouble("kwh") >= 0);
            s += o.getDouble("kwh");
        }
        assertEquals(t.toString(), t.getDouble("gesamtKwh"), s, 1e-6);
    }

    @Test
    public void anteileAusEigenenSaetzen() throws Exception {
        List<StandAufteilung.Phase> l = gelernt(true);
        l.add(ph(0, 10, StandPhasen.WAECHTER, 30.0, 29.6));
        l.add(ph(10, 20, StandPhasen.WACH, 29.6, 29.4));
        JSONObject t = teile(20, 0.8, l);
        assertEquals(0.3, posten(t, "waechter").getDouble("kwh"), 0.011);   // (0,04 − 0,01) × 10
        assertEquals(0.1, posten(t, "wach").getDouble("kwh"), 0.011);
        assertEquals(0.2, posten(t, "auto").getDouble("kwh"), 0.011);       // 0,01 × 20
        assertEquals(0.2, posten(t, "unbekannt").getDouble("kwh"), 0.031);
        assertEquals(10.0, posten(t, "waechter").getDouble("stunden"), 1e-9);
        summePasst(t);
        JSONArray p = t.getJSONArray("posten");
        for (int i = 0; i < p.length(); i++) assertTrue("nie als gemessen", p.getJSONObject(i).getBoolean("geschaetzt"));
    }

    @Test
    public void ohneVergleichBleibtAllesOffen() throws Exception {
        // Wächter immer scharf: es gibt nichts zum Vergleichen
        List<StandAufteilung.Phase> l = new ArrayList<>();
        l.add(ph(-300, -260, StandPhasen.WAECHTER, 30.0, 28.4));
        l.add(ph(-250, -210, StandPhasen.WAECHTER, 28.4, 26.8));
        l.add(ph(0, 20, StandPhasen.WAECHTER, 26.8, 26.0));
        JSONObject t = teile(20, 0.8, l);
        assertTrue(posten(t, "waechter").isNull("kwh"));
        assertNull(posten(t, "auto"));
        assertEquals(0.8, posten(t, "unbekannt").getDouble("kwh"), 1e-9);
        assertFalse("der Rest ist hier genau der Messwert", posten(t, "unbekannt").getBoolean("geschaetzt"));
        summePasst(t);
    }

    @Test
    public void ohneRuheVergleichNurKameraAnteil() throws Exception {
        List<StandAufteilung.Phase> l = gelernt(false);
        l.add(ph(0, 10, StandPhasen.WAECHTER, 30.0, 29.6));
        l.add(ph(10, 20, StandPhasen.WACH, 29.6, 29.4));
        JSONObject t = teile(20, 0.8, l);
        assertEquals(0.2, posten(t, "waechter").getDouble("kwh"), 0.011);   // (0,04 − 0,02) × 10
        assertTrue(posten(t, "wach").isNull("kwh"));
        assertNull(posten(t, "auto"));
        summePasst(t);
    }

    @Test
    public void schaetzungWirdAufMessungGekuerzt() throws Exception {
        List<StandAufteilung.Phase> l = gelernt(true);
        l.add(ph(0, 20, StandPhasen.WAECHTER, null, null));     // ohne Akku-Werte: lernt nicht mit
        JSONObject t = teile(20, 0.2, l);                       // Schätzung wäre 0,6 + 0,2
        summePasst(t);
        assertEquals(0.15, posten(t, "waechter").getDouble("kwh"), 0.011);
        assertEquals(0.05, posten(t, "auto").getDouble("kwh"), 0.011);
    }

    @Test
    public void klimaAusEigenemRueckgang() throws Exception {
        List<StandAufteilung.Phase> l = gelernt(true);
        l.add(ph(0, 2, StandPhasen.KLIMA, 30.0, 27.0));
        l.add(ph(2, 12, StandPhasen.RUHE, 27.0, 26.9));
        JSONObject t = teile(12, 3.1, l);
        assertEquals(2.98, posten(t, "klima").getDouble("kwh"), 0.011);
        summePasst(t);
        // Rückgang unter der Auflösung oder ohne Akku-Wert: Stunden ja, Anteil offen
        for (Double ende : new Double[]{29.9, null}) {
            List<StandAufteilung.Phase> k = gelernt(true);
            k.add(ph(0, 2, StandPhasen.KLIMA, 30.0, ende));
            JSONObject u = teile(12, 3.1, k);
            assertTrue(posten(u, "klima").isNull("kwh"));
            summePasst(u);
        }
        // Klima-Phase ragt über die Parkzeit hinaus: ihr Rückgang gilt nicht für das Stück
        List<StandAufteilung.Phase> r = gelernt(true);
        r.add(ph(-3, 1, StandPhasen.KLIMA, 34.0, 30.0));
        assertTrue(posten(teile(12, 3.1, r), "klima").isNull("kwh"));
    }

    @Test
    public void lueckenZaehlenAlsNichtZuzuordnen() throws Exception {
        List<StandAufteilung.Phase> l = gelernt(true);
        l.add(ph(0, 5, StandPhasen.WACH, 30.0, 29.9));
        JSONObject t = teile(20, 0.5, l);
        assertEquals(15.0, posten(t, "unbekannt").getDouble("stunden"), 1e-9);
        summePasst(t);
    }

    @Test
    public void nichtsAufzuteilen() {
        List<StandAufteilung.Phase> l = gelernt(true);
        assertNull("keine Aufzeichnung zu dieser Parkzeit", teile(20, 0.5, l));
        l.add(ph(0, 20, StandPhasen.WACH, 30.0, 29.9));
        assertNull("Verlust nicht in kWh belegt", teile(20, null, l));
        assertNull("kein Verlust gemessen", teile(20, 0.0, l));
        assertNull("Akku-Stand gestiegen", teile(20, -0.2, l));
        assertNotNull(teile(20, 0.5, l));
    }

    @Test
    public void saetzeNurAusGenugSauberenMessungen() {
        List<long[]> keine = Collections.emptyList();
        List<StandAufteilung.Phase> kurz = Arrays.asList(ph(0, 5, StandPhasen.RUHE, 30.0, 29.0),
                ph(6, 11, StandPhasen.RUHE, 29.0, 28.0));
        assertTrue(StandAufteilung.saetze(kurz, keine).isEmpty());
        List<StandAufteilung.Phase> einer = Collections.singletonList(ph(0, 100, StandPhasen.RUHE, 30.0, 29.0));
        assertTrue(StandAufteilung.saetze(einer, keine).isEmpty());
        List<StandAufteilung.Phase> l = Arrays.asList(ph(0, 20, StandPhasen.RUHE, 30.0, 29.8),
                ph(30, 50, StandPhasen.RUHE, 29.8, 29.6), ph(60, 80, StandPhasen.RUHE, 29.6, 25.0),
                ph(90, 110, StandPhasen.RUHE, 25.0, 40.0), ph(120, 140, StandPhasen.RUHE, null, 40.0));
        Map<String, Double> s = StandAufteilung.saetze(l, Collections.singletonList(new long[]{T0 + 61 * H, T0 + 62 * H}));
        assertEquals("Laden, Anstieg und fehlende Werte zählen nicht", 0.01, s.get(StandPhasen.RUHE), 1e-9);
        assertTrue(StandAufteilung.saetze(null, null).isEmpty());
    }

    @Test
    public void uebersichtSummiertUndMonatsberichtUebernimmt() throws Exception {
        List<StandAufteilung.Phase> l = gelernt(true);
        l.add(ph(0, 10, StandPhasen.WAECHTER, 30.0, 29.5));
        l.add(ph(20, 30, StandPhasen.WACH, 29.5, 29.2));
        List<Standverlust.Ereignis> e = Arrays.asList(
                new Standverlust.Ereignis(T0 - 900 * H, true, 80.0, 40.0, null),      // vor der Aufzeichnung
                new Standverlust.Ereignis(T0 - 880 * H, false, 79.0, 39.5, null),
                new Standverlust.Ereignis(T0, true, 60.0, 30.0, true),
                new Standverlust.Ereignis(T0 + 10 * H, false, 59.0, 29.5, true),
                new Standverlust.Ereignis(T0 + 20 * H, true, 59.0, 29.5, false),
                new Standverlust.Ereignis(T0 + 30 * H, false, 58.0, 29.2, false));
        JSONObject r = Standverlust.berechne(e, Collections.<long[]>emptyList(), Long.MIN_VALUE, Long.MAX_VALUE, l);
        JSONObject v = r.getJSONObject("verursacher");
        assertEquals("nur aufgezeichnete Parkzeiten", 2, v.getInt("parkzeiten"));
        assertEquals(0.8, v.getDouble("gesamtKwh"), 1e-9);
        summePasst(v);
        JSONArray p = r.getJSONArray("parkzeiten");
        assertEquals(3, p.length());
        summePasst(p.getJSONObject(0).getJSONObject("aufteilung"));
        assertEquals(p.getJSONObject(0).getDouble("verlustKwh"),
                p.getJSONObject(0).getJSONObject("aufteilung").getDouble("gesamtKwh"), 1e-9);
        assertFalse(p.getJSONObject(2).has("aufteilung"));
        assertEquals(0.8, Monatsbericht.standverlust(r).getJSONObject("verursacher").getDouble("gesamtKwh"), 1e-9);
        // ohne Aufzeichnung wie bisher
        JSONObject alt = Standverlust.berechne(e, null);
        assertFalse(alt.has("verursacher"));
        assertFalse(Monatsbericht.standverlust(alt).has("verursacher"));
    }

    @Test
    public void datenbankSchreibtFortUndLiest() throws Exception {
        Path journal = Files.createTempFile("standphasen", ".json");
        Files.deleteIfExists(journal);
        Class.forName("org.h2.Driver");
        SocHistoryDatabase db = new SocHistoryDatabase(journal.toFile());
        try (Connection c = DriverManager.getConnection(
                "jdbc:h2:mem:standphasen-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1", "sa", "");
             Statement st = c.createStatement()) {
            assertEquals("ohne Datenbank nichts", -1, db.schreibeStandPhase(0, 1, 2, StandPhasen.WACH, null, null));
            st.execute("CREATE TABLE acc_events (id IDENTITY PRIMARY KEY, timestamp BIGINT NOT NULL,"
                    + " event_type VARCHAR(8) NOT NULL, soc_percent REAL, remaining_kwh REAL, voltage_v REAL,"
                    + " range_km INTEGER, waechter_scharf INTEGER)");
            st.execute("CREATE TABLE charging_sessions (id BIGINT PRIMARY KEY, start_time BIGINT, end_time BIGINT)");
            st.execute("INSERT INTO acc_events (timestamp, event_type, soc_percent, remaining_kwh) VALUES ("
                    + T0 + ", 'OFF', 60, 30), (" + (T0 + 10 * H) + ", 'ON', 59, 29.5)");
            setField(db, "connection", c);
            setField(db, "isInitialized", true);
            assertFalse("fehlende Tabelle stört nicht", db.getStandverlust(T0 - H).has("verursacher"));
            assertEquals(-1, db.schreibeStandPhase(0, T0, T0 + H, StandPhasen.WACH, 30.0, null));

            SocHistoryDatabase.legeStandPhasenAn(st);
            SocHistoryDatabase.legeStandPhasenAn(st);
            long id = db.schreibeStandPhase(0, T0, T0 + H, StandPhasen.WACH, 30.0, null);
            assertTrue(id > 0);
            assertEquals(id, db.schreibeStandPhase(id, T0, T0 + 10 * H, StandPhasen.WACH, 30.0, 29.5));
            JSONObject v = db.getStandverlust(T0 - H).getJSONObject("verursacher");
            assertEquals(10.0, posten(v, "wach").getDouble("stunden"), 1e-9);
            assertEquals(0.5, v.getDouble("gesamtKwh"), 1e-9);
        } finally {
            Files.deleteIfExists(journal);
        }
    }

    @Test
    public void oberflaecheZeigtSchaetzungMitCa() throws Exception {
        String js = lies("src/main/assets/web/shared/fahrt-statistik.js"), b = lies("src/main/assets/web/local/bericht.html");
        for (String s : new String[]{js, b}) {
            assertTrue(s.contains("p.geschaetzt === false"));
            assertTrue(s.contains("trip.statistik.v_ca"));
        }
        for (String lang : new String[]{"de", "en", "fr", "it", "nl", "es", "pt", "tr", "pl", "hu"}) {
            JSONObject r = new JSONObject(lies("src/main/assets/web/i18n/" + lang + ".json"))
                    .getJSONObject("trip").getJSONObject("statistik");
            for (String k : new String[]{"titel", "gemessen", "ca", "stunden", "waechter", "kamera", "wach", "klima", "auto",
                    "unbekannt", "offen", "hinweis", "halte", "leer"}) {
                assertFalse(lang + ":" + k, r.optString("v_" + k, "").isEmpty());
            }
            assertTrue(lang, r.getString("v_ca").contains("{kwh}") && !r.getString("v_ca").startsWith("{"));
        }
        JSONObject demo = new JSONObject(lies("src/main/assets/demo/trips_standverlust.json"));
        summePasst(demo.getJSONObject("verursacher"));
        summePasst(demo.getJSONArray("parkzeiten").getJSONObject(0).getJSONObject("aufteilung"));
        summePasst(demo.getJSONArray("parkzeiten").getJSONObject(1).getJSONObject("aufteilung"));
    }

    private static String lies(String p) throws Exception {
        return new String(Files.readAllBytes(Paths.get(p)), StandardCharsets.UTF_8);
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field f = SocHistoryDatabase.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }
}
