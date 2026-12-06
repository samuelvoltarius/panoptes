package at.greenchili.surfmate.server;

import at.greenchili.surfmate.innenklang.InnenKlang;
import at.greenchili.surfmate.sim.SimDatenDienst;
import at.greenchili.surfmate.uebergabe.Uebergabe;
import at.greenchili.surfmate.uebergabe.UebergabeRegel;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * P3 (06.12.2026): Endpunkte der App-Lücken. Login über {@code AuthMiddleware}; Kopplungen erreichen diese Pfade nicht
 * (ExternGuard-Erlaubnisliste), das Handy liest über {@code /api/handy/v1/p3} (siehe VERTRAG_P3).
 *
 * <ul>
 *   <li>{@code GET/POST /api/sim} – mobile Daten (selbst gezählt, Anbieter-Rest ehrlich „nicht verfügbar“).</li>
 *   <li>{@code GET/POST /api/innenklang} – Innenraum-Motorsound (ab Werk aus). Schreiben nie aus der Handy-Web-Sitzung.</li>
 *   <li>{@code GET /api/uebergabe}, {@code POST /api/uebergabe/vorbereiten}, {@code POST /api/uebergabe/ausfuehren} –
 *       Fahrzeug-Übergabe, nur direkt am Autobildschirm, nur im Stand, doppelte Bestätigung.</li>
 * </ul>
 */
public final class P3ApiHandler {

    private P3ApiHandler() {}

    private static final UebergabeRegel UEBERGABE = new UebergabeRegel();

    public static boolean zustaendig(String path) {
        return path.equals("/api/sim") || path.startsWith("/api/sim?")
                || path.equals("/api/innenklang") || path.startsWith("/api/innenklang?")
                || path.equals("/api/uebergabe") || path.startsWith("/api/uebergabe/");
    }

    public static boolean handle(String method, String path, String body, OutputStream out) throws Exception {
        if (AuthMiddleware.isExternRequest()) {
            HttpResponse.sendJson(out, 403, fehler("verboten").toString());
            return true;
        }
        String p = path.contains("?") ? path.substring(0, path.indexOf('?')) : path;
        switch (p) {
            case "/api/sim": return sim(method, body, out);
            case "/api/innenklang": return innenklang(method, body, out);
            case "/api/uebergabe": return uebergabeStand(method, out);
            case "/api/uebergabe/vorbereiten": return uebergabeVorbereiten(method, body, out);
            case "/api/uebergabe/ausfuehren": return uebergabeAusfuehren(method, body, out);
            default:
                HttpResponse.sendJson(out, 404, fehler("unbekannt").toString());
                return true;
        }
    }

