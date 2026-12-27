package at.greenchili.surfmate.pflege;

import at.greenchili.surfmate.server.HttpResponse;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.OutputStream;

/**
 * 0.1.43.51 Wartung und Räder. Nur angemeldete Oberfläche (nicht in der Erlaubnisliste für Kopplungen). Kein Fahrzeugbefehl.
 * <ul>
 *   <li>{@code GET /api/pflege} – Kilometerstand, Einträge mit Stufe, Radsätze mit Kilometern</li>
 *   <li>{@code POST /api/pflege/{eintrag|erledigt|loeschen|rad|rad-montieren|rad-loeschen}} – Antwort wie GET;
 *       {@code kmStand} von Hand, wenn der Kilometerstand nicht lesbar ist</li>
 *   <li>0.1.43.59: GET trägt {@code service} ({@link ServiceRest#alsJson} oder null) und {@code serviceErinnern};
 *       {@code POST /api/pflege/service {an}} schaltet die Erinnerung (ab Werk aus)</li>
 * </ul>
 */
public final class PflegeApiHandler {

    public static final String PFAD = "/api/pflege";

    private PflegeApiHandler() {}

    public static boolean handle(String method, String path, String body, OutputStream out) throws Exception {
        return handle(method, path, body, out, Pflege.echt());
    }

    static boolean handle(String method, String path, String body, OutputStream out, Pflege p) throws Exception {
        String pfad = path.contains("?") ? path.substring(0, path.indexOf('?')) : path;
        if (pfad.equals(PFAD) && "GET".equals(method)) {
            HttpResponse.sendJsonNoCors(out, p.stand().toString());
            return true;
        }
        if (!pfad.startsWith(PFAD + "/") || !"POST".equals(method)) return false;
        String grund;
        try {
            grund = p.aendern(pfad.substring(PFAD.length() + 1), new JSONObject(body == null || body.isEmpty() ? "{}" : body));
        } catch (JSONException e) {
            grund = "eingabe";
        }
        if (grund == null) {
            HttpResponse.sendJsonNoCors(out, p.stand().toString());
        } else {
            int status = "unbekannt".equals(grund) ? 404 : "speichern".equals(grund) ? 500 : "eingabe".equals(grund) ? 400 : 409;
            HttpResponse.sendJsonNoCors(out, status, "{\"ok\":false,\"grund\":\"" + grund + "\"}");
        }
        return true;
    }
}
