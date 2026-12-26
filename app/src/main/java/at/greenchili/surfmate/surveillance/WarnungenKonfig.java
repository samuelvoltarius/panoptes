package at.greenchili.surfmate.surveillance;

import at.greenchili.surfmate.config.UnifiedConfigManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Map;

/** 0.1.43.51 Schalter der Warnungen am geparkten Auto (Abschnitt {@code warnungen}) und gewählte Handys. */
public final class WarnungenKonfig {

    public static final String ABSCHNITT = "warnungen";
    public static final String STOSS = "stoss";
    public static final String OFFEN_GELASSEN = "offenGelassen";
    public static final String AUFGESPERRT = "aufgesperrt";
    public static final String FREMDFAHRT = "fremdfahrt";
    /** Gewählte Handys: [{h: Kurzwert der Bluetooth-Adresse, name: Anzeigename}]. */
    public static final String HANDYS = "fremdfahrtHandys";
    /** Nach „Das bin ich“: bis dahin keine Fremdfahrt-Meldung. */
    public static final String RUHE_BIS = "fremdfahrtRuheBis";
    /** 0.1.43.55 Abschleppalarm, ab Werk aus, und seine Pause (Fähre, Autozug, Hebebühne). */
    public static final String ABSCHLEPPEN = "abschleppen";
    public static final String ABSCHLEPP_PAUSE_BIS = "abschleppPauseBis";
    public static final int ABSCHLEPP_PAUSE_MAX_H = 48;
    static final int MAX_HANDYS = 8;

    private WarnungenKonfig() {}

    /** Werkseinstellung: Stoß und „offen gelassen“ an, alles andere aus. */
    public static boolean standard(String schluessel) {
        return STOSS.equals(schluessel) || OFFEN_GELASSEN.equals(schluessel);
    }

    static boolean an(JSONObject root, String schluessel) {
        JSONObject s = root == null ? null : root.optJSONObject(ABSCHNITT);
        return s == null ? standard(schluessel) : s.optBoolean(schluessel, standard(schluessel));
    }

    public static boolean an(String schluessel) {
        try {
            return an(UnifiedConfigManager.loadConfig(), schluessel);
        } catch (Throwable t) {
            return standard(schluessel);
        }
    }

    static boolean kurzwertOk(String h) {
        return h != null && h.matches("[0-9a-f]{16}");
    }

    /** Gewählte Handys (Kurzwert → Name); ungültige Einträge fallen weg. */
    static Map<String, String> handys(JSONObject root) {
        Map<String, String> m = new LinkedHashMap<>();
        JSONObject s = root == null ? null : root.optJSONObject(ABSCHNITT);
        JSONArray a = s == null ? null : s.optJSONArray(HANDYS);
        for (int i = 0; a != null && i < a.length() && m.size() < MAX_HANDYS; i++) {
            JSONObject o = a.optJSONObject(i);
            String h = o == null ? null : o.optString("h", "");
            if (kurzwertOk(h)) m.put(h, o.optString("name", ""));
        }
        return m;
    }

    public static Map<String, String> handys() {
        return handys(UnifiedConfigManager.loadConfig());
    }

    /** @return false, wenn nicht gespeichert werden konnte. */
    public static boolean handysSpeichern(Map<String, String> auswahl) throws Exception {
        JSONArray a = new JSONArray();
        for (Map.Entry<String, String> e : auswahl.entrySet()) {
            if (!kurzwertOk(e.getKey()) || a.length() >= MAX_HANDYS) continue;
            String name = e.getValue() == null ? "" : e.getValue();
            a.put(new JSONObject().put("h", e.getKey()).put("name", name.length() > 40 ? name.substring(0, 40) : name));
        }
        Map<String, Object> werte = new LinkedHashMap<>();
        werte.put(HANDYS, a);
        return UnifiedConfigManager.updateValues(ABSCHNITT, werte);
    }

    static boolean ruhe(JSONObject root, long jetzt, long hoechstensMs) {
        return laeuft(root, RUHE_BIS, jetzt, hoechstensMs) > 0;
    }

    /** @return Ende der Pause des Abschleppalarms oder 0 = keine Pause. */
    static long abschleppPause(JSONObject root, long jetzt) {
        return laeuft(root, ABSCHLEPP_PAUSE_BIS, jetzt, ABSCHLEPP_PAUSE_MAX_H * 3_600_000L);
    }

    public static long abschleppPause() {
        return abschleppPause(UnifiedConfigManager.loadConfig(), System.currentTimeMillis());
    }

    /** @param stunden 0 = Pause beenden, sonst 1 bis {@link #ABSCHLEPP_PAUSE_MAX_H} */
    public static boolean abschleppPausieren(int stunden) {
        if (stunden < 0 || stunden > ABSCHLEPP_PAUSE_MAX_H) return false;
        Map<String, Object> werte = new LinkedHashMap<>();
        werte.put(ABSCHLEPP_PAUSE_BIS, stunden == 0 ? 0L : System.currentTimeMillis() + stunden * 3_600_000L);
        return UnifiedConfigManager.updateValues(ABSCHNITT, werte);
    }

    private static long laeuft(JSONObject root, String schluessel, long jetzt, long hoechstensMs) {
        JSONObject s = root == null ? null : root.optJSONObject(ABSCHNITT);
        long bis = s == null ? 0L : s.optLong(schluessel, 0L);
        // Ein Wert weit in der Zukunft stammt von einer falsch gehenden Uhr und zählt nicht.
        return jetzt < bis && bis - jetzt <= hoechstensMs ? bis : 0L;
    }

    public static boolean ruheSetzen(long bis) {
        Map<String, Object> werte = new LinkedHashMap<>();
        werte.put(RUHE_BIS, bis);
        return UnifiedConfigManager.updateValues(ABSCHNITT, werte);
    }
}
