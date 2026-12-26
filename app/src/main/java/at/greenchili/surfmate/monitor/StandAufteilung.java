package at.greenchili.surfmate.monitor;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 0.1.43.57 „Wohin ging der Strom im Stand?“: teilt den Verlust einer Parkzeit auf Verursacher auf. Rein.
 *
 * <p><b>Gemessen</b> sind nur der Gesamtverlust (Akku beim Abstellen minus beim Einschalten) und die Stunden je Phase
 * ({@link StandPhasen}). Kein Auto misst den Strom je Verbraucher. Jeder einzelne Anteil ist deshalb <b>geschätzt</b>, und
 * zwar nur aus den eigenen Parkzeiten dieses Autos, nie aus festen Watt-Werten:
 * <ul>
 *   <li>Satz je Phase (kWh je Stunde) aus langen Abschnitten derselben Phase ohne Laden ({@link #saetze}).</li>
 *   <li>Auto selbst = Ruhe-Satz × ganze Parkzeit.</li>
 *   <li>Wächter, Kamera, Wachhalten = (eigener Satz − Ruhe-Satz) × Stunden. Fehlt der Ruhe-Satz, gilt für Wächter und
 *       Kamera der Satz fürs Wachhalten als Vergleich; „Auto selbst“ und „Wachhalten“ bleiben dann offen.</li>
 *   <li>Klima = Akku-Rückgang in der Klima-Phase selbst, abzüglich des Autos (hängt vom Wetter ab, daher kein Satz).</li>
 * </ul>
 * Der Rest ist „nicht zuzuordnen“. Übersteigt die Schätzung den gemessenen Verlust, wird sie gekürzt: Die Summe aller
 * Posten ist immer genau der gemessene Verlust.
 */
public final class StandAufteilung {

    public static final String AUTO = "auto", UNBEKANNT = "unbekannt";
    /** Nur Abschnitte ab dieser Länge zählen für einen Satz (kWh kommt in groben Schritten). */
    static final double MIN_LERN_STUNDEN = 6.0;
    /** So viele Stunden und Abschnitte braucht ein Satz mindestens. */
    static final double MIN_LERN_SUMME = 24.0;
    static final int MIN_LERN_ANZAHL = 2;
    /** Kleinerer Rückgang in der Klima-Phase liegt in der Auflösung des Messwerts. */
    static final double MIN_KLIMA_KWH = 0.2;
    /** Kürzer = nicht erwähnen. */
    static final double MIN_STUNDEN = 0.05;

    private static final double H = 3_600_000.0;
    private static final String[] MIT_SATZ = {StandPhasen.WAECHTER, StandPhasen.KAMERA, StandPhasen.WACH, StandPhasen.RUHE};
    private static final String[] REIHENFOLGE = {StandPhasen.WAECHTER, StandPhasen.KAMERA, StandPhasen.WACH,
            StandPhasen.KLIMA, AUTO, UNBEKANNT};

    private StandAufteilung() {}

    /** Ein gespeicherter Abschnitt. kWh dürfen null sein. */
    public static final class Phase {
        public final long von, bis;
        public final String klasse;
        public final Double kwhVon, kwhBis;

        public Phase(long von, long bis, String klasse, Double kwhVon, Double kwhBis) {
            this.von = von;
            this.bis = bis;
            this.klasse = klasse;
            this.kwhVon = kwhVon;
            this.kwhBis = kwhBis;
        }

        double stunden() { return (bis - von) / H; }

        /** Akku-Rückgang in kWh oder null (nicht belegt). */
        Double rueckgang() {
            if (kwhVon == null || kwhBis == null || kwhVon <= 0 || kwhBis <= 0) return null;
            return kwhVon - kwhBis;
        }
    }

    /** Verbrauch je Phase in kWh je Stunde, nur wo genug eigene Messungen vorliegen. */
    static Map<String, Double> saetze(List<Phase> phasen, List<long[]> ladungen) {
        Map<String, Double> out = new HashMap<>();
        if (phasen == null) return out;
        for (String k : MIT_SATZ) {
            double h = 0, kwh = 0;
            int n = 0;
            for (Phase p : phasen) {
                if (p == null || !k.equals(p.klasse) || p.stunden() < MIN_LERN_STUNDEN) continue;
                Double r = p.rueckgang();
                // Anstieg über die Auflösung hinaus = geladen oder Akku neu eingeschätzt: kein Verbrauchswert
                if (r == null || r < -0.3 || Standverlust.ueberlappt(p.von, p.bis, ladungen)) continue;
                n++;
                h += p.stunden();
                kwh += r;
            }
            if (n >= MIN_LERN_ANZAHL && h >= MIN_LERN_SUMME && kwh >= 0) out.put(k, kwh / h);
        }
        return out;
    }

    /**
     * @return {@code {gesamtKwh, posten:[{art, stunden, kwh, geschaetzt}]}} oder null, wenn der Verlust nicht in kWh belegt
     *         oder für diese Parkzeit nichts aufgezeichnet ist. {@code kwh} null = lief, Anteil nicht bestimmbar (steckt in
     *         {@code unbekannt}).
     */
    static JSONObject aufteilen(long von, long bis, Double verlustKwh, List<Phase> phasen, Map<String, Double> saetze) {
        if (verlustKwh == null || verlustKwh.isNaN() || phasen == null || bis <= von) return null;
        double gesamt = Standverlust.runde(verlustKwh, 2);
        if (gesamt <= 0) return null;

        Map<String, Double> stunden = new HashMap<>();
        double belegt = 0, klimaKwh = 0;
        boolean klimaBelegt = true;
        for (Phase p : phasen) {
            if (p == null) continue;
            long a = Math.max(von, p.von), b = Math.min(bis, p.bis);
            if (b <= a) continue;
            double h = (b - a) / H;
            belegt += h;
            stunden.merge(p.klasse, h, Double::sum);
            if (StandPhasen.KLIMA.equals(p.klasse)) {
                Double r = p.rueckgang();
                // Rückgang gilt nur für den ganzen Abschnitt, nicht für ein Stück davon
                boolean ganz = p.von >= von - StandPhasen.UHR_SPRUNG_MS && p.bis <= bis + StandPhasen.UHR_SPRUNG_MS;
                if (r == null || !ganz) klimaBelegt = false;
                else klimaKwh += r;
            }
        }
        if (belegt < MIN_STUNDEN) return null;

        double dauer = (bis - von) / H;
        Double ruhe = saetze.get(StandPhasen.RUHE), wach = saetze.get(StandPhasen.WACH);
        Double vergleich = ruhe != null ? ruhe : wach;
        Map<String, Double> kwh = new HashMap<>();
        for (String k : new String[]{StandPhasen.WAECHTER, StandPhasen.KAMERA, StandPhasen.WACH}) {
            Double satz = saetze.get(k), basis = StandPhasen.WACH.equals(k) ? ruhe : vergleich;
            if (satz != null && basis != null && stunden.containsKey(k)) {
                kwh.put(k, Math.max(0, satz - basis) * stunden.get(k));
            }
        }
        if (ruhe != null) kwh.put(AUTO, ruhe * dauer);
        double klima = 0;
        if (stunden.containsKey(StandPhasen.KLIMA) && klimaBelegt && klimaKwh >= MIN_KLIMA_KWH) {
            klima = Math.min(gesamt, Math.max(0, klimaKwh - (ruhe == null ? 0 : ruhe * stunden.get(StandPhasen.KLIMA))));
            kwh.put(StandPhasen.KLIMA, klima);
        }

        // Nie mehr verteilen, als gemessen wurde. Die Klima-Phase ist an dieser Parkzeit selbst abgelesen und bleibt.
        double andere = -klima;
        for (double v : kwh.values()) andere += v;
        double platz = gesamt - klima;
        double faktor = andere > platz && andere > 0 ? platz / andere : 1;

        try {
            JSONArray posten = new JSONArray();
            double verteilt = 0;
            for (String art : REIHENFOLGE) {
                boolean rest = UNBEKANNT.equals(art);
                Double k = kwh.get(art);
                double h = AUTO.equals(art) ? dauer : rest ? Math.max(0, dauer - belegt) : stunden.getOrDefault(art, 0.0);
                if (rest) {
                    k = Standverlust.runde(gesamt - verteilt, 2);
                    if (k <= 0 && h < MIN_STUNDEN) continue;
                } else if (AUTO.equals(art) ? k == null : h < MIN_STUNDEN) {
                    continue;
                } else if (k != null) {
                    // abrunden, damit der Rest nie negativ wird
                    k = Math.floor(k * (StandPhasen.KLIMA.equals(art) ? 1 : faktor) * 100 + 1e-6) / 100;
                    verteilt += k;
                }
                posten.put(new JSONObject().put("art", art).put("stunden", Standverlust.runde(h, 1))
                        .put("kwh", k == null ? JSONObject.NULL : (Object) k)
                        // Ist nichts verteilt, ist der Rest genau der gemessene Verlust
                        .put("geschaetzt", !rest || verteilt > 0));
            }
            return new JSONObject().put("gesamtKwh", gesamt).put("posten", posten);
        } catch (Exception e) {
            return null;
        }
    }

    /** Summe über mehrere Parkzeiten ({@code parkzeiten} = wie viele aufgeteilt werden konnten) oder null. */
    static JSONObject summe(List<JSONObject> teile) {
        Map<String, double[]> s = new HashMap<>();   // {Stunden, kWh, Zahl der kWh-Werte, geschätzt}
        double gesamt = 0;
        int n = 0;
        for (JSONObject t : teile) {
            if (t == null) continue;
            n++;
            gesamt += t.optDouble("gesamtKwh", 0);
            JSONArray p = t.optJSONArray("posten");
            for (int i = 0; p != null && i < p.length(); i++) {
                JSONObject o = p.optJSONObject(i);
                double[] w = s.computeIfAbsent(o.optString("art"), x -> new double[4]);
                if (o.optBoolean("geschaetzt", true)) w[3] = 1;
                w[0] += o.optDouble("stunden", 0);
                if (!o.isNull("kwh")) {
                    w[1] += o.optDouble("kwh", 0);
                    w[2]++;
                }
            }
        }
        if (n == 0) return null;
        try {
            JSONArray posten = new JSONArray();
            for (String art : REIHENFOLGE) {
                double[] w = s.get(art);
                if (w == null) continue;
                posten.put(new JSONObject().put("art", art).put("stunden", Standverlust.runde(w[0], 1))
                        .put("kwh", w[2] > 0 ? (Object) Standverlust.runde(w[1], 2) : JSONObject.NULL)
                        .put("geschaetzt", w[3] > 0));
            }
            return new JSONObject().put("parkzeiten", n).put("gesamtKwh", Standverlust.runde(gesamt, 2))
                    .put("posten", posten);
        } catch (Exception e) {
            return null;
        }
    }
}
