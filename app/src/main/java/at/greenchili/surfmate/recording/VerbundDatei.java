package at.greenchili.surfmate.recording;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Schreibt das verbundene Video nach {@link VerbundPlan} (0.1.43.55). Bilder und Ton werden Byte für Byte kopiert, in
 * der Reihenfolge der Quelldatei; neu ist nur das Inhaltsverzeichnis. Es kommt zuletzt: bricht es vorher ab, ist die
 * Datei klar unfertig und kann nie als Aufnahme durchgehen.
 */
final class VerbundDatei {

    /** Rückmeldung je Block. */
    interface Lauf {
        /** Bisher kopierte Bytes; wirft, wenn abgebrochen wurde. Darf bremsen. */
        void kopiert(long bytes) throws IOException;
    }

    private static final int PUFFER = 256 * 1024;
    /** Stille wird in Blöcken von höchstens einer Sekunde zwischen die Bilder gelegt (sonst weite Sprünge beim Abspielen). */
    private static final int FILM_TAKT = 1000;

    private VerbundDatei() { }

    static void schreiben(List<RandomAccessFile> quellen, List<VerbundQuelle> q, VerbundPlan p, File ziel, Lauf lauf)
            throws IOException {
        long[] vPos = new long[p.bild.n], aPos = new long[p.ton == null ? 0 : p.ton.n];
        byte[] puffer = new byte[PUFFER];
        try (RandomAccessFile w = new RandomAccessFile(ziel, "rw")) {
            w.setLength(0);
            byte[] ftyp = q.get(0).ftyp;
            w.write(ftyp != null ? ftyp : kiste("ftyp", o -> { o.writeBytes("isom"); o.writeInt(0x200); o.writeBytes("isommp42"); }));
            long mdat = w.getFilePointer();
            w.writeInt(1);
            w.writeBytes("mdat");
            w.writeLong(16);
            long aus = mdat + 16, kopiert = 0;
            int v = 0, a = 0;
            for (int k = 0; k < q.size(); k++) {
                VerbundQuelle c = q.get(k);
                int v1 = v, a1 = a;
                while (v1 < p.bild.n && p.bild.clip[v1] == k) v1++;
                long bis = p.grenzen[k + 1];
                while (a1 < aPos.length && (p.ton.clip[a1] == k
                        || (p.ton.clip[a1] < 0 && p.ton.zeit[a1] * (double) p.bild.takt < bis * (double) p.ton.takt))) a1++;
                // Stücke dieses Clips nach ihrer Stelle in der Quelle: hält Bild und Ton verschränkt wie aufgenommen
                long[] folge = new long[v1 - v + a1 - a];
                int n = 0;
                for (int i = v; i < v1; i++) folge[n++] = (c.bild.pos[p.bild.nr[i]] << 22) | (i - v);
                int bilder = v1 - v;
                for (int i = a; i < a1; i++) {
                    if (p.ton.clip[i] >= 0) folge[n++] = (c.ton.pos[p.ton.nr[i]] << 22) | (bilder + i - a);
                }
                Arrays.sort(folge, 0, n);
                int still = a;
                long von = -1, laenge = 0;                       // offener Kopierlauf
                RandomAccessFile r = quellen.get(k);
                for (int j = 0; j <= n; j++) {
                    int x = j < n ? (int) (folge[j] & 0x3FFFFF) : -1;
                    boolean istBild = x >= 0 && x < bilder;
                    // Fällige Stille: eine Sekunde im Voraus, am Ende alles
                    double zeit = j == n ? Double.MAX_VALUE : istBild ? p.bild.zeit[v + x] / (double) p.bild.takt : -1;
                    while (still < a1 && p.ton.clip[still] >= 0) still++;
                    boolean faellig = still < a1 && zeit >= 0 && p.ton.zeit[still] / (double) p.ton.takt <= zeit;
                    long stelle = x < 0 ? -1 : istBild ? c.bild.pos[p.bild.nr[v + x]] : c.ton.pos[p.ton.nr[a + x - bilder]];
                    int groesse = x < 0 ? 0 : istBild ? c.bild.groesse[p.bild.nr[v + x]] : c.ton.groesse[p.ton.nr[a + x - bilder]];
                    if (von >= 0 && (faellig || stelle != von + laenge)) {
                        kopiert = kopieren(r, von, laenge, w, puffer, kopiert, lauf);
                        aus += laenge;
                        von = -1;
                        laenge = 0;
                    }
                    if (faellig) {
                        double grenze = zeit == Double.MAX_VALUE ? zeit : zeit + 1;
                        ByteArrayOutputStream block = new ByteArrayOutputStream();
                        for (; still < a1; still++) {
                            if (p.ton.clip[still] >= 0) continue;
                            if (p.ton.zeit[still] / (double) p.ton.takt > grenze) break;
                            aPos[still] = aus + block.size();
                            block.write(p.stille);
                        }
                        w.write(block.toByteArray());
                        aus += block.size();
                    }
                    if (x < 0) break;
                    if (von < 0) von = stelle;
                    if (istBild) vPos[v + x] = aus + laenge; else aPos[a + x - bilder] = aus + laenge;
                    laenge += groesse;
                }
                v = v1;
                a = a1;
            }
            if (v != p.bild.n || a != aPos.length) throw new IOException("Plan nicht aufgegangen");
            w.seek(mdat + 8);
            w.writeLong(aus - mdat);
            w.seek(aus);
            w.write(verzeichnis(q, p, vPos, aPos));
            w.getFD().sync();
        }
    }

