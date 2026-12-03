package at.greenchili.surfmate.byd;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.byd.routing.VehicleCommandRouter;
import at.greenchili.surfmate.byd.routing.VehicleCommandRouter.CommandResult;
import at.greenchili.surfmate.byd.routing.VehicleCommandRouter.VehicleCommand;

import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * 0.1.43.25 Knopf „Vorheizen + Entfrosten“: Entfrosten erst nach erfolgreichem OPENAIR (+25 s), nie bei Fehler, kein
 * Befehl doppelt, Aus-Weg Entfrosten vor CLOSEAIR, Laufzeit-Ende schaltet Entfrosten aus. Kein Auto, kein Netz.
 */
public class VorheizenEntfrostenTest {

    /** Router-Attrappe mit Uhr: geplante Schritte laufen erst bei {@link #laufe(long)}. */
    static final class Umg implements VorheizenEntfrosten.Umgebung {
        final List<String> befehle = new ArrayList<>();
        final List<long[]> plan = new ArrayList<>();
        final List<Runnable> schritte = new ArrayList<>();
        boolean openairOk = true, entfrostenOk = true;
        long uhr = 1_000_000L;

        @Override
        public long jetzt() {
            return uhr;
        }

        @Override
        public CommandResult ausfuehren(VehicleCommand cmd) {
            String n = cmd.name();
            if (cmd instanceof VehicleCommandRouter.FrontDefrostCommand) {
                n += ((VehicleCommandRouter.FrontDefrostCommand) cmd).on ? ":an" : ":aus";
            }
            befehle.add(n);
            boolean ok = !"climate-remote-on".equals(n) || openairOk;
            if (n.startsWith("defrost-front:an")) ok = entfrostenOk;
            return ok ? CommandResult.success(VehicleCommandRouter.Path.CLOUD, "ok", 1)
                    : CommandResult.failed(VehicleCommandRouter.Path.CLOUD, "Das Auto hat nicht geantwortet", 1, null);
        }

        @Override
        public void spaeter(long ms, Runnable r) {
            plan.add(new long[] {ms});
            schritte.add(r);
        }

        /** Führt den i-ten geplanten Schritt aus. */
        void laufe(int i) {
            schritte.get(i).run();
        }
    }

    @Test
    public void reihenfolge_openairDannNach25sEntfrosten() throws Exception {
        Umg u = new Umg();
        VorheizenEntfrosten v = new VorheizenEntfrosten(u);
        JSONObject r = v.starten(25, 20);
        assertTrue(r.getBoolean("ok"));
        assertEquals("geplant", r.getString("entfrosten"));
        assertEquals("nur OPENAIR, noch kein Entfrosten", java.util.Arrays.asList("climate-remote-on"), u.befehle);
        assertEquals(VorheizenEntfrosten.WARTE_MS, u.plan.get(0)[0]);
        assertEquals(20 * 60_000L, u.plan.get(1)[0]);
        u.laufe(0);
        assertEquals(java.util.Arrays.asList("climate-remote-on", "defrost-front:an"), u.befehle);
        assertTrue(v.stand().getBoolean("entfrostenAn"));
    }

    @Test
    public void openairFehler_keinEntfrosten_klarerGrund() throws Exception {
        Umg u = new Umg();
        u.openairOk = false;
        VorheizenEntfrosten v = new VorheizenEntfrosten(u);
        JSONObject r = v.starten(25, 20);
        assertFalse(r.getBoolean("ok"));
        assertEquals(VorheizenEntfrosten.GRUND_OPENAIR, r.getString("fehler"));
        assertEquals("nicht_gesendet", r.getString("entfrosten"));
        assertEquals("failed", r.getString("ergebnis"));
        assertTrue("nichts geplant", u.schritte.isEmpty());
        assertEquals(1, u.befehle.size());
    }

    @Test
    public void keinBefehlDoppelt() throws Exception {
        Umg u = new Umg();
        VorheizenEntfrosten v = new VorheizenEntfrosten(u);
        v.starten(25, 15);
        u.laufe(0);
        u.laufe(0);   // derselbe Schritt ein zweites Mal (z. B. doppelt geplant) sendet nichts
        long an = u.befehle.stream().filter("defrost-front:an"::equals).count();
        long open = u.befehle.stream().filter("climate-remote-on"::equals).count();
        assertEquals(1, an);
        assertEquals(1, open);
    }

    @Test
    public void ausWeg_entfrostenVorCloseair_genauEinmal() throws Exception {
        Umg u = new Umg();
        VorheizenEntfrosten v = new VorheizenEntfrosten(u);
        v.starten(25, 20);
        u.laufe(0);
        JSONObject r = v.stoppen();
        assertTrue(r.getBoolean("ok"));
        assertEquals(java.util.Arrays.asList("climate-remote-on", "defrost-front:an", "defrost-front:aus",
                "climate-remote-off"), u.befehle);
        u.laufe(1);   // Laufzeit-Ende danach: nichts mehr
        assertEquals(4, u.befehle.size());
    }

