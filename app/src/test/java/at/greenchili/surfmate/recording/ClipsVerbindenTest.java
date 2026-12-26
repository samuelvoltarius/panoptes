package at.greenchili.surfmate.recording;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Clips verbinden (0.1.43.55) mit echten kleinen MP4 aus ffmpeg (test/resources/verbinden, 15 Bilder je s):
 * ton1 2 s, ton2 1,4 s, stumm 2 s, kurzton 2 s Bild + 1 s Ton, b1/b2 mit B-Bildern, takt mit anderem Bildtakt.
 */
public class ClipsVerbindenTest {

    @Rule public TemporaryFolder ordner = new TemporaryFolder();
    private final List<RandomAccessFile> offen = new ArrayList<>();

    @Before public void vorher() { VerbundAuftrag.zuruecksetzen(); }

    @After public void zu() throws IOException {
        for (RandomAccessFile r : offen) r.close();
        VerbundAuftrag.zuruecksetzen();
    }

    private static File quelle(String name) {
        File f = new File("src/test/resources/verbinden/" + name + ".mp4");
        return f.isFile() ? f : new File("app/src/test/resources/verbinden/" + name + ".mp4");
    }

    private VerbundQuelle lies(File f) throws IOException {
        RandomAccessFile r = new RandomAccessFile(f, "r");
        offen.add(r);
        return VerbundQuelle.lesen(r);
    }

    private List<VerbundQuelle> lies(String... namen) throws IOException {
        List<VerbundQuelle> l = new ArrayList<>();
        for (String n : namen) l.add(lies(quelle(n)));
        return l;
    }

    private static byte[] stueck(File f, VerbundQuelle.Spur s, int i) throws IOException {
        byte[] b = new byte[s.groesse[i]];
        try (RandomAccessFile r = new RandomAccessFile(f, "r")) {
            r.seek(s.pos[i]);
            r.readFully(b);
        }
        return b;
    }

    /** Verbindet, liest das Ergebnis neu und prüft, was immer gelten muss. */
    private VerbundQuelle verbinde(String... namen) throws IOException {
        int ab = offen.size();
        List<VerbundQuelle> q = lies(namen);
        VerbundPlan p = VerbundPlan.planen(q);
        assertNull(p.grund);
        File ziel = ordner.newFile();
        VerbundDatei.schreiben(offen.subList(ab, ab + namen.length), q, p, ziel, b -> { });
        VerbundDatei.pruefen(ziel, p);
        VerbundQuelle e = lies(ziel);
        for (int i = 0; i < e.bild.n; i++) {
            assertTrue("streng steigend", e.bild.zeit[i + 1] > e.bild.zeit[i]);
            int k = p.bild.clip[i], nr = p.bild.nr[i];
            assertArrayEquals("Bild " + i, stueck(quelle(namen[k]), q.get(k).bild, nr), stueck(ziel, e.bild, i));
            assertEquals(q.get(k).bild.istKey(nr), e.bild.istKey(i));
            if (nr == 0) {
                assertTrue("Schlüsselbild am Anfang", e.bild.istKey(i));
                assertEquals(p.grenzen[k], e.bild.zeit[i]);
            }
        }
        for (int i = 0; e.ton != null && i < e.ton.n; i++) {
            assertTrue(e.ton.zeit[i + 1] > e.ton.zeit[i]);
            int k = p.ton.clip[i];
            byte[] soll = k < 0 ? p.stille : stueck(quelle(namen[k]), q.get(k).ton, p.ton.nr[i]);
            assertArrayEquals("Ton " + i, soll, stueck(ziel, e.ton, i));
        }
        return e;
    }

    // ---------------------------------------------------------------- Verbinden

    @Test
    public void dreiMitTonLueckenlosUndSynchron() throws Exception {
        VerbundQuelle e = verbinde("ton1", "ton2", "ton1");
        assertEquals(81, e.bild.n);
        assertEquals(5400, e.bild.zeit[e.bild.n] * 1000 / e.bild.takt);
        long ton = e.ton.zeit[e.ton.n] * 1000 / e.ton.takt;
        assertTrue("Ton so lang wie Bild: " + ton, Math.abs(ton - 5400) <= 22);
        // Lücken im Ton höchstens ein Tonstück
        for (int i = 0; i < e.ton.n; i++) assertTrue(e.ton.zeit[i + 1] - e.ton.zeit[i] <= 2048);
    }

