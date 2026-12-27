package at.greenchili.surfmate.pflege;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.testutil.Quelltext;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.file.Paths;

/** 0.1.43.59: Service-Rest laut Auto; nie raten, selten lesen. */
public class ServiceRestTest {

    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    static final String ZEILEN = "Row: 0 _id=1, key=travel_points_elec, value=1,2;3,4\n"
            + "Row: 1 _id=12, key=car_status_maintenance_time, value=213\r\n"
            + "Row: 2 _id=13, key=car_status_maintenance_mile, value=28373\n";

    static String zeile(String name, int wert) {
        return "Row: 9 key=" + name + ", value=" + wert + "\n";
    }

    static String kurz(String ausgabe) {
        ServiceRest s = ServiceRest.ausAusgabe(ausgabe, 1);
        return s == null ? null : s.tage + "/" + s.km;
    }

    @Test
    public void zeilenUndSpalten() {
        assertEquals("213/28373", kurz(ZEILEN));
        assertEquals("213/28373", kurz("Row: 0 _id=1, car_status_maintenance_time=213, car_status_maintenance_mile=28373"));
        assertEquals("ohne Spalte value die einzige Zahl", "213/28373",
                kurz("Row: 0 _id=4, key=car_status_maintenance_time, status=213\nRow: 1 _id=5, key=car_status_maintenance_mile, status=28373"));
    }

    @Test
    public void nichtEindeutigOderKaputt_nichts() {
        for (String s : new String[]{null, "", "No result found.", "Error while accessing provider:com.byd.carStatusProvider",
                "Row: 0 name=car_status_maintenance_time, value=NULL", "Row: 0 name=car_status_maintenance_time, value=",
                "Row: 0 name=car_status_maintenance_time, a=213, b=4", "Row: 0 name=car_status_maintenance_time, value=21.5",
                "Row: 0 name=car_status_maintenance_time_max, value=213", "Row: 0 name=car_status_maintenance_time, value=99999999999",
                "Row: 0 name=car_status_maintenance_time, value=213\nRow: 1 name=car_status_maintenance_time, value=214"}) {
            assertNull(String.valueOf(s), kurz(s));
        }
    }

    @Test
    public void unsinnFaelltWeg_derAndereWertBleibt() {
        assertEquals("null/28373", kurz(ZEILEN.replace("=213", "=-1")));
        assertEquals("null/28373", kurz(ZEILEN.replace("=213", "=65535")));
        assertEquals("213/null", kurz(ZEILEN.replace("=28373", "=100001")));
        assertEquals("BYDs Marke für nicht benutzt", "null/28373", kurz(ZEILEN.replace("=213", "=991")));
        assertEquals("213/null", kurz(ZEILEN.replace("=28373", "=20001")));
        assertEquals("213/null", kurz(ZEILEN.replace("=28373", "=34001")));
        assertNull(ServiceRest.aus(-1, 1_048_575, 1));
        assertNull(ServiceRest.aus(null, null, 1));
    }

    @Test
    public void nullUndIntervall() {
        String null0 = zeile("car_status_maintenance_time", 0) + zeile("car_status_maintenance_mile", 0);
        assertNull("nie gesetzt ist nicht fällig", kurz(null0));
        assertNull(kurz(null0 + zeile("maintenance_time_switch_state", 0) + zeile("maintenance_mile_switch_state", 0)));
        assertEquals("0/null", kurz(null0 + zeile("maintenance_time_switch_state", 1)));
        assertEquals("213/28373", kurz(ZEILEN + zeile("set_car_status_maintenance_mile", 29500) + zeile("set_car_status_maintenance_time", 360)));
        assertEquals("mehr als das Intervall", "213/null", kurz(ZEILEN + zeile("set_car_status_maintenance_mile", 15000)));
        assertEquals("Hybrid-Zähler gilt", "213/null", kurz(ZEILEN + zeile("maintenance_mile_switch_state", 2)));
    }

