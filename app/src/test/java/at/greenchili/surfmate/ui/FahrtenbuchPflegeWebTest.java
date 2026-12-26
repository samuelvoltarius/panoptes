package at.greenchili.surfmate.ui;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.testutil.Quelltext;

import org.json.JSONObject;
import org.junit.Test;

import java.nio.file.Paths;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 0.1.43.51: Oberflächen zu Fahrtenbuch mit Zweck, Trip 1/2 und Pflege: eingebunden, übersetzt, Freitext nur als Text. */
public class FahrtenbuchPflegeWebTest {

    private static String lies(String rel) throws Exception {
        return Quelltext.lies(Paths.get("src/main/assets/web/" + rel)).replace("\r\n", "\n");
    }

    private static void texteDa(String js, String gruppe) throws Exception {
        String s = lies("shared/" + js);
        assertFalse("kein innerHTML mit Nutzertext", s.contains("innerHTML") || s.contains("insertAdjacentHTML"));
        Matcher m = Pattern.compile("[^A-Za-z.]t\\('([a-z0-9_.]+)', (?:null|\\{)").matcher(s);
        int n = 0;
        while (m.find()) {
            n++;
            for (String l : new String[]{"de", "en", "fr", "it", "nl", "es", "pt", "tr", "pl", "hu"}) {
                Object o = new JSONObject(lies("i18n/" + l + ".json")).getJSONObject(gruppe);
                for (String k : m.group(1).split("\\.")) o = ((JSONObject) o).opt(k);
                assertTrue(l + ": " + gruppe + "." + m.group(1), o instanceof String && !((String) o).isEmpty());
            }
        }
        assertTrue("Texte gefunden: " + n, n > 5);
    }

    @Test
    public void jahresrueckblickImBericht() throws Exception {
        String html = lies("local/bericht.html");
        assertTrue(html.contains("id=\"mbArtJahr\"") && html.contains("/api/bericht/jahr"));
        for (String l : new String[]{"de", "en", "fr", "it", "nl", "es", "pt", "tr", "pl", "hu"}) {
            JSONObject r = new JSONObject(lies("i18n/" + l + ".json")).getJSONObject("report");
            for (String k : new String[]{"month", "year", "year_title", "year_so_far", "longest_trip", "longest_day",
                    "not_recorded", "last_year", "per_month"}) {
                assertFalse(l + "." + k, r.optString(k, "").isEmpty());
            }
        }
    }

    @Test
    public void tripZaehlerKarte() throws Exception {
        texteDa("trip-zaehler.js", "trip_zaehler");
        assertTrue(lies("local/trips.html").contains("TripZaehler.karte("));
    }

    @Test
    public void pflegeReiter() throws Exception {
        texteDa("pflege.js", "pflege");
        String html = lies("local/trips.html");
        assertTrue(html.contains("id: 'pflege'") && html.contains("data-tab=\"pflege\"") && html.contains("Pflege.karte("));
        assertTrue(html.indexOf("id: 'trips'") < html.indexOf("id: 'pflege'"));   // erster Reiter bleibt „Fahrten“
    }

    @Test
    public void fahrtenbuchMitZweck() throws Exception {
        texteDa("fahrtenbuch-zweck.js", "fahrtenbuch_zweck");
        String html = lies("local/trips.html");
        int a = html.indexOf("fahrtenbuch-zweck.js?v=");
        assertTrue(a > 0 && a < html.indexOf("trips.js?v="));
        String js = lies("shared/trips.js");
        assertTrue(js.contains("FahrtenbuchZweck.zeigen(trip") && js.contains("FahrtenbuchZweck.leeren()"));
        // kein Versprechen, das Panoptes nicht halten kann
        for (String l : new String[]{"de", "en", "fr", "it", "nl", "es", "pt", "tr", "pl", "hu"}) {
            for (String d : new String[]{"i18n/", "../server-i18n/"}) {
                assertFalse(l, lies(d + l + ".json").toLowerCase(java.util.Locale.ROOT).contains("finanzamtssicher"));
            }
        }
    }
}
