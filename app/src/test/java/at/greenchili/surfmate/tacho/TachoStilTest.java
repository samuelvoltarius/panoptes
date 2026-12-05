package at.greenchili.surfmate.tacho;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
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
import java.util.concurrent.TimeUnit;

/**
 * Stil-Paket (05.12.2026): leuchten, rund.stil metall, rund.striche fein, Schrift sport, Hintergrund-Form kombi,
 * flaeche.schraeg, reifen.form auto. Kern (TachoFrei) und Renderer (pruefeFrei in tacho-designs.js) prüfen gleich;
 * jedes Feld macht das Design zu Version 3, ohne Feld bleibt es Version 2.
 */
public class TachoStilTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static JSONObject el(String json) throws Exception { return new JSONObject(json); }

    private static JSONObject design(JSONObject hg, JSONObject... e) throws Exception {
        JSONArray a = new JSONArray();
        for (JSONObject x : e) a.put(x);
        return new JSONObject().put("format", TachoEigen.FORMAT).put("version", 3).put("basis", "klar").put("hintergrund", hg).put("elemente", a);
    }

    private static final String TEMPO = "{\"typ\":\"zahl\",\"wert\":\"tempo\",\"x\":350,\"y\":150,\"b\":300,\"h\":180,\"farbe\":\"#FFFFFF\"}";

    /** Fälle: Eingabe → erwartetes Ergebnis (Feld vorhanden / Wert). */
    private static JSONArray faelle() throws Exception {
        JSONObject hg = new JSONObject().put("art", "farbe").put("farbe", "#101418");
        JSONArray f = new JSONArray();
        // 1 alle Felder gültig
        f.put(design(new JSONObject(hg.toString()).put("form", "kombi"),
            el("{\"typ\":\"rund\",\"wert\":\"tempo\",\"x\":300,\"y\":20,\"b\":400,\"h\":400,\"farbe\":\"#FFFFFF\",\"stil\":\"metall\",\"striche\":\"fein\",\"leuchten\":2,\"schrift\":\"sport\"}"),
            el("{\"typ\":\"flaeche\",\"x\":40,\"y\":60,\"b\":200,\"h\":120,\"farbe\":\"#202830\",\"schraeg\":-12}"),
            el("{\"typ\":\"reifen\",\"x\":720,\"y\":80,\"b\":250,\"h\":300,\"farbe\":\"#FFFFFF\",\"form\":\"auto\"}")));
        // 2 Grenzen und Unbekanntes: leuchten 9 → 3, schraeg 99 → 30, stil gold weg, striche dick weg, form rund weg
        f.put(design(new JSONObject(hg.toString()).put("form", "oval"),
            el("{\"typ\":\"rund\",\"wert\":\"tempo\",\"x\":300,\"y\":20,\"b\":400,\"h\":400,\"farbe\":\"#FFFFFF\",\"stil\":\"gold\",\"striche\":\"dick\",\"leuchten\":9}"),
            el("{\"typ\":\"flaeche\",\"x\":40,\"y\":60,\"b\":200,\"h\":120,\"farbe\":\"#202830\",\"schraeg\":99}"),
            el("{\"typ\":\"reifen\",\"x\":720,\"y\":80,\"b\":250,\"h\":300,\"farbe\":\"#FFFFFF\",\"form\":\"rund\"}"),
            el("{\"typ\":\"karte\",\"x\":10,\"y\":220,\"b\":260,\"h\":200,\"farbe\":\"#FFFFFF\",\"leuchten\":2}")));
        // 3 nichts vom Stil-Paket → bleibt Version 2; leuchten 0 und schraeg 0 werden nicht gespeichert
        f.put(design(hg, el(TEMPO), el("{\"typ\":\"flaeche\",\"x\":40,\"y\":60,\"b\":200,\"h\":120,\"farbe\":\"#202830\",\"schraeg\":0}"),
            el("{\"typ\":\"gang\",\"x\":40,\"y\":300,\"b\":100,\"h\":60,\"farbe\":\"#FFFFFF\",\"leuchten\":0}")));
        // 4 nur die Schrift sport → Version 3
        f.put(design(hg, el("{\"typ\":\"zahl\",\"wert\":\"tempo\",\"x\":350,\"y\":150,\"b\":300,\"h\":180,\"farbe\":\"#FFFFFF\",\"schrift\":\"sport\"}")));
        // 5 kombi: schwarze Schrift in der Ecke außerhalb des Umrisses (dahinter schwarz) → wird weiß
        f.put(design(new JSONObject().put("art", "farbe").put("farbe", "#E0E4E8").put("form", "kombi"),
            el("{\"typ\":\"zahl\",\"wert\":\"tempo\",\"x\":350,\"y\":150,\"b\":300,\"h\":180,\"farbe\":\"#000000\"}"),
            el("{\"typ\":\"uhr\",\"x\":0,\"y\":0,\"b\":30,\"h\":20,\"farbe\":\"#000000\"}")));
        return f;
    }

    @Test
    public void kernNimmtStilFelderUndMachtV3() throws Exception {
        JSONArray f = faelle();
        TachoEigen.Ergebnis a = TachoFrei.pruefen(f.getJSONObject(0));
        assertTrue(a.warnungen.isEmpty());
        assertEquals(3, a.eigen.getInt("version"));
        assertEquals("kombi", a.eigen.getJSONObject("hintergrund").getString("form"));
        JSONObject r = a.eigen.getJSONArray("elemente").getJSONObject(0);
        assertEquals("metall", r.getString("stil"));
        assertEquals("fein", r.getString("striche"));
        assertEquals(2, r.getInt("leuchten"));
        assertEquals("sport", r.getString("schrift"));
        assertEquals(-12, a.eigen.getJSONArray("elemente").getJSONObject(1).getInt("schraeg"));
        assertEquals("auto", a.eigen.getJSONArray("elemente").getJSONObject(2).getString("form"));

        JSONObject b = TachoFrei.pruefen(f.getJSONObject(1)).eigen;
        assertFalse(b.getJSONObject("hintergrund").has("form"));
        JSONArray be = b.getJSONArray("elemente");
        assertEquals(3, be.getJSONObject(0).getInt("leuchten"));
        assertFalse(be.getJSONObject(0).has("stil") || be.getJSONObject(0).has("striche"));
        assertEquals(30, be.getJSONObject(1).getInt("schraeg"));
        assertFalse(be.getJSONObject(2).has("form"));
        assertFalse("Karte leuchtet nicht", be.getJSONObject(3).has("leuchten"));

        JSONObject c = TachoFrei.pruefen(f.getJSONObject(2)).eigen;
        assertEquals("ohne Stil bleibt Version 2", 2, c.getInt("version"));
        assertFalse(c.getJSONArray("elemente").getJSONObject(1).has("schraeg"));
        assertFalse(c.getJSONArray("elemente").getJSONObject(2).has("leuchten"));

        assertEquals(3, TachoFrei.pruefen(f.getJSONObject(3)).eigen.getInt("version"));
        assertTrue(TachoFrei.imKombi(500, 225));
        assertFalse(TachoFrei.imKombi(2, 2));
        assertFalse(TachoFrei.imKombi(998, 440));

        TachoEigen.Ergebnis e = TachoFrei.pruefen(f.getJSONObject(4));
        assertTrue("außerhalb des Umrisses wird schwarze Schrift weiß", e.warnungen.contains("kontrast"));
        assertEquals("#FFFFFF", e.eigen.getJSONArray("elemente").getJSONObject(1).getString("farbe"));
        assertEquals("#000000", e.eigen.getJSONArray("elemente").getJSONObject(0).getString("farbe"));
        // über TachoEigen (Datei-Import) ebenso
        assertEquals(3, TachoEigen.pruefenText(f.getJSONObject(0).toString()).eigen.getInt("version"));
    }

    /** Renderer und Kern geben für jeden Fall dasselbe Ergebnis (Version, Felder, Warnungen). */
    @Test
    public void rendererUndKernGleich() throws Exception {
        JSONArray f = faelle();
        File modul = tmp.newFile("tacho-designs.js");
        Files.write(modul.toPath(), lies("app/src/main/assets/web/shared/tacho-designs.js").getBytes(StandardCharsets.UTF_8));
        String js = "global.window = { navigator: { language: 'de' } }; global.navigator = window.navigator;\n"
                + "global.document = { documentElement: { lang: 'de' } };\nrequire(" + JSONObject.quote(modul.getAbsolutePath()) + ");\n"
                + "const f = " + f.toString() + ";\nconsole.log(JSON.stringify(f.map(x => window.PanoptesTacho.pruefeFrei(x))));\n";
        File h = tmp.newFile("h.js");
        Files.write(h.toPath(), js.getBytes(StandardCharsets.UTF_8));
        String res = node(h);
        assumeTrue("node nicht vorhanden", res != null);
        JSONArray seite = new JSONArray(res.trim());
        for (int i = 0; i < f.length(); i++) {
            TachoEigen.Ergebnis k = TachoFrei.pruefen(f.getJSONObject(i));
            JSONObject s = seite.getJSONObject(i);
            assertTrue("Fall " + (i + 1) + ":\nKern  " + k.eigen + "\nSeite " + s.getJSONObject("eigen"),
                    TachoVorlagenTest.gleich(k.eigen, s.getJSONObject("eigen")));
            JSONArray w = s.getJSONArray("warnungen");
            assertEquals("Fall " + (i + 1) + " Warnungen", k.warnungen.size(), w.length());
            for (int j = 0; j < w.length(); j++) assertTrue(k.warnungen.contains(w.getString(j)));
        }
    }

    /** Gemeinsame Vertragsfälle mit dem Designer-Kit (tacho-stil-faelle.json, erzeugt von tools/tacho_stil_faelle.js). */
    @Test
    public void vertragsfaelleKernGleichDatei() throws Exception {
        JSONArray f = new JSONArray(lies("app/src/test/resources/tacho-stil-faelle.json"));
        assertTrue(f.length() >= 12);
        // dazu die Fälle aus dem Web-Editor des Designer-Kits (byd-ev-cockpit a4492b9, designer_test/tacho-stil-faelle.json)
        JSONArray kit = new JSONArray(lies("app/src/test/resources/tacho-stil-faelle-kit.json"));
        for (int i = 0; i < kit.length(); i++) f.put(kit.get(i));
        for (int i = 0; i < f.length(); i++) {
            JSONObject x = f.getJSONObject(i);
            TachoEigen.Ergebnis k = TachoFrei.pruefen(x.getJSONObject("ein"));
            String n = x.getString("name");
            assertTrue(n + ":\nKern  " + k.eigen + "\nDatei " + x.getJSONObject("aus"), TachoVorlagenTest.gleich(k.eigen, x.getJSONObject("aus")));
            JSONArray w = x.getJSONArray("warnungen");
            assertEquals(n + " Warnungen " + k.warnungen, w.length(), k.warnungen.size());
            for (int j = 0; j < w.length(); j++) assertTrue(n, k.warnungen.contains(w.getString(j)));
        }
    }

    @Test
    public void rendererZeichnetStilRuhig() throws Exception {
        String des = lies("app/src/main/assets/web/shared/tacho-designs.js");
        for (String s : new String[] {"function kombiZeichnen(c, hg)", "function leuchtend(c, el, s, zeichnen)", "function luenetteMetall(c, cx, cy, r)",
                "function feineStriche(c, e, cx, cy, r, von, spanne)", "function schraegZeichnen(c, e)", "function reifenAuto(c, e, d, warn, wf)"})
            assertTrue(s, des.contains(s));
        // ruhig: der Schein ist ein statischer Canvas-Schatten, keine Zeit im Stil-Paket
        int a = des.indexOf("// ------------------------------------------------------------ Stil-Paket zeichnen");
        int b = des.indexOf("/** Version 2 zeichnen:", a);
        String stil = des.substring(a, b);
        for (String v : new String[] {"Date", "setInterval", "setTimeout", "requestAnimationFrame", "Math.random", "=>", "let ", "const "})
            assertFalse(v, stil.contains(v));
    }

    private static String node(File script) {
        try {
            Process p = new ProcessBuilder("node", script.getAbsolutePath()).redirectErrorStream(true).start();
            if (!p.waitFor(60, TimeUnit.SECONDS)) { p.destroyForcibly(); return null; }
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

    private static String lies(String r) throws Exception {
        Path p = Paths.get(r);
        if (!Files.exists(p)) p = Paths.get("..").resolve(r);
        return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
    }
}
