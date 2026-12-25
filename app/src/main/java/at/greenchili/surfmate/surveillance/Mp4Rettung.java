package at.greenchili.surfmate.surveillance;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.CRC32;

/**
 * Macht aus einer abgebrochenen MP4-Datei wieder ein abspielbares Video (0.1.43.51). Die Bilder und der Ton
 * liegen schon vollständig im Datenteil ({@code mdat}); es fehlt nur das Inhaltsverzeichnis ({@code moov}).
 * Das wird hier aus dem {@link AufnahmeProtokoll} gebaut und hinten angehängt. Die aufgenommenen Bytes werden
 * weder kopiert noch verändert: kein zweites Mal Schreiblast, kaum Platzbedarf, und nach einem Abbruch
 * mittendrin geht es beim nächsten Versuch einfach weiter.
 *
 * <p>Jedes Bild wird nur übernommen, wenn seine Längenkette genau zur Größe im Protokoll passt, jeder Ton nur
 * bei gleicher Prüfsumme. Reines Java ohne Android, darum mit echten Videodaten testbar.
 */
final class Mp4Rettung {

    /** So viele Einträge darf ein verlorenes Bild/Ton-Paket das Protokoll vorauslaufen lassen. */
    private static final int MAX_SPRUNG = 40;
    /** So viele fremde Bytes überspringt die Suche nach dem nächsten Bild höchstens. */
    private static final int MAX_LUECKE = 256 * 1024;
    private static final int MOVIE_TAKT = 1000, BILD_TAKT = 90_000;
    private static final long MIN_TON_US = 500_000L;

    static final class Stueck {
        final long pos;
        final int groesse;
        final long ptsUs;
        final boolean key;

        Stueck(long pos, int groesse, long ptsUs, boolean key) {
            this.pos = pos; this.groesse = groesse; this.ptsUs = ptsUs; this.key = key;
        }
    }

    static final class Fund {
        final List<Stueck> bilder = new ArrayList<>();
        final List<Stueck> toene = new ArrayList<>();
        long endePos;
    }

    static final class Ergebnis {
        int bilder, toene, bilderImProtokoll;
        long dauerMs;
    }

    /** Die Datei selbst gibt nichts her (im Gegensatz zu einem Lesefehler, der später noch gut gehen kann). */
    static final class NichtRettbar extends IOException {
        NichtRettbar(String grund) { super(grund); }
    }

    private Mp4Rettung() { }

    // ------------------------------------------------------------ Datei prüfen

    /** Hat die Datei einen abgeschlossenen Datenteil und ein ganzes Inhaltsverzeichnis? */
    static boolean istVollstaendig(File f) throws IOException {
        try (RandomAccessFile r = new RandomAccessFile(f, "r")) {
            long len = r.length(), pos = 0;
            boolean mdat = false, moov = false;
            byte[] h = new byte[16];
            while (pos + 8 <= len) {
                long[] b = kiste(r, pos, len, h);
                if (b == null || pos + b[0] > len) return false;
                if (b[1] == MDAT) mdat = true;
                if (b[1] == MOOV) moov = true;
                pos += b[0];
            }
            return pos == len && mdat && moov;
        }
    }

    static final long MDAT = 0x6D646174L, MOOV = 0x6D6F6F76L;

    /** {Größe, Art, Kopflänge} oder null bei unlesbarem Kopf. */
    private static long[] kiste(RandomAccessFile r, long pos, long len, byte[] h) throws IOException {
        int n = pos + 16 <= len ? 16 : 8;
        r.seek(pos);
        r.readFully(h, 0, n);
        long size = u32(h, 0), art = u32(h, 4), kopf = 8;
        if (size == 1) {
            if (n < 16) return null;
            size = (u32(h, 8) << 32) | u32(h, 12);
            kopf = 16;
        }
        if (size < kopf) return art == MDAT ? new long[]{0, art, kopf} : null;
        return new long[]{size, art, kopf};
    }

