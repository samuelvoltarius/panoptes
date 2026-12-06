package at.greenchili.surfmate.byd;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * P3 (06.12.2026): Sitzmemory nach Teilen abrufen – Sitz, Spiegel, Lenkrad, Innenlicht. Rein.
 *
 * <p>Die Achsen stehen schon in {@link BodyworkSeatProbe#fullAxes()} (Spiegel LEFT_/RIGHT_, Lenkrad ST_H/ST_V, sieben
 * Sitzachsen). Bisher ging beim Abrufen immer alles zugleich. Ein Teil, das nicht gewählt ist, bekommt keinen
 * gespeicherten Wert: {@code applyFull} liest dafür den aktuellen Wert und schreibt ihn unverändert zurück, es bewegt
 * sich also nicht. Ohne Angabe gilt „alle“ (Verhalten wie bisher).
 */
public final class PositionTeile {

    private PositionTeile() {}

    public static final String SITZ = "sitz", SPIEGEL = "spiegel", LENKRAD = "lenkrad", LICHT = "licht";
    public static final String ALLE = "alle";

    /** Teil einer Achse oder null (unbekannte Achse). */
    public static String teil(String achse) {
        if (achse == null) return null;
        String a = achse.trim().toUpperCase(Locale.ROOT);
        if (a.startsWith("LEFT_") || a.startsWith("RIGHT_")) return SPIEGEL;
        if (a.startsWith("ST_")) return LENKRAD;
        switch (a) {
            case "HORIZONTAL": case "BACKREST": case "HEIGHT": case "SITPOINT":
            case "LEGHOLDER": case "HEADREST_H": case "HEADREST_V":
                return SITZ;
            default:
                return null;
        }
    }

    /**
     * Gewählte Teile aus der Angabe ({@code "alle"}, leer, oder Komma-Liste wie {@code "sitz,lenkrad"} bzw.
     * Unterstrich {@code "sitz_lenkrad"}). Null = ungültige Angabe.
     */
    public static Set<String> waehle(String roh) {
        Set<String> s = new LinkedHashSet<>();
        if (roh == null || roh.trim().isEmpty() || ALLE.equalsIgnoreCase(roh.trim())) {
            s.add(SITZ); s.add(SPIEGEL); s.add(LENKRAD); s.add(LICHT);
            return s;
        }
        for (String t : roh.toLowerCase(Locale.ROOT).split("[,_\\s]+")) {
            if (t.isEmpty()) continue;
            if (!SITZ.equals(t) && !SPIEGEL.equals(t) && !LENKRAD.equals(t) && !LICHT.equals(t)) return null;
            s.add(t);
        }
        return s.isEmpty() ? null : s;
    }

    /** Nur die gespeicherten Werte der gewählten Teile; Unbekanntes fällt weg. */
    public static Map<String, Float> filter(Map<String, Float> werte, Set<String> teile) {
        Map<String, Float> r = new LinkedHashMap<>();
        if (werte == null || teile == null) return r;
        for (Map.Entry<String, Float> e : werte.entrySet()) {
            String t = teil(e.getKey());
            if (t != null && teile.contains(t)) r.put(e.getKey(), e.getValue());
        }
        return r;
    }

    /** Ob überhaupt eine Achse aus den gewählten Teilen gespeichert ist. */
    public static boolean hatGeometrie(Map<String, Float> werte, Set<String> teile) {
        return !filter(werte, teile).isEmpty();
    }
}
