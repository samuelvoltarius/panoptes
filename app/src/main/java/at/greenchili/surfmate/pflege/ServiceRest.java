package at.greenchili.surfmate.pflege;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 0.1.43.59: Resttage und Rest-Kilometer bis zum Service, wie sie das Auto selbst zählt. Rein: Ausgabe von
 * {@code content query --uri content://com.byd.carStatusProvider/car_status} lesen (am Dolphin Surf belegt: 213 Tage,
 * 28.373 km; Spalten {@code key} und {@code value}). Fehlt ein Wert, ist er unsinnig oder die Zeile nicht eindeutig, gibt es ihn nicht; geraten wird nie.
 */
public final class ServiceRest {

    public static final String URI = "content://com.byd.carStatusProvider/car_status";
    static final String ZEILE_TAGE = "car_status_maintenance_time", ZEILE_KM = "car_status_maintenance_mile";
    /** Mehr als 990 Tage lässt BYD nicht einstellen; 991 Tage, 20.001 km und 34.001 km heißen dort „nicht benutzt“. */
    static final int TAGE_MAX = 990, KM_MAX = 99_999, KM_LEER_A = 20_001, KM_LEER_B = 34_001;
    /** Älter wird nichts mehr angezeigt (das Auto stand lange, die Tage stimmen nicht mehr). */
    static final long GILT_MS = 14L * 24 * 3_600_000L;

    /** Je null = unbekannt; mindestens einer ist da. */
    final Integer tage;
    final Integer km;
    /** Wann gelesen (ms). */
    final long stand;

    private ServiceRest(Integer tage, Integer km, long stand) {
        this.tage = tage;
        this.km = km;
        this.stand = stand;
    }

    /** Geprüfter Stand oder null, wenn keiner der beiden Werte brauchbar ist. */
    static ServiceRest aus(Integer tage, Integer km, long stand) {
        Integer t = tage != null && tage >= 0 && tage <= TAGE_MAX ? tage : null;
        Integer k = km != null && km >= 0 && km <= KM_MAX && km != KM_LEER_A && km != KM_LEER_B ? km : null;
        return t == null && k == null ? null : new ServiceRest(t, k, stand);
    }

    static ServiceRest ausAusgabe(String ausgabe, long jetzt) {
        return aus(zaehler(ausgabe, ZEILE_TAGE, "maintenance_time_switch_state"),
                zaehler(ausgabe, ZEILE_KM, "maintenance_mile_switch_state"), jetzt);
    }

    /**
     * Zähler, geprüft an seinen Nachbarzeilen: mehr als das eingestellte Intervall ({@code set_…}) ist Unsinn; 0 heißt nur
     * bei eingeschalteter Erinnerung (1) „fällig“, sonst „nie gesetzt“; Schalter 2 meint den Hybrid-Zähler, nicht diesen.
     */
    private static Integer zaehler(String ausgabe, String name, String schalterZeile) {
        Integer w = wert(ausgabe, name), soll = wert(ausgabe, "set_" + name), schalter = wert(ausgabe, schalterZeile);
        if (w == null || soll != null && soll > 0 && w > soll || schalter != null && schalter == 2) return null;
        return w == 0 && (schalter == null || schalter != 1) ? null : w;
    }

    private static final Pattern FELD = Pattern.compile("(?:^Row: \\d+ |, )([A-Za-z0-9_]+)=(.*?)(?=, [A-Za-z0-9_]+=|$)");

    /**
     * Zahl zu {@code name}: als eigene Spalte ({@code name=213}) oder als Zeile mit Namens- und Wertspalte. Ohne Spalte
     * {@code value} zählt nur eine einzige weitere Zahl in der Zeile (die laufende {@code _id} nicht); sonst null.
     */
    static Integer wert(String ausgabe, String name) {
        if (ausgabe == null) return null;
        Integer gefunden = null;
        for (String roh : ausgabe.split("\\r?\\n")) {
            String zeile = roh.trim();
            boolean passt = false;
            String direkt = null, value = null, einzige = null;
            int zahlen = 0;
            Matcher m = FELD.matcher(zeile);
            while (m.find()) {
                String k = m.group(1), v = m.group(2).trim();
                if (k.equals(name)) direkt = v;
                else if (v.equals(name)) passt = true;
                else if (k.equalsIgnoreCase("value")) value = v;
                else if (!k.equalsIgnoreCase("_id") && !k.equalsIgnoreCase("id") && ganz(v) != null) {
                    einzige = v;
                    zahlen++;
                }
            }
            if (direkt == null && !passt) continue;
            Integer w = ganz(direkt != null ? direkt : value != null ? value : zahlen == 1 ? einzige : null);
            if (w == null || gefunden != null && !gefunden.equals(w)) return null;   // widersprüchlich
            gefunden = w;
        }
        return gefunden;
    }

    private static Integer ganz(String s) {
        return s != null && s.matches("-?\\d{1,7}") ? Integer.valueOf(s) : null;
    }

    boolean gilt(long jetzt) {
        return jetzt >= stand - 3_600_000L && jetzt - stand <= GILT_MS;
    }

    /** Stufen und Vorlauf wie bei den eigenen Einträgen ({@link PflegeRegel}): was zuerst kommt. */
    String stufe() {
        if (tage != null && tage == 0 || km != null && km == 0) return PflegeRegel.FAELLIG;
        return tage != null && tage <= PflegeRegel.VORLAUF_TAGE || km != null && km <= PflegeRegel.VORLAUF_KM
                ? PflegeRegel.BALD : PflegeRegel.OK;
    }

    /** API-Block {@code service}: {@code restTage}, {@code restKm} (je Zahl oder null), {@code stufe}, {@code stand} (ms). */
    public JSONObject alsJson() throws JSONException {
        return new JSONObject().put("restTage", tage == null ? JSONObject.NULL : tage)
                .put("restKm", km == null ? JSONObject.NULL : km).put("stufe", stufe()).put("stand", stand);
    }

    static ServiceRest ausJson(JSONObject o) {
        if (o == null) return null;
        return aus(o.isNull("restTage") ? null : (Integer) o.optInt("restTage", -1),
                o.isNull("restKm") ? null : (Integer) o.optInt("restKm", -1), o.optLong("stand", 0));
    }
}