    /** {Position des mdat-Kopfs, Kopflänge} oder null. Die Größe darin ist während der Aufnahme noch unsinnig. */
    static long[] mdatSuchen(RandomAccessFile r) throws IOException {
        long len = r.length(), pos = 0;
        byte[] h = new byte[16];
        while (pos + 8 <= len) {
            long[] b = kiste(r, pos, len, h);
            if (b == null) return null;
            if (b[1] == MDAT) return new long[]{pos, b[2]};
            pos += b[0];
        }
        return null;
    }

    // ------------------------------------------------------------ Bilder und Ton wiederfinden

    static Fund finden(AufnahmeProtokoll.Inhalt i, RandomAccessFile r, long ab) throws IOException {
        Fund f = new Fund();
        List<AufnahmeProtokoll.Eintrag> v = i.bilder, a = i.toene;
        long len = r.length(), pos = ab;
        int vi = 0, ai = 0;
        CRC32 crc = new CRC32();
        while (vi < v.size() || ai < a.size()) {
            int sprung = 0, treffer = -1;   // 0 = Bild, 1 = Ton
            for (; sprung <= MAX_SPRUNG; sprung++) {
                if (vi + sprung < v.size() && istBild(r, pos, v.get(vi + sprung).groesse, len)) { treffer = 0; break; }
                if (ai + sprung < a.size() && istTon(r, pos, a.get(ai + sprung), len, crc)) { treffer = 1; break; }
            }
            if (treffer < 0) {
                long weiter = naechstesBild(r, pos, v, vi, len);
                if (weiter < 0) break;
                pos = weiter;
                continue;
            }
            AufnahmeProtokoll.Eintrag e;
            if (treffer == 0) { vi += sprung; e = v.get(vi++); f.bilder.add(new Stueck(pos, e.groesse, e.ptsUs, e.key)); }
            else { ai += sprung; e = a.get(ai++); f.toene.add(new Stueck(pos, e.groesse, e.ptsUs, true)); }
            pos += e.groesse;
        }
        f.endePos = pos;
        // Ein Video muss mit einem ganzen Bild beginnen; früherer Ton hätte kein Bild dazu.
        while (!f.bilder.isEmpty() && !f.bilder.get(0).key) f.bilder.remove(0);
        if (!f.bilder.isEmpty()) {
            long von = f.bilder.get(0).ptsUs;
            f.toene.removeIf(t -> t.ptsUs < von);
            if (f.toene.isEmpty() || f.toene.get(f.toene.size() - 1).ptsUs - f.toene.get(0).ptsUs < MIN_TON_US) {
                f.toene.clear();
            }
        }
        return f;
    }

    /** Steht Unbekanntes dazwischen (Ton ohne Eintrag), geht es beim nächsten sicher erkannten Bild weiter; sonst -1. */
    private static long naechstesBild(RandomAccessFile r, long pos, List<AufnahmeProtokoll.Eintrag> v, int vi, long len)
            throws IOException {
        byte[] b = new byte[(int) Math.min(MAX_LUECKE, len - pos)];
        r.seek(pos);
        r.readFully(b);
        int bis = Math.min(v.size(), vi + MAX_SPRUNG + 1);
        for (int o = 1; o + 5 <= b.length; o++) {
            long nal = u32(b, o);
            if (nal == 0 || (b[o + 4] & 0x80) != 0) continue;
            for (int n = vi; n < bis; n++) {
                int g = v.get(n).groesse;
                if (nal + 4 <= g && istBild(r, pos + o, g, len)) return pos + o;
            }
        }
        return -1;
    }

    /** Der Android-Muxer legt jedes Bild als Kette aus 4 Byte Länge + NAL ab; sie muss genau aufgehen. */
    private static boolean istBild(RandomAccessFile r, long pos, int groesse, long len) throws IOException {
        long ende = pos + groesse;
        if (ende > len) return false;
        byte[] h = new byte[5];
        while (pos < ende) {
            if (pos + 5 > ende) return false;
            r.seek(pos);
            r.readFully(h);
            long nal = u32(h, 0);
            if (nal == 0 || (h[4] & 0x80) != 0) return false;
            pos += 4 + nal;
        }
        return pos == ende;
    }

