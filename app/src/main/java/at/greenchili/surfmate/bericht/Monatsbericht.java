package at.greenchili.surfmate.bericht;

import at.greenchili.surfmate.fahrtenbuch.FahrtenbuchSeite;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * H7 Monatsbericht (NEUBAU2_API_VORSCHLAG.md §3), alles im Auto gerechnet. Rein, testbar.
 * Was Panoptes nicht sicher weiß, ist {@code null} (kein Raten). 0.1.43.45: Standverlust (je Tag, aus
 * {@code acc_events} wie {@code /api/trips/standverlust}), tiefste 12-V-Spannung im Stand (Verlauf, 14 Tage) und die
 * noch gespeicherten Wächter-Aufnahmen sind belegt; Wächter-Ereignisse und SoH bleiben {@code null}.
 * Kosten nur, wenn die Ladevorgänge einen Tarif tragen. „zuhause“ = Ladeort in einer gespeicherten Zone
 * (sichere Orte), sonst „unterwegs“ (auch ohne bekannten Ort).
 */
public final class Monatsbericht {

    private Monatsbericht() {}

    /** Eine gespeicherte Zone (nur für die Zuordnung, verlässt das Auto nie). */
    public static final class Zone {
        public final double lat, lon, radiusM;
        public Zone(double lat, double lon, double radiusM) { this.lat = lat; this.lon = lon; this.radiusM = radiusM; }
    }

    /** [von, bis) des Monats „YYYY-MM“ in der Zeitzone des Autos, oder null. */
    public static long[] monat(String m, TimeZone tz) {
        if (m == null || !m.matches("\\d{4}-(0[1-9]|1[0-2])")) return null;
        Calendar c = Calendar.getInstance(tz, Locale.ROOT);
        c.clear();
        c.set(Integer.parseInt(m.substring(0, 4)), Integer.parseInt(m.substring(5)) - 1, 1, 0, 0, 0);
        long a = c.getTimeInMillis();
        c.add(Calendar.MONTH, 1);
        return new long[]{a, c.getTimeInMillis()};
    }

    public static String vormonat(String m) {
        int y = Integer.parseInt(m.substring(0, 4)), mo = Integer.parseInt(m.substring(5));
        if (--mo == 0) { mo = 12; y--; }
        return String.format(Locale.ROOT, "%04d-%02d", y, mo);
    }

    public static String monatVon(long ms, TimeZone tz) {
        Calendar c = Calendar.getInstance(tz, Locale.ROOT);
        c.setTimeInMillis(ms);
        return String.format(Locale.ROOT, "%04d-%02d", c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1);
    }

    /** Fahren-Block; leer = null-Werte außer Zählern. */
    public static JSONObject fahren(List<FahrtenbuchSeite.Fahrt> fahrten) {
        JSONObject o = new JSONObject();
        double km = 0, kwh = 0, sek = 0;
        boolean kwhBekannt = false;
        double kmMitKwh = 0;
        for (FahrtenbuchSeite.Fahrt f : fahrten) {
            km += f.km;
            sek += Math.max(0, f.ende - f.start) / 1000.0;
            if (!Double.isNaN(f.kwh)) { kwh += f.kwh; kmMitKwh += f.km; kwhBekannt = true; }
        }
        try {
            o.put("km", r1(km));
            o.put("fahrten", fahrten.size());
            o.put("kwh", kwhBekannt ? r1(kwh) : JSONObject.NULL);
            o.put("kwhPro100km", kwhBekannt && kmMitKwh >= 1 ? r1(kwh / kmMitKwh * 100) : JSONObject.NULL);
            o.put("stunden", r1(sek / 3600.0));
        } catch (Exception ignored) { }
        return o;
    }

