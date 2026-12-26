package at.greenchili.surfmate.reichweite;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.text.MessageFormat;

/** 0.1.43.41 Rundgang V-9b: „Reicht nicht – neue Route?“ einmal je Route aufs Handy. */
public class ReichtNichtMeldungTest {

    private static final RangeWatch.Stufe RN = RangeWatch.Stufe.REICHT_NICHT;

    private static String lies(String rel) throws Exception {
        return new String(Files.readAllBytes(Paths.get(rel)), StandardCharsets.UTF_8);
    }

    @Test
    public void erstNachEinerMinuteStabil() {
        ReichtNichtMeldung m = new ReichtNichtMeldung();
        assertFalse(m.pruefe(0, "r1", RN));
        assertFalse(m.pruefe(30_000, "r1", RN));
        assertFalse("Flackern setzt zurück", m.pruefe(40_000, "r1", RangeWatch.Stufe.KNAPP));
        assertFalse(m.pruefe(50_000, "r1", RN));
        assertFalse(m.pruefe(100_000, "r1", RN));
        assertTrue(m.pruefe(110_000, "r1", RN));
    }

    @Test
    public void einmalJeRouteUndErstWiederNachPauseUndOkDazwischen() {
        ReichtNichtMeldung m = new ReichtNichtMeldung();
        m.pruefe(0, "r1", RN);
        assertTrue(m.pruefe(60_000, "r1", RN));
        for (long t = 70_000; t < 3_000_000; t += 10_000) assertFalse("ohne Erholung nie wieder", m.pruefe(t, "r1", RN));
        m.pruefe(3_000_000, "r1", RangeWatch.Stufe.PASST);
        m.pruefe(3_010_000, "r1", RN);
        assertTrue("nach Erholung und Pause wieder", m.pruefe(3_070_000, "r1", RN));
        // erholt, aber Pause noch nicht vorbei
        m.pruefe(3_100_000, "r1", RangeWatch.Stufe.PASST);
        m.pruefe(3_110_000, "r1", RN);
        assertFalse(m.pruefe(3_200_000, "r1", RN));
    }

    @Test
    public void neueRouteSetztZurueck() {
        ReichtNichtMeldung m = new ReichtNichtMeldung();
        m.pruefe(0, "r1", RN);
        assertTrue(m.pruefe(60_000, "r1", RN));
        assertFalse(m.pruefe(70_000, "r2", RN));
        assertTrue(m.pruefe(130_000, "r2", RN));
        m.zuruecksetzen();
        assertFalse(m.pruefe(140_000, "r2", RN));
    }

    private static final ReichtNichtMeldung.Texte DE = (k, f, a) -> a == null || a.length == 0 ? f : MessageFormat.format(f, a);

    @Test
    public void textOhneOrtMitProzentUndVorschlag() {
        String[] t = ReichtNichtMeldung.text(DE, "Ladepark Mitte", 3.6, true);
        assertEquals("Reicht nicht – neue Route?", t[0]);
        assertTrue(t[1], t[1].contains("Ladepark Mitte") && t[1].contains("4 %") && t[1].contains("übernehmen"));
        String[] o = ReichtNichtMeldung.text(DE, "", Double.NaN, false);
        assertTrue(o[1], o[1].contains("dein Ziel") && o[1].contains("neu planen"));
    }

    @Test
    public void verdrahtetUeberDenVorhandenenPushWeg() throws Exception {
        String d = lies("src/main/java/at/greenchili/surfmate/reichweite/RangeWatchDienst.java");
        int i = d.indexOf("private void handyMelden(");
        assertTrue(i > 0);
        String block = d.substring(i, d.indexOf("private void planHolen(", i));
        assertTrue(block.contains("NotificationBus.get().publish("));
        assertTrue("INFO: Telegram doppelt nicht", block.contains("Severity.INFO"));
        assertFalse("nie eine Position", java.util.regex.Pattern.compile("(?<![A-Za-z])(lat|lon|getLatitude|getLongitude)(?![A-Za-z])").matcher(block).find());
        assertTrue("nach dem Band gerufen", d.contains("handyMelden(now, l, vs);"));
        assertTrue("Fahrt vorbei setzt zurück", d.contains("reichtNicht.zuruecksetzen();"));

        JSONObject reg = new JSONObject(lies("src/main/assets/notifications-categories.json"));
        JSONArray cats = reg.getJSONArray("categories");
        boolean kat = false;
        for (int k = 0; k < cats.length(); k++) kat |= ReichtNichtMeldung.KATEGORIE.equals(cats.getJSONObject(k).getString("id"));
        assertTrue("Kategorie eingetragen", kat);
        JSONArray themen = reg.getJSONArray("themen");
        boolean thema = false;
        for (int k = 0; k < themen.length(); k++) {
            JSONObject t = themen.getJSONObject(k);
            if ("reicht_nicht".equals(t.getString("id"))) thema = t.getJSONArray("push").toString().contains(ReichtNichtMeldung.KATEGORIE);
        }
        assertTrue("abschaltbar auf der Meldungs-Seite", thema);
        for (String l : new String[] {"de", "en", "fr", "it", "nl", "es", "pt", "tr", "pl", "hu"}) {
            JSONObject n = new JSONObject(lies("src/main/assets/server-i18n/" + l + ".json")).getJSONObject("notifications");
            for (String k : new String[] {"reicht_nicht_titel", "reicht_nicht_ziel", "reicht_nicht_text", "reicht_nicht_text_ohne",
                    "reicht_nicht_vorschlag", "reicht_nicht_neu"}) {
                assertTrue(l + ":" + k, n.optString(k, "").length() > 0);
            }
            assertTrue(l, n.getString("reicht_nicht_text").contains("{0}") && n.getString("reicht_nicht_text").contains("{1}"));
            assertFalse(l + ": Apostroph bricht MessageFormat", n.getString("reicht_nicht_text").contains("'"));
        }
    }
}
