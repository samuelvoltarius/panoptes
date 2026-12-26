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
 * Glossar (panoptes-gemeinsam, Eintrag „kopplung“), Koordinator-Entscheidung 08.12.2026: Der Eintrag heißt
 * „Handy koppeln“, nicht „Handy verbinden“ – „gekoppelt“ = dauerhaft bekannt, „verbunden“ = gerade erreichbar.
 * Die Handy-App 0.6.0 zitiert den Menünamen so.
 */
public class HandyKoppelnNameTest {

    private static String lies(String pfad) throws Exception {
        File f = new File(pfad);
        if (!f.isFile()) f = new File("app/" + pfad);
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    @Test
    public void eintragHeisstHandyKoppelnInFuenfSprachen() throws Exception {
        String[][] erwartet = {
                {"de", "Handy koppeln"}, {"en", "Pair phone"}, {"fr", "Appairer le téléphone"},
                {"it", "Abbina il telefono"}, {"nl", "Telefoon koppelen"},
                {"es", "Vincular móvil"}, {"pt", "Emparelhar telemóvel"},
                {"tr", "Telefonu eşleştir"}, {"pl", "Sparuj telefon"}, {"hu", "Telefon párosítása"}};
        for (String[] e : erwartet) {
            JSONObject d = new JSONObject(lies("src/main/assets/web/i18n/" + e[0] + ".json"));
            assertEquals(e[0], e[1], d.getJSONObject("system").getString("sprung_handy"));
            assertEquals(e[0], e[1], d.getJSONObject("meldungen").getString("handy_verbinden"));
        }
        assertTrue(lies("src/main/assets/web/local/system.html").contains("data-i18n=\"system.sprung_handy\">Handy koppeln<"));
        assertTrue(lies("src/main/res/values-de/strings_einrichtung.xml")
                .contains("<string name=\"einr_extra_handy_titel\">Handy koppeln</string>"));
    }

    @Test
    public void keinMenuenameHandyVerbindenMehr() throws Exception {
        JSONObject de = new JSONObject(lies("src/main/assets/web/i18n/de.json"));
        assertFalse(de.toString().contains("\"Handy verbinden\""));
        assertFalse(lies("src/main/assets/web/shared/einrichtung-web.js").contains("'Handy verbinden'"));
    }
}
