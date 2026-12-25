package at.greenchili.surfmate.server;

import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;

/**
 * Schneller Start beim Ansehen aus der Ferne: Unsere Aufnahmen tragen ihr Inhaltsverzeichnis (moov) am Ende. Ein
 * Abspieler muss es erst dort holen, bevor das erste Bild kommt. Diese Ansicht liefert dieselbe Datei mit dem
 * Verzeichnis vorne aus: {@code [ftyp][moov, Stellen verschoben][Rest]}. Gleiche Länge, gleiche Bilder und Töne.
 *
 * <p>Die Datei auf der Karte bleibt, wie sie ist: nichts wird umgeschrieben, kein zweites Mal gespeichert, und es
 * hilft auch bei alten Aufnahmen. Passt irgendetwas nicht genau, gibt es {@code null} und die Datei geht
 * unverändert hinaus.
 */
final class SchnellStartAnsicht {

    /** Größer ist kein Verzeichnis eines Clips; so viel hält der Daemon höchstens kurz im Speicher. */
    static final int MOOV_MAX = 4 * 1024 * 1024;
    private static final int KISTEN_MAX = 16;

    private final String schluessel;
    /** ftyp + verschobenes moov. */
    private final byte[] vorne;
    private final long ftypEnde, moovAb, moovEnde;
    final long laenge;

    private SchnellStartAnsicht(String schluessel, byte[] vorne, long ftypEnde, long moovAb, long moovEnde, long laenge) {
        this.schluessel = schluessel;
        this.vorne = vorne;
        this.ftypEnde = ftypEnde;
        this.moovAb = moovAb;
        this.moovEnde = moovEnde;
        this.laenge = laenge;
    }

    /** Die zuletzt gezeigte Aufnahme: ein Abspieler fragt dieselbe Datei in vielen Stücken ab. */
    private static volatile SchnellStartAnsicht letzte;

    /** Ansicht für diese Datei oder {@code null}: dann unverändert ausliefern. */
    static SchnellStartAnsicht von(File datei) {
        long laenge = datei.length();
        String key = datei.getPath() + '|' + laenge + '|' + datei.lastModified();
        SchnellStartAnsicht l = letzte;
        if (l != null && l.schluessel.equals(key)) return l;
        SchnellStartAnsicht neu;
        try (RandomAccessFile raf = new RandomAccessFile(datei, "r")) {
            neu = lesen(raf, laenge, key);
        } catch (IOException | RuntimeException e) {
            return null;
        }
        if (neu != null) letzte = neu;
        return neu;
    }

    private static SchnellStartAnsicht lesen(RandomAccessFile raf, long laenge, String key) throws IOException {
        long p = 0, ftypEnde = 0, moovAb = 0, moovEnde = 0;
        boolean mdat = false;
        for (int n = 0; p < laenge; n++) {
            if (n >= KISTEN_MAX || p + 8 > laenge) return null;
            raf.seek(p);
            long g = raf.readInt() & 0xFFFFFFFFL;
            int art = raf.readInt();
            int kopf = 8;
            if (g == 1) {
                if (p + 16 > laenge) return null;
                g = raf.readLong();
                kopf = 16;
            }
            if (g < kopf || g > laenge - p) return null;
            if (n == 0) {
                if (art != FTYP || g > 4096) return null;
                ftypEnde = g;
            } else if (art == MDAT) {
                mdat = true;
            } else if (art == MOOV) {
                if (moovAb != 0 || !mdat || kopf != 8 || g > MOOV_MAX) return null;   // schon vorne oder ungewohnt
                moovAb = p;
                moovEnde = p + g;
            } else if (art == MOOF) {
                return null;
            }
            p += g;
        }
        if (moovAb == 0) return null;
        byte[] vorne = new byte[(int) (ftypEnde + moovEnde - moovAb)];
        raf.seek(0);
        raf.readFully(vorne, 0, (int) ftypEnde);
        raf.seek(moovAb);
        raf.readFully(vorne, (int) ftypEnde, (int) (moovEnde - moovAb));
        int[] listen = {0};
        if (!verschieben(ByteBuffer.wrap(vorne), (int) ftypEnde + 8, vorne.length, ftypEnde, moovAb,
                moovEnde - moovAb, listen, 0) || listen[0] == 0) return null;
        return new SchnellStartAnsicht(key, vorne, ftypEnde, moovAb, moovEnde, laenge);
    }

    /** Alle Stellen in stco/co64 um {@code um} nach hinten; false, sobald eine nicht in die Daten zeigt. */
    private static boolean verschieben(ByteBuffer b, int von, int bis, long datenAb, long datenBis, long um,
                                       int[] listen, int tiefe) {
        int p = von;
        while (p < bis) {
            if (bis - p < 8) return false;
            int g = b.getInt(p), art = b.getInt(p + 4);
            if (g < 8 || g > bis - p) return false;
            if (art == TRAK || art == MDIA || art == MINF || art == STBL) {
                if (tiefe > 4 || !verschieben(b, p + 8, p + g, datenAb, datenBis, um, listen, tiefe + 1)) return false;
            } else if (art == STCO || art == CO64) {
                int breite = art == STCO ? 4 : 8;
                if (g < 16) return false;
                long n = b.getInt(p + 12) & 0xFFFFFFFFL;
                if (n > (g - 16) / breite) return false;
                for (int i = 0, q = p + 16; i < n; i++, q += breite) {
                    long stelle = breite == 4 ? b.getInt(q) & 0xFFFFFFFFL : b.getLong(q);
                    if (stelle < datenAb || stelle > datenBis) return false;
                    stelle += um;
                    if (breite == 4) {
                        if (stelle > 0xFFFFFFFFL) return false;
                        b.putInt(q, (int) stelle);
                    } else {
                        b.putLong(q, stelle);
                    }
                }
                listen[0]++;
            }
            p += g;
        }
        return true;
    }

    /** Schreibt die Bytes {@code ab..bis} (einschließlich) der Ansicht. */
    void schreiben(RandomAccessFile raf, OutputStream out, long ab, long bis) throws IOException {
        long p = ab;
        byte[] puffer = new byte[16384];
        while (p <= bis) {
            if (p < vorne.length) {
                int n = (int) Math.min(vorne.length - p, bis - p + 1);
                out.write(vorne, (int) p, n);
                p += n;
                continue;
            }
            long moov = moovEnde - moovAb;
            // Zwischen ftyp und moov alles um das Verzeichnis verschoben, dahinter wieder deckungsgleich.
            boolean vorMoov = p < moovEnde;
            long stelle = vorMoov ? p - moov : p;
            long bereich = (vorMoov ? moovEnde : laenge) - p;
            raf.seek(stelle);
            long rest = Math.min(bereich, bis - p + 1);
            while (rest > 0) {
                int n = raf.read(puffer, 0, (int) Math.min(puffer.length, rest));
                if (n <= 0) throw new EOFException();
                out.write(puffer, 0, n);
                rest -= n;
                p += n;
            }
        }
    }

    private static final int FTYP = 0x66747970, MDAT = 0x6d646174, MOOV = 0x6d6f6f76, MOOF = 0x6d6f6f66,
            TRAK = 0x7472616b, MDIA = 0x6d646961, MINF = 0x6d696e66, STBL = 0x7374626c,
            STCO = 0x7374636f, CO64 = 0x636f3634;
}
