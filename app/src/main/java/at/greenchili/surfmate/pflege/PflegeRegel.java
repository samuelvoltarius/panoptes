package at.greenchili.surfmate.pflege;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/**
 * 0.1.43.51 Wartung, Pickerl, Räder: reine Regeln auf dem Konfig-Abschnitt {@code pflege}. Erinnert nach Datum, nach
 * Kilometerstand oder nach dem, was zuerst kommt. Ab Werk gibt es keine Einträge, also auch keine Erinnerung.
 *
 * <p>Eintrag: {@code {id, name, datum "JJJJ-MM-TT"|"", km (0 = keiner), monate, kmIntervall, zuletztDatum, zuletztKm, gemeldet}}.
 * Radsatz: {@code {id, name, km, seitKm (0 = nicht montiert), seitDatum}}; höchstens einer ist montiert.
 */
public final class PflegeRegel {

    static final int EINTRAEGE_MAX = 40, RAEDER_MAX = 10, NAME_MAX = 60;
    static final int VORLAUF_TAGE = 30, VORLAUF_KM = 1000;
    static final double KM_MAX = 3_000_000;

    /** Stufen: ohne Termin, noch Zeit, bald, fällig. */
    public static final String OFFEN = "offen", OK = "ok", BALD = "bald", FAELLIG = "faellig";

    private PflegeRegel() {}

    static boolean kmGueltig(double km) {
        return km > 0 && km < KM_MAX;   // NaN fällt durch
    }

    static LocalDate datum(String s) {
        if (s == null || !s.matches("\\d{4}-\\d{2}-\\d{2}")) return null;
        try {
            LocalDate d = LocalDate.parse(s);
            return d.getYear() < 2000 || d.getYear() > 2100 ? null : d;
        } catch (java.time.DateTimeException e) {
            return null;
        }
    }

    static String name(String s) {
        String t = s == null ? "" : s.replaceAll("[\\p{Cntrl}\\s]+", " ").trim();
        return t.length() > NAME_MAX ? t.substring(0, NAME_MAX).trim() : t;
    }

    /** Stufe eines Eintrags; unbekannter Kilometerstand ({@code <= 0}) lässt nur das Datum zählen. */
    public static String stufe(JSONObject e, LocalDate heute, double km) {
        LocalDate d = datum(e.optString("datum", ""));
        double ziel = e.optDouble("km", 0);
        if (d == null && !kmGueltig(ziel)) return OFFEN;
        long tage = d == null ? Long.MAX_VALUE : ChronoUnit.DAYS.between(heute, d);
        double rest = kmGueltig(ziel) && kmGueltig(km) ? ziel - km : Double.MAX_VALUE;
        if (tage <= 0 || rest <= 0) return FAELLIG;
        return tage <= VORLAUF_TAGE || rest <= VORLAUF_KM ? BALD : OK;
    }

    /** Geprüfter Eintrag aus der Anfrage (neu oder geändert), null bei ungültiger Eingabe. */
    static JSONObject eintrag(JSONObject alt, JSONObject req, String id) throws JSONException {
        JSONObject o = alt == null ? new JSONObject().put("id", id) : new JSONObject(alt.toString());
        String name = req.has("name") ? name(req.optString("name", "")) : o.optString("name", "");
        String d = req.has("datum") ? req.optString("datum", "") : o.optString("datum", "");
        double km = req.has("km") ? req.optDouble("km", Double.NaN) : o.optDouble("km", 0);
        double monate = req.has("monate") ? req.optDouble("monate", Double.NaN) : o.optDouble("monate", 0);
        double ki = req.has("kmIntervall") ? req.optDouble("kmIntervall", Double.NaN) : o.optDouble("kmIntervall", 0);
        if (name.isEmpty() || !d.isEmpty() && datum(d) == null) return null;
        if (km != 0 && !kmGueltig(km) || !(monate >= 0 && monate <= 240) || !(ki >= 0 && ki <= 500_000)) return null;
        o.put("name", name).put("datum", d).put("km", Math.round(km)).put("monate", (int) monate).put("kmIntervall", Math.round(ki));
        o.remove("gemeldet");   // neuer Termin, neue Erinnerung
        return o;
    }

