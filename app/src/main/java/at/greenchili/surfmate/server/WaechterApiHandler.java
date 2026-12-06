package at.greenchili.surfmate.server;

import at.greenchili.surfmate.auth.Kopplungen;
import at.greenchili.surfmate.recording.MomentMarke;
import at.greenchili.surfmate.surveillance.WaechterRadar;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.OutputStream;
import java.util.HashMap;
import java.util.Map;

/**
 * P4 Wächter (06.12.2026, VERTRAG_P4): Radar, „Moment markieren“, Warnung am Autobildschirm.
 *
 * <ul>
 *   <li>Web (nur Login, für Kopplungen zu – ExternGuard-Erlaubnisliste): {@code GET /api/waechter/radar},
 *       {@code GET|POST /api/waechter/moment}. Die Web-Sitzung der Handy-App braucht das Recht {@code standbild}
 *       (oder {@code kamera}).</li>
 *   <li>Handy (Art {@code handy}): {@code GET /api/handy/v1/waechter/radar} und die Aktionen {@code moment_markieren},
 *       {@code momente_stand}, {@code waechter_warnung_stand}, {@code waechter_warnung} über {@code /api/handy/v1/aktion}.</li>
 * </ul>
 * Die Warnung ist die vorhandene „Abschreckung am Display“ ({@code surveillance.screenDeterrentEnabled}, ab Werk aus);
 * sie zeigt nur im Stand ({@code ScreenDeterrent}).
 */
public final class WaechterApiHandler {

    public static final String RADAR = "/api/waechter/radar", MOMENT = "/api/waechter/moment";
    public static final String HANDY_RADAR = "/api/handy/v1/waechter/radar";
    static final int TEXT_MAX = 80;

    private WaechterApiHandler() {}

    /** Anbindung; im Test ersetzt. */
    interface Umgebung {
        default JSONObject radar(int stunden) throws Exception {
            return WaechterRadar.get().abfrage(stunden, System.currentTimeMillis());
        }

        default MomentMarke.Ergebnis markieren(String quelle) {
            return MomentMarke.get().markieren(quelle);
        }

        default JSONObject momente() throws Exception {
            return MomentMarke.get().stand();
        }

        default boolean istHandy(String kid) {
            return Kopplungen.get().istHandy(kid);
        }

        default boolean hatRecht(String kid, String recht) {
            return Kopplungen.get().hatRecht(kid, recht);
        }

        default JSONObject surveillance() {
            return at.greenchili.surfmate.config.UnifiedConfigManager.getSurveillance();
        }

        default boolean speichern(Map<String, Object> werte) {
            boolean ok = at.greenchili.surfmate.config.UnifiedConfigManager.updateValues("surveillance", werte);
            if (ok) {
                try {
                    at.greenchili.surfmate.surveillance.ScreenDeterrent.getInstance().reset();
                } catch (Throwable ignored) { }
            }
            return ok;
        }

        default void protokoll(String was, String ergebnis, String kid) {
            try {
                BefehlsLog.ereignis(was, ergebnis, kid, null);
            } catch (Throwable ignored) { }
        }

        default boolean handyWeb() {
            return AuthMiddleware.isHandyWebRequest();
        }

        default String webKid() {
            return AuthMiddleware.requestWebKopplungsId();
        }
    }

    static volatile Umgebung umgebung = new Umgebung() { };

    // ---------------------------------------------------------------- Web

    public static boolean handle(String method, String path, String body, OutputStream out) throws Exception {
        String p = pfad(path);
        if (!RADAR.equals(p) && !MOMENT.equals(p)) return false;
        Umgebung u = umgebung;
        if (u.handyWeb() && !darfSehen(u, u.webKid())) {
            HttpResponse.sendJson(out, 403, nichtErlaubt().toString());
            return true;
        }
        if (RADAR.equals(p)) {
            if (!"GET".equals(method)) {
                HttpResponse.sendJson(out, 405, fehler("methode").toString());
                return true;
            }
            HttpResponse.sendJson(out, u.radar(stunden(path)).toString());
            return true;
        }
        if ("GET".equals(method)) {
            HttpResponse.sendJson(out, u.momente().toString());
            return true;
        }
        if (!"POST".equals(method)) {
            HttpResponse.sendJson(out, 405, fehler("methode").toString());
            return true;
        }
        String quelle = u.handyWeb() ? MomentMarke.QUELLE_HANDY : MomentMarke.QUELLE_AUTO;
        MomentMarke.Ergebnis e = u.markieren(quelle);
        HttpResponse.sendJson(out, e.ok ? 200 : ("ratenlimit".equals(e.fehler) ? 429 : 500),
                (e.ok ? e.json : fehler(e.fehler)).toString());
        return true;
    }

    // ---------------------------------------------------------------- Handy

