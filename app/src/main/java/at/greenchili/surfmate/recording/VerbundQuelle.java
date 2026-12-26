package at.greenchili.surfmate.recording;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * Liest das Inhaltsverzeichnis eines fertigen MP4 (0.1.43.55, „Clips verbinden“): je Spur Format, Zeiten, Stellen und
 * Größen. Öffnet nur zum Lesen, lädt keine Bilder. Reines Java ohne Android, darum mit echten Dateien testbar.
 * Alles Ungewohnte (Fragmente, mehrere Schnittlisten, Stellen außerhalb der Datei) ist {@link Unlesbar}.
 */
final class VerbundQuelle {

    static final class Unlesbar extends IOException {
        Unlesbar(String was) { super(was); }
    }

    /** Eine Bild- oder Tonspur. Zeiten in Takten der Spur, {@code zeit[n]} ist das Ende. */
    static final class Spur {
        boolean bild;
        String format = "";
        /** Ganzer stsd-Eintrag, wird unverändert übernommen. */
        byte[] eintrag;
        /** avcC/hvcC (SPS/PPS) bzw. AudioSpecificConfig; null = nicht gefunden. */
        byte[] kopf;
        byte[] matrix = new byte[36];
        int breite, hoehe, kanaele, rate;
        long takt;
        int n;
        long[] zeit, pos;
        int[] groesse, versatz;
        /** null = jedes Bild ist ein Schlüsselbild. */
        boolean[] key;
        /** Leerer Anfang in Film-Takten und übersprungene Takte der Spur (elst). */
        long leer, ab;

        boolean istKey(int i) { return key == null || key[i]; }
    }

    static final int MOOV_MAX = 48 * 1024 * 1024;
    private static final int STUECKE_MAX = 1_500_000;

    long laenge, filmTakt = 1000;
    byte[] ftyp;
    Spur bild, ton;

    private VerbundQuelle() { }

    static VerbundQuelle lesen(RandomAccessFile r) throws IOException {
        VerbundQuelle q = new VerbundQuelle();
        q.laenge = r.length();
        byte[] moov = null;
        byte[] h = new byte[16];
        for (long p = 0; p < q.laenge; ) {
            if (p + 8 > q.laenge) throw new Unlesbar("Rest");
            r.seek(p);
            r.readFully(h, 0, 8);
            ByteBuffer k = ByteBuffer.wrap(h);
            long g = k.getInt(0) & 0xFFFFFFFFL;
            String art = art(k, 4);
            if (g == 1) {
                r.readFully(h, 8, 8);
                g = k.getLong(8);
                if (g < 16) throw new Unlesbar(art);
            }
            if (g < 8 || g > q.laenge - p) throw new Unlesbar(art);
            if (art.equals("moof")) throw new Unlesbar("fragmentiert");
            if (art.equals("ftyp") && g <= 4096) q.ftyp = lies(r, p, (int) g);
            if (art.equals("moov")) {
                if (moov != null || g > MOOV_MAX) throw new Unlesbar("moov");
                moov = lies(r, p, (int) g);
            }
            p += g;
        }
        if (moov == null) throw new Unlesbar("kein Verzeichnis");
        try {
            q.moov(ByteBuffer.wrap(moov));
        } catch (IndexOutOfBoundsException | IllegalArgumentException | java.nio.BufferUnderflowException e) {
            throw new Unlesbar("Verzeichnis kaputt");
        }
        if (q.bild == null) throw new Unlesbar("kein Bild");
        return q;
    }

    private static byte[] lies(RandomAccessFile r, long p, int n) throws IOException {
        byte[] b = new byte[n];
        r.seek(p);
        r.readFully(b);
        return b;
    }

    private static String art(ByteBuffer b, int p) {
        char[] c = new char[4];
        for (int i = 0; i < 4; i++) c[i] = (char) (b.get(p + i) & 0xFF);
        return new String(c);
    }

    private interface Kiste { void da(String art, int von, int bis) throws IOException; }

    private static void kisten(ByteBuffer b, int von, int bis, Kiste k) throws IOException {
        int p = von;
        while (p + 8 <= bis) {
            int g = b.getInt(p);
            if (g < 8 || g > bis - p) throw new Unlesbar(art(b, p + 4));
            k.da(art(b, p + 4), p + 8, p + g);
            p += g;
        }
    }

    private void moov(ByteBuffer b) throws IOException {
        kisten(b, 8, b.limit(), (art, von, bis) -> {
            if (art.equals("mvex")) throw new Unlesbar("fragmentiert");
            if (art.equals("mvhd")) filmTakt = takt(b, von);
            if (art.equals("trak")) spur(b, von, bis);
        });
    }

