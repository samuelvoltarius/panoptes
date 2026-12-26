package at.greenchili.surfmate.surveillance;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.regex.Pattern;

/** 0.1.43.51 Warnungen: Weg vom Ereignis bis zur Meldung, Registry, Texte. */
public class WarnungenVerdrahtungTest {

    private static final String J = "src/main/java/at/greenchili/surfmate/";
    private static final String[] SPRACHEN = {"de", "en", "fr", "it", "nl", "es", "pt", "tr", "pl", "hu"};

    private static String lies(String rel) throws Exception {
        return new String(Files.readAllBytes(Paths.get(rel)), StandardCharsets.UTF_8);
    }

    @Test
    public void ereignisseSindAngeschlossen() throws Exception {
        String d = lies(J + "daemon/CameraDaemon.java");
        for (String s : new String[] {"Warnungen.beiAccAus(", "Warnungen.beiAccAn(", "Warnungen.schloss("}) {
            assertTrue(s, d.contains(s));
        }
        assertTrue(lies(J + "notifications/DoorEventNotifier.java").contains("TuerMerker.merke("));
        assertTrue(lies(J + "byd/BydDataCollectorLadeSteuerung.java").contains("Warnungen.schloss(locked, \"poll\")"));
        assertTrue(lies(J + "surveillance/SurveillanceEngineGpu.java").contains("StossMeldung.pruefe("));
        assertTrue(lies(J + "surveillance/ShockMonitor.java").contains("Warnungen.lage("));
        assertTrue(lies(J + "monitor/GpsMonitor.java").contains("Warnungen.standort(fixElapsedMs"));
        String m = lies("src/main/AndroidManifest.xml");
        int i = m.indexOf(".receiver.HandyBluetoothReceiver");
        assertTrue(i > 0);
        assertTrue("nur mit DUMP erreichbar", m.substring(i, m.indexOf("</receiver>", i)).contains("android.permission.DUMP"));
    }

    @Test
    public void warnungenLoesenNieEtwasAmAutoAus() throws Exception {
        for (String f : new String[] {"Warnungen", "StossMeldung", "OffenGelassen", "Aufgesperrt", "Fremdfahrt",
                "Abschleppen"}) {
            String s = lies(J + "surveillance/" + f + ".java");
            assertFalse(f, Pattern.compile("WakeLock|\\.(lock|unlock|sendCommand|execute|openWindow|flash)\\(").matcher(s).find());
            assertFalse(f, Pattern.compile("(?<![A-Za-z])(lat|lon|getLatitude|getLongitude)(?![A-Za-z])").matcher(s).find());
        }
    }

    private static JSONObject mitId(JSONArray a, String id) throws Exception {
        for (int i = 0; i < a.length(); i++) if (id.equals(a.getJSONObject(i).getString("id"))) return a.getJSONObject(i);
        return null;
    }

    @Test
    public void kategorienKommenAuchInDerRuhezeitUndSindAbschaltbar() throws Exception {
        JSONObject reg = new JSONObject(lies("src/main/assets/notifications-categories.json"));
        String themen = reg.getJSONArray("themen").toString();
        for (String k : new String[] {StossMeldung.KATEGORIE, Warnungen.KAT_AUFGESPERRT, Warnungen.KAT_OFFEN,
                Warnungen.KAT_FREMDFAHRT, Warnungen.KAT_ABSCHLEPPEN}) {
            JSONObject c = mitId(reg.getJSONArray("categories"), k);
            assertNotNull(k, c);
            assertTrue(k, c.getBoolean("bypassQuietHours"));
            assertTrue(k + " auf der Meldungs-Seite", themen.contains("\"" + k + "\""));
        }
    }

    @Test
    public void texteInAllenSprachenOhneApostrophFalle() throws Exception {
        for (String l : SPRACHEN) {
            JSONObject s = new JSONObject(lies("src/main/assets/server-i18n/" + l + ".json"));
            JSONObject n = s.getJSONObject("notifications");
            for (String k : new String[] {"stoss_titel", "stoss_text", "stoss_ohne_video", "stoss_person", "stoss_mehr",
                    "aufgesperrt_titel", "aufgesperrt_text", "offen_titel", "offen_text", OffenGelassen.SCHLOSS,
                    OffenGelassen.TUER, OffenGelassen.KOFFERRAUM, OffenGelassen.FENSTER, "fremdfahrt_titel", "fremdfahrt_text",
                    "abschlepp_titel", "abschlepp_angehoben", "abschlepp_bewegt", "abschlepp_weiter"}) {
                String t = n.optString(k, "");
                assertTrue(l + ":" + k, t.length() > 0);
                assertFalse(l + ":" + k + " Apostroph bricht MessageFormat", t.contains("'"));
            }
            for (String k : new String[] {"stoss_titel", "stoss_mehr", "aufgesperrt_text", "offen_text", "fremdfahrt_text",
                    "abschlepp_angehoben", "abschlepp_bewegt", "abschlepp_weiter"}) {
                assertTrue(l + ":" + k, n.getString(k).contains("{0}"));
            }
            assertTrue(l, n.getString("offen_text").contains("{1}"));
            JSONObject t = s.getJSONObject("telegram").getJSONObject("fremdfahrt");
            for (String k : new String[] {"knopf", "danke", "fehler"}) assertTrue(l + ":" + k, t.optString(k).length() > 0);
        }
    }
}
