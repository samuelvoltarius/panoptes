package at.greenchili.surfmate.tacho;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.server.HttpServer;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * P2 (06.12.2026): Design „Zwilling“ mit Seiten-Reitern, Live-Umgebung und Live-Steigung im Panoptes-Tacho.
 * Vertrag Kern ↔ Renderer, Regeln (nur sichtbar abfragen, Regel nur Seite), Ruhe, Kontrast, ES5, Sprachen.
 */
public class TachoSeitenTest {

    private static final String ZW = "app/src/main/assets/web/shared/tacho-zwilling.js";
    private static final String SEI = "app/src/main/assets/web/shared/tacho-seiten.js";

    private static String lies(String r) throws Exception { return TachoFaehigkeitTest.lies(r).replace("\r\n", "\n"); }

    // ------------------------------------------------------------ Kern

    @Test
    public void seitenGueltigUndRundum() {
        assertEquals(List.of("tacho", "umgebung", "steigung", "navi"), TachoSeiten.SEITEN);
        assertEquals("tacho", TachoSeiten.seite(null));
        assertEquals("tacho", TachoSeiten.seite("fremd"));
        assertEquals("umgebung", TachoSeiten.seite(" Umgebung "));
        assertEquals("umgebung", TachoSeiten.naechste("tacho"));
        assertEquals("tacho", TachoSeiten.naechste("navi"));
        assertEquals("steigung", TachoSeiten.ziel("weiter", "umgebung"));
        assertEquals("navi", TachoSeiten.ziel("NAVI", "tacho"));
        assertNull(TachoSeiten.ziel("kamera", "tacho"));
        assertNull(TachoSeiten.ziel("", "tacho"));
    }

    @Test
    public void steigungNurPlausibel() {
        assertEquals(Integer.valueOf(0), TachoSeiten.steigungProzent(0));
        assertEquals(Integer.valueOf(10), TachoSeiten.steigungProzent(Math.toDegrees(Math.atan(0.10))));
        assertEquals(Integer.valueOf(-7), TachoSeiten.steigungProzent(Math.toDegrees(Math.atan(-0.07))));
        assertNull(TachoSeiten.steigungProzent(Double.NaN));
        assertNull("über 40 % unplausibel", TachoSeiten.steigungProzent(Math.toDegrees(Math.atan(0.5))));
        assertNull(TachoSeiten.steigungProzent(60));
    }

    @Test
    public void datenNurBeimDesignUndUmgebungNurSichtbarAufIhrerSeite() throws Exception {
        AtomicInteger abfragen = new AtomicInteger();
        JSONObject live = new JSONObject().put("an", true).put("status", "live").put("hz", 4.2).put("alterMs", 300)
                .put("objekte", new JSONArray()
                        .put(new JSONObject().put("seite", "front").put("quer", 0).put("zone", "nah").put("typ", "auto")
                                .put("kasten", "geheim"))
                        .put(new JSONObject().put("seite", "dach").put("quer", 0).put("zone", "nah").put("typ", "auto"))
                        .put(new JSONObject().put("seite", "rear").put("quer", 7).put("zone", "fern").put("typ", "person"))
                        .put(new JSONObject().put("seite", "left").put("quer", 0).put("zone", "nah").put("typ", "hund")));
        java.util.concurrent.Callable<JSONObject> q = () -> { abfragen.incrementAndGet(); return live; };

        // anderes Design: nichts
        JSONObject r = new JSONObject();
        TachoSeiten.daten(r, "klar", "umgebung", true, 5.0, q);
        assertFalse(r.has("seite") || r.has("steigung") || r.has("umgebung"));
        assertEquals(0, abfragen.get());

        // Zwilling, Seite tacho: Seite + Steigung, keine Umgebung, keine Abfrage
        r = new JSONObject();
        TachoSeiten.daten(r, "zwilling", "tacho", true, Math.toDegrees(Math.atan(0.06)), q);
        assertEquals("tacho", r.getString("seite"));
        assertEquals(6, r.getJSONObject("steigung").getInt("prozent"));
        assertFalse(r.has("umgebung"));
        assertEquals(0, abfragen.get());

        // Seite umgebung, aber Ansicht nicht sichtbar: keine Abfrage (die zählt als „sichtbar“)
        r = new JSONObject();
        TachoSeiten.daten(r, "zwilling", "umgebung", false, Double.NaN, q);
        assertFalse(r.has("umgebung") || r.has("steigung"));
        assertEquals(0, abfragen.get());

        // sichtbar: nur die Skizzen-Felder aus festen Listen
        r = new JSONObject();
        TachoSeiten.daten(r, "zwilling", "umgebung", true, Double.NaN, q);
        assertEquals(1, abfragen.get());
        JSONObject u = r.getJSONObject("umgebung");
        assertEquals("live", u.getString("status"));
        assertFalse(u.has("hz") || u.has("alterMs"));
        JSONArray o = u.getJSONArray("objekte");
        assertEquals(2, o.length());
        assertFalse(o.getJSONObject(0).has("kasten"));
        assertEquals(1, o.getJSONObject(1).getInt("quer"));

        // nicht live: keine Objekte, auch wenn welche kämen; Fremd-Status wird „keine_erkennung“
        JSONObject alt = TachoSeiten.umgebungFuerTacho(new JSONObject(live.toString()).put("status", "keine_erkennung"));
        assertEquals(0, alt.getJSONArray("objekte").length());
        assertEquals("keine_erkennung", TachoSeiten.umgebungFuerTacho(new JSONObject().put("status", "frei")).getString("status"));
        assertEquals("aus", TachoSeiten.umgebungFuerTacho(null).getString("status"));
        // Fehler in der Abfrage: ehrlich „aus“ statt Absturz
        r = new JSONObject();
        TachoSeiten.daten(r, "zwilling", "umgebung", true, Double.NaN, () -> { throw new IllegalStateException(); });
        assertEquals("aus", r.getJSONObject("umgebung").getString("status"));
    }