    /** „Erledigt“: nächster Termin nach dem Abstand; ohne Abstand bleibt der Eintrag ohne Termin stehen. */
    static JSONObject erledigt(JSONObject e, LocalDate heute, double km) throws JSONException {
        JSONObject o = new JSONObject(e.toString());
        int monate = o.optInt("monate", 0);
        double ki = o.optDouble("kmIntervall", 0);
        boolean kmDa = kmGueltig(km);
        o.put("zuletztDatum", heute.toString()).put("zuletztKm", kmDa ? Math.round(km) : 0);
        o.put("datum", monate > 0 ? heute.plusMonths(monate).toString() : "");
        // ohne lesbaren Kilometerstand vom alten Ziel aus weiterzählen, statt den Kilometer-Termin still zu verlieren
        double basis = kmDa ? km : o.optDouble("km", 0);
        o.put("km", ki > 0 && basis > 0 ? Math.round(basis + ki) : 0);
        o.remove("gemeldet");
        return o;
    }

    /** Merkmal der Erinnerung; gleiche Stufe zum gleichen Termin meldet nur einmal. */
    static String marke(JSONObject e, String stufe) {
        return stufe + "|" + e.optString("datum", "") + "|" + e.optLong("km", 0);
    }

    /** Muss jetzt erinnert werden? */
    static boolean erinnern(JSONObject e, String stufe) {
        return (BALD.equals(stufe) || FAELLIG.equals(stufe)) && !marke(e, stufe).equals(e.optString("gemeldet", ""));
    }

    // ------------------------------------------------------------------ Räder

    /** Kilometer eines Radsatzes; montiert zählt der Kilometerstand mit, wenn er bekannt und nicht kleiner ist. */
    static double radKm(JSONObject r, double km) {
        double basis = Math.max(0, r.optDouble("km", 0)), seit = r.optDouble("seitKm", 0);
        return kmGueltig(seit) && kmGueltig(km) && km > seit ? basis + km - seit : basis;
    }

    static boolean montiert(JSONObject r) {
        return kmGueltig(r.optDouble("seitKm", 0));
    }

    /** Radsatz montieren ({@code id} leer = alle abnehmen); null, wenn der Kilometerstand fehlt oder es den Satz nicht gibt. */
    static JSONArray montieren(JSONArray raeder, String id, double km, LocalDate heute) throws JSONException {
        if (!kmGueltig(km)) return null;
        JSONArray neu = new JSONArray();
        boolean da = id.isEmpty();
        for (int i = 0; i < raeder.length(); i++) {
            JSONObject r = new JSONObject(raeder.getJSONObject(i).toString());
            boolean dieser = r.optString("id").equals(id);
            da |= dieser;
            if (montiert(r) && !dieser) {
                r.put("km", Math.round(radKm(r, km))).put("seitKm", 0).put("seitDatum", "");
            } else if (dieser && !montiert(r)) {
                r.put("seitKm", km).put("seitDatum", heute.toString());
            }
            neu.put(r);
        }
        return da ? neu : null;
    }

    /** Geprüfter Radsatz; {@code km} ist die Laufleistung insgesamt bis jetzt. */
    static JSONObject rad(JSONObject alt, JSONObject req, String id, double kmJetzt) throws JSONException {
        JSONObject o = alt == null ? new JSONObject().put("id", id).put("km", 0).put("seitKm", 0) : new JSONObject(alt.toString());
        String name = req.has("name") ? name(req.optString("name", "")) : o.optString("name", "");
        if (name.isEmpty()) return null;
        o.put("name", name);
        if (req.has("km")) {
            double km = req.optDouble("km", Double.NaN);
            if (!(km >= 0 && km < KM_MAX)) return null;
            if (montiert(o)) {
                if (!kmGueltig(kmJetzt)) return null;   // sonst zählte die Strecke seit der Montage doppelt
                o.put("seitKm", kmJetzt);
            }
            o.put("km", Math.round(km));
        }
        return o;
    }

    static int index(JSONArray a, String id) {
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null && !id.isEmpty() && id.equals(o.optString("id"))) return i;
        }
        return -1;
    }
}
