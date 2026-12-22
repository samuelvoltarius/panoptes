package at.greenchili.surfmate.tacho.oem;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * 0.1.43.28 (DashCast Nr. 6) HUD-Pfeile: Schutzauflagen der Koordination als Test.
 * Gate und Standard aus, HUD-Schalter nur bei Start und zurueckgestellt, Fehler = sofort aus ohne Schleife,
 * nur Navi-Register, Schreibrate begrenzt, Rechte-Wrapper nur in {@link HudSdkSchreiber}.
 */
public class HudPfeileTest {

    /** Eine Rechtepruefung, die immer „erlaubt“ meldet (Java oder Kotlin). */
    private static final java.util.regex.Pattern UEBERSCHREIBT = java.util.regex.Pattern.compile(
            "(int\\s+(check|enforce)\\w*Permission\\s*\\([^)]*\\)\\s*\\{\\s*return\\s+PackageManager\\.PERMISSION_GRANTED)"
            + "|(override\\s+fun\\s+check\\w*Permission\\s*\\([^)]*\\)\\s*(:\\s*Int)?\\s*=\\s*PackageManager\\.PERMISSION_GRANTED)");

    /** Schreiber-Attrappe: merkt jeden Aufruf, kann ablehnen oder werfen. */
    static final class Attrappe implements HudPfeile.Schreiber {
        final List<String> log = new ArrayList<>();
        int schalter = HudSdkSchreiber.HUD_AUS;
        int fehlerBeiRegister = -1;
        boolean werfen;

        @Override public int zahl(int r, int w) throws Exception {
            assertTrue("nur Navi-Register: " + r, HudSdkSchreiber.NAVI_REGISTER.contains(r));
            log.add("zahl:" + r + "=" + w);
            if (werfen) throw new IllegalStateException("kaputt");
            return r == fehlerBeiRegister ? 7 : 0;
        }
        @Override public int bytes(int r, byte[] w) { log.add("bytes:" + r); return 0; }
        @Override public int hudSchalter(int w) { log.add("hud:" + w); schalter = w; return 0; }
        @Override public int hudSchalterLesen() { return schalter; }
    }

    static final class Tor implements HudPfeile.Gate {
        boolean an = true, frei = true;
        @Override public boolean schalter() { return an; }
        @Override public boolean plattformUndKohorte() { return frei; }
    }

    @Test
    public void ohneSchalterOderGateNichts() {
        Attrappe a = new Attrappe();
        Tor t = new Tor();
        t.an = false;
        HudPfeile h = new HudPfeile(a, t);
        assertFalse(h.frame(11, 300, 5000, 600, 0, true, 0));
        t.an = true;
        t.frei = false;
        assertFalse(h.frame(11, 300, 5000, 600, 0, true, 1000));
        assertEquals("nicht_freigegeben", h.grund());
        assertTrue("nichts geschrieben", a.log.isEmpty());
        assertTrue(HudPfeile.dilink3OhneAaos("3", 29));
        assertFalse("DiLink 5 / AAOS nie", HudPfeile.dilink3OhneAaos("3", 33));
        assertFalse(HudPfeile.dilink3OhneAaos("4", 29));
    }

    @Test
    public void hudSchalterNurBeimStartUndZurueck() {
        Attrappe a = new Attrappe();
        Tor t = new Tor();
        HudPfeile h = new HudPfeile(a, t);
        assertTrue(h.frame(11, 300, 5000, 600, 0, true, 0));
        assertEquals("hud:" + HudSdkSchreiber.HUD_AN, a.log.get(0));
        h.stopp("ende");
        assertEquals("hud:" + HudSdkSchreiber.HUD_AUS, a.log.get(a.log.size() - 1));
        // War er schon an, bleibt er unberuehrt (auch am Ende)
        a.log.clear();
        a.schalter = HudSdkSchreiber.HUD_AN;
        h.frame(11, 300, 5000, 600, 0, true, 10_000);
        h.stopp("ende");
        for (String s : a.log) assertFalse(s, s.startsWith("hud:"));
        // Unbekannt = nicht anfassen
        a.log.clear();
        a.schalter = -1;
        h.frame(11, 300, 5000, 600, 0, true, 20_000);
        h.stopp("ende");
        for (String s : a.log) assertFalse(s, s.startsWith("hud:"));
    }

