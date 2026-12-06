package at.greenchili.surfmate.innenklang;

import org.json.JSONObject;

import java.util.Locale;

/**
 * P3 (06.12.2026): Innenraum-Motorsound. Rein: Regeln und Klangerzeugung, ohne Android.
 *
 * <ul>
 *   <li>Nur im Innenraum über die Medienlautstärke ({@code USAGE_MEDIA}); das Außen-AVAS ({@code AvasController}) bleibt
 *       unberührt.</li>
 *   <li>Ab Werk aus (Abschnitt {@code innenklang}, Feld {@code aktiv}).</li>
 *   <li>Klänge werden hier Probe für Probe berechnet (Sinus-Obertöne, leichtes Rauschen) – keine fremden Aufnahmen,
 *       keine Lizenzfragen.</li>
 *   <li>Spielt nur in D, R, S oder M mit belegtem Tempo; in P, N oder ohne Daten wird ausgeblendet.</li>
 * </ul>
 */
public final class InnenKlang {

    private InnenKlang() {}

    public static final String ABSCHNITT = "innenklang";
    public static final String SANFT = "sanft", KRAFTVOLL = "kraftvoll", ZUKUNFT = "zukunft";
    public static final String[] KLAENGE = {SANFT, KRAFTVOLL, ZUKUNFT};
    public static final int RATE = 22050;

    public static String klang(String roh) {
        String k = roh == null ? "" : roh.trim().toLowerCase(Locale.ROOT);
        for (String x : KLAENGE) if (x.equals(k)) return x;
        return null;
    }

    /** Lautstärke 0..100, ab Werk 40. */
    public static int lautstaerke(JSONObject a) {
        int v = a == null ? 40 : a.optInt("lautstaerke", 40);
        return Math.max(0, Math.min(100, v));
    }

    /** Ziel aus dem Fahrzustand. */
    public static final class Ziel {
        public final double pegel;   // 0..1
        public final double hz;      // Grundton
        public final double last;    // 0..1 (Leistung)

        Ziel(double pegel, double hz, double last) {
            this.pegel = pegel;
            this.hz = hz;
            this.last = last;
        }
    }

    public static boolean faehrt(String gang) {
        return "D".equals(gang) || "R".equals(gang) || "S".equals(gang) || "M".equals(gang);
    }

    /**
     * Rein: Pegel, Grundton und Last aus Schalter, Gang, Tempo (km/h) und Leistung (kW, negativ = Rekuperation).
     */
    public static Ziel ziel(boolean aktiv, String klang, int lautstaerke, String gang, double kmh, double kw) {
        if (!aktiv || klang(klang) == null || !faehrt(gang) || Double.isNaN(kmh) || kmh < 0 || kmh > 300) {
            return new Ziel(0, 0, 0);
        }
        double v = Math.min(kmh, 200);
        double last = Double.isNaN(kw) ? 0 : Math.max(0, Math.min(1, kw / 60.0));
        double hz;
        switch (klang(klang)) {
            case KRAFTVOLL:
                // Gedachte Drehzahl mit „Gängen“: steigt, fällt bei 40/80/130 km/h zurück
                double g = v < 40 ? v / 40 : v < 80 ? (v - 40) / 40 : v < 130 ? (v - 80) / 50 : (v - 130) / 70;
                hz = 38 + g * 55 + v * 0.15;
                break;
            case ZUKUNFT:
                hz = 90 + v * 2.2;
                break;
            default:
                hz = 70 + v * 1.4;
        }
        double grund = 0.25 + 0.55 * Math.min(1, v / 120) + 0.2 * last;
        return new Ziel(Math.min(1, grund) * lautstaerke / 100.0, hz, last);
    }

    /** Erzeuger mit eigenem Zustand (Phase, weiche Übergänge). Nicht threadsicher; ein Thread je Erzeuger. */
    public static final class Erzeuger {
        private final String klang;
        private double phase, phaseLfo, pegel, hz = 60, last;
        private long rausch = 0x2545F4914F6CDD1DL;

        public Erzeuger(String klang) {
            this.klang = klang(klang) == null ? SANFT : klang(klang);
        }

        /** Füllt {@code puffer} (16 bit mono) und gleitet weich zum Ziel. */
        public void fuelle(short[] puffer, Ziel z) {
            double zielPegel = z.pegel, zielHz = z.hz > 0 ? z.hz : hz;
            for (int i = 0; i < puffer.length; i++) {
                pegel += (zielPegel - pegel) * 0.0006;
                hz += (zielHz - hz) * 0.0015;
                last += (z.last - last) * 0.001;
                double w = 2 * Math.PI * hz / RATE;
                phase += w;
                if (phase > 2 * Math.PI * 1000) phase -= 2 * Math.PI * 1000;
                double s;
                switch (klang) {
                    case KRAFTVOLL: {
                        double ob = 0.35 + 0.4 * last;
                        s = Math.sin(phase) * 0.55 + Math.sin(2 * phase) * 0.3 * ob + Math.sin(3 * phase) * 0.22 * ob
                                + Math.sin(4 * phase) * 0.12 * ob + Math.sin(0.5 * phase) * 0.25 + rauschen() * 0.04;
                        break;
                    }
                    case ZUKUNFT: {
                        phaseLfo += 2 * Math.PI * 5.0 / RATE;
                        double vib = 1 + 0.01 * Math.sin(phaseLfo);
                        s = Math.sin(phase * vib) * 0.5 + Math.sin(phase * 1.503) * 0.3 + Math.sin(phase * 2.01) * 0.15 * (0.5 + last);
                        break;
                    }
                    default:
                        s = Math.sin(phase) * 0.7 + Math.sin(2 * phase) * 0.15 + rauschen() * 0.02;
                }
                double x = s * pegel * 0.5;   // Reserve, nie übersteuern
                if (x > 1) x = 1;
                if (x < -1) x = -1;
                puffer[i] = (short) Math.round(x * 32000);
            }
        }

        public double pegel() {
            return pegel;
        }

        private double rauschen() {
            rausch ^= rausch << 13;
            rausch ^= rausch >>> 7;
            rausch ^= rausch << 17;
            return ((rausch >>> 11) * (1.0 / (1L << 53))) * 2 - 1;
        }
    }
}
