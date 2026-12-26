package at.greenchili.surfmate.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Clips verbinden (0.1.43.55): nur Aufnahme-Nummern, keine Namen oder Pfade. */
public class ClipsVerbindenApiTest {

    private static final String ID = "0123456789abcdef0123456789abcdef";

    @Test
    public void nurNummern() {
        assertEquals(1, ClipsVerbindenApi.ids("{\"ids\":[\"" + ID + "\"]}").size());
        for (String b : new String[]{null, "", "[]", "{}", "{\"ids\":\"" + ID + "\"}", "{\"ids\":[1]}", "{\"ids\":[null]}",
                "{\"ids\":[\"cam_20260301_101300.mp4\"]}", "{\"ids\":[\"../" + ID + "\"]}", "{\"ids\":[\"" + ID + "\\n\"]}",
                "{\"filenames\":[\"x.mp4\"]}"}) {
            assertNull(b, ClipsVerbindenApi.ids(b));
        }
        StringBuilder viele = new StringBuilder("{\"ids\":[\"" + ID + "\"");
        for (int i = 0; i < 100; i++) viele.append(",\"" + ID + "\"");
        assertNull(ClipsVerbindenApi.ids(viele + "]}"));
    }

    @Test
    public void nurDieZweiWege() {
        assertTrue(ClipsVerbindenApi.istPfad("/api/recordings/verbinden"));
        assertTrue(ClipsVerbindenApi.istPfad("/api/recordings/verbinden/abbrechen"));
        assertFalse(ClipsVerbindenApi.istPfad("/api/recordings/verbinden/../x"));
    }
}