    private static long kopieren(RandomAccessFile r, long von, long n, RandomAccessFile w, byte[] puffer, long kopiert,
                                 Lauf lauf) throws IOException {
        r.seek(von);
        while (n > 0) {
            int m = (int) Math.min(n, puffer.length);
            r.readFully(puffer, 0, m);
            w.write(puffer, 0, m);
            n -= m;
            kopiert += m;
            lauf.kopiert(kopiert);
        }
        return kopiert;
    }

    /** Liest das Ergebnis noch einmal und vergleicht es mit dem Plan. Wirft, wenn etwas nicht stimmt. */
    static void pruefen(File f, VerbundPlan p) throws IOException {
        VerbundQuelle e;
        try (RandomAccessFile r = new RandomAccessFile(f, "r")) { e = VerbundQuelle.lesen(r); }
        gleich(e.bild, p.bild);
        if ((e.ton == null) != (p.ton == null)) throw new IOException("Tonspur stimmt nicht");
        if (p.ton != null) gleich(e.ton, p.ton);
        for (int i = 0; i < p.bild.n; i++) {
            if (p.bild.nr[i] == 0 && !e.bild.istKey(i)) throw new IOException("Schlüsselbild fehlt");
        }
    }

    private static void gleich(VerbundQuelle.Spur a, VerbundPlan.Spur b) throws IOException {
        if (a.n != b.n) throw new IOException("Anzahl stimmt nicht");
        for (int i = 0; i <= a.n; i++) {
            if (a.zeit[i] != b.zeit[i] - b.zeit[0]) throw new IOException("Zeiten stimmen nicht");
        }
    }

    // ------------------------------------------------------------ Verzeichnis

    private interface Inhalt { void in(DataOutputStream o) throws IOException; }

