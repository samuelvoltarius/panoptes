package at.greenchili.surfmate.charging;

import at.greenchili.surfmate.logging.DaemonLogger;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.regex.Pattern;

/**
 * 0.1.43.44 „Geplant gegen tatsächlich geladen“ (Vertrag meine-route, panoptes-gemeinsam d3dcfa8, PLANER_VERTRAG §5).
 *
 * <ul>
 *   <li>{@link #merke}: Nimmt der Fahrer eine Planer-Route am Auto an ({@code PlanerRoute.annehmen}), merkt sich
 *       Panoptes {@code plan_id} und die Ladestopps (Säulen-Kennung, Ort, geplante kWh/SoC/Dauer/Preis) für 48 h.</li>
 *   <li>{@link #nachLadeende}: Am Ende einer Ladung (nach der Säulen-Erkennung) wird der gemerkte Stopp zugeordnet:
 *       zuerst {@code station_id == saeule_id}, sonst der nächste Stopp höchstens 150 m entfernt. Das Ergebnis
 *       (geplant und tatsächlich) bleibt zur Ladung gespeichert.</li>
 *   <li>{@link #fuer}: Für die Ladeseite; „tatsächlich“ kommt aus der Ladung, wie sie jetzt gespeichert ist.</li>
 * </ul>
 * Ältere Planer-Antworten ohne {@code saeule_id}/{@code plan_id} gehen weiter: dann nur Zuordnung über die Nähe.
 * Nichts wird gesendet, nichts am Auto ausgelöst. Logs nennen nur Ladungs-ID und Art der Zuordnung, nie Orte.
 */
public final class PlanIst {

    private static final DaemonLogger logger = DaemonLogger.getInstance("PlanIst");

    /** So lange gilt eine angenommene Route (wie beim Planer: 48 h bereit). */
    public static final long GUELTIG_MS = 48L * 60 * 60 * 1000;
    /** Ohne passende Säulen-Kennung: Stopp höchstens so weit vom Ladeort. */
    public static final double NAEHE_M = 150.0;
    static final int MAX_STOPPS = 20;
    static final int MAX_SITZUNGEN = 200;

    public static final String PER_ID = "id";
    public static final String PER_NAEHE = "naehe";

    private static final Pattern PLAN_ID = Pattern.compile("^p_[A-Za-z0-9_-]{3,80}$");
    private static final Pattern SAEULE_ID = Pattern.compile("^[\\x21-\\x7e]{1,64}$");

    /** Ablage auf der Platte (im Test im Speicher). */
    public interface Ablage {
        /** null = nichts gespeichert. */
        String lies();

        boolean schreibe(String inhalt);
    }

    private static volatile PlanIst instanz;

    private final Ablage ablage;
    private JSONObject route;
    private JSONArray sitzungen = new JSONArray();

    PlanIst(Ablage ablage) {
        this.ablage = ablage;
        laden();
    }

    public static PlanIst get() {
        PlanIst p = instanz;
        if (p == null) {
            synchronized (PlanIst.class) {
                if (instanz == null) instanz = new PlanIst(new DateiAblage(
                        new File(at.greenchili.surfmate.util.DaemonStorage.path("plan_ist.json"))));
                p = instanz;
            }
        }
        return p;
    }

    // ------------------------------------------------------------------ Zustand

    /** Angenommene Planer-Route merken (ersetzt die vorige). false = keine brauchbaren Stopps, nichts gemerkt. */
    public synchronized boolean merke(JSONObject plan, long jetzt) {
        JSONObject r = route(plan, jetzt);
        if (r == null) return false;
        route = r;
        speichern();
        return true;
    }

    /** Gemerkte Route (Kopie) oder null. */
    synchronized JSONObject route() {
        return route == null ? null : kopie(route);
    }

