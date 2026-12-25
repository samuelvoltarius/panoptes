package at.greenchili.surfmate.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

/** 0.1.43.52 Launcher „Fahrt 3D“: Rechenteil von launcher-fahrt.js (in node) und feste Zusagen der Seite. */
public class LauncherFahrtWebTest {

    private static String js() throws Exception {
        Path p = new File("src/main").isDirectory() ? new File("src/main/assets/web/shared/launcher-fahrt.js").toPath()
                : new File("app/src/main/assets/web/shared/launcher-fahrt.js").toPath();
        return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
    }

    @Test
    public void rechnen() throws Exception {
        String s = "var o={};\nvar window=o;\n" + js() + "\nvar R=o.PanoptesFahrtRechnen,a={};\n"
                + "a.dreh=[R.dreh(350,10),R.dreh(10,350)];\n"
                + "a.kurs=[R.kurs(0,-1),R.kurs(1,0),R.kurs(0,1),R.kurs(-1,0)];\n"
                // 38.5,-120.2-Beispiel mit 6 Stellen: erster Punkt 3.85/-12.02
                + "var p=R.polyline('_p~iF~ps|U_ulLnnqC'),m=R.merk(3.85,-12.02);a.linie=[p.length,Math.abs(p[0]-m[0])<1e-12&&Math.abs(p[1]-m[1])<1e-12];\n"
                // Kreuzung: Nord-Süd-Straße und Ost-West-Straße durch (0,0); das Auto fährt nach Norden
                + "var S=[{name:'Quer',p:[-50,0,50,0]},{name:'Laengs',p:[2,50,2,-50]}];\n"
                + "a.strasse=R.strasse(S,0,0,0,16).name;a.quer=R.strasse(S,0,0,92,16).name;a.fern=R.strasse(S,500,500,0,16);\n"
                + "a.stufe=[R.stufe(0,20),R.stufe(0,150),R.stufe(1,150),R.stufe(2,200),R.stufe(2,500)];\n"
                + "a.zoom=[R.kachelZoom(50,14),R.kachelZoom(100,15),R.kachelZoom(88,14),R.kachelZoom(88,15)];\n"
                + "var k=R.kacheln(0.5,0.5,15,300,4e7);a.kacheln=[k.length,k[0].d<=k[k.length-1].d];\n"
                + "a.breite=[R.breite('minor_road')>0,R.breite('path','footway'),R.breite('rail'),R.breite('other','platform'),R.breite('path','pedestrian')>0];\n"
                + "function amp(x,y,t){return {art:1,eig:{t:t||'signal'},linien:[[x,y]]}}\n"
                + "a.ampeln=R.ampeln({ausdehnung:4096,teile:[amp(100,100),amp(110,100),amp(2000,2000),amp(300,300,'camera'),amp(-5,10)]},4096,14);\n"
                + "a.ohneAmpeln=R.ampeln(undefined,4096,14).length;\n"
                // 3 Spuren, 2 in Linienrichtung: rechts fahren = Gegenspur links; Linksverkehr gespiegelt
                + "a.trenner=[R.trenner(3,2,12,false),R.trenner(3,2,12,true)].map(function(t){return t.map(function(x){return x.o+(x.mitte?'m':'')}).join()});\n"
                + "a.mitten=[R.spurMitten(3,2,12,false),R.spurMitten(3,2,12,true),R.spurMitten(2,2,8,false)].map(String);\n"
                + "a.versetzt=R.versetzt([0,0,0,-10],2).join();a.links=[R.links(51.5,-0.1),R.links(48.3,14.3),R.links(50.95,1.85),R.links(48.8,2.3)];\n"
                + "function n(f){var z={pos:[],idx:[]};f(z);return z.idx.length/3}\n"
                + "a.netze=[n(function(z){R.striche([0,5,30,5],.2,3,6,100,z)}),n(function(z){R.striche([-30,5,0,5],.2,3,6,100,z)}),n(function(z){R.zebra(0,0,1,0,7,1,z)}),n(function(z){R.zebra(0,0,1,0,7,2,z)}),"
                + "n(function(z){R.pfeil(0,0,0,-1,'s',z)}),n(function(z){R.pfeil(0,0,0,-1,'rs',z)}),n(function(z){R.pfeil(0,0,0,-1,'',z)}),n(function(z){R.pfeil(0,0,0,-1,'u',z)})];\n"
                + "var q=[{p:[0,0,100,0],b:10},{p:[50,-50,50,50],b:10},{p:[100,0,200,2],b:10}],fr=R.kreuzungsfrei(q,q[0]);a.frei=[fr(20,0,1,0),fr(52,0,1,0),fr(99,0,1,0)];\n"
                + "var z={pos:[],idx:[]};a.band=R.band([0,0,0,10],4,z,false);a.pos=z.pos;\n"
                // kleinste Vektorkachel: Ebene „roads“, eine Linie (10,20)→(30,20) mit name=Weg; „fremd“ wird übersprungen
                + "function f(n,b){return [n<<3|2,b.length].concat(b)}function t(x){return Array.from(Buffer.from(x))}\n"
                + "var teil=f(2,[0,0]).concat([3<<3,2]).concat(f(4,[9,20,40,10,40,0]));\n"
                + "function e(n){return f(3,[15<<3,2].concat(f(1,t(n)),f(2,teil),f(3,t('name')),f(4,f(1,t('Weg'))),[5<<3,128,32]))}\n"
                + "var v=R.mvt(new Uint8Array(e('roads').concat(e('fremd'))),{roads:1});\n"
                + "a.mvt=[Object.keys(v).join(),v.roads.ausdehnung,v.roads.teile[0].eig.name,v.roads.teile[0].linien[0].join()];\n"
                + "console.log(JSON.stringify(a));";
        File h = File.createTempFile("fahrt", ".js");
        String r;
        try {
            Files.write(h.toPath(), s.getBytes(StandardCharsets.UTF_8));
            r = node(h);
        } finally { assertTrue(h.delete()); }
        assumeTrue("node nicht vorhanden", r != null);
        JSONObject a = new JSONObject(r.trim());
        assertEquals("[20,-20]", a.get("dreh").toString());
        assertEquals("[0,90,180,270]", a.get("kurs").toString());
        assertEquals("[4,true]", a.get("linie").toString());
        assertEquals("an der Kreuzung gilt die Straße in Fahrtrichtung", "Laengs", a.getString("strasse"));
        assertEquals("Quer", a.getString("quer"));
        assertTrue("keine Straße in der Nähe = kein Name", a.isNull("fern"));
        assertEquals("[0,1,2,2,3]", a.get("stufe").toString());
        assertEquals("[15,14,14,15]", a.get("zoom").toString());
        assertTrue(a.getJSONArray("kacheln").getInt(0) <= 9 && a.getJSONArray("kacheln").getBoolean(1));
        assertEquals("Wege und Schienen werden nicht als Straße gezeichnet", "[true,0,0,0,true]", a.get("breite").toString());
        assertEquals("nahe Ampeln = ein Zeichen, Blitzer und Rand der Nachbarkachel nicht", "[105,100,2000,2000]", a.get("ampeln").toString());
        assertEquals(0, a.getInt("ohneAmpeln"));
        assertEquals("[\"-2m,2\",\"-2,2m\"]", a.get("trenner").toString());
        assertEquals("[\"0,4\",\"-4,0\",\"-2,2\"]", a.get("mitten").toString());
        assertEquals("nach Norden heißt rechts = Osten", "2,0,2,-10", a.getString("versetzt"));
        assertEquals("[true,false,false,false]", a.get("links").toString());
        assertEquals("Striche nur in der eigenen Kachel; kein Zeichen = kein Pfeil", "[6,0,12,4,3,6,0,0]", a.get("netze").toString());
        assertEquals("in der Kreuzung keine Trennlinien, an der Fortsetzung schon", "[true,false,true]", a.get("frei").toString());
        assertEquals(6, a.getInt("band"));
        assertEquals("[\"roads\",4096,\"Weg\",\"10,20,30,20\"]", a.get("mvt").toString());
    }

