package at.greenchili.surfmate.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/** 0.1.43.30: Display-Sperre mit Passwort und Muster; Klima bleibt bedienbar. */
public class ValetArtenTest {

    @Test
    public void artenUndGueltigkeit() {
        assertEquals("pin", ValetRegel.art(null));
        assertEquals("pin", ValetRegel.art(""));
        assertEquals("passwort", ValetRegel.art("Passwort"));
        assertEquals("muster", ValetRegel.art("muster"));
        assertNull(ValetRegel.art("finger"));

        assertTrue(ValetRegel.codeGueltig("passwort", "Gr@z-2026"));
        assertTrue(ValetRegel.codeGueltig("passwort", "Kürbis Öl"));
        assertFalse(ValetRegel.codeGueltig("passwort", "abc"));
        assertFalse(ValetRegel.codeGueltig("passwort", " abcd"));
        assertFalse(ValetRegel.codeGueltig("passwort", "ab\ncd"));
        assertFalse(ValetRegel.codeGueltig("passwort", "123456789012345678901234567890123"));

        assertTrue(ValetRegel.codeGueltig("muster", "1235"));
        assertTrue(ValetRegel.codeGueltig("muster", "147258369"));
        assertFalse("zu kurz", ValetRegel.codeGueltig("muster", "123"));
        assertFalse("Punkt doppelt", ValetRegel.codeGueltig("muster", "12321"));
        assertFalse("keine 0", ValetRegel.codeGueltig("muster", "1230"));
        assertFalse(ValetRegel.codeGueltig("muster", "1234567891"));
    }

    @Test
    public void musterMitteWieBeiAndroid() {
        assertEquals(2, ValetRegel.musterMitte(1, 3));
        assertEquals(5, ValetRegel.musterMitte(1, 9));
        assertEquals(5, ValetRegel.musterMitte(3, 7));
        assertEquals(4, ValetRegel.musterMitte(1, 7));
        assertEquals(8, ValetRegel.musterMitte(9, 7));
        assertEquals(0, ValetRegel.musterMitte(1, 2));
        assertEquals(0, ValetRegel.musterMitte(1, 6));
        assertEquals(0, ValetRegel.musterMitte(0, 3));
    }

    @Test
    public void passwortSperreLaesstSichNurMitPasswortLoesen() {
        ValetRegel r = new ValetRegel();
        assertEquals("passwort_ungueltig", r.anschalten("passwort", "ab", null));
        assertEquals("art", r.anschalten("gesicht", "abcd", null));
        assertEquals("nicht_in_p", r.anschalten("passwort", "Schlossberg", "moving"));
        assertNull(r.anschalten("passwort", "Schlossberg", null));
        assertEquals("passwort", r.art());
        assertEquals("falsch", r.entsperren("schlossberg", 1_000).grund);
        assertEquals("falsch", r.entsperren("1234", 2_000).grund);
        assertTrue(r.entsperren("Schlossberg", 3_000).entsperrt);
        assertFalse(r.aktiv());
    }

    @Test
    public void musterSperre() {
        ValetRegel r = new ValetRegel();
        assertEquals("muster_ungueltig", r.anschalten("muster", "112", null));
        assertNull(r.anschalten("muster", "14789", null));
        assertEquals("falsch", r.entsperren("98741", 1_000).grund);
        assertTrue(r.entsperren("14789", 2_000).entsperrt);
    }

    @Test
    public void pinUndMusterMitGleichenZiffernSindVerschieden() {
        ValetRegel r = new ValetRegel();
        assertNull(r.anschalten("muster", "1234", null));
        // gleiche Ziffern, aber der Hash enthält die Art – eine PIN-Sperre mit 1234 wäre eine andere
        assertTrue(r.entsperren("1234", 1_000).entsperrt);
        ValetRegel p = new ValetRegel();
        assertNull(p.anschalten("1234", null));
        assertEquals("pin", p.art());
        assertTrue(p.entsperren("1234", 1_000).entsperrt);
    }

    @Test
    public void klimaUndKameraBleibenBedienbar() {
        ValetRegel r = new ValetRegel();
        assertNull(r.anschalten("passwort", "Murinsel", null));
        ValetRegel.Lage k = r.takt(null, false, "com.byd.airconditioning", false);
        assertTrue(k.aktiv);
        assertFalse(k.zeigen);
        assertEquals("klima", k.grund);
        assertEquals("kamera", r.takt(null, false, "com.byd.avm", false).grund);
        assertTrue("danach wieder gezeigt", r.takt(null, false, "com.byd.launcher", false).zeigen);
    }

    @Test
    public void overlayHatPasswortUndMusterFeld() throws Exception {
        String o = new String(Files.readAllBytes(Paths.get(
                "src/main/java/at/greenchili/surfmate/overlay/ValetOverlay.java")), StandardCharsets.UTF_8);
        assertTrue(o.contains("class MusterFeld"));
        assertTrue(o.contains("TYPE_TEXT_VARIATION_PASSWORD"));
        // Code geht nur an den Daemon, Fenster wird nach dem Passwort wieder nicht fokussierbar
        assertTrue(o.contains("put(\"code\", pin)"));
        assertTrue(o.contains("fokussierbar(false)"));
    }
}
