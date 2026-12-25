package at.greenchili.surfmate.handy;

import org.json.JSONObject;

/**
 * 0.1.43.51 Zusatzsperre für „Aufsperren beim Annähern“: Wer zum Auto geht, bewegt das Handy. Liegt es laut eigenem
 * Bewegungssensor seit {@link #MAX_S} Sekunden still, passt das nicht zur gemeldeten Annäherung (GPS-Sprung, falscher
 * Standort) und das Auto bleibt zu.
 *
 * <p>Das Handy (ab 0.6.4) meldet nur {@code stillSeitS}, entschieden wird hier. Die Angabe kann nur sperren, nie
 * aufsperren: Fehlt sie (ältere App, Handy ohne Bewegungssensor), gelten die übrigen Prüfungen wie bisher. Sie steht
 * nicht in der Signatur, weil ein Auto mit älterem Panoptes die Signatur sonst ablehnen und die Automatik abschalten
 * würde. Aufsperren von Hand am Handy läuft nicht hier durch.
 */
enum StillGelegen {
    /** Nicht gemeldet: Verhalten wie bisher. */
    UNBEKANNT,
    /** Vor Kurzem bewegt. */
    BEWEGT,
    /** Seit {@link #MAX_S} oder länger unbewegt: nicht aufsperren. */
    ZU_LANGE,
    /** Gemeldet, aber keine sinnvolle Zahl: Anfrage ablehnen. */
    UNGUELTIG;

    static final String FELD = "stillSeitS";
    static final String GRUND = "handy_liegt_still";
    /** 10 Minuten. Auf dem Weg zum Auto (die App verlangt vorher über 120 m Abstand) meldet der Sensor viel früher. */
    static final long MAX_S = 10 * 60L;

    static StillGelegen aus(JSONObject anfrage) {
        if (anfrage == null || anfrage.isNull(FELD)) return UNBEKANNT;
        Object o = anfrage.opt(FELD);
        if (!(o instanceof Number)) return UNGUELTIG;
        double s = ((Number) o).doubleValue();
        if (Double.isNaN(s) || Double.isInfinite(s) || s < 0) return UNGUELTIG;
        return s >= MAX_S ? ZU_LANGE : BEWEGT;
    }
}
