package at.greenchili.surfmate.storage;

import static at.greenchili.surfmate.storage.Schreibprobe.Ergebnis.*;
import static org.junit.Assert.*;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.file.Files;

public class SchreibprobeTest {

    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    @Test public void probeHinterlaesstNichts() throws Exception {
        File o = new File(tmp.getRoot(), "neu/recordings");
        assertEquals(GEHT, Schreibprobe.pruefen(o));
        assertEquals(0, o.list().length);
        File datei = tmp.newFile();
        assertEquals("kein Ordner möglich", VERWEIGERT, Schreibprobe.pruefen(datei));
        assertEquals(KEINE_ANTWORT, Schreibprobe.pruefen(null));
    }

    @Test public void nurZweiAbsagenZaehlen() {
        long frei = 10L << 30;
        assertTrue(Schreibprobe.verweigert(false, VERWEIGERT, VERWEIGERT, frei));
        assertFalse(Schreibprobe.verweigert(false, VERWEIGERT, GEHT, frei));
        assertFalse(Schreibprobe.verweigert(true, GEHT, GEHT, frei));
        assertFalse("langsam ist nicht defekt", Schreibprobe.verweigert(false, KEINE_ANTWORT, KEINE_ANTWORT, frei));
        assertFalse(Schreibprobe.verweigert(false, VERWEIGERT, KEINE_ANTWORT, frei));
        assertTrue("bleibt, bis es wieder geht", Schreibprobe.verweigert(true, KEINE_ANTWORT, KEINE_ANTWORT, frei));
        assertFalse("volle Karte ist nicht defekt", Schreibprobe.verweigert(false, VERWEIGERT, VERWEIGERT, 0));
    }

    @Test public void medienverzeichnisJeKarte() {
        assertEquals("content://media/1a2b-3c4d/video/media",
                Schreibprobe.medienVerzeichnis("/storage/1A2B-3C4D/Panoptes/recordings/a.mp4", 29));
        assertEquals("content://media/external/video/media",
                Schreibprobe.medienVerzeichnis("/storage/emulated/0/Panoptes/recordings/a.mp4", 29));
        assertEquals("content://media/external/video/media",
                Schreibprobe.medienVerzeichnis("/storage/1A2B-3C4D/a.mp4", 28));
        assertEquals("content://media/external/video/media", Schreibprobe.medienVerzeichnis("/data/local/tmp/a.mp4", 29));
        assertEquals("content://media/external/video/media", Schreibprobe.medienVerzeichnis("/storage/1A2B-3C4D", 29));
        assertEquals("content://media/external/video/media", Schreibprobe.medienVerzeichnis(null, 29));
    }

    @Test public void fehlendeKarteKuerztDieGrenzeNicht() {
        long eingestellt = 200_000;
        assertEquals("Karte fehlt", eingestellt, Math.min(eingestellt, StorageManager.grenzeOhneKuerzenMb(0)));
        assertEquals(eingestellt, Math.min(eingestellt, StorageManager.grenzeOhneKuerzenMb(-1)));
        assertEquals(eingestellt, Math.min(eingestellt, StorageManager.grenzeOhneKuerzenMb(512L << 30)));
        assertTrue("kleinere Karte kürzt weiterhin", StorageManager.grenzeOhneKuerzenMb(32L << 30) < 32 * 1024);
    }

    @Test public void verdrahtung() throws Exception {
        String s = new String(Files.readAllBytes(new File(
                "src/main/java/at/greenchili/surfmate/storage/StorageManager.java").toPath()), "UTF-8").replace("\r", "");
        String laden = s.substring(s.indexOf("private long loadTimeCeilingMb("), s.indexOf("private long reclampCeilingMb("));
        assertFalse(laden.contains("return mounted ? getEffectiveMaxLimitMb"));
        String acc = s.substring(s.indexOf("public boolean remountExternalOnAccOn()"));
        acc = acc.substring(0, acc.indexOf("\n    }\n"));
        assertEquals("beide Ausgänge proben", 3, acc.split("schreibprobeStarten\\(", -1).length);
        // Beide Rückfallwege kennen die verweigernde Karte, sonst wartet die Aufnahme ewig.
        assertEquals(3, s.split("= stattVerweigert\\(", -1).length);
    }
}
