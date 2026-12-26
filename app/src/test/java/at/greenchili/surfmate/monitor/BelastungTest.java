package at.greenchili.surfmate.monitor;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.testutil.Quelltext;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.nio.file.Paths;

/** 0.1.43.51 „So stark belasten deine Einstellungen das Auto“. */
public class BelastungTest {

    private static final long T = 1_800_000_000_000L;

    private static JSONArray proben(int n, double appJeKern, int kerne, long alterMs) throws Exception {
        JSONArray a = new JSONArray();
        for (int i = 0; i < n; i++) {
            a.put(new JSONObject().put("timestamp", T - alterMs - (n - i) * 2_000L)
                    .put("cpu", new JSONObject().put("app", appJeKern).put("cores", kerne)));
        }
        return a;
    }

    private static JSONObject config(String modus) throws Exception {
        return new JSONObject().put("recording", new JSONObject().put("mode", modus))
                .put("surveillance", new JSONObject().put("surveillanceEnabled", true));
    }

    private static String ids(JSONArray a) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            sb.append(o.optString("id")).append(':').append(o.optString("stufe")).append(' ');
        }
        return sb.toString().trim();
    }

    @Test
    public void anteilAmGanzenGeraet() throws Exception {
        assertEquals(10.0, Belastung.anteil(proben(5, 80, 8, 0), T), 0.01);     // 80 % eines Kerns von 8
        assertEquals(100.0, Belastung.anteil(proben(5, 900, 8, 0), T), 0.01);
        assertEquals("wenig", Belastung.stufe(7.9));
        assertEquals("mittel", Belastung.stufe(8));
        assertEquals("viel", Belastung.stufe(20));
    }

    @Test
    public void ohneFrischeProbenKeineStufe() throws Exception {
        assertTrue(Double.isNaN(Belastung.anteil(null, T)));
        assertTrue(Double.isNaN(Belastung.anteil(proben(2, 80, 8, 0), T)));
        assertTrue("Proben vom letzten Öffnen", Double.isNaN(Belastung.anteil(proben(20, 80, 8, 300_000L), T)));
        assertTrue("Uhr zurückgestellt", Double.isNaN(Belastung.anteil(proben(20, 80, 8, -300_000L), T)));
        assertTrue(Double.isNaN(Belastung.anteil(proben(9, 80, 0, 0), T)));
        JSONObject b = Belastung.bericht(new JSONArray(), config("NONE"), true, "off", T);
        assertFalse(b.has("stufe"));
        assertFalse(b.has("anteil"));
        assertEquals(2, b.getJSONArray("posten").length());
    }

    @Test
    public void postenJeEinstellung() throws Exception {
        assertEquals("aufnahme:viel waechter:viel", ids(Belastung.posten(config("CONTINUOUS"), true, "off")));
        assertEquals("unfallclip:mittel waechter:viel", ids(Belastung.posten(config("NONE"), true, "off")));
        assertEquals("waechter:viel", ids(Belastung.posten(config("NONE"), false, "off")));
        assertEquals("annaeherung:mittel autoDashcam:mittel waechter:viel",
                ids(Belastung.posten(config("PROXIMITY_GUARD"), true, "smart")));
        assertEquals("", ids(Belastung.posten(null, false, null)));
        JSONObject c = config("DRIVE_MODE").put("blindspot", new JSONObject().put("enabled", true))
                .put("energie", new JSONObject().put("profil", "sparsam"));
        c.getJSONObject("recording").put("nurWaechter", true);
        assertEquals("nurWaechter:wenig totwinkel:mittel waechter:mittel", ids(Belastung.posten(c, true, "smart")));
    }

    @Test
    public void jederPostenHatTexteInAllenSprachen() throws Exception {
        String q = Quelltext.lies(Paths.get("src/main/java/at/greenchili/surfmate/monitor/Belastung.java"));
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("posten\\(\"(\\w+)\"").matcher(q);
        java.util.List<String> ids = new java.util.ArrayList<>();
        while (m.find()) ids.add(m.group(1));
        assertEquals(9, ids.size());
        for (String l : new String[] {"de", "en", "fr", "it", "nl", "es", "pt", "tr", "pl", "hu"}) {
            JSONObject b = new JSONObject(Quelltext.lies(Paths.get("src/main/assets/web/i18n/" + l + ".json")))
                    .getJSONObject("performance").getJSONObject("belastung");
            for (String id : ids) assertFalse(l + " " + id, b.optString("p_" + id).isEmpty());
            for (String s : new String[] {"wenig", "mittel", "viel", "fahren", "parken"}) assertTrue(l, b.has(s));
            assertTrue(l, b.getString("gemessen").contains("{n}"));
        }
    }
}
