package at.greenchili.surfmate.automation;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 0.1.43.51 Feste Regel-Vorlagen auf der Regel-Seite. */
public class RegelVorlagenTest {

    private static final String[] SPRACHEN = {"de", "en", "fr", "it", "nl", "es", "pt", "tr", "pl", "hu"};

    private static String lies(String rel) throws Exception {
        return new String(Files.readAllBytes(Paths.get(rel)), StandardCharsets.UTF_8);
    }

    /** Die Vorlagen müssen genau so gültig sein wie eine selbst gebaute Regel. */
    @Test
    public void regelVorlagenSindGueltig() throws Exception {
        String js = lies("src/main/assets/web/shared/regel-vorlagen.js");
        String html = lies("src/main/assets/web/local/automations.html");
        Matcher m = Pattern.compile("(\\w+): \\{ type: '(\\w+)', value: '(\\w+)', name: '([^']+)', text: '([^']+)' \\}").matcher(js);
        int n = 0;
        while (m.find()) {
            if (n++ == 0) assertEquals("zuerst „Aufgesperrt“", "aufgesperrt", m.group(1));
            JSONObject r = new JSONObject().put("name", m.group(4)).put("delay", 0).put("disabled", false)
                    .put("triggers", new JSONArray().put(new JSONObject().put("type", m.group(2)).put("variables", new JSONObject())))
                    .put("conditions", new JSONArray().put(new JSONObject().put("type", m.group(2))
                            .put("variables", new JSONObject()).put("comparator", "eq").put("value", m.group(3))))
                    .put("actions", new JSONArray().put(new JSONObject().put("type", "notification")
                            .put("variables", new JSONObject().put("message", m.group(5)))));
            assertNotNull(m.group(1), Automation.fromJson(r));
            assertTrue(html.contains("RegelVorlagen.oeffnen('" + m.group(1) + "')"));
            for (String l : SPRACHEN) {
                JSONObject a = new JSONObject(lies("src/main/assets/web/i18n/" + l + ".json")).getJSONObject("automation");
                assertTrue(l, a.optString("vorlage_" + m.group(1)).length() > 0);
                String t = a.optString("vorlage_" + m.group(1) + "_text");
                assertTrue(l, t.length() > 0 && t.length() <= 150);
            }
        }
        assertEquals(3, n);
    }
}
