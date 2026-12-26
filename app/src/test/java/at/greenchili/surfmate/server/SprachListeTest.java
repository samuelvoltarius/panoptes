package at.greenchili.surfmate.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.onboarding.schritte.Texte;
import at.greenchili.surfmate.sprache.SprachBefehle;
import at.greenchili.surfmate.testutil.Quelltext;

import org.json.JSONObject;
import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 0.1.43.55: Die Sprachliste steht an mehreren Stellen; sie müssen gleich sein, sonst fehlt eine Sprache still an einer davon. */
public class SprachListeTest {

    private static final List<String> ALLE = Arrays.asList("de", "en", "fr", "it", "nl", "es", "pt");

    private static String lies(String p) throws Exception { return Quelltext.lies(Paths.get(p)); }

    private static TreeSet<String> finde(String muster, String text) {
        TreeSet<String> s = new TreeSet<>();
        Matcher m = Pattern.compile(muster).matcher(text);
        while (m.find()) s.add(m.group(1));
        return s;
    }

    @Test
    public void ueberallDieselbenSiebenSprachen() throws Exception {
        TreeSet<String> soll = new TreeSet<>(ALLE);
        assertEquals(soll, new TreeSet<>(LocaleManager.SUPPORTED));
        assertEquals(soll, new TreeSet<>(Texte.Companion.getSPRACHEN()));
        assertEquals(soll, new TreeSet<>(SprachBefehle.SPRACHEN));
        assertEquals(soll, finde("android:name=\"([a-z]{2})\"", lies("src/main/res/xml/locales_config.xml")));
        String gradle = lies("build.gradle.kts");
        int i = gradle.indexOf("localeFilters");
        assertTrue(i > 0);
        assertEquals(soll, finde("\"([a-z]{2})\"", gradle.substring(i, gradle.indexOf(")", i))));
        for (String l : ALLE) {
            assertTrue(l, Files.exists(Paths.get("src/main/assets/web/i18n/" + l + ".json")));
            assertTrue(l, Files.exists(Paths.get("src/main/assets/server-i18n/" + l + ".json")));
        }
    }

    /** Hinweis „maschinell übersetzt“: App und Web kennzeichnen genau dieselben Sprachen, der Text dazu ist überall da. */
    @Test
    public void maschinellUebersetztIstGekennzeichnet() throws Exception {
        assertEquals(Arrays.asList("es", "pt"), LocaleManager.MASCHINELL);
        String core = lies("src/main/assets/web/shared/core.js");
        Matcher m = Pattern.compile("MASCHINELL = \\{([^}]*)\\}").matcher(core);
        assertTrue(m.find());
        assertEquals(new TreeSet<>(LocaleManager.MASCHINELL), finde("'([a-z]{2})'\\s*:", m.group(1)));
        assertTrue(core.contains("istMaschinell: function (lang)"));
        assertTrue(lies("src/main/assets/web/shared/lang-picker.js").contains("istMaschinell("));
        List<String> texte = new ArrayList<>();
        for (String l : ALLE) {
            String web = new JSONObject(lies("src/main/assets/web/i18n/" + l + ".json")).getJSONObject("common").getString("machine_translated");
            String xml = lies("src/main/res/" + ("en".equals(l) ? "values" : "values-" + l) + "/strings.xml");
            assertTrue(l, xml.contains("<string name=\"language_machine_translated\">" + web + "</string>"));
            texte.add(web);
        }
        assertEquals("jede Sprache eigener Text", 7, new TreeSet<>(texte).size());
    }

    /** Bestehende Wahl bleibt; es/pt kommen nur bei „Auto“ über die Systemsprache, auch mit Region. */
    @Test
    public void rueckfall() {
        assertEquals("es", LocaleManager.resolve("es-MX"));
        assertEquals("pt", LocaleManager.resolve("pt-BR"));
        assertEquals("nl", LocaleManager.resolve("nl"));
    }
}