    @Test
    public void tonBleibtBeiSeinemBildAuchNachVielenClips() throws Exception {
        String[] n = new String[20];
        Arrays.fill(n, "ton2");
        List<VerbundQuelle> q = lies(n);
        VerbundPlan p = VerbundPlan.planen(q);
        assertNull(p.grund);
        for (int k = 0; k < 20; k++) {
            int i = 0;
            while (p.ton.clip[i] != k) i++;
            double bild = p.grenzen[k] / (double) p.bild.takt, ton = p.ton.zeit[i] / (double) p.ton.takt;
            assertTrue("Clip " + k + ": " + (ton - bild), Math.abs(ton - bild) < 0.022);
        }
    }

    @Test
    public void gemischtMitUndOhneTonBekommtStille() throws Exception {
        VerbundQuelle e = verbinde("stumm", "ton1", "stumm");
        assertEquals(6000, e.bild.zeit[e.bild.n] * 1000 / e.bild.takt);
        assertTrue(Math.abs(e.ton.zeit[e.ton.n] * 1000 / e.ton.takt - 6000) <= 22);
        assertEquals("beginnt bei 0", 0, e.ton.leer);
        verbinde("stereo", "stumm");
    }

    @Test
    public void kurzerTonWirdAufgefuellt() throws Exception {
        List<VerbundQuelle> q = lies("kurzton", "ton1");
        VerbundPlan p = VerbundPlan.planen(q);
        int still = 0;
        for (int i = 0; i < p.ton.n; i++) if (p.ton.clip[i] < 0) still++;
        assertTrue("rund eine Sekunde: " + still, still >= 45 && still <= 48);
        verbinde("kurzton", "ton1");
    }

    @Test
    public void alleOhneTonBleibtOhneTon() throws Exception { assertNull(verbinde("stumm", "stumm").ton); }

    @Test
    public void bBilderH265UndAndererTakt() throws Exception {
        VerbundQuelle e = verbinde("b1", "b2");
        assertTrue(e.bild.versatz != null && e.bild.ab == e.bild.versatz[0]);
        assertEquals("hvc1", verbinde("h265", "h265").bild.format);
        assertEquals(4400, 1000 * verbinde("ton1", "takt", "ton2").bild.zeit[66] / 15360);
    }

    // ---------------------------------------------------------------- Absagen

    @Test
    public void passtNichtZusammen() throws Exception {
        String[][] f = {{"ton1", "gross", VerbundPlan.AUFLOESUNG}, {"ton1", "h265", VerbundPlan.CODEC},
                {"ton1", "stereo", VerbundPlan.TON}, {"ton1", "ton44", VerbundPlan.TON}, {"stumm", "b1", VerbundPlan.BILDKOPF}};
        for (String[] x : f) {
            VerbundPlan p = VerbundPlan.planen(lies(x[0], x[1]));
            assertEquals(x[1], x[2], p.grund);
            assertEquals(1, p.grundClip);
        }
        assertEquals(VerbundPlan.ZU_WENIGE, VerbundPlan.planen(lies("ton1")).grund);
        assertEquals(VerbundPlan.ZU_VIELE,
                VerbundPlan.planen(new ArrayList<>(Collections.nCopies(21, lies("stumm").get(0)))).grund);
    }

    @Test
    public void grenzenUndSchluesselbild() throws Exception {
        List<VerbundQuelle> q = lies("stumm", "stumm");
        q.get(1).laenge = VerbundPlan.MAX_BYTES;
        assertEquals(VerbundPlan.ZU_GROSS, VerbundPlan.planen(q).grund);
        q = lies("stumm", "stumm");
        q.get(1).bild.zeit[q.get(1).bild.n] = 3601L * q.get(1).bild.takt;
        assertEquals(VerbundPlan.ZU_LANG, VerbundPlan.planen(q).grund);
        q = lies("stumm", "stumm");
        q.get(1).bild.key[0] = false;
        assertEquals(VerbundPlan.SCHLUESSELBILD, VerbundPlan.planen(q).grund);
    }

