package at.greenchili.surfmate.trips;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Collections;
import java.util.List;
import java.util.TreeMap;

/**
 * 0.1.43.51: Zweck-Angaben auf einer Fahrten-Datenbank im Schema von 0.1.43.50 (Abzug {@code h2/trips-0.1.43.50.sql}):
 * keine Fahrt geht verloren, abgebrochen und doppelt ausgeführt, und das alte Schema bleibt Zeichen für Zeichen gleich
 * (ein Zurück auf 0.1.43.50 findet genau die Tabellen, die es kennt).
 */
public class FahrtAngabenUmstellungTest {

    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    private static final long T0 = 1_760_000_000_000L;

    private static String altesSchema() throws Exception {
        File f = new File("src/test/resources/h2/trips-0.1.43.50.sql");
        if (!f.isFile()) f = new File("app/src/test/resources/h2/trips-0.1.43.50.sql");
        return new String(Files.readAllBytes(Paths.get(f.getPath())), StandardCharsets.UTF_8);
    }

    private String url() {
        return "jdbc:h2:file:" + new File(tmp.getRoot(), "trips").getPath().replace('\\', '/');
    }

    private Connection verbinde() throws Exception {
        return DriverManager.getConnection(url(), "sa", "");
    }

    /** Datenbank einer 0.1.43.50 mit drei Fahrten. */
    private void bestand() throws Exception {
        Class.forName("org.h2.Driver");
        try (Connection c = verbinde(); Statement s = c.createStatement()) {
            s.execute(altesSchema());
            for (int i = 0; i < 3; i++) {
                long a = T0 + i * 3_600_000L;
                s.execute("INSERT INTO trips (start_time, end_time, distance_km, duration_seconds, soc_start, soc_end,"
                        + " odometer_start_km, odometer_end_km, start_lat, start_lon, end_lat, end_lon, telemetry_file_path) VALUES ("
                        + a + "," + (a + 600_000) + "," + (10 + i) + ",600,80,75," + (100 + 20 * i) + "," + (110 + 20 * i)
                        + ",50.1,14.4,50.2,14.5,'/x/" + a + ".jsonl.gz')");
            }
        }
    }

    private static String abzug(Connection c, boolean daten) throws Exception {
        StringBuilder sb = new StringBuilder();
        try (Statement s = c.createStatement();
             ResultSet r = s.executeQuery("SELECT table_name, column_name, ordinal_position, data_type, column_default, is_nullable"
                     + " FROM information_schema.columns WHERE table_schema = 'PUBLIC' AND table_name NOT LIKE 'TRIP_ANGABEN%'"
                     + " ORDER BY 1, 3")) {
            while (r.next()) for (int i = 1; i <= 6; i++) sb.append(r.getString(i)).append(i == 6 ? '\n' : '|');
        }
        if (daten) {
            try (Statement s = c.createStatement(); ResultSet r = s.executeQuery("SELECT * FROM trips ORDER BY id")) {
                int n = r.getMetaData().getColumnCount();
                while (r.next()) for (int i = 1; i <= n; i++) sb.append(r.getString(i)).append(i == n ? '\n' : '|');
            }
        }
        return sb.toString();
    }

    private String abzug() throws Exception {
        try (Connection c = verbinde()) {
            return abzug(c, true);
        }
    }

    private TripDatabase start() throws Exception {
        TripDatabase db = new TripDatabase();
        db.initFuerTest(url());
        return db;
    }

    private static void zu(TripDatabase db) throws Exception {
        db.importLesen(c -> {
            c.close();
            return null;
        });
    }

    private static JSONObject dienst(String zweck) throws Exception {
        return new JSONObject().put("art", "dienstlich").put("zweck", zweck);
    }

    @Test
    public void umstellungLaesstFahrtenUndAltesSchemaUnveraendert() throws Exception {
        bestand();
        String vorher = abzug();
        for (int lauf = 0; lauf < 3; lauf++) {   // auch doppelt ausgeführt
            TripDatabase db = start();
            assertEquals(3, db.getTripCount());
            FahrtAngabenSpeicher.speichern(db, T0, dienst("Kunde " + lauf), false, T0 + 9);
            zu(db);
            assertEquals("Lauf " + lauf, vorher, abzug());
        }
        TripDatabase db = start();
        assertEquals("Kunde 2", FahrtAngabenSpeicher.lesen(db, T0, T0).get(T0).zweck);
        zu(db);
    }

