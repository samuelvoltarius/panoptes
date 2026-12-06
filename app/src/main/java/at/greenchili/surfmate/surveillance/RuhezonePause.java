package at.greenchili.surfmate.surveillance;

/**
 * P4 (06.12.2026): Ruhezonen pausieren den Wächter wirklich – reine Regeln, getestet in {@code RuhezonePauseTest}.
 *
 * <p>Befund vorher: Alle Wege zum Scharfschalten fragen die Ruhezone ab, aber nur EINMAL vorher. Die Zone wurde nur an
 * der Kante „draußen → drinnen“ ({@code SafeLocationManager.onLocationUpdate}) umgesetzt. Kam die Kante, während das
 * Scharfschalten lief (GPS-Fix spät nach dem Parken), oder wurde der Wächter auf einem anderen Weg scharf, während die
 * Zone schon galt, blieb er in der Ruhezone scharf. Und nach einem Kern-Neustart wusste die Zone bis zum ersten Live-Fix
 * nichts vom gemerkten Standort.
 *
 * <p>Jetzt: Nachprüfung direkt nach dem Scharfschalten und im 5-Minuten-Takt des Stands; ein gemerkter Standort zählt
 * nach dem Neustart nur, wenn er höchstens {@link #CACHE_MAX_ALTER_MS} alt ist (sonst lieber scharf als blind).
 */
public final class RuhezonePause {

    /** So alt darf ein gemerkter GPS-Standort höchstens sein, um nach dem Neustart eine Ruhezone zu belegen. */
    public static final long CACHE_MAX_ALTER_MS = 30 * 60_000L;

    private RuhezonePause() {}

    /** Wächter ist scharf, das Auto steht aber in einer aktiven Ruhezone → pausieren. */
    public static boolean mussPausieren(boolean inRuhezone, boolean waechterScharf) {
        return inRuhezone && waechterScharf;
    }

    /**
     * Darf ein gemerkter Standort (aus der Datei, vor dem Neustart) die Ruhezone belegen?
     * Nur mit gültiger Zeit, nicht aus der Zukunft (Uhr-Sprung) und nicht zu alt.
     */
    public static boolean cacheBrauchbar(long fixZeitMs, long jetztMs) {
        if (fixZeitMs <= 0 || jetztMs <= 0) return false;
        long alter = jetztMs - fixZeitMs;
        return alter >= -60_000L && alter <= CACHE_MAX_ALTER_MS;
    }
}
