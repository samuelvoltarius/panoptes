package at.greenchili.surfmate.sprache;

/**
 * Merkt, wann jemand zu Ende gesprochen hat (nur für Aufnahmen ohne Offline-Modell). Vergleicht die Lautstärke mit dem
 * Grundgeräusch, das sich laufend anpasst (Fahrgeräusch). Rein, ohne Android.
 */
final class SprachStille {

    /** So lange still nach dem letzten Wort = fertig. */
    static final int ENDE_MS = 1200;
    /** Mindestens so lange laut, damit ein Türschlag nicht als Sprechen zählt. */
    static final int REDE_MS = 200;
    private static final double MINDESTENS = 250, FAKTOR = 2.2;

    private final int rate;
    private double grund = -1;
    private int lautMs, stillMs;
    private boolean gesprochen;

    SprachStille(int rate) { this.rate = rate; }

    /** Ein Stück Ton; true = der Satz ist zu Ende. */
    boolean dazu(short[] buf, int n) {
        if (n <= 0) return false;
        double q = 0;
        for (int i = 0; i < n; i++) q += (double) buf[i] * buf[i];
        double rms = Math.sqrt(q / n);
        int ms = n * 1000 / rate;
        boolean laut = grund >= 0 && rms > Math.max(MINDESTENS, grund * FAKTOR);
        // Grundgeräusch: sinkt sofort, steigt langsam, damit lautes Sprechen es nicht hochzieht
        if (grund < 0 || rms < grund) grund = rms;
        else grund += (rms - grund) * (laut ? 0.01 : 0.1);
        if (laut) {
            lautMs += ms;
            stillMs = 0;
            if (lautMs >= REDE_MS) gesprochen = true;
        } else {
            stillMs += ms;
            if (!gesprochen && stillMs >= 300) lautMs = 0;
        }
        return gesprochen && stillMs >= ENDE_MS;
    }

    boolean gesprochen() { return gesprochen; }
}
