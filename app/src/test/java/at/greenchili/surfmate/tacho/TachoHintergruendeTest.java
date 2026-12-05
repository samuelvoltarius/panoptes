package at.greenchili.surfmate.tacho;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 0.1.43.31 Hintergrund-Vorlagen ({@code hintergrund.vorlage}): Bilder byte-gleich aus dem Designer-Kit
 * ({@code tools/tacho_hintergruende_uebernehmen.py}), Regeln 1–6 in Kern ({@link TachoFrei}) und Oberfläche
 * ({@code pruefeFrei} in {@code tacho-designs.js}) auf allen Wegen: Datei-Import, Galerie-Link, Handy-Empfang.
 * Vertragsfälle {@code tacho-hg-vorlage-faelle.json} vom Designer-Kit (Bilder dort als {@code sha256:<hex>} der data-URL).
 */
public class TachoHintergruendeTest {

    static Path pfad(String rel) {
        Path p = Paths.get(rel);
        return Files.exists(p) ? p : Paths.get("app/" + rel);
    }

    static byte[] bytes(String rel) throws Exception { return Files.readAllBytes(pfad(rel)); }

    static String text(String rel) throws Exception { return new String(bytes(rel), StandardCharsets.UTF_8).replace("\r\n", "\n"); }

    static JSONObject faelle() throws Exception { return new JSONObject(text("src/test/resources/tacho-hg-vorlage-faelle.json")); }

    /** Bilder aus dem Quellbaum statt aus dem APK. */
    static final TachoHintergruende.Quelle DATEIEN = p -> {
        try {
            return bytes("src/main/assets/" + p);
        } catch (Exception e) {
            return null;
        }
    };

    @Before
    public void quelle() { TachoHintergruende.setzeQuelle(DATEIEN); }

    @After
    public void zurueck() { TachoHintergruende.setzeQuelle(null); }

    static String sha(String s) { return TachoHintergruende.sha256(s.getBytes(StandardCharsets.UTF_8)); }

    /** Ergebnis vergleichbar machen: Bild als sha256:<hex> der data-URL (so stehen sie in den Fällen). */
    static JSONObject kurz(JSONObject e) throws Exception {
        JSONObject o = new JSONObject(e.toString());
        if (o.has("bild")) o.put("bild", "sha256:" + sha(o.getString("bild")));
        return o;
    }

    static List<String> liste(JSONArray a) throws Exception {
        List<String> l = new ArrayList<>();
        for (int i = 0; i < a.length(); i++) l.add(a.getString(i));
        return l;
    }

    // ------------------------------------------------------------------ Bilder und Liste

    @Test
    public void bilderByteGleichMitDerListe() throws Exception {
        String js = text("src/main/assets/web/shared/tacho-hintergruende.js");
        Matcher m = Pattern.compile("var LISTE = (\\[.*?\\n\\]);", Pattern.DOTALL).matcher(js);
        assertTrue(m.find());
        JSONArray liste = new JSONArray(m.group(1));
        JSONArray vorlagen = faelle().getJSONArray("vorlagen");
        assertEquals(20, liste.length());
        assertEquals(TachoHintergruende.NAMEN.size(), liste.length());
        for (int i = 0; i < liste.length(); i++) {
            JSONObject v = liste.getJSONObject(i);
            String id = v.getString("id");
            assertEquals("Reihenfolge wie im Kit", id, TachoHintergruende.NAMEN.get(i));
            assertEquals(id, v.getString("sha256"), TachoHintergruende.SHA256.get(id));
            assertEquals(id, vorlagen.getJSONObject(i).getString("sha256"), v.getString("sha256"));
            byte[] b = bytes("src/main/assets/web/shared/" + v.getString("datei"));
            assertEquals(id + " byte-gleich", v.getString("sha256"), TachoHintergruende.sha256(b));
            assertTrue(id + " Baseline-JPEG", (b[0] & 0xff) == 0xff && (b[1] & 0xff) == 0xd8);
            String url = TachoHintergruende.bild(id);
            assertNotNull(id, url);
            assertEquals(id, v.getInt("zeichen"), url.length());
            assertTrue(id + " passt als bild", url.length() <= 23500 && TachoFrei.bildOk(url) && TachoTeilen.bildOk(url));
        }
        // keine fremden Dateien im Ordner
        try (java.util.stream.Stream<Path> s = Files.list(pfad("src/main/assets/web/shared/hintergruende"))) {
            assertEquals(20, s.count());
        }
        // Oberfläche kennt genau dieselben Namen
        String td = text("src/main/assets/web/shared/tacho-designs.js");
        Matcher n = Pattern.compile("HG_VORLAGEN: \\[([^\\]]*)\\]").matcher(td);
        assertTrue(n.find());
        List<String> jsNamen = new ArrayList<>();
        Matcher w = Pattern.compile("'([a-z0-9-]+)'").matcher(n.group(1));
        while (w.find()) jsNamen.add(w.group(1));
        assertEquals(TachoHintergruende.NAMEN, jsNamen);
    }

