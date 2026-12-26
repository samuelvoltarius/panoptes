package at.greenchili.surfmate.rueckmeldung;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * V-8 (0.1.43.39) „Problem oder Wunsch melden“: dasselbe Ziel wie das Formular auf byd.serveone.at
 * ({@code POST /api/wunsch}, App „panoptes“), nur Text und App, keine Kennung; Titel laut Glossar.
 */
public class WunschMeldenTest {

    static File wurzel() {
        File d = new File("").getAbsoluteFile();
        return new File(d, "app/src/main").isDirectory() ? d : d.getParentFile();
    }

    static String lies(String pfad) throws Exception {
        return new String(Files.readAllBytes(new File(wurzel(), pfad).toPath()), StandardCharsets.UTF_8);
    }

    @Test
    public void zielWieWebsite() throws Exception {
        assertEquals("https://byd.serveone.at/api/wunsch", WunschMelden.URL);
        JSONObject k = WunschMelden.koerper("  Bitte mehr Ladesäulen\r\nanzeigen ");
        assertEquals(2, k.length());
        assertEquals("panoptes", k.getString("app"));
        assertEquals("Bitte mehr Ladesäulen\nanzeigen", k.getString("text"));
    }

    @Test
    public void ergebnisse() {
        final String[] gesendet = new String[2];
        assertEquals("gesendet", WunschMelden.senden("Idee", (url, json) -> {
            gesendet[0] = url;
            gesendet[1] = json;
            return new FehlerMelden.Antwort(200, "{\"ok\":true}");
        }));
        assertEquals(WunschMelden.URL, gesendet[0]);
        assertFalse("keine Kennung", gesendet[1].contains("geraet") || gesendet[1].contains("vin") || gesendet[1].contains("auto"));
        assertEquals("zuviel", WunschMelden.senden("Idee", (u, j) -> new FehlerMelden.Antwort(429, "")));
        assertEquals("fehler", WunschMelden.senden("Idee", (u, j) -> new FehlerMelden.Antwort(500, "")));
        assertEquals("kein_netz", WunschMelden.senden("Idee", (u, j) -> { throw new java.io.IOException("weg"); }));
        assertEquals("leer", WunschMelden.senden("   ", (u, j) -> { throw new AssertionError("darf nicht senden"); }));
        assertEquals("leer", WunschMelden.senden(new String(new char[FehlerMelden.TEXT_MAX + 1]).replace('\0', 'x'),
                (u, j) -> { throw new AssertionError("darf nicht senden"); }));
    }

    @Test
    public void verdrahtung() throws Exception {
        String api = lies("app/src/main/java/at/greenchili/surfmate/server/RueckmeldungApiHandler.java");
        assertTrue(api.contains("/api/rueckmeldung/wunsch"));
        assertTrue(api.contains("WunschMelden.senden("));
        String seite = lies("app/src/main/assets/web/local/fehler-melden.html");
        assertTrue(seite.contains("id=\"wmText\""));
        assertTrue(seite.contains("../shared/wunsch-melden.js"));
        String js = lies("app/src/main/assets/web/shared/wunsch-melden.js");
        assertTrue(js.contains("/api/rueckmeldung/wunsch"));
        String de = lies("app/src/main/assets/web/i18n/de.json");
        assertTrue(new JSONObject(de).getJSONObject("shell").getString("page_fehler").equals("Problem oder Wunsch melden"));
        for (String l : new String[]{"de", "en", "fr", "it", "nl", "es", "pt", "tr", "pl", "hu"}) {
            JSONObject r = new JSONObject(lies("app/src/main/assets/web/i18n/" + l + ".json")).getJSONObject("rueckmeldung");
            for (String k : new String[]{"wunsch_frage", "wunsch_senden", "wunsch_danke", "wunsch_leer", "wunsch_zuviel",
                    "wunsch_kein_netz", "wunsch_fehler", "problem_titel"}) {
                assertTrue(l + ":" + k, r.has(k));
            }
        }
    }
}
