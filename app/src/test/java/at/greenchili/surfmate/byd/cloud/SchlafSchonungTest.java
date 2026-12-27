package at.greenchili.surfmate.byd.cloud;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.byd.BydVehicleData;
import at.greenchili.surfmate.testutil.Quelltext;

import org.json.JSONObject;
import org.junit.Test;

import java.nio.file.Paths;

/** 0.1.43.59: ein schlafendes Auto am Kabel nicht dauernd wecken – ohne dass ein Wächter eine Quelle verliert. */
public class SchlafSchonungTest {

    private static final long T = 1_800_000_000_000L, MIN = 60_000L;
    private static final int UNB = BydVehicleData.UNAVAILABLE;

    /** Angesteckt, aus, zugesperrt, lädt nicht: der eine Fall, in dem gebremst wird. */
    private static SchlafSchonung.Lage schlafend() {
        SchlafSchonung.Lage l = new SchlafSchonung.Lage();
        l.accAusSeitMs = 60 * MIN;
        l.powerLevel = 0;
        l.powerLevelAlterMs = 5_000L;
        l.stecker = 2;
        l.laden = 0;
        l.cloudLaden = 9;
        l.schlossZu = true;
        l.schlossAlterMs = 5_000L;
        l.sofortmeldung = true;
        return l;
    }

    @Test
    public void bremstNurDenBelegtenFall() {
        assertTrue(SchlafSchonung.schonen(schlafend()));
        assertFalse(SchlafSchonung.schonen(null));
        assertFalse("alles unbekannt", SchlafSchonung.schonen(new SchlafSchonung.Lage()));
    }

    @Test
    public void ohneSofortmeldung_wieBisher() {
        SchlafSchonung.Lage l = schlafend();
        l.sofortmeldung = false;
        assertFalse("andere Türen fielen sonst erst nach einer Stunde auf", SchlafSchonung.schonen(l));
        assertTrue(SchlafSchonung.automatikDarf(l, 1_000L, 2_000L));
    }

    @Test
    public void autoAnOderGeradeAbgestellt_wieBisher() {
        SchlafSchonung.Lage l = schlafend();
        l.accAusSeitMs = -1L;
        assertFalse(SchlafSchonung.schonen(l));
        l.accAusSeitMs = SchlafSchonung.ANLAUF_MS - 1;
        assertFalse(SchlafSchonung.schonen(l));
        l.accAusSeitMs = SchlafSchonung.ANLAUF_MS;
        assertTrue(SchlafSchonung.schonen(l));
        l.powerLevel = 2;
        assertFalse("Auto wach", SchlafSchonung.schonen(l));
        l.powerLevelAlterMs = 10 * MIN;
        assertTrue("alte Lesung zählt nicht", SchlafSchonung.schonen(l));
    }

    @Test
    public void ohneKabelOderBeimLaden_wieBisher() {
        SchlafSchonung.Lage l = schlafend();
        for (int s : new int[]{1, 5, 0}) {
            l.stecker = s;
            assertFalse("Stecker " + s, SchlafSchonung.schonen(l));
        }
        l.stecker = UNB;
        assertTrue("Stecker nicht lesbar, Cloud: wartet auf den Plan", SchlafSchonung.schonen(l));
        for (int c : new int[]{UNB, 0, 15}) {
            l.cloudLaden = c;
            assertFalse("Stecker unbekannt, Cloud " + c, SchlafSchonung.schonen(l));
        }
        l = schlafend();
        for (int z : new int[]{1, 3, 4, 5, 6, 7, 8, 10, 11, 12, 99}) {
            l.laden = z;
            assertFalse("SDK " + z, SchlafSchonung.schonen(l));
        }
        l.laden = UNB;
        assertTrue(SchlafSchonung.schonen(l));
        l.cloudLaden = 1;
        assertFalse("Cloud: lädt", SchlafSchonung.schonen(l));
    }

    @Test
    public void schlossNichtSicherZu_wieBisher() {
        SchlafSchonung.Lage l = schlafend();
        l.schlossZu = null;
        assertFalse("nicht lesbar: Cloud ist die einzige Quelle", SchlafSchonung.schonen(l));
        l.schlossZu = false;
        assertFalse(SchlafSchonung.schonen(l));
        l = schlafend();
        l.schlossAlterMs = SchlafSchonung.SCHLOSS_MAX_ALTER_MS + 1;
        assertFalse("alte Lesung", SchlafSchonung.schonen(l));
        l = schlafend();
        l.cloudOffen = true;
        assertFalse("andere Tür laut Cloud offen", SchlafSchonung.schonen(l));
    }

    @Test
    public void nachFernbefehl_wieBisher() {
        SchlafSchonung.Lage l = schlafend();
        l.befehlAlterMs = 0L;
        assertFalse(SchlafSchonung.schonen(l));
        l.befehlAlterMs = SchlafSchonung.NACH_BEFEHL_MS;
        assertFalse(SchlafSchonung.schonen(l));
        l.befehlAlterMs = SchlafSchonung.NACH_BEFEHL_MS + 1;
        assertTrue(SchlafSchonung.schonen(l));
    }

