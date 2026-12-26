package at.greenchili.surfmate.navmap;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.TimeUnit;

import okhttp3.HttpUrl;

/** 0.1.43.53 Luftbild (basemap.at): Zuschnitt an der Grenze in Web und nativer Karte gleich, ab Werk aus, nie ungefragt. */
public class LuftbildTest {

    private static final String BASIS = new File("src/main").isDirectory() ? "src/main/" : "app/src/main/";

    private static String lies(String p) throws Exception {
        return new String(Files.readAllBytes(new File(BASIS + p).toPath()), StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    private static double[][] grenze() throws Exception { return Luftbild.ringe(lies("assets/" + Luftbild.GRENZE_DATEI)); }

    private static int[] kachel(double lng, double lat, int z) {
        double n = Math.pow(2, z), s = Math.sin(Math.toRadians(lat));
        return new int[] {z, (int) ((lng + 180) / 360 * n), (int) ((0.5 - Math.log((1 + s) / (1 - s)) / (4 * Math.PI)) * n)};
    }

    private static Luftbild.Lage lage(double lng, double lat, int z) throws Exception {
        int[] k = kachel(lng, lat, z);
        return Luftbild.lage(grenze(), k[0], k[1], k[2]);
    }

    @Test
    public void lageDerKacheln() throws Exception {
        assertEquals("Wien", Luftbild.Lage.INNEN, lage(16.3725, 48.2085, 15));
        assertEquals("Innsbruck", Luftbild.Lage.INNEN, lage(11.394, 47.268, 15));
        assertEquals("Jungholz gehört dazu", Luftbild.Lage.INNEN, lage(10.447, 47.575, 17));
        assertEquals("München", Luftbild.Lage.AUSSEN, lage(11.575, 48.137, 14));
        assertEquals("Bratislava", Luftbild.Lage.AUSSEN, lage(17.108, 48.148, 14));
        assertEquals("Vaduz", Luftbild.Lage.AUSSEN, lage(9.521, 47.141, 15));
        assertEquals("grobe Kachel über der Grenze", Luftbild.Lage.RAND, lage(16.3725, 48.2085, 6));
    }

    @Test
    public void zuschnittHatDieRichtigeFlaeche() throws Exception {
        double[][] halb = {{0.25, 0.25, 0.5, 0.25, 0.5, 0.75, 0.25, 0.75}};   // linke Hälfte der Kachel 0/0/0, ohne Rand
        List<double[]> v = Luftbild.vielecke(halb, 0, 0, 0);
        assertEquals(1, v.size());
        assertEquals(64 * 128, flaeche(v.get(0)), 1e-6);
        assertTrue("ganz daneben = nichts", Luftbild.vielecke(halb, 3, 7, 7).isEmpty());
        List<double[]> voll = Luftbild.vielecke(halb, 4, 6, 8);              // Kachel ganz innen: volles Bild samt Rand
        assertEquals(272 * 272, flaeche(voll.get(0)), 1e-6);
    }

    private static double flaeche(double[] p) {
        double f = 0;
        for (int i = 0, j = p.length - 2; i < p.length; j = i, i += 2) f += p[j] * p[i + 1] - p[i] * p[j + 1];
        return Math.abs(f) / 2;
    }

    @Test
    public void nurLuftbildAdressenWerdenAngefasst() {
        assertArrayEquals(new int[] {17, 71494, 45434},
                Luftbild.kachel(HttpUrl.get(Luftbild.KACHELN.replace("{z}", "17").replace("{y}", "45434").replace("{x}", "71494"))));
        assertNull(Luftbild.kachel(HttpUrl.get("https://byd.serveone.at/tiles/europe.pmtiles")));
        assertNull(Luftbild.kachel(HttpUrl.get("https://" + Luftbild.HOST + "/basemap/geolandbasemap/normal/google3857/1/2/3.png")));
    }

    @Test
    public void webRechnetGleich() throws Exception {
        double[][] orte = {{16.3725, 48.2085}, {12.17, 47.6}, {11.575, 48.137}, {9.6, 47.4}, {10.447, 47.575}, {17.1, 48.0}, {13.6, 46.52}};
        double[][] g = grenze();
        StringBuilder soll = new StringBuilder(), punkte = new StringBuilder("[");
        for (double[] o : orte) for (int z = 9; z <= 19; z += 2) {
            int[] k = kachel(o[0], o[1], z);
            double f = 0;
            for (double[] p : Luftbild.vielecke(g, k[0], k[1], k[2])) f += flaeche(p);
            soll.append(Luftbild.lage(g, k[0], k[1], k[2]).name().toLowerCase(java.util.Locale.ROOT)).append(Math.round(f)).append(' ');
            punkte.append(punkte.length() > 1 ? "," : "").append("[" + k[0] + "," + k[1] + "," + k[2] + "]");
        }
        assertTrue("die Stichprobe enthält alle drei Lagen", soll.indexOf("innen") >= 0 && soll.indexOf("aussen") >= 0 && soll.indexOf("rand") >= 0);
        String js = "var window={};\n" + lies("assets/web/shared/luftbild.js") + "\nvar L=window.PanoptesLuftbild.rechnen,R=L.ringe("
                + new JSONObject(lies("assets/" + Luftbild.GRENZE_DATEI)).getJSONArray("ringe") + ");\n"
                + "function fl(p){var f=0;for(var i=0,j=p.length-2;i<p.length;j=i,i+=2)f+=p[j]*p[i+1]-p[i]*p[j+1];return Math.abs(f)/2}\n"
                + "console.log(" + punkte + "].map(function(k){return L.lage(R,k[0],k[1],k[2])+Math.round(L.vielecke(R,k[0],k[1],k[2]).reduce(function(s,p){return s+fl(p)},0))}).join(' ')+' ');";
        File h = File.createTempFile("luftbild", ".js");
        String ist = null;
        try {
            Files.write(h.toPath(), js.getBytes(StandardCharsets.UTF_8));
            Process p = null;
            try { p = new ProcessBuilder("node", h.getPath()).redirectErrorStream(true).start(); } catch (java.io.IOException e) { /* kein node */ }
            assumeTrue("node nicht vorhanden", p != null);
            ist = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(p.waitFor(30, TimeUnit.SECONDS));
        } finally { assertTrue(h.delete()); }
        assertEquals(soll.toString().trim(), ist.trim());
    }

    @Test
    public void abWerkAusUndErstNachErklaerung() throws Exception {
        String js = lies("assets/web/shared/luftbild.js"), map = lies("assets/web/shared/panoptes-map.js");
        assertTrue(js.contains("if (lies(KEY) && lies(ERKLAERT)) { setzen(api, true); k.sync(); }"));
        assertTrue(js.contains("if (an && !lies(ERKLAERT)) erklaeren("));
        assertTrue("Kacheladresse wie nativ", js.contains("'" + Luftbild.KACHELN.replace("{z}/{y}/{x}.jpeg", "") + "'"));
        assertTrue("nur zur Community-Karte", map.contains("if (source === 'panoptes' && opts.interactive !== false && window.PanoptesLuftbild)"));
        String kt = lies("java/at/greenchili/surfmate/navmap/RoadSenseMapActivity.kt");
        assertTrue(kt.contains("getBoolean(KEY_LUFTBILD, false)"));
        assertTrue(kt.contains("val moeglich = !clusterMode &&\n            kartenquelleStand == at.greenchili.surfmate.einstellungen.Kartenquelle.COMMUNITY"));
        assertTrue(kt.contains("prefs.getBoolean(KEY_LUFTBILD_ERKLAERT, false)"));
        for (String l : new String[] {"de", "en", "fr", "it", "nl", "es", "pt", "tr", "pl", "hu"}) {
            JSONObject t = new JSONObject(lies("assets/web/i18n/" + l + ".json")).getJSONObject("luftbild");
            assertTrue(l, t.getString("text").contains("basemap.at") && t.getString("text").contains("IP"));
        }
        assertFalse("Rechner, die es nicht mehr gibt", js.contains("//maps1.") || js.contains("//maps2."));
    }

    @Test
    public void kartenseitenLadenDasLuftbildVorDerKarte() throws Exception {
        for (String s : new String[] {"index", "live-view", "navi", "orte", "surveillance", "trips"}) {
            String h = lies("assets/web/local/" + s + ".html");
            int l = h.indexOf("../shared/luftbild.js"), m = h.indexOf("src=\"../shared/panoptes-map.js");
            assertTrue(s, l > 0 && l < m);
        }
    }
}
