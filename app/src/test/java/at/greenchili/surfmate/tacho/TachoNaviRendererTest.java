package at.greenchili.surfmate.tacho;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 0.1.43.30 Navi im Tacho: Renderer (node, echter tacho-designs.js + tacho-galerie.js mit aufzeichnendem Canvas) und
 * Kern = Oberflaeche fuer die neuen Elemente {@code naviinfo} und {@code blitzer}.
 */
public class TachoNaviRendererTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static final String DES = "app/src/main/assets/web/shared/tacho-designs.js";
    private static final String GAL = "app/src/main/assets/web/shared/tacho-galerie.js";

    static JSONObject freiDesign() throws Exception {
        return new JSONObject().put("format", TachoEigen.FORMAT).put("version", 2)
                .put("hintergrund", new JSONObject().put("art", "farbe").put("farbe", "#0E1620"))
                .put("elemente", new JSONArray()
                        .put(new JSONObject().put("typ", "zahl").put("wert", "tempo").put("x", 650).put("y", 100).put("b", 300).put("h", 160))
                        .put(new JSONObject().put("typ", "naviinfo").put("x", 20).put("y", 40).put("b", 520).put("h", 180)
                                .put("farbe", "#123456").put("ausrichtung", "rechts").put("takt", 500))
                        .put(new JSONObject().put("typ", "blitzer").put("x", 20).put("y", 300).put("b", 320).put("h", 110)
                                .put("schrift", "breit").put("ausrichtung", "mitte").put("blinken", true)));
    }

    @Test
    public void rendererZeichnetNaviUndBlitzer() throws Exception {
        JSONObject r = node(""
                + "const daten = { kmh: 48, soc: 64, reichweiteKm: 287, limit: 50, limitQuelle: 'waze',\n"
                + "  navi: { typ: 10, distanzM: 300, strasse: 'Grazer Straße', quelle: 'waze', ausfahrt: 0 },\n"
                + "  blitzer: { meter: 350, limit: 50 } };\n"
                + "out.navi = zeichne('navi', daten);\n"
                + "out.naviLeer = zeichne('navi', { kmh: 30 });\n"
                + "out.kreisel = zeichne('navi', { kmh: 30, navi: { typ: 26, distanzM: 120, ausfahrt: 2, quelle: 'maps' } });\n"
                + "const pr = T.pruefeFrei(" + freiDesign() + ");\n"
                + "out.frei = pr;\n"
                + "out.eigen = zeichne('eigen', Object.assign({ eigen: pr.eigen }, daten));\n"
                + "out.eigenLeer = zeichne('eigen', { kmh: 20, eigen: pr.eigen });\n"
                + "out.galerie = T.DESIGNS.indexOf('navi') >= 0;\n"
                + "out.arten = T.arten('navi');\n");
        List<String> t = texte(r.getJSONArray("navi"));
        assertTrue(t.toString(), t.contains("300 m"));
        assertTrue(t.toString(), t.contains("Grazer Straße"));
        assertTrue(t.toString(), t.contains("Waze"));
        assertTrue(t.toString(), t.contains("48"));
        assertTrue("Limit-Schild", t.contains("50"));
        assertTrue("Blitzer-Entfernung", t.contains("350 m"));
        List<String> leer = texte(r.getJSONArray("naviLeer"));
        assertFalse("ohne Hinweis nichts vortaeuschen", leer.contains("Grazer Straße") || leer.contains("300 m") || leer.contains("350 m"));
        List<String> k = texte(r.getJSONArray("kreisel"));
        assertTrue(k.toString(), k.contains("100 m") && k.contains("2. Ausfahrt"));
        assertTrue(k.toString(), k.contains("Google Maps"));
        List<String> e = texte(r.getJSONArray("eigen"));
        assertTrue(e.toString(), e.contains("Grazer Straße") && e.contains("350 m"));
        List<String> el = texte(r.getJSONArray("eigenLeer"));
        assertFalse(el.contains("350 m"));
        assertTrue(r.getBoolean("galerie"));
        assertEquals("[\"navi\",\"digital\"]", r.getJSONArray("arten").toString());

        // Kern = Oberflaeche
        TachoEigen.Ergebnis kern = TachoFrei.pruefen(freiDesign());
        assertNotNull(kern);
        JSONObject seite = r.getJSONObject("frei");
        assertTrue("Kern: " + kern.eigen + "\nSeite: " + seite.getJSONObject("eigen"),
                TachoFreiTest.gleich(kern.eigen, seite.getJSONObject("eigen")));
        List<String> w = new ArrayList<>();
        JSONArray sw = seite.getJSONArray("warnungen");
        for (int i = 0; i < sw.length(); i++) w.add(sw.getString(i));
        assertEquals(kern.warnungen, w);
        JSONObject ni = kern.eigen.getJSONArray("elemente").getJSONObject(1);
        assertEquals("naviinfo", ni.getString("typ"));
        assertEquals("rechts", ni.getString("ausrichtung"));
        assertFalse("kein Takt", ni.has("takt"));
        assertFalse("Kontrast: dunkle Farbe auf dunklem Grund wird hell", "#123456".equals(ni.getString("farbe")));
        JSONObject bl = kern.eigen.getJSONArray("elemente").getJSONObject(2);
        assertEquals("blitzer", bl.getString("typ"));
        assertEquals("breit", bl.getString("schrift"));
        assertFalse("Blitzer kennt keine Ausrichtung und kein Blinken", bl.has("ausrichtung") || bl.has("blinken"));
        assertTrue(TachoFrei.info("naviinfo") && TachoFrei.info("blitzer"));
    }

    @Test
    public void editorUndGalerieVertraege() throws Exception {
        String ges = lies("app/src/main/assets/web/shared/tacho-gestalten.js");
        assertTrue(ges.contains("['n_naviinfo', 'Navi', { typ: 'naviinfo'"));
        assertTrue(ges.contains("['n_blitzer', 'Blitzer', { typ: 'blitzer'"));
        for (String l : new String[] {"de", "en", "fr", "it", "nl", "es", "pt", "tr", "pl", "hu"}) {
            JSONObject j = new JSONObject(lies("app/src/main/assets/web/i18n/" + l + ".json"));
            for (String k : new String[] {"n_naviinfo", "n_blitzer"})
                assertTrue(l + " " + k, j.getJSONObject("tacho_gestalten").optString(k).length() > 1);
            assertTrue(l, j.getJSONObject("vehicle_control").optString("cluster_design_navi").length() > 1);
            for (String k : new String[] {"navi_titel", "navi_lead", "navi_an", "navi_frage", "navi_zugang_knopf", "navi_zugang_ja",
                    "navi_zugang_fehlt", "navi_zugang_keine_seite", "navi_zugang_nur_auto", "navi_zugang_unbekannt", "blitzer_an", "blitzer_lead"})
                assertTrue(l + " " + k, j.getJSONObject("tacho_ausbau").optString(k).length() > 1);
        }
        String aus = lies("app/src/main/assets/web/shared/tacho-ausbau.js");
        assertTrue("Einschalten nur nach Rueckfrage", aus.contains("if (v && !window.confirm(t('tacho_ausbau.navi_frage'"));
        assertTrue("Zugriff gibt nur Android selbst", aus.contains("AndroidBridge.openNotificationAccessSettings()"));
        assertEquals("Navi", TachoAuswahl.designName("navi"));
        assertTrue(TachoAnsicht.GALERIE.contains("navi"));
    }

    private static List<String> texte(JSONArray a) throws Exception {
        List<String> l = new ArrayList<>();
        for (int i = 0; i < a.length(); i++) l.add(a.getString(i));
        return l;
    }

    private JSONObject node(String code) throws Exception {
        File h = tmp.newFile("h.js");
        String js = ""
                + "const fs = require('fs'); const vm = require('vm');\n"
                + "global.window = global; global.devicePixelRatio = 1;\n"
                + "global.document = { documentElement: { lang: 'de' }, readyState: 'complete', addEventListener() {} };\n"
                + "global.requestAnimationFrame = function () {}; global.addEventListener = function () {};\n"
                + "global.Image = function () { this.complete = false; };\n"
                + "vm.runInThisContext(fs.readFileSync(" + JSONObject.quote(abs(DES)) + ", 'utf8'));\n"
                + "vm.runInThisContext(fs.readFileSync(" + JSONObject.quote(abs(GAL)) + ", 'utf8'));\n"
                + "const T = window.PanoptesTacho;\n"
                // 0.1.43.30: Woerter kommen aus der Sprachdatei (wie in der App)
                + "T.sprache('de', JSON.parse(fs.readFileSync(" + JSONObject.quote(abs("app/src/main/assets/web/i18n/de.json")) + ", 'utf8')).tacho_bild);\n"
                + "function leinwand() {\n"
                + "  const texte = []; let px = 10;\n"
                + "  const grad = { addColorStop() {} };\n"
                + "  const ctx = new Proxy({}, { get(o, k) {\n"
                + "    if (k === 'fillText') return function (s) { texte.push(String(s)); };\n"
                + "    if (k === 'measureText') return function (s) { return { width: String(s).length * px * 0.5 }; };\n"
                + "    if (k === 'createLinearGradient' || k === 'createRadialGradient' || k === 'createPattern') return function () { return grad; };\n"
                + "    if (k === 'getImageData') return function () { return { data: [] }; };\n"
                + "    if (k in o) return o[k];\n"
                + "    return function () {};\n"
                + "  }, set(o, k, v) { if (k === 'font') { const m = /(\\d+)px/.exec(v); if (m) px = +m[1]; } o[k] = v; return true; } });\n"
                + "  return { ctx, texte, canvas: { width: 1280, height: 480, clientWidth: 1280, clientHeight: 480, getContext() { return ctx; } } };\n"
                + "}\n"
                + "function zeichne(dsg, d) {\n"
                + "  const l = leinwand(); const v = T.create(l.canvas, { design: dsg });\n"
                + "  const x = Object.assign({ design: dsg }, d); v.setze(x); v.jetztZeichnen(); v.stop();\n"
                + "  return l.texte;\n"
                + "}\n"
                + "const out = {};\n" + code + "console.log(JSON.stringify(out));\n";
        Files.write(h.toPath(), js.getBytes(StandardCharsets.UTF_8));
        String res = lauf(h);
        assumeTrue("node nicht vorhanden", res != null);
        String[] zeilen = res.trim().split("\n");
        return new JSONObject(zeilen[zeilen.length - 1]);
    }

    private static String lauf(File script) {
        try {
            Process p = new ProcessBuilder("node", script.getAbsolutePath()).redirectErrorStream(true).start();
            if (!p.waitFor(60, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return null;
            }
            String s = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (p.exitValue() != 0) throw new AssertionError("node: " + s);
            return s;
        } catch (java.io.IOException e) {
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    private static String abs(String pfad) {
        Path p = Paths.get(pfad);
        if (!Files.exists(p)) p = Paths.get("..").resolve(pfad);
        return p.toAbsolutePath().normalize().toString();
    }

    private static String lies(String pfad) throws Exception {
        return new String(Files.readAllBytes(Paths.get(abs(pfad))), StandardCharsets.UTF_8);
    }
}