    @Test
    public void designImKernUndInDerAuswahl() throws Exception {
        assertTrue(TachoAnsicht.DESIGNS.contains("zwilling"));
        assertEquals("zwilling", TachoAnsicht.design("zwilling"));
        assertEquals("Zwilling", TachoAuswahl.designName("zwilling"));
        assertEquals("design", TachoAuswahl.ziel("design:zwilling")[0]);
        // Reihenfolge wie die Anmeldung im Renderer: Basis, Galerie, Zwilling, Vorlagen
        int g = TachoAnsicht.DESIGNS.indexOf(TachoAnsicht.GALERIE.get(TachoAnsicht.GALERIE.size() - 1));
        assertEquals(g + 1, TachoAnsicht.DESIGNS.indexOf("zwilling"));
        assertEquals(g + 2, TachoAnsicht.DESIGNS.indexOf(TachoAnsicht.VORLAGEN.get(0)));
        String kern = lies("app/src/main/java/at/greenchili/surfmate/tacho/TachoAnsicht.java");
        assertTrue(kern.contains("TachoSeiten.daten(r, aktiv || mitte, steigungGrad);"));
        assertTrue("vor dem frühen Ende der Mitte-Ansicht", kern.indexOf("TachoSeiten.daten(r") < kern.indexOf("r.put(\"mitte\", true)"));
        String akt = lies("app/src/main/java/at/greenchili/surfmate/tacho/TachoAnsichtActivity.kt");
        assertTrue(akt.contains("for (k in arrayOf(\"seite\", \"steigung\", \"umgebung\")) if (a.has(k)) d.put(k, a.opt(k))"));
    }

    // ------------------------------------------------------------ Renderer

    @Test
    public void rendererMeldetZwillingMitDenSeitenDesKerns() throws Exception {
        String js = lies(ZW);
        Matcher m = Pattern.compile("T\\.registriere\\('([a-z]+)'").matcher(js);
        List<String> namen = new ArrayList<>();
        while (m.find()) namen.add(m.group(1));
        assertEquals(TachoSeiten.DESIGNS, namen);
        assertTrue(js.contains("var SEITEN = ['tacho', 'umgebung', 'steigung', 'navi'];"));
        String des = lies("app/src/main/assets/web/shared/tacho-designs.js");
        assertTrue(des.contains("'seite', 'steigung', 'umgebung'];"));
        assertTrue(des.contains("wort: wort"));
        for (String s : new String[] {"app/src/main/assets/web/local/display.html", "app/src/main/assets/web/local/tacho-ansicht.html"}) {
            String html = lies(s);
            int gal = html.indexOf("tacho-galerie.js"), zw = html.indexOf("tacho-zwilling.js"), vor = html.indexOf("tacho-vorlagen.js");
            assertTrue(s, gal > 0 && zw > gal && vor > zw);
        }
        String dsp = lies("app/src/main/assets/web/local/display.html");
        assertTrue(dsp.contains("<section id=\"tachoSeiten\"") && dsp.indexOf("<script src=\"../shared/tacho-seiten.js") > dsp.indexOf("<script src=\"../shared/tacho-designs.js"));
        // Tempo auf jeder Seite: Skala immer, Zahl groß oder klein
        assertTrue(js.contains("tempoSkala(c, w, h, u, th, d, H);"));
        for (String f : new String[] {"function seiteUmgebung", "function seiteSteigung", "function seiteNavi"}) {
            int a = js.indexOf(f), b = js.indexOf("\n    }\n", a);
            assertTrue(f, js.substring(a, b).contains("tempoKlein(c, w, u, th, d, H);"));
        }
        // ehrlich: Lage geschätzt, nie „frei“; Steigung ohne Wert sagt das
        assertTrue(js.contains("'p2_umg_geschaetzt'") && js.contains("'p2_kein_wert'"));
        assertFalse(js.toLowerCase().contains("'frei'"));
    }

    @Test
    public void ruhigOhneNetzUndEs5() throws Exception {
        for (String datei : new String[] {ZW, SEI}) {
            String js = lies(datei);
            for (String verboten : new String[] {"setInterval", "setTimeout", "requestAnimationFrame", "Math.random", "Date.now",
                    "XMLHttpRequest", "http:", "https:", "=>", "let ", "const ", "`", "?.", "??", "shadowBlur"})
                assertFalse(datei + ": " + verboten, js.contains(verboten));
        }
        assertFalse("Renderer lädt nichts", lies(ZW).contains("fetch("));
    }

