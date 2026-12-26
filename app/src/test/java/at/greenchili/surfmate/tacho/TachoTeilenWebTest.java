package at.greenchili.surfmate.tacho;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Assume;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * 0.1.43.30: Die Oberfläche ({@code web/shared/tacho-teilen.js}) prüft geteilte Designs und Links genau wie der Kern
 * ({@link TachoTeilen}). Läuft die Datei wirklich in Node mit denselben Fällen ({@code tacho-teilen-faelle.json}).
 * Ohne Node übersprungen; die Quelltext-Prüfungen laufen immer.
 */
public class TachoTeilenWebTest {

    private static Path datei(String rel) {
        Path p = Paths.get("src/main/assets/web/" + rel);
        return Files.exists(p) ? p : Paths.get("app/src/main/assets/web/" + rel);
    }

    private static Path faelle() {
        Path p = Paths.get("src/test/resources/tacho-teilen-faelle.json");
        return Files.exists(p) ? p : Paths.get("app/src/test/resources/tacho-teilen-faelle.json");
    }

    private static String lesen(Path p) throws Exception {
        return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
    }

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

    private static String pfad(Path p) {
        return p.toAbsolutePath().toString().replace("\\", "\\\\");
    }

    @Test
    public void webPrueftWieDerKern() throws Exception {
        Assume.assumeTrue("Node nicht vorhanden", nodeDa());
        String script = "var fs=require('fs');var TT=require('" + pfad(datei("shared/tacho-teilen.js")) + "');"
                + "var F=JSON.parse(fs.readFileSync('" + pfad(faelle()) + "','utf8'));var r={designs:{},links:{}};"
                + "F.designs.forEach(function(f){var x=TT.pruefeGeteilt(f.text);r.designs[f.name]=x.ok?null:x.grund;});"
                + "F.links.forEach(function(f){var z=TT.ziel(f.eingabe);r.links[f.name]={grund:z.grund||null,url:z.url||null,art:z.art||null};});"
                + "var b=TT.ziel(F.boese_im_anker);r.boese=b.art==='link'?(TT.pruefeGeteilt(b.text).grund||'ok'):b.grund;"
                + "console.log(JSON.stringify(r));";
        JSONObject r = new JSONObject(node(script));
        JSONObject f = new JSONObject(lesen(faelle()));
        JSONArray d = f.getJSONArray("designs");
        for (int i = 0; i < d.length(); i++) {
            JSONObject x = d.getJSONObject(i);
            String erwartet = x.isNull("grund") ? null : x.getString("grund");
            JSONObject rd = r.getJSONObject("designs");
            String ist = rd.isNull(x.getString("name")) ? null : rd.getString(x.getString("name"));
            assertEquals(x.getString("name"), erwartet, ist);
        }
        JSONArray l = f.getJSONArray("links");
        for (int i = 0; i < l.length(); i++) {
            JSONObject x = l.getJSONObject(i);
            JSONObject ist = r.getJSONObject("links").getJSONObject(x.getString("name"));
            if (!x.isNull("grund")) {
                assertEquals(x.getString("name"), x.getString("grund"), ist.optString("grund"));
            } else {
                assertTrue(x.getString("name"), ist.isNull("grund"));
                assertEquals(x.getString("name"), x.getString("art"), ist.getString("art"));
                if (!x.isNull("url")) assertEquals(x.getString("name"), x.getString("url"), ist.getString("url"));
            }
        }
        assertEquals("verboten", r.getString("boese"));
    }

    @Test
    public void teilLinkGehtHinUndZurueckUndLaesstZuGrossesBildWeg() throws Exception {
        Assume.assumeTrue("Node nicht vorhanden", nodeDa());
        String script = "var fs=require('fs');var TT=require('" + pfad(datei("shared/tacho-teilen.js")) + "');"
                + "var F=JSON.parse(fs.readFileSync('" + pfad(faelle()) + "','utf8'));var v2=JSON.parse(F.designs[0].text);"
                + "var l=TT.teilLink(v2);var z=TT.ziel(l.link);"
                + "var gross=JSON.parse(JSON.stringify(v2));gross.bild='data:image/png;base64,iVBORw0KGgo'+new Array(4000).join('A');"
                + "var lg=TT.teilLink(gross);"
                + "var umlaut=TT.ausB64url(TT.b64url('Grüße ✓ 😀'));"
                + "console.log(JSON.stringify({len:l.link.length,ohne:l.ohneBild,gleich:z.text===JSON.stringify(v2),"
                + "start:l.link.indexOf('https://byd.serveone.at/panoptes/designer/empfang/#pt1.')===0,pt1:TT.ziel(TT.pt1Link(v2)).text===JSON.stringify(v2),grossOhne:lg&&lg.ohneBild,"
                + "kern:TT.pruefeGeteilt(z.text).ok,umlaut:umlaut,"
                + "adr1:TT.ausAdresse({search:'?a=1&tachoDesign=TG-abc123',hash:''}),"
                + "adr2:TT.ausAdresse({search:'',hash:'#tachoDesign='+encodeURIComponent('https://byd.serveone.at/tacho-galerie/d/abc123')}),"
                + "adr3:TT.ausAdresse({search:'?x=1',hash:''})}));";
        JSONObject r = new JSONObject(node(script));
        assertTrue("wie mit dem Designer-Kit abgestimmt, komprimiert", r.getInt("len") <= 900);
        assertTrue("pt1 im Web hin und zurück", r.getBoolean("pt1"));
        assertFalse(r.getBoolean("ohne"));
        assertTrue(r.getBoolean("gleich"));
        assertTrue(r.getBoolean("start"));
        assertTrue(r.getBoolean("grossOhne"));
        assertTrue(r.getBoolean("kern"));
        assertEquals("Grüße ✓ 😀", r.getString("umlaut"));
        assertEquals("TG-abc123", r.getString("adr1"));
        assertEquals("https://byd.serveone.at/tacho-galerie/d/abc123", r.getString("adr2"));
        assertTrue(r.isNull("adr3"));
    }

