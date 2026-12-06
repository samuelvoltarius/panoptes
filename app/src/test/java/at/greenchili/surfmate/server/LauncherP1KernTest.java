package at.greenchili.surfmate.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** 0.1.44 (P1 Lücken-Paket, Launcher): Schnellziele, Layout-Prüfung (neue Kacheln, Streifen, dritter Bereich), Wege. */
public class LauncherP1KernTest {

    private static JSONObject ort(String name, double lat, double lon, String eig) throws Exception {
        JSONObject e = new JSONObject();
        if (eig != null) e.put(eig, true);
        return new JSONObject().put("id", "o" + name.hashCode()).put("name", name).put("lat", lat).put("lon", lon).put("eigenschaften", e);
    }

    @Test
    public void zuhauseAusEigenschaftArbeitAusEigenschaftOderName() throws Exception {
        JSONArray orte = new JSONArray()
                .put(ort("Supermarkt", 47.0, 15.0, "favorit"))
                .put(ort("Daheim", 47.07, 15.44, "zuhause"))
                .put(ort("Büro", 47.05, 15.40, "favorit"));
        JSONObject z = LauncherZiele.aus(orte);
        assertEquals("Daheim", z.getJSONObject("zuhause").getString("name"));
        assertEquals("Büro", z.getJSONObject("arbeit").getString("name"));
        // Eigenschaft „arbeit“ geht vor dem Namen
        orte.put(ort("Werkstatt Nord", 47.2, 15.6, "arbeit"));
        assertEquals("Werkstatt Nord", LauncherZiele.aus(orte).getJSONObject("arbeit").getString("name"));
        // nichts da = null, nichts geraten
        JSONObject leer = LauncherZiele.aus(new JSONArray().put(ort("Supermarkt", 47.0, 15.0, null)));
        assertTrue(leer.isNull("zuhause"));
        assertTrue(leer.isNull("arbeit"));
        assertTrue(LauncherZiele.aus(null).isNull("zuhause"));
    }

    @Test
    public void arbeitNamenUndUngueltigeLage() throws Exception {
        assertTrue(LauncherZiele.istArbeitName(" Arbeit "));
        assertTrue(LauncherZiele.istArbeitName("Office!"));
        assertTrue(LauncherZiele.istArbeitName("kantoor"));
        assertFalse(LauncherZiele.istArbeitName("Arbeitsamt"));
        assertFalse(LauncherZiele.istArbeitName(null));
        assertNull(LauncherZiele.ziel(ort("X", 0, 0, null)));
        assertNull(LauncherZiele.ziel(ort("X", 95, 10, null)));
        assertNotNull(LauncherZiele.ziel(ort("X", 47, 10, null)));
    }

    @Test
    public void zieleNurFuerDieLauncherApkUndNieVonAussen() throws Exception {
        String h = new String(Files.readAllBytes(datei("src/main/java/at/greenchili/surfmate/server/LauncherApiHandler.java").toPath()), StandardCharsets.UTF_8);
        int i = h.indexOf("cleanPath.equals(ZIELE_PFAD)");
        assertTrue(i > 0);
        assertTrue(h.substring(i, i + 300).contains("launcherDarf(out)"));
        assertFalse(ExternGuard.LESEN.contains(LauncherApiHandler.ZIELE_PFAD));
        // Zusammenfassung (auch von Kopplungen lesbar) trägt keine Ziele
        assertFalse(h.substring(h.indexOf("private static void sendSummary"), h.indexOf("private static Object buildVehicle")).contains("LauncherZiele"));
    }

    private static JSONObject layout(JSONArray seite) throws Exception {
        return new JSONObject().put("format", "panoptes-launcher-layout").put("version", 2)
                .put("seiten", new JSONArray().put(seite)).put("dock", new JSONArray()).put("hintergrund", "panoptes").put("zaehler", 5);
    }

    @Test
    public void pruefungKenntNeueKachelnStreifenUndDrittenBereich() throws Exception {
        JSONArray s = new JSONArray()
                .put(new JSONObject().put("id", "w1").put("typ", "widget").put("x", 0).put("y", 0).put("b", 4).put("h", 1).put("kachel", "wohin"))
                .put(new JSONObject().put("id", "w2").put("typ", "widget").put("x", 0).put("y", 1).put("b", 2).put("h", 2).put("kachel", "steigung"))
                .put(new JSONObject().put("id", "w3").put("typ", "widget").put("x", 2).put("y", 1).put("b", 4).put("h", 2).put("kachel", "studio"));
        JSONObject l = layout(s).put("splitDritte", "steigung");
        LauncherLayoutPruefung.Ergebnis e = LauncherLayoutPruefung.pruefen(l, null);
        assertNotNull(e);
        assertEquals(0, e.bereinigt);
        assertEquals(3, e.layout.getJSONArray("seiten").getJSONArray(0).length());
        assertEquals("steigung", e.layout.getString("splitDritte"));
        // unbekannter dritter Bereich fällt weg
        assertFalse(LauncherLayoutPruefung.pruefen(layout(s).put("splitDritte", "buehne"), null).layout.has("splitDritte"));
        // 5×1 gibt es nicht
        JSONArray falsch = new JSONArray().put(new JSONObject().put("id", "w1").put("typ", "widget").put("x", 0).put("y", 0).put("b", 5).put("h", 1).put("kachel", "uhr"));
        assertEquals(0, LauncherLayoutPruefung.pruefen(layout(falsch), null).layout.getJSONArray("seiten").getJSONArray(0).length());
    }

    @Test
    public void wohinOeffnetDieOrteInPanoptes() {
        assertEquals("/orte.html", at.greenchili.surfmate.ui.NavigateZiel.pfad("orte"));
    }

    private static File datei(String p) {
        File f = new File(p);
        return f.exists() ? f : new File("app/" + p);
    }
}
