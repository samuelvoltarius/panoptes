package at.greenchili.surfmate.byd.cloud;

import at.greenchili.surfmate.mqtt.VerbrauchPlausibel;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 0.1.43.25: Wochenkurve aus BYDs Energy-Endpunkt ({@code /vehicleInfo/vehicle/getEnergyConsumption}, wie pyBYD
 * 0.0.91 {@code _api/energy.py}): {@code selfGraph} = eigener Verbrauch der letzten 7 Tage, {@code autoModelGraph} =
 * Schnitt des gleichen Modells. Rein und testbar.
 *
 * <p>Regeln: 0 heißt „an dem Tag nicht gefahren“ → {@code null}; Werte außerhalb 5–60 kWh/100 km → {@code null}
 * ({@link VerbrauchPlausibel}); ein Modellschnitt aus lauter Nullen (pyBYD: ohne Modellnamen füllt BYD Nullen) →
 * {@code modell = null}. Andere Einheiten als kWh/100 km (Verbrenner-Sicht) werden nicht angezeigt.
 */
public final class EnergieWoche {

    private EnergieWoche() {}

    /** Höchstens so viele Tage werden übernommen (BYD liefert 7). */
    static final int MAX_TAGE = 14;

    /**
     * Antwort (entschlüsselt) → {@code {stand, einheit, selbst[], modell[]|null, selbstSchnitt, modellSchnitt,
     * tageMitFahrt}} oder null, wenn nichts Brauchbares drin ist.
     */
    public static JSONObject auswerten(JSONObject antwort, long jetzt) throws Exception {
        if (antwort == null) return null;
        JSONObject self = antwort.optJSONObject("selfGraph");
        if (self == null || !kwhEinheit(self.optString("energyConsumptionUnit", ""))) return null;
        JSONArray selbst = reihe(self.optJSONArray("energyConsumption"));
        if (selbst == null || anzahlWerte(selbst) == 0) return null;

        JSONObject auto = antwort.optJSONObject("autoModelGraph");
        JSONArray modell = null;
        if (auto != null) {
            String e = auto.optString("energyConsumptionUnit", "");
            modell = e.isEmpty() || kwhEinheit(e) ? reihe(auto.optJSONArray("energyConsumption")) : null;
            if (modell != null && anzahlWerte(modell) == 0) modell = null;
        }

        JSONObject o = new JSONObject();
        o.put("stand", jetzt);
        o.put("einheit", "kWh/100 km");
        o.put("selbst", selbst);
        o.put("modell", modell == null ? JSONObject.NULL : modell);
        o.put("selbstSchnitt", schnitt(selbst));
        o.put("modellSchnitt", modell == null ? JSONObject.NULL : schnitt(modell));
        o.put("tageMitFahrt", anzahlWerte(selbst));
        return o;
    }

    /** kW·h/100km, kWh/100km (BYD schreibt einen Mittelpunkt) – Verbrenner-Einheiten (L/100km) nicht. */
    static boolean kwhEinheit(String e) {
        String n = e.replace("·", "").replace(" ", "").toLowerCase(java.util.Locale.ROOT);
        return n.equals("kwh/100km");
    }

    static JSONArray reihe(JSONArray roh) {
        if (roh == null || roh.length() == 0) return null;
        JSONArray a = new JSONArray();
        for (int i = 0; i < roh.length() && i < MAX_TAGE; i++) {
            a.put(wert(roh.opt(i)));
        }
        return a;
    }

    /** Ein Tageswert: Zahl (auch als Text) im plausiblen Bereich, sonst null (0 = nicht gefahren, „--“, −1). */
    static Object wert(Object roh) {
        double d;
        if (roh instanceof Number) {
            d = ((Number) roh).doubleValue();
        } else if (roh instanceof String) {
            try {
                d = Double.parseDouble(((String) roh).trim());
            } catch (NumberFormatException e) {
                return JSONObject.NULL;
            }
        } else {
            return JSONObject.NULL;
        }
        double v = VerbrauchPlausibel.kwhJe100km(d);
        return Double.isNaN(v) ? JSONObject.NULL : (Object) (Math.round(v * 10.0) / 10.0);
    }

    static int anzahlWerte(JSONArray a) {
        int n = 0;
        for (int i = 0; i < a.length(); i++) if (!a.isNull(i)) n++;
        return n;
    }

    /** Ø der Tage mit Wert (nicht nach Strecke gewichtet; BYD liefert keine Strecke je Tag). */
    static Object schnitt(JSONArray a) {
        double sum = 0;
        int n = 0;
        for (int i = 0; i < a.length(); i++) {
            if (a.isNull(i)) continue;
            sum += a.optDouble(i);
            n++;
        }
        return n == 0 ? JSONObject.NULL : (Object) (Math.round(sum / n * 10.0) / 10.0);
    }
}
