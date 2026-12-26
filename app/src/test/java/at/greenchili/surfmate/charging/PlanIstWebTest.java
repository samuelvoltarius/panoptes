package at.greenchili.surfmate.charging;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.testutil.Quelltext;

import org.json.JSONObject;
import org.junit.Test;

import java.nio.file.Paths;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 0.1.43.44: Karte „Geplant gegen tatsächlich“ auf charging.html (nur mit planIst).
 */
public class PlanIstWebTest {

    private static final String WEB = "src/main/assets/web/";
    private static final String[] SPRACHEN = {"de", "en", "fr", "it", "nl", "es", "pt", "tr", "pl", "hu"};

    @Test
    public void ladeseiteHatKarteUndSkript() throws Exception {
        String html = Quelltext.lies(Paths.get(WEB + "local/charging.html"));
        assertTrue(html.contains("id=\"detailPlanIst\" style=\"display:none;\""));
        assertTrue(html.contains("<script src=\"../shared/plan-ist.js?v="));
        String js = Quelltext.lies(Paths.get(WEB + "shared/charging.js"));
        assertTrue(js.contains("if (window.PanoptesPlanIst) PanoptesPlanIst.detail(document.getElementById('detailPlanIst'), s);"));
        String p = Quelltext.lies(Paths.get(WEB + "shared/plan-ist.js"));
        assertTrue("unsichtbar ohne Zuordnung", p.contains("if (!p || s.inProgress || !p.geplant) { box.style.display = 'none'; return; }"));
        assertFalse("keine Koordinaten in der Anzeige", p.contains(".lat") || p.contains(".lng") || p.contains(".lon"));
    }

    @Test
    public void texteInFuenfSprachenUndDeutschWieRueckfall() throws Exception {
        String js = Quelltext.lies(Paths.get(WEB + "shared/plan-ist.js"));
        Matcher m = Pattern.compile("(?m)^\\s+(\\w+): '([^']*)',?$").matcher(js.substring(js.indexOf("var DE = {"), js.indexOf("};")));
        int n = 0;
        JSONObject de = new JSONObject(Quelltext.lies(Paths.get(WEB + "i18n/de.json"))).getJSONObject("laden").getJSONObject("planist");
        while (m.find()) {
            assertEquals(m.group(1), de.getString(m.group(1)), m.group(2));
            n++;
        }
        assertEquals(5, n);
        for (String l : SPRACHEN) {
            JSONObject t = new JSONObject(Quelltext.lies(Paths.get(WEB + "i18n/" + l + ".json"))).getJSONObject("laden").getJSONObject("planist");
            assertEquals(l, de.length(), t.length());
            for (String k : new String[]{"titel", "geplant", "ist", "per_id", "per_naehe"}) assertFalse(l + "." + k, t.getString(k).isEmpty());
            assertTrue(l, t.getString("per_naehe").contains("{m}") && t.getString("per_naehe").contains("{nr}"));
            assertTrue(l, t.getString("per_id").contains("{nr}"));
        }
    }
}
