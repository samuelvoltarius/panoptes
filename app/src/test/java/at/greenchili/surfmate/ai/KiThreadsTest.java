package at.greenchili.surfmate.ai;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.einstellungen.Feld;
import at.greenchili.surfmate.einstellungen.Katalog;

import org.json.JSONObject;
import org.junit.Test;

/** 0.1.43.51: ein Hilfsthread für die Erkennung, umschaltbar auf den alten Wert. */
public class KiThreadsTest {

    private static JSONObject mit(Object wert) throws Exception {
        return new JSONObject().put("surveillance", new JSONObject().put(KiThreads.SCHALTER, wert));
    }

    @Test
    public void nurDieBeidenWerte() throws Exception {
        assertEquals(1, KiThreads.anzahl(null));
        assertEquals(1, KiThreads.anzahl(new JSONObject()));
        assertEquals(1, KiThreads.anzahl(mit("1")));
        assertEquals(4, KiThreads.anzahl(mit("4")));
        assertEquals(4, KiThreads.anzahl(mit(4)));
        for (Object o : new Object[] {"0", "8", "viele", -4, JSONObject.NULL, true}) {
            assertEquals(String.valueOf(o), 1, KiThreads.anzahl(mit(o)));
        }
    }

    @Test
    public void schalterErweitertMitNeustart() {
        Feld f = Katalog.finde(Katalog.felder(new Katalog.Kontext()), "surveillance.kiThreads");
        assertEquals("1", f.standard);
        assertEquals(2, f.optionen.size());
        assertTrue(f.erweitert && f.neustartNoetig);
    }
}
