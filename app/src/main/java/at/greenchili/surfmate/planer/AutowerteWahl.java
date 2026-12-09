package at.greenchili.surfmate.planer;

import org.json.JSONObject;

import java.util.HashMap;
import java.util.Map;

/**
 * 0.1.43.40 Autowerte (AUTOWERTE_VERTRAG §3): Einwilligung über einen sichtbaren Satz mit Schalter auf der Koppel-Seite
 * (vorausgewählt) bzw. – für Autos, die schon vorher gekoppelt waren – über eine Hinweis-Karte, die der Fahrer einmal
 * bestätigt. Bis dahin bleibt alles beim bisherigen Schalter „Zustand senden“.
 *
 * <p>Kein neuer Schalter: es gilt der vorhandene {@code planner.faktorSenden} (Rundgang 08.12. V-1), sein Text nennt
 * jetzt alles. Die neuen Teile (SoH/Temperaturen in {@code auto-zustand}, {@code fahrt-kennzahlen}, Planen mit
 * {@code soc_start: "auto"}) laufen nur, wenn er an ist <b>und</b> der neue Satz bestätigt wurde ({@link #aktiv}):
 * {@code planner.autowerteGesehen} (Koppel-Seite/Hinweis-Karte) oder {@code planner.faktorBestaetigtAm} (Einschalten
 * in den Einstellungen mit dem neuen Text). Ein Auto, das {@code faktorSenden} schon vorher an hatte, macht bis dahin
 * genau das Bisherige.
 * <ul>
 *   <li>Ja: {@code faktorSenden} an und {@code zustandSenden} an (Akku in Prozent, beim Abstellen „geparkt“).</li>
 *   <li>Nein: {@code faktorSenden} aus; {@code zustandSenden} bleibt, wie es war („nur Akku in Prozent wie bisher“).</li>
 *   <li>In beiden Fällen {@code autowerteGesehen} = true: die Hinweis-Karte kommt nicht wieder.</li>
 * </ul>
 * Abschaltbar jederzeit unter Einstellungen → Datenschutz ({@code planner.faktorSenden}) und auf /ev/.
 */
public final class AutowerteWahl {

    private AutowerteWahl() {}

    /** Rein: welche planner-Werte die Wahl setzt. */
    static Map<String, Object> aenderungen(boolean an) {
        Map<String, Object> m = new HashMap<>();
        m.put("autowerteGesehen", true);
        m.put("faktorSenden", an);
        if (an) m.put("zustandSenden", true);
        return m;
    }

    /** Rein: neuer Satz bestätigt (Koppel-Seite, Hinweis-Karte oder Einschalten mit dem neuen Text). */
    static boolean gesehen(JSONObject planner) {
        return planner != null && (planner.optBoolean("autowerteGesehen", false)
                || !planner.optString("faktorBestaetigtAm", "").isEmpty());
    }

    /** Rein: laufen die neuen Teile? {@code faktorSenden} an und der neue Satz bestätigt. */
    public static boolean aktiv(JSONObject planner) {
        return planner != null && planner.optBoolean("faktorSenden", false) && gesehen(planner);
    }

    /** Rein: Stand für die Koppel-Seite. {@code hinweis} = Karte zeigen (verbunden, Satz nie bestätigt). */
    static JSONObject stand(JSONObject planner, boolean verbunden) {
        JSONObject o = new JSONObject();
        boolean gesehen = gesehen(planner);
        try {
            o.put("gesehen", gesehen);
            o.put("an", aktiv(planner));
            o.put("hinweis", verbunden && !gesehen);
        } catch (Exception ignored) { at.greenchili.surfmate.logging.DaemonLogger.getInstance("AutowerteWahl").warn("AutowerteWahl.stand: Ausnahme ignoriert (" + ignored.getClass().getSimpleName() + ")"); }
        return o;
    }

    /** Wahl speichern; false = nicht gespeichert. */
    public static boolean waehlen(boolean an) {
        try {
            at.greenchili.surfmate.config.UnifiedConfigManager.updateValues("planner", aenderungen(an));
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Stand aus der Config, dazu der Stand des Versands (ohne Fahrten). */
    public static JSONObject stand(boolean verbunden) {
        JSONObject p = null;
        try {
            JSONObject root = at.greenchili.surfmate.config.UnifiedConfigManager.loadConfig();
            p = root == null ? null : root.optJSONObject("planner");
        } catch (Throwable ignored) { at.greenchili.surfmate.logging.DaemonLogger.getInstance("AutowerteWahl").warn("AutowerteWahl.stand: Ausnahme ignoriert (" + ignored.getClass().getSimpleName() + ")"); }
        JSONObject o = stand(p, verbunden);
        try {
            o.put("versand", FaktorLernen.laufzeit().stand());
        } catch (Throwable ignored) { at.greenchili.surfmate.logging.DaemonLogger.getInstance("AutowerteWahl").warn("AutowerteWahl.stand: Ausnahme ignoriert (" + ignored.getClass().getSimpleName() + ")"); }
        return o;
    }
}
