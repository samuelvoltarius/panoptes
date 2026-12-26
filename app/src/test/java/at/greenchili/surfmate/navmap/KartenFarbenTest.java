package at.greenchili.surfmate.navmap;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 0.1.43.55: Warum die Community-Karte ihre eigenen Farben behält, und dass sie damit lesbar ist. */
public class KartenFarbenTest {

    private static String lies(String... wege) throws Exception {
        for (String w : wege) {
            File f = new File(w);
            if (f.isFile()) return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
        }
        throw new java.io.FileNotFoundException(wege[0]);
    }

    private static double hell(String hex) {
        double[] f = {0.2126, 0.7152, 0.0722};
        double l = 0;
        for (int i = 0; i < 3; i++) {
            double c = Integer.parseInt(hex.substring(1 + 2 * i, 3 + 2 * i), 16) / 255.0;
            l += f[i] * (c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4));
        }
        return l;
    }

    static double kontrast(String a, String b) {
        double x = hell(a), y = hell(b);
        return (Math.max(x, y) + 0.05) / (Math.min(x, y) + 0.05);
    }

    private static String farbe(JSONArray ebenen, String id, String feld) {
        for (int i = 0; i < ebenen.length(); i++) {
            JSONObject e = ebenen.optJSONObject(i);
            if (id.equals(e.optString("id"))) return e.optJSONObject("paint").optString(feld);
        }
        throw new AssertionError("Ebene fehlt: " + id);
    }

    private static String rolle(String name) throws Exception {
        File ordner = new File("src/main/res/values").isDirectory()
                ? new File("src/main/res/values") : new File("app/src/main/res/values");
        for (File f : ordner.listFiles()) {
            Matcher m = Pattern.compile("name=\"md_sys_color_" + name + "\">(#[0-9A-Fa-f]{6})<").matcher(lies(f.getPath()));
            if (m.find()) return m.group(1);
        }
        throw new AssertionError(name);
    }

    @Test
    public void eigeneFarbenSindLesbarUmgefaerbteNicht() throws Exception {
        JSONArray e = new JSONObject(lies("../deploy/server/tiles/surfmate-dark.json",
                "deploy/server/tiles/surfmate-dark.json")).getJSONArray("layers");
        String land = farbe(e, "earth", "fill-color"), wohnen = farbe(e, "landuse-resi", "fill-color");
        assertTrue(kontrast(farbe(e, "places", "text-color"), land) > 7);
        assertTrue(kontrast(farbe(e, "chargers", "text-color"), land) > 7);
        assertTrue(kontrast(farbe(e, "roads-highway", "line-color"), wohnen) > 4.5);
        assertTrue("Flächen sind ruhig", kontrast(wohnen, land) < 1.5);
        // Was das alte Umfärben im hellen Thema getroffen hätte: Wohngebiet hell, Land bleibt dunkel.
        String hell = rolle("surface_container_high_light");
        assertTrue("grelle Flecken", kontrast(hell, land) > 10);
        assertTrue("Autobahn verschwindet", kontrast(farbe(e, "roads-highway", "line-color"), hell) < 3);
        assertTrue("Schrift ohne Halo unlesbar", kontrast(rolle("on_surface_variant_light"), land) < 3);
    }

    @Test
    public void keineAndroidFarbenAnMapLibre() throws Exception {
        String s = lies("src/main/java/at/greenchili/surfmate/navmap/RoadSenseMapActivity.kt",
                "app/src/main/java/at/greenchili/surfmate/navmap/RoadSenseMapActivity.kt");
        assertFalse("#AARRGGBB kennt MapLibre nicht", s.contains("#%08X"));
        assertFalse(s.contains("recolorBasemapForTheme"));
    }
}