    private static boolean istTon(RandomAccessFile r, long pos, AufnahmeProtokoll.Eintrag e, long len, CRC32 crc)
            throws IOException {
        if (pos + e.groesse > len) return false;
        byte[] b = new byte[e.groesse];
        r.seek(pos);
        r.readFully(b);
        crc.reset();
        crc.update(b, 0, b.length);
        return (int) crc.getValue() == e.crc;
    }

    // ------------------------------------------------------------ Reparieren

    /** Hängt das Inhaltsverzeichnis an und schließt den Datenteil. Umbenennen macht der Aufrufer. */
    static Ergebnis reparieren(File tmp, AufnahmeProtokoll.Inhalt i) throws IOException {
        Fund f;
        long kopfPos, kopfLen, len;
        try (RandomAccessFile r = new RandomAccessFile(tmp, "r")) {
            len = r.length();
            long[] m = mdatSuchen(r);
            if (m == null) throw new NichtRettbar("kein Datenteil");
            kopfPos = m[0];
            kopfLen = m[1];
            f = finden(i, r, kopfPos + kopfLen);
        }
        if (f.bilder.size() < 2) throw new NichtRettbar("keine Bilder gefunden");
        long mdat = len - kopfPos;
        if (kopfLen == 8 && mdat > 0xFFFFFFFFL) throw new NichtRettbar("Datenteil zu groß");
        byte[] moov = moov(i.kopf, f);
        try (RandomAccessFile w = new RandomAccessFile(tmp, "rw")) {
            if (w.length() != len) throw new IOException("Datei wächst noch");
            // Reihenfolge: erst das Verzeichnis sicher hinten, dann der Datenteil zu. Bricht es dazwischen ab,
            // sind die Bilder unberührt und der nächste Versuch beginnt von vorn.
            w.seek(len);
            w.write(moov);
            w.getFD().sync();
            if (kopfLen == 16) { w.seek(kopfPos + 8); w.writeLong(mdat); }
            else { w.seek(kopfPos); w.writeInt((int) mdat); }
            w.getFD().sync();
        }
        if (!istVollstaendig(tmp)) throw new IOException("Datei nach dem Reparieren nicht heil");
        Ergebnis e = new Ergebnis();
        e.bilder = f.bilder.size();
        e.toene = f.toene.size();
        e.bilderImProtokoll = i.bilder.size();
        e.dauerMs = (f.bilder.get(f.bilder.size() - 1).ptsUs - f.bilder.get(0).ptsUs) / 1000;
        return e;
    }

    // ------------------------------------------------------------ Inhaltsverzeichnis bauen

    private interface Inhalt { void in(DataOutputStream o) throws IOException; }

