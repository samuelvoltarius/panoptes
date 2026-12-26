package at.greenchili.surfmate.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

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
 * Rundgang U-13 (08.12.2026): Regeln stehen als ganzer Satz da („Werktags um 7:15 Uhr: Klimaanlage an, 22 °C, 15 Minuten.“)
 * statt in Programmiersprache. {@code shared/regel-satz.js} wird in Node wirklich ausgeführt (ohne Node: übersprungen,
 * dann bleiben die Quelltext-Prüfungen).
 */
public class RegelSatzWebTest {

    private static Path web(String rel) {
        Path p = Paths.get("src/main/assets/web").resolve(rel);
        return Files.exists(p) ? p : Paths.get("app/src/main/assets/web").resolve(rel);
    }

    private static String lies(String rel) throws Exception {
        return new String(Files.readAllBytes(web(rel)), StandardCharsets.UTF_8);
    }

    @Test
    public void quelltextIstEs5UndEingebunden() throws Exception {
        String js = lies("shared/regel-satz.js");
        assertFalse("keine Pfeilfunktion", js.contains("=>"));
        assertFalse("keine Backticks", js.contains("`"));
        assertFalse("kein let/const", js.matches("(?s).*\\b(let|const)\\s.*"));
        assertFalse("kein ?.", js.contains("?."));

        String html = lies("local/automations.html");
        int satz = html.indexOf("../shared/regel-satz.js?v=");
        int auto = html.indexOf("../shared/automations.js?v=");
        assertTrue("regel-satz.js vor automations.js", satz > 0 && satz < auto);

        String a = lies("shared/automations.js");
        assertTrue(a.contains("PanoptesRegelSatz.satz("));
        assertTrue("Satz ersetzt Wenn/Dann, die technische Form bleibt im Aufklapper", a.contains("'<div class=\"wd-satz\">'"));
        assertTrue(a.contains("automation.wd_erweitert"));

        for (String l : new String[] {"de", "en", "fr", "it", "nl", "es", "pt", "tr", "pl", "hu"}) {
            JSONObject k = new JSONObject(lies("i18n/" + l + ".json")).getJSONObject("automation");
            for (String s : new String[] {"satz_um", "satz_werktags", "satz_wenn", "satz_klima_an", "satz_nach_sekunden",
                    "satz_sitz_stufe", "satz_draussen_lt", "satz_sonst"}) {
                assertTrue(l + " " + s, k.has(s));
            }
        }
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

    private static final String SCHEMA = "["
            + "{id:'triggers',options:[{id:'time',label:'Zeit'},{id:'power',label:'Zustand des Autos'},{id:'lock',label:'Türverriegelung'}]},"
            + "{id:'conditions',options:["
            + "{id:'time',label:'Zeit',value:{type:'time'}},"
            + "{id:'day',label:'Tag',value:{type:'enum',options:[{id:'monday',label:'Montag'},{id:'tuesday',label:'Dienstag'},"
            + "{id:'wednesday',label:'Mittwoch'},{id:'thursday',label:'Donnerstag'},{id:'friday',label:'Freitag'},"
            + "{id:'saturday',label:'Samstag'},{id:'sunday',label:'Sonntag'}]}},"
            + "{id:'power',label:'Zustand des Autos'},{id:'outsideTemp',label:'Außentemperatur'},"
            + "{id:'aux12vBattery',label:'Starterbatterie'}]},"
            + "{id:'delay',label:'Wartezeit (Sekunden)'},"
            + "{id:'actions',options:["
            + "{id:'setAc',label:'Klimaanlage ein/aus',variables:[{id:'action'},{id:'temp'},{id:'remoteDurationMinutes'}]},"
            + "{id:'seat',label:'Sitzheizung/-kühlung',variables:[{id:'type'},"
            + "{id:'area',options:[{id:'driver',label:'Fahrer'},{id:'passenger',label:'Beifahrer'}]},"
            + "{id:'payload',options:[{id:'off',label:'Aus'},{id:'low',label:'Niedrig'},{id:'high',label:'Hoch'}]}]},"
            + "{id:'notification',label:'Meldung senden',variables:[{id:'message'}]},"
            + "{id:'flash',label:'Lichthupe'}]},"
            + "{id:'elseActions',options:[]}]";

    @Test
    public void saetzeAusDenMusterregeln() throws Exception {
        String probe;
        try {
            probe = node("console.log('ok')");
        } catch (Exception e) {
            probe = "";
        }
        Assume.assumeTrue("Node nicht vorhanden", "ok".equals(probe));
        String pfad = web("shared/regel-satz.js").toAbsolutePath().toString().replace("\\", "\\\\");
        String script = "var fs=require('fs');var src=fs.readFileSync('" + pfad + "','utf8');"
                + "var win={};new Function('window',src)(win);var S=win.PanoptesRegelSatz;var schema=" + SCHEMA + ";"
                + "var hilfe={t:function(k,de,v){return de.replace(/\\{(\\w+)\\}/g,function(m,x){return v&&v[x]!=null?v[x]:m;});},"
                + "wert:function(spec,roh){var o=(spec.options||[]).filter(function(o){return o.id===roh;})[0];return o?o.label:String(roh);},"
                + "ersatz:function(e,opts){var o=(opts||[]).filter(function(o){return o.id===e.type;})[0];"
                + "return (o?o.label:'?')+(e.comparator?' ist gleich '+e.value:'')+' ';}};"
                + "function s(r){return S.satz(r,schema,hilfe);}"
                + "var werk=['monday','tuesday','wednesday','thursday','friday'].map(function(d){return {type:'day',comparator:'eq',value:d};});"
                + "var klima={type:'setAc',variables:{action:'on',temp:22,remoteDurationMinutes:'15',autoOffMinutes:'30'}};"
                + "console.log(JSON.stringify({"
                + "klima:s({triggers:[{type:'time'}],conditions:[{type:'time',comparator:'eq',value:435}],conditionLogic:'AND',"
                + "conditionGroups:[{logic:'OR',conditions:werk}],delay:0,actions:[klima],elseActions:[]}),"
                + "sitz:s({triggers:[{type:'power'}],conditions:[{type:'power',comparator:'eq',value:'on'},"
                + "{type:'outsideTemp',comparator:'lt',value:5}],conditionLogic:'AND',delay:0,"
                + "actions:[{type:'seat',variables:{type:'heat',area:'driver',payload:'low'}}]}),"
                + "warte:s({triggers:[{type:'lock'}],conditions:[],delay:30,actions:[{type:'notification',variables:{message:'Hallo <b>'}}],"
                + "elseActions:[{type:'flash',variables:{}}]}),"
                + "fremd:s({triggers:[{type:'time'}],conditions:[{type:'aux12vBattery',comparator:'eq',value:'low'}],delay:0,"
                + "actions:[{type:'flash',variables:{}}]}),"
                + "oder:s({triggers:[{type:'time'}],conditions:[{type:'time',comparator:'eq',value:435},{type:'power',comparator:'eq',value:'on'}],"
                + "conditionLogic:'OR',delay:0,actions:[klima]}),"
                + "leer:s({triggers:[],conditions:[],actions:[]})"
                + "}));";
        JSONObject r = new JSONObject(node(script));
        assertEquals("Werktags um 7:15 Uhr: Klimaanlage an, 22 °C, 15 Minuten.", r.getString("klima"));
        assertEquals("Wenn das Auto an ist und es draußen kälter als 5 °C ist: Sitzheizung Fahrer auf niedrig.", r.getString("sitz"));
        String w = r.getString("warte");
        assertTrue(w, w.startsWith("Sobald sich Türverriegelung ändert: nach 30 Sekunden Meldung „Hallo &lt;b&gt;“."));
        assertTrue("Sonst-Zweig: " + w, w.endsWith(" Sonst: Lichthupe."));
        assertFalse("Wartezeit 0 fällt weg", r.getString("klima").contains("Wartezeit") || r.getString("klima").contains("Sekunde"));
        assertEquals("unbekannte Art in der bisherigen lesbaren Form",
                "Wenn Starterbatterie ist gleich low: Lichthupe.", r.getString("fremd"));
        assertEquals("bei ODER keine Uhrzeit nach vorn",
                "Wenn Zeit ist gleich 435 oder das Auto an ist: Klimaanlage an, 22 °C, 15 Minuten.", r.getString("oder"));
        assertEquals("", r.getString("leer"));
    }
}