    @Test
    public void hoechstensJedeStunde() {
        SchlafSchonung.Lage l = schlafend();
        assertFalse(SchlafSchonung.automatikDarf(l, T, T + 5 * MIN));
        assertFalse(SchlafSchonung.automatikDarf(l, T, T + 59 * MIN));
        assertTrue(SchlafSchonung.automatikDarf(l, T, T + 60 * MIN));
        assertTrue("noch nie gefragt", SchlafSchonung.automatikDarf(l, 0L, T));
        assertTrue("Uhr zurückgestellt", SchlafSchonung.automatikDarf(l, T, T - MIN));
        l.stecker = 1;
        assertTrue("abgesteckt: sofort wieder normal", SchlafSchonung.automatikDarf(l, T, T + 5 * MIN));
    }

    @Test
    public void seiteNeuGeoeffnetIstNutzer_danachAutomatik() {
        long besuch = SchlafSchonung.besuchSeit(0L, 0L, T);
        assertEquals(T, besuch);
        long letzte = T;
        for (long t = T + 3_000L; t <= T + 10 * MIN; t += 3_000L) {
            besuch = SchlafSchonung.besuchSeit(besuch, letzte, t);
            letzte = t;
            assertEquals(t - T <= SchlafSchonung.SEITE_FRISCH_MS, SchlafSchonung.vomNutzer(besuch, t));
        }
        long neu = letzte + SchlafSchonung.SEITE_NEU_NACH_MS;
        besuch = SchlafSchonung.besuchSeit(besuch, letzte, neu);
        assertTrue("nach einer Pause wieder Nutzer", SchlafSchonung.vomNutzer(besuch, neu));
    }

    @Test
    public void anzeigeWartetAufLadeplan() {
        assertTrue(SchlafSchonung.wartetAufLadeplan(2, 0, 9, MIN));
        assertTrue(SchlafSchonung.wartetAufLadeplan(UNB, UNB, 9, SchlafSchonung.PAUSE_MS));
        assertTrue("das Auto sagt es selbst", SchlafSchonung.wartetAufLadeplan(2, 9, -1, -1L));
        assertFalse("abgesteckt", SchlafSchonung.wartetAufLadeplan(1, 0, 9, MIN));
        assertFalse("lädt schon", SchlafSchonung.wartetAufLadeplan(2, 1, 9, MIN));
        assertFalse("zu alt", SchlafSchonung.wartetAufLadeplan(2, 0, 9, SchlafSchonung.PLAN_ANZEIGE_MS + 1));
        assertFalse(SchlafSchonung.wartetAufLadeplan(2, 0, 15, MIN));
        assertFalse(SchlafSchonung.wartetAufLadeplan(2, 0, 9, -1L));
    }

    @Test
    public void chargeState9_heisstLaedtNicht() throws Exception {
        VehicleCloudSnapshot s = VehicleCloudSnapshot.fromVehicleInfo(
                new JSONObject().put("onlineState", 1).put("chargeState", 9)).build();
        assertTrue(s.wartetAufLadeplan());
        assertEquals("keine Ladesitzung", 0, s.getChargingStateAsSdk());
        assertFalse(VehicleCloudSnapshot.fromVehicleInfo(new JSONObject().put("chargeState", 15)).build().wartetAufLadeplan());
    }

    /** Verdrahtung: Automatik gebremst, Nutzer und DiLink-5-Herzschlag nicht, Tagesabruf läuft trotzdem. */
    @Test
    public void verdrahtung() throws Exception {
        String j = "src/main/java/at/greenchili/surfmate/";
        String p = Quelltext.lies(Paths.get(j + "byd/cloud/BydCloudDataProvider.java"));
        int poll = p.indexOf("if (automatikDarf(\"Poller\"))"), tag = p.indexOf("tagesAbruf(client, pollVin);");
        assertTrue(poll > 0 && tag > poll);
        assertTrue(p.contains("status.put(\"chargingState\", \"waiting_schedule\")"));
        String d = Quelltext.lies(Paths.get(j + "daemon/CameraDaemon.java"));
        assertTrue(d.contains(".refreshLockStateAutomatik();"));
        assertTrue("lokale Schloss-Abfrage alle 5 s bleibt", d.contains("applyLockEvent(false, \"ota-poll\", transitionGeneration);"));
        assertTrue("vom Nutzer geplantes Akkuheizen fragt sofort", Quelltext.lies(Paths.get(j + "ladeplan/AbfahrtAkku.java"))
                .contains(".refreshLockStateIfStale();"));
        int herz = p.indexOf("private void runDi5ParkedKeepAlive(");
        assertFalse(p.substring(herz, p.indexOf("private KeepAliveAttempt beginDi5", herz)).contains("automatikDarf"));
    }
}
