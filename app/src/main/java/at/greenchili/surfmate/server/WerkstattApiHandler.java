package at.greenchili.surfmate.server;

import at.greenchili.surfmate.auth.Kopplungen;
import at.greenchili.surfmate.overlay.ValetRegel;
import at.greenchili.surfmate.overlay.WerkstattRegel;

import org.json.JSONObject;

import java.io.OutputStream;

/**
 * 0.1.43.55 Werkstattmodus schalten ({@link Werkstatt}).
 *
 * <ul>
 *   <li>{@code GET /api/werkstatt} — {@code {ok, aktiv, bis, amBildschirm, gesperrt, freiS, darf, maxMinuten}}</li>
 *   <li>{@code POST /api/werkstatt/an} {@code {pin, minuten}}</li>
 *   <li>{@code POST /api/werkstatt/entsperren} {@code {pin}} — Autobildschirm 10 min offen</li>
 *   <li>{@code POST /api/werkstatt/sperren} — gleich wieder zu</li>
 *   <li>{@code POST /api/werkstatt/aus} {@code {pin}} — am Autobildschirm nur mit PIN. Aus der Ferne ohne PIN, das ist
 *       der Ausweg bei vergessener PIN: voller Login oder Vollzugriff, aus der Handy-App nur der Besitzer.</li>
 * </ul>
 * Ab 0.1.43.56 erreicht das gekoppelte Handy des Besitzers Lesen, {@code an} und {@code aus} ({@link ExternGuard}). Andere
 * Kopplungen, Automationen und die KI erreichen den Weg nicht.
 */
public final class WerkstattApiHandler {

    static final String PFAD = "/api/werkstatt";

    private WerkstattApiHandler() {}

    /** Darf diese Web-Sitzung schalten? (Tests ersetzen es.) */
    interface Recht {
        boolean darf();
    }

    static volatile Recht recht = () -> AuthMiddleware.isExternRequest()
            ? darf(Kopplungen.get(), AuthMiddleware.requestKopplungsId())
            : !AuthMiddleware.isHandyWebRequest() || darf(Kopplungen.get(), AuthMiddleware.requestWebKopplungsId());

    /** Kopplung (direkt oder hinter einer Web-Sitzung): nur der Besitzer. */
    static boolean darf(Kopplungen k, String kid) {
        return kid != null && k.hatRecht(kid, Kopplungen.RECHT_BESITZER);
    }

    public static boolean handle(String method, String path, String body, OutputStream out) throws Exception {
        String p = WebSitzungRechte.reinerPfad(path);
        if (!p.equals(PFAD) && !p.startsWith(PFAD + "/")) return false;
        Werkstatt w = Werkstatt.get();
        boolean schirm = WerkstattGuard.bildschirm();
        boolean darf = recht.darf();
        if (p.equals(PFAD)) {
            if (!"GET".equals(method)) return fehler(out, 405, "methode", 0);
            stand(out, w, schirm, darf);
            return true;
        }
        if (!"POST".equals(method)) return fehler(out, 405, "methode", 0);
        if (!darf) return fehler(out, 403, "nur_besitzer", 0);
        JSONObject req;
        try {
            req = new JSONObject(body == null || body.isEmpty() ? "{}" : body);
        } catch (org.json.JSONException e) {
            return fehler(out, 400, "json", 0);
        }
        String pin = req.optString("pin", "");
        switch (p) {
            case PFAD + "/an": {
                long min = req.optLong("minuten", 0);
                String g = w.an(pin, min < 0 || min > 100_000 ? 0 : min * 60_000L);
                if (g != null) return fehler(out, "schon_an".equals(g) ? 409 : 400, g, 0);
                break;
            }
            case PFAD + "/entsperren": {
                if (!w.aktiv()) return fehler(out, 409, "nicht_aktiv", 0);
                ValetRegel.Versuch v = w.entsperren(pin);
                if (!v.entsperrt) return fehler(out, 403, v.grund, v.wartenMs);
                break;
            }
            case PFAD + "/sperren":
                w.sperren();
                break;
            case PFAD + "/aus": {
                if (!w.aktiv()) break;
                if (schirm) {
                    ValetRegel.Versuch v = w.entsperren(pin);
                    if (!v.entsperrt) return fehler(out, 403, v.grund, v.wartenMs);
                } else if (!req.optBoolean("bestaetigt", false)) {
                    return fehler(out, 409, "bestaetigen", 0);
                }
                w.beenden(schirm ? "pin" : "fern");
                break;
            }
            default:
                return fehler(out, 404, "unbekannt", 0);
        }
        stand(out, w, schirm, true);
        return true;
    }

    private static void stand(OutputStream out, Werkstatt w, boolean schirm, boolean darf) throws Exception {
        boolean an = w.aktiv();
        HttpResponse.sendJson(out, new JSONObject().put("ok", true).put("aktiv", an).put("bis", an ? w.bis() : 0)
                .put("amBildschirm", schirm).put("gesperrt", an && schirm && !w.frei()).put("darf", darf)
                .put("freiS", an && schirm ? w.freiNochMs() / 1000 : 0)
                .put("minMinuten", WerkstattRegel.MIN_MS / 60_000L)
                .put("maxMinuten", WerkstattRegel.MAX_MS / 60_000L).toString());
    }

    private static boolean fehler(OutputStream out, int status, String grund, long wartenMs) throws Exception {
        HttpResponse.sendJson(out, status, new JSONObject().put("ok", false).put("grund", grund)
                .put("wartenS", (wartenMs + 999) / 1000).toString());
        return true;
    }
}