    @Test
    public void namenNurBekanntUndInForm() {
        assertEquals("carbon", TachoHintergruende.gueltig("carbon"));
        for (Object x : new Object[]{"Carbon", "../carbon", "carbon.jpg", "regenbogen", "c", 5, null, "carbon "}) {
            assertNull(String.valueOf(x), TachoHintergruende.gueltig(x));
        }
        assertNull(TachoHintergruende.bild("regenbogen"));
    }

    @Test
    public void falschesBildGiltAlsUnbekannt() throws Exception {
        TachoHintergruende.setzeQuelle(p -> {
            byte[] b = DATEIEN.lies(p);
            if (b != null) b[b.length - 3] ^= 1;
            return b;
        });
        assertNull("sha256 passt nicht", TachoHintergruende.bild("carbon"));
        JSONObject f = fall("link_nur_vorlage").getJSONObject("ein");
        TachoEigen.Ergebnis e = TachoEigen.pruefen(f);
        assertFalse(e.eigen.has("bild"));
        assertFalse(e.eigen.getJSONObject("hintergrund").has("vorlage"));
        TachoHintergruende.setzeQuelle(p -> null);
        assertNull("ohne Datei", TachoHintergruende.bild("carbon"));
    }

    // ------------------------------------------------------------------ Vertragsfälle, alle Wege

    static JSONObject fall(String name) throws Exception {
        JSONArray a = faelle().getJSONArray("faelle");
        for (int i = 0; i < a.length(); i++) if (name.equals(a.getJSONObject(i).getString("name"))) return a.getJSONObject(i);
        throw new AssertionError(name);
    }

    private static void pruefe(String wo, JSONObject fall, JSONObject eigen, List<String> warnungen) throws Exception {
        String name = fall.getString("name") + " (" + wo + ")";
        JSONObject soll = fall.getJSONObject("aus_031");
        assertTrue(name + "\nKern: " + kurz(eigen) + "\nSoll: " + soll, TachoFreiTest.gleich(kurz(eigen), soll));
        if (warnungen != null) assertEquals(name, liste(fall.getJSONArray("warnungen_031")), warnungen);
        assertEquals(name + " Regel 4: Version bleibt", fall.getJSONObject("ein").getInt("version"), eigen.getInt("version"));
    }

