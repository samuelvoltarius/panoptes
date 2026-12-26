package at.greenchili.surfmate.server;

import at.greenchili.surfmate.auth.Kopplungen;
import at.greenchili.surfmate.ble.HandyBluetooth;
import at.greenchili.surfmate.notifications.MeldeAbstand;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.OutputStream;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * 0.1.43.57 Meldeabstand je Handy ({@link MeldeAbstand}). Ändern kann ihn nur das eigene Handy (die Kopplung kommt aus der
 * Anmeldung, nie aus dem Rumpf) oder jemand direkt am Autobildschirm. Welches Bluetooth-Gerät ein Handy ist, wird nur am
 * Autobildschirm gewählt: Die Namen der im Auto gekoppelten Geräte gehen an kein Handy.
 */
public final class MeldeabstandApiHandler {

    static final String HANDY = "/api/handy/v1/meldeabstand";
    static final String AUTO = "/api/kopplungen/meldeabstand";

    /** Nur für Tests ersetzt. */
    static volatile Kopplungen kopplungen;
    static volatile BooleanSupplier amAuto = AuthMiddleware::isDirektAmAuto;
    static volatile Supplier<JSONObject> geraete = () -> HandyBluetooth.fragen(0L, true);

    private MeldeabstandApiHandler() {}

    private static Kopplungen k() {
        Kopplungen x = kopplungen;
        return x != null ? x : Kopplungen.get();
    }

    /** {@code GET} Stand, {@code POST {nahStill?, abstandMin?}}; beides antwortet mit dem gespeicherten Stand. */
    static void handy(String method, String body, OutputStream out, String kid) throws Exception {
        if (kid == null || !k().istHandy(kid)) {
            fehler(out, 403, "nur_handy");
            return;
        }
        if ("POST".equals(method)) {
            JSONObject req = lies(body);
            // Das Bluetooth-Gerät steht nur am Autobildschirm zur Wahl.
            if (req == null || req.has("bt")) {
                fehler(out, 400, "wert");
                return;
            }
            if (!speichern(out, kid, req)) return;
        } else if (!"GET".equals(method)) {
            fehler(out, 405, "nur_post");
            return;
        }
        HttpResponse.sendJson(out, stand(kid).put("ok", true).put("abstaende", new JSONArray(MeldeAbstand.ABSTAENDE)).toString());
    }

    /** {@code GET} alle Handys samt Bluetooth-Geräten, {@code POST {id, nahStill?, abstandMin?, bt?}}. */
    static void auto(String method, String body, OutputStream out) throws Exception {
        if (AuthMiddleware.isExternRequest() || !amAuto.getAsBoolean()) {
            fehler(out, 403, "nur_am_auto");
            return;
        }
        if ("GET".equals(method)) {
            HttpResponse.sendJson(out, liste().toString());
            return;
        }
        if (!"POST".equals(method)) {
            fehler(out, 405, "nur_post");
            return;
        }
        JSONObject req = lies(body);
        String id = req == null ? "" : req.optString("id", "");
        if (id.isEmpty() || !k().istHandy(id)) {
            fehler(out, req == null ? 400 : 404, req == null ? "wert" : "unbekannt");
            return;
        }
        if (speichern(out, id, req)) HttpResponse.sendJson(out, stand(id).put("ok", true).toString());
    }

    private static JSONObject liste() throws Exception {
        JSONArray handys = new JSONArray();
        JSONArray alle = k().alle(System.currentTimeMillis());
        for (int i = 0; i < alle.length(); i++) {
            String id = alle.getJSONObject(i).optString("id", "");
            if (!k().istHandy(id)) continue;
            handys.put(stand(id).put("id", id).put("bt", k().meldeabstand(id).bt));
        }
        JSONArray bt = new JSONArray();
        JSONObject antwort = handys.length() == 0 ? null : geraete.get();
        JSONArray a = antwort == null || !antwort.optBoolean("ok", false) ? null : antwort.optJSONArray("geraete");
        for (int i = 0; a != null && i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null || o.optString("h", "").isEmpty()) continue;
            bt.put(new JSONObject().put("h", o.optString("h")).put("name", o.optString("name", "")).put("da", o.optBoolean("da", false)));
        }
        return new JSONObject().put("ok", true).put("handys", handys).put("geraete", bt).put("geraeteBekannt", a != null)
                .put("abstaende", new JSONArray(MeldeAbstand.ABSTAENDE));
    }

    private static JSONObject stand(String id) throws Exception {
        MeldeAbstand.Wahl w = k().meldeabstand(id);
        return new JSONObject().put("nahStill", w.nahStill).put("abstandMin", w.abstandMin)
                .put("bluetooth", !w.bt.isEmpty()).put("push", k().pushId(id) != null);
    }

    /** Nur gültige Werte; fehlende Felder bleiben, wie sie sind. false = Antwort ist schon geschrieben. */
    private static boolean speichern(OutputStream out, String id, JSONObject req) throws Exception {
        MeldeAbstand.Wahl alt = k().meldeabstand(id);
        Object still = req.has("nahStill") ? req.get("nahStill") : (Object) alt.nahStill;
        Object min = req.has("abstandMin") ? req.get("abstandMin") : (Object) alt.abstandMin;
        Object bt = req.has("bt") ? req.get("bt") : alt.bt;
        if (!(still instanceof Boolean) || !(min instanceof Integer) || !MeldeAbstand.ABSTAENDE.contains(min)
                || !(bt instanceof String)) {
            fehler(out, 400, "wert");
            return false;
        }
        MeldeAbstand.Wahl neu = new MeldeAbstand.Wahl((Boolean) still, (Integer) min, (String) bt);
        if (!neu.bt.equals(bt)) {
            fehler(out, 400, "wert");
            return false;
        }
        if (!k().meldeabstandSetzen(id, neu)) {
            fehler(out, 500, "nicht_gespeichert");
            return false;
        }
        return true;
    }

    private static JSONObject lies(String body) {
        try {
            return new JSONObject(body == null || body.isEmpty() ? "{}" : body);
        } catch (Exception e) {
            return null;
        }
    }

    private static void fehler(OutputStream out, int status, String grund) throws Exception {
        BefehlsLog.grund(grund);
        HttpResponse.sendJson(out, status, new JSONObject().put("ok", false).put("grund", grund).toString());
    }
}