    @Test
    public void schreibrateBegrenztUndNurAenderungen() {
        Attrappe a = new Attrappe();
        HudPfeile h = new HudPfeile(a, new Tor());
        h.frame(11, 300, 5000, 600, 0, true, 0);
        int n = a.log.size();
        for (long z = 50; z < 500; z += 50) h.frame(11, 290, 5000, 600, 0, true, z);
        assertEquals("innerhalb 500 ms nichts", n, a.log.size());
        h.frame(11, 300, 5000, 600, 0, true, 600);
        assertEquals("gleiche Werte, kein Lebenszeichen faellig: nichts", n, a.log.size());
        h.frame(11, 250, 5000, 600, 0, true, 1200);
        assertTrue(a.log.size() > n);
        assertEquals(15, HudSdkSchreiber.NAVI_REGISTER.size() + 1);   // 14 Instrument-Register + HUD-Schalter
    }

    @Test
    public void fehlerSofortAusOhneSchleifeBisSchalterNeu() {
        Attrappe a = new Attrappe();
        Tor t = new Tor();
        HudPfeile h = new HudPfeile(a, t);
        a.fehlerBeiRegister = HudSdkSchreiber.GUIDE_SIMPLE;
        assertFalse(h.frame(11, 300, 5000, 600, 0, true, 0));
        assertFalse(h.aktiv());
        assertEquals("fehler_gesperrt", h.grund());
        assertEquals("HUD-Schalter zurueck", "hud:" + HudSdkSchreiber.HUD_AUS, a.log.get(a.log.size() - 1));
        int n = a.log.size();
        for (long z = 1000; z < 60_000; z += 1000) assertFalse(h.frame(11, 300, 5000, 600, 0, true, z));
        assertEquals("kein Wiederholen", n, a.log.size());
        // Ausnahme statt Ablehnung: ebenso
        t.an = false;
        h.frame(11, 300, 5000, 600, 0, true, 61_000);
        t.an = true;
        a.fehlerBeiRegister = -1;
        assertTrue("nach Aus/Ein wieder frei", h.frame(11, 300, 5000, 600, 0, true, 62_000));
        a.werfen = true;
        assertFalse(h.frame(11, 100, 5000, 600, 0, true, 63_000));
        assertEquals("fehler_gesperrt", h.grund());
    }

    @Test
    public void waechterUndNotknopf() throws Exception {
        Attrappe a = new Attrappe();
        HudPfeile h = new HudPfeile(a, new Tor());
        h.frame(11, 300, 5000, 600, 0, true, 0);
        h.pruefeAlter(11_000, 12_000);
        assertTrue(h.aktiv());
        h.pruefeAlter(12_000, 12_000);
        assertFalse(h.aktiv());
        assertTrue(a.log.contains("zahl:" + HudSdkSchreiber.NAVI_STATUS + "=" + HudSdkSchreiber.NAVI_STATUS_AUS));
        String normal = lies("app/src/main/java/at/greenchili/surfmate/tacho/TachoNaviApp.java");
        int i = normal.indexOf("public static synchronized JSONObject tachoNormal()");
        assertTrue(normal.indexOf("HudPfeile.notAus(\"tacho_normal\")", i) - i < 300);
        String bruecke = lies("app/src/main/java/at/greenchili/surfmate/tacho/oem/OemNavigationBridge.java");
        assertTrue(bruecke.contains("HudPfeile.notAus(\"client\");"));
        assertTrue(bruecke.contains("HudPfeile.waechter("));
    }

