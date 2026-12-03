package at.greenchili.surfmate.tacho;

/**
 * 0.1.43.28 (Tacho-Ausbau, Punkt 1): Verbrauch in kWh/100 km fuer das Tacho-Element {@code verbrauch}.
 *
 * <p>Gerechnet aus der Akku-Leistung (kW, wie {@code hvBatteryPowerKw}, negativ = Rekuperation) und dem Tempo, jeweils
 * ueber die Zeit zwischen zwei Takten der Tacho-Ansicht. Daher gilt: gezaehlt wird nur, solange eine Ansicht laeuft.
 * <ul>
 *   <li>{@code fahrt}: seit Fahrtbeginn. Eine neue Fahrt beginnt nach {@link #PAUSE_NEU_MS} ohne Bewegung.</li>
 *   <li>{@code gleitend}: ueber etwa die letzten {@link #FENSTER_KM} km (abklingendes Mittel nach Strecke).</li>
 * </ul>
 * Beide erst ab {@link #MIN_KM} km; davor {@code NaN} (dann zeigt die Ansicht den Gesamtschnitt des Autos, falls es
 * einen meldet). Luecken ueber {@link #MAX_SCHRITT_MS} (Ansicht pausiert) werden nicht ueberbrueckt.
 */
public final class TachoVerbrauch {

    public static final double MIN_KM = 1.0;
    public static final double FENSTER_KM = 10.0;
    public static final long MAX_SCHRITT_MS = 5_000L;
    public static final long PAUSE_NEU_MS = 30 * 60_000L;

    private long letzt = -1, stillSeit = -1;
    private double km, kwh, gKm, gKwh;

    /** Ein Takt mit Leistung (kW) und Tempo (km/h). Unbekannte Werte zaehlen nicht. */
    synchronized void schritt(double kw, double kmh, long jetzt) {
        boolean bewegt = !Double.isNaN(kmh) && kmh > 1;
        if (bewegt) {
            if (stillSeit >= 0 && jetzt - stillSeit >= PAUSE_NEU_MS) neu();
            stillSeit = -1;
        } else if (stillSeit < 0) {
            stillSeit = jetzt;
        }
        long dt = letzt < 0 ? 0 : jetzt - letzt;
        letzt = jetzt;
        if (dt <= 0 || dt > MAX_SCHRITT_MS || Double.isNaN(kw) || Double.isNaN(kmh) || kmh < 0 || kmh > 300
                || kw < -500 || kw > 800) return;
        double h = dt / 3_600_000.0, dkm = kmh * h, dkwh = kw * h;
        km += dkm;
        kwh += dkwh;
        // Abklingendes Mittel nach Strecke: alter Anteil schrumpft je gefahrenem km.
        double k = Math.exp(-dkm / FENSTER_KM);
        gKm = gKm * k + dkm;
        gKwh = gKwh * k + dkwh;
    }

    private void neu() { km = kwh = gKm = gKwh = 0; }

    synchronized double fahrt() { return km >= MIN_KM ? rund(kwh / km * 100) : Double.NaN; }

    synchronized double gleitend() {
        // gKm strebt gegen FENSTER_KM; ab MIN_KM gefahrener Strecke aussagekraeftig.
        return km >= MIN_KM && gKm > 0 ? rund(gKwh / gKm * 100) : Double.NaN;
    }

    private static double rund(double v) {
        if (Double.isNaN(v) || Double.isInfinite(v) || v < -50 || v > 100) return Double.NaN;
        return Math.round(v * 10) / 10.0;
    }

    static final TachoVerbrauch KERN = new TachoVerbrauch();
}
