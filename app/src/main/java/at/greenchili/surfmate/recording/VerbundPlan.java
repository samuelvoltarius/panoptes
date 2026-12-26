package at.greenchili.surfmate.recording;

import java.util.Arrays;
import java.util.List;

/**
 * Plant ein verbundenes Video (0.1.43.55), rein und ohne Dateizugriff: Passen die Clips zusammen, welches Stück kommt
 * zu welcher Zeit, wo fehlt Ton. Gibt es einen {@link #grund}, wird nichts geschrieben.
 *
 * <p>Zeitachse: Jeder Clip beginnt genau dort, wo das letzte Bild des vorigen endet. Der Ton wird an seinem Bild
 * ausgerichtet, nicht am Ton davor, damit sich über viele Clips nichts verschiebt. Tonlücken (Clip ohne Ton, Ton kürzer
 * als das Bild) füllt bei AAC-LC echte Stille; abgeschnitten wird höchstens der Ton, der über das Bild hinausragt.
 */
final class VerbundPlan {

    static final int MAX_CLIPS = 20;
    static final long MAX_DAUER_MS = 60 * 60_000L;
    /** Unter 4 GB, damit das Ergebnis auf FAT32-Karten passt. */
    static final long MAX_BYTES = 3L * 1024 * 1024 * 1024;

    static final String ZU_WENIGE = "zu_wenige", ZU_VIELE = "zu_viele", ZU_LANG = "zu_lang", ZU_GROSS = "zu_gross",
            CODEC = "codec", AUFLOESUNG = "aufloesung", BILDKOPF = "bildkopf", TON = "ton", TON_GEMISCHT = "ton_gemischt",
            SCHLUESSELBILD = "schluesselbild";

    /** Ein Stück der Ausgabe. {@code clip} −1 = Stille. */
    static final class Spur {
        final long takt;
        /** Zeit je Stück, dahinter das Ende. */
        long[] zeit = new long[1024];
        int[] clip = new int[1024], nr = new int[1024];
        int n;

        Spur(long takt) { this.takt = takt; }

        void dazu(long t, int c, int i) {
            if (n + 1 >= zeit.length) {
                zeit = Arrays.copyOf(zeit, n * 2 + 2);
                clip = Arrays.copyOf(clip, n * 2 + 2);
                nr = Arrays.copyOf(nr, n * 2 + 2);
            }
            zeit[n] = t; clip[n] = c; nr[n] = i;
            n++;
        }
    }

    /** null = passt. */
    String grund;
    /** Nummer des Clips, an dem es liegt (ab 0), sonst −1. */
    int grundClip = -1;
    Spur bild, ton;
    /** Beginn jedes Clips in Bildtakten, dahinter das Ende. */
    long[] grenzen;
    /** Clip, dessen Tonformat übernommen wird. */
    int tonVorlage = -1;
    /** Bytes eines Stille-Stücks oder null. */
    byte[] stille;

    long dauerMs() { return grenzen[grenzen.length - 1] * 1000 / bild.takt; }

    private VerbundPlan nein(String g, int clip) {
        grund = g;
        grundClip = clip;
        return this;
    }

    static VerbundPlan planen(List<VerbundQuelle> q) {
        VerbundPlan p = new VerbundPlan();
        if (q.size() < 2) return p.nein(ZU_WENIGE, -1);
        if (q.size() > MAX_CLIPS) return p.nein(ZU_VIELE, -1);
        VerbundQuelle.Spur v0 = q.get(0).bild;
        long bytes = 0;
        double dauer = 0;
        boolean ohneTon = false;
        for (int k = 0; k < q.size(); k++) {
            VerbundQuelle.Spur v = q.get(k).bild, a = q.get(k).ton;
            if (v.kopf == null || !v.format.equals(v0.format)) return p.nein(CODEC, k);
            if (v.breite != v0.breite || v.hoehe != v0.hoehe || !Arrays.equals(v.matrix, v0.matrix)) return p.nein(AUFLOESUNG, k);
            if (!Arrays.equals(v.kopf, v0.kopf) || versatz0(v, v0.takt) != versatz0(v0, v0.takt)) return p.nein(BILDKOPF, k);
            if (!v.istKey(0)) return p.nein(SCHLUESSELBILD, k);
            if (a == null) ohneTon = true;
            else if (p.tonVorlage < 0) {
                if (a.kopf == null || !a.format.equals("mp4a")) return p.nein(TON, k);
                p.tonVorlage = k;
            } else {
                VerbundQuelle.Spur a0 = q.get(p.tonVorlage).ton;
                if (!a.format.equals(a0.format) || a.kanaele != a0.kanaele || a.rate != a0.rate
                        || !Arrays.equals(a.kopf, a0.kopf)) return p.nein(TON, k);
            }
            bytes += q.get(k).laenge;
            dauer += v.zeit[v.n] * 1000.0 / v.takt;
        }
        if (bytes > MAX_BYTES) return p.nein(ZU_GROSS, -1);
        if (dauer > MAX_DAUER_MS) return p.nein(ZU_LANG, -1);
        p.bilder(q);
        if (p.tonVorlage >= 0) {
            VerbundQuelle.Spur a0 = q.get(p.tonVorlage).ton;
            p.stille = stille(a0.kopf);
            if (ohneTon && p.stille == null) return p.nein(TON_GEMISCHT, -1);
            p.toene(q, a0);
        }
        return p;
    }

