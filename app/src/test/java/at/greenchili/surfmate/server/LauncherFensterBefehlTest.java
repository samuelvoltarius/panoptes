package at.greenchili.surfmate.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.byd.routing.VehicleCommandRouter;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 0.1.44 (D1 „Fahrzeug-Startseite“): enger Kern-Fensterweg des Launchers und die Karosserie-Daten im Summary.
 * Nur vl/vr/hl/hr/dach auf/zu, nur im Stand, Ratenlimit, nur von der Launcher-APK; neue Kacheln und Szenen im Abgleich.
 */
public class LauncherFensterBefehlTest {

    private final List<VehicleCommandRouter.VehicleCommand> gesendet = new ArrayList<>();
    private String gang = "P";
    private boolean zuendung = true;
    private Double tempo = 0.0;
    private LauncherFensterBefehl.Auto vorher;

    @Before
    public void auf() {
        vorher = LauncherFensterBefehl.auto;
        LauncherFensterBefehl.ratenlimitLeeren();
        LauncherFensterBefehl.auto = new LauncherFensterBefehl.Auto() {
            @Override public String gang() { return gang; }
            @Override public boolean zuendungAn() { return zuendung; }
            @Override public Double tempo() { return tempo; }
            @Override public LauncherKlimaBefehl.Ergebnis ausfuehren(VehicleCommandRouter.VehicleCommand c) {
                gesendet.add(c);
                return new LauncherKlimaBefehl.Ergebnis("success", "sdk");
            }
        };
    }

    @After
    public void ab() {
        LauncherFensterBefehl.auto = vorher;
        LauncherFensterBefehl.ratenlimitLeeren();
    }

    private static VehicleCommandRouter.WindowMoveCommand w(String f, String z) {
        return (VehicleCommandRouter.WindowMoveCommand) LauncherFensterBefehl.befehl(f, z);
    }

    /** Kofferraum (nur Assistent am Auto): Gang P und Tempo 0, sonst geht kein Befehl hinaus. */
    @Test
    public void kofferraumNurImStand() throws Exception {
        Object[][] nein = {{"D", 0.0}, {"R", 0.0}, {"N", 0.0}, {null, 0.0}, {"P", 1.0}, {"P", null}};
        for (Object[] n : nein) {
            gang = (String) n[0];
            tempo = (Double) n[1];
            Object[] r = LauncherFensterBefehl.kofferraum(true, 1_000_000L, "test.");
            assertEquals("nur_im_stand", ((JSONObject) r[1]).getString("grund"));
        }
        assertTrue(gesendet.isEmpty());
        gang = "P";
        tempo = 0.0;
        assertTrue(((JSONObject) LauncherFensterBefehl.kofferraum(true, 1_000_000L, "test.")[1]).getBoolean("ok"));
        assertTrue(gesendet.get(0) instanceof VehicleCommandRouter.TrunkOpenCommand);
        assertEquals("ratenlimit", ((JSONObject) LauncherFensterBefehl.kofferraum(false, 1_000_001L, "test.")[1]).getString("grund"));
        assertTrue(((JSONObject) LauncherFensterBefehl.kofferraum(false, 1_100_000L, "test.")[1]).getBoolean("ok"));
        assertTrue(gesendet.get(1) instanceof VehicleCommandRouter.TrunkCloseCommand);
    }

    @Test
    public void befehleWieVehicleControl() {
        VehicleCommandRouter.WindowMoveCommand c = w("vl", "auf");
        assertEquals(1, c.area); assertEquals(1, c.action); assertNull(c.targetPercent);
        c = w("hr", "zu");
        assertEquals(4, c.area); assertEquals(2, c.action);
        c = w("vr", "auf"); assertEquals(2, c.area);
        c = w("hl", "auf"); assertEquals(3, c.area);
        c = w("dach", "auf");
        assertEquals(5, c.area); assertEquals(Integer.valueOf(100), c.targetPercent);
        assertEquals(Integer.valueOf(0), w("dach", "zu").targetPercent);
        for (String[] p : new String[][]{{"alle", "auf"}, {"hupe", "an"}, {"vl", "50"}, {"vl", null}, {null, "auf"}, {"sunshade", "auf"}})
            assertNull(p[0] + "/" + p[1], LauncherFensterBefehl.befehl(p[0], p[1]));
        assertEquals(5, LauncherFensterBefehl.FENSTER.size());
    }

