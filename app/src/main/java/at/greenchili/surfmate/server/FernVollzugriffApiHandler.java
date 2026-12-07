package at.greenchili.surfmate.server;

import at.greenchili.surfmate.auth.FernVollzugriff;
import at.greenchili.surfmate.auth.Kopplungen;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.OutputStream;

/**
 * Fern-Vollzugriff (07.12.2026, KONZEPT_BESITZER_VOLLZUGRIFF): Schalter, aktive Sitzungen, Widerruf, Abmelden.
 * <ul>
 *   <li>{@code GET /api/fernvoll/stand} – Schalter, ob Telegram eingerichtet ist, eigene Sitzung; die Liste aller
 *       Sitzungen nur für Login/Autobildschirm und Vollzugriff. Auch die Web-Sitzung darf lesen (Knopf „Vollzugriff
 *       anfragen“), Kopplungen nie (ExternGuard).</li>
 *   <li>{@code POST /api/fernvoll/schalter {an}} – EIN nur am Autobildschirm oder mit Zugangscode-Login (kein
 *       Vollzugriff, keine Web-Sitzung); AUS auch aus einer Vollzugriff-Sitzung. AUS beendet alle Sitzungen.</li>
 *   <li>{@code POST /api/fernvoll/widerrufen {sid}} bzw. {@code {alle:true}} – Login/Autobildschirm oder Vollzugriff.</li>
 *   <li>{@code POST /api/fernvoll/abmelden} – eigene Vollzugriff-Sitzung beenden, Cookie löschen.</li>
 *   <li>0.1.43.36 {@code GET /api/fernvoll/frage} → {@code {zeigen}}: Einmal-Frage am Autobildschirm (nur direkt am
 *       Auto, nur im Stand). {@code POST /api/fernvoll/frage {ja}}: „Ja“ schaltet ein, „Später“ fragt in 7 Tagen
 *       wieder – nur direkt am Auto und im Stand.</li>
 * </ul>
 */
public final class FernVollzugriffApiHandler {

    private FernVollzugriffApiHandler() {}

    public static final String PRAEFIX = "/api/fernvoll/";

    /** Wer gerade fragt (aus {@link AuthMiddleware}); in Tests direkt gesetzt. */
    static final class Wer {
        final boolean vollerLogin, fernvoll, web;
        final String sid;
        /** 0.1.43.36: direkt am Autobildschirm ({@link AuthMiddleware#isDirektAmAuto}) und Auto steht. */
        boolean amAuto, imStand;

        Wer(boolean vollerLogin, boolean fernvoll, boolean web, String sid) {
            this.vollerLogin = vollerLogin;
            this.fernvoll = fernvoll;
            this.web = web;
            this.sid = sid;
        }

        static Wer jetzt() {
            Wer w = new Wer(AuthMiddleware.isVollerLoginOhneBindung(), AuthMiddleware.isFernVollRequest(),
                    AuthMiddleware.isHandyWebRequest(), AuthMiddleware.requestFernVollSid());
            w.amAuto = AuthMiddleware.isDirektAmAuto();
            if (w.amAuto) {
                try {
                    w.imStand = at.greenchili.surfmate.byd.routing.DrivingSafetyGuard.getMovementBlockReason() == null;
                } catch (Throwable e) {
                    w.imStand = false;
                }
            }
            return w;
        }

        boolean verwaltet() {
            return vollerLogin || fernvoll;
        }
    }