    private static void box(DataOutputStream o, String art, Inhalt i) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        i.in(new DataOutputStream(b));
        o.writeInt(8 + b.size());
        o.writeBytes(art);
        b.writeTo(o);
    }

    private static void matrix(DataOutputStream o) throws IOException {
        for (int w : new int[]{0x10000, 0, 0, 0, 0x10000, 0, 0, 0, 0x40000000}) o.writeInt(w);
    }

    static byte[] moov(AufnahmeProtokoll.Kopf k, Fund f) throws IOException {
        long start = f.bilder.get(0).ptsUs;
        long[] bz = zeiten(f.bilder, start, BILD_TAKT, 0);
        long bildMs = bz[bz.length - 1] * MOVIE_TAKT / BILD_TAKT;
        boolean ton = !f.toene.isEmpty() && k.hatTon() && k.abtastrate > 0 && k.kanaele > 0;
        long tonStartMs = ton ? (f.toene.get(0).ptsUs - start) / 1000 : 0;
        long[] tz = ton ? zeiten(f.toene, f.toene.get(0).ptsUs, k.abtastrate, 1024) : null;
        long tonMs = ton ? tz[tz.length - 1] * MOVIE_TAKT / k.abtastrate : 0;
        long gesamt = Math.max(bildMs, tonStartMs + tonMs);
        byte[] eintragBild = bildEintrag(k);
        ByteArrayOutputStream aus = new ByteArrayOutputStream();
        box(new DataOutputStream(aus), "moov", o -> {
            box(o, "mvhd", b -> {
                b.writeInt(0); b.writeInt(0); b.writeInt(0);
                b.writeInt(MOVIE_TAKT); b.writeInt((int) gesamt);
                b.writeInt(0x10000); b.writeShort(0x100); b.writeShort(0); b.writeLong(0);
                matrix(b);
                for (int n = 0; n < 6; n++) b.writeInt(0);
                b.writeInt(3);
            });
            spur(o, 1, bildMs, 0, k.breite, k.hoehe, BILD_TAKT, bz, f.bilder, eintragBild, true);
            if (ton) spur(o, 2, tonMs, tonStartMs, 0, 0, k.abtastrate, tz, f.toene, tonEintrag(k), false);
        });
        return aus.toByteArray();
    }

    /** Startzeit je Stück im Takt der Spur, dahinter das Ende. {@code fest} &gt; 0: kleine Zeitschwankungen glätten. */
    static long[] zeiten(List<Stueck> s, long startUs, int takt, int fest) {
        long[] t = new long[s.size() + 1];
        for (int i = 0; i < s.size(); i++) {
            long soll = Math.round((s.get(i).ptsUs - startUs) * (double) takt / 1_000_000d);
            if (i > 0) {
                long gleich = t[i - 1] + fest;
                if (fest > 0 && Math.abs(soll - gleich) < fest / 4) soll = gleich;
                if (soll <= t[i - 1]) soll = t[i - 1] + 1;
            }
            t[i] = soll;
        }
        int n = s.size();
        t[n] = t[n - 1] + (fest > 0 ? fest : n > 1 ? t[n - 1] - t[n - 2] : takt / 30);
        return t;
    }

    private static void spur(DataOutputStream o, int nr, long dauerMs, long versatzMs, int breite, int hoehe, int takt,
                             long[] zeiten, List<Stueck> s, byte[] eintrag, boolean bild) throws IOException {
        box(o, "trak", t -> {
            box(t, "tkhd", b -> {
                b.writeInt(3); b.writeInt(0); b.writeInt(0); b.writeInt(nr); b.writeInt(0);
                b.writeInt((int) (versatzMs + dauerMs)); b.writeLong(0);
                b.writeShort(0); b.writeShort(0); b.writeShort(bild ? 0 : 0x100); b.writeShort(0);
                matrix(b);
                b.writeInt(breite << 16); b.writeInt(hoehe << 16);
            });
            if (versatzMs > 0) {
                box(t, "edts", e -> box(e, "elst", b -> {
                    b.writeInt(0); b.writeInt(2);
                    b.writeInt((int) versatzMs); b.writeInt(-1); b.writeInt(0x10000);
                    b.writeInt((int) dauerMs); b.writeInt(0); b.writeInt(0x10000);
                }));
            }
            box(t, "mdia", m -> {
                box(m, "mdhd", b -> {
                    b.writeInt(0); b.writeInt(0); b.writeInt(0); b.writeInt(takt);
                    b.writeInt((int) zeiten[zeiten.length - 1]); b.writeShort(0x55C4); b.writeShort(0);
                });
                box(m, "hdlr", b -> {
                    b.writeInt(0); b.writeInt(0); b.writeBytes(bild ? "vide" : "soun");
                    b.writeInt(0); b.writeInt(0); b.writeInt(0);
                    b.writeBytes(bild ? "VideoHandle" : "SoundHandle"); b.writeByte(0);
                });
                box(m, "minf", n -> {
                    if (bild) box(n, "vmhd", b -> { b.writeInt(1); b.writeLong(0); });
                    else box(n, "smhd", b -> { b.writeInt(0); b.writeInt(0); });
                    box(n, "dinf", d -> box(d, "dref", b -> {
                        b.writeInt(0); b.writeInt(1); b.writeInt(12); b.writeBytes("url "); b.writeInt(1);
                    }));
                    box(n, "stbl", b -> tabellen(b, zeiten, s, eintrag, bild));
                });
            });
        });
    }

    private static void tabellen(DataOutputStream o, long[] z, List<Stueck> s, byte[] eintrag, boolean bild)
            throws IOException {
        box(o, "stsd", b -> { b.writeInt(0); b.writeInt(1); b.write(eintrag); });
        List<long[]> dauern = new ArrayList<>();                    // {Anzahl, Dauer}
        for (int i = 0; i < s.size(); i++) {
            long d = z[i + 1] - z[i];
            long[] l = dauern.isEmpty() ? null : dauern.get(dauern.size() - 1);
            if (l != null && l[1] == d) l[0]++; else dauern.add(new long[]{1, d});
        }
        box(o, "stts", b -> {
            b.writeInt(0); b.writeInt(dauern.size());
            for (long[] d : dauern) { b.writeInt((int) d[0]); b.writeInt((int) d[1]); }
        });
        if (bild) {
            box(o, "stss", b -> {
                int n = 0;
                for (Stueck x : s) if (x.key) n++;
                b.writeInt(0); b.writeInt(n);
                for (int i = 0; i < s.size(); i++) if (s.get(i).key) b.writeInt(i + 1);
            });
        }
        // Lückenlos aufeinanderfolgende Stücke einer Spur bilden einen Block.
        List<Long> blockPos = new ArrayList<>();
        List<Integer> blockAnzahl = new ArrayList<>();
        long ende = -1;
        for (Stueck x : s) {
            if (x.pos != ende) { blockPos.add(x.pos); blockAnzahl.add(0); }
            int l = blockAnzahl.size() - 1;
            blockAnzahl.set(l, blockAnzahl.get(l) + 1);
            ende = x.pos + x.groesse;
        }
        box(o, "stsc", b -> {
            List<int[]> e = new ArrayList<>();
            for (int i = 0; i < blockAnzahl.size(); i++) {
                if (e.isEmpty() || e.get(e.size() - 1)[1] != blockAnzahl.get(i)) e.add(new int[]{i + 1, blockAnzahl.get(i)});
            }
            b.writeInt(0); b.writeInt(e.size());
            for (int[] x : e) { b.writeInt(x[0]); b.writeInt(x[1]); b.writeInt(1); }
        });
        box(o, "stsz", b -> {
            b.writeInt(0); b.writeInt(0); b.writeInt(s.size());
            for (Stueck x : s) b.writeInt(x.groesse);
        });
        boolean gross = blockPos.get(blockPos.size() - 1) > 0xFFFFFFFFL;
        box(o, gross ? "co64" : "stco", b -> {
            b.writeInt(0); b.writeInt(blockPos.size());
            for (long p : blockPos) { if (gross) b.writeLong(p); else b.writeInt((int) p); }
        });
    }

    private static byte[] bildEintrag(AufnahmeProtokoll.Kopf k) throws IOException {
        boolean hevc = k.mime.contains("hevc");
        if (!hevc && !k.mime.contains("avc")) throw new NichtRettbar("unbekannter Codec");
        List<byte[]> nals = nals(k.csd0);
        if (k.csd1 != null) nals.addAll(nals(k.csd1));
        byte[] konfig = hevc ? hvcC(nals) : avcC(nals);
        ByteArrayOutputStream aus = new ByteArrayOutputStream();
        box(new DataOutputStream(aus), hevc ? "hvc1" : "avc1", b -> {
            b.writeInt(0); b.writeShort(0); b.writeShort(1);
            for (int n = 0; n < 4; n++) b.writeInt(0);
            b.writeShort(k.breite); b.writeShort(k.hoehe);
            b.writeInt(0x480000); b.writeInt(0x480000); b.writeInt(0); b.writeShort(1);
            b.write(new byte[32]);
            b.writeShort(0x18); b.writeShort(-1);
            box(b, hevc ? "hvcC" : "avcC", c -> c.write(konfig));
        });
        return aus.toByteArray();
    }

    private static byte[] tonEintrag(AufnahmeProtokoll.Kopf k) throws IOException {
        int n = k.tonCsd.length;
        ByteArrayOutputStream aus = new ByteArrayOutputStream();
        box(new DataOutputStream(aus), "mp4a", b -> {
            b.writeInt(0); b.writeShort(0); b.writeShort(1); b.writeLong(0);
            b.writeShort(k.kanaele); b.writeShort(16); b.writeInt(0);
            b.writeInt(k.abtastrate < 65536 ? k.abtastrate << 16 : 0);
            box(b, "esds", e -> {
                e.writeInt(0);
                e.writeByte(3); e.writeByte(23 + n); e.writeShort(0); e.writeByte(0);
                e.writeByte(4); e.writeByte(15 + n); e.writeByte(0x40); e.writeByte(0x15);
                e.writeByte(0); e.writeShort(0x300);
                e.writeInt(k.bitrate); e.writeInt(k.bitrate);
                e.writeByte(5); e.writeByte(n); e.write(k.tonCsd);
                e.writeByte(6); e.writeByte(1); e.writeByte(2);
            });
        });
        return aus.toByteArray();
    }

    /** Zerlegt einen Codec-Kopf mit Startcodes in seine Teile. */
    static List<byte[]> nals(byte[] b) {
        List<byte[]> l = new ArrayList<>();
        int start = -1;
        for (int i = 0; i + 3 <= b.length; i++) {
            if (b[i] == 0 && b[i + 1] == 0 && b[i + 2] == 1) {
                if (start >= 0) teil(l, b, start, i);
                start = i + 3;
                i += 2;
            }
        }
        if (start >= 0) teil(l, b, start, b.length);
        return l;
    }

    private static void teil(List<byte[]> l, byte[] b, int von, int bis) {
        while (bis > von && b[bis - 1] == 0) bis--;
        if (bis > von) l.add(java.util.Arrays.copyOfRange(b, von, bis));
    }

    private static byte[] avcC(List<byte[]> nals) throws IOException {
        List<byte[]> sps = new ArrayList<>(), pps = new ArrayList<>();
        for (byte[] n : nals) {
            int art = n[0] & 0x1F;
            if (art == 7) sps.add(n); else if (art == 8) pps.add(n);
        }
        if (sps.isEmpty() || pps.isEmpty() || sps.get(0).length < 4) throw new NichtRettbar("Codec-Kopf unvollständig");
        ByteArrayOutputStream aus = new ByteArrayOutputStream();
        DataOutputStream o = new DataOutputStream(aus);
        byte[] s = sps.get(0);
        o.writeByte(1); o.write(s, 1, 3); o.writeByte(0xFF);
        o.writeByte(0xE0 | sps.size());
        for (byte[] n : sps) { o.writeShort(n.length); o.write(n); }
        o.writeByte(pps.size());
        for (byte[] n : pps) { o.writeShort(n.length); o.write(n); }
        int profil = s[1] & 0xFF;
        if (profil == 100 || profil == 110 || profil == 122 || profil == 144) {
            Bits b = new Bits(s, 4);
            b.ue();                                   // SPS-Nummer
            int farbe = b.ue();
            if (farbe == 3) b.bits(1);
            int hell = b.ue(), bunt = b.ue();
            o.writeByte(0xFC | farbe); o.writeByte(0xF8 | hell); o.writeByte(0xF8 | bunt); o.writeByte(0);
        }
        return aus.toByteArray();
    }

    private static byte[] hvcC(List<byte[]> nals) throws IOException {
        List<List<byte[]>> arten = new ArrayList<>();         // VPS 32, SPS 33, PPS 34
        for (int a = 0; a < 3; a++) arten.add(new ArrayList<>());
        for (byte[] n : nals) {
            int art = (n[0] >> 1) & 0x3F;
            if (art >= 32 && art <= 34) arten.get(art - 32).add(n);
        }
        for (List<byte[]> l : arten) if (l.isEmpty()) throw new NichtRettbar("Codec-Kopf unvollständig");
        Bits b = new Bits(arten.get(1).get(0), 2);
        b.bits(4);
        int lagen = b.bits(3);
        int verschachtelt = b.bits(1);
        byte[] profil = new byte[12];
        for (int i = 0; i < 12; i++) profil[i] = (byte) b.bits(8);
        int[] da = new int[8];
        for (int i = 0; i < lagen; i++) da[i] = b.bits(2);
        if (lagen > 0) for (int i = lagen; i < 8; i++) b.bits(2);
        for (int i = 0; i < lagen; i++) {
            if ((da[i] & 2) != 0) b.weiter(88);
            if ((da[i] & 1) != 0) b.weiter(8);
        }
        b.ue();
        int farbe = b.ue();
        if (farbe == 3) b.bits(1);
        b.ue(); b.ue();
        if (b.bits(1) == 1) { b.ue(); b.ue(); b.ue(); b.ue(); }
        int hell = b.ue(), bunt = b.ue();
        ByteArrayOutputStream aus = new ByteArrayOutputStream();
        DataOutputStream o = new DataOutputStream(aus);
        o.writeByte(1); o.write(profil);
        o.writeShort(0xF000); o.writeByte(0xFC);
        o.writeByte(0xFC | farbe); o.writeByte(0xF8 | hell); o.writeByte(0xF8 | bunt);
        o.writeShort(0);
        o.writeByte(((lagen + 1) << 3) | (verschachtelt << 2) | 3);
        o.writeByte(3);
        for (int a = 0; a < 3; a++) {
            o.writeByte(0x80 | (32 + a));
            o.writeShort(arten.get(a).size());
            for (byte[] n : arten.get(a)) { o.writeShort(n.length); o.write(n); }
        }
        return aus.toByteArray();
    }

    /** Bitweises Lesen eines NAL-Kopfs ohne die eingeschobenen Schutzbytes (00 00 03). */
    private static final class Bits {
        private final byte[] b;
        private int pos;

        Bits(byte[] nal, int ab) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            int nullen = 0;
            for (int i = ab; i < nal.length; i++) {
                if (nullen >= 2 && nal[i] == 3) { nullen = 0; continue; }
                o.write(nal[i]);
                nullen = nal[i] == 0 ? nullen + 1 : 0;
            }
            b = o.toByteArray();
        }

        int bits(int n) throws IOException {
            int w = 0;
            for (int i = 0; i < n; i++, pos++) {
                if (pos >> 3 >= b.length) throw new NichtRettbar("Codec-Kopf zu kurz");
                w = (w << 1) | ((b[pos >> 3] >> (7 - (pos & 7))) & 1);
            }
            return w;
        }

        void weiter(int n) { pos += n; }

        int ue() throws IOException {
            int n = 0;
            while (bits(1) == 0) if (++n > 31) throw new NichtRettbar("Codec-Kopf unlesbar");
            return (1 << n) - 1 + bits(n);
        }
    }

    private static long u32(byte[] b, int o) {
        return ((b[o] & 0xFFL) << 24) | ((b[o + 1] & 0xFFL) << 16) | ((b[o + 2] & 0xFFL) << 8) | (b[o + 3] & 0xFFL);
    }
}