    /**
     * Nach dem Ladeende: gemerkten Stopp zuordnen und zur Ladung speichern. {@code sitzung} wie
     * {@code /api/charging/{id}} (id, endTime, stationId, lat, lng, energyAdded, durationMinutes, cost, …).
     * Rückgabe: gespeichertes Ergebnis oder null (keine Route, abgelaufen, kein Stopp passt).
     */
    public synchronized JSONObject nachLadeende(JSONObject sitzung) {
        if (sitzung == null || route == null) return null;
        long id = sitzung.optLong("id", -1);
        if (id < 0) return null;
        long ende = sitzung.optLong("endTime", 0);
        String stationId = sitzung.isNull("stationId") ? "" : sitzung.optString("stationId", "");
        double lat = sitzung.isNull("lat") ? Double.NaN : sitzung.optDouble("lat", Double.NaN);
        double lng = sitzung.isNull("lng") ? Double.NaN : sitzung.optDouble("lng", Double.NaN);
        JSONObject z = zuordnen(route, stationId, lat, lng, ende);
        if (z == null) return null;
        JSONObject e = ergebnis(route, z, sitzung);
        if (e == null) return null;
        JSONArray neu = new JSONArray();
        for (int i = 0; i < sitzungen.length(); i++) {
            JSONObject x = sitzungen.optJSONObject(i);
            if (x != null && x.optLong("sitzung", -2) != id) neu.put(x);
        }
        neu.put(e);
        while (neu.length() > MAX_SITZUNGEN) neu.remove(0);
        sitzungen = neu;
        speichern();
        return kopie(e);
    }

    /** Für die Ladeseite: gespeicherte Zuordnung mit „tatsächlich“ aus der Ladung, wie sie jetzt ist; sonst null. */
    public synchronized JSONObject fuer(JSONObject sitzung) {
        if (sitzung == null) return null;
        if (sitzung.optBoolean("inProgress", false)) return null;
        long id = sitzung.optLong("id", -1);
        for (int i = sitzungen.length() - 1; i >= 0; i--) {
            JSONObject x = sitzungen.optJSONObject(i);
            if (x == null || x.optLong("sitzung", -2) != id) continue;
            JSONObject o = kopie(x);
            put(o, "ist", ist(sitzung));
            return o;
        }
        return null;
    }

    /** Für {@code /api/charging/{id}}: Feld {@code planIst} nur, wenn die Ladung einem Stopp zugeordnet ist. */
    public static void anreichern(JSONObject sitzung) {
        try {
            JSONObject p = get().fuer(sitzung);
            if (p != null) sitzung.put("planIst", p);
        } catch (Throwable t) {
            logger.debug("PlanIst.anreichern: " + t.getClass().getSimpleName());
        }
    }

    /** Aus {@code LadesaeuleDienst.nachLadeende} (Thread „Ladesaeule“), nachdem die Säule gespeichert ist. */
    public static void nachLadeendeEcht(at.greenchili.surfmate.monitor.SocHistoryDatabase db, long id) {
        try {
            JSONObject s = db == null ? null : db.getChargingSessionById(id);
            if (s == null) return;
            JSONObject e = get().nachLadeende(s);
            if (e != null) logger.info("Plan/Ist Ladung " + id + ": Stopp " + e.optInt("stopp") + " per " + e.optString("art"));
        } catch (Throwable t) {
            logger.debug("PlanIst nach Ladeende: " + t.getClass().getSimpleName());
        }
    }

    // ------------------------------------------------------------------ rein

    /** Planer-Plan ({@code meine-route}/{@code auto-abholen} → {@code plan}) → gemerkte Route; null ohne Stopp mit Ort. */
    static JSONObject route(JSONObject plan, long jetzt) {
        if (plan == null) return null;
        JSONArray s = plan.optJSONArray("stopps");
        JSONArray st = new JSONArray();
        for (int i = 0; s != null && i < s.length() && i < MAX_STOPPS; i++) {
            JSONObject x = s.optJSONObject(i);
            if (x == null) continue;
            double lat = x.optDouble("lat", Double.NaN);
            double lon = x.has("lon") ? x.optDouble("lon", Double.NaN) : x.optDouble("lng", Double.NaN);
            if (!ort(lat, lon)) continue;
            JSONObject o = new JSONObject();
            put(o, "nr", i + 1);
            put(o, "name", einzeilig(x.optString("name", ""), 120));
            put(o, "lat", lat);
            put(o, "lon", lon);
            put(o, "saeule_id", saeuleId(x.opt("saeule_id")));
            zahl(o, "kwh", x, "kwh", 0, 500);
            zahl(o, "soc_an", x, "soc_an", 0, 100);
            zahl(o, "soc_ab", x, "soc_ab", 0, 100);
            zahl(o, "dauer_min", x, "dauer_min", 0, 24 * 60);
            zahl(o, "preis", x, "preis", 0, 10_000);
            st.put(o);
        }
        if (st.length() == 0) return null;
        JSONObject r = new JSONObject();
        put(r, "plan_id", planId(plan.opt("plan_id")));
        put(r, "erstellt", plan.optString("erstellt", ""));
        put(r, "gemerkt", jetzt);
        put(r, "stopps", st);
        return r;
    }

