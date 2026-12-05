package at.greenchili.surfmate.server;

import at.greenchili.surfmate.webcam.WebcamPuffer;

import org.json.JSONObject;

import java.io.OutputStream;

/**
 * 0.1.43.30 USB-Webcam (zusätzlich zu den Fahrzeugkameras), Kern-Seite. Ab Werk aus ({@code webcam.aktiv}).
 *
 * <ul>
 *   <li>{@code GET /api/webcam/status}: Stand (aus, keine Kamera, Berechtigung fehlt, bereit, läuft, Fehler) ohne Bild.</li>
 *   <li>{@code GET /api/webcam/bild}: neuestes JPEG (höchstens 3 s alt), sonst 404 {@code grund}. Jeder Abruf hält die
 *       Nachfrage 15 s offen; nur dann liefert der App-Prozess Bilder.</li>
 *   <li>{@code POST /api/webcam/einspeisen} {@code {stand:{…}, bild?:base64}}: nur der App-Prozess direkt am Auto
 *       (Loopback ohne Tunnel, nie Handy-Web, nie Kopplung). Antwort {@code {aktiv, gefragt}}.</li>
 * </ul>
 *
 * <p>Rechte: Login am Display/Browser voll; Handy-Web und Brücke nur mit Kopplungsrecht „kamera“
 * ({@link WebHandyGuard#webcamErlaubt}, {@code BrueckeWeiterleitung.KAMERA_PFADE}); Kopplungen (HA, Dienste) gar nicht.
 */
public final class WebcamApiHandler {

    public static final String PFAD = "/api/webcam/";
    static final String STATUS = "/api/webcam/status", BILD = "/api/webcam/bild", EINSPEISEN = "/api/webcam/einspeisen";

    private WebcamApiHandler() {}

    /** Einstellung {@code webcam.aktiv} (Katalog, Standard AUS). */
    public static boolean aktiv() {
        try {
            JSONObject w = at.greenchili.surfmate.config.UnifiedConfigManager.loadConfig().optJSONObject("webcam");
            return w != null && w.optBoolean("aktiv", false);
        } catch (Throwable t) {
            return false;
        }
    }

    /** Einstellung {@code webcam.aufloesung}: niedrig (Standard), mittel, hoch. */
    public static String aufloesung() {
        try {
            JSONObject w = at.greenchili.surfmate.config.UnifiedConfigManager.loadConfig().optJSONObject("webcam");
            String s = w != null ? w.optString("aufloesung", "niedrig") : "niedrig";
            return "mittel".equals(s) || "hoch".equals(s) ? s : "niedrig";
        } catch (Throwable t) {
            return "niedrig";
        }
    }

    public static boolean handle(String method, String path, String body, OutputStream out) throws Exception {
        boolean an = aktiv();
        return handle(method, path, body, out, an, an ? aufloesung() : "niedrig", AuthMiddleware.isDirektAmAuto(),
                AuthMiddleware.isHandyWebRequest(), AuthMiddleware.isExternRequest(), WebcamPuffer.get(),
                System.currentTimeMillis(), WebcamApiHandler::sichererStand);
    }

    static boolean handle(String method, String path, String body, OutputStream out, boolean aktiv, String aufl,
                          boolean direkt,
                          boolean handyWeb, boolean extern, WebcamPuffer p, long jetzt,
                          java.util.function.BooleanSupplier stand) throws Exception {
        String pfad = path;
        int q = pfad.indexOf('?');
        if (q >= 0) pfad = pfad.substring(0, q);
        if (extern) {
            HttpResponse.sendJson(out, 403, fehler("nicht_fuer_kopplung").toString());
            return true;
        }
        if (STATUS.equals(pfad) && "GET".equals(method)) {
            JSONObject s = p.status(aktiv, jetzt);
            if (aktiv) s.put("aufloesung", aufl);
            HttpResponse.sendJson(out, 200, s.toString());
            return true;
        }
        if (BILD.equals(pfad) && "GET".equals(method)) {
            if (!aktiv) {
                HttpResponse.sendJson(out, 404, fehler("aus").toString());
                return true;
            }
            byte[] b = p.bild(jetzt);
            if (b == null) {
                JSONObject s = p.status(true, jetzt);
                String grund = s.optBoolean("angeschlossen") ? "kein_bild" : "keine_kamera";
                HttpResponse.sendJson(out, 404, fehler(grund).put("zustand", s.optString("zustand")).toString());
                return true;
            }
            HttpResponse.sendBinaryNoStore(out, "image/jpeg", b, null);
            return true;
        }
        if (EINSPEISEN.equals(pfad) && "POST".equals(method)) {
            if (!direkt || handyWeb) {
                HttpResponse.sendJson(out, 403, fehler("nur_am_auto").toString());
                return true;
            }
            JSONObject req;
            try {
                req = new JSONObject(body == null || body.isEmpty() ? "{}" : body);
            } catch (Exception e) {
                HttpResponse.sendJson(out, 400, fehler("json").toString());
                return true;
            }
            if (!aktiv) {
                p.leeren();
                HttpResponse.sendJson(out, 200, new JSONObject().put("ok", true).put("aktiv", false)
                        .put("gefragt", false).toString());
                return true;
            }
            p.melden(req.optJSONObject("stand"), jetzt);
            String b64 = req.optString("bild", "");
            boolean angenommen = false;
            if (!b64.isEmpty() && b64.length() <= (WebcamPuffer.MAX_BILD_BYTES / 3) * 4 + 8) {
                try {
                    angenommen = p.einspeisen(java.util.Base64.getDecoder().decode(b64), jetzt);
                } catch (IllegalArgumentException ignored) {
                }
            }
            HttpResponse.sendJson(out, 200, new JSONObject().put("ok", true).put("aktiv", true)
                    .put("gefragt", p.gefragt(jetzt)).put("angenommen", angenommen)
                    // nur beim Stand-Takt (ohne Bild) prüfen, nicht bei jedem Bild
                    .put("sichererStand", b64.isEmpty() && stand != null && stand.getAsBoolean())
                    .put("aufloesung", aufl).toString());
            return true;
        }
        HttpResponse.sendJson(out, 404, fehler("unbekannt").toString());
        return true;
    }

    /** Rückfrage zur USB-Berechtigung nur im sicheren Stand (wie andere Display-Fragen): P bzw. 0 km/h. */
    static boolean sichererStand() {
        try {
            return at.greenchili.surfmate.appupdate.AppUpdateDienst.sichererStandJetzt();
        } catch (Throwable t) {
            return false;
        }
    }

    static JSONObject fehler(String grund) {
        JSONObject o = new JSONObject();
        try {
            o.put("ok", false).put("grund", grund);
        } catch (Exception ignored) {
        }
        return o;
    }
}
