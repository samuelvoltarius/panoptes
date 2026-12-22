package at.greenchili.surfmate.ui;

import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 0.1.43.49: Jeder in den Webseiten fest genannte Text-Schlüssel ({@code data-i18n…="…"}) steht im Katalog (Schutz beim Aufräumen). */
public class WebTextSchluesselVorhandenTest {
    private static final Pattern MARKE = Pattern.compile("data-i18n(?:-[a-z-]+)?=\"([A-Za-z_][\\w.]*\\.[\\w.]*\\w)\"");

    @Test
    public void jederGenannteSchluesselStehtImKatalog() throws Exception {
        File web = new File(new File("app/src").isDirectory() ? "app/src/main/assets/web" : "src/main/assets/web");
        JSONObject de = new JSONObject(lies(new File(web, "i18n/de.json")));
        TreeSet<String> fehlt = new TreeSet<>();
        int n = 0;
        for (String ordner : new String[] { "local", "shared" }) {
            for (File f : new File(web, ordner).listFiles()) {
                if (!f.getName().endsWith(".html") && !f.getName().endsWith(".js")) continue;
                Matcher m = MARKE.matcher(lies(f));
                while (m.find()) {
                    n++;
                    if (!vorhanden(de, m.group(1))) fehlt.add(f.getName() + ": " + m.group(1));
                }
            }
        }
        assertTrue("geprüft: " + n, n > 1000);
        assertTrue("Schlüssel ohne Text: " + fehlt, fehlt.isEmpty());
    }

    private static boolean vorhanden(JSONObject o, String pfad) {
        Object x = o;
        for (String t : pfad.split("\\.")) {
            if (!(x instanceof JSONObject) || !((JSONObject) x).has(t)) return false;
            x = ((JSONObject) x).opt(t);
        }
        return true;
    }

    private static String lies(File f) throws Exception {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }
}
