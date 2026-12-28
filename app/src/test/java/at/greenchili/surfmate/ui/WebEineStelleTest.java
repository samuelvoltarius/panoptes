package at.greenchili.surfmate.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * 0.1.43.49 „eine Stelle“: HTML-Escaping nur über {@code BYD.core._esc} (auch Anführungszeichen), Ruhezeit nur auf der
 * Meldungsseite einstellbar, „Verlauf“ zeigt nur den Verlauf, Lademenü und Fernansichten sind unterscheidbar benannt.
 */
public class WebEineStelleTest {

    private static final String WEB = "src/main/assets/web/";

    private static File datei(String p) {
        File f = new File(p);
        return f.exists() ? f : new File("app/" + p);
    }

    private static String lies(String p) throws Exception {
        return new String(Files.readAllBytes(datei(WEB + p).toPath()), StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    @Test
    public void keinEscapeOhneAnfuehrungszeichen() throws Exception {
        for (String ordner : new String[] {"local", "shared"}) {
            for (File f : datei(WEB + ordner).listFiles()) {
                if (!f.isFile() || !f.getName().matches(".*\\.(html|js)")) continue;
                assertFalse("textContent→innerHTML lässt Anführungszeichen durch: " + f.getName(),
                        lies(ordner + "/" + f.getName()).matches("(?s).*\\b(\\w+)\\.textContent = [^;\\n]*;\\s*return \\1\\.innerHTML;.*"));
            }
        }
        String core = lies("shared/core.js");
        String esc = core.substring(core.indexOf("    _esc(s) {"), core.indexOf("    },", core.indexOf("    _esc(s) {")));
        for (String z : new String[] {"&amp;", "&lt;", "&gt;", "&quot;", "&#39;"}) assertTrue(z, esc.contains("'" + z + "'"));
        assertTrue("& zuerst", esc.indexOf("&amp;") < esc.indexOf("&lt;"));
    }

    @Test
    public void ruhezeitHatEinenNamenUndEineStelle() throws Exception {
        String meldungen = lies("local/meldungen.html"), telegram = lies("local/telegram.html");
        assertTrue(meldungen.contains("<article class=\"gc\" id=\"ruhe\">") && meldungen.contains("ruheMsg"));
        assertTrue(telegram.contains("href=\"meldungen.html#ruhe\" data-i18n=\"tgp.quiet_link\""));
        assertFalse("kein zweites Formular", telegram.contains("type=\"time\"") || telegram.contains("quietHours"));
        for (String sp : new String[] {"de", "en", "fr", "it", "nl", "es", "pt", "tr", "pl", "hu"}) {
            JSONObject i = new JSONObject(lies("i18n/" + sp + ".json"));
            assertEquals(sp, i.getJSONObject("tgp").getString("quiet_title"), i.getJSONObject("meldungen").getString("ruhe_title"));
            assertFalse(sp, i.getJSONObject("tgp").getString("quiet_link").isEmpty());
        }
    }

    @Test
    public void verlaufZeigtNurDenVerlauf() throws Exception {
        String s = lies("local/notifications.html");
        assertTrue(s.contains("if (!__otStart) return t.id === 'log';"));
        assertTrue(s.contains("return t.id !== 'log' && (typeof window.AndroidBridge === 'undefined' || t.id === 'telegram');"));
        // Wege zu den Geräte-Einstellungen nennen den Reiter, sonst landete man im Verlauf
        assertFalse(lies("local/meldungen.html").contains("href=\"notifications.html\""));
        assertTrue(lies("shared/ts-https.js").contains("'/notifications.html#push'"));
        assertTrue(lies("shared/app-tabs.js").contains("if (!leiste) nav.style.display = 'none';"));
    }

    /** 0.1.43.63 (UI-Rundgang): die Reiter-Reihe ist auf allen Seiten eines Bereichs gleich, nichts springt. */
    @Test
    public void reiterReiheBleibtFest() throws Exception {
        String shell = lies("shared/app-shell.js");
        String reihe = shell.substring(shell.indexOf("function buildSubnav("), shell.indexOf("pn-subnav\" aria-label"));
        assertFalse("jeder Teil ist aufgeklappt, nicht nur der offene", reihe.contains("if (p.teil && found.page"));
        String tabs = lies("shared/app-tabs.js");
        assertFalse("Unterpunkte der Seite stehen unter der Reihe, nicht darin", tabs.contains("sub.insertBefore(nav"));
    }

    @Test
    public void menuepunkteSindUnterscheidbar() throws Exception {
        String shell = lies("shared/app-shell.js");
        assertTrue("erst laden, dann einrichten", shell.indexOf("href: 'ladeplan.html'") < shell.indexOf("href: 'wallbox.html'"));
        for (String sp : new String[] {"de", "en", "fr", "it", "nl", "es", "pt", "tr", "pl", "hu"}) {
            JSONObject i = new JSONObject(lies("i18n/" + sp + ".json")), m = i.getJSONObject("shell");
            assertFalse(sp, m.getString("page_fernansicht").equals(m.getString("page_bildschirm")));
            assertEquals(sp, m.getString("page_fernansicht"), i.getJSONObject("fernansicht").getString("titel"));
            assertEquals(sp, m.getString("page_bildschirm"), i.getJSONObject("remote_dev").getString("page_title"));
            assertFalse(sp, m.getString("page_wallbox").equals("Wallbox"));
        }
    }

    /** F2: Ein Tipp ohne Verbindung meldet sich, statt still zu verpuffen. */
    @Test
    public void tiermodusUndCampingMeldenFehlendeVerbindung() throws Exception {
        for (String seite : new String[] {"local/tiermodus.html", "local/camping.html"}) {
            String s = lies(seite);
            int a = s.indexOf("senden: function (url, body)");
            assertTrue(seite, a > 0);
            String senden = s.substring(a, s.indexOf("return self.laden()", a));
            assertTrue(seite + ": abgelehnte Anfrage wird abgefangen", senden.contains("function () { return { ok: false }; })"));
            assertTrue(seite + ": und gemeldet", senden.contains("r.ok === false") && senden.contains("self.toast("));
        }
    }
}
