package at.greenchili.surfmate.surveillance;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/** Kleiner unabhängiger MP4-Leser für Tests: Kisten, Spuren und Stücke. */
public final class Mp4TestLeser {
    public static final class Spur {
        public boolean bild;
        public int takt, breite, hoehe;
        public byte[] eintrag;          // stsd-Eintrag
        public final List<Long> pos = new ArrayList<>();
        public final List<Integer> groesse = new ArrayList<>();
        public final List<Long> zeit = new ArrayList<>();
        public final List<Integer> keys = new ArrayList<>();   // ab 1
        public long versatz;            // leerer Anfang, in Film-Takten
    }

    public final byte[] b;
    public final List<Spur> spuren = new ArrayList<>();
    public final List<String> reihenfolge = new ArrayList<>();
    public int mdatAb, mdatBis;

    public Mp4TestLeser(byte[] b) {
        this.b = b;
        kisten(0, b.length, true);
    }

    private long u32(int p) { return ByteBuffer.wrap(b).getInt(p) & 0xFFFFFFFFL; }
    private Spur s() { return spuren.get(spuren.size() - 1); }

    private void kisten(int von, int bis, boolean oben) {
        int p = von;
        while (p + 8 <= bis) {
            long g = u32(p);
            int k = 8;
            if (g == 1) { g = ByteBuffer.wrap(b).getLong(p + 8); k = 16; }
            String art = new String(b, p + 4, 4, java.nio.charset.StandardCharsets.ISO_8859_1);
            if (g < k || p + g > bis) throw new IllegalStateException("Kiste " + art + " kaputt bei " + p);
            if (oben) reihenfolge.add(art);
            kiste(art, p + k, (int) (p + g));
            p += (int) g;
        }
        if (p != bis) throw new IllegalStateException("Rest hinter der letzten Kiste");
    }

    private void kiste(String art, int p, int bis) {
        switch (art) {
            case "mdat": mdatAb = p; mdatBis = bis; break;
            case "trak": spuren.add(new Spur()); kisten(p, bis, false); break;
            case "moov": case "mdia": case "minf": case "stbl": case "edts": kisten(p, bis, false); break;
            case "elst": if (u32(p + 12) == 0xFFFFFFFFL) s().versatz = u32(p + 8); break;
            case "tkhd": s().breite = (int) (u32(bis - 8) >> 16); s().hoehe = (int) (u32(bis - 4) >> 16); break;
            case "mdhd": s().takt = (int) u32(p + 12); break;
            case "hdlr": if (b[p + 8] == 'v') s().bild = true; break;
            case "stsd": s().eintrag = java.util.Arrays.copyOfRange(b, p + 8, bis); break;
            case "stts": {
                long t = 0;
                for (int i = 0, n = (int) u32(p + 4); i < n; i++)
                    for (long j = u32(p + 8 + 8 * i); j > 0; j--) { s().zeit.add(t); t += u32(p + 12 + 8 * i); }
                break;
            }
            case "stss": for (int i = 0, n = (int) u32(p + 4); i < n; i++) s().keys.add((int) u32(p + 8 + 4 * i)); break;
            case "stsz": for (int i = 0, n = (int) u32(p + 8); i < n; i++) s().groesse.add((int) u32(p + 12 + 4 * i)); break;
            case "stsc": stsc = p; break;
            case "stco": case "co64": stco = p; co64 = art.equals("co64"); break;
            default:
        }
        if (stsc > 0 && stco > 0 && !s().groesse.isEmpty()) {
            int bloecke = (int) u32(stco + 4), regeln = (int) u32(stsc + 4), nr = 0;
            for (int c = 1, r = 0; c <= bloecke; c++) {
                while (r + 1 < regeln && u32(stsc + 8 + 12 * (r + 1)) <= c) r++;
                long pos = co64 ? ByteBuffer.wrap(b).getLong(stco + 8 * c) : u32(stco + 4 + 4 * c);
                for (long j = u32(stsc + 12 + 12 * r); j > 0; j--) { s().pos.add(pos); pos += s().groesse.get(nr++); }
            }
            stsc = stco = 0;
        }
    }

    private int stsc, stco;
    private boolean co64;

    public byte[] stueck(Spur s, int i) {
        int p = (int) (long) s.pos.get(i);
        return java.util.Arrays.copyOfRange(b, p, p + s.groesse.get(i));
    }

    /** Inhalt einer Kiste irgendwo im Bereich (z. B. avcC im stsd-Eintrag). */
    public static byte[] suche(byte[] in, String art) {
        for (int i = 4; i + 4 <= in.length; i++) {
            if (new String(in, i, 4, java.nio.charset.StandardCharsets.ISO_8859_1).equals(art)) {
                int g = ByteBuffer.wrap(in).getInt(i - 4);
                return java.util.Arrays.copyOfRange(in, i + 4, i - 4 + g);
            }
        }
        return null;
    }
}
