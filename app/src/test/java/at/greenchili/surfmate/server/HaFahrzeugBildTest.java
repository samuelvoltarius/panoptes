package at.greenchili.surfmate.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

/**
 * 0.1.43.28 (HA-Prüfung 03.12.): Home Assistant zeigt das offizielle BYD-Fahrzeugbild. Die Integration ruft nach
 * Regel A nie {@code /api/vehicle/*} auf, deshalb gibt es dieselben Daten unter {@code /api/ha/v1/fahrzeugbild},
 * nur lesend, ohne neues Recht.
 */
public class HaFahrzeugBildTest {

    @Test
    public void pfad_nurLesend_fuerKopplungen() {
        assertTrue(ExternGuard.erlaubt("GET", HaApiHandler.FAHRZEUGBILD_PFAD));
        for (String m : new String[] {"POST", "PUT", "DELETE", "PATCH"}) {
            assertFalse(m, ExternGuard.erlaubt(m, HaApiHandler.FAHRZEUGBILD_PFAD));
        }
    }

    @Test
    public void block_zeigtAufDenHaPfad_nurWennEinBildDaIst() throws Exception {
        JSONObject mit = HaApiHandler.bildPfadFuerHa(new JSONObject().put("fahrzeugBild", "/api/vehicle/fahrzeugbild"));
        assertEquals("/api/ha/v1/fahrzeugbild", mit.getString("fahrzeugBild"));

        JSONObject ohne = HaApiHandler.bildPfadFuerHa(new JSONObject().put("fahrzeugBild", JSONObject.NULL));
        assertTrue(ohne.isNull("fahrzeugBild"));
        JSONObject leer = HaApiHandler.bildPfadFuerHa(new JSONObject());
        assertFalse(leer.has("fahrzeugBild"));
    }
}