    @Test
    public void springendeZeitenWerdenStrengSteigend() throws Exception {
        List<VerbundQuelle> q = lies("stumm", "stumm");
        VerbundQuelle.Spur v = q.get(0).bild;
        v.zeit[5] = v.zeit[4];                       // zwei Bilder mit gleicher Zeit
        v.zeit[v.n] = v.zeit[v.n - 1];               // letztes Bild ohne Dauer
        VerbundPlan p = VerbundPlan.planen(q);
        for (int i = 0; i < p.bild.n; i++) assertTrue(p.bild.zeit[i + 1] > p.bild.zeit[i]);
        assertEquals("übliche Bilddauer", 2000, p.grenzen[1] * 1000 / p.bild.takt);
        v.zeit[v.n] = v.zeit[v.n - 1] + 900L * v.takt;   // unsinnig lange Dauer des letzten Bilds
        assertEquals(2000, VerbundPlan.planen(q).grenzen[1] * 1000 / v.takt);
    }

    @Test
    public void andererTonOhneStilleWirdBeimMischenAbgelehnt() throws Exception {
        List<VerbundQuelle> q = lies("ton1", "stumm");
        q.get(0).ton.kopf = new byte[]{0x2B, (byte) 0x8A, 0x08, 0x00};     // HE-AAC
        assertEquals(VerbundPlan.TON_GEMISCHT, VerbundPlan.planen(q).grund);
        assertNull(VerbundPlan.stille(new byte[]{0x11}));
        assertEquals(4, VerbundPlan.stille(new byte[]{0x11, (byte) 0x88}).length);
        assertEquals(6, VerbundPlan.stille(new byte[]{0x11, (byte) 0x90}).length);
    }

    @Test
    public void kaputteDateienSindUnlesbarNieEinAbsturz() throws Exception {
        try { lies("fragment"); fail(); } catch (VerbundQuelle.Unlesbar gut) { }
        byte[] b = Files.readAllBytes(quelle("ton1").toPath());
        int gelesen = 0;
        java.util.Random z = new java.util.Random(7);
        for (int i = 0; i < 1500; i++) {
            byte[] c = i % 3 == 0 ? Arrays.copyOf(b, z.nextInt(b.length)) : b.clone();
            for (int j = 0; j < 4 && c.length > 0 && i % 3 != 0; j++) c[c.length - 1 - z.nextInt(Math.min(c.length, 4000))] = (byte) z.nextInt();
            File f = new File(ordner.getRoot(), "kaputt.mp4");
            Files.write(f.toPath(), c);
            try (RandomAccessFile r = new RandomAccessFile(f, "r")) {
                VerbundPlan.planen(Arrays.asList(VerbundQuelle.lesen(r), VerbundQuelle.lesen(r)));
                gelesen++;
            } catch (IOException erwartet) { }
        }
        assertTrue(gelesen < 1500);
    }

    // ---------------------------------------------------------------- Auftrag

    private class Welt implements VerbundAuftrag.Umgebung {
        long frei = 100L << 30, reserviert, notreserve = 1L << 30, verbunden;
        boolean steht = true;
        int schlaf;
        long bremse;
        File fertig;
        Runnable beimSchlafen = () -> { };
        @Override public boolean steht() { return steht; }
        @Override public File ziel() { return ordner.getRoot(); }
        @Override public List<File> ordner() { return Collections.singletonList(ordner.getRoot()); }
        @Override public long verbunden() { return verbunden; }
        @Override public long frei() { return frei; }
        @Override public long reserviert() { return reserviert; }
        @Override public long notreserve() { return notreserve; }
        @Override public long gesamt() { return 128L << 30; }
        @Override public void fertig(File f) { fertig = f; }
        @Override public void schlafe(long ms) { schlaf++; if (steht) bremse += ms; beimSchlafen.run(); }
    }

    private File clip(String quelle, String name) throws IOException {
        File f = new File(ordner.getRoot(), name);
        Files.copy(quelle(quelle).toPath(), f.toPath());
        return f;
    }

    private int reste() {
        return ordner.getRoot().list((d, n) -> n.endsWith(".tmp")).length;
    }

