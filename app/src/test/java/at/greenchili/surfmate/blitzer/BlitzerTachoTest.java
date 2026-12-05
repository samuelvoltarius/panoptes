package at.greenchili.surfmate.blitzer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.json.JSONObject;
import org.junit.Test;

/** 0.1.43.30: Blitzer-Hinweis im Tacho zaehlt nur die Entfernung der vorhandenen Warnung weiter (Testorte bei Graz). */
public class BlitzerTachoTest {

    static final double LAT = 47.07, LON = 15.44;
    static final long T = 2_000_000_000L;

    private static BlitzerTacho mitWarnung(int vmax) throws Exception {
        BlitzerWarner w = new BlitzerWarner();
        BlitzerWarner.Blitzer b = BlitzerWarnerTest.vorne("at", LAT, LON, vmax);
        BlitzerWarner.Warnung wn = w.pruefe(T, LAT, LON, 0.0, 100, false, java.util.Collections.singletonList(b));
        assertNotNull(wn);
        BlitzerTacho t = new BlitzerTacho();
        t.gewarnt(wn, wn.meter, T);
        return t;
    }

    @Test
    public void zaehltRunterUndEndetNachDemBlitzer() throws Exception {
        BlitzerTacho t = mitWarnung(50);
        JSONObject h = t.hinweis(T + 1000, LAT, LON, 0.0, T + 900);
        assertNotNull(h);
        assertEquals(440, h.getInt("meter"));
        assertEquals(50, h.getInt("limit"));
        assertFalse("keine Position", h.has("lat") || h.has("lon"));
        JSONObject n = t.hinweis(T + 8000, LAT + 0.0030, LON, 0.0, T + 7900);
        assertEquals(110, n.getInt("meter"));
        // vorbei: Blitzer hinter dem Auto
        assertNull(t.hinweis(T + 12000, LAT + 0.0050, LON, 0.0, T + 11900));
        assertNull("bleibt weg", t.hinweis(T + 13000, LAT, LON, 0.0, T + 12900));
    }

    @Test
    public void ohneLimitOhneFrischePositionUndZeitgrenze() throws Exception {
        BlitzerTacho t = mitWarnung(0);
        JSONObject h = t.hinweis(T + 1000, LAT, LON, Double.NaN, T + 900);
        assertFalse("Limit 0 = unbekannt", h.has("limit"));
        assertNull("alte Position", t.hinweis(T + 30_000, LAT, LON, 0.0, T + 1000));
        assertNull("nach 2 min Schluss", t.hinweis(T + BlitzerTacho.MAX_MS + 1, LAT, LON, 0.0, T + BlitzerTacho.MAX_MS));
    }

    @Test
    public void abgebogenBeendetDenHinweis() throws Exception {
        BlitzerTacho t = mitWarnung(70);
        // weit weg (abgebogen, Abstand waechst ueber Start + 250 m)
        assertNull(t.hinweis(T + 5000, LAT - 0.0030, LON, -1, T + 4900));
    }
}