    private static long versatz0(VerbundQuelle.Spur v, long takt) {
        return v.versatz == null ? 0 : Math.round(v.versatz[0] * (double) takt / v.takt);
    }

    private void bilder(List<VerbundQuelle> q) {
        bild = new Spur(q.get(0).bild.takt);
        grenzen = new long[q.size() + 1];
        long o = 0;
        for (int k = 0; k < q.size(); k++) {
            VerbundQuelle.Spur v = q.get(k).bild;
            grenzen[k] = o;
            long letzte = o - 1;
            for (int i = 0; i < v.n; i++) {
                letzte = Math.max(letzte + 1, o + Math.round(v.zeit[i] * (double) bild.takt / v.takt));
                bild.dazu(letzte, k, i);
            }
            // Dauer des letzten Bilds: Muxer schreiben hier auch 0 oder Unsinn; dann gilt die übliche Bilddauer.
            long ueblich = Math.max(1, Math.round(ueblich(v) * (double) bild.takt / v.takt));
            long d = Math.round((v.zeit[v.n] - v.zeit[v.n - 1]) * (double) bild.takt / v.takt);
            o = letzte + (d < 1 || d > 4 * ueblich ? ueblich : d);
        }
        grenzen[q.size()] = o;
        bild.zeit[bild.n] = o;
    }

    /** Mittlere (Median) Dauer eines Stücks. */
    static long ueblich(VerbundQuelle.Spur s) {
        int m = s.n - 1;
        if (m < 1) return Math.max(1, Math.min(s.zeit[s.n], s.takt / 10));
        long[] d = new long[m];
        for (int i = 0; i < m; i++) d[i] = s.zeit[i + 1] - s.zeit[i];
        Arrays.sort(d);
        return Math.max(1, d[m / 2]);
    }

    private void toene(List<VerbundQuelle> q, VerbundQuelle.Spur a0) {
        ton = new Spur(a0.takt);
        // AAC-LC: 1024 Abtastwerte je Stück
        long f = Math.max(1, stille != null && a0.rate > 0 ? Math.round(1024.0 * a0.takt / a0.rate) : ueblich(a0));
        long naechster = 0;
        for (int k = 0; k < q.size(); k++) {
            VerbundQuelle c = q.get(k);
            long von = Math.round(grenzen[k] * (double) ton.takt / bild.takt);
            long bis = Math.round(grenzen[k + 1] * (double) ton.takt / bild.takt);
            VerbundQuelle.Spur a = c.ton;
            if (a != null) {
                // Lage des Tons gegenüber dem ersten Bild, in Tontakten
                double lage = von + ton.takt * ((a.leer - c.bild.leer) / (double) c.filmTakt - a.ab / (double) a.takt
                        + (c.bild.ab - (c.bild.versatz == null ? 0 : c.bild.versatz[0])) / (double) c.bild.takt);
                for (int i = 0; i < a.n; i++) {
                    long t = Math.round(lage + a.zeit[i] * (double) ton.takt / a.takt);
                    if (t < von - f / 2) continue;
                    if (t + f / 2 > bis) break;
                    if (t < naechster) {
                        if (naechster - t > f / 2) continue;
                        t = naechster;
                    }
                    naechster = fuellen(naechster, t, f);
                    ton.dazu(t, k, i);
                    naechster = t + f;
                }
            }
            if (stille != null) naechster = fuellen(naechster, bis, f);
        }
        ton.zeit[ton.n] = naechster;
    }

    /** Stille ab {@code ab}, solange ein ganzes Stück vor {@code bis} passt. */
    private long fuellen(long ab, long bis, long f) {
        if (stille == null) return ab;
        for (; ab + f <= bis; ab += f) ton.dazu(ab, -1, 0);
        return ab;
    }

    /** Ein stummes AAC-LC-Stück (mono/stereo, 1024 Abtastwerte) oder null, wenn das Format ein anderes ist. */
    static byte[] stille(byte[] kopf) {
        if (kopf == null || kopf.length < 2) return null;
        int w = ((kopf[0] & 0xFF) << 8) | (kopf[1] & 0xFF);
        int art = w >> 11, rate = (w >> 7) & 15, kanaele = (w >> 3) & 15, kurz = (w >> 2) & 1;
        if (art != 2 || rate == 15 || kurz != 0) return null;
        if (kanaele == 1) return new byte[]{0x00, 0x00, 0x20, 0x07};
        if (kanaele == 2) return new byte[]{0x21, 0x10, 0x00, 0x00, 0x00, 0x1C};
        return null;
    }
}