    /** Gilt die Route noch zum Zeitpunkt {@code zeit} (Ladeende)? */
    static boolean gueltig(JSONObject route, long zeit) {
        if (route == null) return false;
        long g = route.optLong("gemerkt", 0);
        return g > 0 && zeit >= g && zeit - g <= GUELTIG_MS;
    }

    /**
     * Zuordnung (rein): zuerst {@code stationId == saeule_id}, sonst nächster Stopp ≤ 150 m. Rückgabe
     * {stopp: Index, art: id|naehe, abstandM: Meter|null} oder null.
     */
    static JSONObject zuordnen(JSONObject route, String stationId, double lat, double lng, long ladeEnde) {
        if (!gueltig(route, ladeEnde)) return null;
        JSONArray st = route.optJSONArray("stopps");
        if (st == null) return null;
        boolean ortDa = ort(lat, lng);
        if (stationId != null && !stationId.isEmpty()) {
            for (int i = 0; i < st.length(); i++) {
                JSONObject x = st.optJSONObject(i);
                if (x == null || x.isNull("saeule_id")) continue;
                if (stationId.equals(x.optString("saeule_id", ""))) {
                    JSONObject z = new JSONObject();
                    put(z, "stopp", i);
                    put(z, "art", PER_ID);
                    put(z, "abstandM", ortDa ? (Object) Math.round(meter(x, lat, lng)) : JSONObject.NULL);
                    return z;
                }
            }
        }
        if (!ortDa) return null;
        int best = -1;
        double bestM = Double.MAX_VALUE;
        for (int i = 0; i < st.length(); i++) {
            JSONObject x = st.optJSONObject(i);
            if (x == null) continue;
            double m = meter(x, lat, lng);
            if (m <= NAEHE_M && m < bestM) {
                best = i;
                bestM = m;
            }
        }
        if (best < 0) return null;
        JSONObject z = new JSONObject();
        put(z, "stopp", best);
        put(z, "art", PER_NAEHE);
        put(z, "abstandM", Math.round(bestM));
        return z;
    }

    /** Ergebnis zur Ladung: geplant (aus dem Stopp) gegen tatsächlich (aus der Ladung). */
    static JSONObject ergebnis(JSONObject route, JSONObject zuordnung, JSONObject sitzung) {
        JSONArray st = route == null ? null : route.optJSONArray("stopps");
        JSONObject x = st == null ? null : st.optJSONObject(zuordnung.optInt("stopp", -1));
        if (x == null) return null;
        JSONObject e = new JSONObject();
        put(e, "sitzung", sitzung.optLong("id", -1));
        put(e, "planId", route.opt("plan_id"));
        put(e, "stopp", x.optInt("nr", zuordnung.optInt("stopp") + 1));
        put(e, "name", x.optString("name", ""));
        put(e, "art", zuordnung.optString("art"));
        put(e, "abstandM", zuordnung.opt("abstandM"));
        JSONObject g = new JSONObject();
        put(g, "kwh", x.opt("kwh"));
        put(g, "dauerMin", x.opt("dauer_min"));
        put(g, "preis", x.opt("preis"));
        put(g, "waehrung", x.isNull("preis") ? JSONObject.NULL : "EUR");   // Vertrag: EUR brutto je Stopp
        put(g, "socAn", x.opt("soc_an"));
        put(g, "socAb", x.opt("soc_ab"));
        put(e, "geplant", g);
        put(e, "ist", ist(sitzung));
        return e;
    }

    /** „Tatsächlich“ aus einer Ladung ({@code /api/charging/{id}}); fehlende Werte = null. */
    static JSONObject ist(JSONObject s) {
        JSONObject o = new JSONObject();
        put(o, "kwh", wert(s, "energyAdded"));
        put(o, "dauerMin", wert(s, "durationMinutes"));
        Object kosten = wert(s, "cost");
        put(o, "preis", kosten);
        String w = s == null || s.isNull("currency") ? "" : s.optString("currency", "");
        put(o, "waehrung", kosten == JSONObject.NULL ? JSONObject.NULL : (w.isEmpty() ? "EUR" : w));
        put(o, "socAn", wert(s, "startSoc"));
        put(o, "socAb", wert(s, "endSoc"));
        return o;
    }