    @Test
    public void ausVorDemEntfrosten_entfrostenKommtNieMehr() throws Exception {
        Umg u = new Umg();
        VorheizenEntfrosten v = new VorheizenEntfrosten(u);
        v.starten(25, 20);
        assertNull("kein Entfrosten lief → nichts aus", v.vorKlimaAus());
        u.laufe(0);
        assertEquals(java.util.Arrays.asList("climate-remote-on"), u.befehle);
    }

    @Test
    public void laufzeitEnde_entfrostenAus_ohneCloseair() throws Exception {
        Umg u = new Umg();
        VorheizenEntfrosten v = new VorheizenEntfrosten(u);
        v.starten(25, 10);
        u.laufe(0);
        u.laufe(1);
        assertEquals(java.util.Arrays.asList("climate-remote-on", "defrost-front:an", "defrost-front:aus"), u.befehle);
        assertFalse(v.stand().getBoolean("entfrostenAn"));
        u.laufe(1);
        assertEquals(3, u.befehle.size());
    }

    @Test
    public void laufzeitEnde_entfrostenAbgelehnt_nichtsErzwingen() throws Exception {
        Umg u = new Umg();
        u.entfrostenOk = false;
        VorheizenEntfrosten v = new VorheizenEntfrosten(u);
        v.starten(25, 10);
        u.laufe(0);
        u.laufe(1);
        assertEquals(java.util.Arrays.asList("climate-remote-on", "defrost-front:an"), u.befehle);
    }

    @Test
    public void ungueltigeWerte_nichtsGesendet() throws Exception {
        Umg u = new Umg();
        VorheizenEntfrosten v = new VorheizenEntfrosten(u);
        assertEquals(VorheizenEntfrosten.GRUND_WERTE, v.starten(Double.NaN, 20).getString("fehler"));
        assertEquals(VorheizenEntfrosten.GRUND_WERTE, v.starten(25, 12).getString("fehler"));
        assertEquals(VorheizenEntfrosten.GRUND_WERTE, v.starten(25, 45).getString("fehler"));
        assertTrue(u.befehle.isEmpty());
    }

    // ---------------------------------------------------------------- 0.1.43.28 Rückmeldung für die Knöpfe

    @Test
    public void stand_laeuftMitRestzeit_undAusNachStopp() throws Exception {
        Umg u = new Umg();
        VorheizenEntfrosten v = new VorheizenEntfrosten(u);
        assertFalse(v.stand().getBoolean("aktiv"));
        v.starten(25, 20);
        JSONObject s = v.stand();
        assertTrue(s.getBoolean("aktiv"));
        assertEquals("warte_entfrosten", s.getString("zustand"));
        assertEquals(20, s.getInt("restMinuten"));
        assertEquals(u.uhr + 20 * 60_000L, s.getLong("bis"));
        u.uhr += 5 * 60_000L + 1;
        assertEquals(15, v.stand().getInt("restMinuten"));
        v.stoppen();
        s = v.stand();
        assertFalse(s.getBoolean("aktiv"));
        assertFalse(s.has("restMinuten"));
        assertFalse(s.has("fehler"));
    }

    @Test
    public void stand_fehlerSichtbarDannWeg() throws Exception {
        Umg u = new Umg();
        u.openairOk = false;
        VorheizenEntfrosten v = new VorheizenEntfrosten(u);
        v.starten(25, 20);
        JSONObject s = v.stand();
        assertFalse(s.getBoolean("aktiv"));
        assertEquals(VorheizenEntfrosten.GRUND_OPENAIR, s.getString("fehler"));
        u.uhr += VorheizenEntfrosten.FEHLER_SICHTBAR_MS + 1;
        assertFalse(v.stand().has("fehler"));
    }

    @Test
    public void stand_neuerStartLoeschtAltenFehler() throws Exception {
        Umg u = new Umg();
        u.openairOk = false;
        VorheizenEntfrosten v = new VorheizenEntfrosten(u);
        v.starten(25, 20);
        u.openairOk = true;
        v.starten(25, 10);
        JSONObject s = v.stand();
        assertTrue(s.getBoolean("aktiv"));
        assertFalse(s.has("fehler"));
        assertEquals(10, s.getInt("restMinuten"));
    }

    @Test
    public void standJson_ohneLaufzeit_aus() throws Exception {
        JSONObject s = VorheizenEntfrosten.standJson();
        assertEquals("aus", s.getString("zustand"));
    }
}
