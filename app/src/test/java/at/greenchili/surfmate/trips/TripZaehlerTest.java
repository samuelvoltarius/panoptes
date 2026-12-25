package at.greenchili.surfmate.trips;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

public class TripZaehlerTest {

    private static TripRecord f(long start, double km, double kwh, double kosten) {
        TripRecord t = new TripRecord();
        t.startTime = start;
        t.endTime = start + 600_000;
        t.durationSeconds = 600;
        t.distanceKm = km;
        t.energyPerKm = km > 0 ? kwh / km : 0;
        t.tripCost = kosten;
        t.currency = "€";
        t.rateSource = kosten > 0 ? "config" : "fehlt";
        return t;
    }

    @Test
    public void zaehltNurFahrtenSeitDemStart() throws Exception {
        JSONObject z = TripZaehler.start(null, 1000, 0);
        JSONObject s = TripZaehler.stand(z, Arrays.asList(f(500, 99, 20, 5), f(1000, 40, 6, 2), f(2000, 60, 9, 0)), 0);
        assertEquals(100, s.getDouble("km"), 0);
        assertEquals(2, s.getInt("fahrten"));
        assertEquals(15, s.getDouble("kwh"), 0);
        assertEquals(15, s.getDouble("kwhPro100km"), 0);
        assertEquals(2, s.getDouble("kosten"), 0);
        assertEquals(1, s.getInt("ohnePreis"));
        assertEquals(1200, s.getLong("sekunden"));
        assertFalse(s.getBoolean("rueckgaengig"));
    }

    @Test
    public void kilometerstandZaehltAuchNichtAufgezeichnetes() throws Exception {
        JSONObject z = TripZaehler.start(null, 1000, 5000);
        assertEquals(130, TripZaehler.stand(z, Collections.singletonList(f(1000, 40, 6, 2)), 5130).getDouble("km"), 0);
        // unlesbar, gesunken oder kleiner als die aufgezeichneten Fahrten: Summe der Fahrten
        for (double km : new double[]{-1, 0, Double.NaN, 4000, 5010, 900_000}) {
            assertEquals("" + km, 40, TripZaehler.stand(z, Collections.singletonList(f(1000, 40, 6, 2)), km).getDouble("km"), 0);
        }
    }

    @Test
    public void neuStartenUndEinmalZurueck() throws Exception {
        JSONObject a = TripZaehler.start(null, 1000, 5000);
        JSONObject b = TripZaehler.start(a, 9000, 5200);
        assertTrue(TripZaehler.stand(b, Collections.<TripRecord>emptyList(), 5200).getBoolean("rueckgaengig"));
        JSONObject z = TripZaehler.zurueck(b);
        assertEquals(1000, z.getLong("seit"));
        assertEquals(5000, z.getDouble("km"), 0);
        assertNull(TripZaehler.zurueck(z));
        assertNull(TripZaehler.zurueck(null));
    }

    @Test
    public void ohneStartUndOhneWerteNichtsErfinden() throws Exception {
        assertEquals(1, TripZaehler.stand(null, Collections.singletonList(f(1, 5, 1, 1)), 100).length());
        JSONObject s = TripZaehler.stand(TripZaehler.start(null, 1000, 0), Collections.<TripRecord>emptyList(), 0);
        assertTrue(s.isNull("kwh") && s.isNull("kosten") && s.isNull("kwhPro100km"));
        // laufende Fahrt (Ende 0) zählt noch nicht
        TripRecord l = f(2000, 10, 2, 1);
        l.endTime = 0;
        assertEquals(0, TripZaehler.stand(TripZaehler.start(null, 1000, 0), Collections.singletonList(l), 0).getInt("fahrten"));
    }

    @Test
    public void verschiedeneWaehrungenNichtSummieren() throws Exception {
        TripRecord chf = f(2000, 10, 2, 3);
        chf.currency = "CHF";
        assertTrue(TripZaehler.stand(TripZaehler.start(null, 1000, 0), Arrays.asList(f(1000, 10, 2, 1), chf), 0).isNull("kosten"));
    }

    @Test
    public void nurZweiZaehler() {
        assertEquals("trip1", TripZaehler.schluessel(1));
        assertNull(TripZaehler.schluessel(3));
    }
}
