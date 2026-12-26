package at.greenchili.surfmate.wallbox;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.testutil.Quelltext;

import org.json.JSONObject;
import org.junit.Test;

import java.nio.file.Paths;

/** 0.1.43.44: Wallbox-Texte nennen EV-Cockpit ab 1.29.0 und HA-Integration ab 0.5.0 statt „mit den nächsten Updates“. */
public class WallboxTeilenTexteTest {

    private static final String WEB = "src/main/assets/web/";
    private static final String[] SPRACHEN = {"de", "en", "fr", "it", "nl", "es", "pt", "tr", "pl", "hu"};

    @Test
    public void wallboxTexteNennenCockpitUndHaVersionen() throws Exception {
        for (String l : SPRACHEN) {
            JSONObject w = new JSONObject(Quelltext.lies(Paths.get(WEB + "i18n/" + l + ".json"))).getJSONObject("wallbox");
            for (String k : new String[]{"teilen_lead", "teilen_an"}) {
                String t = w.getString(k);
                assertTrue(l + "." + k, t.contains("1.29.0") && t.contains("0.5.0"));
            }
        }
        String de = new JSONObject(Quelltext.lies(Paths.get(WEB + "i18n/de.json"))).getJSONObject("wallbox").getString("teilen_lead");
        assertTrue(de.contains("ab Werk aus"));
        String html = Quelltext.lies(Paths.get(WEB + "local/wallbox.html"));
        assertFalse(html.contains("nächsten Updates"));
        assertTrue("Rückfalltext = de.json", html.contains(">" + de + "<"));
    }
}