    private static long takt(ByteBuffer b, int p) throws IOException {
        long t = b.getInt(p + (b.get(p) == 1 ? 20 : 12)) & 0xFFFFFFFFL;
        if (t == 0 || t > 10_000_000) throw new Unlesbar("Takt");
        return t;
    }

    /** Rohe Tabellen einer Spur: {Anfang, Ende} in {@code b}. */
    private static final class Tabellen { int[] stts, ctts, stss, stsc, stsz, stco, co64; String art = ""; }

    private void spur(ByteBuffer b, int von, int bis) throws IOException {
        Spur s = new Spur();
        Tabellen t = new Tabellen();
        kiste(b, von, bis, s, t);
        s.bild = t.art.equals("vide");
        if (!s.bild && !t.art.equals("soun")) return;             // Zeitspur, Untertitel: nicht nötig
        if (s.bild ? bild != null : ton != null) throw new Unlesbar("mehrere Spuren");
        fuellen(b, s, t);
        if (s.n == 0) { if (s.bild) throw new Unlesbar("kein Bild"); return; }
        if (s.bild) bild = s; else ton = s;
    }

    private void kiste(ByteBuffer b, int von, int bis, Spur s, Tabellen t) throws IOException {
        kisten(b, von, bis, (art, p, e) -> {
            int[] wo = {p, e};
            switch (art) {
                case "mdia": case "minf": case "stbl": case "edts": kiste(b, p, e, s, t); break;
                case "tkhd": for (int i = 0; i < 36; i++) s.matrix[i] = b.get(e - 44 + i); break;
                case "mdhd": s.takt = takt(b, p); break;
                case "hdlr": if (t.art.isEmpty()) t.art = art(b, p + 8); break;
                case "elst": schnitt(b, p, s); break;
                case "stsd": format(b, p, e, s); break;
                case "stts": t.stts = wo; break;
                case "ctts": t.ctts = wo; break;
                case "stss": t.stss = wo; break;
                case "stsc": t.stsc = wo; break;
                case "stsz": t.stsz = wo; break;
                case "stco": t.stco = wo; break;
                case "co64": t.co64 = wo; break;
                default:
            }
        });
    }

    private static void schnitt(ByteBuffer b, int p, Spur s) throws IOException {
        boolean lang = b.get(p) == 1;
        int n = b.getInt(p + 4), o = p + 8;
        boolean inhalt = false;
        for (int i = 0; i < n; i++, o += lang ? 20 : 12) {
            long dauer = lang ? b.getLong(o) : b.getInt(o) & 0xFFFFFFFFL;
            long ab = lang ? b.getLong(o + 8) : b.getInt(o + 4);
            if (ab == -1 && !inhalt) s.leer += dauer;
            else if (ab >= 0 && !inhalt) { s.ab = ab; inhalt = true; }
            else throw new Unlesbar("Schnittliste");
        }
    }

    private static void format(ByteBuffer b, int p, int e, Spur s) throws IOException {
        if (b.getInt(p + 4) != 1) throw new Unlesbar("mehrere Formate");
        int a = p + 8, g = b.getInt(a);
        if (g < 16 || g > e - a) throw new Unlesbar("stsd");
        s.eintrag = new byte[g];
        for (int i = 0; i < g; i++) s.eintrag[i] = b.get(a + i);
        s.format = art(b, a + 4);
        ByteBuffer x = ByteBuffer.wrap(s.eintrag);
        switch (s.format) {
            case "avc1": case "avc3": case "hvc1": case "hev1":
                s.breite = x.getShort(32) & 0xFFFF;
                s.hoehe = x.getShort(34) & 0xFFFF;
                kisten(x, 86, g, (art, von, bis) -> {
                    if (art.equals("avcC") || art.equals("hvcC")) s.kopf = Arrays.copyOfRange(s.eintrag, von, bis);
                });
                break;
            case "mp4a":
                if (x.getShort(16) != 0) throw new Unlesbar("Tonformat");
                s.kanaele = x.getShort(24) & 0xFFFF;
                s.rate = x.getInt(32) >>> 16;
                kisten(x, 36, g, (art, von, bis) -> {
                    if (art.equals("esds")) s.kopf = tonKopf(s.eintrag, von + 4, bis);
                });
                break;
            default:
        }
    }