    @Test
    public void seiteVerspricht() throws Exception {
        String s = js();
        assertTrue("dieselben Kartenquellen wie Kartenquelle.java, kein weiterer Dienst", s.contains("https://byd.serveone.at/tiles/europe.pmtiles")
                && s.contains("https://byd.serveone.at/tiles/signals.pmtiles")
                && s.contains("https://byd.serveone.at/tiles/spuren.pmtiles")
                && s.contains("https://tile.openstreetmap.de/{z}/{x}/{y}.png"));
        String ohne = s.replace("https://byd.serveone.at/tiles/europe.pmtiles", "").replace("https://byd.serveone.at/tiles/signals.pmtiles", "").replace("https://byd.serveone.at/tiles/spuren.pmtiles", "").replace("https://tile.openstreetmap.de/{z}/{x}/{y}.png", "");
        assertFalse(ohne.contains("https://"));
        assertFalse("kein Standort im Protokoll", s.contains("console."));
        assertFalse(s.contains("localStorage"));
        assertTrue("höchstens 15 Bilder je Sekunde", s.contains("var FPS = [15, 10, 6];"));
    }

    private static String node(File script) throws Exception {
        try {
            Process p = new ProcessBuilder("node", script.getAbsolutePath()).redirectErrorStream(true).start();
            String s = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (!p.waitFor(60, TimeUnit.SECONDS)) { p.destroyForcibly(); throw new AssertionError("node hängt"); }
            if (p.exitValue() != 0) throw new AssertionError("node: " + s);
            return s;
        } catch (java.io.IOException e) { return null; }
    }
}