    @Test
    public void dateiImportUndKern() throws Exception {
        JSONArray a = faelle().getJSONArray("faelle");
        assertTrue(a.length() >= 10);
        for (int i = 0; i < a.length(); i++) {
            JSONObject f = a.getJSONObject(i);
            TachoEigen.Ergebnis e = TachoEigen.pruefen(f.getJSONObject("ein"));
            assertNotNull(f.getString("name"), e);
            pruefe("Kern", f, e.eigen, e.warnungen);
            // Bild aus der Sammlung: genau das gebündelte (sofern es die Kontrastprüfung übersteht)
            if (!f.isNull("bild_aus_sammlung") && e.eigen.has("bild")) {
                assertEquals(f.getString("name"), TachoHintergruende.bild(f.getString("bild_aus_sammlung")), e.eigen.getString("bild"));
            }
            TachoEigen.Ergebnis d = TachoEigen.pruefenText(f.getJSONObject("ein").toString());
            assertNotNull(f.getString("name"), d);
            pruefe("Datei", f, d.eigen, d.warnungen);
            // Regel 5: gesichert als Datei steht Bild + Vorlage drin, und sie lädt wieder gleich
            TachoEigen.Ergebnis w = TachoEigen.pruefenText(d.eigen.toString());
            assertTrue(f.getString("name"), TachoFreiTest.gleich(d.eigen, w.eigen));
            // so wie gespeichert lädt es auch ohne die Vorlage (0.1.43.30 kennt das Feld nicht): Bild ist eingebettet
            JSONObject ohne = new JSONObject(d.eigen.toString());
            ohne.getJSONObject("hintergrund").remove("vorlage");
            assertEquals(f.getString("name"), d.eigen.optString("bild"), TachoEigen.pruefen(ohne).eigen.optString("bild"));
        }
    }

    @Test
    public void galerieLinkNurMitNamen() throws Exception {
        JSONArray a = faelle().getJSONArray("faelle");
        TachoTeilen.Holer keinNetz = (url, max) -> { throw new AssertionError("kein Netz: " + url); };
        for (int i = 0; i < a.length(); i++) {
            JSONObject f = a.getJSONObject(i);
            // Regel 6: der Link trägt kein Bild, nur den Namen
            JSONObject ein = new JSONObject(f.getJSONObject("ein").toString());
            boolean hatteBild = ein.has("bild");
            ein.remove("bild");
            TachoTeilen.Antwort r = TachoTeilen.laden(TachoTeilen.PT1 + pt1(ein.toString()), keinNetz);
            assertTrue(f.getString("name") + " " + r.grund, r.ok());
            if (!hatteBild) pruefe("Link", f, r.eigen, r.warnungen);
            else {
                // ohne eingebettetes Bild kommt das gebündelte Bild der Vorlage (falls bekannt)
                String v = TachoHintergruende.gueltig(f.getJSONObject("ein").getJSONObject("hintergrund").opt("vorlage"));
                if (v != null && r.eigen.has("bild")) assertEquals(TachoHintergruende.bild(v), r.eigen.getString("bild"));
            }
        }
    }

    @Test
    public void handyEmpfang() throws Exception {
        JSONArray a = faelle().getJSONArray("faelle");
        for (int i = 0; i < a.length(); i++) {
            JSONObject f = a.getJSONObject(i);
            TachoHandyDesignTest.Auto auto = new TachoHandyDesignTest.Auto();
            TachoHandyDesign.Antwort r = new TachoHandyDesign(auto).senden(
                    new JSONObject().put("design", f.getJSONObject("ein")).put("name", "HG").toString(), "k1", true);
            assertEquals(f.getString("name") + " " + r.json, 200, r.status);
            assertEquals(f.getString("name"), liste(f.getJSONArray("warnungen_031")), liste(r.json.getJSONArray("warnungen")));
            TachoEigen.Ergebnis gespeichert = TachoEigen.pruefenText(auto.eigen);
            pruefe("Handy", f, gespeichert.eigen, null);
        }
    }

