package at.greenchili.surfmate.tacho;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 0.1.43.30: Das Tacho-Bild spricht die eingestellte Sprache. Keine festen (deutschen) Texte im Renderer, in den
 * Galerie-/Vorlagen-Dateien oder in der Tacho-Seite; alle Wörter stehen in den Sprachdateien (Abschnitt
 * {@code tacho_bild}) in allen 5 Sprachen, und die App gibt Sprache und Wörter an die Seite.
 */
public class TachoSpracheTest {

    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    private static final String WEB = "app/src/main/assets/web/";
    private static final String[] TACHO_DATEIEN = {
            WEB + "shared/tacho-designs.js", WEB + "shared/tacho-galerie.js", WEB + "shared/tacho-vorlagen.js",
            WEB + "local/tacho-ansicht.html", WEB + "shared/tacho-zwilling.js"};   // P2: Design „Zwilling“
    /** Beispielfahrt im Renderer (demo): erfundene Namen, keine Beschriftung. */
    private static final Set<String> BEISPIEL = new LinkedHashSet<>(List.of("Morgenlicht", "Die Grazer Band", "Grazer Straße"));

    private static String lies(String r) throws Exception { return TachoFaehigkeitTest.lies(r).replace("\r\n", "\n"); }

    private static JSONObject worte(String lang) throws Exception {
        return new JSONObject(lies(WEB + "i18n/" + lang + ".json")).getJSONObject(TachoSprache.ABSCHNITT);
    }

    private static Set<String> schluessel(JSONObject o) {
        Set<String> s = new LinkedHashSet<>();
        for (Iterator<String> it = o.keys(); it.hasNext(); ) s.add(it.next());
        return s;
    }

