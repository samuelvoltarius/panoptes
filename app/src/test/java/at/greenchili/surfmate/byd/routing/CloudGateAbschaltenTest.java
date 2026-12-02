package at.greenchili.surfmate.byd.routing;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.byd.BydVehicleData;

import org.junit.After;
import org.junit.Test;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * 0.1.43.25 (Befund 02.12., 23:34: CLOSEAIR {@code blocked(cloud_gate_state_stale, age=63241ms)}, Klima lief weiter):
 * Abschalt-Befehle scheitern nicht mehr an einem veralteten Nachweis – es wird genau einmal frisch gelesen. Die Regel
 * bleibt: nur bei belegtem „Auto aus“. EIN-Befehle bleiben streng und lesen nicht nach.
 */
public class CloudGateAbschaltenTest {

    private static final long NOW = 1_800_000_000_000L;

    @After
    public void zurueck() {
        CloudPowerGate.fuerTest(null);
    }

    private static CloudPowerGate.LiveLeser leser(final int wert, final AtomicInteger zaehler) {
        return () -> {
            zaehler.incrementAndGet();
            return wert;
        };
    }

    @Test
    public void closeair_63sAlt_frischGelesen_erlaubt_einmalGelesen() {
        AtomicInteger n = new AtomicInteger();
        CloudPowerGate.Decision alt = CloudPowerGate.evaluate("climate-remote-off", 0, NOW - 63_241L, true, false, NOW);
        assertFalse(alt.allowed);
        assertEquals(CloudPowerGate.REASON_STATE_STALE, alt.reasonKey);

        CloudPowerGate.Decision neu = CloudPowerGate.mitFrischerLesung("climate-remote-off", alt, true,
                true, false, leser(0, n), NOW);
        assertTrue(neu.allowed);
        assertEquals(0L, neu.ageMs);
        assertEquals("genau eine Lesung", 1, n.get());
    }

    @Test
    public void openair_altBleibtBlockiert_ohneNachlesen() {
        AtomicInteger n = new AtomicInteger();
        CloudPowerGate.Decision alt = CloudPowerGate.evaluate("climate-remote-on", 0, NOW - 200_000L, true, false, NOW);
        assertFalse(alt.allowed);
        CloudPowerGate.Decision neu = CloudPowerGate.mitFrischerLesung("climate-remote-on", alt, false,
                true, false, leser(0, n), NOW);
        assertSame(alt, neu);
        assertFalse(neu.allowed);
        assertEquals(0, n.get());
    }

    @Test
    public void frischGelesenAutoAn_bleibtBlockiert() {
        AtomicInteger n = new AtomicInteger();
        CloudPowerGate.Decision alt = CloudPowerGate.evaluate("climate-remote-off", 0, NOW - 63_000L, true, false, NOW);
        CloudPowerGate.Decision neu = CloudPowerGate.mitFrischerLesung("climate-remote-off", alt, true,
                true, false, leser(2, n), NOW);
        assertFalse("laufendes Auto nie per CLOSEAIR (Vorfall 13.10.)", neu.allowed);
        assertEquals(CloudPowerGate.REASON_CAR_ON, neu.reasonKey);
    }

    @Test
    public void lesenScheitert_alteAblehnungBleibt() {
        CloudPowerGate.Decision alt = CloudPowerGate.evaluate("climate-off", 0, NOW - 70_000L, true, false, NOW);
        CloudPowerGate.Decision neu = CloudPowerGate.mitFrischerLesung("climate-off", alt, true, true, false,
                () -> BydVehicleData.UNAVAILABLE, NOW);
        assertSame(alt, neu);
        CloudPowerGate.Decision wirft = CloudPowerGate.mitFrischerLesung("climate-off", alt, true, true, false,
                () -> { throw new IllegalStateException("kein Gerät"); }, NOW);
        assertSame(alt, wirft);
    }

    @Test
    public void accAn_odUnlock_werdenNieDurchNachlesenFrei() {
        AtomicInteger n = new AtomicInteger();
        CloudPowerGate.Decision acc = CloudPowerGate.evaluate("climate-remote-off", 0, NOW - 70_000L, true, true, NOW);
        assertSame(acc, CloudPowerGate.mitFrischerLesung("climate-remote-off", acc, true, true, true, leser(0, n), NOW));
        CloudPowerGate.Decision unlock = CloudPowerGate.evaluate("unlock", 0, NOW, true, false, NOW);
        assertSame(unlock, CloudPowerGate.mitFrischerLesung("unlock", unlock, true, true, false, leser(0, n), NOW));
        assertEquals(0, n.get());
    }

    @Test
    public void evaluateLive_abschaltenLiestNach_einschaltenNicht() {
        // JVM: kein Fahrzeugspeicher → „unbekannt“; der Leser liefert „aus“
        AtomicInteger n = new AtomicInteger();
        CloudPowerGate.fuerTest(leser(0, n));
        assertTrue(CloudPowerGate.evaluateLive("climate-remote-off").allowed);
        assertEquals(1, n.get());
        assertFalse(CloudPowerGate.evaluateLive("climate-remote-on").allowed);
        assertFalse(CloudPowerGate.evaluateLive("battery-heat", false).allowed);
        assertEquals("EIN liest nie nach", 1, n.get());
        assertTrue(CloudPowerGate.evaluateLive("battery-heat", true).allowed);
        assertEquals(2, n.get());
    }

    @Test
    public void befehleKennenIhreRichtung() {
        assertTrue(new VehicleCommandRouter.ClimateRemoteOffCommand().sicherAus());
        assertFalse(new VehicleCommandRouter.ClimateRemoteOnCommand(25, 10).sicherAus());
        assertTrue(new VehicleCommandRouter.BatteryHeatCommand(false).sicherAus());
        assertFalse(new VehicleCommandRouter.BatteryHeatCommand(true).sicherAus());
        assertTrue(new VehicleCommandRouter.SeatHeatCommand(0, 0, 0, 0, 0, 0).sicherAus());
        assertFalse(new VehicleCommandRouter.SeatHeatCommand(0, 2, 2, 0, 0, 0).sicherAus());
        assertTrue(new VehicleCommandRouter.SeatVentCommand(1, 0, 0, 0, 0, 0).sicherAus());
    }
}
