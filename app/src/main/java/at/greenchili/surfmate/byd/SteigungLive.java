package at.greenchili.surfmate.byd;

import org.json.JSONObject;

/**
 * 0.1.44 (P1 Lücken-Paket): Live-Steigung für Launcher (und Kombi). Bisher las der Sammler den Neigungssensor nur,
 * wenn eine Automation die Steigung nutzt ({@code BydEvent.SLOPE}); sonst kostet er nichts. Jetzt kann ein sichtbarer
 * Anzeiger die Messung für kurze Zeit anfordern ({@link #anfordern}); der Sammler liest dann bei jedem Durchlauf und
 * meldet den Wert hierher ({@link #gemessen}). Ausgeliefert wird nur ein frischer Wert ({@link #FRISCH_MS}); ein alter
 * oder fehlender Wert ist {@code null} – nie ein geratener.
 *
 * <p>Vorzeichen: wie der Sensor ({@code getSlope}, Prozent, im Sammler in Grad umgerechnet). Welche Richtung „bergauf“
 * ist, ist am Surf noch nicht am Auto belegt; die Anzeige nennt darum nur den Betrag und einen Pfeil nach Vorzeichen.
 */
public final class SteigungLive {

    /** So lange nach der letzten Anforderung liest der Sammler den Sensor. */
    public static final long FENSTER_MS = 30_000L;
    /** Nur so junge Messwerte gehen hinaus. */
    public static final long FRISCH_MS = 10_000L;
    /** Plausibel: Straßen bis ±60° (wie im Sammler). */
    public static final double MAX_GRAD = 60.0;

    private static volatile long angefordertBis;
    private static volatile double grad = Double.NaN;
    private static volatile long gemessenUm;

    private SteigungLive() {}

    /** Ein Anzeiger ist sichtbar: Sensor ab jetzt {@link #FENSTER_MS} lang lesen. */
    public static void anfordern(long jetzt) {
        angefordertBis = jetzt + FENSTER_MS;
    }

    public static boolean gewuenscht(long jetzt) {
        return jetzt < angefordertBis;
    }

    /** Vom Sammler: plausibler Messwert in Grad. */
    public static void gemessen(double g, long jetzt) {
        if (Double.isNaN(g) || Math.abs(g) > MAX_GRAD) return;
        grad = g;
        gemessenUm = jetzt;
    }

    /** Grad → Prozent (tan · 100), eine Nachkommastelle. */
    static double prozent(double g) {
        return Math.round(Math.tan(Math.toRadians(g)) * 1000.0) / 10.0;
    }

    /** Rein: frischer Wert als {pct, grad, alterMs}, sonst null. */
    static JSONObject json(double g, long um, long jetzt) {
        if (Double.isNaN(g) || um <= 0 || jetzt - um > FRISCH_MS || jetzt < um) return null;
        try {
            return new JSONObject().put("pct", prozent(g)).put("grad", Math.round(g * 10.0) / 10.0).put("alterMs", jetzt - um);
        } catch (Exception e) {
            return null;
        }
    }

    /** Für die Launcher-Zusammenfassung: frischer Wert oder {@link JSONObject#NULL}. */
    public static Object stand(long jetzt) {
        JSONObject o = json(grad, gemessenUm, jetzt);
        return o == null ? JSONObject.NULL : o;
    }

    /** Nur Tests. */
    static void zuruecksetzen() {
        angefordertBis = 0;
        grad = Double.NaN;
        gemessenUm = 0;
    }
}