    /** {@code GET /api/handy/v1/waechter/radar}; false = nicht dieser Pfad. */
    public static boolean handyRadar(String method, String path, OutputStream out, String kid) throws Exception {
        if (!HANDY_RADAR.equals(pfad(path))) return false;
        Umgebung u = umgebung;
        if (!"GET".equals(method)) {
            HttpResponse.sendJson(out, 405, fehler("methode").toString());
            return true;
        }
        if (kid == null || !u.istHandy(kid)) {
            HttpResponse.sendJson(out, 403, fehler("nur_handy").toString());
            return true;
        }
        if (!darfSehen(u, kid)) {
            HttpResponse.sendJson(out, 403, nichtErlaubt().toString());
            return true;
        }
        HttpResponse.sendJson(out, u.radar(stunden(path)).toString());
        return true;
    }

    /** Handy-Aktionen dieses Pakets; null = nicht meine Aktion. */
    public static JSONObject handyAktion(String aktion, JSONObject req, String kid) throws Exception {
        Umgebung u = umgebung;
        switch (aktion) {
            case "moment_markieren": {
                if (!darfSehen(u, kid)) return nichtErlaubt();
                MomentMarke.Ergebnis e = u.markieren(MomentMarke.QUELLE_HANDY);
                u.protokoll("waechter.moment", e.ok ? "ok" : e.fehler, kid);
                return e.ok ? e.json : fehler(e.fehler);
            }
            case "momente_stand":
                if (!darfSehen(u, kid)) return nichtErlaubt();
                return u.momente();
            case "waechter_warnung_stand":
                return warnungStand(u, kid);
            case "waechter_warnung": {
                if (!u.hatRecht(kid, Kopplungen.RECHT_EINSTELLUNGEN)) {
                    return fehler("nicht_erlaubt").put("recht", Kopplungen.RECHT_EINSTELLUNGEN);
                }
                if (!req.has("an")) return fehler("werte");
                boolean an = req.optBoolean("an", false);
                Map<String, Object> w = new HashMap<>();
                w.put("screenDeterrentEnabled", an);
                if (req.has("text")) w.put("screenDeterrentMessage", text(req.optString("text", "")));
                boolean ok = u.speichern(w);
                u.protokoll("waechter.warnung." + (an ? "an" : "aus"), ok ? "ok" : "fehler", kid);
                if (!ok) return fehler("speichern");
                JSONObject s = warnungStand(u, kid);
                return new JSONObject().put("ok", true).put("an", s.optBoolean("an")).put("text", s.optString("text"));
            }
            default:
                return null;
        }
    }

    static JSONObject warnungStand(Umgebung u, String kid) throws Exception {
        JSONObject s = u.surveillance();
        if (s == null) s = new JSONObject();
        return new JSONObject().put("ok", true).put("an", s.optBoolean("screenDeterrentEnabled", false))
                .put("text", s.optString("screenDeterrentMessage", ""))
                .put("bedingungen", new JSONArray().put("aus").put("p").put("stand"))
                .put("darf", u.hatRecht(kid, Kopplungen.RECHT_EINSTELLUNGEN));
    }

    // ---------------------------------------------------------------- Hilfen

    /** Radar und Momente: Recht {@code standbild}; {@code kamera} schließt es ein. */
    static boolean darfSehen(Umgebung u, String kid) {
        return kid != null && (u.hatRecht(kid, Kopplungen.RECHT_STANDBILD) || u.hatRecht(kid, Kopplungen.RECHT_KAMERA));
    }

    /** Eigener Warntext: eine Zeile, ohne Steuerzeichen, höchstens {@link #TEXT_MAX} Zeichen. */
    static String text(String roh) {
        String t = roh == null ? "" : roh.replaceAll("[\\p{Cntrl}]", " ").replaceAll("\\s+", " ").trim();
        return t.length() > TEXT_MAX ? t.substring(0, TEXT_MAX).trim() : t;
    }

    static int stunden(String path) {
        int q = path == null ? -1 : path.indexOf("stunden=");
        if (q < 0) return WaechterRadar.STANDARD_STUNDEN;
        try {
            return Integer.parseInt(path.substring(q + 8).replaceAll("[^0-9].*$", ""));
        } catch (NumberFormatException e) {
            return WaechterRadar.STANDARD_STUNDEN;
        }
    }

    static String pfad(String path) {
        if (path == null) return "";
        String p = path.contains("?") ? path.substring(0, path.indexOf('?')) : path;
        if (p.length() > 1 && p.endsWith("/")) p = p.substring(0, p.length() - 1);
        return p;
    }

    static JSONObject nichtErlaubt() throws Exception {
        return fehler("nicht_erlaubt").put("recht", Kopplungen.RECHT_STANDBILD);
    }

    static JSONObject fehler(String f) throws Exception {
        return new JSONObject().put("ok", false).put("fehler", f == null ? "fehler" : f);
    }
}
