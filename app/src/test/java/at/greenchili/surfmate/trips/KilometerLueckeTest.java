package at.greenchili.surfmate.trips;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

public class KilometerLueckeTest {

    private static TripRecord f(long start, long ende, double odoVon, double odoBis, double km) {
        TripRecord t = new TripRecord();
        t.startTime = start;
        t.endTime = ende;
        t.odometerStartKm = odoVon;
        t.odometerEndKm = odoBis;
        t.distanceKm = km;
        return t;
    }

    private static List<KilometerLuecke> finde(TripRecord... t) {
        return KilometerLuecke.finde(Arrays.asList(t));
    }

    @Test
    public void lueckeZwischenZweiFahrten() {
        List<KilometerLuecke> l = finde(f(300, 400, 140, 150, 10), f(100, 200, 100, 110, 10));   // Reihenfolge egal
        assertEquals(1, l.size());
        assertEquals(30, l.get(0).km(), 0.001);
        assertEquals(200, l.get(0).vonMs);
        assertEquals(300, l.get(0).bisMs);
    }

    @Test
    public void lueckenlosUndRundungErgebenNichts() {
        assertTrue(finde(f(1, 2, 100, 110, 10), f(3, 4, 110, 120, 10)).isEmpty());
        assertTrue(finde(f(1, 2, 100, 110, 10), f(3, 4, 111.6, 120, 8)).isEmpty());
        assertTrue(finde().isEmpty());
        assertTrue(finde(f(1, 2, 100, 110, 10)).isEmpty());
    }

    @Test
    public void fahrtOhneKilometerstandZaehltMitGpsStrecke() {
        // 50 km ohne Stand dazwischen, Stand passt: keine Lücke (auch mit 8 % GPS-Abweichung)
        assertTrue(finde(f(1, 2, 100, 110, 10), f(3, 4, 0, 0, 50), f(5, 6, 164, 170, 6)).isEmpty());
        // 50 km ohne Stand, aber 100 km mehr am Zähler
        List<KilometerLuecke> l = finde(f(1, 2, 100, 110, 10), f(3, 4, 0, 0, 50), f(5, 6, 210, 220, 10));
        assertEquals(1, l.size());
        assertEquals(50, l.get(0).km(), 0.001);
        assertEquals(4, l.get(0).vonMs);
    }

    @Test
    public void endeUnbekanntNimmtStartUndStrecke() {
        assertTrue(finde(f(1, 2, 100, 0, 30), f(3, 4, 131, 140, 9)).isEmpty());
        assertEquals(1, finde(f(1, 2, 100, 0, 30), f(3, 4, 160, 170, 10)).size());
    }

    @Test
    public void falscheWerteErgebenKeineLuecke() {
        assertTrue(finde(f(1, 2, 50_000, 50_010, 10), f(3, 4, 31_000, 31_010, 10)).isEmpty());        // sinkt
        assertTrue(finde(f(1, 2, 31_000, 31_010, 10), f(3, 4, 60_000, 60_010, 10)).isEmpty());        // Sprung
        assertTrue(finde(f(1, 2, 100, 110, 10), f(3, 4, Double.NaN, -1, 5)).isEmpty());
        // nach dem falschen Wert geht es mit dem neuen Ausgangspunkt weiter
        assertEquals(1, finde(f(1, 2, 50_000, 50_010, 10), f(3, 4, 31_000, 31_010, 10), f(5, 6, 31_050, 31_060, 10)).size());
    }

    @Test
    public void laufendeFahrtMeldetDieLueckeSofort() {
        List<KilometerLuecke> l = finde(f(1, 2, 100, 110, 10), f(3, 0, 125, 0, 4));
        assertEquals(1, l.size());
        assertEquals(15, l.get(0).km(), 0.001);
    }
}
