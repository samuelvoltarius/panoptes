package at.greenchili.surfmate.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.testutil.Quelltext;

import org.json.JSONObject;
import org.junit.Test;

import java.nio.file.Paths;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 0.1.43.44: {@code /api/ha/v1/zustand} sagt mit {@code positionGrund}, warum {@code position} null ist. Die
 * HA-Integration 0.5.0 zeigt fehlende Position als {@code unknown}; {@code position} selbst bleibt wie bisher.
 */
public class HaPositionGrundTest {

    @Test
    public void grundJeZustand() throws Exception {
        JSONObject pos = new JSONObject().put("lat", 48.0).put("lon", 14.0);
        assertEquals(JSONObject.NULL, HaApiHandler.positionGrund(true, pos, () -> true));
        assertEquals("nicht_angefragt", HaApiHandler.positionGrund(false, JSONObject.NULL, () -> true));
        assertEquals("teilen_aus", HaApiHandler.positionGrund(true, JSONObject.NULL, () -> false));
        assertEquals("keine_position", HaApiHandler.positionGrund(true, JSONObject.NULL, () -> true));
        assertEquals("keine_position", HaApiHandler.positionGrund(true, null, () -> true));
    }

    @Test
    public void freigabeNurGefragtWennNoetig() {
        AtomicInteger n = new AtomicInteger();
        HaApiHandler.positionGrund(false, JSONObject.NULL, () -> { n.incrementAndGet(); return true; });
        HaApiHandler.positionGrund(true, new JSONObject(), () -> { n.incrementAndGet(); return true; });
        assertEquals(0, n.get());
    }

    @Test
    public void zustandErgaenztNurDasFeld() throws Exception {
        String h = Quelltext.lies(Paths.get("src/main/java/at/greenchili/surfmate/server/HaApiHandler.java"));
        assertTrue(h.contains("positionGewuenscht && positionErlaubt() ? position() : JSONObject.NULL"));
        assertTrue(h.contains("z.put(\"position\", pos);"));
        assertTrue(h.contains("z.put(\"positionGrund\", positionGrund(positionGewuenscht, pos, HaApiHandler::positionErlaubt));"));
        assertFalse("keine Umbenennung", h.contains("z.put(\"standort\""));
        java.nio.file.Path d = Paths.get("../docs/API_FUER_HA.md");
        if (!java.nio.file.Files.isRegularFile(d)) d = Paths.get("docs/API_FUER_HA.md");
        String doku = Quelltext.lies(d);
        assertTrue(doku.contains("positionGrund"));
        for (String g : new String[]{"nicht_angefragt", "teilen_aus", "keine_position"}) assertTrue(g, doku.contains(g));
    }
}