    /** String-Literale ohne Kommentare. */
    private static List<String> literale(String src) {
        String ohne = src.replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("(?s)<!--.*?-->", "");
        List<String> aus = new ArrayList<>();
        for (String zeile : ohne.split("\n")) {
            String z = zeile.trim().startsWith("//") ? "" : zeile;
            Matcher m = Pattern.compile("'((?:[^'\\\\]|\\\\.)*)'|\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(z);
            while (m.find()) aus.add(m.group(1) != null ? m.group(1) : m.group(2));
        }
        return aus;
    }

    @Test
    public void alleWoerterInAllenFuenfSprachen() throws Exception {
        Set<String> de = schluessel(worte("de"));
        assertTrue(de.size() >= 39);
        for (String l : TachoSprache.SPRACHEN) {
            JSONObject w = worte(l);
            assertEquals(l + ": gleiche Schluessel wie de", de, schluessel(w));
            for (String k : de) assertFalse(l + "." + k + " leer", w.getString(k).trim().isEmpty());
        }
        // Alles, was der Renderer abfragt, steht in der Sprachdatei
        Set<String> gebraucht = new LinkedHashSet<>();
        for (String d : TACHO_DATEIEN) {
            Matcher m = Pattern.compile("wort\\('([a-z_0-9]+)'\\)").matcher(lies(d));
            while (m.find()) gebraucht.add(m.group(1));
            m = Pattern.compile("wortN\\('([a-z_0-9]+)', '([a-z_0-9]+)'").matcher(lies(d));
            while (m.find()) { gebraucht.add(m.group(1)); gebraucht.add(m.group(2)); }
        }
        for (String w : TachoFrei.WOERTER) gebraucht.add("w_" + w);
        for (String m : TachoFrei.MODI) gebraucht.add("m_" + m);
        gebraucht.addAll(List.of("reifen", "akku", "tempo", "gleitend", "auto", "fahrt", "ziel", "keine_route"));
        for (String k : gebraucht) assertTrue("fehlt in tacho_bild: " + k, de.contains(k));
        // wirklich uebersetzt (nicht deutsch kopiert)
        for (String k : List.of("blitzer", "waechter_weg", "w_reichweite", "ziel", "keine_route", "reifen")) {
            assertNotEquals("en." + k, worte("de").getString(k), worte("en").getString(k));
        }
    }

    @Test
    public void keineDeutschenTexteFestImTacho() throws Exception {
        JSONObject de = worte("de");
        Set<String> deutsch = new LinkedHashSet<>();
        for (String k : schluessel(de)) {
            String v = de.getString(k).trim();
            if (v.length() >= 4 && !v.equals(worte("en").optString(k).trim())) deutsch.add(v);
        }
        for (String d : TACHO_DATEIEN) {
            String src = lies(d);
            assertFalse(d + ": keine Woertertabelle im Code", src.contains("var WORTE"));
            for (String lit : literale(src)) {
                if (BEISPIEL.contains(lit)) continue;
                for (String w : deutsch) {
                    assertFalse(d + ": fester deutscher Text '" + lit + "'", lit.equals(w) || lit.trim().equals(w));
                }
                assertFalse(d + ": fester Text '" + lit + "'", lit.matches(".*\\b(keine Route|Ziel|während|Aufnahmen|Ausfahrt|Reichweite|Blitzer)\\b.*"));
            }
        }
        String seite = lies(WEB + "local/tacho-ansicht.html");
        assertFalse("Seite ohne feste Sprache", seite.contains("lang=\"de\""));
        String r = lies(WEB + "shared/tacho-designs.js");
        assertFalse("Renderer liest die Sprache nicht mehr aus dem HTML", r.contains("documentElement.lang"));
        assertTrue(r.contains("sprache: sprache,"));
    }

    @Test
    public void appGibtSpracheUndWoerterAnDieSeite() throws Exception {
        String act = lies("app/src/main/java/at/greenchili/surfmate/tacho/TachoAnsichtActivity.kt");
        assertTrue(act.contains("val sprache = TachoSprache.jetzt()"));
        assertTrue(act.contains("d.put(\"sprache\", sprache)"));
        assertTrue(act.contains("d.put(\"worte\", it)"));
        assertTrue("Seite nicht bereit → Woerter erneut", act.contains("if (s == null || s == \"null\") spracheGesendet = \"\""));
        assertTrue(act.contains("assets.open(\"web/i18n/$l.json\")"));
        String seite = lies(WEB + "local/tacho-ansicht.html");
        assertTrue(seite.contains("if (d && d.sprache && d.worte) tachoSprache(d.sprache, d.worte);"));
    }

    @Test
    public void spracheUndWoerterRein() throws Exception {
        assertEquals("de", TachoSprache.normal("de-AT"));
        assertEquals("en", TachoSprache.normal("en_GB"));
        assertEquals("nl", TachoSprache.normal("NL"));
        assertEquals("es", TachoSprache.normal("es-MX"));
        assertEquals("pt", TachoSprache.normal("pt-BR"));
        assertEquals("tr", TachoSprache.normal("tr-TR"));
        assertEquals("pl", TachoSprache.normal("pl"));
        assertEquals("hu", TachoSprache.normal("hu_HU"));
        assertEquals("en", TachoSprache.normal("cs"));
        assertEquals("en", TachoSprache.normal(null));
        String en = lies(WEB + "i18n/en.json"), fr = lies(WEB + "i18n/fr.json");
        JSONObject w = TachoSprache.worte(fr, en);
        assertEquals(worte("fr").getString("blitzer"), w.getString("blitzer"));
        // Luecke im Katalog → Ersatz (englisch), nie leer
        JSONObject teil = new JSONObject().put(TachoSprache.ABSCHNITT, new JSONObject().put("blitzer", "Radar"));
        JSONObject m = TachoSprache.worte(teil.toString(), en);
        assertEquals("Radar", m.getString("blitzer"));
        assertEquals(worte("en").getString("ziel"), m.getString("ziel"));
        assertEquals(0, TachoSprache.worte(null, "kaputt").length());
        // nur Texte
        JSONObject boese = new JSONObject().put(TachoSprache.ABSCHNITT, new JSONObject().put("x", new JSONObject()).put("y", 3));
        assertEquals(0, TachoSprache.worte(boese.toString(), null).length());
    }

    /** Echter Renderer in Node: englische Woerter, und ohne Woerter keine deutschen Reste. */
    @Test
    public void rendererZeichntInDerGesetztenSprache() throws Exception {
        Assume.assumeTrue("node fehlt", nodeDa());
        File h = tmp.newFile("s.js");
        String js = ""
                + "const fs = require('fs'); const vm = require('vm');\n"
                + "global.window = global; global.devicePixelRatio = 1;\n"
                + "global.document = { documentElement: {}, readyState: 'complete', addEventListener() {} };\n"
                + "global.navigator = { language: 'de-AT' };\n"
                + "global.requestAnimationFrame = function () {}; global.addEventListener = function () {};\n"
                + "global.Image = function () { this.complete = false; };\n"
                + "vm.runInThisContext(fs.readFileSync(" + JSONObject.quote(abs(WEB + "shared/tacho-designs.js")) + ", 'utf8'));\n"
                + "vm.runInThisContext(fs.readFileSync(" + JSONObject.quote(abs(WEB + "shared/tacho-galerie.js")) + ", 'utf8'));\n"
                + "const T = window.PanoptesTacho;\n"
                + "function zeichne(dsg, d) {\n"
                + "  const texte = []; const grad = { addColorStop() {} };\n"
                + "  const ctx = new Proxy({}, { get(o, k) {\n"
                + "    if (k === 'fillText') return function (s) { texte.push(String(s)); };\n"
                + "    if (k === 'measureText') return function (s) { return { width: String(s).length * 5 }; };\n"
                + "    if (k === 'createLinearGradient' || k === 'createRadialGradient' || k === 'createPattern') return function () { return grad; };\n"
                + "    if (k === 'getImageData') return function () { return { data: [] }; };\n"
                + "    if (k in o) return o[k]; return function () {}; }, set(o, k, v) { o[k] = v; return true; } });\n"
                + "  const v = T.create({ width: 1280, height: 480, clientWidth: 1280, clientHeight: 480, getContext() { return ctx; } }, { design: dsg });\n"
                + "  v.setze(Object.assign({ design: dsg }, d)); v.jetztZeichnen(); v.stop(); return texte;\n"
                + "}\n"
                + "const d = { kmh: 48, soc: 64, reichweiteKm: 287, limit: 50, gang: 'P',\n"
                + "  navi: { typ: 26, distanzM: 120, ausfahrt: 2, quelle: 'maps' }, blitzer: { meter: 350, limit: 50 },\n"
                + "  waechter: { n: 2, abschreckung: 1, stand: 's', p: true, hinweis: false } };\n"
                + "const eigen = T.pruefeFrei({ format: 'panoptes-tacho-design', version: 2, hintergrund: { art: 'farbe', farbe: '#0E1620' },\n"
                + "  elemente: [{ typ: 'zahl', wert: 'tempo', x: 650, y: 100, b: 300, h: 160 }, { typ: 'waechter', x: 20, y: 20, b: 420, h: 140 }] }).eigen;\n"
                + "const out = {};\n"
                + "out.ohne = zeichne('navi', d).concat(zeichne('eigen', Object.assign({ eigen }, d)));\n"
                + "T.sprache('en', JSON.parse(fs.readFileSync(" + JSONObject.quote(abs(WEB + "i18n/en.json")) + ", 'utf8')).tacho_bild);\n"
                + "out.en = zeichne('navi', d).concat(zeichne('eigen', Object.assign({ eigen }, d)));\n"
                + "out.lang = T.spracheJetzt();\n"
                + "console.log(JSON.stringify(out));\n";
        Files.write(h.toPath(), js.getBytes(StandardCharsets.UTF_8));
        Process p = new ProcessBuilder("node", h.getAbsolutePath()).redirectErrorStream(true).start();
        assertTrue(p.waitFor(60, TimeUnit.SECONDS));
        String aus = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
        String letzte = aus.substring(aus.lastIndexOf('\n') + 1);
        JSONObject r = new JSONObject(letzte);
        String en = r.getJSONArray("en").toString();
        JSONObject w = worte("en");
        assertTrue(en, en.contains(w.getString("blitzer")));
        assertTrue(en, en.contains("2nd exit"));
        assertFalse(en, en.contains("2. exit"));
        assertTrue(en, en.contains(w.getString("waechter_weg")));
        assertEquals("en", r.getString("lang"));
        JSONObject de = worte("de");
        for (String k : List.of("blitzer", "ausfahrt", "waechter_weg", "waechter_n")) {
            String v = de.getString(k).replace("{0}", "").trim();
            assertFalse("ohne Woerter nie deutsch: " + v, r.getJSONArray("ohne").toString().contains(v));
            assertFalse("englisch ohne deutsche Reste: " + v, en.contains(v));
        }
    }

    private static boolean nodeDa() {
        try {
            Process p = new ProcessBuilder("node", "--version").redirectErrorStream(true).start();
            return p.waitFor(20, TimeUnit.SECONDS) && p.exitValue() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    private static String abs(String r) {
        File f = new File(r);
        if (!f.exists()) f = new File("..", r);
        return f.getAbsolutePath();
    }
}
