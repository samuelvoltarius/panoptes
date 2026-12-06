package at.greenchili.surfmate.innenklang;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/** P3: Innenraum-Motorsound – ab Werk aus, nur in Fahrt, eigene Klänge, Medienlautstärke, AVAS unberührt. */
public class InnenKlangTest {

    @Test
    public void abWerkAusUndNurInFahrt() throws Exception {
        assertEquals(0, InnenKlang.ziel(false, "sanft", 40, "D", 50, 10).pegel, 0);
        assertEquals(0, InnenKlang.ziel(true, "sanft", 40, "P", 0, 0).pegel, 0);
        assertEquals(0, InnenKlang.ziel(true, "sanft", 40, "N", 30, 0).pegel, 0);
        assertEquals(0, InnenKlang.ziel(true, "sanft", 40, null, 30, 0).pegel, 0);
        assertEquals(0, InnenKlang.ziel(true, "sanft", 40, "D", Double.NaN, 0).pegel, 0);
        assertEquals(0, InnenKlang.ziel(true, "fremd", 40, "D", 30, 0).pegel, 0);
        assertTrue(InnenKlang.ziel(true, "sanft", 40, "D", 30, 5).pegel > 0);
        assertTrue(InnenKlang.ziel(true, "kraftvoll", 40, "R", 5, 5).pegel > 0);
        assertFalse(InnenKlang.lautstaerke(null) != 40);
        assertEquals(100, InnenKlang.lautstaerke(new JSONObject().put("lautstaerke", 500)));
    }

    @Test
    public void lautstaerkeBegrenztPegel() {
        InnenKlang.Ziel z = InnenKlang.ziel(true, "zukunft", 100, "D", 200, 200);
        assertTrue(z.pegel <= 1.0);
        assertEquals(0, InnenKlang.ziel(true, "zukunft", 0, "D", 100, 50).pegel, 0);
        assertTrue(InnenKlang.ziel(true, "sanft", 50, "D", 100, 0).hz > InnenKlang.ziel(true, "sanft", 50, "D", 10, 0).hz);
    }

    @Test
    public void erzeugerUebersteuertNieUndBlendetWeich() {
        InnenKlang.Erzeuger e = new InnenKlang.Erzeuger("kraftvoll");
        short[] b = new short[InnenKlang.RATE / 20];
        InnenKlang.Ziel laut = InnenKlang.ziel(true, "kraftvoll", 100, "D", 120, 80);
        for (int i = 0; i < 40; i++) e.fuelle(b, laut);
        int max = 0;
        for (short s : b) max = Math.max(max, Math.abs(s));
        assertTrue(max > 1000);
        assertTrue(max <= 32000);
        // Ausblenden: Pegel sinkt, springt nicht
        double vorher = e.pegel();
        e.fuelle(b, InnenKlang.ziel(false, "kraftvoll", 100, "P", 0, 0));
        assertTrue(e.pegel() < vorher && e.pegel() > 0);
    }

    @Test
    public void klangNamen() {
        assertEquals("sanft", InnenKlang.klang(" Sanft "));
        assertNull(InnenKlang.klang("v8_sample"));
    }

    @Test
    public void appSpieltNurUeberMedienUndFasstAvasNichtAn() throws Exception {
        Path p = Paths.get("app/src/main/java/at/greenchili/surfmate/innenklang/InnenKlangDienst.kt");
        if (!Files.exists(p)) p = Paths.get("src/main/java/at/greenchili/surfmate/innenklang/InnenKlangDienst.kt");
        String q = new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
        assertTrue(q.contains("USAGE_MEDIA"));
        assertFalse(q.contains("AvasController"));
        assertFalse(q.contains("USAGE_ASSISTANCE_SONIFICATION"));
    }
}