    /** 0.1.43.29 Launcher-Knopf „Fenster“: Sammelbefehl nur auf dem Launcher-Weg, nur auf/zu/spalt. */
    @Test
    public void alleNurLauncherUndNurDreiZiele() {
        VehicleCommandRouter.WindowMoveCommand auf = (VehicleCommandRouter.WindowMoveCommand) LauncherFensterBefehl.befehl("alle", "auf", true);
        assertEquals(0, auf.area); assertEquals(1, auf.action); assertNull(auf.targetPercent);
        VehicleCommandRouter.WindowMoveCommand zu = (VehicleCommandRouter.WindowMoveCommand) LauncherFensterBefehl.befehl("alle", "zu", true);
        assertEquals(0, zu.area); assertEquals(2, zu.action); assertNull(zu.targetPercent);
        assertEquals("nur lokal", VehicleCommandRouter.RoutePreference.SDK_ONLY, auf.defaultPreference());
        VehicleCommandRouter.VehicleCommand spalt = LauncherFensterBefehl.befehl("alle", "spalt", true);
        assertTrue(spalt instanceof VehicleCommandRouter.VentAllWindowsCommand);
        assertTrue("wach nie Cloud", spalt.localOnlyWhenAwake());
        for (String z : new String[]{"50", "stop", null, "an", "spalt "})
            assertNull("alle/" + z, LauncherFensterBefehl.befehl("alle", z, true));
        // Handy-Weg und Einzelfenster: kein „alle“, kein „spalt“
        assertNull(LauncherFensterBefehl.befehl("alle", "zu"));
        assertNull(LauncherFensterBefehl.befehl("alle", "zu", false));
        assertNull(LauncherFensterBefehl.befehl("vl", "spalt", true));
        assertFalse("FENSTER (Handy-Prüfung) ohne alle", LauncherFensterBefehl.FENSTER.contains("alle"));
    }

    @Test
    public void alleMitStandSperreRatenlimitUndLog() {
        // Handy-App und jeder andere Weg: nur im Stand
        gang = "D";
        handyFahrt("alle", "auf");
        gang = "P"; tempo = 2.0;
        handyFahrt("alle", "spalt");
        gang = null; tempo = null;
        handyFahrt("alle", "zu");
        assertTrue("nichts gesendet", gesendet.isEmpty());
        gang = "P"; tempo = 0.0;
        JSONObject o = los("{\"fenster\":\"alle\",\"ziel\":\"zu\"}", 10_000, 200);
        assertTrue(o.optBoolean("ok")); assertEquals("alle", o.optString("fenster")); assertEquals("zu", o.optString("ziel"));
        assertEquals("ratenlimit", los("{\"fenster\":\"alle\",\"ziel\":\"auf\"}", 10_300, 429).optString("grund"));
        los("{\"fenster\":\"alle\",\"ziel\":\"spalt\"}", 12_000, 200);
        assertEquals(2, gesendet.size());
        assertTrue(gesendet.get(1) instanceof VehicleCommandRouter.VentAllWindowsCommand);
        // Handy-Weg lehnt „alle“ ab, bevor irgendetwas gesendet wird
        Object[] h = LauncherFensterBefehl.ausfuehren("{\"fenster\":\"alle\",\"ziel\":\"auf\"}", 30_000, "handy.fenster.");
        assertEquals(400, ((Integer) h[0]).intValue());
        assertEquals(2, gesendet.size());
    }

    private void handyFahrt(String f, String z) {
        Object[] r = LauncherFensterBefehl.ausfuehren("{\"fenster\":\"" + f + "\",\"ziel\":\"" + z + "\"}", 1_000, "handy.fenster.", true);
        assertEquals(409, r[0]);
        assertEquals("fahrt", ((JSONObject) r[1]).optString("grund"));
    }

    /** Projektinhaber 26.12.: Seitenfenster am Auto-Bildschirm auch während der Fahrt, Dach und andere Wege nicht. */
    @Test
    public void launcherSeitenfensterAuchWaehrendDerFahrt() {
        gang = "D"; tempo = 90.0;
        assertTrue(los("{\"fenster\":\"vl\",\"ziel\":\"auf\"}", 1_000, 200).optBoolean("ok"));
        assertTrue(los("{\"fenster\":\"alle\",\"ziel\":\"zu\"}", 3_000, 200).optBoolean("ok"));
        assertEquals(2, gesendet.size());
        for (String f : new String[]{"vl", "vr", "hl", "hr", "alle"}) {
            assertTrue(f, LauncherFensterBefehl.darf(true, f, "D", true, 90.0));
            assertFalse(f, LauncherFensterBefehl.darf(false, f, "D", true, 90.0));
        }
        assertFalse(LauncherFensterBefehl.darf(true, "dach", "D", true, 90.0));
    }

