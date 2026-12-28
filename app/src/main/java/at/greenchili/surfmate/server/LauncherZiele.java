package at.greenchili.surfmate.server;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * 0.1.44 (P1 Lücken-Paket): Schnellziele für die Launcher-Karte „Wohin?“. Rein, im Unit-Test belegt.
 *
 * <ul>
 *   <li><b>Zuhause</b> = erster Ort mit der Eigenschaft {@code zuhause} (wie Ladeplan und Gewohnheiten).</li>
 *   <li><b>Arbeit</b> = erster Ort mit der Eigenschaft {@code arbeit}; sonst ein Ort, dessen Name ein Arbeitswort in
 *       einer der Launcher-Sprachen ist („Arbeit“, „Büro“, „Work“, „Office“ …). Kein Ort = {@code null}, nichts geraten.</li>
 * </ul>
 *
 * Geht nur an die Launcher-APK direkt am Auto ({@code LauncherAufrufer}); die Koordinaten verlassen das Auto nie und
 * stehen nicht in der (auch von Kopplungen lesbaren) Zusammenfassung.
 */
final class LauncherZiele {

    /** Kleingeschrieben, ganze Namen (ohne Satzzeichen am Rand). */
    static final List<String> ARBEIT_NAMEN = Arrays.asList(
            "arbeit", "büro", "buero", "firma", "work", "office", "travail", "bureau", "lavoro", "ufficio",
            "werk", "kantoor", "trabalho", "escritório", "escritorio", "trabajo", "oficina", "iş", "is yeri", "işyeri", "ofis");

    private LauncherZiele() {}

    static boolean istArbeitName(String name) {
        if (name == null) return false;
        String n = name.trim().toLowerCase(Locale.ROOT).replaceAll("^[\\p{Punct}\\s]+|[\\p{Punct}\\s]+$", "");
        return ARBEIT_NAMEN.contains(n);
    }

    private static JSONObject eig(JSONObject o) {
        JSONObject e = o.optJSONObject("eigenschaften");
        return e == null ? new JSONObject() : e;
    }

    private static boolean gleich(JSONObject a, JSONObject b) {
        return b != null && a.optDouble("lat") == b.optDouble("lat") && a.optDouble("lon") == b.optDouble("lon");
    }

    /** Nur Name und Lage; ungültige Lage = kein Ziel. */
    static JSONObject ziel(JSONObject o) {
        if (o == null) return null;
        double lat = o.optDouble("lat", Double.NaN), lon = o.optDouble("lon", Double.NaN);
        if (Double.isNaN(lat) || Double.isNaN(lon) || Math.abs(lat) > 90 || Math.abs(lon) > 180 || (lat == 0 && lon == 0)) return null;
        try {
            String n = o.optString("name", "").trim();
            if (n.length() > 40) n = n.substring(0, 40);
            return new JSONObject().put("name", n).put("lat", lat).put("lon", lon);
        } catch (Exception e) {
            return null;
        }
    }

    /** 0.1.43.64: höchstens so viele gespeicherte Orte für die Zielwahl im Launcher. */
    static final int MAX_ORTE = 12;

    /** {zuhause: {name, lat, lon} | null, arbeit: … | null, orte: [{name, lat, lon}]} (Zuhause und Arbeit nicht doppelt). */
    static JSONObject aus(JSONArray orte) {
        JSONObject zuhause = null, arbeit = null, arbeitNachName = null;
        for (int i = 0; orte != null && i < orte.length(); i++) {
            JSONObject o = orte.optJSONObject(i);
            if (o == null) continue;
            JSONObject e = eig(o);
            if (zuhause == null && e.optBoolean("zuhause")) zuhause = ziel(o);
            if (arbeit == null && e.optBoolean("arbeit")) arbeit = ziel(o);
            if (arbeitNachName == null && !e.optBoolean("zuhause") && istArbeitName(o.optString("name"))) arbeitNachName = ziel(o);
        }
        if (arbeit == null) arbeit = arbeitNachName;
        JSONObject r = new JSONObject();
        try {
            r.put("zuhause", zuhause == null ? JSONObject.NULL : zuhause);
            r.put("arbeit", arbeit == null ? JSONObject.NULL : arbeit);
            JSONArray rest = new JSONArray();
            for (int i = 0; orte != null && i < orte.length() && rest.length() < MAX_ORTE; i++) {
                JSONObject z = ziel(orte.optJSONObject(i));
                if (z == null || z.optString("name").isEmpty() || gleich(z, zuhause) || gleich(z, arbeit)) continue;
                rest.put(z);
            }
            r.put("orte", rest);
        } catch (Exception ignored) { }
        return r;
    }
}
