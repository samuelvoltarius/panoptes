package at.greenchili.surfmate.tacho;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 0.1.43.30 Tacho-Vorlagen: 12 weitere Galerie-Designs, jedes ein Design der Version 2. Vertrag zwischen Kern-Liste,
 * Renderer (tacho-vorlagen.js), den Dateien unter docs/tacho-vorlagen/ und den Übersetzungen; dazu die Prüfregeln
 * je Vorlage mit dem Java-Kern (TachoFrei), unabhängig vom Prüfwerkzeug tools/tacho_vorlagen.js (das läuft hier mit).
 */
public class TachoVorlagenTest {

    private static final String VOR = "app/src/main/assets/web/shared/tacho-vorlagen.js";
    private static final String ORDNER = "docs/tacho-vorlagen/";
    private static final String[] SPRACHEN = {"de", "en", "fr", "it", "nl", "es", "pt", "tr", "pl", "hu"};

    private static Path pfad(String r) {
        Path p = Paths.get(r);
        if (!Files.exists(p)) p = Paths.get("..").resolve(r);
        return p;
    }

    private static String lies(String r) throws Exception {
        return new String(Files.readAllBytes(pfad(r)), StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    /** Inhaltlich gleich (Schlüssel ohne Reihenfolge, Zahlen als Wert). */
    static boolean gleich(Object a, Object b) throws Exception {
        if (a instanceof JSONObject && b instanceof JSONObject) {
            JSONObject x = (JSONObject) a, y = (JSONObject) b;
            if (x.length() != y.length()) return false;
            java.util.Iterator<String> k = x.keys();
            while (k.hasNext()) {
                String n = k.next();
                if (!y.has(n) || !gleich(x.get(n), y.get(n))) return false;
            }
            return true;
        }
        if (a instanceof JSONArray && b instanceof JSONArray) {
            JSONArray x = (JSONArray) a, y = (JSONArray) b;
            if (x.length() != y.length()) return false;
            for (int i = 0; i < x.length(); i++) if (!gleich(x.get(i), y.get(i))) return false;
            return true;
        }
        if (a instanceof Number && b instanceof Number) return ((Number) a).doubleValue() == ((Number) b).doubleValue();
        return String.valueOf(a).equals(String.valueOf(b));
    }

    private static List<String> angemeldet(String js) {
        List<String> r = new ArrayList<>();
        Matcher m = Pattern.compile("\\{ name: '([a-z]+)', arten: ").matcher(js);
        while (m.find()) r.add(m.group(1));
        return r;
    }

    @Test
    public void zwoelfVorlagenKernUndRendererGleich() throws Exception {
        String js = lies(VOR);
        assertEquals("gleiche Namen, gleiche Reihenfolge", TachoAnsicht.VORLAGEN, angemeldet(js));
        assertTrue(TachoAnsicht.VORLAGEN.size() >= 12);
        Set<String> doppelt = new HashSet<>();
        for (String d : TachoAnsicht.VORLAGEN) {
            assertTrue("eindeutig: " + d, doppelt.add(d));
            assertFalse("kein Galerie-Name doppelt: " + d, TachoAnsicht.GALERIE.contains(d));
            assertEquals(d, TachoAnsicht.design(d));
            assertEquals("design", TachoAuswahl.ziel("design:" + d)[0]);
            assertFalse("eigener Name: " + d, "Klar".equals(TachoAuswahl.designName(d)));
            assertTrue(d, d.matches("[a-z]{3,16}"));
        }
        // Reihenfolge im Kern = Reihenfolge der Anmeldung im Renderer (Basis 5, Galerie, Vorlagen)
        assertEquals(TachoAnsicht.VORLAGEN, TachoAnsicht.DESIGNS.subList(TachoAnsicht.DESIGNS.size() - TachoAnsicht.VORLAGEN.size(),
                TachoAnsicht.DESIGNS.size()));
        // Renderer: Vorlagen zeichnen über den freien Renderer, „Als Vorlage nehmen“ übernimmt sie vollständig
        String des = lies("app/src/main/assets/web/shared/tacho-designs.js");
        assertTrue(des.contains("frei: zeichneFrei"));
        assertTrue(des.contains("if (EXTRA[dsg] && EXTRA[dsg].frei) {"));
        assertTrue(js.contains("H.frei(c, w, h, geprueft, d, jetzt);"));
        // Seiten laden die Vorlagen nach Renderer und Galerie
        for (String s : new String[] {"app/src/main/assets/web/local/display.html", "app/src/main/assets/web/local/tacho-ansicht.html"}) {
            String html = lies(s);
            assertTrue(s, html.indexOf("tacho-vorlagen.js") > html.indexOf("tacho-galerie.js") && html.indexOf("tacho-galerie.js") > 0);
        }
    }

    @Test
    public void ruhigOhneNetzUndEs5() throws Exception {
        String js = lies(VOR);
        for (String verboten : new String[] {"setInterval", "setTimeout", "requestAnimationFrame", "Math.random", "Date.now", "fetch(",
                "XMLHttpRequest", "http:", "https:", "=>", "let ", "const ", "`", "?.", "??", "shadowBlur", "data:image", "'app'",
                "'medien'"})
            assertFalse("tacho-vorlagen.js: " + verboten, js.contains(verboten));
    }

    /** Jede Datei: echtes Format v2, der Java-Kern nimmt sie ohne Warnung und unverändert an. Dazu R2–R6. */
    @Test
    public void dateienBestehenDieKernPruefungUndDiePruefregeln() throws Exception {
        Set<String> zusammensetzung = new HashSet<>();
        for (String d : TachoAnsicht.VORLAGEN) {
            String text = lies(ORDNER + d + ".json");
            assertTrue(d + " höchstens " + TachoEigen.MAX_ZEICHEN, text.length() <= TachoEigen.MAX_ZEICHEN);
            JSONObject roh = new JSONObject(text);
            assertEquals("panoptes-tacho-design", roh.getString("format"));
            assertEquals(2, roh.getInt("version"));
            assertEquals(d, roh.getString("basis"));
            TachoEigen.Ergebnis g = TachoEigen.pruefen(roh);
            assertNotNull(d, g);
            assertTrue(d + ": keine Warnung " + g.warnungen, g.warnungen.isEmpty());
            assertTrue(d + ": Kern ändert nichts", gleich(g.eigen, roh));

            JSONObject hg = g.eigen.getJSONObject("hintergrund");
            JSONArray el = g.eigen.getJSONArray("elemente");
            List<JSONObject> liste = new ArrayList<>();
            for (int i = 0; i < el.length(); i++) liste.add(el.getJSONObject(i));
            assertFalse(d + ": kein Bild", g.eigen.has("bild"));
            int tempo = 0, info = 0;
            boolean gang = false;
            List<String> sig = new ArrayList<>();
            for (int i = 0; i < liste.size(); i++) {
                JSONObject e = liste.get(i);
                String typ = e.getString("typ");
                assertFalse(d + ": kein App-Fenster", "app".equals(typ));
                assertFalse(d + ": keine Medienzeile (Ablenkung)", "medien".equals(typ));
                if ("gang".equals(typ)) gang = true;
                if (!TachoFrei.info(typ)) continue;
                info++;
                sig.add(typ + ":" + e.optString("wert", e.optString("form", "")));
                String feld = "balken".equals(typ) ? "akzent" : "farbe";
                double k = TachoFrei.minKontrast(e.getString(feld), TachoFrei.dahinter(liste, i, hg, false));
                if ("tempo".equals(e.optString("wert"))) {
                    tempo++;
                    assertTrue(d + ": Tempo 7:1 (Sonne und Nacht) = " + k, k >= 7.0);
                    if ("zahl".equals(typ)) assertTrue(d + ": Tempo groß", e.getInt("b") >= 250 && e.getInt("h") >= 170);
                    else assertTrue(d + ": Tempo-Instrument groß", Math.min(e.getInt("b"), e.getInt("h")) >= 300);
                } else {
                    assertTrue(d + ": " + typ + "/" + e.optString("wert") + " 4,5:1 = " + k, k >= 4.5);
                }
                // nichts überdeckt einen anderen Wert (Karte als Unterlage ausgenommen)
                if ("karte".equals(typ)) continue;
                for (int j = i + 1; j < liste.size(); j++) {
                    JSONObject f = liste.get(j);
                    if (!TachoFrei.info(f.getString("typ")) || "karte".equals(f.getString("typ"))) continue;
                    assertFalse(d + ": " + typ + " überdeckt " + f.getString("typ"), TachoFrei.ueberlappt(e, f));
                }
            }
            assertEquals(d + ": Tempo genau einmal", 1, tempo);
            assertTrue(d + ": höchstens 12 Werte", info <= 12);
            assertTrue(d + ": Gang immer da", gang);
            java.util.Collections.sort(sig);
            assertTrue(d + ": anders zusammengesetzt als die anderen Vorlagen", zusammensetzung.add(String.join("|", sig)));
        }
    }

    @Test
    public void indexBilderUndNamenInAllenSprachen() throws Exception {
        JSONObject idx = new JSONObject(lies(ORDNER + "index.json"));
        assertEquals("panoptes-tacho-vorlagen", idx.getString("format"));
        JSONArray v = idx.getJSONArray("vorlagen");
        assertEquals(TachoAnsicht.VORLAGEN.size(), v.length());
        JSONObject[] sprache = new JSONObject[SPRACHEN.length];
        for (int s = 0; s < SPRACHEN.length; s++)
            sprache[s] = new JSONObject(lies("app/src/main/assets/web/i18n/" + SPRACHEN[s] + ".json")).getJSONObject("vehicle_control");
        for (int i = 0; i < v.length(); i++) {
            JSONObject e = v.getJSONObject(i);
            String d = TachoAnsicht.VORLAGEN.get(i);
            assertEquals(d, e.getString("name"));
            assertEquals(d + ".json", e.getString("datei"));
            // Integration 0.1.43.30: *.png ist im Repo per .gitignore ausgeschlossen, die Vorschaubilder liegen nur lokal
            // (Notizordner/Designer-Kit). Geprueft wird das Bild darum nur, wenn es da ist.
            if (Files.exists(pfad(ORDNER + e.getString("bild")))) assertTrue(d + ": Vorschaubild", Files.size(pfad(ORDNER + e.getString("bild"))) > 5000);
            assertTrue(e.getJSONArray("arten").length() > 0);
            assertTrue(e.getJSONObject("beschreibung").getString("de").length() > 10);
            assertTrue(e.getJSONObject("beschreibung").getString("en").length() > 10);
            for (int s = 0; s < SPRACHEN.length; s++) {
                String n = sprache[s].optString("cluster_design_" + d, "");
                assertTrue(SPRACHEN[s] + ": " + d, n.length() > 1);
                assertEquals(n, e.getJSONObject("namen").getString(SPRACHEN[s]));
            }
        }
        // Keine Interna im öffentlichen Ordner
        for (String d : TachoAnsicht.VORLAGEN) {
            String t = lies(ORDNER + d + ".json").toLowerCase();
            for (String verboten : new String[] {"salzburg", "token", "http", "paket", "vin"}) assertFalse(d + ": " + verboten, t.contains(verboten));
        }
    }

    /**
     * Format-v3-Fassungen (docs/tacho-vorlagen/v3/): dieselben Namen, version 3, ohne Bild, App-Fenster, Kamera-Feld und
     * Medienzeile, Tempo genau einmal. Die volle Prüfung macht tools/tacho_vorlagen_v3.js mit einem v3-Renderer; der Kern
     * nimmt v3 erst nach der v3-Integration an.
     */
    @Test
    public void v3FassungenVorhandenUndRuhig() throws Exception {
        for (String d : TachoAnsicht.VORLAGEN) {
            JSONObject e = new JSONObject(lies(ORDNER + "v3/" + d + ".json"));
            assertEquals("panoptes-tacho-design", e.getString("format"));
            assertEquals(3, e.getInt("version"));
            assertEquals(d, e.getString("basis"));
            assertFalse(e.has("bild"));
            JSONArray el = e.getJSONArray("elemente");
            assertTrue(d, el.length() <= TachoFrei.MAX_ELEMENTE);
            int tempo = 0;
            for (int i = 0; i < el.length(); i++) {
                JSONObject x = el.getJSONObject(i);
                String typ = x.getString("typ");
                assertFalse(d + ": " + typ, "app".equals(typ) || "kamera".equals(typ) || "medien".equals(typ));
                if ("tempo".equals(x.optString("wert")) && ("zahl".equals(typ) || "rund".equals(typ))) tempo++;
            }
            assertEquals(d + ": Tempo genau einmal", 1, tempo);
            if (Files.exists(pfad(ORDNER + "v3/bilder/" + d + ".png"))) assertTrue(d + ": Bild", Files.size(pfad(ORDNER + "v3/bilder/" + d + ".png")) > 5000);
        }
    }

    /** Das Prüfwerkzeug (node) lädt den echten Renderer und vergleicht Renderer-Daten, Dateien und Regeln. */
    @Test
    public void pruefwerkzeugMitNode() throws Exception {
        File skript = pfad("tools/tacho_vorlagen.js").toFile();
        String res;
        int code;
        try {
            // v3-Fassungen samt Galerie-Daten in tacho-vorlagen.js (Renderer der App kann v3 und das Stil-Paket)
            Process p3 = new ProcessBuilder("node", pfad("tools/tacho_vorlagen_v3.js").toFile().getAbsolutePath(), "--pruef")
                    .redirectErrorStream(true).start();
            if (!p3.waitFor(60, TimeUnit.SECONDS)) { p3.destroyForcibly(); assumeTrue("node zu langsam", false); return; }
            String r3 = new String(p3.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertEquals("node tools/tacho_vorlagen_v3.js --pruef: " + r3, 0, p3.exitValue());
            Process p = new ProcessBuilder("node", skript.getAbsolutePath(), "--pruef").redirectErrorStream(true).start();
            if (!p.waitFor(60, TimeUnit.SECONDS)) { p.destroyForcibly(); assumeTrue("node zu langsam", false); return; }
            res = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            code = p.exitValue();
        } catch (java.io.IOException e) {
            assumeTrue("node nicht vorhanden", false);
            return;
        }
        assertEquals("node tools/tacho_vorlagen.js --pruef:\n" + res, 0, code);
        JSONObject j = new JSONObject(res.trim());
        assertTrue(j.getBoolean("ok"));
        JSONArray n = j.getJSONArray("vorlagen");
        assertEquals(TachoAnsicht.VORLAGEN.size(), n.length());
        for (int i = 0; i < n.length(); i++) assertEquals(TachoAnsicht.VORLAGEN.get(i), n.getString(i));
    }
}
