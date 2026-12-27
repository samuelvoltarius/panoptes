package at.greenchili.surfmate.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;
import java.util.TreeMap;

/**
 * 0.1.43.7 (Paket E, E2E_01436b H1): Nach einem Update zeigte die erste Seite noch die Dateien des alten Kerns, bis zum
 * ersten Seitenwechsel. Der Kern meldet seine ?v=-Zähler; app-shell.js vergleicht und lädt einmal neu, mit Schleifenschutz,
 * ohne eigenes Abfragen im Takt.
 */
public class WebStandTest {
    private static final String WEB = "src/main/assets/web/";

    @Test
    public void zaehlerAusDenAusgeliefertenSeiten() {
        Map<String, String> z = WebStand.auslesen(new File(basis(), WEB));
        assertEquals("pn58", z.get("app-shell.js"));   // UI-Rundgang: pn57 = Reiter „Assistent“, Display in „Einfach“; 0.1.43.56: pn56 = Hinweis „nur im Stand“ fürs Haupt-Handy; 0.1.43.55: pn55 = lädt werkstatt.js; 0.1.43.52: pn54 = verborgene Seite launcher-fahrt.html; 0.1.43.49: pn53 = Testseite 3D entfernt; 0.1.43.47: pn52 = Menünamen; 0.1.43.39: pn51 = Glossar-Texte (Problem oder Wunsch melden); Rundgang 08.12.2026: pn50 = Fenstertitel wie Menü, keine doppelte Überschrift (U-6/U-13); pn49 = 0.1.43.37 (Rundgang 08.12.2026): Lesbarkeit für Ältere, pn47 = 0.1.43.36: Fern-Vollzugriff einfach (Knopf „Vollzugriff holen“); 0.1.43.35: Web-Feinschliff (Hinweis „Nur mit vollem Login“) + lädt fernvoll.js (pn44 = Fernansicht ganzes Display im Menü)
        assertEquals("0.1.43.8 H3: @import aus styles.css", "pn16", z.get("app-shell.css"));   // 0.1.43.53: pn14 = Luftbild-Knopf; pn13 = Rundgang 08.12.2026: vorher pn12
        assertEquals("18", z.get("theme.js"));   // UI-Rundgang: 17 = ohne schwebenden Hell/Dunkel-Knopf; 0.1.43.49: 16 = lädt stil-launcher.css v3; Rundgang 08.12.2026: vorher 14
        assertEquals("aus theme.js geladen", "3", z.get("stil-launcher.css"));   // 0.1.43.49: 3 = Signalfarben aus farben.json; Rundgang 08.12.2026: vorher 1
        assertTrue("alle geteilten Dateien: " + z.size(), z.size() > 80);
        String k = WebStand.kennung(z);
        assertTrue(k, k.matches("[0-9a-f]{12}"));
        assertEquals("gleiche Liste, gleiche Kennung", k, WebStand.kennung(new TreeMap<>(z)));
        Map<String, String> neu = new TreeMap<>(z);
        neu.put("app-shell.js", "pn42");
        assertNotEquals("neuer Zähler, neue Kennung", k, WebStand.kennung(neu));
    }

    @Test
    public void mehrdeutigeZaehlerBleibenDraussen() throws Exception {
        File d = Files.createTempDirectory("webstand").toFile();
        File local = new File(d, "local"), shared = new File(d, "shared");
        assertTrue(local.mkdirs() && shared.mkdirs());
        Files.write(new File(local, "a.html").toPath(), "<script src=\"../shared/x.js?v=3\"></script><link href=\"../shared/y.css?v=pn2\">".getBytes(StandardCharsets.UTF_8));
        Files.write(new File(local, "b.html").toPath(), "<script src=\"../shared/x.js?v=4\"></script>".getBytes(StandardCharsets.UTF_8));
        Files.write(new File(shared, "z.js").toPath(), "var C = 'z.css?v=7';".getBytes(StandardCharsets.UTF_8));
        Map<String, String> z = WebStand.auslesen(d);
        assertNull("x.js hat zwei Zähler", z.get("x.js"));
        assertEquals("pn2", z.get("y.css"));
        assertEquals("7", z.get("z.css"));
        assertTrue("leeres Verzeichnis: leere Liste", WebStand.auslesen(new File(d, "fehlt")).isEmpty());
    }