    @Test
    public void auftragSchreibtNeuenEintragUndLaesstOriginaleInRuhe() throws Exception {
        List<File> c = Arrays.asList(clip("ton2", "cam_20260301_101500.mp4"), clip("ton1", "cam_20260301_101300.mp4"));
        byte[] vorher = Files.readAllBytes(c.get(0).toPath());
        long zeit = c.get(0).lastModified();
        Welt w = new Welt();
        assertNull(VerbundAuftrag.starten(c, w));
        for (int i = 0; i < 500 && VerbundAuftrag.stand().laeuft(); i++) Thread.sleep(10);
        assertEquals("fertig", VerbundAuftrag.stand().zustand);
        assertEquals("ältester zuerst", "verbunden_20260301_101300.mp4", VerbundAuftrag.stand().datei);
        assertEquals(51, lies(w.fertig).bild.n);
        assertArrayEquals(vorher, Files.readAllBytes(c.get(0).toPath()));
        assertEquals(zeit, c.get(0).lastModified());
        assertEquals(0, reste());
        VerbundAuftrag.ausfuehren(Arrays.asList(c.get(1), c.get(0)), w);
        assertEquals("nichts überschrieben", "verbunden_20260301_101300_2.mp4", VerbundAuftrag.stand().datei);
    }

    private String laufe(Welt w, File... c) {
        VerbundAuftrag.ausfuehren(Arrays.asList(c), w);
        assertNull(w.fertig);
        assertEquals("eigener Rest weg", 0, reste());
        return VerbundAuftrag.stand().grund;
    }

    @Test
    public void platzWirdVorherGeprueftUndNieFreigeloescht() throws Exception {
        File a = clip("stumm", "cam_20260301_101300.mp4"), b = clip("stumm", "cam_20260301_101500.mp4");
        File fremd = new File(ordner.getRoot(), "cam_20260301_120000.mp4.tmp");
        Welt w = new Welt();
        w.frei = w.notreserve;
        assertEquals("platz", laufe(w, a, b));
        w = new Welt();
        w.reserviert = w.frei;
        assertEquals("reserviert", laufe(w, a, b));
        w = new Welt();
        w.verbunden = VerbundAuftrag.SUMME_MAX;
        assertEquals("summe", laufe(w, a, b));
        assertTrue(a.isFile() && b.isFile());
        assertTrue(fremd.createNewFile());
        w = new Welt();
        VerbundAuftrag.ausfuehren(Arrays.asList(a, clip("gross", "cam_20260301_101700.mp4")), w);
        assertEquals("aufloesung", VerbundAuftrag.stand().grund);
        assertEquals("cam_20260301_101700.mp4", VerbundAuftrag.stand().datei);
        assertTrue("fremde angefangene Aufnahme bleibt", fremd.exists());
    }

    @Test
    public void vorpruefungLehntFalschesAb() throws Exception {
        File a = clip("stumm", "cam_20260301_101300.mp4"), b = clip("stumm", "event_20260301_101500.mp4");
        assertNull(VerbundAuftrag.vorpruefen(Arrays.asList(a, b)));
        assertEquals("doppelt", VerbundAuftrag.vorpruefen(Arrays.asList(a, a)));
        assertEquals("ereignis", VerbundAuftrag.vorpruefen(Arrays.asList(a, clip("stumm", "ereignis_20260301_101500.mp4"))));
        assertEquals("unlesbar", VerbundAuftrag.vorpruefen(Arrays.asList(a, new File(ordner.getRoot(), "cam_20260301_111111.mp4"))));
        assertEquals("unlesbar", VerbundAuftrag.vorpruefen(Arrays.asList(a, clip("stumm", "cam_20260301_101900.mp4.tmp"))));
        assertEquals("zu_wenige", VerbundAuftrag.vorpruefen(Collections.singletonList(a)));
        Welt w = new Welt();
        w.steht = false;
        assertEquals("faehrt", VerbundAuftrag.starten(Arrays.asList(a, b), w));
        assertEquals("aus", VerbundAuftrag.stand().zustand);
    }

