package at.greenchili.surfmate.planer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

/**
 * 0.1.43.25 (02.12.: „eigentlich nur beim Fahren wichtig und wenn das Auto abgestellt wurde … und dann bis zum
 * nächsten Start speichern“): beim Fahren spätestens alle 5 min, beim Abstellen genau eine Meldung
 * {@code abgestellt:true}, im Stand nichts weiter, ohne Einwilligung nie.
 */
public class AutoZustandAbstellenTest {

    private static AutoZustand.Messung m(double soc, long t, Boolean acc) {
        return new AutoZustand.Messung(soc, 230, false, Double.NaN, t).mitAcc(acc);
    }

    @Test
    public void fahren_herzschlagNach5MinOhneAenderung() {
        AutoZustandTest.Netz n = new AutoZustandTest.Netz();
        AutoZustandTest.Env e = new AutoZustandTest.Env();
        AutoZustand z = new AutoZustand(n, e);
        e.m = m(50, 1_000L, true);
        z.takt(1_000L);
        assertEquals(1, n.ops.size());
        e.m = m(50, 200_000L, true);
        z.takt(200_000L);
        assertEquals("unter 5 min nichts", 1, n.ops.size());
        long t = 1_000L + AutoZustand.MIN_ABSTAND_MS;
        e.m = m(50, t, true);
        z.takt(t);
        assertEquals("nach 5 min auch ohne Änderung", 2, n.ops.size());
        assertFalse(n.bodies.get(1).has("abgestellt"));
    }

    @Test
    public void abstellen_genauEineMeldung_dannImStandNichts() throws Exception {
        AutoZustandTest.Netz n = new AutoZustandTest.Netz();
        AutoZustandTest.Env e = new AutoZustandTest.Env();
        e.positionEin = true;
        AutoZustand z = new AutoZustand(n, e);
        e.m = m(50, 1_000L, true).mitPosition(47.0707, 15.4395, 1_000L);   // Graz
        z.takt(1_000L);
        e.m = m(49, 120_000L, false).mitPosition(47.0707, 15.4395, 120_000L);
        z.takt(120_000L);
        assertEquals(2, n.ops.size());
        JSONObject b = n.bodies.get(1);
        assertTrue(b.getBoolean("abgestellt"));
        assertEquals("geparkt", b.getString("zustand"));
        assertEquals(49.0, b.getDouble("soc"), 0.0);
        assertTrue("letzte Position mit Einwilligung", b.has("position"));

        // Stand: SoC ändert sich, Zeit vergeht, Position wäre „aufzufrischen“ – nichts geht mehr raus
        for (long t = 180_000L; t < 3 * 3_600_000L; t += 60_000L) {
            e.m = m(45 - (t / 1_000_000L), t, false).mitPosition(47.0707, 15.4395, t);
            z.takt(t);
        }
        assertEquals("im Stand nichts weiter", 2, n.ops.size());
        assertEquals("geparkt", z.zustand().optString("status"));
    }

    @Test
    public void abstellenScheitert_hoechstensEinmalNachsenden_mitDerAbstellMessung() throws Exception {
        AutoZustandTest.Netz n = new AutoZustandTest.Netz();
        AutoZustandTest.Env e = new AutoZustandTest.Env();
        AutoZustand z = new AutoZustand(n, e);
        e.m = m(50, 1_000L, true);
        z.takt(1_000L);
        n.standardCode = -1;   // Netz weg
        e.m = m(48, 120_000L, false);
        z.takt(120_000L);
        assertEquals(2, n.ops.size());
        // Auto schläft inzwischen (Messung alt), Netz wieder da: einmal nachsenden, mit der Messung vom Abstellen
        n.standardCode = 200;
        e.m = m(48, 120_000L, false);
        z.takt(400_000L);
        assertEquals(3, n.ops.size());
        assertTrue(n.bodies.get(2).getBoolean("abgestellt"));
        assertEquals(48.0, n.bodies.get(2).getDouble("soc"), 0.0);
        z.takt(900_000L);
        assertEquals("danach nichts mehr", 3, n.ops.size());
    }

    @Test
    public void abstellenZweimalGescheitert_gibtAuf() {
        AutoZustandTest.Netz n = new AutoZustandTest.Netz();
        AutoZustandTest.Env e = new AutoZustandTest.Env();
        AutoZustand z = new AutoZustand(n, e);
        e.m = m(50, 1_000L, true);
        z.takt(1_000L);
        n.standardCode = -1;
        e.m = m(48, 120_000L, false);
        for (long t = 120_000L; t < 4 * 3_600_000L; t += 60_000L) z.takt(t);
        assertEquals("erster Versuch + ein Nachsenden", 3, n.ops.size());
    }

    @Test
    public void neueFahrtVerwirftOffeneAbstellMeldung() {
        AutoZustandTest.Netz n = new AutoZustandTest.Netz();
        AutoZustandTest.Env e = new AutoZustandTest.Env();
        AutoZustand z = new AutoZustand(n, e);
        e.m = m(50, 1_000L, true);
        z.takt(1_000L);
        n.standardCode = -1;
        e.m = m(48, 120_000L, false);
        z.takt(120_000L);
        n.standardCode = 200;
        e.m = m(48, 150_000L, true);   // wieder gestartet, bevor nachgesendet wurde (Backoff läuft noch)
        z.takt(150_000L);
        e.m = m(48, 400_000L, true);
        z.takt(400_000L);
        assertEquals(3, n.ops.size());
        assertFalse("offene Abstell-Meldung verworfen", n.bodies.get(2).has("abgestellt"));
    }

    @Test
    public void ohneEinwilligungNieAuchNichtBeimAbstellen() {
        AutoZustandTest.Netz n = new AutoZustandTest.Netz();
        AutoZustandTest.Env e = new AutoZustandTest.Env();
        e.ein = false;
        AutoZustand z = new AutoZustand(n, e);
        e.m = m(50, 1_000L, true);
        z.takt(1_000L);
        e.m = m(48, 120_000L, false);
        z.takt(120_000L);
        z.takt(500_000L);
        assertTrue(n.ops.isEmpty());
    }
}
