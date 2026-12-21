package at.greenchili.surfmate.server;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** 0.1.43.45: welche Anfrage hält das Gerät im Stand als „Fernzugriff“ wach? */
public class StandWachFernTest {

    @Test
    public void tabelle() {
        // kopplung, webSitzung, fernVoll, tailscaledRelay, loopback → zählt
        Object[][] t = {
                {true, false, false, false, false, false},   // HA/Cockpit/Handy-App über das Netz: nein (Abfragen)
                {true, false, false, true, true, false},     // Kopplung über Tailscale: nein
                {false, true, false, false, true, true},     // Web-Sitzung (Handy-Web, auch über Brücke)
                {false, false, true, false, true, true},     // Fern-Vollzugriff
                {false, false, false, true, true, true},     // Login über Tailscale (weitergereicht)
                {false, false, false, false, false, true},   // Login aus LAN/Tunnel
                {false, false, false, false, true, false},   // am Gerät selbst (App, Launcher, Bildschirm)
        };
        for (Object[] z : t) {
            assertEquals(java.util.Arrays.toString(z), z[5], StandWachFern.zaehlt((Boolean) z[0], (Boolean) z[1],
                    (Boolean) z[2], (Boolean) z[3], (Boolean) z[4]));
        }
    }
}
