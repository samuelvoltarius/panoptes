package at.greenchili.surfmate.geo;

/**
 * Aufnahmezeit eines GPS-Fixes auf der Uhr seit dem Einschalten ({@code elapsedRealtime}), 0.1.43.51.
 *
 * <p>Manche Geräte stempeln GPS-Fixe mit der Wachzeit ({@code uptimeMillis}), die im Tiefschlaf stehen bleibt. Nach
 * einer Nacht im Schlaf sieht ein frischer Fix dann acht Stunden alt aus und wird überall verworfen (Ort an Clips,
 * Parkort, Karte). Hier wird so ein Stempel erkannt und umgerechnet.
 *
 * <p>Umgerechnet wird nur bei zwei unabhängigen Belegen: Der Fix ist laut seiner eigenen Weltzeit frisch, und als
 * Wachzeit gelesen ist er es auch, beide Alter passen zusammen. Sonst bleibt der Stempel, wie er ist. Damit bleibt ein
 * wirklich alter Fix (letzter Ort vor dem Schlaf, falsche Geräteuhr) alt und wird nie frisch gerechnet.
 *
 * <p>Idee: Overdrive #2548 (MIT, siehe THIRD_PARTY_NOTICES.md).
 */
public final class GpsZeit {

    static final long FRISCH_MS = 30_000L;
    /** So weit dürfen die beiden Alter auseinanderliegen. */
    static final long EINIG_MS = 10_000L;
    /** Lesereihenfolge der Uhren und Rundung. */
    static final long SPIEL_MS = 2_000L;
    /** Darunter ließen sich die beiden Uhren bei einem frischen Fix nicht unterscheiden. */
    static final long MIN_SCHLAF_MS = 2 * FRISCH_MS;

    /** Gesamter Schlaf seit dem Einschalten; −1 = noch nicht gelesen. */
    private static volatile long schlafMs = -1L;

    private GpsZeit() {}

    /** Laufzeit. {@code stempelMs} ≤ 0 (kein Stempel) kommt unverändert zurück. */
    public static long seitStart(String anbieter, long stempelMs, long weltzeitMs) {
        long seitStart = android.os.SystemClock.elapsedRealtime();
        long s = schlaf(schlafMs, seitStart - android.os.SystemClock.uptimeMillis());
        schlafMs = s;
        return seitStart(anbieter, stempelMs, weltzeitMs, seitStart, s, System.currentTimeMillis());
    }

    /** Kleines Zittern beim Lesen der Uhren nicht übernehmen, sonst bekäme derselbe Fix zwei Zeiten. */
    static long schlaf(long gemerkt, long gelesen) {
        return gemerkt >= 0 && Math.abs(gelesen - gemerkt) <= SPIEL_MS ? gemerkt : Math.max(0L, gelesen);
    }

    static long seitStart(String anbieter, long stempelMs, long weltzeitMs, long jetztSeitStart, long schlaf,
                          long jetztWelt) {
        if (!"gps".equals(anbieter) || stempelMs <= 0 || weltzeitMs <= 0 || schlaf < MIN_SCHLAF_MS) return stempelMs;
        long alterWelt = jetztWelt - weltzeitMs;
        long alterWach = jetztSeitStart - schlaf - stempelMs;
        boolean frisch = Math.abs(alterWelt) <= FRISCH_MS && alterWach >= -SPIEL_MS && alterWach <= FRISCH_MS;
        if (!frisch || Math.abs(alterWelt - alterWach) > EINIG_MS) return stempelMs;
        return Math.min(stempelMs + schlaf, jetztSeitStart);
    }
}
