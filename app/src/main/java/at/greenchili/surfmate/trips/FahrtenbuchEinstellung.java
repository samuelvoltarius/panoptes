package at.greenchili.surfmate.trips;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * 0.1.43.51: Einstellungen zum Fahrtenbuch mit Zweck, Abschnitt {@code fahrtenbuchZweck}. Start und Ziel sind ab Werk AUS.
 */
final class FahrtenbuchEinstellung {

    static final String ABSCHNITT = "fahrtenbuchZweck";
    /** Kilometergeld Pkw in Österreich (Stand 2026). */
    static final double SATZ_VORGABE = 0.50;
    static final double SATZ_MAX = 100;

    final double satz;
    final String waehrung;
    final boolean orte;

    FahrtenbuchEinstellung(double satz, String waehrung, boolean orte) {
        this.satz = satz;
        this.waehrung = waehrung;
        this.orte = orte;
    }

    static FahrtenbuchEinstellung aus(JSONObject o) {
        if (o == null) return new FahrtenbuchEinstellung(SATZ_VORGABE, "€", false);
        double s = o.optDouble("satz", SATZ_VORGABE);
        String w = FahrtAngaben.text(o.optString("waehrung", "€"), 8);
        return new FahrtenbuchEinstellung(satzGueltig(s) ? s : SATZ_VORGABE, w.isEmpty() ? "€" : w, o.optBoolean("orte", false));
    }

    static boolean satzGueltig(double s) {
        return s >= 0 && s <= SATZ_MAX;   // NaN fällt durch
    }

    /** Geprüfte Änderung (nur genannte Felder) oder null bei ungültiger Eingabe. */
    static JSONObject aenderung(JSONObject req) throws JSONException {
        JSONObject n = new JSONObject();
        if (req.has("satz")) {
            double s = req.optDouble("satz", Double.NaN);
            if (!satzGueltig(s)) return null;
            n.put("satz", s);
        }
        if (req.has("waehrung")) n.put("waehrung", FahrtAngaben.text(req.optString("waehrung", ""), 8));
        if (req.has("orte")) {
            if (!(req.opt("orte") instanceof Boolean)) return null;
            n.put("orte", req.optBoolean("orte"));
        }
        return n.length() == 0 ? null : n;
    }

    JSONObject json() throws JSONException {
        return new JSONObject().put("satz", satz).put("waehrung", waehrung).put("orte", orte);
    }
}
