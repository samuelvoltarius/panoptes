package at.greenchili.surfmate.server;

import at.greenchili.surfmate.automation.HttpExternEinstellungen;

import org.json.JSONObject;

import java.io.OutputStream;

/**
 * P3: {@code GET/POST /api/automations/http-extern} – Schalter, Zielliste und geheime Kopfzeile der Regel-Aktion
 * „HTTP an fremde Adresse“. Nur Display oder voller Login; Handy-Web und Kopplungen bekommen 403.
 * Geheimnisse gehen nie hinaus, nur {@code kopfGesetzt}.
 */
final class P3HttpExternApi {

    private P3HttpExternApi() {}

    static boolean handle(String method, String body, OutputStream out) throws Exception {
        if (AuthMiddleware.isHandyWebRequest() || AuthMiddleware.isExternRequest()) {
            HttpResponse.sendJson(out, 403, new JSONObject().put("ok", false).put("grund", "nur_auto_oder_login").toString());
            return true;
        }
        if ("GET".equals(method)) {
            at.greenchili.surfmate.config.UnifiedConfigManager.forceReload();
            JSONObject r = HttpExternEinstellungen.fuerOberflaeche(HttpExternEinstellungen.abschnitt());
            r.put("ok", true);
            HttpResponse.sendJson(out, r.toString());
            return true;
        }
        if (!"POST".equals(method)) {
            HttpResponse.sendError(out, 405, "Method Not Allowed");
            return true;
        }
        JSONObject req;
        try {
            req = new JSONObject(body == null || body.isEmpty() ? "{}" : body);
        } catch (Exception e) {
            HttpResponse.sendJson(out, 400, new JSONObject().put("ok", false).put("grund", "json").toString());
            return true;
        }
        String[] fehler = new String[1];
        JSONObject neu = HttpExternEinstellungen.aendern(HttpExternEinstellungen.abschnitt(), req, fehler);
        if (neu == null) {
            HttpResponse.sendJson(out, 400, new JSONObject().put("ok", false).put("grund", fehler[0]).toString());
            return true;
        }
        boolean ok = HttpExternEinstellungen.speichern(neu);
        JSONObject r = HttpExternEinstellungen.fuerOberflaeche(neu);
        r.put("ok", ok);
        if (!ok) r.put("grund", "speichern");
        HttpResponse.sendJson(out, ok ? 200 : 500, r.toString());
        return true;
    }
}