    private static Map<String, String> farben(String block) {
        Map<String, String> r = new HashMap<>();
        Matcher m = Pattern.compile("(\\w+): '(#[0-9A-Fa-f]{6})'").matcher(block);
        while (m.find()) r.put(m.group(1), m.group(2));
        return r;
    }

    @Test
    public void textKontrastMindestens45() throws Exception {
        String js = lies(ZW);
        int a = js.indexOf("var THEMA = {"), b = js.indexOf("};", a);
        Map<String, String> th = farben(js.substring(a, b));
        for (String text : new String[] {"fg", "dim", "ring", "ring2", "kraft", "kraft2", "reku", "warn"})
            for (String bg : new String[] {"bg0", "bg1"}) {
                double k = TachoGalerieTest.kontrast(th.get(text), th.get(bg));
                assertTrue(text + "/" + bg + " = " + k, k >= 4.5);
            }
        assertFalse("eigene Farben, kein Orange-Verlauf", th.containsValue("#FF5A1F") || th.containsValue("#FF6A00"));
    }

    // ------------------------------------------------------------ Wege und Rechte

    @Test
    public void regelDarfNurDieSeiteWechseln() throws Exception {
        Method erlaubt = HttpServer.class.getDeclaredMethod("isAutomationAllowed", String.class);
        erlaubt.setAccessible(true);
        assertTrue((Boolean) erlaubt.invoke(null, "/api/tacho/seite"));
        assertFalse((Boolean) erlaubt.invoke(null, "/api/tacho/ansicht"));
        assertFalse((Boolean) erlaubt.invoke(null, "/api/tacho/seite/x"));
        assertFalse((Boolean) erlaubt.invoke(null, "/api/tacho/optionen"));
        String api = lies("app/src/main/java/at/greenchili/surfmate/server/TachoApiHandler.java");
        assertTrue(api.contains("if (HttpServer.isAutomationRequest()) ok = false;"));
        String guard = lies("app/src/main/java/at/greenchili/surfmate/server/WebHandyGuard.java");
        assertTrue("Handy-Web gesperrt", guard.contains("\"/api/tacho/seite\","));
        String act = lies("app/src/main/java/at/greenchili/surfmate/automation/action/Actions.java");
        assertTrue(act.contains("new Label(\"tachoSeite\", \"automation.tacho_seite\")"));
        assertTrue(act.contains("\"clusterBrightness\", \"stopClusterCast\", \"tachoSeite\""));
        Method angeboten = at.greenchili.surfmate.automation.action.Actions.class
                .getDeclaredMethod("isOffered", String.class, boolean.class, boolean.class);
        angeboten.setAccessible(true);
        assertFalse("nur mit Tacho angeboten", (Boolean) angeboten.invoke(null, "tachoSeite", false, false));
        assertTrue((Boolean) angeboten.invoke(null, "tachoSeite", true, false));
    }

    @Test
    public void sprachenVollstaendig() throws Exception {
        String[] bild = {"p2_steigung", "p2_gefaelle", "p2_eben", "p2_kein_wert", "p2_sensor", "p2_umg_aus", "p2_umg_keine",
                "p2_umg_start", "p2_umg_pause", "p2_umg_geschaetzt", "p2_nah", "p2_mittel", "p2_fern", "p2_strecke", "p2_dauer"};
        String[] ui = {"titel", "info", "seite_tacho", "seite_umgebung", "seite_steigung", "seite_navi", "design_waehlen",
                "design_aktiv", "umgebung_schalter", "umgebung_info", "steigung_info", "gespeichert", "fehler"};
        String[] auto = {"tacho_seite", "tacho_seite_description", "tacho_seite_wahl", "tacho_seite_weiter", "tacho_seite_tacho",
                "tacho_seite_umgebung", "tacho_seite_steigung", "tacho_seite_navi"};
        String js = lies(ZW);
        for (String k : bild) assertTrue("Renderer nutzt " + k, js.contains("'" + k + "'"));
        for (String l : new String[] {"de", "en", "fr", "it", "nl", "es", "pt", "tr", "pl", "hu"}) {
            JSONObject j = new JSONObject(lies("app/src/main/assets/web/i18n/" + l + ".json"));
            for (String k : bild) assertTrue(l + ": " + k, j.getJSONObject("tacho_bild").optString(k, "").length() > 1);
            for (String k : ui) assertTrue(l + ": " + k, j.getJSONObject("p2_cluster").optString(k, "").length() > 1);
            assertTrue(l, j.getJSONObject("vehicle_control").optString("cluster_design_zwilling", "").length() > 1);
            JSONObject s = new JSONObject(lies("app/src/main/assets/server-i18n/" + l + ".json")).getJSONObject("automation");
            for (String k : auto) assertTrue(l + ": " + k, s.optString(k, "").length() > 1);
        }
    }
}