    // ------------------------------------------------------------------ Hilfen

    private static Object wert(JSONObject s, String k) {
        if (s == null || !s.has(k) || s.isNull(k)) return JSONObject.NULL;
        double v = s.optDouble(k, Double.NaN);
        return Double.isFinite(v) && v >= 0 ? (Object) v : JSONObject.NULL;
    }

    private static void zahl(JSONObject o, String k, JSONObject quelle, String qk, double min, double max) {
        Object v = quelle.opt(qk);
        double d = v instanceof Number ? ((Number) v).doubleValue() : Double.NaN;
        put(o, k, Double.isFinite(d) && d >= min && d <= max ? (Object) d : JSONObject.NULL);
    }

    static Object saeuleId(Object v) {
        if (!(v instanceof String)) return JSONObject.NULL;
        String s = (String) v;
        return SAEULE_ID.matcher(s).matches() ? s : JSONObject.NULL;
    }

    static Object planId(Object v) {
        if (!(v instanceof String)) return JSONObject.NULL;
        String s = (String) v;
        return PLAN_ID.matcher(s).matches() ? s : JSONObject.NULL;
    }

    private static boolean ort(double lat, double lon) {
        return Double.isFinite(lat) && Double.isFinite(lon) && !(lat == 0 && lon == 0)
                && Math.abs(lat) <= 90 && Math.abs(lon) <= 180;
    }

    private static double meter(JSONObject stopp, double lat, double lng) {
        return LadesaeuleZuordnung.meter(stopp.optDouble("lat"), stopp.optDouble("lon"), lat, lng);
    }

    private static String einzeilig(String s, int max) {
        String t = s == null ? "" : s.replaceAll("\\p{Cntrl}+", " ").trim();
        return t.length() > max ? t.substring(0, max) : t;
    }

    private static JSONObject kopie(JSONObject o) {
        try {
            return new JSONObject(o.toString());
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private static void put(JSONObject o, String k, Object v) {
        try {
            if (v == null) v = JSONObject.NULL;
            if (v instanceof Double && !Double.isFinite((Double) v)) v = JSONObject.NULL;
            o.put(k, v);
        } catch (Exception ignored) {
            logger.debug("PlanIst.put: " + ignored.getClass().getSimpleName());
        }
    }

    private void laden() {
        try {
            String t = ablage.lies();
            if (t == null || t.trim().isEmpty()) return;
            JSONObject z = new JSONObject(t);
            JSONObject r = z.optJSONObject("route");
            route = r != null && r.optJSONArray("stopps") != null ? r : null;
            JSONArray s = z.optJSONArray("sitzungen");
            sitzungen = s == null ? new JSONArray() : s;
        } catch (Exception e) {
            route = null;
            sitzungen = new JSONArray();
            logger.debug("PlanIst laden: " + e.getClass().getSimpleName());
        }
    }

    private void speichern() {
        JSONObject z = new JSONObject();
        put(z, "version", 1);
        put(z, "route", route == null ? JSONObject.NULL : route);
        put(z, "sitzungen", sitzungen);
        if (!ablage.schreibe(z.toString())) logger.warn("plan_ist.json nicht geschrieben");
    }

    /** Datei im Daemon-Ordner, atomar über .tmp, nur für den Eigentümer lesbar. */
    static final class DateiAblage implements Ablage {
        private final File datei;

        DateiAblage(File datei) {
            this.datei = datei;
        }

        @Override
        public String lies() {
            try {
                if (!datei.isFile()) return null;
                return new String(Files.readAllBytes(datei.toPath()), StandardCharsets.UTF_8);
            } catch (Exception e) {
                return null;
            }
        }

        @Override
        public boolean schreibe(String inhalt) {
            try {
                File tmp = new File(datei.getPath() + ".tmp");
                Files.write(tmp.toPath(), inhalt.getBytes(StandardCharsets.UTF_8));
                //noinspection ResultOfMethodCallIgnored
                tmp.setReadable(false, false);
                //noinspection ResultOfMethodCallIgnored
                tmp.setReadable(true, true);
                return tmp.renameTo(datei) || (datei.delete() && tmp.renameTo(datei));
            } catch (Exception e) {
                return false;
            }
        }
    }
}
