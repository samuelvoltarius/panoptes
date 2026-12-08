package at.greenchili.surfmate.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Assume;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;

/**
 * Rundgang 08.12. (V-8): {@link Format} und {@code web/shared/format.js} bestehen {@code gemeinsam/glossar.json →
 * format.pruefdaten} (de-AT, Europe/Vienna) – wie die Faktor-Prüfdatei. Der JS-Teil läuft in Node (ohne Node übersprungen).
 */
public class FormatPruefdatenTest {

    private static File wurzel() {
        File d = new File("").getAbsoluteFile();
        return new File(d, "app/src/main").isDirectory() ? d : d.getParentFile();
    }

    private static File datei(String rel) {
        return new File(wurzel(), "app/src/main/assets/web/shared/" + rel);
    }

    private static JSONArray pruefdaten() throws Exception {
        String g = new String(Files.readAllBytes(datei("gemeinsam/glossar.json").toPath()), StandardCharsets.UTF_8);
        JSONObject format = new JSONObject(g).getJSONObject("format");
        assertEquals("de-AT", format.getString("locale"));
        assertEquals("Europe/Vienna", format.getString("zeitzone"));
        return format.getJSONArray("pruefdaten");
    }

    static String java(JSONObject p) throws Exception {
        switch (p.getString("art")) {
            case "zahl": return Format.zahl(p.getDouble("wert"), p.getInt("nachkommastellen"));
            case "geld": return Format.geld(p.getDouble("wert"));
            case "prozent": return Format.prozent(p.getDouble("wert"), p.getInt("nachkommastellen"));
            case "einheit": return Format.einheit(p.getDouble("wert"), p.getInt("nachkommastellen"), p.getString("einheit"));
            case "reifendruck": return Format.reifendruck(p.getDouble("wert_kpa"));
            case "datum": return Format.datum(Instant.parse(p.getString("wert")));
            case "zeit": return Format.zeit(Instant.parse(p.getString("wert")));
            case "datum_zeit": return Format.datumZeit(Instant.parse(p.getString("wert")));
            case "datum_lang": return Format.datumLang(Instant.parse(p.getString("wert")));
            case "dauer": return Format.dauer(p.getLong("wert_min"));
            default: throw new AssertionError("unbekannte Art " + p.getString("art"));
        }
    }

    @Test
    public void javaBestehtDiePruefdaten() throws Exception {
        JSONArray a = pruefdaten();
        assertTrue(a.length() >= 13);
        for (int i = 0; i < a.length(); i++) {
            JSONObject p = a.getJSONObject(i);
            assertEquals(p.toString(), p.getString("erwartet"), java(p));
        }
    }

    @Test
    public void javaRandfaelle() {
        assertEquals("-1 234,6", Format.zahl(-1234.56, 1));
        assertEquals("0", Format.zahl(-0.2, 0));
        assertEquals("1,01", Format.zahl(1.005, 2));
        assertEquals("1 234 567", Format.zahl(1234567, 0));
        assertEquals("€ 0,00", Format.geld(0));
        assertEquals("25 min", Format.dauer(25));
        assertEquals("2 h", Format.dauer(120));
        // Sommerzeit: Juli in Wien UTC+2, Jänner auf Österreichisch
        assertEquals("14:30", Format.zeit(Instant.parse("2026-07-01T12:30:00Z")));
        assertEquals("1. Jänner 2027", Format.datumLang(Instant.parse("2027-01-01T08:00:00Z")));
        assertEquals("01.01.2027", Format.datum(Instant.parse("2026-12-31T23:30:00Z")));
    }

    private static String node(String script) throws Exception {
        Process p = new ProcessBuilder("node", "-e", script).redirectErrorStream(true).start();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream in = p.getInputStream()) {
            byte[] b = new byte[4096];
            int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
        }
        p.waitFor();
        return new String(out.toByteArray(), StandardCharsets.UTF_8).trim();
    }

    @Test
    public void formatJsBestehtDiePruefdatenUndGleichtJava() throws Exception {
        String probe;
        try {
            probe = node("console.log('ok')");
        } catch (Exception e) {
            probe = "";
        }
        Assume.assumeTrue("Node nicht vorhanden", "ok".equals(probe));
        String js = datei("format.js").getAbsolutePath().replace("\\", "\\\\");
        String glossar = datei("gemeinsam/glossar.json").getAbsolutePath().replace("\\", "\\\\");
        // Ausgabe als ASCII-JSON (\\u-Escapes), damit die Windows-Konsole die Zeichen nicht verändert
        String script = "var fs=require('fs');var w={};new Function('window',fs.readFileSync('" + js + "','utf8'))(w);"
                + "var F=w.PanoptesFormat;var p=JSON.parse(fs.readFileSync('" + glossar + "','utf8')).format.pruefdaten;"
                + "var r=p.map(function(x){switch(x.art){"
                + "case 'zahl':return F.zahl(x.wert,x.nachkommastellen);case 'geld':return F.geld(x.wert);"
                + "case 'prozent':return F.prozent(x.wert,x.nachkommastellen);"
                + "case 'einheit':return F.einheit(x.wert,x.nachkommastellen,x.einheit);"
                + "case 'reifendruck':return F.reifendruck(x.wert_kpa);case 'datum':return F.datum(x.wert);"
                + "case 'zeit':return F.zeit(x.wert);case 'datum_zeit':return F.datumZeit(x.wert);"
                + "case 'datum_lang':return F.datumLang(x.wert);case 'dauer':return F.dauer(x.wert_min);}"
                + "return '?';});"
                + "r.push(F.zahl(-1234.56,1),F.zahl(1.005,2),F.zeit('2026-07-01T12:30:00Z'),F.datumLang('2027-01-01T08:00:00Z'),"
                + "F.datum('2026-12-31T23:30:00Z'),F.dauer(120),F.zahl(-0.2,0));"
                + "console.log(JSON.stringify(r).replace(/[\\u007f-\\uffff]/g,function(c){return '\\\\u'+('000'+c.charCodeAt(0).toString(16)).slice(-4);}));";
        JSONArray r = new JSONArray(node(script));
        JSONArray a = pruefdaten();
        for (int i = 0; i < a.length(); i++) {
            assertEquals("format.js " + a.getJSONObject(i), a.getJSONObject(i).getString("erwartet"), r.getString(i));
        }
        int n = a.length();
        assertEquals(Format.zahl(-1234.56, 1), r.getString(n));
        assertEquals(Format.zahl(1.005, 2), r.getString(n + 1));
        assertEquals(Format.zeit(Instant.parse("2026-07-01T12:30:00Z")), r.getString(n + 2));
        assertEquals(Format.datumLang(Instant.parse("2027-01-01T08:00:00Z")), r.getString(n + 3));
        assertEquals(Format.datum(Instant.parse("2026-12-31T23:30:00Z")), r.getString(n + 4));
        assertEquals(Format.dauer(120), r.getString(n + 5));
        assertEquals(Format.zahl(-0.2, 0), r.getString(n + 6));
    }

    /** ES5 für die WebView (Chrome 74): kein let/const, keine Pfeilfunktionen, keine Vorlagen-Strings. */
    @Test
    public void formatJsIstEs5() throws Exception {
        String s = new String(Files.readAllBytes(datei("format.js").toPath()), StandardCharsets.UTF_8);
        assertTrue(!s.matches("(?s).*\\b(let|const|class)\\s.*") && !s.contains("=>") && !s.contains("`"));
    }
}
