package at.greenchili.surfmate.surveillance;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 0.1.43.51 „Auto ist noch offen“: reine Regel, was einige Minuten nach dem Abstellen noch offen ist. Unbekannte Werte
 * zählen nie als offen, und gemeldet wird nur, was zwei Lesungen hintereinander offen war.
 */
final class OffenGelassen {

    /** So lange nach dem Abstellen wird nachgesehen (einmal je Halt). */
    static final long WARTE_MS = 5 * 60_000L;
    /** Zweite Lesung zur Bestätigung. */
    static final long BESTAETIGEN_MS = 20_000L;
    /** Sitzt noch jemand am Steuer: später noch einmal, höchstens so oft. */
    static final int MAX_VERTAGT = 5;

    /** Textschlüssel unter {@code notifications.}, in fester Reihenfolge. */
    static final String SCHLOSS = "offen_schloss", TUER = "offen_tuer", KOFFERRAUM = "offen_kofferraum",
            FENSTER = "offen_fenster";

    private OffenGelassen() {}

    /**
     * @param gesperrt TRUE/FALSE, null = unbekannt
     * @param tueren   {vorne links, vorne rechts, hinten links, hinten rechts, Motorhaube, Kofferraum, …}: 1 = offen
     * @param fenster  vier Seitenfenster: 1 = offen
     */
    static List<String> offen(Boolean gesperrt, int[] tueren, int[] fenster) {
        List<String> l = new ArrayList<>();
        if (Boolean.FALSE.equals(gesperrt)) l.add(SCHLOSS);
        boolean tuer = false;
        for (int i = 0; tueren != null && i < 4 && i < tueren.length; i++) tuer |= tueren[i] == 1;
        if (tuer) l.add(TUER);
        if (tueren != null && tueren.length > 5 && tueren[5] == 1) l.add(KOFFERRAUM);
        boolean f = false;
        for (int i = 0; fenster != null && i < fenster.length; i++) f |= fenster[i] == 1;
        if (f) l.add(FENSTER);
        return l;
    }

    /** Nur was in beiden Lesungen offen war. */
    static List<String> beide(List<String> erste, List<String> zweite) {
        List<String> l = new ArrayList<>(erste);
        l.retainAll(zweite);
        return l.isEmpty() ? Collections.<String>emptyList() : l;
    }

    /** Vertagen, solange jemand am Steuer sitzt (1 = besetzt; unbekannt vertagt nicht). */
    static boolean vertagen(int fahrersitz, int schonVertagt) {
        return fahrersitz == 1 && schonVertagt < MAX_VERTAGT;
    }
}