    public static boolean handle(String method, String path, String body, OutputStream out) throws Exception {
        String p = path.contains("?") ? path.substring(0, path.indexOf('?')) : path;
        if (!p.startsWith(PRAEFIX)) return false;
        // Kopplungen (Cockpit, HA, Handy-API, PC) nie – ExternGuard sperrt schon, hier doppelt
        if (AuthMiddleware.isExternRequest()) {
            HttpResponse.sendJson(out, 403, fehler("nicht_fuer_kopplung").toString());
            return true;
        }
        JSONObject req;
        try {
            req = new JSONObject(body == null || body.isEmpty() ? "{}" : body);
        } catch (Exception e) {
            req = new JSONObject();
        }
        Antwort a = bearbeite(method, p, req, Wer.jetzt(), FernVollzugriff.get(), Kopplungen.get(),
                telegramDa(), System.currentTimeMillis());
        if (a == null) return false;
        if (a.cookieLoeschen) {
            byte[] b = a.json.toString().getBytes("UTF-8");
            out.write(("HTTP/1.1 " + a.code + " OK\r\nContent-Type: application/json; charset=utf-8\r\n"
                    + "Set-Cookie: byd_session=; Path=/; Max-Age=0; SameSite=Strict\r\nCache-Control: no-store\r\n"
                    + "Content-Length: " + b.length + "\r\nConnection: close\r\n\r\n").getBytes("UTF-8"));
            out.write(b);
            out.flush();
            return true;
        }
        HttpResponse.sendJson(out, a.code, a.json.toString());
        return true;
    }

    private static boolean telegramDa() {
        try {
            return at.greenchili.surfmate.telegram.config.UnifiedTelegramConfig.hasOwner();
        } catch (Throwable e) {
            return false;
        }
    }

    static final class Antwort {
        final int code;
        final JSONObject json;
        boolean cookieLoeschen;

        Antwort(int code, JSONObject json) {
            this.code = code;
            this.json = json;
        }
    }

    /** Reine Entscheidung (testbar ohne Netz). null = Pfad unbekannt. */
    static Antwort bearbeite(String method, String p, JSONObject req, Wer wer, FernVollzugriff fv, Kopplungen kk,
                             boolean telegram, long jetzt) throws Exception {
        if (p.equals(PRAEFIX + "stand") && "GET".equals(method)) {
            JSONObject r = new JSONObject().put("ok", true).put("schalter", fv.schalter()).put("telegram", telegram)
                    .put("voll", wer.fernvoll).put("darfEinschalten", wer.vollerLogin).put("darfVerwalten", wer.verwaltet());
            // Der Knopf „Vollzugriff anfragen“ (gesperrte Karten): nur sinnvoll, wenn Schalter an und Telegram da
            r.put("anfragbar", !wer.fernvoll && fv.schalter() && telegram);
            if (wer.fernvoll) {
                FernVollzugriff.Sitzung s = fv.sitzung(wer.sid);
                if (s != null) r.put("ich", new JSONObject().put("weg", s.weg).put("seit", s.seit));
            }
            if (wer.verwaltet()) {
                JSONArray l = new JSONArray();
                for (FernVollzugriff.Sitzung s : fv.liste(jetzt)) {
                    l.put(new JSONObject().put("sid", s.sid).put("weg", s.weg).put("name", kk.anzeigeName(s.kid))
                            .put("seit", s.seit).put("zuletzt", s.zuletzt()).put("ich", s.sid.equals(wer.sid)));
                }
                r.put("sitzungen", l);
            }
            return new Antwort(200, r);
        }
        if (p.equals(PRAEFIX + "frage") && "GET".equals(method)) {
            // Einmal-Frage nur am Autobildschirm selbst und nur im Stand; überall sonst nie
            return new Antwort(200, new JSONObject().put("ok", true)
                    .put("zeigen", wer.amAuto && wer.imStand && fv.frageZeigen(jetzt)));
        }
        if (!"POST".equals(method)) return null;
        if (p.equals(PRAEFIX + "frage")) {
            if (!wer.amAuto) return new Antwort(403, fehler("nur_am_auto"));
            if (!wer.imStand) return new Antwort(409, fehler("nicht_waehrend_der_fahrt"));
            boolean ja = req.optBoolean("ja", false);
            boolean ok = fv.frageAntwort(ja, jetzt);
            BefehlsLog.fernvoll(ja ? "schalter_an" : "frage_spaeter", null, null);
            JSONObject r = new JSONObject().put("ok", true).put("schalter", fv.schalter());
            if (!ok) r.put("grund", "nicht_gespeichert");
            return new Antwort(200, r);
        }
        if (p.equals(PRAEFIX + "schalter")) {
            boolean an = req.optBoolean("an", false);
            // Einschalten nur am Auto oder mit Zugangscode – nie aus der Ferne über Web-Sitzung oder Vollzugriff
            if (an && !wer.vollerLogin) return new Antwort(403, fehler("nur_auto_oder_zugangscode"));
            if (!an && !wer.verwaltet()) return new Antwort(403, fehler("nur_auto_oder_pin"));
            boolean ok = fv.schalterSetzen(an, jetzt);
            BefehlsLog.fernvoll(an ? "schalter_an" : "schalter_aus", null, null);
            JSONObject r = new JSONObject().put("ok", true).put("schalter", an);
            if (!ok) r.put("grund", "nicht_gespeichert");
            return new Antwort(200, r);
        }
        if (p.equals(PRAEFIX + "widerrufen")) {
            if (!wer.verwaltet()) return new Antwort(403, fehler("nur_auto_oder_pin"));
            if (req.optBoolean("alle", false)) {
                int n = fv.alleWiderrufen(jetzt);
                BefehlsLog.fernvoll("alle_widerrufen", null, null);
                return new Antwort(200, new JSONObject().put("ok", true).put("anzahl", n));
            }
            String sid = req.optString("sid", "");
            FernVollzugriff.Sitzung s = fv.sitzung(sid);
            if (s == null || !fv.widerrufen(sid, jetzt)) return new Antwort(404, fehler("unbekannt"));
            BefehlsLog.fernvoll("widerrufen", s.weg, sid);
            return new Antwort(200, new JSONObject().put("ok", true));
        }
        if (p.equals(PRAEFIX + "abmelden")) {
            if (!wer.fernvoll || wer.sid == null) return new Antwort(400, fehler("kein_vollzugriff"));
            FernVollzugriff.Sitzung s = fv.sitzung(wer.sid);
            fv.widerrufen(wer.sid, jetzt);
            BefehlsLog.fernvoll("abgemeldet", s == null ? null : s.weg, wer.sid);
            Antwort a = new Antwort(200, new JSONObject().put("ok", true));
            a.cookieLoeschen = true;
            return a;
        }
        return null;
    }

