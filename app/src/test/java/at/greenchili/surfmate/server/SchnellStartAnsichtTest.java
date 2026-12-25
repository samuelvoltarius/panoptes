package at.greenchili.surfmate.server;

import static org.junit.Assert.*;

import at.greenchili.surfmate.surveillance.Mp4TestLeser;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Random;

/** Fernwiedergabe mit Inhaltsverzeichnis vorne: gleicher Inhalt, jeder Teilabruf passt zum Ganzen. */
public class SchnellStartAnsichtTest {

    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    private File datei(String name) throws Exception {
        File f = tmp.newFile();
        try (InputStream in = getClass().getResourceAsStream("/rettung/" + name)) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            for (int n; (n = in.read(b)) > 0; ) o.write(b, 0, n);
            Files.write(f.toPath(), o.toByteArray());
        }
        return f;
    }

    private static byte[] teil(SchnellStartAnsicht a, File f, long ab, long bis) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        try (RandomAccessFile r = new RandomAccessFile(f, "r")) { a.schreiben(r, o, ab, bis); }
        return o.toByteArray();
    }

    @Test public void gleicherFilmMitVerzeichnisVorne() throws Exception {
        for (String name : new String[]{"a264.mp4", "b265.mp4"}) {
            File f = datei(name);
            byte[] vorher = Files.readAllBytes(f.toPath());
            SchnellStartAnsicht a = SchnellStartAnsicht.von(f);
            assertNotNull(a);
            byte[] neu = teil(a, f, 0, a.laenge - 1);
            assertEquals(vorher.length, neu.length);
            Mp4TestLeser x = new Mp4TestLeser(vorher), y = new Mp4TestLeser(neu);
            assertTrue(y.reihenfolge.indexOf("moov") == 1 && y.reihenfolge.indexOf("mdat") > 1);
            assertEquals(x.reihenfolge.size(), y.reihenfolge.size());
            for (int s = 0; s < x.spuren.size(); s++) {
                assertEquals(x.spuren.get(s).groesse, y.spuren.get(s).groesse);
                assertEquals(x.spuren.get(s).zeit, y.spuren.get(s).zeit);
                for (int i = 0; i < x.spuren.get(s).groesse.size(); i++) {
                    assertArrayEquals(x.stueck(x.spuren.get(s), i), y.stueck(y.spuren.get(s), i));
                }
            }
            assertArrayEquals("Datei unberührt", vorher, Files.readAllBytes(f.toPath()));
            // Jeder Ausschnitt ist derselbe wie im Ganzen, auch über die Nahtstellen.
            Random z = new Random(7);
            for (int i = 0; i < 400; i++) {
                int ab = z.nextInt(neu.length), bis = ab + z.nextInt(neu.length - ab);
                assertArrayEquals(Arrays.copyOfRange(neu, ab, bis + 1), teil(a, f, ab, bis));
            }
            String ziel = System.getenv("PANOPTES_RETTUNG_ZIEL");
            if (ziel != null) Files.write(new File(ziel, "schnell_" + name).toPath(), neu);
            // Was schon vorne steht, bleibt wie es ist.
            File g = tmp.newFile();
            Files.write(g.toPath(), neu);
            assertNull(SchnellStartAnsicht.von(g));
        }
    }

    @Test public void antwortNenntLaengeUndBereich() throws Exception {
        File f = datei("a264.mp4");
        SchnellStartAnsicht a = SchnellStartAnsicht.von(f);
        byte[] neu = teil(a, f, 0, a.laenge - 1);
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        HttpResponse.sendVideoRange(o, f, 0, 99_999_999, "\"x-s\"", a);
        String kopf = kopf(o);
        assertTrue(kopf.startsWith("HTTP/1.1 206") && kopf.contains("Content-Range: bytes 0-" + (neu.length - 1) + "/" + neu.length));
        assertTrue(kopf.contains("ETag: \"x-s\""));
        assertArrayEquals(neu, Arrays.copyOfRange(o.toByteArray(), kopf.length(), o.size()));
        o.reset();
        HttpResponse.sendVideo(o, f, null, null);
        assertArrayEquals("ohne Ansicht die Datei selbst", Files.readAllBytes(f.toPath()),
                Arrays.copyOfRange(o.toByteArray(), kopf(o).length(), o.size()));
    }

    private static String kopf(ByteArrayOutputStream o) {
        String s = new String(o.toByteArray(), StandardCharsets.ISO_8859_1);
        return s.substring(0, s.indexOf("\r\n\r\n") + 4);
    }

    @Test public void ungewohntesGehtUnveraendertHinaus() throws Exception {
        File f = datei("a264.mp4");
        byte[] gut = Files.readAllBytes(f.toPath());
        // abgeschnitten, leer, Müll
        for (byte[] b : new byte[][]{Arrays.copyOf(gut, gut.length - 10), {}, {1, 2, 3}, new byte[5000]}) {
            File g = tmp.newFile();
            Files.write(g.toPath(), b);
            assertNull(SchnellStartAnsicht.von(g));
        }
        assertNull(SchnellStartAnsicht.von(new File(tmp.getRoot(), "weg.mp4")));
        // eine Stelle zeigt hinter die Daten
        byte[] kaputt = gut.clone();
        int p = new String(kaputt, StandardCharsets.ISO_8859_1).indexOf("stco");
        java.nio.ByteBuffer.wrap(kaputt).putInt(p + 12, gut.length + 5);
        File g = tmp.newFile();
        Files.write(g.toPath(), kaputt);
        assertNull(SchnellStartAnsicht.von(g));
    }

    @Test public void grosseStellenUndUeberlauf() throws Exception {
        // co64 wird genauso verschoben; ein stco, der überliefe, geht unverändert hinaus.
        for (boolean lang : new boolean[]{true, false}) {
            File f = tmp.newFile();
            long daten = lang ? 5_000L : 0xFFFFFFFFL - 20;
            try (RandomAccessFile r = new RandomAccessFile(f, "rw")) {
                r.writeInt(16); r.writeBytes("ftypisom"); r.writeInt(0);
                r.writeInt(1); r.writeBytes("mdat"); r.writeLong(16 + daten);
                r.seek(32 + daten);
                ByteArrayOutputStream o = new ByteArrayOutputStream();
                DataOutputStream d = new DataOutputStream(o);
                int liste = lang ? 24 : 20;
                int[] g = {40 + liste, 32 + liste, 24 + liste, 16 + liste, 8 + liste};
                String[] n = {"moov", "trak", "mdia", "minf", "stbl"};
                for (int i = 0; i < 5; i++) { d.writeInt(g[i]); d.writeBytes(n[i]); }
                d.writeInt(liste); d.writeBytes(lang ? "co64" : "stco"); d.writeInt(0); d.writeInt(1);
                if (lang) d.writeLong(40); else d.writeInt((int) (0xFFFFFFFFL - 10));
                r.write(o.toByteArray());
            }
            SchnellStartAnsicht a = SchnellStartAnsicht.von(f);
            if (!lang) { assertNull(a); continue; }
            byte[] b = teil(a, f, 0, 16 + 64 - 1);
            assertEquals(40 + 64, java.nio.ByteBuffer.wrap(b).getLong(b.length - 8));
        }
    }
}
