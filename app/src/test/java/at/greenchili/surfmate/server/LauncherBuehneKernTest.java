package at.greenchili.surfmate.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashSet;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

/**
 * 0.1.43.30 Launcher-Vorlage „Bühne“: Der Kern kennt die Kacheln „buehne“ und „schnellknoepfe“ und lässt die
 * mitgelieferte Vorlage (feine Lage, Szene motiv-15) beim Speichern vollständig durch – nichts fällt weg.
 */
public class LauncherBuehneKernTest {

    private static File datei(String rel) {
        File f = new File(rel);
        return f.exists() ? f : new File("..", rel);
    }

    @Test
    public void vorlageBuehneKommtUnveraendertDurch() throws Exception {
        assertTrue(LauncherLayoutPruefung.KACHELN.contains("buehne"));
        assertTrue(LauncherLayoutPruefung.KACHELN.contains("schnellknoepfe"));
        String text = new String(Files.readAllBytes(datei("panoptes-launcher/src/main/assets/vorlagen/buehne.json").toPath()),
                StandardCharsets.UTF_8);
        JSONObject roh = new JSONObject(text);
        LauncherLayoutPruefung.Ergebnis e = LauncherLayoutPruefung.pruefen(roh,
                new HashSet<>(Arrays.asList("at.greenchili.surfmate", "com.byd.androidauto", "com.byd.carplay.ui")));
        assertNotNull(e);
        assertEquals("nichts bereinigt", 0, e.bereinigt);
        JSONArray seite = e.layout.getJSONArray("seiten").getJSONArray(0);
        assertEquals(4, seite.length());
        assertEquals("buehne", seite.getJSONObject(0).getString("kachel"));
        assertEquals(15, seite.getJSONObject(0).getInt("fh"));
        assertEquals("schnellknoepfe", seite.getJSONObject(1).getString("kachel"));
        assertEquals("motiv-15", e.layout.getString("hintergrund"));
    }
}