    /** AudioSpecificConfig (Kennung 5) aus dem esds; null, wenn es ihn nicht gibt. */
    private static byte[] tonKopf(byte[] b, int p, int bis) {
        while (p < bis) {
            int art = b[p++] & 0xFF, n = 0;
            for (int i = 0; i < 4; i++) {
                int x = b[p++];
                n = (n << 7) | (x & 0x7F);
                if ((x & 0x80) == 0) break;
            }
            if (art == 3) {
                int f = b[p + 2];
                p += 3 + ((f & 0x80) != 0 ? 2 : 0) + ((f & 0x40) != 0 ? 1 + (b[p + 3] & 0xFF) : 0) + ((f & 0x20) != 0 ? 2 : 0);
            } else if (art == 4) {
                p += 13;
            } else if (art == 5) {
                return n > 0 && p + n <= bis ? Arrays.copyOfRange(b, p, p + n) : null;
            } else {
                p += n;
            }
        }
        return null;
    }

    private void fuellen(ByteBuffer b, Spur s, Tabellen t) throws IOException {
        if (s.takt == 0 || s.eintrag == null || t.stts == null || t.stsc == null || t.stsz == null
                || (t.stco == null) == (t.co64 == null)) throw new Unlesbar("Tabelle fehlt");
        int gleich = b.getInt(t.stsz[0] + 4), n = b.getInt(t.stsz[0] + 8);
        if (n < 0 || n > STUECKE_MAX || (gleich == 0 && 12L + 4L * n > t.stsz[1] - t.stsz[0])) throw new Unlesbar("stsz");
        s.n = n;
        s.groesse = new int[n];
        for (int i = 0; i < n; i++) {
            s.groesse[i] = gleich != 0 ? gleich : b.getInt(t.stsz[0] + 12 + 4 * i);
            if (s.groesse[i] < 0) throw new Unlesbar("stsz");
        }
        s.zeit = new long[n + 1];
        int i = 0;
        for (int z = 0, m = anzahl(b, t.stts, 8); z < m; z++) {
            int w = b.getInt(t.stts[0] + 8 + 8 * z);
            long d = b.getInt(t.stts[0] + 12 + 8 * z) & 0xFFFFFFFFL;
            if (w < 0 || w > n - i) throw new Unlesbar("stts");
            for (; w > 0; w--, i++) s.zeit[i + 1] = s.zeit[i] + d;
        }
        if (i != n) throw new Unlesbar("stts");
        if (t.ctts != null) {
            s.versatz = new int[n];
            i = 0;
            for (int z = 0, m = anzahl(b, t.ctts, 8); z < m; z++) {
                int w = b.getInt(t.ctts[0] + 8 + 8 * z), d = b.getInt(t.ctts[0] + 12 + 8 * z);
                if (w < 0 || w > n - i) throw new Unlesbar("ctts");
                for (; w > 0; w--) s.versatz[i++] = d;
            }
            if (i != n) throw new Unlesbar("ctts");
            boolean leer = true;
            for (int x : s.versatz) if (x != 0) { leer = false; break; }
            if (leer) s.versatz = null;
        }
        if (t.stss != null) {
            s.key = new boolean[n];
            for (int z = 0, m = anzahl(b, t.stss, 4); z < m; z++) {
                int k = b.getInt(t.stss[0] + 8 + 4 * z);
                if (k < 1 || k > n) throw new Unlesbar("stss");
                s.key[k - 1] = true;
            }
        }
        boolean gross = t.co64 != null;
        int[] c = gross ? t.co64 : t.stco;
        int bloecke = anzahl(b, c, gross ? 8 : 4), regeln = anzahl(b, t.stsc, 12), regel = -1;
        s.pos = new long[n];
        i = 0;
        for (int block = 1; block <= bloecke && i < n; block++) {
            while (regel + 1 < regeln && b.getInt(t.stsc[0] + 8 + 12 * (regel + 1)) <= block) regel++;
            if (regel < 0) throw new Unlesbar("stsc");
            int je = b.getInt(t.stsc[0] + 12 + 12 * regel);
            if (je < 1 || je > n - i) throw new Unlesbar("stsc");
            long p = gross ? b.getLong(c[0] + 8 * block) : b.getInt(c[0] + 4 + 4 * block) & 0xFFFFFFFFL;
            for (; je > 0; je--, i++) {
                if (p < 0 || p > laenge - s.groesse[i]) throw new Unlesbar("Stelle außerhalb");
                s.pos[i] = p;
                p += s.groesse[i];
            }
        }
        if (i != n) throw new Unlesbar("stco");
    }

    private static int anzahl(ByteBuffer b, int[] wo, int breite) throws IOException {
        long n = b.getInt(wo[0] + 4);
        if (n < 0 || 8 + n * breite > wo[1] - wo[0]) throw new Unlesbar("Tabelle");
        return (int) n;
    }
}