    @Test
    public void nurImStand() {
        assertTrue(LauncherFensterBefehl.imStand("P", true, 0.0));
        assertTrue(LauncherFensterBefehl.imStand("P", true, null));
        assertTrue(LauncherFensterBefehl.imStand(null, false, null));
        assertFalse(LauncherFensterBefehl.imStand("D", true, 0.0));
        assertFalse(LauncherFensterBefehl.imStand("N", true, 0.0));
        assertFalse(LauncherFensterBefehl.imStand("R", true, 0.0));
        assertFalse("Tempo sperrt immer", LauncherFensterBefehl.imStand("P", true, 3.0));
        assertFalse("Gang unbekannt bei Zündung an", LauncherFensterBefehl.imStand(null, true, 0.0));
    }

    private JSONObject los(String body, long t, int status) {
        Object[] r = LauncherFensterBefehl.ausfuehren(body, t);
        assertEquals(body, status, ((Integer) r[0]).intValue());
        return (JSONObject) r[1];
    }

    @Test
    public void ausfuehrenMitAllenSperren() {
        assertEquals("aktion", los("{\"fenster\":\"hupe\",\"ziel\":\"auf\"}", 1_000, 400).optString("grund"));
        assertEquals("aktion", los("kaputt", 1_000, 400).optString("grund"));
        gang = "D";
        handyFahrt("vl", "auf");
        assertEquals("Dach bleibt", "fahrt", los("{\"fenster\":\"dach\",\"ziel\":\"auf\"}", 1_000, 409).optString("grund"));
        gang = "P"; tempo = 8.0;
        handyFahrt("vl", "auf");
        assertEquals("fahrt", los("{\"fenster\":\"dach\",\"ziel\":\"zu\"}", 1_000, 409).optString("grund"));
        assertTrue("nichts gesendet", gesendet.isEmpty());
        tempo = 0.0;
        JSONObject o = los("{\"fenster\":\"vl\",\"ziel\":\"auf\"}", 10_000, 200);
        assertTrue(o.optBoolean("ok")); assertEquals("success", o.optString("ausgang")); assertEquals("sdk", o.optString("weg"));
        assertEquals(1, gesendet.size());
        assertEquals("ratenlimit", los("{\"fenster\":\"vr\",\"ziel\":\"zu\"}", 10_200, 429).optString("grund"));
        los("{\"fenster\":\"vr\",\"ziel\":\"zu\"}", 11_500, 200);
        assertEquals(2, gesendet.size());
        // Router meldet Fahrsperre/Fehler → ok:false mit Grund
        LauncherFensterBefehl.auto = new LauncherFensterBefehl.Auto() {
            @Override public String gang() { return "P"; }
            @Override public boolean zuendungAn() { return true; }
            @Override public Double tempo() { return 0.0; }
            @Override public LauncherKlimaBefehl.Ergebnis ausfuehren(VehicleCommandRouter.VehicleCommand c) {
                return new LauncherKlimaBefehl.Ergebnis("blocked_driving", "none");
            }
        };
        JSONObject f = los("{\"fenster\":\"dach\",\"ziel\":\"zu\"}", 20_000, 200);
        assertFalse(f.optBoolean("ok")); assertEquals("blocked_driving", f.optString("grund"));
    }

    @Test
    public void koerperNurBekannteWerte() throws Exception {
        JSONObject t = new JSONObject().put("lf", true).put("rf", false).put("fuelCap", true);
        JSONObject f = new JSONObject().put("lf", 0).put("rf", 40).put("lr", -1).put("rr", 101).put("sunroof", 25).put("sunshade", 80);
        JSONObject k = LauncherApiHandler.koerper(t, f);
        assertEquals("{\"lf\":true,\"rf\":false}", sortiert(k.getJSONObject("tueren")));
        JSONObject fe = k.getJSONObject("fenster");
        assertEquals(0, fe.getInt("vl")); assertEquals(40, fe.getInt("vr")); assertEquals(25, fe.getInt("dach"));
        assertFalse(fe.has("hl")); assertFalse(fe.has("hr")); assertFalse("kein Rollo", fe.has("sunshade"));
        assertTrue(k.getBoolean("dach"));
        JSONObject leer = LauncherApiHandler.koerper(new JSONObject(), new JSONObject().put("lf", 0));
        assertFalse(leer.getBoolean("dach"));
        assertNotNull(LauncherApiHandler.koerper(null, null));
    }