    /**
     * Telegram {@code /vollzugriff} (IPC {@code FERNVOLL} vom Bot; der Bot leitet nur den Besitzer-Chat weiter).
     * {@code status} zeigt Schalter und Sitzungen, {@code beenden} beendet alle Sitzungen (Schalter bleibt),
     * {@code aus} schaltet den Schalter AUS und beendet damit alles. <b>Einschalten geht hier nie.</b>
     */
    public static JSONObject telegram(String aktion, FernVollzugriff fv, Kopplungen kk, long jetzt) throws Exception {
        JSONObject r = new JSONObject();
        int beendet = 0;
        if ("aus".equals(aktion)) {
            beendet = fv.liste(jetzt).size();
            if (!fv.schalterSetzen(false, jetzt)) r.put("grund", "nicht_gespeichert");
            BefehlsLog.fernvoll("schalter_aus", FernVollzugriff.WEG_TELEGRAM, null);
        } else if ("beenden".equals(aktion)) {
            beendet = fv.alleWiderrufen(jetzt);
            BefehlsLog.fernvoll("alle_widerrufen", FernVollzugriff.WEG_TELEGRAM, null);
        } else {
            aktion = "status";
        }
        JSONArray l = new JSONArray();
        for (FernVollzugriff.Sitzung s : fv.liste(jetzt)) {
            l.put(new JSONObject().put("weg", s.weg).put("name", kk == null ? "" : kk.anzeigeName(s.kid))
                    .put("seit", s.seit).put("zuletzt", s.zuletzt()));
        }
        return r.put("success", true).put("aktion", aktion).put("schalter", fv.schalter()).put("beendet", beendet)
                .put("sitzungen", l);
    }

    private static JSONObject fehler(String grund) throws Exception {
        return new JSONObject().put("ok", false).put("grund", grund);
    }
}