    private static byte[] kiste(String art, Inhalt i) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream(), aus = new ByteArrayOutputStream();
        i.in(new DataOutputStream(b));
        DataOutputStream o = new DataOutputStream(aus);
        o.writeInt(8 + b.size());
        o.writeBytes(art);
        b.writeTo(o);
        return aus.toByteArray();
    }

    private static final byte[] MATRIX = new byte[36];
    static {
        MATRIX[1] = 1;
        MATRIX[17] = 1;
        MATRIX[32] = 0x40;
    }

    private static byte[] verzeichnis(List<VerbundQuelle> q, VerbundPlan p, long[] vPos, long[] aPos) throws IOException {
        long bildMs = ms(p.bild), tonMs = p.ton == null ? 0 : ms(p.ton) + p.ton.zeit[0] * FILM_TAKT / p.ton.takt;
        return kiste("moov", o -> {
            o.write(kiste("mvhd", b -> {
                b.writeInt(0); b.writeInt(0); b.writeInt(0);
                b.writeInt(FILM_TAKT); b.writeInt((int) Math.max(bildMs, tonMs));
                b.writeInt(0x10000); b.writeShort(0x100); b.writeShort(0); b.writeLong(0);
                b.write(MATRIX);
                b.write(new byte[24]);
                b.writeInt(3);
            }));
            o.write(spur(q, p.bild, q.get(0).bild, vPos, 1, p));
            if (p.ton != null) o.write(spur(q, p.ton, q.get(p.tonVorlage).ton, aPos, 2, p));
        });
    }

    private static long ms(VerbundPlan.Spur s) { return (s.zeit[s.n] - s.zeit[0]) * FILM_TAKT / s.takt; }

    private static byte[] spur(List<VerbundQuelle> q, VerbundPlan.Spur s, VerbundQuelle.Spur vorlage, long[] pos, int nr,
                               VerbundPlan p) throws IOException {
        boolean bild = vorlage.bild;
        long dauer = ms(s), leer = Math.round(s.zeit[0] * (double) FILM_TAKT / s.takt);
        int ab = vorlage.versatz == null ? 0 : vorlage.versatz[0];
        return kiste("trak", t -> {
            t.write(kiste("tkhd", b -> {
                b.writeInt(3); b.writeInt(0); b.writeInt(0); b.writeInt(nr); b.writeInt(0);
                b.writeInt((int) (leer + dauer)); b.writeLong(0);
                b.writeShort(0); b.writeShort(0); b.writeShort(bild ? 0 : 0x100); b.writeShort(0);
                b.write(vorlage.matrix);
                b.writeInt(vorlage.breite << 16); b.writeInt(vorlage.hoehe << 16);
            }));
            if (leer > 0 || ab != 0) {
                t.write(kiste("edts", e -> e.write(kiste("elst", b -> {
                    b.writeInt(0); b.writeInt(leer > 0 ? 2 : 1);
                    if (leer > 0) { b.writeInt((int) leer); b.writeInt(-1); b.writeInt(0x10000); }
                    b.writeInt((int) dauer); b.writeInt(ab); b.writeInt(0x10000);
                }))));
            }
            t.write(kiste("mdia", m -> {
                m.write(kiste("mdhd", b -> {
                    b.writeInt(0x1000000); b.writeLong(0); b.writeLong(0); b.writeInt((int) s.takt);
                    b.writeLong(s.zeit[s.n] - s.zeit[0]); b.writeShort(0x55C4); b.writeShort(0);
                }));
                m.write(kiste("hdlr", b -> {
                    b.writeInt(0); b.writeInt(0); b.writeBytes(bild ? "vide" : "soun");
                    b.write(new byte[12]);
                    b.writeBytes(bild ? "VideoHandle" : "SoundHandle"); b.writeByte(0);
                }));
                m.write(kiste("minf", n -> {
                    if (bild) n.write(kiste("vmhd", b -> { b.writeInt(1); b.writeLong(0); }));
                    else n.write(kiste("smhd", b -> b.writeLong(0)));
                    n.write(kiste("dinf", d -> d.write(kiste("dref", b -> {
                        b.writeInt(0); b.writeInt(1); b.writeInt(12); b.writeBytes("url "); b.writeInt(1);
                    }))));
                    n.write(kiste("stbl", b -> tabellen(b, q, s, vorlage, pos, p)));
                }));
            }));
        });
    }

    private static void tabellen(DataOutputStream o, List<VerbundQuelle> q, VerbundPlan.Spur s, VerbundQuelle.Spur vorlage,
                                 long[] pos, VerbundPlan p) throws IOException {
        o.write(kiste("stsd", b -> { b.writeInt(0); b.writeInt(1); b.write(vorlage.eintrag); }));
        long[] dauer = new long[s.n];
        for (int i = 0; i < s.n; i++) dauer[i] = s.zeit[i + 1] - s.zeit[i];
        laeufe(o, "stts", dauer);
        int[] groesse = new int[s.n];
        if (vorlage.bild) {
            boolean alle = true, versetzt = false;
            long[] versatz = new long[s.n];
            boolean[] key = new boolean[s.n];
            for (int i = 0; i < s.n; i++) {
                VerbundQuelle.Spur v = q.get(s.clip[i]).bild;
                key[i] = v.istKey(s.nr[i]);
                alle &= key[i];
                if (v.versatz != null) {
                    versatz[i] = Math.round(v.versatz[s.nr[i]] * (double) s.takt / v.takt);
                    versetzt = true;
                }
            }
            if (versetzt) laeufe(o, "ctts", versatz);
            if (!alle) {
                o.write(kiste("stss", b -> {
                    int n = 0;
                    for (boolean k : key) if (k) n++;
                    b.writeInt(0); b.writeInt(n);
                    for (int i = 0; i < key.length; i++) if (key[i]) b.writeInt(i + 1);
                }));
            }
        }
        for (int i = 0; i < s.n; i++) {
            VerbundQuelle c = s.clip[i] < 0 ? null : q.get(s.clip[i]);
            groesse[i] = c == null ? p.stille.length : (vorlage.bild ? c.bild : c.ton).groesse[s.nr[i]];
        }
        List<Long> stellen = new ArrayList<>();
        List<int[]> regeln = new ArrayList<>();                 // {erster Block, Stücke je Block}
        for (int i = 0; i < s.n; ) {
            int j = i + 1;
            while (j < s.n && pos[j] == pos[j - 1] + groesse[j - 1]) j++;
            stellen.add(pos[i]);
            if (regeln.isEmpty() || regeln.get(regeln.size() - 1)[1] != j - i) regeln.add(new int[]{stellen.size(), j - i});
            i = j;
        }
        o.write(kiste("stsc", b -> {
            b.writeInt(0); b.writeInt(regeln.size());
            for (int[] r : regeln) { b.writeInt(r[0]); b.writeInt(r[1]); b.writeInt(1); }
        }));
        o.write(kiste("stsz", b -> {
            b.writeInt(0); b.writeInt(0); b.writeInt(groesse.length);
            for (int g : groesse) b.writeInt(g);
        }));
        boolean gross = false;
        for (long x : stellen) gross |= x > 0xFFFFFFFFL;
        final boolean lang = gross;
        o.write(kiste(lang ? "co64" : "stco", b -> {
            b.writeInt(0); b.writeInt(stellen.size());
            for (long x : stellen) { if (lang) b.writeLong(x); else b.writeInt((int) x); }
        }));
    }

    /** Gleiche Werte hintereinander als {Anzahl, Wert}. */
    private static void laeufe(DataOutputStream o, String art, long[] w) throws IOException {
        List<long[]> l = new ArrayList<>();
        for (long x : w) {
            long[] e = l.isEmpty() ? null : l.get(l.size() - 1);
            if (e != null && e[1] == x) e[0]++; else l.add(new long[]{1, x});
        }
        o.write(kiste(art, b -> {
            b.writeInt(art.equals("ctts") && negativ(w) ? 0x1000000 : 0); b.writeInt(l.size());
            for (long[] e : l) { b.writeInt((int) e[0]); b.writeInt((int) e[1]); }
        }));
    }

    private static boolean negativ(long[] w) {
        for (long x : w) if (x < 0) return true;
        return false;
    }
}
