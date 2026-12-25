package at.greenchili.surfmate.surveillance;

/**
 * 0.1.43.51 „Auto fährt ohne dein Handy“: reine Regel je Fahrt. Frühestens {@link #WARTE_MS} nach Zündung an und erst,
 * wenn das Auto wirklich fährt (Gang nicht P – Vorklimatisieren zählt nicht), wird gefragt, ob ein gewähltes Handy per
 * Bluetooth da ist. Gemeldet wird nur nach zwei klaren „nein“ hintereinander. Ist Bluetooth aus oder antwortet die App
 * nicht, gibt es keine Meldung.
 */
public final class Fremdfahrt {

    static final long WARTE_MS = 60_000L;
    static final long TAKT_MS = 15_000L;
    /** Nach „Das bin ich“ so lange Ruhe. */
    public static final long RUHE_MS = 12 * 3_600_000L;
    static final int NEIN_NOETIG = 2;
    static final int MAX_UNKLAR = 4;

    enum Handy { DA, NICHT_DA, UNKLAR }
    enum Schritt { WARTEN, FRAGEN, ENDE }

    private final long start;
    private int nein, unklar;
    private boolean fertig;

    Fremdfahrt(long start) {
        this.start = start;
    }

    synchronized Schritt takt(long jetzt, boolean faehrt) {
        if (fertig) return Schritt.ENDE;
        if (jetzt - start < WARTE_MS) return Schritt.WARTEN;
        // Nach dem ersten „nein“ an der Ampel in P weiterfragen: gefahren ist das Auto ja schon.
        return faehrt || nein > 0 || unklar > 0 ? Schritt.FRAGEN : Schritt.WARTEN;
    }

    /** @return true = jetzt melden (genau einmal je Fahrt). */
    synchronized boolean antwort(Handy h) {
        if (fertig) return false;
        switch (h) {
            case DA:
                fertig = true;
                return false;
            case NICHT_DA:
                if (++nein < NEIN_NOETIG) return false;
                fertig = true;
                return true;
            default:
                nein = 0;
                if (++unklar >= MAX_UNKLAR) fertig = true;
                return false;
        }
    }

    synchronized boolean fertig() {
        return fertig;
    }
}