    @Test
    public void geteilterLinkAusDerWebWirdVomKernAngenommen() throws Exception {
        Assume.assumeTrue("Node nicht vorhanden", nodeDa());
        String script = "var fs=require('fs');var TT=require('" + pfad(datei("shared/tacho-teilen.js")) + "');"
                + "var F=JSON.parse(fs.readFileSync('" + pfad(faelle()) + "','utf8'));"
                + "console.log(TT.teilLink(JSON.parse(F.designs[0].text)).link);";
        String link = node(script);
        TachoTeilen.Antwort a = TachoTeilen.laden(link, new TachoTeilen.Holer() {
            @Override
            public byte[] hole(String url, int maxBytes) {
                throw new AssertionError("kein Netz");
            }
        });
        assertTrue(a.grund, a.ok());
    }

    @Test
    public void editorHatKnoepfeUndLaedtNieVonSelbst() throws Exception {
        String g = lesen(datei("shared/tacho-gestalten.js"));
        assertTrue(g.contains("'tacho_gestalten.teilen'"));
        assertTrue(g.contains("'tacho_gestalten.galerie_laden'"));
        assertTrue(g.contains("/api/tacho/eigen/link"));
        // Drei Schritte: Code, Laden (Knopf nennt den Host), Übernehmen = speichern wie immer (Stand + Kern)
        assertTrue(g.contains("'tacho_gestalten.galerie_host'"));
        assertTrue(g.contains("'tacho_gestalten.uebernehmen'"));
        int u = g.indexOf("'tacho_gestalten.uebernehmen'");
        assertTrue(g.substring(u, u + 200).contains("speichern(true)"));
        // Laden aus der Adresse belegt nur das Feld vor
        int i = g.indexOf("galerie: function (link)");
        assertTrue(i > 0);
        String block = g.substring(i, g.indexOf("}", g.indexOf("galerieLaden(", i)));
        assertFalse(block.contains("linkLaden("));
        String html = lesen(datei("local/display.html"));
        int qr = html.indexOf("qrcode-generator-1.4.4.js"), tt = html.indexOf("tacho-teilen.js"), ge = html.indexOf("tacho-gestalten.js?v=");
        assertTrue(qr > 0 && tt > qr && ge > tt);
    }

    @Test
    public void webUndKernHabenDieselbeErlaubtListeUndVerbote() throws Exception {
        String js = lesen(datei("shared/tacho-teilen.js"));
        assertTrue(js.contains("var ERLAUBTE_HOSTS = ['byd.serveone.at'];"));
        for (String v : TachoTeilen.VERBOTEN) {
            String q = "'" + v.replace("\\", "\\\\") + "'";
            assertTrue("Verbot fehlt in der Web-Prüfung: " + v, js.contains(q));
        }
    }

    @Test
    public void alleTexteInAllenSprachen() throws Exception {
        String[] schluessel = {"teilen_titel", "teilen", "galerie_laden", "teilen_zu_gross", "teilen_info", "teilen_ohne_bild",
            "link_kopieren", "link_kopiert", "link_markieren", "galerie_info_kurz", "galerie_host", "uebernehmen", "galerie_feld",
            "galerie_pruefen", "galerie_qr", "link_ok", "link_leer", "link_zu_gross", "link_ungueltig", "link_kein_https", "link_host",
            "link_verboten", "link_nicht_gefunden", "link_umleitung", "link_server", "link_netz"};
        for (String sp : new String[] {"de", "en", "fr", "it", "nl", "es", "pt", "tr", "pl", "hu"}) {
            JSONObject k = new JSONObject(lesen(datei("i18n/" + sp + ".json"))).getJSONObject("tacho_gestalten");
            for (String s : schluessel) {
                assertTrue(sp + ":" + s, k.optString(s, "").trim().length() > 0);
            }
            assertTrue(sp, k.getString("galerie_host").contains("{host}"));
        }
    }
}
