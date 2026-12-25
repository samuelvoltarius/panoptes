package at.greenchili.surfmate.bericht;

import at.greenchili.surfmate.fahrtenbuch.FahrtenbuchSeite;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * 0.1.43.51 Jahresrückblick: gleiche Rechnung wie der {@link Monatsbericht} (Fahren, Laden), dazu Kilometer je Monat,
 * längste Fahrt und längster Tag. Nur Zahlen und Daten, keine Orte. Unbekanntes bleibt null.
 */
public final class Jahresbericht {

    private Jahresbericht() {}

    /** {von, bis) des Jahres, null bei falscher Eingabe. */
    public static long[] jahr(String j, TimeZone tz) {
        if (j == null || !j.matches("\\d{4}")) return null;
        int n = Integer.parseInt(j);
        if (n < 2000 || n > 2100) return null;
        return new long[]{anfang(n, 0, tz), anfang(n + 1, 0, tz)};
    }

    private static long anfang(int jahr, int monat, TimeZone tz) {
        Calendar c = Calendar.getInstance(tz, Locale.ROOT);
        c.clear();
        c.set(jahr, monat, 1);
        return c.getTimeInMillis();
    }

    public static JSONObject bericht(String jahr, List<Integer> jahre, boolean bisHeute, List<FahrtenbuchSeite.Fahrt> fahrten,
                                     List<FahrtenbuchSeite.Fahrt> vorjahr, JSONObject laden, double nichtAufgezeichnetKm, TimeZone tz) {
        JSONObject o = new JSONObject();
        try {
            int j = Integer.parseInt(jahr);
            JSONArray monate = new JSONArray();
            for (int m = 0; m < 12; m++) {
                long a = anfang(j, m, tz), b = m == 11 ? anfang(j + 1, 0, tz) : anfang(j, m + 1, tz);
                List<FahrtenbuchSeite.Fahrt> l = new ArrayList<>();
                for (FahrtenbuchSeite.Fahrt f : fahrten) if (f.start >= a && f.start < b) l.add(f);
                JSONObject x = Monatsbericht.fahren(l);
                monate.put(new JSONObject().put("monat", String.format(Locale.ROOT, "%04d-%02d", j, m + 1))
                        .put("km", x.get("km")).put("fahrten", x.get("fahrten")).put("kwhPro100km", x.get("kwhPro100km")));
            }
            o.put("jahr", jahr).put("jahre", new JSONArray(jahre)).put("bisHeute", bisHeute);
            o.put("fahren", Monatsbericht.fahren(fahrten)).put("monate", monate);
            o.put("vorjahr", vorjahr == null || vorjahr.isEmpty() ? JSONObject.NULL : Monatsbericht.fahren(vorjahr));
            o.put("laden", laden == null ? JSONObject.NULL : laden);
            o.put("laengsteFahrt", laengste(fahrten)).put("laengsterTag", tag(fahrten, tz));
            o.put("nichtAufgezeichnetKm", nichtAufgezeichnetKm > 0 ? Math.round(nichtAufgezeichnetKm) : JSONObject.NULL);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return o;
    }

    private static Object laengste(List<FahrtenbuchSeite.Fahrt> fahrten) throws Exception {
        FahrtenbuchSeite.Fahrt b = null;
        for (FahrtenbuchSeite.Fahrt f : fahrten) if (b == null || f.km > b.km) b = f;
        return b == null || !(b.km > 0) ? JSONObject.NULL : new JSONObject().put("km", Monatsbericht.r1(b.km)).put("start", b.start);
    }

    private static Object tag(List<FahrtenbuchSeite.Fahrt> fahrten, TimeZone tz) throws Exception {
        java.util.TreeMap<Integer, double[]> je = new java.util.TreeMap<>();
        Calendar c = Calendar.getInstance(tz, Locale.ROOT);
        for (FahrtenbuchSeite.Fahrt f : fahrten) {
            c.setTimeInMillis(f.start);
            double[] s = je.computeIfAbsent(c.get(Calendar.DAY_OF_YEAR), k -> new double[]{0, f.start});
            s[0] += f.km;
        }
        double[] b = null;
        for (double[] s : je.values()) if (b == null || s[0] > b[0]) b = s;
        return b == null || !(b[0] > 0) ? JSONObject.NULL : new JSONObject().put("km", Monatsbericht.r1(b[0])).put("start", (long) b[1]);
    }
}
