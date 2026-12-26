package at.greenchili.surfmate.ui;

import static org.junit.Assert.assertEquals;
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
 * 0.1.43.30 (Handy-App komplett): Fahrtenbuch → „Aufnahmen dieser Fahrt“. Prüft Einbindung, Texte in allen fünf Sprachen
 * und die Zuordnung (Zeitfenster, nur echte Kennungen, keine doppelten) in Node (ohne Node: übersprungen).
 */
public class FahrtClipsWebTest {

    private static Path p(String rel) {
        Path a = Paths.get("src/main/assets/web/" + rel);
        return Files.exists(a) ? a : Paths.get("app/src/main/assets/web/" + rel);
    }

    private static String lies(String rel) throws Exception {
        return new String(Files.readAllBytes(p(rel)), StandardCharsets.UTF_8);
    }

    @Test
    public void eingebundenUndUebersetzt() throws Exception {
        String html = lies("local/trips.html");
        int a = html.indexOf("fahrt-clips.js"), b = html.indexOf("trips.js?v=");
        assertTrue("vor trips.js geladen", a > 0 && b > a);
        String js = lies("shared/trips.js");
        assertTrue(js.contains("FahrtClips.zeigen(trip"));
        assertTrue(js.contains("FahrtClips.leeren()"));
        String[] schluessel = {"titel", "laedt", "fehler", "keine", "eine", "anzahl", "fahrt", "waechter", "ereignis"};
        for (String l : new String[]{"de", "en", "fr", "it", "nl", "es", "pt", "tr", "pl", "hu"}) {
            JSONObject t = new JSONObject(lies("i18n/" + l + ".json")).getJSONObject("trip").getJSONObject("fahrt_clips");
            for (String k : schluessel) assertTrue(l + "." + k, !t.optString(k, "").isEmpty());
            assertTrue(l, t.getString("anzahl").contains("{n}"));
        }
    }

    private static String node(String script) throws Exception {
        Process pr = new ProcessBuilder("node", "-e", script).redirectErrorStream(true).start();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream in = pr.getInputStream()) {
            byte[] b = new byte[4096];
            int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
        }
        pr.waitFor();
        return new String(out.toByteArray(), StandardCharsets.UTF_8).trim();
    }

    @Test
    public void zuordnungImZeitfenster() throws Exception {
        String probe;
        try {
            probe = node("console.log('ok')");
        } catch (Exception e) {
            probe = "";
        }
        Assume.assumeTrue("Node nicht vorhanden", "ok".equals(probe));
        String pfad = p("shared/fahrt-clips.js").toAbsolutePath().toString().replace("\\", "\\\\");
        String id = "0123456789abcdef0123456789abcdef";
        String id2 = "fedcba9876543210fedcba9876543210";
        String script = "var fs=require('fs');var src=fs.readFileSync('" + pfad + "','utf8');"
                + "var win={};new Function('window','document',src)(win,{});var F=win.FahrtClips;"
                + "var von=1800000000000,bis=von+1800000;"
                + "var l=[{id:'" + id + "',timestamp:von-60000,type:'normal'},"   // läuft schon (1 min vor Start)
                + "{id:'" + id + "',timestamp:von-60000},"                       // doppelt
                + "{id:'" + id2 + "',timestamp:bis+30000,type:'sentry'},"
                + "{id:'aaaa',timestamp:von+1000},"                               // keine Kennung
                + "{id:'" + id.replace('0', '1') + "',timestamp:von-5*60000},"   // zu früh
                + "{id:'" + id2.replace('f', 'e') + "',timestamp:bis+5*60000}];"  // zu spät
                + "var p=F._passend(l,von,bis).map(function(r){return r.id;});"
                + "var d=new Date(2026,11,5,23,50).getTime();"
                + "console.log(JSON.stringify({p:p,t1:F._tage(d,d+20*60000),t2:F._tage(d,d+5*60000)}));";
        String aus = node(script);
        JSONObject r = new JSONObject(aus);
        JSONArray p = r.getJSONArray("p");
        assertEquals(aus, 2, p.length());
        assertEquals(id, p.getString(0));
        assertEquals(id2, p.getString(1));
        assertEquals("über Mitternacht: zwei Tage", "[\"2026-12-05\",\"2026-12-06\"]", r.getJSONArray("t1").toString());
        assertEquals("[\"2026-12-05\"]", r.getJSONArray("t2").toString());
    }
}
