package at.greenchili.surfmate.byd.cloud;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

/** 0.1.43.25 Punkt 1: Wochenkurve aus dem Energy-Endpunkt (Werte wie im geschwärzten pyBYD-Abgleich). */
public class EnergieWocheTest {

    private static JSONObject antwort(Object[] selbst, Object[] modell, String einheit) throws Exception {
        JSONObject o = new JSONObject();
        o.put("selfGraph", new JSONObject().put("energyConsumption", new JSONArray(selbst))
                .put("energyConsumptionUnit", einheit));
        if (modell != null) {
            o.put("autoModelGraph", new JSONObject().put("energyConsumption", new JSONArray(modell))
                    .put("energyConsumptionUnit", einheit));
        }
        o.put("cumulativeEnergyConsumption", new JSONObject().put("avgEvConsumption", "15.9"));
        return o;
    }

    @Test
    public void beispielAusDemAbgleich() throws Exception {
        JSONObject w = EnergieWoche.auswerten(antwort(
                new Object[] {22.3, 0, 18.5, 0, 0, 17.3, 19.4},
                new Object[] {16.0, 16.1, 16.2, 16.2, 16.1, 16.1, 16.1}, "kW·h/100km"), 42L);
        JSONArray s = w.getJSONArray("selbst");
        assertEquals(7, s.length());
        assertEquals(22.3, s.getDouble(0), 0.0);
        assertTrue("0 = nicht gefahren", s.isNull(1));
        assertEquals(19.4, s.getDouble(6), 0.0);
        assertEquals(4, w.getInt("tageMitFahrt"));
        assertEquals(19.4, w.getDouble("selbstSchnitt"), 0.0);   // (22.3+18.5+17.3+19.4)/4 = 19.375
        assertEquals(16.1, w.getDouble("modellSchnitt"), 0.0);
        assertEquals(42L, w.getLong("stand"));
        assertEquals("kWh/100 km", w.getString("einheit"));
    }

    @Test
    public void modellAusNullen_keinVergleich() throws Exception {
        JSONObject w = EnergieWoche.auswerten(antwort(new Object[] {18.0, 0, 0, 0, 0, 0, 0},
                new Object[] {0, 0, 0, 0, 0, 0, 0}, "kW·h/100km"), 1L);
        assertTrue(w.isNull("modell"));
        assertTrue(w.isNull("modellSchnitt"));
        assertEquals(18.0, w.getDouble("selbstSchnitt"), 0.0);
    }

    @Test
    public void textwerteMinusEinsUndUnplausibles_sindNull() throws Exception {
        JSONObject w = EnergieWoche.auswerten(antwort(new Object[] {"17.5", "--", -1, 255, 309.6, "x", 4.0},
                null, "kWh/100km"), 1L);
        JSONArray s = w.getJSONArray("selbst");
        assertEquals(17.5, s.getDouble(0), 0.0);
        for (int i = 1; i < 7; i++) assertTrue("Tag " + i, s.isNull(i));
        assertTrue(w.isNull("modell"));
    }

    @Test
    public void ohneFahrtOderFremdeEinheit_null() throws Exception {
        assertNull(EnergieWoche.auswerten(antwort(new Object[] {0, 0, 0, 0, 0, 0, 0}, null, "kW·h/100km"), 1L));
        assertNull("Verbrenner-Sicht", EnergieWoche.auswerten(
                antwort(new Object[] {6.5, 7.0}, null, "L/100km"), 1L));
        assertNull(EnergieWoche.auswerten(new JSONObject(), 1L));
        assertNull(EnergieWoche.auswerten(null, 1L));
    }
}