    @Test
    public void kernMeldetKennungUndListe() throws Exception {
        String sys = lies("src/main/java/at/greenchili/surfmate/server/SystemApiHandler.java");
        assertTrue(sys.contains("path.equals(\"/api/system/webstand\") && method.equals(\"GET\")"));
        assertTrue("Profil beim Laden jeder Seite", sys.contains("res.put(\"webStand\", WebStand.kennung());"));
        String ein = lies("src/main/java/at/greenchili/surfmate/server/EinstellungenApiHandler.java");
        assertTrue("Auto-Display: im vorhandenen 8-s-Abgleich", ein.contains("stand.put(\"webStand\", WebStand.kennung());"));
    }

    @Test
    public void seiteLaedtEinmalNeuOhneEigenesAbfragen() throws Exception {
        String s = lies(WEB + "shared/app-shell.js");
        int a = s.indexOf("// 0.1.43.7 (Paket E, E2E_01436b H1)"), b = s.indexOf("    var anzeigeTaktId = null;");
        assertTrue(a > 0 && b > a);
        String teil = s.substring(a, b);
        for (String verboten : new String[] { "=>", "let ", "const ", "`", "class ", "setInterval", "setTimeout" }) {
            assertFalse("ES5, kein eigener Takt: " + verboten, teil.contains(verboten));
        }
        assertTrue("Schleifenschutz: je Kennung höchstens einmal",
                teil.contains("for (var i = 0; i < ks.length; i++) if (ks[i] === kennung) return false;"));
        assertTrue("0.1.43.8 H2: Wechsel in der 60-s-Sperre wird beim nächsten Abgleich nachgeholt",
                teil.contains("if (alt && jetzt - (alt.t || 0) < 60000) { standGeprueft = null; return false; }"));
        assertTrue("Liste der neu geladenen Kennungen bleibt kurz", teil.contains("if (ks.length > 8) ks = ks.slice(ks.length - 8);"));
        assertTrue("ohne sessionStorage kein Neuladen", teil.contains("} catch (e) { return false; }"));
        assertTrue("Eingaben gehen nicht verloren", teil.contains("if (tag === 'TEXTAREA' || tag === 'SELECT') return true;"));
        assertTrue("0.1.43.8 H1: Checkbox/Radio/Knopf halten nicht auf",
                teil.contains("var STAND_KEIN_TEXT = { checkbox: 1, radio: 1, button: 1, submit: 1, reset: 1,"));
        assertTrue("0.1.43.8 H3: @import-Verweise der Seite zählen mit", teil.contains("if (regeln[i].type !== 3) continue;   // CSSImportRule"));
        assertEquals("genau ein Neuladen-Aufruf", 1, teil.split("location\\.reload\\(\\)", -1).length - 1);
        assertTrue("Liste nur bei neuer Kennung", teil.contains("if (kennung && kennung === standGeprueft) return;"));
        assertTrue(s.contains("if (d.webStand) standPruefen(d.webStand);"));
        assertTrue(s.contains("if (p.webStand) standPruefen(p.webStand);"));
        assertTrue("kein ?v= in Kommentaren (sonst zwei Zähler)", !teil.contains("?v=13") && !teil.contains("?v=pn37"));
    }

    private static File basis() {
        return new File("src/main").isDirectory() ? new File(".") : new File("app");
    }

    private static String lies(String rel) throws Exception {
        return new String(Files.readAllBytes(new File(basis(), rel).toPath()), StandardCharsets.UTF_8);
    }
}