    @Test
    public void abgebrochenNachDerErstenTabelle() throws Exception {
        bestand();
        String vorher = abzug();
        try (Connection c = verbinde(); Statement s = c.createStatement()) {
            FahrtAngabenSpeicher.tabellen(new NurErste(s).alsStatement());
        } catch (IllegalStateException erwartet) {
            // Prozess stirbt zwischen den Tabellen
        }
        assertEquals(vorher, abzug());
        TripDatabase db = start();
        assertNotNull(FahrtAngabenSpeicher.speichern(db, T0, dienst("Kunde"), false, T0 + 9));
        assertEquals(2, FahrtAngabenSpeicher.protokoll(db, T0, T0).size());
        assertEquals(3, db.getTripCount());
        zu(db);
        assertEquals(vorher, abzug());
    }

    /** Lässt genau eine Anweisung durch und bricht dann ab. */
    private static final class NurErste {
        private final Statement echt;
        private int n;

        NurErste(Statement echt) {
            this.echt = echt;
        }

        Statement alsStatement() {
            return (Statement) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[]{Statement.class}, (p, m, a) -> {
                        if (n++ > 0) throw new IllegalStateException("abgebrochen");
                        return m.invoke(echt, a);
                    });
        }
    }

    @Test
    public void zurueckAufDieAlteFassung() throws Exception {
        bestand();
        TripDatabase db = start();
        FahrtAngabenSpeicher.speichern(db, T0, dienst("Kunde"), false, T0 + 9);
        zu(db);
        // 0.1.43.50 legt seine Tabellen erneut mit IF NOT EXISTS an und schreibt/liest nur, was sie kennt
        try (Connection c = verbinde(); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE IF NOT EXISTS trips (id IDENTITY PRIMARY KEY)");
            s.execute("INSERT INTO trips (start_time, end_time, distance_km, duration_seconds) VALUES (" + (T0 + 99_000_000L) + ",1,1,1)");
            s.execute("DELETE FROM trips WHERE start_time = " + (T0 + 3_600_000L));
            try (ResultSet r = s.executeQuery("SELECT COUNT(*) FROM trips")) {
                r.next();
                assertEquals(3, r.getInt(1));
            }
        }
        // und wieder vor: Angaben noch da
        db = start();
        assertEquals("Kunde", FahrtAngabenSpeicher.lesen(db, T0, T0).get(T0).zweck);
        zu(db);
    }

    @Test
    public void kaputteZusatztabelleSperrtDieFahrtenNicht() throws Exception {
        bestand();
        try (Connection c = verbinde(); Statement s = c.createStatement()) {
            s.execute("CREATE VIEW trip_angaben AS SELECT 1 AS x");
        }
        TripDatabase db = start();
        assertEquals(3, db.getTripCount());
        assertEquals(3, db.exportTripsJson().length());
        zu(db);
    }

    @Test
    public void fehlerMittenImSpeichernHinterlaesstNichts() throws Exception {
        bestand();
        TripDatabase db = start();
        FahrtAngabenSpeicher.speichern(db, T0, dienst("Alt"), false, T0 + 1);
        db.importLesen(c -> {
            try (Statement s = c.createStatement()) {
                s.execute("DROP TABLE trip_angaben_protokoll");
            }
            return null;
        });
        try {
            FahrtAngabenSpeicher.speichern(db, T0, dienst("Neu"), false, T0 + 2);
            org.junit.Assert.fail("Fehler erwartet");
        } catch (java.sql.SQLException erwartet) {
            // Protokoll nicht schreibbar: Änderung ohne Protokoll gibt es nicht
        }
        assertEquals("Alt", FahrtAngabenSpeicher.lesen(db, T0, T0).get(T0).zweck);
        zu(db);
    }

    // ------------------------------------------------------------------ Regeln am Speicher

    private static TripDatabase mem() throws Exception {
        TripDatabase db = new TripDatabase();
        db.initFuerTest("jdbc:h2:mem:angaben" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        return db;
    }

    private static TripRecord fahrt(TripDatabase db, long start) {
        TripRecord t = new TripRecord();
        t.startTime = start;
        t.endTime = start + 60_000;
        t.distanceKm = 12;
        t.id = db.insertTrip(t);
        return t;
    }

    @Test
    public void privatEntferntZweckUndOrteAuchAusDemProtokoll() throws Exception {
        TripDatabase db = mem();
        FahrtAngabenSpeicher.speichern(db, T0, dienst("Kunde").put("von", "Ortsname A").put("nach", "Ortsname B"), true, 1);
        FahrtAngaben a = FahrtAngabenSpeicher.speichern(db, T0 + 700, new JSONObject().put("art", "privat"), true, 2);   // ±1 s = dieselbe Fahrt
        assertEquals("", a.zweck + a.von + a.nach);
        assertEquals(1, FahrtAngabenSpeicher.lesen(db, 0, Long.MAX_VALUE / 2).size());
        for (FahrtAngaben.Aenderung x : FahrtAngabenSpeicher.protokoll(db, T0, T0)) {
            assertFalse((x.alt + x.neu).contains("Ortsname"));
        }
    }

    @Test
    public void orteLoeschenLeertAlles() throws Exception {
        TripDatabase db = mem();
        FahrtAngabenSpeicher.speichern(db, T0, dienst("Kunde").put("von", "Ortsname A"), true, 1);
        assertEquals(1, FahrtAngabenSpeicher.orteLoeschen(db));
        assertEquals(0, FahrtAngabenSpeicher.orteLoeschen(db));
        assertEquals("", FahrtAngabenSpeicher.lesen(db, T0, T0).get(T0).von);
        for (FahrtAngaben.Aenderung x : FahrtAngabenSpeicher.protokoll(db, T0, T0)) assertFalse(x.neu.contains("Ortsname"));
    }

    @Test
    public void geloeschteFahrt() throws Exception {
        TripDatabase db = mem();
        FahrtAngabenSpeicher.speichern(db, T0, dienst("Geheim"), false, 1);
        FahrtAngabenSpeicher.speichern(db, T0 + 50_000, new JSONObject().put("art", "privat"), false, 1);
        FahrtAngabenSpeicher.fahrtGeloescht(db, T0, 5);
        FahrtAngabenSpeicher.fahrtGeloescht(db, T0 + 50_000, 5);
        FahrtAngabenSpeicher.fahrtGeloescht(db, 77, 5);   // nie eingetragen
        assertTrue(FahrtAngabenSpeicher.lesen(db, T0, T0 + 50_000).isEmpty());
        List<FahrtAngaben.Aenderung> p = FahrtAngabenSpeicher.protokoll(db, T0, T0 + 50_000);
        assertEquals("geloescht", p.get(p.size() - 1).feld);
        for (FahrtAngaben.Aenderung x : p) {
            assertEquals(T0, x.startMs);
            assertFalse((x.alt + x.neu).contains("Geheim"));
        }
    }

    @Test
    public void sicherungNimmtZweckMitAberNieOrte() throws Exception {
        TripDatabase db = mem();
        fahrt(db, T0);
        fahrt(db, T0 + 100_000);
        FahrtAngabenSpeicher.speichern(db, T0, dienst("Kunde").put("von", "Ortsname A").put("nach", "Ortsname B"), true, 1);
        JSONArray s = db.exportTripsJson();
        assertFalse(s.toString().contains("Ortsname"));
        assertTrue(s.toString().contains("Kunde"));

        TripDatabase neu = mem();
        assertEquals(2, neu.importTripsJson(new JSONArray(s.toString())));
        assertEquals(0, neu.importTripsJson(new JSONArray(s.toString())));   // zweimal eingespielt
        TreeMap<Long, FahrtAngaben> m = FahrtAngabenSpeicher.lesen(neu, T0, T0 + 200_000);
        assertEquals(Collections.singleton(T0), m.keySet());
        assertEquals("Kunde", m.get(T0).zweck);
        assertEquals(2, FahrtAngabenSpeicher.protokoll(neu, T0, T0).size());

        // Vorhandene Eintragung gewinnt gegen die Sicherung
        FahrtAngabenSpeicher.speichern(neu, T0, dienst("Neuer Zweck"), false, 9);
        neu.importTripsJson(new JSONArray(s.toString()));
        assertEquals("Neuer Zweck", FahrtAngabenSpeicher.lesen(neu, T0, T0).get(T0).zweck);
    }

    @Test
    public void alteSicherungOhneAngabenUndUnsinn() throws Exception {
        TripDatabase db = mem();
        fahrt(db, T0);
        JSONArray s = db.exportTripsJson();
        s.getJSONObject(0).put("angaben", new JSONObject().put("art", "quatsch").put("zweck", "x"));
        TripDatabase neu = mem();
        assertEquals(1, neu.importTripsJson(s));
        assertTrue(FahrtAngabenSpeicher.lesen(neu, T0, T0).isEmpty());
    }

    @Test
    public void allesLoeschenLeertAuchDieAngaben() throws Exception {
        TripDatabase db = mem();
        fahrt(db, T0);
        FahrtAngabenSpeicher.speichern(db, T0, dienst("Kunde"), false, 1);
        assertTrue(db.resetAll() > 0);
        assertTrue(FahrtAngabenSpeicher.lesen(db, T0, T0).isEmpty());
        assertTrue(FahrtAngabenSpeicher.protokoll(db, T0, T0).isEmpty());
    }

    @Test
    public void ungueltigeArtSchreibtNichts() throws Exception {
        TripDatabase db = mem();
        assertNull(FahrtAngabenSpeicher.speichern(db, T0, new JSONObject().put("art", "x"), false, 1));
        assertTrue(FahrtAngabenSpeicher.protokoll(db, T0, T0).isEmpty());
    }
}
