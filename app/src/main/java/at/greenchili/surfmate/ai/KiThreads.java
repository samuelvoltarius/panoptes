package at.greenchili.surfmate.ai;

import org.json.JSONObject;

/**
 * Hilfsthreads der KI-Erkennung (0.1.43.51). Schalter {@code surveillance.kiThreads}: „1“ (Standard) oder „4“ (wie bis
 * 0.1.43.50).
 *
 * <p>{@code Interpreter.Options.setNumThreads} erreicht nur die Rechenschritte, die XNNPACK auslässt (33 von 435 bei
 * yolo26n mit LiteRT 1.4). XNNPACK selbst rechnet ohnehin auf einem Thread. Die drei weiteren Threads werden bei jedem
 * Lauf für unter 1 ms Arbeit geweckt und warten danach aktiv; Overdrive hat dafür auf DiLink 3 rund 11 ms
 * Prozessorzeit je Lauf gemessen (Upstream #2007, MIT; hier selbst geschrieben, am eigenen Auto noch nicht gemessen).
 * Modell, Eingabe, Schwellen und Ergebnis sind mit beiden Werten gleich, nur die Verteilung der Arbeit ändert sich.
 */
public final class KiThreads {

    public static final String SCHALTER = "kiThreads";
    public static final int STANDARD = 1;
    public static final int FRUEHER = 4;

    private KiThreads() {}

    /** Nur die beiden angebotenen Werte; alles andere (fehlt, kaputt) = Standard. */
    public static int anzahl(JSONObject root) {
        JSONObject s = root == null ? null : root.optJSONObject("surveillance");
        return s != null && String.valueOf(FRUEHER).equals(s.optString(SCHALTER, "")) ? FRUEHER : STANDARD;
    }

    /** Laufzeit; gilt für den nächsten Start der Erkennung. */
    public static int anzahl() {
        try {
            return anzahl(at.greenchili.surfmate.config.UnifiedConfigManager.loadConfig());
        } catch (Throwable t) {
            return STANDARD;
        }
    }
}
