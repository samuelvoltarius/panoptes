package at.greenchili.surfmate.sim;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.util.Calendar;
import java.util.TimeZone;

/** P3: mobile Daten selbst zählen; Anbieter-Rest ehrlich „nicht verfügbar“. */
public class SimZaehlerTest {

    private static final TimeZone TZ = TimeZone.getTimeZone("Europe/Vienna");

    private static long tag(int jahr, int monat, int t, int std) {
        Calendar c = Calendar.getInstance(TZ);
        c.clear();
        c.set(jahr, monat - 1, t, std, 0, 0);
        return c.getTimeInMillis();
    }

    @Test
    public void zeitraumNachStichtag() {
        assertEquals(tag(2026, 12, 1, 0), SimZaehler.zeitraumBeginn(tag(2026, 12, 6, 12), 1, TZ));
        assertEquals(tag(2026, 11, 15, 0), SimZaehler.zeitraumBeginn(tag(2026, 12, 6, 12), 15, TZ));
        assertEquals(tag(2026, 12, 15, 0), SimZaehler.zeitraumBeginn(tag(2026, 12, 20, 12), 15, TZ));
        assertEquals(tag(2025, 12, 28, 0), SimZaehler.zeitraumBeginn(tag(2026, 1, 3, 1), 31, TZ));
    }

    @Test
    public void zaehltZuwachsUndNeustart() {
        SimZaehler z = new SimZaehler();
        long t = tag(2026, 12, 6, 10);
        z.schritt(1000, t, 1, TZ);           // erster Stand = nur Basis
        assertEquals(0, z.verbraucht());
        z.schritt(5000, t + 300_000, 1, TZ);
        assertEquals(4000, z.verbraucht());
        z.schritt(700, t + 600_000, 1, TZ);  // Neustart: Zähler kleiner → neuer Stand zählt ganz
        assertEquals(4700, z.verbraucht());
        z.schritt(-1, t + 900_000, 1, TZ);   // nicht lesbar: nichts
        assertEquals(4700, z.verbraucht());
    }

    @Test
    public void neuerZeitraumSetztZurueck() {
        SimZaehler z = new SimZaehler();
        z.schritt(0, tag(2026, 11, 30, 10), 1, TZ);
        z.schritt(10_000, tag(2026, 11, 30, 11), 1, TZ);
        assertEquals(10_000, z.verbraucht());
        z.schritt(12_000, tag(2026, 12, 1, 1), 1, TZ);
        assertEquals(2_000, z.verbraucht());
    }

    @Test
    public void restUndAntwortEhrlich() throws Exception {
        assertEquals(-1, SimZaehler.rest(0, 5));
        assertEquals(0, SimZaehler.rest(1, 5L * 1024 * 1024));
        assertEquals(1024L * 1024 - 10, SimZaehler.rest(1, 10));
        SimZaehler z = SimZaehler.laden(new JSONObject().put("verbraucht", 100).put("zeitraumStart", 5).put("seitMs", 5));
        JSONObject a = z.antwort(true, 0, 1, "bereit", null);
        assertTrue(a.isNull("anbieterRest"));
        assertEquals("nicht_verfuegbar", a.getString("anbieterRestGrund"));
        assertTrue(a.isNull("restGeschaetztBytes"));
        assertEquals(100, a.getLong("verbrauchtBytes"));
        JSONObject b = z.antwort(false, 10, 1, "fehlt", "X");
        assertTrue(b.isNull("verbrauchtBytes"));
        assertFalse(b.getBoolean("zaehlbar"));
        assertEquals(z.speichern().toString(), SimZaehler.laden(z.speichern()).speichern().toString());
    }
}