    @Test
    public void symboleOhneErfundeneRichtung() {
        assertEquals(2, HudPfeile.symbol(10, 0));
        assertEquals(8, HudPfeile.symbol(11, 0));
        assertEquals(10, HudPfeile.symbol(12, 0));
        assertEquals(9, HudPfeile.symbol(13, 0));
        assertEquals(7, HudPfeile.symbol(14, 0));
        assertEquals(3, HudPfeile.symbol(16, 0));
        assertEquals(1, HudPfeile.symbol(15, 0));
        assertEquals(48, HudPfeile.symbol(4, 0));
        assertEquals(27, HudPfeile.symbol(26, 3));   // Kreisverkehr 3. Ausfahrt, gegen den Uhrzeigersinn
        assertEquals(11, HudPfeile.symbol(26, 0));
        assertEquals(11, HudPfeile.symbol(99, 0));
        assertEquals(11, HudPfeile.symbol(8, 0));
    }

    @Test
    public void nurNaviRegisterUndNurErlaubteSchalterwerte() throws Exception {
        HudSdkSchreiber s = new HudSdkSchreiber(null);
        for (int fremd : new int[] {0x4C10E025 /* HUD-Modus */, 0x4C10E018 /* Helligkeit */, 0x4C10E015 /* NAVI_SCREEN_STATUS */, 2, 3}) {
            try { s.zahl(fremd, 1); fail("fremdes Register " + fremd); } catch (IllegalArgumentException ok) { }
        }
        try { s.bytes(HudSdkSchreiber.GUIDE_SIMPLE, new byte[0]); fail(); } catch (IllegalArgumentException ok) { }
        try { s.hudSchalter(3); fail(); } catch (IllegalArgumentException ok) { }
    }

    @Test
    public void wrapperNurAnEinerStelle() throws Exception {
        Path wurzel = Paths.get(new java.io.File("app/src/main/java").isDirectory() ? "app/src/main/java" : "src/main/java");
        List<String> mitWrapper = new ArrayList<>(), mitSchreiber = new ArrayList<>();
        try (Stream<Path> st = Files.walk(wurzel)) {
            for (Path p : (Iterable<Path>) st.filter(x -> x.toString().endsWith(".java") || x.toString().endsWith(".kt"))::iterator) {
                String s = new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
                String n = p.getFileName().toString();
                if (UEBERSCHREIBT.matcher(s).find() || s.contains("NurHudKontext")) mitWrapper.add(n);
                if (s.contains("HudSdkSchreiber") && !n.equals("HudSdkSchreiber.java")) mitSchreiber.add(n);
            }
        }
        assertEquals("Rechte-Wrapper nur im HUD-Schreibweg", java.util.Collections.singletonList("HudSdkSchreiber.java"), mitWrapper);
        assertEquals("Schreibweg nur ueber HudPfeile", java.util.Collections.singletonList("HudPfeile.java"), mitSchreiber);
        String s = lies("app/src/main/java/at/greenchili/surfmate/tacho/oem/HudSdkSchreiber.java");
        assertTrue(s.contains("private static final class NurHudKontext extends ContextWrapper"));
        assertTrue(s.contains("Copyright (c) 2026 Cedric Carre"));
        String code = s.replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("//[^\\n]*", "");
        for (String v : new String[] {"cluster.spi", "/dev/can", "BYDAutoTestDevice", "service call", "Fission", "reboot", "exec("})
            assertFalse(v, code.contains(v));
        assertTrue(lies("THIRD_PARTY_NOTICES.md").contains("Cedric Carre"));
    }

    @Test
    public void standardAusUndRisikoBestaetigen() throws Exception {
        String api = lies("app/src/main/java/at/greenchili/surfmate/server/TachoApiHandler.java");
        assertTrue(api.contains("!in.optBoolean(\"risikoVerstanden\", false)"));
        assertTrue(lies("app/src/main/java/at/greenchili/surfmate/tacho/oem/HudPfeile.java").contains("nav.optBoolean(SCHALTER, false)"));
        assertTrue(lies("app/src/main/java/at/greenchili/surfmate/server/WebHandyGuard.java").contains("\"/api/tacho/hud\","));
    }

    static String lies(String r) throws IOException {
        Path p = Paths.get(r);
        if (!Files.exists(p)) p = Paths.get("..", r);
        if (!Files.exists(p) && r.startsWith("app/")) p = Paths.get(r.substring(4));
        return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
    }
}