    private static String sortiert(JSONObject o) {
        List<String> k = new ArrayList<>();
        java.util.Iterator<String> it = o.keys();
        while (it.hasNext()) k.add(it.next());
        Collections.sort(k);
        StringBuilder sb = new StringBuilder("{");
        for (String s : k) { if (sb.length() > 1) sb.append(','); sb.append('"').append(s).append("\":").append(o.opt(s)); }
        return sb.append('}').toString();
    }

    private static String lies(String rel) throws Exception {
        File f = new File(rel);
        if (!f.exists()) f = new File("app/" + rel);
        if (!f.exists()) f = new File(rel.replace("../", ""));
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    @Test
    public void verdrahtung() throws Exception {
        String h = lies("src/main/java/at/greenchili/surfmate/server/LauncherApiHandler.java");
        String weg = h.substring(h.indexOf("if (cleanPath.equals(FENSTER_PFAD)"), h.indexOf("// 0.1.37 „Tacho wieder normal“"));
        assertTrue(weg.contains("\"POST\".equals(method)"));
        assertTrue("erst der Absender, dann der Befehl",
                weg.indexOf("launcherDarf(out)") >= 0 && weg.indexOf("launcherDarf(out)") < weg.indexOf("LauncherFensterBefehl.ausfuehren"));
        assertTrue(h.contains("static final String FENSTER_PFAD = \"/api/launcher/v1/fenster\";"));
        assertTrue(h.contains("root.put(\"koerper\",   buildKoerper());"));
        assertTrue(lies("src/main/java/at/greenchili/surfmate/server/BefehlsLog.java").contains("\"/api/launcher/v1/fenster\""));
        assertTrue(lies("src/main/java/at/greenchili/surfmate/server/DemoProfil.java").contains("\"/api/launcher/v1/fenster\""));
        String fb = lies("src/main/java/at/greenchili/surfmate/server/LauncherFensterBefehl.java");
        // nur der Fensterbefehl des Routers
        // 0.1.43.29: „alle auf/zu“ über WindowMoveCommand area 0 (SDK_ONLY), „spalt“ über VentAllWindowsCommand; nie OpenAll (Cloud-frei bleibt)
        for (String verboten : new String[]{"HornCommand", "FlashCommand", "FindCar", "LockCommand", "TrunkCommand", "OpenAllWindowsCommand", "CloseAllWindowsCommand"})
            assertFalse(verboten, fb.contains(verboten));
    }

    @Test
    public void neueKachelnSzenenUndVorlageImAbgleich() throws Exception {
        assertTrue(LauncherLayoutPruefung.KACHELN.contains("fahrstatus"));
        assertTrue(LauncherLayoutPruefung.KACHELN.contains("autoansicht"));
        assertTrue(LauncherLayoutPruefung.hintergrundGueltig("motiv-11"));
        assertTrue(LauncherLayoutPruefung.hintergrundGueltig("motiv-14"));
        assertTrue("0.1.43.4: gerenderte Szenen", LauncherLayoutPruefung.hintergrundGueltig("motiv-15"));
        assertTrue(LauncherLayoutPruefung.hintergrundGueltig("motiv-20"));
        assertFalse(LauncherLayoutPruefung.hintergrundGueltig("motiv-21"));
        String vorlage = lies("../panoptes-launcher/src/main/assets/vorlagen/fahrzeug.json");
        LauncherLayoutPruefung.Ergebnis e = LauncherLayoutPruefung.pruefen(new JSONObject(vorlage), Collections.<String>emptySet());
        assertNotNull(e.layout);
        assertEquals("nichts fällt weg", 0, e.bereinigt);
        assertEquals("0.1.43.4: Vorlage Fahrzeug mit gerenderter Stadt", "motiv-16", e.layout.getString("hintergrund"));
        String web = lies("src/main/assets/web/local/launcher.html");
        assertTrue(web.contains("KACHELN.push('fahrstatus', 'autoansicht');"));
        for (String l : new String[]{"de", "en", "fr", "it", "nl", "es", "pt", "tr", "pl", "hu"}) {
            String j = lies("src/main/assets/web/i18n/" + l + ".json");
            assertTrue(l, j.contains("\"k_fahrstatus\"") && j.contains("\"k_autoansicht\""));
        }
    }
}
