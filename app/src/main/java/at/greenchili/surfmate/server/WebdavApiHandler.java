package at.greenchili.surfmate.server;

import at.greenchili.surfmate.config.UnifiedConfigManager;
import at.greenchili.surfmate.storage.WebdavSicherung;

import org.json.JSONObject;

import java.io.OutputStream;

/**
 * {@code GET/POST /api/aufnahmen/webdav}: Kopie behaltener Aufnahmen auf den eigenen Speicher. Nur Display oder voller
 * Login; Handy-Web und Kopplungen bekommen 403. Das Passwort geht nie hinaus, nur {@code passwortGesetzt}.
 * {@code {"test":true}} prüft die Verbindung, ohne eine Aufnahme zu schicken.
 */
final class WebdavApiHandler {

    static final String PFAD = "/api/aufnahmen/webdav";

    private WebdavApiHandler() {}

    static boolean handle(String method, String body, OutputStream out) throws Exception {
        if (AuthMiddleware.isHandyWebRequest() || AuthMiddleware.isExternRequest()) {
            return antwort(out, 403, new JSONObject().put("ok", false).put("grund", "nur_auto_oder_login"));
        }
        if ("GET".equals(method)) {
            UnifiedConfigManager.forceReload();
            return antwort(out, 200, WebdavSicherung.fuerOberflaeche(WebdavSicherung.abschnitt()).put("ok", true));
        }
        if (!"POST".equals(method)) {
            HttpResponse.sendError(out, 405, "Method Not Allowed");
            return true;
        }
        JSONObject req;
        try {
            req = new JSONObject(body == null || body.isEmpty() ? "{}" : body);
        } catch (Exception e) {
            return antwort(out, 400, new JSONObject().put("ok", false).put("grund", "json"));
        }
        if (req.optBoolean("test")) {
            String e = WebdavSicherung.testen();
            return antwort(out, 200, new JSONObject().put("ok", "ok".equals(e)).put("grund", e));
        }
        String[] grund = {""};
        JSONObject neu = WebdavSicherung.aendern(req, grund);
        if (neu == null) {
            return antwort(out, "speichern".equals(grund[0]) ? 500 : 400,
                    new JSONObject().put("ok", false).put("grund", grund[0]));
        }
        return antwort(out, 200, WebdavSicherung.fuerOberflaeche(neu).put("ok", true));
    }

    private static boolean antwort(OutputStream out, int status, JSONObject o) throws Exception {
        HttpResponse.sendJson(out, status, o.toString());
        return true;
    }
}
