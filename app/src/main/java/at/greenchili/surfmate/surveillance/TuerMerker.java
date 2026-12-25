package at.greenchili.surfmate.surveillance;

import java.util.HashMap;
import java.util.Map;

/**
 * 0.1.43.51: merkt sich aus den vorhandenen Tür-Ereignissen, ob eine Tür offen ist und wann zuletzt eine zuging. Damit
 * gilt das eigene Zuschlagen beim Aussteigen nicht als Parkstoß. Fragt selbst nichts ab.
 */
public final class TuerMerker {

    /** Fehlt das „zu“ einmal, gilt eine Tür nicht ewig als offen: sonst bliebe jeder Stoß still. */
    static final long OFFEN_GILT_MS = 15 * 60_000L;
    private static final Map<Integer, Long> OFFEN = new HashMap<>();
    private static long letztesZu;

    private TuerMerker() {}

    public static synchronized void merke(int bereich, boolean offen, long jetzt) {
        if (offen) {
            OFFEN.put(bereich, jetzt);
        } else {
            OFFEN.remove(bereich);
            letztesZu = jetzt;
        }
    }

    static boolean offen() {
        return offen(System.currentTimeMillis());
    }

    static synchronized boolean offen(long jetzt) {
        for (long seit : OFFEN.values()) if (jetzt - seit >= 0 && jetzt - seit < OFFEN_GILT_MS) return true;
        return false;
    }

    static synchronized long letztesZu() {
        return letztesZu;
    }

    static synchronized void leeren() {
        OFFEN.clear();
        letztesZu = 0;
    }
}
