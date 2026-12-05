package at.greenchili.surfmate.webcam;

import java.util.List;

/**
 * 0.1.43.30 USB-Webcam: wählt Format, Bildgröße, Bildrate und Alternativ-Einstellung. Rein.
 *
 * <ul>
 *   <li>MJPEG zuerst: das Bild der Kamera ist schon JPEG und geht ohne Umrechnen weiter (kaum Prozessorlast).</li>
 *   <li>YUY2 nur bis 640×480 (Umrechnen kostet Prozessor und Speicher, die Surf hat wenig davon).</li>
 *   <li>Innerhalb der Grenze die größte Fläche; passt nichts, die kleinste Größe (lieber klein als gar nichts).</li>
 *   <li>Bildrate: höchstens {@code zielFps}; die Kamera liefert dann nicht schneller als nötig.</li>
 * </ul>
 */
public final class UvcAuswahl {

    static final int YUY2_MAX_BREITE = 640, YUY2_MAX_HOEHE = 480;
    static final long SEKUNDE_100NS = 10_000_000L;

    /** Ergebnis: was an die Kamera als Probe geht. */
    public static final class Wahl {
        public final UvcBeschreibung.Bildgroesse groesse;
        public final long intervall;

        Wahl(UvcBeschreibung.Bildgroesse groesse, long intervall) {
            this.groesse = groesse;
            this.intervall = intervall;
        }

        public int fps() { return intervall > 0 ? (int) Math.max(1, Math.round(SEKUNDE_100NS / (double) intervall)) : 0; }
    }

    private UvcAuswahl() {}

    /** Grenzen für die Stufe der Einstellung {@code webcam.aufloesung}. */
    public static int[] grenze(String stufe) {
        if ("hoch".equals(stufe)) return new int[]{1920, 1080};
        if ("mittel".equals(stufe)) return new int[]{1280, 720};
        return new int[]{640, 480};
    }

    public static Wahl waehle(UvcBeschreibung b, int maxBreite, int maxHoehe, int zielFps) {
        if (b == null || b.groessen.isEmpty()) return null;
        UvcBeschreibung.Bildgroesse g = beste(b.groessen, UvcBeschreibung.Format.MJPEG, maxBreite, maxHoehe);
        if (g == null) {
            g = beste(b.groessen, UvcBeschreibung.Format.YUY2, Math.min(maxBreite, YUY2_MAX_BREITE),
                    Math.min(maxHoehe, YUY2_MAX_HOEHE));
        }
        if (g == null) g = kleinste(b.groessen, UvcBeschreibung.Format.MJPEG);
        if (g == null) g = kleinste(b.groessen, UvcBeschreibung.Format.YUY2);
        if (g == null) return null;
        return new Wahl(g, intervall(g, zielFps));
    }

    static UvcBeschreibung.Bildgroesse beste(List<UvcBeschreibung.Bildgroesse> l, UvcBeschreibung.Format f, int mb, int mh) {
        UvcBeschreibung.Bildgroesse best = null;
        for (UvcBeschreibung.Bildgroesse g : l) {
            if (g.format != f || g.breite > mb || g.hoehe > mh) continue;
            if (best == null || (long) g.breite * g.hoehe > (long) best.breite * best.hoehe) best = g;
        }
        return best;
    }

    static UvcBeschreibung.Bildgroesse kleinste(List<UvcBeschreibung.Bildgroesse> l, UvcBeschreibung.Format f) {
        UvcBeschreibung.Bildgroesse best = null;
        for (UvcBeschreibung.Bildgroesse g : l) {
            if (g.format != f) continue;
            if (best == null || (long) g.breite * g.hoehe < (long) best.breite * best.hoehe) best = g;
        }
        return best;
    }

    /** Kleinstes Intervall, das nicht schneller als {@code zielFps} ist; sonst das langsamste vorhandene. */
    static long intervall(UvcBeschreibung.Bildgroesse g, int zielFps) {
        long ziel = SEKUNDE_100NS / Math.max(1, zielFps);
        if (g.kontinuierlich()) {
            long min = g.minIntervall, max = Math.max(g.minIntervall, g.maxIntervall);
            long v = Math.max(min, Math.min(max, ziel));
            long s = g.schrittIntervall;
            if (s > 0 && v > min) {
                long k = (v - min + s - 1) / s;   // aufrunden = nicht schneller als Ziel
                v = Math.min(max, min + k * s);
            }
            return v;
        }
        long passend = -1, langsamstes = -1;
        for (long iv : g.intervalle) {
            if (iv <= 0) continue;
            if (iv > langsamstes) langsamstes = iv;
            if (iv >= ziel && (passend < 0 || iv < passend)) passend = iv;
        }
        if (passend > 0) return passend;
        if (langsamstes > 0) return langsamstes;
        return g.standardIntervall;
    }

    /**
     * Alternativ-Einstellung für die von der Kamera verlangte Nutzlast je Rahmen: Bulk, wenn vorhanden (Alt 0); sonst
     * die kleinste isochrone, die {@code maxNutzlast} trägt (spart USB-Bandbreite); trägt keine, die größte.
     */
    public static UvcBeschreibung.Alternative alternative(List<UvcBeschreibung.Alternative> l, long maxNutzlast) {
        if (l == null || l.isEmpty()) return null;
        UvcBeschreibung.Alternative passend = null, groesste = null;
        for (UvcBeschreibung.Alternative a : l) {
            if (!a.isochron) return a;
            if (groesste == null || a.paketBytes > groesste.paketBytes) groesste = a;
            if (a.paketBytes >= maxNutzlast && (passend == null || a.paketBytes < passend.paketBytes)) passend = a;
        }
        return passend != null ? passend : groesste;
    }
}