    /** Laden-Block aus Ladevorgängen (SocHistoryDatabase.chargingRowToJson). */
    public static JSONObject laden(JSONArray sitzungen, List<Zone> zonen) {
        JSONObject o = new JSONObject();
        int n = 0;
        double kwh = 0, kwhH = 0, kwhU = 0, kostenH = 0, kostenU = 0;
        boolean kostenBekanntH = false, kostenBekanntU = false, unbekanntH = false, unbekanntU = false;
        String waehrung = null;
        for (int i = 0; sitzungen != null && i < sitzungen.length(); i++) {
            JSONObject s = sitzungen.optJSONObject(i);
            if (s == null || s.optBoolean("inProgress", false)) continue;
            double e = s.optDouble("energyAdded", Double.NaN);
            if (Double.isNaN(e) || e <= 0) continue;
            n++;
            kwh += e;
            boolean zuhause = inZone(s.optDouble("lat", Double.NaN), s.optDouble("lng", Double.NaN), zonen);
            // Bekannter Preis: Tarif, oder (Kern 5, 0.1.10.1) Nutzerangabe bzw. AC-Standard – auch gratis (0)
            String pq = s.optString("preisQuelle", "");
            boolean bekannt = !s.optString("tariffId", "").isEmpty()
                    || "tarif".equals(pq) || "nutzer".equals(pq) || "standard".equals(pq);
            boolean mitTarif = bekannt && !s.isNull("cost") && s.has("cost") && s.optDouble("cost", -1) >= 0;
            double k = s.optDouble("cost", Double.NaN);
            if (zuhause) kwhH += e; else kwhU += e;
            if (mitTarif && !Double.isNaN(k)) {
                if (zuhause) { kostenH += k; kostenBekanntH = true; } else { kostenU += k; kostenBekanntU = true; }
                String w = s.optString("currency", "");
                if (!w.isEmpty() && waehrung == null) waehrung = w;
            } else if (zuhause) {
                unbekanntH = true;
            } else {
                unbekanntU = true;
            }
        }
        try {
            o.put("anzahl", n);
            o.put("kwh", r1(kwh));
            // Kosten nur, wenn ALLE Vorgänge der Gruppe einen Tarif tragen – sonst wäre die Summe zu niedrig
            o.put("zuhause", new JSONObject().put("kwh", r1(kwhH))
                    .put("kosten", kostenBekanntH && !unbekanntH ? r2(kostenH) : JSONObject.NULL));
            o.put("unterwegs", new JSONObject().put("kwh", r1(kwhU))
                    .put("kosten", kostenBekanntU && !unbekanntU ? r2(kostenU) : JSONObject.NULL));
            o.put("waehrung", waehrung == null ? JSONObject.NULL : waehrung);
        } catch (Exception ignored) { }
        return o;
    }

    static boolean inZone(double lat, double lon, List<Zone> zonen) {
        if (Double.isNaN(lat) || Double.isNaN(lon) || zonen == null) return false;
        for (Zone z : zonen) if (meter(lat, lon, z.lat, z.lon) <= z.radiusM + 50) return true;
        return false;
    }

