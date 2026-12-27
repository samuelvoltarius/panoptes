package at.greenchili.surfmate.byd.cloud;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import at.greenchili.surfmate.byd.routing.VehicleCommandRouter;
import at.greenchili.surfmate.testutil.Quelltext;

import org.json.JSONObject;
import org.junit.Test;

import java.nio.file.Paths;
import java.util.TreeSet;

/** 0.1.43.59: Gebläse beim Fernstart. Ab Werk Zeichen für Zeichen der alte Befehl, eigene Wahl streng geprüft. */
public class FernGeblaeseTest {

    private static String sortiert(JSONObject o) throws Exception {
        TreeSet<String> k = new TreeSet<>();
        java.util.Iterator<String> it = o.keys();
        while (it.hasNext()) k.add(it.next());
        StringBuilder b = new StringBuilder();
        for (String s : k) b.append(s).append('=').append(o.isNull(s) ? "null" : o.get(s)).append(';');
        return b.toString();
    }

    /** Der Befehl aus 0.1.43.58, hier fest ausgeschrieben. */
    private static final String STANDARD = "airAccuracy=1;airConditioningMode=1;airSet=null;copilotSettingTemp=11;"
            + "cycleMode=2;mainSettingTemp=11;remoteMode=4;timeSpan=3;";

    @Test
    public void standardBleibtGenauWieBisher() throws Exception {
        assertEquals(STANDARD, sortiert(BydCloudClient.climateStartParams(25, 20)));
        assertEquals(STANDARD, sortiert(BydCloudClient.climateStartParams(25, 20, null)));
        assertEquals(STANDARD, sortiert(BydCloudClient.climateStartParams(25, 20, FernGeblaese.AUTO)));
        for (int d : new int[]{10, 15, 20, 25, 30}) {
            for (int t = 17; t <= 31; t++) {
                assertEquals(BydCloudClient.climateStartParams(t, d).toString(),
                        BydCloudClient.climateStartParams(t, d, FernGeblaese.AUTO).toString());
            }
        }
    }

    @Test
    public void befehleOhneWahlSindAuto() {
        assertSame(FernGeblaese.AUTO, new VehicleCommandRouter.ClimateOnCommand(25).geblaese);
        assertSame(FernGeblaese.AUTO, new VehicleCommandRouter.ClimateOnCommand(25, 20).geblaese);
        assertSame(FernGeblaese.AUTO, new VehicleCommandRouter.ClimateRemoteOnCommand(25, 20).geblaese);
        assertSame(FernGeblaese.AUTO, new VehicleCommandRouter.ClimateRemoteOnCommand(25, 20, null).geblaese);
    }

    @Test
    public void eigeneWahlAendertNurDieNeuenFelder() throws Exception {
        JSONObject p = BydCloudClient.climateStartParams(25, 20, FernGeblaese.stufe(5));
        assertEquals(2, p.getInt("airConditioningMode"));
        assertEquals(5, p.getInt("windLevel"));
        assertEquals("Richtung geht immer mit, sonst bleibt das Gebläse schwach", 2, p.getInt("windMode"));
        assertFalse("ohne Wahl entscheidet das Auto", p.has("acSwitch"));
        assertEquals(11, p.getInt("mainSettingTemp"));
        assertEquals(3, p.getInt("timeSpan"));
        assertEquals(4, p.getInt("remoteMode"));
        assertEquals(1, BydCloudClient.climateStartParams(25, 20, FernGeblaese.von(7, 3, false)).getInt("acSwitch"));
        assertEquals(2, BydCloudClient.climateStartParams(25, 20, FernGeblaese.von(1, 5, true)).getInt("acSwitch"));
    }

    @Test
    public void grenzen() {
        int[][] falsch = {{0, 2}, {8, 2}, {-1, 2}, {3, 0}, {3, 6}};
        for (int[] f : falsch) {
            try {
                FernGeblaese.von(f[0], f[1], null);
                fail(f[0] + "/" + f[1]);
            } catch (IllegalArgumentException ok) { }
        }
    }

    @Test
    public void anfrageLesen() throws Exception {
        assertSame(FernGeblaese.AUTO, FernGeblaese.ausAnfrage(null));
        assertSame(FernGeblaese.AUTO, FernGeblaese.ausAnfrage(new JSONObject("{\"action\":\"power_on\"}")));
        assertSame(FernGeblaese.AUTO, FernGeblaese.ausAnfrage(new JSONObject("{\"fernGeblaese\":null}")));
        FernGeblaese g = FernGeblaese.ausAnfrage(new JSONObject("{\"fernGeblaese\":{\"stufe\":4}}"));
        assertEquals(4, g.stufe);
        assertEquals(2, g.richtung);
        assertNull(g.kuehlung);
        g = FernGeblaese.ausAnfrage(new JSONObject("{\"fernGeblaese\":{\"stufe\":7,\"richtung\":3,\"kuehlung\":false}}"));
        assertEquals("stufe 7, richtung 3, nur geblaese", g.toString());
    }

    @Test
    public void falscheAnfrageWirdAbgelehnt_nieGerundet() throws Exception {
        for (String f : new String[]{"5", "\"5\"", "[]", "{}", "{\"richtung\":3}", "{\"kuehlung\":true}", "{\"stufe\":0}",
                "{\"stufe\":8}", "{\"stufe\":\"5\"}", "{\"stufe\":4.5}", "{\"stufe\":4294967299}",
                "{\"stufe\":4,\"richtung\":9}", "{\"stufe\":4,\"kuehlung\":1}", "{\"stufe\":4,\"windLevel\":7}"}) {
            try {
                FernGeblaese.ausAnfrage(new JSONObject("{\"fernGeblaese\":" + f + "}"));
                fail(f);
            } catch (IllegalArgumentException ok) { }
        }
    }

    @Test
    public void planUndEntfrostenBleibenUnberuehrt() throws Exception {
        assertFalse(BydCloudClient.climateScheduleParams(1, null, 1_800_000_000L, 25D, 20).has("windLevel"));
        String q = Quelltext.lies(Paths.get("src/main/java/at/greenchili/surfmate/byd/VorheizenEntfrosten.java"));
        assertFalse(q.contains("FernGeblaese"));
        q = Quelltext.lies(Paths.get("src/main/java/at/greenchili/surfmate/camping/Tiermodus.java"));
        assertFalse(q.contains("mitCloudGeblaese"));
    }

    @Test
    public void protokollNenntDieWahl() throws Exception {
        String z = KlimaRohProtokoll.befehlZeile("OPENAIR",
                BydCloudClient.climateStartParams(25, 20, FernGeblaese.von(6, 1, true)), true, "0", 1L);
        assertTrue(z, z.contains("windLevel=6 windMode=1 acSwitch=2"));
        z = KlimaRohProtokoll.befehlZeile("OPENAIR", BydCloudClient.climateStartParams(25, 20), true, "0", 1L);
        assertFalse(z, z.contains("wind"));
    }
}
