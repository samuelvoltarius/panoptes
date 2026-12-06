package at.greenchili.surfmate.uebergabe;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.Set;

/** P3: Fahrzeug-Übergabe – nur am Autobildschirm, nur im Stand, doppelte Bestätigung, einmalig. */
public class UebergabeRegelTest {

    private static final long T0 = 1_700_000_000_000L;

    @Test
    public void nurAmAutoUndImStand() {
        UebergabeRegel r = new UebergabeRegel();
        assertEquals(UebergabeRegel.NICHT_AM_AUTO, r.vorbereiten(false, true, null, T0).grund);
        assertEquals(UebergabeRegel.NICHT_IM_STAND, r.vorbereiten(true, false, null, T0).grund);
        assertTrue(UebergabeRegel.imStand("P", 0));
        assertTrue(UebergabeRegel.imStand(null, 0));
        assertFalse(UebergabeRegel.imStand("D", 0));
        assertFalse(UebergabeRegel.imStand("P", 12));
        assertFalse(UebergabeRegel.imStand("P", Double.NaN));
    }

    @Test
    public void pflichtteileImmerDabei() {
        Set<String> t = UebergabeRegel.teile(Collections.singletonList("fahrten"));
        assertTrue(t.contains(UebergabeRegel.KOPPLUNGEN) && t.contains(UebergabeRegel.KONTEN)
                && t.contains(UebergabeRegel.FAHRTEN));
        assertFalse(t.contains(UebergabeRegel.AUFNAHMEN));
        assertEquals(2 + UebergabeRegel.WAEHLBAR.size(), UebergabeRegel.teile(null).size());
        assertNull(UebergabeRegel.teile(Arrays.asList("fahrten", "alles_sonst")));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void doppelteBestaetigungUndEinmalig() {
        UebergabeRegel r = new UebergabeRegel();
        UebergabeRegel.Vorbereitung v = r.vorbereiten(true, true, null, T0);
        assertEquals(UebergabeRegel.OK, v.grund);
        assertEquals(6, v.code.length());
        Set<String>[] out = new Set[1];
        assertEquals(UebergabeRegel.SATZ_FALSCH, r.pruefen(true, true, v.kennung, v.code, "ja", T0 + 1000, out));
        assertEquals(UebergabeRegel.OK, r.pruefen(true, true, v.kennung, v.code, "alles loeschen", T0 + 2000, out));
        assertNotNull(out[0]);
        // verbraucht
        assertEquals(UebergabeRegel.KEINE_VORBEREITUNG,
                r.pruefen(true, true, v.kennung, v.code, UebergabeRegel.SATZ, T0 + 3000, out));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void falscherCodeSperrtNachDreiVersuchen() {
        UebergabeRegel r = new UebergabeRegel();
        UebergabeRegel.Vorbereitung v = r.vorbereiten(true, true, null, T0);
        String falsch = v.code.equals("000000") ? "111111" : "000000";
        Set<String>[] out = new Set[1];
        assertEquals(UebergabeRegel.CODE_FALSCH, r.pruefen(true, true, v.kennung, falsch, UebergabeRegel.SATZ, T0, out));
        assertEquals(UebergabeRegel.CODE_FALSCH, r.pruefen(true, true, v.kennung, falsch, UebergabeRegel.SATZ, T0, out));
        assertEquals(UebergabeRegel.GESPERRT, r.pruefen(true, true, v.kennung, falsch, UebergabeRegel.SATZ, T0, out));
        assertEquals(UebergabeRegel.KEINE_VORBEREITUNG,
                r.pruefen(true, true, v.kennung, v.code, UebergabeRegel.SATZ, T0, out));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void ablaufUndFremdeKennung() {
        UebergabeRegel r = new UebergabeRegel();
        UebergabeRegel.Vorbereitung v = r.vorbereiten(true, true, null, T0);
        Set<String>[] out = new Set[1];
        assertEquals(UebergabeRegel.KEINE_VORBEREITUNG, r.pruefen(true, true, "x", v.code, UebergabeRegel.SATZ, T0, out));
        assertEquals(UebergabeRegel.NICHT_AM_AUTO, r.pruefen(false, true, v.kennung, v.code, UebergabeRegel.SATZ, T0, out));
        assertEquals(UebergabeRegel.ABGELAUFEN, r.pruefen(true, true, v.kennung, v.code, UebergabeRegel.SATZ,
                T0 + UebergabeRegel.GUELTIG_MS + 1, out));
    }

    @Test
    public void ordnerLeerenFolgtKeinenLinks() throws Exception {
        java.nio.file.Path d = java.nio.file.Files.createTempDirectory("p3ueb");
        java.nio.file.Files.write(d.resolve("a.txt"), new byte[] {1});
        java.nio.file.Path u = java.nio.file.Files.createDirectory(d.resolve("u"));
        java.nio.file.Files.write(u.resolve("b.txt"), new byte[] {1});
        assertEquals(2, Uebergabe.ordnerLeeren(d.toFile()));
        assertEquals(0, d.toFile().list().length);
        d.toFile().delete();
    }
}
