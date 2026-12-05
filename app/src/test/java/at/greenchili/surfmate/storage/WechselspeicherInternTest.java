package at.greenchili.surfmate.storage;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/** 0.1.43.30: interner Speicher im Dateimanager, ohne Panoptes-/Dashcam-/Systemordner und ohne Geheimnisse. */
public class WechselspeicherInternTest {

    private Path tmp, intern;
    private Wechselspeicher w;

    @Before
    public void auf() throws Exception {
        tmp = Files.createTempDirectory("intern");
        intern = Files.createDirectories(tmp.resolve("0"));
        Files.createDirectories(intern.resolve("Download"));
        Files.write(intern.resolve("Download/karte.pdf"), new byte[]{1, 2});
        Files.write(intern.resolve("Download/server.pem"), "x".getBytes(StandardCharsets.UTF_8));
        Files.write(intern.resolve("Download/id_ed25519"), "x".getBytes(StandardCharsets.UTF_8));
        Files.write(intern.resolve("Download/zugang.ovpn"), "x".getBytes(StandardCharsets.UTF_8));
        Files.createDirectories(intern.resolve("surfmate"));
        Files.write(intern.resolve("surfmate/config.json"), "x".getBytes(StandardCharsets.UTF_8));
        Files.createDirectories(intern.resolve("Android/data"));
        Files.createDirectories(intern.resolve("Tailscale"));
        Files.createDirectories(intern.resolve("Music"));
        Map<String, File> m = new LinkedHashMap<>();
        m.put(Wechselspeicher.INTERN, intern.toFile());
        w = new Wechselspeicher(m);
    }

    @After
    public void ab() throws Exception {
        try (Stream<Path> s = Files.walk(tmp)) {
            s.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        }
    }

    private static List<String> namen(List<Wechselspeicher.Eintrag> l) {
        List<String> r = new ArrayList<>();
        for (Wechselspeicher.Eintrag e : l) r.add(e.name);
        return r;
    }

    @Test
    public void internIstEinOrtMitDenSelbenRegeln() {
        assertEquals(1, w.speicher().size());
        assertEquals(Wechselspeicher.INTERN, w.speicher().get(0));
        List<String> oben = namen(w.liste(Wechselspeicher.INTERN, ""));
        assertTrue(oben.contains("Download"));
        assertTrue(oben.contains("Music"));
        for (String weg : new String[]{"surfmate", "Android", "Tailscale"}) assertFalse(weg, oben.contains(weg));
        assertNull("alter Daemon-Ordner", w.liste(Wechselspeicher.INTERN, "surfmate"));
        assertNull(w.oeffnen(Wechselspeicher.INTERN, "surfmate/config.json"));
        assertNull(w.liste(Wechselspeicher.INTERN, "Android/data"));
        assertNull("kein Ausbruch", w.liste(Wechselspeicher.INTERN, "../"));
        assertNull(w.oeffnen(Wechselspeicher.INTERN, "Download/../surfmate/config.json"));
    }

    @Test
    public void geheimeDateienBleibenUnsichtbarUndUnlesbar() throws Exception {
        List<String> d = namen(w.liste(Wechselspeicher.INTERN, "Download"));
        assertEquals(1, d.size());
        assertEquals("karte.pdf", d.get(0));
        for (String g : new String[]{"server.pem", "id_ed25519", "zugang.ovpn"}) {
            assertNull(g, w.oeffnen(Wechselspeicher.INTERN, "Download/" + g));
            assertEquals(g, -1, w.groesse(Wechselspeicher.INTERN, "Download/" + g));
            assertEquals(g, "nicht_erlaubt", w.loeschen(Wechselspeicher.INTERN, "Download/" + g));
        }
        try (java.io.InputStream in = w.oeffnen(Wechselspeicher.INTERN, "Download/karte.pdf")) {
            assertNotNull(in);
        }
        assertEquals("nicht_erlaubt", w.kopiereHinein(Wechselspeicher.INTERN, "Download", "neu.key",
                new ByteArrayInputStream(new byte[]{1}), 1));
        assertNull(w.kopiereHinein(Wechselspeicher.INTERN, "Download", "foto.jpg",
                new ByteArrayInputStream(new byte[]{1, 2, 3}), 3));
        assertEquals("schon_da", w.kopiereHinein(Wechselspeicher.INTERN, "Download", "foto.jpg",
                new ByteArrayInputStream(new byte[]{1, 2, 3}), 3));
    }

    @Test
    public void geheimErkennung() {
        assertTrue(Wechselspeicher.geheim("ID_RSA.pub"));
        assertTrue(Wechselspeicher.geheim("release.keystore"));
        assertTrue(Wechselspeicher.geheim("tresor.kdbx"));
        assertTrue(Wechselspeicher.geheim("credentials.json"));
        assertTrue(Wechselspeicher.geheim(null));
        assertFalse(Wechselspeicher.geheim("urlaub.jpg"));
        assertFalse(Wechselspeicher.geheim("schluesselanhaenger.txt"));
    }
}