    /** pt1-Code wie die Webseite: Base64url ohne '=' von Deflate ohne Kopf. */
    static String pt1(String text) {
        java.util.zip.Deflater d = new java.util.zip.Deflater(9, true);
        d.setInput(text.getBytes(StandardCharsets.UTF_8));
        d.finish();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] p = new byte[8192];
        while (!d.finished()) out.write(p, 0, d.deflate(p));
        d.end();
        return Base64.getUrlEncoder().withoutPadding().encodeToString(out.toByteArray());
    }

    // ------------------------------------------------------------------ Oberfläche (Node)

    private static String node(String script) throws Exception {
        Process p = new ProcessBuilder("node", "-e", script).redirectErrorStream(true).start();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream in = p.getInputStream()) {
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
        }
        p.waitFor();
        return new String(out.toByteArray(), StandardCharsets.UTF_8).trim();
    }

    private static boolean nodeDa() {
        try {
            return "ok".equals(node("console.log('ok')"));
        } catch (Exception e) {
            return false;
        }
    }

    private static String js(String rel) { return pfad(rel).toAbsolutePath().toString().replace("\\", "\\\\"); }

    @Test
    public void oberflaechePrueftWieDerKern() throws Exception {
        Assume.assumeTrue("Node nicht vorhanden", nodeDa());
        String script = "var fs=require('fs'),path=require('path'),crypto=require('crypto');"
                + "global.window={navigator:{language:'de'}};global.document={documentElement:{lang:'de'}};"
                + "require('" + js("src/main/assets/web/shared/tacho-designs.js") + "');var T=window.PanoptesTacho;"
                + "var TT=require('" + js("src/main/assets/web/shared/tacho-teilen.js") + "');"
                + "var F=JSON.parse(fs.readFileSync('" + js("src/test/resources/tacho-hg-vorlage-faelle.json") + "','utf8'));"
                + "var ord='" + js("src/main/assets/web/shared/") + "';var m={};"
                + "F.vorlagen.forEach(function(v){m[v.id]='data:image/jpeg;base64,'+fs.readFileSync(path.join(ord,v.datei)).toString('base64');});"
                + "function sha(s){return 'sha256:'+crypto.createHash('sha256').update(s,'utf8').digest('hex');}"
                + "var r={};"
                // ohne Bilder: eine Vorlage ohne eingebettetes Bild fällt still weg
                + "F.faelle.forEach(function(f){var g=T.pruefeEigen(JSON.parse(JSON.stringify(f.ein)));r['ohne_'+f.name]=!!g.eigen.hintergrund.vorlage&&!f.ein.bild;});"
                + "T.hintergrundBilder(m);"
                + "F.faelle.forEach(function(f){var g=T.pruefeEigen(JSON.parse(JSON.stringify(f.ein)));if(g.eigen.bild)g.eigen.bild=sha(g.eigen.bild);"
                + "var t=TT.teilLink(T.pruefeEigen(JSON.parse(JSON.stringify(f.ein))).eigen);"
                + "r[f.name]={aus:g.eigen,warn:g.warnungen,linkOhneBild:t?t.link.indexOf('base64')<0:null};});"
                + "console.log(JSON.stringify(r));";
        String raus = node(script);
        JSONObject r = new JSONObject(raus);
        JSONArray a = faelle().getJSONArray("faelle");
        for (int i = 0; i < a.length(); i++) {
            JSONObject f = a.getJSONObject(i);
            String name = f.getString("name");
            assertFalse(name + ": ohne Bild keine Vorlage", r.getBoolean("ohne_" + name));
            JSONObject x = r.getJSONObject(name);
            assertTrue(name + "\nSeite: " + x.getJSONObject("aus") + "\nSoll: " + f.getJSONObject("aus_031"),
                    TachoFreiTest.gleich(x.getJSONObject("aus"), f.getJSONObject("aus_031")));
            assertEquals(name, liste(f.getJSONArray("warnungen_031")), liste(x.getJSONArray("warn")));
            // Regel 6: Teilen-Link ohne Bild, die Vorlage reist als Name mit
            if (!x.isNull("linkOhneBild")) assertTrue(name, x.getBoolean("linkOhneBild"));
        }
    }

    @Test
    public void zaehlerAngehoben() throws Exception {
        assertTrue(text("src/main/assets/web/local/display.html").contains("tacho-designs.js?v=18"));
    }
}
