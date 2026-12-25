package at.greenchili.surfmate.surveillance;

import static org.junit.Assert.*;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.zip.CRC32;

/**
 * Rettung abgebrochener Aufnahmen an echten H.264-/H.265-Daten (Testbild und Ton aus ffmpeg, keine Aufnahme aus
 * dem Auto). Der Abbruch wird so nachgestellt, wie Androids Muxer die Datei hinterlässt: offener mdat-Kopf, kein
 * Inhaltsverzeichnis, mitten im Bild abgeschnitten.
 */
public class AufnahmeRettungTest {

    @Rule public TemporaryFolder tmp = new TemporaryFolder();
    private File protokolle, karte;

    /** Abgebrochene Datei samt Protokoll. */
    private static final class Fall {
        Mp4TestLeser original;
        AufnahmeProtokoll.Inhalt inhalt = new AufnahmeProtokoll.Inhalt();
        File datei;
    }

    @Before public void ordner() throws Exception {
        protokolle = tmp.newFolder("protokolle");
        karte = tmp.newFolder("karte");
    }

    private static byte[] quelle(String name) throws Exception {
        try (InputStream in = AufnahmeRettungTest.class.getResourceAsStream("/rettung/" + name)) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            for (int n; (n = in.read(b)) > 0; ) o.write(b, 0, n);
            return o.toByteArray();
        }
    }

    private static byte[] annexB(List<byte[]> nals) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (byte[] n : nals) { o.write(0); o.write(0); o.write(0); o.write(1); o.write(n, 0, n.length); }
        return o.toByteArray();
    }

    private Fall fall(String name, double anteil, boolean kopf64) throws Exception {
        Fall f = new Fall();
        Mp4TestLeser m = f.original = new Mp4TestLeser(quelle(name));
        AufnahmeProtokoll.Kopf k = f.inhalt.kopf = new AufnahmeProtokoll.Kopf();
        for (Mp4TestLeser.Spur s : m.spuren) {
            if (s.bild) {
                k.breite = s.breite;
                k.hoehe = s.hoehe;
                byte[] c = Mp4TestLeser.suche(s.eintrag, "avcC");
                if (c != null) {
                    k.mime = "video/avc";
                    int n = ((c[6] & 0xFF) << 8) | (c[7] & 0xFF);
                    byte[] sps = Arrays.copyOfRange(c, 8, 8 + n);
                    int p = 8 + n + 1, l = ((c[p] & 0xFF) << 8) | (c[p + 1] & 0xFF);
                    k.csd0 = annexB(Collections.singletonList(sps));
                    k.csd1 = annexB(Collections.singletonList(Arrays.copyOfRange(c, p + 2, p + 2 + l)));
                } else {
                    c = Mp4TestLeser.suche(s.eintrag, "hvcC");
                    k.mime = "video/hevc";
                    List<byte[]> nals = new ArrayList<>();
                    int p = 23;
                    for (int a = 0; a < c[22]; a++) {
                        int n = ((c[p + 1] & 0xFF) << 8) | (c[p + 2] & 0xFF);
                        p += 3;
                        for (int i = 0; i < n; i++) {
                            int l = ((c[p] & 0xFF) << 8) | (c[p + 1] & 0xFF);
                            int art = (c[p + 2] >> 1) & 0x3F;
                            if (art >= 32 && art <= 34) nals.add(Arrays.copyOfRange(c, p + 2, p + 2 + l));
                            p += 2 + l;
                        }
                    }
                    k.csd0 = annexB(nals);
                }
                for (int i = 0; i < s.groesse.size(); i++) {
                    f.inhalt.bilder.add(new AufnahmeProtokoll.Eintrag(0, s.keys.contains(i + 1), s.groesse.get(i),
                            s.zeit.get(i) * 1_000_000L / s.takt, 0));
                }
            } else {
                k.tonCsd = new byte[]{0x11, (byte) 0x88};
                k.abtastrate = 48000;
                k.kanaele = 1;
                k.bitrate = 24000;
                for (int i = 0; i < s.groesse.size(); i++) {
                    CRC32 c = new CRC32();
                    c.update(m.stueck(s, i));
                    f.inhalt.toene.add(new AufnahmeProtokoll.Eintrag(1, true, s.groesse.get(i),
                            s.zeit.get(i) * 1_000_000L / s.takt, (int) c.getValue()));
                }
            }
        }
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(o);
        d.writeInt(16); d.writeBytes("ftypisom"); d.writeInt(0);
        d.writeInt(100); d.writeBytes("free"); d.write(new byte[92]);
        if (kopf64) { d.writeInt(1); d.writeBytes("mdat????????"); } else d.writeBytes("????mdat");
        d.write(m.b, m.mdatAb, (int) ((m.mdatBis - m.mdatAb) * anteil));
        f.datei = new File(karte, "event_20261225_101010.mp4.tmp");
        Files.write(f.datei.toPath(), o.toByteArray());
        k.tmpPfad = f.datei.getPath();
        f.datei.setLastModified(System.currentTimeMillis() - 3600_000L);
        return f;
    }

    private File protokoll(Fall f, String name) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(o);
        AufnahmeProtokoll.kopfSchreiben(d, f.inhalt.kopf);
        for (AufnahmeProtokoll.Eintrag e : f.inhalt.bilder) {
            d.writeByte(e.key ? 1 : 0); d.writeInt(e.groesse); d.writeLong(e.ptsUs);
        }
        for (AufnahmeProtokoll.Eintrag e : f.inhalt.toene) {
            d.writeByte(2); d.writeInt(e.groesse); d.writeLong(e.ptsUs); d.writeInt(e.crc);
        }
        File p = new File(protokolle, name);
        Files.write(p.toPath(), o.toByteArray());
        return p;
    }

    private static void gleicherInhalt(Fall f, File video, double anteil) throws Exception {
        Mp4TestLeser neu = new Mp4TestLeser(Files.readAllBytes(video.toPath()));
        assertEquals(f.original.spuren.size(), neu.spuren.size());
        for (int n = 0; n < neu.spuren.size(); n++) {
            Mp4TestLeser.Spur a = f.original.spuren.get(n), b = neu.spuren.get(n);
            assertEquals(a.bild, b.bild);
            assertTrue("fast alles bis zum Abbruch", b.groesse.size() >= a.groesse.size() * (anteil - 0.12));
            assertTrue(b.groesse.size() <= a.groesse.size());
            for (int i = 0; i < b.groesse.size(); i++) {
                assertArrayEquals("Stück " + i, f.original.stueck(a, i), neu.stueck(b, i));
                assertEquals("Zeit " + i, a.zeit.get(i) / (double) a.takt, b.zeit.get(i) / (double) b.takt, 0.002);
            }
            String konfig = Mp4TestLeser.suche(a.eintrag, "avcC") != null ? "avcC" : "hvcC";
            if (a.bild && konfig.equals("avcC")) {
                assertArrayEquals(Mp4TestLeser.suche(a.eintrag, konfig), Mp4TestLeser.suche(b.eintrag, konfig));
            } else if (a.bild) {
                // Profil, Stufe, Farbformat und Bittiefe wie im Original
                byte[] x = Mp4TestLeser.suche(a.eintrag, konfig), y = Mp4TestLeser.suche(b.eintrag, konfig);
                assertArrayEquals(Arrays.copyOf(x, 13), Arrays.copyOf(y, 13));
                assertArrayEquals(Arrays.copyOfRange(x, 16, 19), Arrays.copyOfRange(y, 16, 19));
            }
        }
        String ziel = System.getenv("PANOPTES_RETTUNG_ZIEL");
        if (ziel != null) Files.copy(video.toPath(), new File(ziel, System.nanoTime() + ".mp4").toPath());
    }

    @Test public void abgeschnitteneDatenWerdenAbspielbar() throws Exception {
        for (String name : new String[]{"a264.mp4", "b265.mp4"}) {
            for (double anteil : new double[]{0.3, 0.55, 0.813, 1.0}) {
                for (boolean kopf64 : new boolean[]{true, false}) {
                    Fall f = fall(name, anteil, kopf64);
                    byte[] vorher = Files.readAllBytes(f.datei.toPath());
                    assertFalse(Mp4Rettung.istVollstaendig(f.datei));
                    Mp4Rettung.Ergebnis e = Mp4Rettung.reparieren(f.datei, f.inhalt);
                    assertTrue(e.bilder > 5);
                    assertTrue(Mp4Rettung.istVollstaendig(f.datei));
                    gleicherInhalt(f, f.datei, anteil);
                    // Die aufgenommenen Bytes sind unberührt.
                    byte[] nachher = Files.readAllBytes(f.datei.toPath());
                    int ab = 16 + 100 + (kopf64 ? 16 : 8);
                    assertArrayEquals(Arrays.copyOfRange(vorher, ab, vorher.length),
                            Arrays.copyOfRange(nachher, ab, vorher.length));
                }
            }
        }
    }

    @Test public void kurzesProtokollUndWiederholterVersuch() throws Exception {
        Fall f = fall("a264.mp4", 1.0, true);
        // Das Protokoll endet vor den Daten; ein früherer Versuch starb nach dem halben Anhängen.
        while (f.inhalt.bilder.size() > 40) f.inhalt.bilder.remove(f.inhalt.bilder.size() - 1);
        try (java.io.FileOutputStream o = new java.io.FileOutputStream(f.datei, true)) { o.write(new byte[777]); }
        assertEquals(40, Mp4Rettung.reparieren(f.datei, f.inhalt).bilder);
        assertEquals(40, new Mp4TestLeser(Files.readAllBytes(f.datei.toPath())).spuren.get(0).groesse.size());
    }

    @Test public void verlorenesPaketBeendetDieRettungNicht() throws Exception {
        Fall f = fall("a264.mp4", 1.0, true);
        // Im Protokoll steht ein Bild, das der Muxer nie geschrieben hat.
        f.inhalt.bilder.add(20, new AufnahmeProtokoll.Eintrag(0, false, 5000, f.inhalt.bilder.get(19).ptsUs + 1, 0));
        assertEquals(f.original.spuren.get(0).groesse.size(), Mp4Rettung.reparieren(f.datei, f.inhalt).bilder);
    }

    @Test public void ohneTonEintraegeBleibenAlleBilder() throws Exception {
        Fall f = fall("a264.mp4", 1.0, true);
        f.inhalt.toene.subList(50, 200).clear();
        assertEquals(f.original.spuren.get(0).groesse.size(), Mp4Rettung.reparieren(f.datei, f.inhalt).bilder);
        f = fall("a264.mp4", 1.0, true);
        f.inhalt.toene.clear();
        assertEquals(f.original.spuren.get(0).groesse.size(), Mp4Rettung.reparieren(f.datei, f.inhalt).bilder);
        assertEquals(1, new Mp4TestLeser(Files.readAllBytes(f.datei.toPath())).spuren.size());
    }

    @Test public void tonBeginntSpaeterBleibtSynchron() throws Exception {
        Fall f = fall("a264.mp4", 1.0, true);
        List<AufnahmeProtokoll.Eintrag> spaeter = new ArrayList<>();
        for (AufnahmeProtokoll.Eintrag e : f.inhalt.toene) {
            spaeter.add(new AufnahmeProtokoll.Eintrag(1, true, e.groesse, e.ptsUs + 400_000, e.crc));
        }
        f.inhalt.toene.clear();
        f.inhalt.toene.addAll(spaeter);
        Mp4Rettung.reparieren(f.datei, f.inhalt);
        Mp4TestLeser m = new Mp4TestLeser(Files.readAllBytes(f.datei.toPath()));
        for (Mp4TestLeser.Spur s : m.spuren) assertEquals(s.bild ? 0 : 400, s.versatz);
    }

    @Test public void muellWirdNichtZumVideo() throws Exception {
        Fall f = fall("a264.mp4", 1.0, true);
        byte[] b = new byte[50_000];
        new java.util.Random(1).nextBytes(b);
        System.arraycopy(Files.readAllBytes(f.datei.toPath()), 0, b, 0, 132);
        Files.write(f.datei.toPath(), b);
        try { Mp4Rettung.reparieren(f.datei, f.inhalt); fail(); } catch (Mp4Rettung.NichtRettbar ok) { }
        assertArrayEquals("unverändert", b, Files.readAllBytes(f.datei.toPath()));
    }

    @Test public void durchgangRettetUndRaeumtDasProtokollWeg() throws Exception {
        Fall f = fall("a264.mp4", 0.7, true);
        long alt = f.datei.lastModified();
        protokoll(f, "1_2_3.prot");
        List<File> fertig = new ArrayList<>();
        assertEquals(1, AufnahmeRettung.durchgang(protokolle, System.currentTimeMillis(), fertig::add));
        File video = new File(karte, "event_20261225_101010.mp4");
        assertEquals(Collections.singletonList(video), fertig);
        assertFalse(f.datei.exists());
        assertEquals("Alter zählt beim Aufräumen", alt, video.lastModified(), 2000);
        assertEquals(0, AufnahmeRettung.geschuetzt(protokolle).size());
        gleicherInhalt(f, video, 0.7);
        assertEquals(0, AufnahmeRettung.durchgang(protokolle, System.currentTimeMillis(), fertig::add));
    }

    @Test public void vorhandenesVideoWirdNieUeberschrieben() throws Exception {
        Fall f = fall("a264.mp4", 0.7, true);
        File da = new File(karte, "event_20261225_101010.mp4");
        Files.write(da.toPath(), new byte[]{1, 2, 3});
        protokoll(f, "1_2_3.prot");
        AufnahmeRettung.durchgang(protokolle, System.currentTimeMillis(), v -> { });
        assertEquals(3, da.length());
        assertTrue(Mp4Rettung.istVollstaendig(new File(karte, "event_20261225_101010_2.mp4")));
    }

    @Test public void laufendeOderJungeDateiBleibtUnberuehrt() throws Exception {
        Fall f = fall("a264.mp4", 0.7, true);
        File p = protokoll(f, "1_2_3.prot");
        long jetzt = System.currentTimeMillis();
        f.datei.setLastModified(jetzt - 60_000);        // Schreiber unklar, erst 1 min ruhig
        assertEquals(0, AufnahmeRettung.durchgang(protokolle, jetzt, v -> { }));
        assertTrue(p.exists() && f.datei.exists());
        f.datei.setLastModified(jetzt + 3600_000);      // Uhr verstellt
        assertEquals(0, AufnahmeRettung.durchgang(protokolle, jetzt, v -> { }));
        assertTrue(f.datei.exists());
        assertTrue(AufnahmeRettung.geschuetzt(protokolle).contains(f.datei.getPath()));
    }

    @Test public void offenesProtokollImEigenenProzess() throws Exception {
        Fall f = fall("a264.mp4", 0.7, true);
        AufnahmeProtokoll p = AufnahmeProtokoll.beginnen(protokolle, f.inhalt.kopf);
        for (AufnahmeProtokoll.Eintrag e : f.inhalt.bilder) p.bild(e.key ? 1 : 0, e.groesse, e.ptsUs);
        p.bild(2, 30, 0);                                // Codec-Kopf zählt nicht
        p.nachtragen();
        assertTrue(AufnahmeProtokoll.schreibtGerade(f.datei.getPath()));
        assertEquals("offen: nie anfassen", 0, AufnahmeRettung.durchgang(protokolle, System.currentTimeMillis(), v -> { }));
        p.freigeben();
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(Files.readAllBytes(p.datei().toPath())))) {
            assertEquals(f.inhalt.bilder.size(), AufnahmeProtokoll.lesen(in).bilder.size());
        }
        assertEquals(1, AufnahmeRettung.durchgang(protokolle, System.currentTimeMillis(), v -> { }));
    }

    @Test public void tonPruefsummeUndVerwerfen() throws Exception {
        Fall f = fall("a264.mp4", 0.7, true);
        AufnahmeProtokoll p = AufnahmeProtokoll.beginnen(protokolle, f.inhalt.kopf);
        ByteBuffer d = ByteBuffer.allocateDirect(20);
        for (int i = 0; i < 20; i++) d.put((byte) i);
        d.position(0);
        p.ton(0, d, 5, 10, 1000);
        assertEquals("Puffer unverändert", 0, d.position());
        p.nachtragen();
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(Files.readAllBytes(p.datei().toPath())))) {
            CRC32 c = new CRC32();
            c.update(new byte[]{5, 6, 7, 8, 9, 10, 11, 12, 13, 14});
            assertEquals((int) c.getValue(), AufnahmeProtokoll.lesen(in).toene.get(0).crc);
        }
        p.loeschen();
        p.bild(1, 10, 5);
        p.nachtragen();
        assertFalse(p.datei().exists());
    }

    @Test public void nichtRettbaresWirdAufgehobenNichtGeloescht() throws Exception {
        Fall f = fall("a264.mp4", 0.7, true);
        f.inhalt.bilder.clear();
        File p = protokoll(f, "1_2_3.prot");
        assertEquals(0, AufnahmeRettung.durchgang(protokolle, System.currentTimeMillis(), v -> { }));
        assertTrue(new File(karte, "event_20261225_101010.mp4.broken").exists());
        assertFalse(p.exists());
    }

    @Test public void weggelegteDateiWirdAuchGerettet() throws Exception {
        Fall f = fall("a264.mp4", 0.7, true);
        assertTrue(f.datei.renameTo(new File(karte, "event_20261225_101010.mp4.broken")));
        protokoll(f, "1_2_3.prot");
        assertEquals(1, AufnahmeRettung.durchgang(protokolle, System.currentTimeMillis(), v -> { }));
    }

    @Test public void ohneKarteBleibtDasProtokoll() throws Exception {
        Fall f = fall("a264.mp4", 0.7, true);
        f.inhalt.kopf.tmpPfad = new File(tmp.getRoot(), "weg/event_1.mp4.tmp").getPath();
        File p = protokoll(f, "1_2_3.prot");
        p.setLastModified(System.currentTimeMillis() - 5 * 24 * 3600_000L);
        AufnahmeRettung.durchgang(protokolle, System.currentTimeMillis(), v -> { });
        assertTrue(p.exists());
    }

    @Test public void nachDreiVersuchenSchluss() throws Exception {
        assertEquals(0, AufnahmeRettung.versuch("1_2_3.prot"));
        assertEquals("1_2_3.v1.prot", AufnahmeRettung.mitVersuch("1_2_3.prot", 1));
        assertEquals("1_2_3.v2.prot", AufnahmeRettung.mitVersuch("1_2_3.v1.prot", 2));
        Fall f = fall("a264.mp4", 0.7, true);
        protokoll(f, "1_2_3.v3.prot");
        assertEquals(0, AufnahmeRettung.durchgang(protokolle, System.currentTimeMillis(), v -> { }));
        assertTrue(new File(karte, "event_20261225_101010.mp4.broken").exists());
    }

    @Test public void lebtDerSchreiberNoch() {
        AufnahmeProtokoll.Kopf k = new AufnahmeProtokoll.Kopf();
        k.pid = 100; k.pidStart = 777; k.bootId = "a";
        assertEquals(AufnahmeRettung.Schreiber.LEBT, AufnahmeRettung.schreiber(k, "a", 777, false, 200));
        assertEquals(AufnahmeRettung.Schreiber.TOT, AufnahmeRettung.schreiber(k, "a", 777, false, 100));
        assertEquals(AufnahmeRettung.Schreiber.TOT, AufnahmeRettung.schreiber(k, "a", 0, true, 200));
        assertEquals("Nummer neu vergeben", AufnahmeRettung.Schreiber.TOT, AufnahmeRettung.schreiber(k, "a", 778, false, 200));
        assertEquals("Neustart", AufnahmeRettung.Schreiber.TOT, AufnahmeRettung.schreiber(k, "b", 777, false, 200));
        assertEquals("nicht lesbar", AufnahmeRettung.Schreiber.UNKLAR, AufnahmeRettung.schreiber(k, "a", 0, false, 200));
        k.pidStart = 0;
        assertEquals(AufnahmeRettung.Schreiber.UNKLAR, AufnahmeRettung.schreiber(k, "a", 777, false, 200));
        assertEquals(4711, AufnahmeRettung.startzeitAus(
                "12 (app (x) y) S 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 4711 20"));
    }

    @Test public void resteBleibenBisZurGrenze() {
        long jetzt = 10_000_000_000L, alt = jetzt - 3600_000;
        AufnahmeRettung.Rest neu = new AufnahmeRettung.Rest(new File("neu.mp4.broken"), 60_000, alt),
                mittel = new AufnahmeRettung.Rest(new File("mittel.mp4.broken"), 60_000, alt - 1000),
                klein = new AufnahmeRettung.Rest(new File("klein.mp4.tmp"), 2_000, alt - 2000),
                schutz = new AufnahmeRettung.Rest(new File("schutz.mp4.tmp"), 900_000, alt - 9000),
                jung = new AufnahmeRettung.Rest(new File("jung.mp4.tmp"), 900_000, jetzt - 60_000),
                ohneZeit = new AufnahmeRettung.Rest(new File("ohne.mp4.tmp"), 0, 0),
                leer = new AufnahmeRettung.Rest(new File("leer.mp4.tmp"), 0, alt);
        List<AufnahmeRettung.Rest> alle = Arrays.asList(klein, neu, schutz, jung, ohneZeit, leer, mittel);
        HashSet<String> s = new HashSet<>(Collections.singletonList("schutz.mp4.tmp"));
        assertEquals(Arrays.asList(leer.datei, mittel.datei, klein.datei), AufnahmeRettung.zuLoeschen(alle, s, jetzt, 100_000));
        assertEquals(Collections.singletonList(leer.datei), AufnahmeRettung.zuLoeschen(alle, s, jetzt, 1_000_000));
        assertEquals(4, AufnahmeRettung.zuLoeschen(alle, s, jetzt, 0).size());
        long gb = 1024L * 1024 * 1024;
        assertEquals(gb / 20, AufnahmeRettung.resteGrenze(gb, false));
        assertEquals(gb / 2, AufnahmeRettung.resteGrenze(100 * gb, false));
        assertEquals(0, AufnahmeRettung.resteGrenze(100 * gb, true));
    }
}