    /** Zwei Clips mit zusammen über 2,5 MB, damit Bremse und Pause greifen. */
    private File[] grosse() throws Exception {
        File[] c = {clip("stumm", "cam_20260301_101300.mp4"), clip("stumm", "cam_20260301_101500.mp4")};
        for (File f : c) {                           // erstes Bild künstlich groß: Daten hinten anhängen
            byte[] b = Files.readAllBytes(f.toPath());
            VerbundQuelle.Spur s = lies(f).bild;
            java.nio.ByteBuffer x = java.nio.ByteBuffer.wrap(b);
            int stsz = finde(b, "stsz"), stco = finde(b, "stco"), stsc = finde(b, "stsc"), n = s.n, neu = 3 << 20;
            assertTrue(stsz > 0 && stco > 0 && x.getInt(stsz + 12) == n);
            x.putInt(stsz + 16, neu);
            x.putInt(stco + 12, b.length + 8);
            assertTrue(x.getInt(stsc + 8) >= 1);
            byte[] lang = Arrays.copyOf(b, b.length + 8 + neu + 200_000);
            java.nio.ByteBuffer.wrap(lang).putInt(b.length, 8 + neu + 200_000);
            System.arraycopy("mdat".getBytes("US-ASCII"), 0, lang, b.length + 4, 4);
            Files.write(f.toPath(), lang);
        }
        return c;
    }

    private static int finde(byte[] b, String art) {
        for (int i = 0; i + 4 < b.length; i++) {
            if (b[i] == art.charAt(0) && b[i + 1] == art.charAt(1) && b[i + 2] == art.charAt(2) && b[i + 3] == art.charAt(3)) return i;
        }
        return -1;
    }

    @Test
    public void losfahrenPausiertUndAbbrechenRaeumtAuf() throws Exception {
        File[] c = grosse();
        Welt w = new Welt();
        boolean[] gewartet = {false};
        w.beimSchlafen = () -> {
            if (!w.steht) {
                gewartet[0] |= VerbundAuftrag.stand().zustand.equals("wartet");
                File rest = new File(ordner.getRoot(), ordner.getRoot().list((d, n) -> n.endsWith(".tmp"))[0]);
                assertTrue("Rest ist geschützt", VerbundAuftrag.schreibt(rest));
                assertEquals("laeuft_schon", VerbundAuftrag.starten(Arrays.asList(c), w));
                w.steht = true;
            } else if (w.schlaf < 3) {
                w.steht = false;
            }
        };
        VerbundAuftrag.ausfuehren(Arrays.asList(c), w);
        assertTrue(gewartet[0]);
        assertEquals("fertig", VerbundAuftrag.stand().zustand);
        assertTrue("gebremst: " + w.bremse, w.bremse > 300);   // 5 MB zu 10 MB/s, abzüglich Schreibzeit

        Welt x = new Welt();
        x.beimSchlafen = VerbundAuftrag::abbrechen;
        assertNull(laufe(x, c));
        assertEquals("abgebrochen", VerbundAuftrag.stand().zustand);
    }

    @Test
    public void geaenderteQuelleVerwirftDasErgebnis() throws Exception {
        File[] c = grosse();
        Welt w = new Welt();
        w.beimSchlafen = () -> c[1].setLastModified(1_000_000_000_000L);
        assertEquals("veraendert", laufe(w, c));
    }

    @Test
    public void jederGrundHatTextInAllenSprachen() throws Exception {
        String web = new File("src/main/assets/web").isDirectory() ? "src/main/assets/web/" : "app/src/main/assets/web/";
        String js = new String(Files.readAllBytes(new File(web + "shared/clips-verbinden.js").toPath()), "UTF-8");
        for (String g : VerbundAuftrag.kennworte()) assertTrue(g, js.contains("'" + g + "'"));
        for (String l : new String[]{"de", "en", "fr", "it", "nl"}) {
            org.json.JSONObject e = new org.json.JSONObject(new String(
                    Files.readAllBytes(new File(web + "i18n/" + l + ".json").toPath()), "UTF-8")).getJSONObject("events");
            for (String g : VerbundAuftrag.kennworte()) assertFalse(l + " " + g, e.optString("verb_grund_" + g).isEmpty());
        }
    }
}
