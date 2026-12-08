package at.greenchili.surfmate.rueckmeldung;

import org.json.JSONObject;

/**
 * 0.1.43.39 (Rundgang V-8, glossar.json {@code melden}): „Problem oder Wunsch melden“ – eine Meldestelle für alle Teile.
 * Der Wunsch geht an dieselbe Stelle wie das Formular auf byd.serveone.at ({@code POST /api/wunsch}, App „panoptes“):
 * nur der Text und die App, kein Name, keine Kennung, kein Ort, keine Diagnose. Jede Sendung ist eine ausdrückliche
 * Handlung des Nutzers (Knopf „Senden“) und damit die Einwilligung für genau diese Sendung. Ohne Netz wird nichts
 * gemerkt oder später gesendet. Der Server begrenzt auf 5 je Tag; der Fehlerbericht mit Diagnose bleibt
 * {@link FehlerMelden}.
 */
public final class WunschMelden {

    private WunschMelden() {}

    public static final String URL = "https://byd.serveone.at/api/wunsch";
    /** Wert für {@code app} laut Website ({@code WUNSCH_APPS} im Community-Server). */
    public static final String APP = "panoptes";

    /** Körper genau wie das Formular der Website, ohne das leere Feld {@code website} (Honigtopf). */
    public static JSONObject koerper(String text) throws org.json.JSONException {
        return new JSONObject().put("text", text.trim().replace("\r\n", "\n")).put("app", APP);
    }

    /** Ergebnis für die Seite: {@code gesendet}, {@code leer}, {@code zuviel}, {@code kein_netz}, {@code fehler}. */
    public static String senden(String text, FehlerMelden.Sender sender) {
        if (!FehlerMelden.textOk(text)) return "leer";
        try {
            FehlerMelden.Antwort a = sender.post(URL, koerper(text).toString());
            if (a.status >= 200 && a.status < 300) return "gesendet";
            if (a.status == 429) return "zuviel";
            return "fehler";
        } catch (Exception e) {
            return "kein_netz";
        }
    }
}
