package at.greenchili.surfmate.byd;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

/**
 * 0.1.43.28 (HA-Prüfung 03.12.2026): Nach einem Neuaufbau kam einmal 1023 km statt 150 km bis nach Home Assistant.
 * Die Schienen-Platzhalter der elektrischen Reichweite werden an der Quelle verworfen – im Schnappschuss (Builder),
 * beim Wiederherstellen, in der SDK-Prüfung und in der Cloud. Echte Werte knapp daneben bleiben.
 */
public class ReichweitePlatzhalterTest {

    @Test
    public void platzhalter_erkannt_echteWerteNicht() {
        for (int p : new int[] {1023, 2046, 2047, 4095, 65534, 65535}) {
            assertTrue(String.valueOf(p), BydVehicleData.reichweitePlatzhalter(p));
        }
        for (int ok : new int[] {0, 1, 150, 511, 1000, 1022, 1024, 2000}) {
            assertFalse(String.valueOf(ok), BydVehicleData.reichweitePlatzhalter(ok));
        }
    }

    @Test
    public void builder_meldetPlatzhalterNieAlsKm() {
        BydVehicleData.Builder b = new BydVehicleData.Builder().elecRangeKm(1023);
        assertEquals(BydVehicleData.UNAVAILABLE, b.build().elecRangeKm);
        assertEquals(150, new BydVehicleData.Builder().elecRangeKm(150).build().elecRangeKm);
        assertEquals(1022, new BydVehicleData.Builder().elecRangeKm(1022).build().elecRangeKm);
    }

    @Test
    public void sdkPruefung_verwirftPlatzhalter_dannRueckfall() {
        assertFalse(BydDataCollector.isPlausibleElectricRange(1023));
        assertFalse(BydDataCollector.isPlausibleElectricRange(2047));
        assertTrue(BydDataCollector.isPlausibleElectricRange(150));
        assertTrue(BydDataCollector.isPlausibleElectricRange(1022));
    }

    @Test
    public void gespeicherterPlatzhalter_kommtNichtZurueck() throws Exception {
        BydVehicleData echt = new BydVehicleData.Builder().elecRangeKm(150).build();
        JSONObject j = echt.toJson();
        j.getJSONObject("range").put("elecKm", 1023);
        assertEquals(BydVehicleData.UNAVAILABLE, BydVehicleData.fromJson(j).elecRangeKm);
    }
}
