package at.greenchili.surfmate.ha;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.mqtt.TelemetryFieldCatalog;

import org.json.JSONObject;
import org.junit.Test;

/**
 * 0.1.43.25 Punkt 4: Ladegrenze und Ladeende laut BYD-Cloud kommen als eigene, nur lesende Werte nach HA –
 * getrennt vom steuerbaren {@code charge_cap_percent} und vom SoC-Halt {@code target_soc}.
 */
public class HaCloudZusatzTest {

    @Test
    public void eigeneSchluessel_publizierbar_undDurchDenFilter() throws Exception {
        assertTrue(TelemetryFieldCatalog.isPublishable("charge_limit_cloud"));
        assertTrue(TelemetryFieldCatalog.isPublishable("charge_end_cloud"));
        assertEquals("%", TelemetryFieldCatalog.get("charge_limit_cloud").unit);

        JSONObject t = HaZustand.telemetrie(new JSONObject()
                .put("charge_limit_cloud", 100).put("charge_end_cloud", "06:20"));
        assertEquals(100, t.getInt("charge_limit_cloud"));
        assertEquals("06:20", t.getString("charge_end_cloud"));
    }

    @Test
    public void rohFelderSindKeineHaSensoren() throws Exception {
        // Felder mit offener Bedeutung gibt es nur in /api/vehicle/state bzw. /api/ha/v1/daten (byd_cloud.roh),
        // nie in der MQTT-Telemetrie und damit nie als HA-Entität (keine Automation auf eine unbelegte Bedeutung).
        String mqtt = new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(
                "src/main/java/at/greenchili/surfmate/mqtt/MqttConnectionManager.java")),
                java.nio.charset.StandardCharsets.UTF_8);
        for (String n : at.greenchili.surfmate.byd.cloud.CloudZusatz.ROH_NAMEN) {
            assertFalse(n, mqtt.contains(n));
        }
        assertFalse(mqtt.contains("CloudZusatz.rohJson"));
    }
}
