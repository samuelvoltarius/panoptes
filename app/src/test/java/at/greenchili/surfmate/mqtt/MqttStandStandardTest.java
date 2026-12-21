package at.greenchili.surfmate.mqtt;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/** 0.1.43.45 (Hebel 7): im Stand ohne gesetztes parkedIntervalSeconds höchstens einmal je 60 s statt alle 5 s. */
public class MqttStandStandardTest {

    private static MqttConnectionConfig cfg(int min, int max, int parked, int charging) throws Exception {
        return MqttConnectionConfig.fromJson(new JSONObject().put("minIntervalSeconds", min)
                .put("maxIntervalSeconds", max).put("parkedIntervalSeconds", parked)
                .put("chargingIntervalSeconds", charging));
    }

    @Test
    public void tabelle() throws Exception {
        // min, max, parked, charging, accOn, laden → effMin, effMax
        int[][] t = {
                {5, 300, 0, 0, 1, 0, 5, 300},      // Fahrt: unverändert
                {5, 300, 0, 0, 0, 0, 60, 300},     // Stand, nicht gesetzt: 60 s
                {5, 300, 120, 0, 0, 0, 5, 120},    // Stand, vom Nutzer gesetzt: Vorrang (bisher)
                {5, 300, 0, 0, 0, 1, 5, 300},      // Laden im Stand: unverändert
                {5, 300, 0, 30, 0, 1, 5, 30},      // Laden mit eigenem Wert
                {90, 300, 0, 0, 0, 0, 90, 300},    // Nutzer-Untergrenze über 60 bleibt
                {5, 30, 0, 0, 0, 0, 60, 60},       // Herzschlag nie unter der Untergrenze
        };
        for (int[] z : t) {
            MqttConnectionConfig c = cfg(z[0], z[1], z[2], z[3]);
            String n = java.util.Arrays.toString(z);
            assertEquals(n, z[6], c.effectiveMinIntervalSeconds(z[4] == 1, z[5] == 1));
            assertEquals(n, z[7], c.effectiveMaxIntervalSeconds(z[4] == 1, z[5] == 1));
        }
    }

    @Test
    public void publisherNutztStandUntergrenze() throws Exception {
        String p = new String(Files.readAllBytes(Paths.get(
                "src/main/java/at/greenchili/surfmate/mqtt/MqttPublisherService.java")), StandardCharsets.UTF_8);
        assertTrue(p.contains("config.effectiveMinIntervalSeconds(carOn, charging)"));
    }
}
