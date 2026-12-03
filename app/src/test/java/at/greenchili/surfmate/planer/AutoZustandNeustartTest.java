package at.greenchili.surfmate.planer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

/**
 * 0.1.43.28 (03.12., EV-Seite „Auto hat seit 16 min keine Position gemeldet“ bei geparktem Auto): Nach dem App-Neustart
 * schickte der Sidecar den letzten Fix aus seinem Cache mit Empfangszeit „jetzt“; die Meldung an den Planer trug ihn als
 * frische Position ohne {@code abgestellt}, der Planer verwarf ihn nach 15 min. Jetzt zählt das echte Fix-Alter, und im
 * Stand trägt jede Meldung {@code abgestellt:true}.
 *
 * <p>Testorte: Graz.
 */
public class AutoZustandNeustartTest {

    static final class Env implements AutoZustand.Umgebung {
        boolean positionEin = true, positionGesendet = true, vorliebenGesendet = false;
        JSONObject vorlieben;
        AutoZustand.Messung m;

        public boolean einwilligung() { return true; }
        public boolean positionEinwilligung() { return positionEin; }
        public String autoId() { return "a-0123456789abcdef"; }
        public String[] geraeteToken() { return AutoZustandTest.TOKEN; }
        public AutoZustand.Messung messung() { return m; }
        public boolean hatGesendet() { return true; }
        public void merkeGesendet(boolean v) { }
        public boolean hatPositionGesendet() { return positionGesendet; }
        public void merkePositionGesendet(boolean v) { positionGesendet = v; }
        @Override public JSONObject vorlieben() { return vorlieben; }
        @Override public boolean hatVorliebenGesendet() { return vorliebenGesendet; }
        @Override public void merkeVorliebenGesendet(boolean v) { vorliebenGesendet = v; }
    }

    private static AutoZustand.Messung m(long t, Boolean acc) {
        return new AutoZustand.Messung(50, 230, false, Double.NaN, t).mitAcc(acc);
    }

    // ------------------------------------------------------------------ echtes Fix-Alter

    @Test
    public void fixZeit_ausMonotonerZeit() {
        long jetzt = 1_796_324_000_000L;
        // Fix vor 6 min (Laufzeit 3 h, Fix bei 3 h − 6 min)
        assertEquals(jetzt - 360_000L, AutoZustand.fixZeitMs(jetzt, 10_800_000L, 10_440_000L, false));
        assertEquals(jetzt, AutoZustand.fixZeitMs(jetzt, 10_800_000L, 10_800_000L, false));
    }

    @Test
    public void fixZeit_unbekannt_heisstNieFrisch() {
        long jetzt = 1_796_324_000_000L;
        assertEquals("aus dem Daemon-Cache", 0L, AutoZustand.fixZeitMs(jetzt, 10_800_000L, 10_790_000L, true));
        assertEquals("ohne Stempel", 0L, AutoZustand.fixZeitMs(jetzt, 10_800_000L, 0L, false));
        assertEquals("aus einem früheren Systemstart", 0L, AutoZustand.fixZeitMs(jetzt, 60_000L, 10_790_000L, false));
    }

    // ------------------------------------------------------------------ Neustart im Stand

    @Test
    public void neustartImStand_alterFix_keinePosition_aberAbgestellt() throws Exception {
        AutoZustandTest.Netz n = new AutoZustandTest.Netz();
        Env e = new Env();
        e.vorlieben = new JSONObject().put("min_soc", 15);   // nach dem Neustart unbekannt, ob schon gesendet
        AutoZustand z = new AutoZustand(n, e);               // frischer Prozess: keine Abstell-Meldung im Speicher
        long t = 7_200_000L;
        // Sidecar-Cache: Graz, echter Fix vor 6 min (Empfangszeit wäre „jetzt“)
        e.m = m(t, false).mitPosition(47.0707, 15.4395, t - 360_000L);
        z.takt(t);
        assertEquals(1, n.ops.size());
        JSONObject b = n.bodies.get(0);
        assertFalse("alter Fix ist keine frische Position", b.has("position"));
        assertTrue("im Stand: geparkt, damit der Planer die Park-Position behält", b.getBoolean("abgestellt"));
        assertEquals("geparkt", b.getString("zustand"));
    }

    @Test
    public void neustartImStand_unbekannterFix_keinePosition() throws Exception {
        AutoZustandTest.Netz n = new AutoZustandTest.Netz();
        Env e = new Env();
        e.vorlieben = new JSONObject().put("min_soc", 15);
        AutoZustand z = new AutoZustand(n, e);
        e.m = m(7_200_000L, false).mitPosition(47.0707, 15.4395, 0L);   // fixZeitMs unbekannt
        z.takt(7_200_000L);
        assertEquals(1, n.ops.size());
        assertFalse(n.bodies.get(0).has("position"));
        assertTrue(n.bodies.get(0).getBoolean("abgestellt"));
    }

    @Test
    public void neustart_accUnbekannt_alterFix_wederPositionNochAbgestellt() throws Exception {
        AutoZustandTest.Netz n = new AutoZustandTest.Netz();
        Env e = new Env();
        AutoZustand z = new AutoZustand(n, e);
        e.m = m(7_200_000L, null).mitPosition(47.0707, 15.4395, 7_200_000L - 360_000L);
        z.takt(7_200_000L);
        assertEquals(1, n.ops.size());
        assertFalse(n.bodies.get(0).has("position"));
        assertFalse("ACC unbekannt: keine Behauptung „geparkt“", n.bodies.get(0).has("abgestellt"));
    }

    @Test
    public void imStand_frischerFixMitNeuerEinwilligung_positionUndAbgestellt() throws Exception {
        AutoZustandTest.Netz n = new AutoZustandTest.Netz();
        Env e = new Env();
        e.positionGesendet = false;   // Einwilligung gerade erteilt
        AutoZustand z = new AutoZustand(n, e);
        long t = 7_200_000L;
        e.m = m(t, false).mitPosition(47.0707, 15.4395, t - 5_000L);
        z.takt(t);
        assertEquals(1, n.ops.size());
        JSONObject b = n.bodies.get(0);
        assertEquals(47.0707, b.getJSONObject("position").getDouble("lat"), 1e-9);
        assertTrue(b.getBoolean("abgestellt"));
    }

    @Test
    public void fahrend_frischerFix_ohneAbgestellt() throws Exception {
        AutoZustandTest.Netz n = new AutoZustandTest.Netz();
        Env e = new Env();
        AutoZustand z = new AutoZustand(n, e);
        long t = 7_200_000L;
        e.m = m(t, true).mitPosition(47.0707, 15.4395, t - 1_000L);
        z.takt(t);
        assertEquals(1, n.ops.size());
        assertTrue(n.bodies.get(0).has("position"));
        assertFalse(n.bodies.get(0).has("abgestellt"));
    }
}
