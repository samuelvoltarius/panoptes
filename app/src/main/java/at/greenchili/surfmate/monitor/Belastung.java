package at.greenchili.surfmate.monitor;

import at.greenchili.surfmate.einstellungen.Energie;
import at.greenchili.surfmate.recording.EreignisClip;
import at.greenchili.surfmate.recording.NurWaechter;
import at.greenchili.surfmate.recording.RecordingModeManager.Mode;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * „So stark belasten deine Einstellungen das Auto“ (0.1.43.51, Leistung → System). Rein, ohne eigene Messung:
 * <ul>
 *   <li>Gesamt = Mittel der Prozessor-Proben, die {@link PerformanceMonitor} ohnehin sammelt, solange die Seite offen
 *       ist. Zu wenige oder alte Proben: keine Stufe (nie eine erfundene Zahl).</li>
 *   <li>Posten = eingeschaltete Funktionen, die dauernd rechnen, mit <b>geschätzter</b> Stufe.</li>
 * </ul>
 */
public final class Belastung {

    public static final String WENIG = "wenig", MITTEL = "mittel", VIEL = "viel";
    public static final String FAHREN = "fahren", PARKEN = "parken";

    /** Anteil am ganzen Gerät in Prozent. */
    static final double AB_MITTEL = 8, AB_VIEL = 20;
    static final int MIN_PROBEN = 3;
    static final int MITTEL_AUS = 15;
    static final long FRISCH_MS = 60_000L;

    private Belastung() {}

    static String stufe(double anteil) {
        return anteil >= AB_VIEL ? VIEL : anteil >= AB_MITTEL ? MITTEL : WENIG;
    }

    /** Mittlerer Anteil von Panoptes am ganzen Gerät (0–100) aus den letzten frischen Proben, sonst NaN. */
    static double anteil(JSONArray proben, long jetzt) {
        double summe = 0;
        int n = 0;
        for (int i = (proben == null ? 0 : proben.length()) - 1; i >= 0 && n < MITTEL_AUS; i--) {
            JSONObject p = proben.optJSONObject(i);
            JSONObject cpu = p == null ? null : p.optJSONObject("cpu");
            if (cpu == null) continue;
            long alter = jetzt - p.optLong("timestamp", 0L);
            if (alter < 0 || alter > FRISCH_MS) continue;
            double app = cpu.optDouble("app", Double.NaN);   // je Kern: 100 = ein Kern voll
            int kerne = cpu.optInt("cores", 0);
            if (Double.isNaN(app) || app < 0 || kerne < 1) continue;
            summe += Math.min(100, app / kerne);
            n++;
        }
        return n < MIN_PROBEN ? Double.NaN : summe / n;
    }

    /** Eingeschaltete Dauerverbraucher in fester Reihenfolge. {@code ereignisClip} wirksam (Land), {@code oem} Modus. */
    static JSONArray posten(JSONObject root, boolean ereignisClip, String oem) {
        JSONArray a = new JSONArray();
        JSONObject recording = abschnitt(root, "recording");
        boolean nurWaechter = NurWaechter.an(root, false);
        Mode m = NurWaechter.modus(recording);
        if (nurWaechter) {
            a.put(posten("nurWaechter", FAHREN, WENIG));
        } else if (m == Mode.CONTINUOUS || m == Mode.DRIVE_MODE) {
            a.put(posten("aufnahme", FAHREN, VIEL));
        } else if (m == Mode.PROXIMITY_GUARD) {
            a.put(posten("annaeherung", FAHREN, MITTEL));
        } else if (ereignisClip) {
            a.put(posten("unfallclip", FAHREN, MITTEL));
        }
        if (!nurWaechter && oem != null && !"off".equals(oem)) a.put(posten("autoDashcam", FAHREN, MITTEL));
        if (an(root, "blindspot", "enabled")) a.put(posten("totwinkel", FAHREN, MITTEL));
        if (an(root, "launcher", "liveUmgebung")) a.put(posten("liveUmgebung", FAHREN, VIEL));
        if (an(root, "roadSense", "enabled")) a.put(posten("strasse", FAHREN, WENIG));
        if (an(root, "surveillance", "surveillanceEnabled")) {
            // Volle Bildrate auch in Ruhe kostet mehr als die gedrosselte
            a.put(posten("waechter", PARKEN, Energie.kameraDrossel(root) ? MITTEL : VIEL));
        }
        return a;
    }

    /** Für {@code GET /api/performance}, Feld {@code belastung}. */
    public static JSONObject bericht(JSONArray proben, JSONObject root, boolean ereignisClip, String oem, long jetzt) {
        JSONObject o = new JSONObject();
        try {
            double anteil = anteil(proben, jetzt);
            if (!Double.isNaN(anteil)) {
                o.put("anteil", Math.round(anteil * 10) / 10.0);
                o.put("stufe", stufe(anteil));
            }
            o.put("posten", posten(root, ereignisClip, oem));
        } catch (org.json.JSONException ignored) {
        }
        return o;
    }

    /** Laufzeit (nur auf Abruf der Leistungsseite). */
    public static JSONObject jetzt() {
        JSONObject root = at.greenchili.surfmate.config.UnifiedConfigManager.loadConfig();
        return bericht(PerformanceMonitor.getInstance().getHistoryAsJson(), root, EreignisClip.aktiv(),
                at.greenchili.surfmate.config.UnifiedConfigManager.getOemRecordingMode(), System.currentTimeMillis());
    }

    private static JSONObject posten(String id, String wann, String stufe) {
        try {
            return new JSONObject().put("id", id).put("wann", wann).put("stufe", stufe);
        } catch (org.json.JSONException e) {
            return new JSONObject();
        }
    }

    private static JSONObject abschnitt(JSONObject root, String name) {
        JSONObject s = root == null ? null : root.optJSONObject(name);
        return s == null ? new JSONObject() : s;
    }

    private static boolean an(JSONObject root, String abschnitt, String schalter) {
        return abschnitt(root, abschnitt).optBoolean(schalter, false);
    }
}
