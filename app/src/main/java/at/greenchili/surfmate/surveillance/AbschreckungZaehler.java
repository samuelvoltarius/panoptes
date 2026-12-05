package at.greenchili.surfmate.surveillance;

/**
 * 0.1.43.30 (Tacho-Waechter): merkt sich, wann die Bildschirm-Abschreckung ({@link ScreenDeterrent}) eine neue Anzeige
 * begonnen hat, damit die Rueckkehr-Meldung sagen kann „Abschreckung lief n-mal“. Nur im Speicher des Kern-Prozesses
 * (nach einem Neustart des Kerns weg, dann sagt die Meldung nichts darueber), hoechstens {@link #PLAETZE} Zeitpunkte.
 * Kein Ort, keine Bilder, nur Zeitpunkte.
 */
public final class AbschreckungZaehler {

    static final int PLAETZE = 64;
    private static final long[] ZEITEN = new long[PLAETZE];
    private static int naechster = 0, belegt = 0;

    private AbschreckungZaehler() {}

    /** Eine neue Anzeige hat begonnen (Wanduhr in ms). */
    public static synchronized void gezeigt(long ms) {
        ZEITEN[naechster] = ms;
        naechster = (naechster + 1) % PLAETZE;
        if (belegt < PLAETZE) belegt++;
    }

    /** Anzahl Anzeigen in [abMs, bisMs]. */
    public static synchronized int zwischen(long abMs, long bisMs) {
        int n = 0;
        for (int i = 0; i < belegt; i++) if (ZEITEN[i] >= abMs && ZEITEN[i] <= bisMs) n++;
        return n;
    }

    /** Nur fuer Tests. */
    static synchronized void leeren() {
        naechster = 0;
        belegt = 0;
    }
}