    static JSONObject fehler(String grund) {
        try {
            return new JSONObject().put("ok", false).put("grund", grund);
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private static JSONObject koerper(String body) {
        try {
            return new JSONObject(body == null || body.isEmpty() ? "{}" : body);
        } catch (Exception e) {
            return null;
        }
    }

    // ── SIM ──
    private static boolean sim(String method, String body, OutputStream out) throws Exception {
        if ("GET".equals(method)) {
            JSONObject r = SimDatenDienst.stand();
            r.put("ok", true);
            HttpResponse.sendJson(out, r.toString());
            return true;
        }
        if (!"POST".equals(method)) { HttpResponse.sendError(out, 405, "Method Not Allowed"); return true; }
        JSONObject req = koerper(body);
        if (req == null) { HttpResponse.sendJson(out, 400, fehler("json").toString()); return true; }
        String f = SimDatenDienst.einstellen(req);
        if (f != null) { HttpResponse.sendJson(out, 400, fehler(f).toString()); return true; }
        JSONObject r = SimDatenDienst.stand();
        r.put("ok", true);
        HttpResponse.sendJson(out, r.toString());
        return true;
    }

    // ── Innenraum-Motorsound ──
    static JSONObject innenklangAbschnitt() {
        try {
            JSONObject a = at.greenchili.surfmate.config.UnifiedConfigManager.loadConfig().optJSONObject(InnenKlang.ABSCHNITT);
            return a != null ? a : new JSONObject();
        } catch (Throwable t) {
            return new JSONObject();
        }
    }

    /** Gang nach {@code GearMonitor} (1..6) als Buchstabe, sonst null. */
    static String gang(int g) {
        switch (g) {
            case 1: return "P";
            case 2: return "R";
            case 3: return "N";
            case 4: return "D";
            case 5: return "M";
            case 6: return "S";
            default: return null;
        }
    }

    public static JSONObject innenklangStand() throws Exception {
        JSONObject a = innenklangAbschnitt();
        String klang = InnenKlang.klang(a.optString("klang", InnenKlang.SANFT));
        JSONObject r = new JSONObject();
        r.put("ok", true);
        r.put("aktiv", a.optBoolean("aktiv", false));
        r.put("klang", klang == null ? InnenKlang.SANFT : klang);
        r.put("lautstaerke", InnenKlang.lautstaerke(a));
        r.put("klaenge", new JSONArray(InnenKlang.KLAENGE));
        double kmh = Double.NaN, kw = Double.NaN;
        String g = null;
        try {
            at.greenchili.surfmate.byd.BydVehicleData v = at.greenchili.surfmate.byd.BydDataCollector.getInstance().getData();
            if (v != null) {
                kmh = v.speedKmh;
                kw = v.hvBatteryPowerKw;
                g = gang(v.gearMode);
            }
        } catch (Throwable ignored) { }
        r.put("gang", g == null ? JSONObject.NULL : g);
        r.put("kmh", Double.isNaN(kmh) || kmh < 0 || kmh > 400 ? JSONObject.NULL : Math.round(kmh));
        r.put("kw", Double.isNaN(kw) || Math.abs(kw) > 1000 ? JSONObject.NULL : Math.round(kw * 10) / 10.0);
        return r;
    }

    private static boolean innenklang(String method, String body, OutputStream out) throws Exception {
        if ("GET".equals(method)) {
            HttpResponse.sendJson(out, innenklangStand().toString());
            return true;
        }
        if (!"POST".equals(method)) { HttpResponse.sendError(out, 405, "Method Not Allowed"); return true; }
        if (AuthMiddleware.isHandyWebRequest()) {
            HttpResponse.sendJson(out, 403, fehler("nur_auto_oder_login").toString());
            return true;
        }
        JSONObject req = koerper(body);
        if (req == null) { HttpResponse.sendJson(out, 400, fehler("json").toString()); return true; }
        java.util.Map<String, Object> w = new java.util.LinkedHashMap<>();
        if (req.has("aktiv")) {
            if (!(req.opt("aktiv") instanceof Boolean)) { HttpResponse.sendJson(out, 400, fehler("aktiv").toString()); return true; }
            w.put("aktiv", req.optBoolean("aktiv"));
        }
        if (req.has("klang")) {
            String k = InnenKlang.klang(req.optString("klang"));
            if (k == null) { HttpResponse.sendJson(out, 400, fehler("klang").toString()); return true; }
            w.put("klang", k);
        }
        if (req.has("lautstaerke")) {
            int l = req.optInt("lautstaerke", -1);
            if (l < 0 || l > 100) { HttpResponse.sendJson(out, 400, fehler("lautstaerke").toString()); return true; }
            w.put("lautstaerke", l);
        }
        if (w.isEmpty()) { HttpResponse.sendJson(out, 400, fehler("nichts").toString()); return true; }
        boolean ok = at.greenchili.surfmate.config.UnifiedConfigManager.updateValues(InnenKlang.ABSCHNITT, w);
        JSONObject r = innenklangStand();
        r.put("ok", ok);
        HttpResponse.sendJson(out, ok ? 200 : 500, r.toString());
        return true;
    }

    /** Für {@code GET /api/handy/v1/p3} (VERTRAG_P3). Keine Geheimnisse, keine Orte. */
    public static JSONObject handyStand() throws Exception {
        JSONObject r = new JSONObject();
        r.put("ok", true);
        r.put("vertrag", "p3/1");
        JSONObject sim = SimDatenDienst.stand();
        r.put("sim", sim);
        JSONObject k = innenklangStand();
        r.put("innenklang", new JSONObject().put("aktiv", k.optBoolean("aktiv"))
                .put("klang", k.optString("klang")).put("lautstaerke", k.optInt("lautstaerke")));
        r.put("sitzTeile", new JSONArray(new String[] {at.greenchili.surfmate.byd.PositionTeile.SITZ,
                at.greenchili.surfmate.byd.PositionTeile.SPIEGEL, at.greenchili.surfmate.byd.PositionTeile.LENKRAD,
                at.greenchili.surfmate.byd.PositionTeile.LICHT}));
        JSONObject h = at.greenchili.surfmate.automation.HttpExternEinstellungen.abschnitt();
        r.put("httpExtern", new JSONObject()
                .put("aktiv", at.greenchili.surfmate.automation.HttpExternEinstellungen.aktiv(h))
                .put("ziele", at.greenchili.surfmate.automation.HttpExternEinstellungen.ziele(h).size()));
        r.put("uebergabe", "nur_am_auto");
        return r;
    }

    // ── Fahrzeug-Übergabe ──
    static boolean imStand() {
        try {
            at.greenchili.surfmate.byd.BydVehicleData v = at.greenchili.surfmate.byd.BydDataCollector.getInstance().getData();
            if (v == null) return false;
            return UebergabeRegel.imStand(gang(v.gearMode), v.speedKmh);
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean uebergabeStand(String method, OutputStream out) throws Exception {
        if (!"GET".equals(method)) { HttpResponse.sendError(out, 405, "Method Not Allowed"); return true; }
        JSONObject r = new JSONObject();
        r.put("ok", true);
        r.put("amAuto", AuthMiddleware.isDirektAmAuto());
        r.put("imStand", imStand());
        r.put("pflicht", new JSONArray(UebergabeRegel.PFLICHT));
        r.put("waehlbar", new JSONArray(UebergabeRegel.WAEHLBAR));
        r.put("satz", UebergabeRegel.SATZ);
        r.put("gueltigMs", UebergabeRegel.GUELTIG_MS);
        HttpResponse.sendJsonNoCors(out, r.toString());
        return true;
    }

    private static boolean uebergabeVorbereiten(String method, String body, OutputStream out) throws Exception {
        if (!"POST".equals(method)) { HttpResponse.sendError(out, 405, "Method Not Allowed"); return true; }
        JSONObject req = koerper(body);
        if (req == null) { HttpResponse.sendJson(out, 400, fehler("json").toString()); return true; }
        List<String> gewaehlt = null;
        JSONArray t = req.optJSONArray("teile");
        if (t != null) {
            gewaehlt = new ArrayList<>();
            for (int i = 0; i < t.length(); i++) gewaehlt.add(t.optString(i));
        }
        UebergabeRegel.Vorbereitung v = UEBERGABE.vorbereiten(AuthMiddleware.isDirektAmAuto(), imStand(), gewaehlt,
                System.currentTimeMillis());
        if (!UebergabeRegel.OK.equals(v.grund)) {
            HttpResponse.sendJson(out, 403, fehler(v.grund).toString());
            return true;
        }
        JSONObject r = new JSONObject().put("ok", true).put("kennung", v.kennung).put("code", v.code)
                .put("bisMs", v.bisMs).put("teile", new JSONArray(v.teile)).put("satz", UebergabeRegel.SATZ);
        HttpResponse.sendJsonNoCors(out, r.toString());
        return true;
    }

    private static boolean uebergabeAusfuehren(String method, String body, OutputStream out) throws Exception {
        if (!"POST".equals(method)) { HttpResponse.sendError(out, 405, "Method Not Allowed"); return true; }
        JSONObject req = koerper(body);
        if (req == null) { HttpResponse.sendJson(out, 400, fehler("json").toString()); return true; }
        @SuppressWarnings("unchecked")
        Set<String>[] teile = new Set[1];
        long jetzt = System.currentTimeMillis();
        String g = UEBERGABE.pruefen(AuthMiddleware.isDirektAmAuto(), imStand(), req.optString("kennung", null),
                req.optString("code", null), req.optString("satz", null), jetzt, teile);
        if (!UebergabeRegel.OK.equals(g)) {
            HttpResponse.sendJson(out, 403, fehler(g).toString());
            return true;
        }
        JSONObject ergebnis = Uebergabe.ausfuehren(teile[0], jetzt);
        try {
            BefehlsLog.ereignis("uebergabe.ausgefuehrt", "ok", null, null);
        } catch (Throwable ignored) { }
        JSONObject r = new JSONObject().put("ok", true).put("ergebnis", ergebnis);
        HttpResponse.sendJsonNoCors(out, r.toString());
        return true;
    }
}
