package at.greenchili.surfmate.server;

import org.json.JSONObject;

/**
 * Schalter des Assistenten, eigener Abschnitt {@value #ABSCHNITT}. Alles ab Werk aus.
 *
 * <ul>
 *   <li>{@code an}: freies Sprechen am Autobildschirm. Wirkt nur mit {@code sprache.befehle} und solange {@code freigabe}
 *       genau den eingestellten Text-KI-Anbieter samt Adresse nennt (neuer Anbieter = neu zustimmen).</li>
 *   <li>{@code fensterKofferraum}: Fenster und Kofferraum per Assistent am Autobildschirm.</li>
 *   <li>{@code geraete}: „KI darf auf meinen Geräten steuern“ ({@code agent/2}).</li>
 * </ul>
 * Geschrieben wird nur über {@code POST /api/sprache/v1/assistent} (App am Autobildschirm). Kein Katalog-Feld, und
 * {@code /api/settings/unified} lehnt den Abschnitt für jede Anmeldung ab ({@link #rohGesperrt}).
 */
final class AssistentSchalter {

    static final String ABSCHNITT = "assistent";

    interface Speicher {
        /** Ganze Konfiguration (nur lesen). */
        JSONObject lade();
        boolean speichere(JSONObject abschnitt);
    }

    static volatile Speicher speicher = new Speicher() {
        @Override public JSONObject lade() { return at.greenchili.surfmate.config.UnifiedConfigManager.loadConfig(); }
        @Override public boolean speichere(JSONObject a) {
            return at.greenchili.surfmate.config.UnifiedConfigManager.updateSection(ABSCHNITT, a);
        }
    };

    private AssistentSchalter() {}

    private static JSONObject abschnitt(String name) {
        try {
            JSONObject o = speicher.lade().optJSONObject(name);
            return o == null ? new JSONObject() : o;
        } catch (Throwable t) {
            return new JSONObject();   // nicht lesbar = aus
        }
    }

    private static boolean wahr(JSONObject o, String k) { return Boolean.TRUE.equals(o.opt(k)); }

    /** Sprachbefehle an? Ohne sie gibt es keinen Assistenten am Autobildschirm. */
    static boolean sprachbefehle() { return wahr(abschnitt("sprache"), "befehle"); }

    /** Der Schalter selbst, ohne Blick auf Freigabe und Sprachbefehle (für die Einrichtung). */
    static boolean roh() { return wahr(abschnitt(ABSCHNITT), "an"); }

    /** Darf Text zu diesem Anbieter ({@code anbieter|host})? */
    static boolean freigegeben(String ziel) {
        return ziel != null && !ziel.isEmpty() && ziel.equals(abschnitt(ABSCHNITT).optString("freigabe", ""));
    }

    static boolean fensterKofferraum() { return wahr(abschnitt(ABSCHNITT), "fensterKofferraum"); }

    static boolean geraete() { return wahr(abschnitt(ABSCHNITT), "geraete"); }

    /** Einzelne Werte ändern; nur bekannte Felder. */
    static boolean setzen(Boolean an, String freigabe, Boolean fenster, Boolean geraete) throws Exception {
        JSONObject a = new JSONObject();
        if (an != null) a.put("an", an);
        if (freigabe != null) a.put("freigabe", freigabe);
        if (fenster != null) a.put("fensterKofferraum", fenster);
        if (geraete != null) a.put("geraete", geraete);
        return a.length() == 0 || speicher.speichere(a);
    }

    /** Roh-Schreiben dieses Abschnitts über {@code /api/settings/unified} ist für jede Anmeldung zu. */
    static boolean rohGesperrt(String abschnitt) {
        String a = abschnitt == null ? "" : abschnitt.trim();
        return ABSCHNITT.equalsIgnoreCase(a) || a.startsWith("__");   // „__…“ = interne Wege, die alles ersetzen könnten
    }
}