    static double meter(double a1, double o1, double a2, double o2) {
        double r = 6_371_000, p1 = Math.toRadians(a1), p2 = Math.toRadians(a2);
        double dp = p2 - p1, dl = Math.toRadians(o2 - o1);
        double h = Math.sin(dp / 2) * Math.sin(dp / 2) + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) * Math.sin(dl / 2);
        return 2 * r * Math.asin(Math.min(1, Math.sqrt(h)));
    }

    /**
     * Standverlust-Block aus {@link at.greenchili.surfmate.monitor.Standverlust#berechne} für den Monat.
     * {@code prozent}/{@code kwh} sind je Tag ({@code proTag: true}), wie auf der Statistik-Seite. Ohne gezählte
     * Parkzeit bleiben beide {@code null}. {@code waechterAn}/{@code waechterAus} nur, wenn die Gruppe belegt ist.
     */
    public static JSONObject standverlust(JSONObject berechnet) {
        JSONObject o = new JSONObject();
        try {
            JSONObject gr = berechnet == null ? null : berechnet.optJSONObject("gruppen");
            JSONObject g = gr == null ? null : gr.optJSONObject("gesamt");
            o.put("prozent", wertOderNull(g, "prozentProTag"));
            o.put("kwh", wertOderNull(g, "kwhProTag"));
            if (g == null || g.optInt("parkzeiten", 0) <= 0) return o;
            o.put("proTag", true);
            o.put("parkzeiten", g.optInt("parkzeiten", 0));
            o.put("stunden", g.opt("stunden"));
            o.put("waechterAn", teilGruppe(gr.optJSONObject(at.greenchili.surfmate.monitor.Standverlust.AN)));
            o.put("waechterAus", teilGruppe(gr.optJSONObject(at.greenchili.surfmate.monitor.Standverlust.AUS)));
            // 0.1.43.57: geschätzte Anteile, Summe = gemessener Verlust der aufgezeichneten Parkzeiten
            if (berechnet.optJSONObject("verursacher") != null) o.put("verursacher", berechnet.opt("verursacher"));
        } catch (Exception ignored) { }
        return o;
    }

    private static Object teilGruppe(JSONObject g) throws Exception {
        if (g == null || g.optInt("parkzeiten", 0) <= 0 || wertOderNull(g, "prozentProTag") == JSONObject.NULL) {
            return JSONObject.NULL;
        }
        return new JSONObject().put("prozent", g.opt("prozentProTag")).put("kwh", wertOderNull(g, "kwhProTag"))
                .put("parkzeiten", g.optInt("parkzeiten", 0)).put("stunden", g.opt("stunden"));
    }

    private static Object wertOderNull(JSONObject g, String k) {
        if (g == null || !g.has(k) || g.isNull(k)) return JSONObject.NULL;
        double v = g.optDouble(k, Double.NaN);
        return Double.isNaN(v) ? JSONObject.NULL : (Object) v;
    }

    /**
     * Tiefste 12-V-Spannung im Stand im Zeitraum {@code [von, bis)} aus dem Verlauf ({@code StandVerlauf12v},
     * Zeilen „ms;v12;soc“). {@code {v12Min, seit}} ({@code seit} = erster Messpunkt im Zeitraum, der Verlauf reicht
     * nur 14 Tage zurück) oder null, wenn im Zeitraum kein Wert liegt.
     */
    public static double[] v12Min(List<String> zeilen, long von, long bis) {
        double min = Double.NaN;
        long seit = 0L;
        if (zeilen == null) return null;
        for (String z : zeilen) {
            if (z == null) continue;
            String[] t = z.split(";", -1);
            if (t.length < 2 || t[1].trim().isEmpty()) continue;
            try {
                long ms = Long.parseLong(t[0].trim());
                double v = Double.parseDouble(t[1].trim());
                if (ms < von || ms >= bis || !(v > 5 && v < 20)) continue;
                if (seit == 0L || ms < seit) seit = ms;
                if (Double.isNaN(min) || v < min) min = v;
            } catch (NumberFormatException ignored) {
            }
        }
        return Double.isNaN(min) ? null : new double[]{r2(min), seit};
    }

    public static JSONObject bericht(String monat, JSONArray monate, boolean bisHeute, JSONObject fahren,
                                     JSONObject laden, JSONObject vorFahren) {
        return bericht(monat, monate, bisHeute, fahren, laden, vorFahren, null, null, null);
    }

    /**
     * @param standverlust Block aus {@link #standverlust} oder null (dann {@code prozent}/{@code kwh} null)
     * @param v12          Ergebnis von {@link #v12Min} oder null
     * @param aufnahmen    Zahl der noch gespeicherten Wächter-Aufnahmen im Monat oder null (unbekannt)
     */
    public static JSONObject bericht(String monat, JSONArray monate, boolean bisHeute, JSONObject fahren,
                                     JSONObject laden, JSONObject vorFahren, JSONObject standverlust,
                                     double[] v12, Integer aufnahmen) {
        JSONObject o = new JSONObject();
        try {
            o.put("monat", monat);
            o.put("monate", monate);
            o.put("bisHeute", bisHeute);
            o.put("fahren", fahren);
            o.put("laden", laden);
            o.put("standverlust", standverlust != null ? standverlust
                    : new JSONObject().put("prozent", JSONObject.NULL).put("kwh", JSONObject.NULL));
            // Ereignisse zählt Panoptes nicht dauerhaft mit (nur die Aufnahmen liegen im Index) → null
            JSONObject w = new JSONObject().put("ereignisse", JSONObject.NULL)
                    .put("aufnahmen", aufnahmen == null || aufnahmen < 0 ? JSONObject.NULL : (Object) aufnahmen);
            if (aufnahmen != null && aufnahmen >= 0) w.put("aufnahmenNurGespeicherte", true);
            o.put("waechter", w);
            JSONObject a = new JSONObject().put("sohProzent", JSONObject.NULL)
                    .put("v12Min", v12 == null ? JSONObject.NULL : (Object) v12[0]);
            if (v12 != null) a.put("v12MinSeit", (long) v12[1]);
            o.put("akku", a);
            if (vorFahren != null && vorFahren.optInt("fahrten", 0) > 0) {
                o.put("vormonat", new JSONObject().put("km", vorFahren.opt("km"))
                        .put("kwhPro100km", vorFahren.opt("kwhPro100km")));
            } else {
                o.put("vormonat", JSONObject.NULL);
            }
        } catch (Exception ignored) { }
        return o;
    }

    static double r1(double v) { return Math.round(v * 10) / 10.0; }
    static double r2(double v) { return Math.round(v * 100) / 100.0; }
}
