package at.greenchili.surfmate.planer;

import org.json.JSONObject;

import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * 0.1.43.40 Autowerte (AUTOWERTE_VERTRAG §1b/§5, Planer API_FUER_SURFMATE §22.3): der Rumpf an
 * {@code POST fahrt-kennzahlen}. Rein – gesendet wird er von {@link FaktorLernen} (ein Versand je Fahrt, derselbe
 * Schalter {@code planner.faktorSenden}); dort ersetzt er {@code modell-verbrauch}, sobald der Satz bestätigt ist.
 *
 * <ul>
 *   <li>Nur Fahrten mit mindestens {@link #KM_MIN} km und {@link #MIN_MIN} min, Ø 20–160 km/h, ohne Laden unterwegs.</li>
 *   <li>Ausschließlich {@link #ERLAUBT}: km, Dauer, kWh aus dem Akku (ersatzweise Akku in Prozent am Anfang und Ende),
 *       mittlere Außentemperatur, Höhenmeter und eine zufällige {@code fahrt_id}. <b>Nie</b> Ort, Uhrzeit, Datum,
 *       Kennzeichen oder VIN; die {@code fahrt_id} kommt aus {@link SecureRandom}, nicht aus Zeit oder Ort.</li>
 * </ul>
 */
public final class FahrtKennzahlen {

    static final double KM_MIN = 10, KM_MAX = 1500, KMH_MIN = 20, KMH_MAX = 160;
    static final double MIN_MIN = 8;
    static final String OP = "fahrt-kennzahlen";
    static final String OP_LERNEN = "autowerte/lernen";

    /** Die einzigen Felder, die je an {@code fahrt-kennzahlen} gehen (Vertrag §1b und Planer §22.3). */
    static final Set<String> ERLAUBT = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "auto", "km", "dauer_min", "kwh", "temp_c", "auf_m", "ab_m", "fahrt_id", "soc_start", "soc_ende")));

    private FahrtKennzahlen() {}

    /** Rein: taugt die Fahrt? (≥ 10 km, ≥ 8 min, Ø 20–160 km/h, kein Laden unterwegs, Energie bekannt) */
    static boolean taugt(FaktorLernen.Fahrt f) {
        if (f == null || !(f.km >= KM_MIN) || f.km > KM_MAX || !(f.dauerMin >= MIN_MIN)) return false;
        double kmh = f.km / (f.dauerMin / 60.0);
        if (kmh < KMH_MIN || kmh > KMH_MAX) return false;
        boolean socDa = f.socStart > 0 && f.socStart <= 100 && f.socEnde > 0;
        if (socDa && f.socEnde > f.socStart) return false;   // Akku gestiegen = unterwegs geladen
        if (kwh(f) != null) return true;
        return socDa && f.socStart > f.socEnde;
    }

    static Double kwh(FaktorLernen.Fahrt f) {
        if (f.kwhStart > 0 && f.kwhEnde > 0 && f.kwhStart > f.kwhEnde) {
            double k = f.kwhStart - f.kwhEnde;
            if (k > 0 && k < 500) return k;
        }
        return null;
    }

    /** Rein: der Rumpf an {@code fahrt-kennzahlen} – ausschließlich Felder aus {@link #ERLAUBT}. */
    static JSONObject anfrage(String autoId, FaktorLernen.Fahrt f, String fahrtId) throws Exception {
        JSONObject b = new JSONObject();
        if (autoId != null && !autoId.isEmpty()) b.put("auto", autoId);
        b.put("km", Math.round(f.km * 10) / 10.0);
        b.put("dauer_min", Math.round(f.dauerMin));
        Double k = kwh(f);
        if (k != null) {
            b.put("kwh", Math.round(k * 100) / 100.0);
        } else {
            b.put("soc_start", Math.round(f.socStart * 10) / 10.0);
            b.put("soc_ende", Math.round(f.socEnde * 10) / 10.0);
        }
        if (f.tempC != null && f.tempC > -45 && f.tempC < 60) b.put("temp_c", Math.round(f.tempC * 10) / 10.0);
        if (f.aufM != null && f.aufM >= 0 && f.aufM < 20_000) b.put("auf_m", Math.round(f.aufM));
        if (f.abM != null && f.abM >= 0 && f.abM < 20_000) b.put("ab_m", Math.round(f.abM));
        b.put("fahrt_id", fahrtId);
        return b;
    }

    static boolean idGueltig(String id) {
        return id != null && id.matches("^[A-Za-z0-9_-]{8,64}$");
    }

    private static final SecureRandom ZUFALL = new SecureRandom();

    /** 16 Hex-Zeichen aus SecureRandom – ohne Bezug zu Zeit oder Ort. */
    static String zufall() {
        byte[] b = new byte[8];
        ZUFALL.nextBytes(b);
        StringBuilder s = new StringBuilder(16);
        for (byte x : b) s.append(String.format(java.util.Locale.ROOT, "%02x", x & 0xff));
        return s.toString();
    }
}