    @Test
    public void stufen() {
        assertEquals("ok", ServiceRest.aus(31, 1001, 1).stufe());
        assertEquals("bald", ServiceRest.aus(30, 28373, 1).stufe());
        assertEquals("bald", ServiceRest.aus(213, 1000, 1).stufe());
        assertEquals("faellig", ServiceRest.aus(0, 28373, 1).stufe());
        assertEquals("faellig", ServiceRest.aus(213, 0, 1).stufe());
        assertEquals("ok", ServiceRest.aus(213, null, 1).stufe());
    }

    @Test
    public void jsonHinUndZurueck() throws Exception {
        ServiceRest s = ServiceRest.ausJson(ServiceRest.aus(213, null, 77).alsJson());
        assertEquals(Integer.valueOf(213), s.tage);
        assertNull(s.km);
        assertEquals(77, s.stand);
        assertTrue(s.alsJson().isNull("restKm"));
        assertNull(ServiceRest.ausJson(new org.json.JSONObject()));
        assertNull(ServiceRest.ausJson(null));
    }

    String antwort = ZEILEN;
    int gelesen;

    ServiceRestLeser leser(File basis) {
        return new ServiceRestLeser(basis, () -> {
            gelesen++;
            if ("wirf".equals(antwort)) throw new java.io.IOException("weg");
            return antwort;
        });
    }

    @Test
    public void nurBeiAutoAn_undSelten() {
        long t = 1_800_000_000_000L;
        ServiceRestLeser l = leser(tmp.getRoot());
        assertFalse(l.takt(t, false));
        assertEquals(0, gelesen);
        assertNull(l.jetzt(t));
        assertTrue(l.takt(t, true));
        assertEquals(Integer.valueOf(213), l.jetzt(t).tage);
        assertFalse(l.takt(t + ServiceRestLeser.TAKT_MS - 1, true));
        assertFalse(l.takt(t + ServiceRestLeser.TAKT_MS, false));
        assertTrue(l.takt(t + ServiceRestLeser.TAKT_MS, true));
        assertEquals(2, gelesen);
    }

    @Test
    public void fehlschlagBehaeltDenStand_unsinnLoeschtIhn_altVerfaellt() {
        long t = 1_800_000_000_000L;
        ServiceRestLeser l = leser(tmp.getRoot());
        l.takt(t, true);
        assertEquals("nach Neustart noch da", Integer.valueOf(28373), leser(tmp.getRoot()).jetzt(t + 1000).km);
        t += ServiceRestLeser.TAKT_MS;
        antwort = "wirf";
        assertTrue(l.takt(t, true));
        assertFalse("nicht gleich wieder", l.takt(t + 60_000, true));
        antwort = null;
        t += ServiceRestLeser.FEHLER_MS;
        assertTrue(l.takt(t, true));
        assertEquals(Integer.valueOf(213), l.jetzt(t).tage);
        assertNull("zu alt", l.jetzt(t + ServiceRest.GILT_MS));
        antwort = "No result found.";
        assertTrue(l.takt(t + ServiceRestLeser.FEHLER_MS, true));
        assertNull(l.jetzt(t));
        assertFalse(new File(tmp.getRoot(), ServiceRestLeser.DATEI).exists());
    }

    @Test
    public void kaputteDatei_nichts() throws Exception {
        java.nio.file.Files.write(new File(tmp.getRoot(), ServiceRestLeser.DATEI).toPath(), "{kaputt".getBytes("UTF-8"));
        assertNull(leser(tmp.getRoot()).jetzt(1));
    }

    @Test
    public void apiFeldOhneWertWeggelassen_undNurLesen() throws Exception {
        String api = Quelltext.lies(Paths.get("src/main/java/at/greenchili/surfmate/server/VehicleControlApiHandler.java"));
        assertTrue(api.contains("if (service != null) response.put(\"service\", service);"));
        String l = Quelltext.lies(Paths.get("src/main/java/at/greenchili/surfmate/pflege/ServiceRestLeser.java"));
        assertTrue(l.contains("ShellFrist.lauf(\"content\", \"query\", \"--uri\", ServiceRest.URI)"));
    }
}
