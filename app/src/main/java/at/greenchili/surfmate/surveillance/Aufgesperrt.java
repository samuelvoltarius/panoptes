package at.greenchili.surfmate.surveillance;

/**
 * 0.1.43.51 „Auto wurde aufgesperrt“: reine Regel über die Schlosswerte, die der Wächter ohnehin liest.
 *
 * <p>Alte Werte täuschen leicht: Die BYD-Cloud liefert beim Anmelden bis zu fünf Minuten alte Stände nach, und beim
 * Abstellen ist das Auto oft noch von der Fahrt her zugesperrt. Deshalb gilt: Zu und auf müssen aus derselben Quelle
 * kommen, sobald das Auto selbst Werte liefert zählt die Cloud nicht mehr, und gemeldet wird nur, wenn nach dem
 * Abstellen wirklich zugesperrt wurde (Wechsel auf → zu gesehen) oder das Auto schon {@link #STEHT_ZU_MS} zu ist.
 */
final class Aufgesperrt {

    static final long STEHT_ZU_MS = 5 * 60_000L;
    static final long ABSTAND_MS = 60_000L;

    /** Letzter Stand je Quelle: [0] Cloud, [1] Auto selbst; null = noch keiner. */
    private final Boolean[] zu = new Boolean[2];
    private final long[] zuSeit = new long[2];
    private final boolean[] selbstZugesperrt = new boolean[2];
    private boolean autoLiefert;
    private long letzteMeldung = Long.MIN_VALUE;

    /** Neuer Halt oder Zündung an: alles vergessen. */
    synchronized void neuerHalt() {
        for (int i = 0; i < 2; i++) {
            zu[i] = null;
            selbstZugesperrt[i] = false;
        }
        autoLiefert = false;
        letzteMeldung = Long.MIN_VALUE;
    }

    /** @return true, wenn jetzt „aufgesperrt“ zu melden ist. */
    synchronized boolean wert(boolean gesperrt, boolean vomAuto, long jetzt) {
        if (vomAuto) autoLiefert = true;
        else if (autoLiefert) return false;
        int q = vomAuto ? 1 : 0;
        Boolean vorher = zu[q];
        zu[q] = gesperrt;
        if (gesperrt) {
            if (vorher == null || !vorher) zuSeit[q] = jetzt;
            if (vorher != null && !vorher) selbstZugesperrt[q] = true;
            return false;
        }
        if (vorher == null || !vorher) return false;
        boolean gilt = selbstZugesperrt[q] || jetzt - zuSeit[q] >= STEHT_ZU_MS;
        selbstZugesperrt[q] = false;
        if (!gilt || (letzteMeldung != Long.MIN_VALUE && jetzt - letzteMeldung < ABSTAND_MS)) return false;
        letzteMeldung = jetzt;
        return true;
    }
}
