package at.greenchili.surfmate.trips;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.List;

/**
 * 0.1.43.51 „Trip 1 / Trip 2“ (z. B. für den Urlaub): zählt ab dem Antippen. Gespeichert werden nur Zeitpunkt und
 * Kilometerstand des Starts, alles andere kommt aus den Fahrten. Der vorige Start bleibt für „Rückgängig“.
 */
public final class TripZaehler {

    public static final String ABSCHNITT = "tripZaehler";

    private TripZaehler() {}

    static String schluessel(int nr) {
        return nr == 1 || nr == 2 ? "trip" + nr : null;
    }

    /** Neu starten; {@code km <= 0} = Kilometerstand gerade nicht lesbar. */
    static JSONObject start(JSONObject alt, long jetzt, double km) throws JSONException {
        JSONObject o = new JSONObject().put("seit", jetzt).put("km", KilometerLuecke.gueltig(km) ? km : 0);
        if (alt != null && alt.optLong("seit") > 0) {
            o.put("vorher", new JSONObject().put("seit", alt.optLong("seit")).put("km", alt.optDouble("km", 0)));
        }
        return o;
    }

    /** Letzten Start zurücknehmen; null = es gibt keinen vorigen. */
    static JSONObject zurueck(JSONObject alt) {
        return alt == null ? null : alt.optJSONObject("vorher");
    }

    /**
     * Anzeige aus den Fahrten seit dem Start. Kilometer aus dem Kilometerstand, wenn beide Enden bekannt und stimmig sind
     * (dann zählen auch Fahrten, die Panoptes nicht aufgezeichnet hat), sonst Summe der Fahrten.
     */
    static JSONObject stand(JSONObject z, List<TripRecord> fahrten, double kmJetzt) throws JSONException {
        long seit = z == null ? 0 : z.optLong("seit");
        JSONObject o = new JSONObject().put("seit", seit);
        if (seit <= 0) return o;
        double km = 0, kwh = 0, kmMitKwh = 0, kosten = 0;
        int n = 0, ohnePreis = 0;
        long sek = 0;
        String waehrung = "";
        boolean gemischt = false;
        for (TripRecord t : fahrten) {
            if (t.startTime < seit || t.endTime <= 0) continue;
            n++;
            km += Math.max(0, t.distanceKm);
            sek += Math.max(0, t.durationSeconds);
            double e = t.getResolvedEnergyKwh();
            if (e > 0) {
                kwh += e;
                kmMitKwh += t.distanceKm;
            }
            if (t.tripCost > 0) {
                kosten += t.tripCost;
                String w = t.currency == null ? "" : t.currency;
                if (waehrung.isEmpty()) waehrung = w;
                else if (!w.isEmpty() && !w.equals(waehrung)) gemischt = true;
            } else if (e > 0 && "fehlt".equals(t.rateSource)) {
                ohnePreis++;
            }
        }
        double start = z.optDouble("km", 0);
        boolean zaehler = KilometerLuecke.gueltig(start) && KilometerLuecke.gueltig(kmJetzt) && kmJetzt >= start
                && kmJetzt - start <= KilometerLuecke.HOECHSTENS_KM * 10 && kmJetzt - start >= km - KilometerLuecke.AB_KM;
        o.put("km", r(zaehler ? kmJetzt - start : km, 10)).put("fahrten", n).put("sekunden", sek);
        o.put("kwh", kwh > 0 ? r(kwh, 10) : JSONObject.NULL);
        o.put("kwhPro100km", kmMitKwh >= 1 ? r(kwh / kmMitKwh * 100, 10) : JSONObject.NULL);
        o.put("kosten", kosten > 0 && !gemischt ? r(kosten, 100) : JSONObject.NULL).put("waehrung", waehrung);
        o.put("ohnePreis", ohnePreis).put("rueckgaengig", z.optJSONObject("vorher") != null);
        return o;
    }

    private static double r(double v, int f) {
        return Math.round(v * f) / (double) f;
    }
}
