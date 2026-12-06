package at.greenchili.surfmate.automation;

import at.greenchili.surfmate.config.UnifiedConfigManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;

/**
 * P3: Abschnitt {@code httpExtern} der Gesamt-Konfiguration.
 *
 * <pre>{ "aktiv": false, "ziele": ["hooks.example.org"],
 *   "kopf": { "hooks.example.org": { "name": "Authorization", "wert": "enc:…" } } }</pre>
 *
 * Der Wert einer Kopfzeile liegt nur verschlüsselt ({@code CredentialCipher}) und wird nie ausgegeben,
 * die Oberfläche sieht nur {@code kopfGesetzt}. Der Abschnitt gehört zu den geheimen Abschnitten.
 */
public final class HttpExternEinstellungen {

    private HttpExternEinstellungen() {}

    /** Erlaubte Kopfzeilen-Namen für ein Geheimnis. */
    static final java.util.Set<String> KOPF_NAMEN = new java.util.HashSet<>(java.util.Arrays.asList(
            "authorization", "x-api-key", "x-auth-token"));

    public static JSONObject abschnitt() {
        try {
            JSONObject a = UnifiedConfigManager.loadConfig().optJSONObject(HttpExternRegel.ABSCHNITT);
            return a != null ? a : new JSONObject();
        } catch (Throwable t) {
            return new JSONObject();
        }
    }

    public static boolean aktiv(JSONObject a) {
        return a != null && a.optBoolean("aktiv", false);
    }

    public static List<String> ziele(JSONObject a) {
        return HttpExternRegel.zielliste(a == null ? null : a.optJSONArray("ziele"));
    }

    /** Kopfzeile für ein Ziel als {name, wert} im Klartext (nur für den Aufruf), sonst null. */
    public static String[] kopf(JSONObject a, String host) {
        if (a == null || host == null) return null;
        JSONObject k = a.optJSONObject("kopf");
        JSONObject e = k == null ? null : k.optJSONObject(host);
        if (e == null) return null;
        String name = e.optString("name", "");
        if (!KOPF_NAMEN.contains(name.toLowerCase(java.util.Locale.ROOT))) return null;
        String wert;
        try {
            wert = at.greenchili.surfmate.byd.cloud.crypto.CredentialCipher.decrypt(e.optString("wert", ""));
        } catch (Throwable t) {
            wert = "";
        }
        if (wert == null || wert.isEmpty() || wert.contains("\n") || wert.contains("\r")) return null;
        return new String[] {name, wert};
    }

    /** Für die Oberfläche: nie ein Geheimnis. */
    public static JSONObject fuerOberflaeche(JSONObject a) throws Exception {
        JSONObject r = new JSONObject();
        r.put("aktiv", aktiv(a));
        JSONArray z = new JSONArray();
        JSONObject k = a == null ? null : a.optJSONObject("kopf");
        for (String h : ziele(a)) {
            JSONObject e = k == null ? null : k.optJSONObject(h);
            z.put(new JSONObject().put("host", h)
                    .put("kopfName", e == null ? JSONObject.NULL : e.optString("name"))
                    .put("kopfGesetzt", e != null && !e.optString("wert", "").isEmpty()));
        }
        r.put("ziele", z);
        r.put("maxZiele", HttpExternRegel.MAX_ZIELE);
        return r;
    }

    /**
     * Änderung übernehmen. {@code req}: {aktiv?, ziele?: [host], kopf?: {host, name, wert}|{host, loeschen:true}}.
     * Liefert den neuen Abschnitt oder null bei Fehler; {@code fehler[0]} bekommt den Grund.
     */
    public static JSONObject aendern(JSONObject alt, JSONObject req, String[] fehler) throws Exception {
        JSONObject neu = new JSONObject(alt == null ? "{}" : alt.toString());
        if (req.has("aktiv")) {
            Object v = req.opt("aktiv");
            if (!(v instanceof Boolean)) { fehler[0] = "aktiv_kein_boolean"; return null; }
            neu.put("aktiv", v);
        }
        if (req.has("ziele")) {
            JSONArray roh = req.optJSONArray("ziele");
            if (roh == null) { fehler[0] = "ziele_keine_liste"; return null; }
            if (roh.length() > HttpExternRegel.MAX_ZIELE) { fehler[0] = "zu_viele_ziele"; return null; }
            for (int i = 0; i < roh.length(); i++) {
                if (HttpExternRegel.host(roh.optString(i, null)) == null) { fehler[0] = "ziel_ungueltig"; return null; }
            }
            List<String> z = HttpExternRegel.zielliste(roh);
            neu.put("ziele", new JSONArray(z));
            JSONObject k = neu.optJSONObject("kopf");
            if (k != null) {
                JSONObject rest = new JSONObject();
                for (String h : z) if (k.has(h)) rest.put(h, k.get(h));
                neu.put("kopf", rest);
            }
        }
        JSONObject kopf = req.optJSONObject("kopf");
        if (kopf != null) {
            String h = HttpExternRegel.host(kopf.optString("host", null));
            if (h == null || !ziele(neu).contains(h)) { fehler[0] = "kopf_ziel_unbekannt"; return null; }
            JSONObject k = neu.optJSONObject("kopf");
            if (k == null) k = new JSONObject();
            if (kopf.optBoolean("loeschen", false)) {
                k.remove(h);
            } else {
                String name = kopf.optString("name", "Authorization");
                String wert = kopf.optString("wert", "");
                if (!KOPF_NAMEN.contains(name.toLowerCase(java.util.Locale.ROOT))) { fehler[0] = "kopf_name"; return null; }
                if (wert.isEmpty() || wert.length() > 1024 || wert.contains("\n") || wert.contains("\r")) {
                    fehler[0] = "kopf_wert"; return null;
                }
                String enc = at.greenchili.surfmate.byd.cloud.crypto.CredentialCipher.encrypt(wert);
                if (enc == null || !at.greenchili.surfmate.byd.cloud.crypto.CredentialCipher.isEncrypted(enc)) {
                    fehler[0] = "kopf_nicht_verschluesselt"; return null;
                }
                k.put(h, new JSONObject().put("name", name).put("wert", enc));
            }
            neu.put("kopf", k);
        }
        return neu;
    }

    public static boolean speichern(JSONObject neu) {
        return UnifiedConfigManager.replaceSection(HttpExternRegel.ABSCHNITT, neu);
    }
}
