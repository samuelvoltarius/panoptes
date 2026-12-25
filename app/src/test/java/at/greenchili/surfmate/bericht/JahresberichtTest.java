package at.greenchili.surfmate.bericht;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.fahrtenbuch.FahrtenbuchSeite;

import org.json.JSONObject;
import org.junit.Test;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.TimeZone;

public class JahresberichtTest {

    private static final TimeZone TZ = TimeZone.getTimeZone("Europe/Vienna");

    private static FahrtenbuchSeite.Fahrt f(String zeit, double km, double kwh) {
        FahrtenbuchSeite.Fahrt f = new FahrtenbuchSeite.Fahrt();
        f.start = LocalDateTime.parse(zeit).atZone(ZoneId.of("Europe/Vienna")).toInstant().toEpochMilli();
        f.ende = f.start + 3_600_000;
        f.km = km;
        f.kwh = kwh;
        return f;
    }

    @Test
    public void monateLaengsteFahrtUndLaengsterTag() throws Exception {
        List<FahrtenbuchSeite.Fahrt> l = Arrays.asList(f("2026-01-01T00:05:00", 10, 2), f("2026-07-04T08:00:00", 120, 18),
                f("2026-07-05T08:00:00", 90, 14), f("2026-07-05T18:00:00", 80, Double.NaN), f("2026-12-31T23:50:00", 5, 1));
        JSONObject o = Jahresbericht.bericht("2026", Arrays.asList(2025, 2026), true, l, Collections.<FahrtenbuchSeite.Fahrt>emptyList(),
                null, 12.4, TZ);
        assertEquals(305, o.getJSONObject("fahren").getDouble("km"), 0);
        assertEquals(12, o.getJSONArray("monate").length());
        assertEquals(10, o.getJSONArray("monate").getJSONObject(0).getDouble("km"), 0);
        assertEquals(290, o.getJSONArray("monate").getJSONObject(6).getDouble("km"), 0);
        assertEquals("2026-12", o.getJSONArray("monate").getJSONObject(11).getString("monat"));
        assertEquals(120, o.getJSONObject("laengsteFahrt").getDouble("km"), 0);
        assertEquals(170, o.getJSONObject("laengsterTag").getDouble("km"), 0);
        assertEquals(12, o.getInt("nichtAufgezeichnetKm"));
        assertTrue(o.isNull("vorjahr") && o.isNull("laden"));
    }

    @Test
    public void leeresJahrErfindetNichts() throws Exception {
        List<FahrtenbuchSeite.Fahrt> leer = Collections.emptyList();
        JSONObject o = Jahresbericht.bericht("2026", Collections.singletonList(2026), false, leer, leer, null, 0, TZ);
        assertTrue(o.isNull("laengsteFahrt") && o.isNull("laengsterTag") && o.isNull("nichtAufgezeichnetKm"));
        assertTrue(o.getJSONObject("fahren").isNull("kwhPro100km"));
        assertTrue(o.getJSONArray("monate").getJSONObject(3).isNull("kwhPro100km"));
    }

    @Test
    public void jahresgrenzen() {
        long[] a = Jahresbericht.jahr("2026", TZ), b = Jahresbericht.jahr("2027", TZ);
        assertEquals(a[1], b[0]);
        assertEquals(365L * 86_400_000, a[1] - a[0]);
        for (String s : new String[]{null, "", "26", "1999", "2101", "2026-01", "abcd"}) assertNull(Jahresbericht.jahr(s, TZ));
    }
}
