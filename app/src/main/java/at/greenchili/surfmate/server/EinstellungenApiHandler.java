package at.greenchili.surfmate.server;

import at.greenchili.surfmate.auth.AuthManager;
import at.greenchili.surfmate.auth.Kopplungen;
import at.greenchili.surfmate.auth.PairingCodes;
import at.greenchili.surfmate.config.UnifiedConfigManager;
import at.greenchili.surfmate.einstellungen.AkkuChemie;
import at.greenchili.surfmate.einstellungen.Einstellungen;
import at.greenchili.surfmate.einstellungen.Feld;
import at.greenchili.surfmate.einstellungen.Katalog;
import at.greenchili.surfmate.einstellungen.Laenderprofil;
import at.greenchili.surfmate.storage.Aufbewahrung;

import org.json.JSONObject;

import java.io.File;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.SecureRandom;
import java.util.List;
import java.util.Map;

/**
 * Einstellungs-Schema (Vertrag EINSTELLUNGEN_SCHEMA.md v1.1) plus Kopplung und Planer-Kennung:
 * <ul>
 *   <li>{@code GET /api/einstellungen/schema?sprache=de}</li>
 *   <li>{@code GET /api/einstellungen}, {@code PUT /api/einstellungen}</li>
 *   <li>{@code POST /api/kopplung/code} – Kopplungs-Code erzeugen (nur lokal, ExternGuard)</li>
 *   <li>{@code GET /api/kopplungen}, {@code POST /api/kopplung/widerrufen {id}} – gekoppelte Geräte
 *       (nur mit Login oder lokal; ExternGuard sperrt beide für Kopplungs-JWTs)</li>
 *   <li>{@code POST /api/sitzung/erneuern} – frischer JWT (30 Tage), gleiche Kopplungs-id</li>
 *   <li>{@code GET/POST /api/aufnahmen/behalten}, {@code POST /api/aufnahmen/freigeben {datei}} –
 *       Aufbewahrung (72 h, Behalten bis keepDays, danach Rückfrage)</li>
 *   <li>{@code GET /api/planer/identitaet} – feste Zufallskennung {@code planner.autoId}, nie die VIN</li>
 * </ul>
 * Zugriff: nur nach AuthMiddleware (Login oder Kopplungs-JWT).
 */
public final class EinstellungenApiHandler {

    private static final SecureRandom RANDOM = new SecureRandom();

    private EinstellungenApiHandler() {}

    public static boolean handle(String method, String path, String body, OutputStream out) throws Exception {
        String pathOnly = path.contains("?") ? path.substring(0, path.indexOf('?')) : path;
        String query = path.contains("?") ? path.substring(path.indexOf('?') + 1) : "";
        if (pathOnly.equals("/api/einstellungen/schema") && method.equals("GET")) {
            String lang = sprache(query);
            JSONObject root = UnifiedConfigManager.loadConfig();
            Katalog.Kontext k = kontext(root);
            List<Feld> felder = Katalog.felder(k);
            JSONObject res = Messages.withLocale(lang, () -> {
                try {
                    return Einstellungen.schema(felder, root, k, texte(lang));
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            HttpResponse.sendJson(out, res.toString());
            return true;
        }
        // 0.1.38.7: drei Werte für das Auto-Display (Darstellung, Startansicht, Hell/Dunkel), kurz genug zum Abfragen im Takt
        if (pathOnly.equals("/api/einstellungen/anzeige") && method.equals("GET")) {
            JSONObject stand = anzeigeStand(UnifiedConfigManager.loadConfig());
            // 0.1.43.7 (Paket E): Kennung der ausgelieferten Web-Dateien; ändert sie sich (neuer Kern), prüft die Seite einmal
            try { stand.put("webStand", WebStand.kennung()); } catch (Throwable ignored) { }
            HttpResponse.sendJson(out, stand.toString());
            return true;
        }
        if (pathOnly.equals("/api/einstellungen") && method.equals("GET")) {
            JSONObject root = UnifiedConfigManager.loadConfig();
            Katalog.Kontext k = kontext(root);
            HttpResponse.sendJson(out, Einstellungen.werte(Katalog.felder(k), root, k).toString());
            return true;
        }
        if (pathOnly.equals("/api/einstellungen") && (method.equals("PUT") || method.equals("POST"))) {
            JSONObject req;
            try {
                req = new JSONObject(body == null || body.isEmpty() ? "{}" : body);
            } catch (Exception e) {
                HttpResponse.sendJson(out, 400, "{\"ok\":false,\"grund\":\"json\"}");
                return true;
            }
            JSONObject root = UnifiedConfigManager.forceReload();
            Katalog.Kontext k = kontext(root);
            // 0.1.20 Web-Sitzung der Handy-App (Stufe B): Geheimnisse und Updates nur am Auto oder mit PIN
            java.util.List<String> gesperrt = AuthMiddleware.isHandyWebRequest()
                    ? WebHandyGuard.gesperrteFelder(Katalog.felder(k), req, AuthMiddleware.isHauptHandyWeb()) : java.util.Collections.<String>emptyList();
            // 0.1.38.8 Besitzer-Handy: Besitzer auch nurLesendExtern (nie Feld.nieExtern), andere Kopplungen nur mit
            // Recht „einstellungen“ oder Bestandsschutz
            Einstellungen.Stufe stufe = BesitzerMeldung.stufe(AuthMiddleware.isExternRequest(),
                    AuthMiddleware.requestKopplungsId(), AuthMiddleware.isHandyWebRequest(),
                    AuthMiddleware.requestWebKopplungsId(), Kopplungen.get());
            Einstellungen.Ergebnis e = Einstellungen.aendern(Katalog.felder(k), root, k, req,
                    stufe, EinstellungenApiHandler::schreibe, System.currentTimeMillis());
            JSONObject res = new JSONObject();
            res.put("ok", e.ok());
            res.put("etag", e.etag);
            if (e.status == 409) {
                res.put("grund", e.grund);
                HttpResponse.sendJson(out, 409, res.toString());
                return true;
            }
            res.put("gespeichert", e.gespeichert);
            for (String g : gesperrt) e.fehler.put(g, "nurAutoOderPin");
            res.put("fehler", e.fehler);
            nachwirkungen(e);
            // 0.1.38.8: jede Änderung über eine Kopplung oder Web-Sitzung → Meldung an den Besitzer (Titel, nie Werte)
            if (stufe != Einstellungen.Stufe.LOGIN) {
                BesitzerMeldung.einstellungen(Katalog.felder(k), e.gespeichert, AuthMiddleware.isExternRequest()
                        ? AuthMiddleware.requestKopplungsId() : AuthMiddleware.requestWebKopplungsId());
            }
            HttpResponse.sendJson(out, res.toString());
            return true;
        }
        if (pathOnly.equals("/api/kopplung/code") && method.equals("POST")) {
            long now = System.currentTimeMillis();
            String code = PairingCodes.create(now);
            JSONObject res = new JSONObject();
            res.put("code", code);
            res.put("gueltigBis", now + PairingCodes.TTL_MS);
            // 0.1.24 Erstkopplung über die Brücke: Einmal-Zugang zum Code (nur im QR hinter „#“, BRUECKE_VERTRAG §2.3)
            // 0.1.38.3: ehrlich sagen, ob der QR-Code unterwegs geht (brueckeEin, brueckeEinmalGrund aus|kein_internet)
            boolean brueckeEin = false;
            String grund = "aus";
            try {
                at.greenchili.surfmate.bruecke.Bruecke b = at.greenchili.surfmate.bruecke.Bruecke.get();
                brueckeEin = b.ein();
                if (brueckeEin) {
                    String einmal = b.einmalAnlegen(now + PairingCodes.TTL_MS);
                    if (einmal != null) res.put("brueckeEinmal", einmal);
                    grund = einmalGrund(true, einmal != null);
                }
            } catch (Throwable t) {
                grund = brueckeEin ? "kein_internet" : "aus";
            }
            res.put("brueckeEin", brueckeEin);
            res.put("brueckeEinmalGrund", grund == null ? JSONObject.NULL : grund);
            HttpResponse.sendJson(out, res.toString());
            return true;
        }
        if (pathOnly.equals("/api/kopplungen") && method.equals("GET")) {
            if (AuthMiddleware.isExternRequest()) return verboten(out);   // doppelt zu ExternGuard
            JSONObject res = new JSONObject();
            res.put("geraete", Kopplungen.get().alle(System.currentTimeMillis()));
            res.put("gueltigOhneNutzungTage", Kopplungen.GUELTIG_OHNE_NUTZUNG_MS / 86_400_000L);
            HttpResponse.sendJson(out, res.toString());
            return true;
        }
        // 0.1.43.57 Meldeabstand je Handy: nur direkt am Autobildschirm
        if (pathOnly.equals(MeldeabstandApiHandler.AUTO)) {
            MeldeabstandApiHandler.auto(method, body, out);
            return true;
        }
        // Kopplung per Anfrage: offene Anfragen + Erlauben/Ablehnen, nur Login/lokal (nie Kopplungs-JWT).
        if (pathOnly.equals("/api/kopplung/anfragen") && method.equals("GET")) {
            if (AuthMiddleware.isExternRequest()) return verboten(out);
            JSONObject res = new JSONObject();
            res.put("anfragen", at.greenchili.surfmate.auth.KopplungsAnfragen.get().offeneListe(System.currentTimeMillis()));
            HttpResponse.sendJson(out, res.toString());
            return true;
        }
        if (pathOnly.startsWith("/api/kopplung/anfrage/") && method.equals("POST")
                && (pathOnly.endsWith("/erlauben") || pathOnly.endsWith("/ablehnen"))) {
            if (AuthMiddleware.isExternRequest()) return verboten(out);
            boolean erlauben = pathOnly.endsWith("/erlauben");
            String ref = pathOnly.substring("/api/kopplung/anfrage/".length(), pathOnly.lastIndexOf('/'));
            // 0.1.19: {"aufsperren":true} beim Erlauben einer Handy-Anfrage (nur Login/lokal, wie /api/kopplung/rechte)
            boolean aufsperren = false, wallbox = false, update = false;
            try {
                JSONObject b = new JSONObject(body == null || body.isEmpty() ? "{}" : body);
                aufsperren = erlauben && b.optBoolean("aufsperren", false);
                wallbox = erlauben && b.optBoolean("wallbox", false);   // 0.1.25 Recht „wallbox“ gleich beim Koppeln
                // 0.1.26.1 Recht „update“: nur Panoptes-Web mit Häkchen und Rückfrage (0.1.32.1), Display und Telegram nie
                update = erlauben && b.optBoolean("update", false);
            } catch (Exception ignored) {
            }
            // 0.1.38.8 Nachzug: Aufsperren/Wallbox gleich beim Erlauben nur direkt am Autobildschirm (nie Login aus der Ferne)
            if ((aufsperren || wallbox) && !AuthMiddleware.isDirektAmAuto()) {
                BefehlsLog.grund("recht_nur_display");
                HttpResponse.sendJson(out, 400, new JSONObject().put("ok", false).put("grund", "recht_nur_display").toString());
                return true;
            }
            // 0.1.32.1: Zusatzrechte sichtbar im Log, damit eine Vergabe nachvollziehbar bleibt
            if (aufsperren || wallbox || update) {
                at.greenchili.surfmate.logging.DaemonLogger.getInstance("Kopplung").info("Erlauben mit Zusatzrechten:"
                        + (aufsperren ? " aufsperren" : "") + (wallbox ? " wallbox" : "") + (update ? " update" : ""));
            }
            at.greenchili.surfmate.auth.KopplungsAnfragen.Entscheid e =
                    at.greenchili.surfmate.auth.KopplungsAnfragen.get().entscheiden(ref, erlauben, aufsperren, wallbox, update,
                            System.currentTimeMillis());
            JSONObject res = new JSONObject();
            res.put("ok", e == at.greenchili.surfmate.auth.KopplungsAnfragen.Entscheid.OK);
            int code = 200;
            switch (e) {
                case OK: res.put("status", erlauben ? "erlaubt" : "abgelehnt"); break;
                case UNBEKANNT: res.put("grund", "unbekannt"); code = 404; break;
                case SCHON_ENTSCHIEDEN: res.put("grund", "schon_entschieden"); code = 409; break;
                default: res.put("grund", "abgelaufen"); code = 410; break;
            }
            HttpResponse.sendJson(out, code, res.toString());
            return true;
        }
        // 0.1.38.8 Telegram /kopplungen (verlorenes Handy): Liste mit Einmal-Griffen statt Kopplungs-ids, nur Login/lokal
        // 0.1.38.9 einmalige Frage „Welches Gerät ist dein Handy?“ – nur am Display bzw. mit Login, nie Kopplungen
        if (pathOnly.equals("/api/kopplung/besitzer-frage")) {
            if (AuthMiddleware.isExternRequest() || AuthMiddleware.isHandyWebRequest()) return verboten(out);
            if (method.equals("GET")) {
                HttpResponse.sendJson(out, Kopplungen.get().besitzerFrage().toString());
                return true;
            }
            if (method.equals("POST")) {
                JSONObject req;
                try {
                    req = new JSONObject(body == null || body.isEmpty() ? "{}" : body);
                } catch (Exception e) {
                    req = new JSONObject();
                }
                String id = req.isNull("id") ? null : req.optString("id", null);
                int r = Kopplungen.get().besitzerFrageBeantworten(id, req.optBoolean("keins", false));
                HttpResponse.sendJson(out, r == Kopplungen.FRAGE_OK ? 200 : r == Kopplungen.FRAGE_UNBEKANNT ? 404 : 500,
                        new JSONObject().put("ok", r == Kopplungen.FRAGE_OK).toString());
                return true;
            }
        }
        if (pathOnly.equals("/api/kopplung/telegram-liste") && method.equals("GET")) {
            if (AuthMiddleware.isExternRequest() || AuthMiddleware.isHandyWebRequest()) return verboten(out);
            long jetzt = System.currentTimeMillis();
            org.json.JSONArray a = new org.json.JSONArray();
            org.json.JSONArray alle = Kopplungen.get().alle(jetzt);
            for (int i = 0; i < alle.length(); i++) {
                JSONObject g = alle.getJSONObject(i);
                a.put(new JSONObject().put("name", Kopplungen.get().anzeigeName(g.optString("id")))
                        .put("art", g.optString("art", "")).put("besitzer", Kopplungen.get().istBesitzer(g.optString("id")))
                        .put("zuletzt", g.optLong("zuletzt"))
                        .put("ref", at.greenchili.surfmate.auth.NeueKopplungMeldung.griffFuerListe(g.optString("id"), jetzt)));
            }
            HttpResponse.sendJson(out, new JSONObject().put("ok", true).put("geraete", a).toString());
            return true;
        }
        // 0.1.25 Telegram [Entfernen] an „Neues Gerät verbunden“: Einmal-Griff (24 h) statt Kopplungs-id, nur Login
        if (pathOnly.startsWith("/api/kopplung/entfernen/") && method.equals("POST")) {
            if (AuthMiddleware.isExternRequest()) return verboten(out);
            String kid = at.greenchili.surfmate.auth.NeueKopplungMeldung.einloesen(
                    pathOnly.substring("/api/kopplung/entfernen/".length()), System.currentTimeMillis());
            JSONObject res = new JSONObject();
            if (kid == null) {
                res.put("ok", false).put("grund", "abgelaufen");
                HttpResponse.sendJson(out, 410, res.toString());
                return true;
            }
            int r = Kopplungen.get().widerrufen(kid);
            res.put("ok", r == Kopplungen.WIDERRUFEN || r == Kopplungen.UNBEKANNT);   // schon weg = Ziel erreicht
            HttpResponse.sendJson(out, r == Kopplungen.WIDERRUFEN || r == Kopplungen.UNBEKANNT ? 200 : 500, res.toString());
            return true;
        }
        if (pathOnly.equals("/api/kopplung/widerrufen") && method.equals("POST")) {
            if (AuthMiddleware.isExternRequest()) return verboten(out);
            String id = "";
            try {
                id = new JSONObject(body == null || body.isEmpty() ? "{}" : body).optString("id", "");
            } catch (Exception ignored) {
            }
            int r = Kopplungen.get().widerrufen(id);
            JSONObject res = new JSONObject();
            res.put("ok", r == Kopplungen.WIDERRUFEN);
            if (r == Kopplungen.UNBEKANNT) res.put("grund", "unbekannt");
            if (r == Kopplungen.NUR_IM_SPEICHER) res.put("grund", "nicht_gespeichert");   // wirkt bis Neustart
            HttpResponse.sendJson(out, r == Kopplungen.UNBEKANNT ? 404 : r == Kopplungen.WIDERRUFEN ? 200 : 500,
                    res.toString());
            return true;
        }
        // 0.1.18 Handy-Vertrag §1/§2: Rechte einer Handy-Kopplung bzw. Geräteschlüssel – NUR mit Login (Panoptes-Web),
        // nie von einem gekoppelten Gerät (auch nicht vom Handy selbst).
        if (pathOnly.equals("/api/kopplung/rechte") && method.equals("POST")) {
            if (AuthMiddleware.isExternRequest()) return verboten(out);
            JSONObject req;
            try {
                req = new JSONObject(body == null || body.isEmpty() ? "{}" : body);
            } catch (Exception e) {
                req = new JSONObject();
            }
            java.util.List<String> rechte = new java.util.ArrayList<>();
            org.json.JSONArray a = req.optJSONArray("rechte");
            for (int i = 0; a != null && i < a.length(); i++) rechte.add(a.optString(i));
            // 0.1.38.8 Nachzug: Fahrzeug-Aktionen/geraete_steuern neu vergeben nur direkt am Autobildschirm, nie mit einem
            // Login aus der Ferne (Brücke, Tailscale). Entziehen geht immer.
            if (!AuthMiddleware.isDirektAmAuto()
                    && !Kopplungen.get().neueDisplayRechte(req.optString("id", ""), rechte).isEmpty()) {
                BefehlsLog.grund("recht_nur_display");
                HttpResponse.sendJson(out, 400, new JSONObject().put("ok", false).put("grund", "recht_nur_display").toString());
                return true;
            }
            boolean ok = Kopplungen.get().rechteSetzen(req.optString("id", ""), rechte);
            HttpResponse.sendJson(out, ok ? 200 : 404, new JSONObject().put("ok", ok).toString());
            return true;
        }
        // 0.1.39 Besitzer-Signatur: später gemeldeten Schlüssel für Besitzer-Aktionen bestätigen – nur Display/Login
        if (pathOnly.equals("/api/kopplung/schluessel-besitzer") && method.equals("POST")) {
            if (AuthMiddleware.isExternRequest() || AuthMiddleware.isHandyWebRequest()) return verboten(out);
            String id = "", fp = "";
            try {
                JSONObject b = new JSONObject(body == null || body.isEmpty() ? "{}" : body);
                id = b.optString("id", "");
                fp = b.optString("fingerabdruck", "");
            } catch (Exception ignored) {
            }
            boolean ok = Kopplungen.get().schluesselBesitzerBestaetigen(id, fp);
            HttpResponse.sendJson(out, ok ? 200 : 409, new JSONObject().put("ok", ok).toString());
            return true;
        }
        if (pathOnly.equals("/api/kopplung/schluessel-loeschen") && method.equals("POST")) {
            if (AuthMiddleware.isExternRequest()) return verboten(out);
            String id = "";
            try {
                id = new JSONObject(body == null || body.isEmpty() ? "{}" : body).optString("id", "");
            } catch (Exception ignored) {
            }
            boolean ok = Kopplungen.get().schluesselLoeschen(id);
            HttpResponse.sendJson(out, ok ? 200 : 404, new JSONObject().put("ok", ok).toString());
            return true;
        }
        // 0.1.33 Web-Aufsperren: Einrichten, Bestätigen und Zurücknehmen nur direkt am Autobildschirm; fürs Haupt-Handy auch aus einer Vollzugriff-Sitzung
        if (pathOnly.startsWith("/api/kopplung/passkey/") && method.equals("POST")) {
            JSONObject req;
            try {
                req = new JSONObject(body == null || body.isEmpty() ? "{}" : body);
            } catch (Exception e) {
                req = new JSONObject();
            }
            String id = req.optString("id", "");
            if (!passkeyErlaubt(AuthMiddleware.isDirektAmAuto(), AuthMiddleware.isFernVollRequest(), Kopplungen.get().istHauptHandy(id))) {
                HttpResponse.sendJson(out, 403, HandyApiHandler.fehler("nur_am_auto").toString());
                return true;
            }
            JSONObject r;
            switch (pathOnly) {
                case "/api/kopplung/passkey/oeffnen":
                    r = HandyApiHandler.passkeyOeffnen(id);
                    break;
                case "/api/kopplung/passkey/bestaetigen":
                    r = HandyApiHandler.passkeyBestaetigen(id, req.optBoolean("stimmt", false));
                    if (r.optBoolean("ok") && req.optBoolean("stimmt", false) && !AuthMiddleware.isDirektAmAuto()) {
                        BesitzerMeldung.melde(Messages.text("besitzer.schluessel_fern",
                                "Face ID/Fingerabdruck für {0} wurde über den Vollzugriff freigegeben. Warst du das nicht? Dann das Gerät mit /kopplungen entfernen.",
                                Kopplungen.get().anzeigeName(id)));
                    }
                    break;
                case "/api/kopplung/passkey/zuruecknehmen":
                    r = HandyApiHandler.passkeyZuruecknehmen(id);
                    break;
                default:
                    r = HandyApiHandler.fehler("unbekannt");
            }
            HttpResponse.sendJson(out, r.toString());
            return true;
        }
        // 0.1.38.10: Was darf diese Sitzung an Fahrzeug-Wegen? Login → {web:false}; Web-Sitzung → Rechte der Kopplung und
        // die gesperrten Pfade (WebSitzungRechte). Nur zum Ausblenden; der Kern prüft jede Anfrage selbst.
        if (pathOnly.equals("/api/sitzung/rechte") && method.equals("GET")) {
            HttpResponse.sendJson(out, WebSitzungRechte.stand(AuthMiddleware.isHandyWebRequest(),
                    AuthMiddleware.requestWebKopplungsId(), Kopplungen.get()).toString());
            return true;
        }
        // Gekoppeltes Gerät meldet sich selbst ab (z. B. HA-Integration wird entfernt): widerruft nur die
        // eigene Kopplung (kid aus dem JWT); Alfreds Login und andere Kopplungen bleiben unberührt.
        if (pathOnly.equals("/api/sitzung/abmelden") && method.equals("POST")) {
            String kid = AuthMiddleware.requestKopplungsId();
            JSONObject res = new JSONObject();
            if (kid == null) {
                res.put("ok", false);
                res.put("grund", "keine_kopplung");
                HttpResponse.sendJson(out, 400, res.toString());
                return true;
            }
            int r = Kopplungen.get().widerrufen(kid);
            res.put("ok", r != Kopplungen.UNBEKANNT);
            if (r == Kopplungen.NUR_IM_SPEICHER) res.put("grund", "nicht_gespeichert");
            HttpResponse.sendJson(out, r == Kopplungen.UNBEKANNT ? 404 : 200, res.toString());
            return true;
        }
        if (pathOnly.equals("/api/sitzung/erneuern") && method.equals("POST")) {
            // Gleitende Laufzeit: Kopplung bleibt dieselbe (gleiche id), nur exp wird neu gesetzt.
            // 07.12.2026: Jede Sitzung bekommt nur ihresgleichen zurück. Vorher stellte dieser Weg einer Web-Sitzung
            // (handyweb: Telegram, Handy-App, PC) einen JWT OHNE scope aus = voller Login für 30 Tage.
            String jwt;
            long laufzeit;
            if (AuthMiddleware.isExternRequest()) {
                jwt = AuthManager.generateJwt(PairingCodes.SCOPE, AuthMiddleware.requestKopplungsId());
                laufzeit = AuthManager.JWT_EXPIRY_SECONDS;
            } else if (AuthMiddleware.isHandyWebRequest()) {
                String kid = AuthMiddleware.requestWebKopplungsId();
                laufzeit = Kopplungen.ART_WEB.equals(Kopplungen.get().art(kid)) ? AuthApiHandler.TELEGRAM_SITZUNG_S
                        : at.greenchili.surfmate.auth.WebSitzung.GUELTIG_JWT_S;
                jwt = AuthManager.generateJwt(at.greenchili.surfmate.auth.WebSitzung.SCOPE, kid, laufzeit);
            } else if (AuthMiddleware.isFernVollRequest()) {
                laufzeit = at.greenchili.surfmate.auth.FernVollzugriff.JWT_S;
                jwt = AuthManager.generateJwt(at.greenchili.surfmate.auth.FernVollzugriff.SCOPE,
                        AuthMiddleware.requestFernVollKopplungsId(), laufzeit, AuthMiddleware.requestFernVollSid());
            } else {
                jwt = AuthManager.generateJwt();
                laufzeit = AuthManager.JWT_EXPIRY_SECONDS;
            }
            JSONObject res = new JSONObject();
            res.put("success", jwt != null);
            if (jwt != null) {
                res.put("jwt", jwt);
                res.put("expiresIn", laufzeit);
            }
            HttpResponse.sendJson(out, jwt != null ? 200 : 500, res.toString());
            return true;
        }
        if (pathOnly.equals("/api/aufnahmen/behalten") && method.equals("GET")) {
            JSONObject root = UnifiedConfigManager.loadConfig();
            JSONObject res = new JSONObject();
            res.put("behalten", Aufbewahrung.liste(root, System.currentTimeMillis()));
            res.put("stunden", Aufbewahrung.maxAlterMs(root) / 3_600_000L);
            res.put("tage", Aufbewahrung.behaltenTage(root));
            // 0.1.43.19: Ereignis-Clips werden nach so vielen Tagen gelöscht (außer behalten)
            res.put("ereignisTage", at.greenchili.surfmate.recording.EreignisClip.LOESCHEN_TAGE);
            HttpResponse.sendJson(out, res.toString());
            return true;
        }
        if ((pathOnly.equals("/api/aufnahmen/behalten") || pathOnly.equals("/api/aufnahmen/freigeben"))
                && method.equals("POST")) {
            String datei = "";
            try {
                datei = new JSONObject(body == null || body.isEmpty() ? "{}" : body).optString("datei", "");
            } catch (Exception ignored) {
            }
            String stamm = Aufbewahrung.stamm(datei);
            JSONObject res = new JSONObject();
            if (!Aufbewahrung.gueltigerStamm(stamm)) {
                res.put("ok", false);
                res.put("grund", "datei");
                HttpResponse.sendJson(out, 400, res.toString());
                return true;
            }
            boolean ok = pathOnly.endsWith("/behalten")
                    ? Aufbewahrung.behalten(stamm, System.currentTimeMillis())
                    : Aufbewahrung.freigeben(stamm);
            // Ereignis-Clip: behalten beantwortet auch die offene „Behalten?“-Frage.
            if (ok && pathOnly.endsWith("/behalten")) {
                at.greenchili.surfmate.recording.EreignisClip.frageErledigt(stamm);
            }
            res.put("ok", ok);
            res.put("datei", stamm);
            if (!ok) res.put("grund", "nicht_gespeichert");
            HttpResponse.sendJson(out, ok ? 200 : 500, res.toString());
            return true;
        }
        // Ereignis-Clip (0.1.27): offene „Behalten?“-Fragen fürs Display und den Wächter.
        if (pathOnly.equals("/api/ereignisse/offen") && method.equals("GET")) {
            JSONObject root = UnifiedConfigManager.loadConfig();
            JSONObject res = new JSONObject();
            res.put("offen", at.greenchili.surfmate.recording.EreignisClip.offen(root));
            res.put("stunden", Aufbewahrung.maxAlterMs(root) / 3_600_000L);
            res.put("tage", Aufbewahrung.behaltenTage(root));
            HttpResponse.sendJson(out, res.toString());
            return true;
        }
        if (pathOnly.equals("/api/ereignisse/erledigt") && method.equals("POST")) {
            String datei = "";
            try {
                datei = new JSONObject(body == null || body.isEmpty() ? "{}" : body).optString("datei", "");
            } catch (Exception ignored) {
            }
            String stamm = Aufbewahrung.stamm(datei);
            JSONObject res = new JSONObject();
            boolean ok = Aufbewahrung.gueltigerStamm(stamm)
                    && at.greenchili.surfmate.recording.EreignisClip.frageErledigt(stamm);
            res.put("ok", ok);
            HttpResponse.sendJson(out, ok ? 200 : 400, res.toString());
            return true;
        }
        // Mit Routenplaner-Konto verbinden (Geräte-Fluss, Planer-Vertrag §6): nur Login/lokal.
        if (pathOnly.equals("/api/planer/verbinden") && method.equals("POST")) {
            if (AuthMiddleware.isExternRequest()) return nurAmAuto(out);
            String geraet = "";
            JSONObject anfrage = null;
            try {
                anfrage = new JSONObject(body == null || body.isEmpty() ? "{}" : body);
                geraet = anfrage.optString("geraet", "");
            } catch (Exception ignored) {
            }
            // 0.1.43.40 Autowerte (Vertrag §3.1): Satz mit Schalter auf der Koppel-Seite, vor dem Bestätigen gewählt
            if (anfrage != null && anfrage.opt("autowerte") instanceof Boolean) {
                at.greenchili.surfmate.planer.AutowerteWahl.waehlen(anfrage.getBoolean("autowerte"));
            }
            JSONObject res = at.greenchili.surfmate.planer.PlanerVerbindung.get()
                    .starten(geraet.isEmpty() ? "Panoptes" : geraet, System.currentTimeMillis());
            int code = res.optBoolean("ok") ? 200 : res.optInt("http", 502);
            res.remove("http");
            HttpResponse.sendJson(out, code, res.toString());
            return true;
        }
        if (pathOnly.equals("/api/planer/verbindung") && method.equals("GET")) {
            if (AuthMiddleware.isExternRequest()) return verboten(out);
            JSONObject st = at.greenchili.surfmate.planer.PlanerVerbindung.get().status(System.currentTimeMillis());
            // Diagnose (0.1.9): läuft das Fahrtenbuch-Postfach? letzte Abfrage, HTTP-Status, an/aus, Grund
            st.put("fahrtenbuchPostfach", at.greenchili.surfmate.fahrtenbuch.FahrtenbuchPostfach.status());
            // 0.1.43.40 Autowerte: Einwilligung (Satz/Hinweis-Karte) und Stand des Versands, nie Fahrten
            st.put("autowerte", at.greenchili.surfmate.planer.AutowerteWahl.stand("verbunden".equals(st.optString("status"))));
            // 0.1.43.41 Versandstatus: was zuletzt ans Konto ging (Zeit, HTTP-Code, Feldnamen), nie Werte oder Orte
            st.put("versand", at.greenchili.surfmate.planer.AutowerteWahl.versand());
            HttpResponse.sendJson(out, st.toString());
            return true;
        }
        // 0.1.43.40 Autowerte: Hinweis-Karte für schon gekoppelte Autos – {"an": true|false}; nur Login/lokal.
        if (pathOnly.equals("/api/planer/autowerte") && method.equals("POST")) {
            if (AuthMiddleware.isExternRequest()) return nurAmAuto(out);
            Object an = null;
            try {
                an = new JSONObject(body == null || body.isEmpty() ? "{}" : body).opt("an");
            } catch (Exception ignored) {
            }
            if (!(an instanceof Boolean)) {
                HttpResponse.sendJson(out, 400, new JSONObject().put("ok", false).put("grund", "an_fehlt").toString());
                return true;
            }
            boolean ok = at.greenchili.surfmate.planer.AutowerteWahl.waehlen((Boolean) an);
            HttpResponse.sendJson(out, ok ? 200 : 500, new JSONObject().put("ok", ok).put("an", an).toString());
            return true;
        }
        if (pathOnly.equals("/api/planer/trennen") && method.equals("POST")) {
            if (AuthMiddleware.isExternRequest()) return verboten(out);
            JSONObject res = at.greenchili.surfmate.planer.PlanerVerbindung.get().trennen();
            HttpResponse.sendJson(out, res.optBoolean("ok") ? 200 : 500, res.toString());
            return true;
        }
        // Blitzer-Testschalter (nur Besitzer: Login/lokal, nie Kopplungs-JWT, nicht im Schema).
        if (pathOnly.equals("/api/test/blitzer") && method.equals("GET")) {
            if (AuthMiddleware.isExternRequest()) return verboten(out);
            HttpResponse.sendJson(out, at.greenchili.surfmate.blitzer.BlitzerDienst.testStatus(System.currentTimeMillis()).toString());
            return true;
        }
        if (pathOnly.equals("/api/test/blitzer") && (method.equals("PUT") || method.equals("POST"))) {
            if (AuthMiddleware.isExternRequest()) return verboten(out);
            boolean an = false;
            try {
                an = new JSONObject(body == null || body.isEmpty() ? "{}" : body).optBoolean("an", false);
            } catch (Exception ignored) {
            }
            long now = System.currentTimeMillis();
            boolean ok = at.greenchili.surfmate.blitzer.BlitzerDienst.testSetzen(an, now);
            JSONObject res = at.greenchili.surfmate.blitzer.BlitzerDienst.testStatus(now);
            res.put("ok", ok);
            HttpResponse.sendJson(out, ok ? 200 : 500, res.toString());
            return true;
        }
        if (pathOnly.equals("/api/planer/identitaet") && method.equals("GET")) {
            String id = autoId();
            JSONObject res = new JSONObject();
            if (id == null) {
                res.put("success", false);
                HttpResponse.sendJson(out, 500, res.toString());
            } else {
                res.put("success", true);
                res.put("autoId", id);
                HttpResponse.sendJson(out, res.toString());
            }
            return true;
        }
        return false;
    }

    /** 0.1.43.41: Planer-Einwilligung von außen – weiter 403, aber mit Grund und Satz (nie still scheitern). */
    private static boolean nurAmAuto(OutputStream out) throws Exception {
        HttpResponse.sendJson(out, 403, at.greenchili.surfmate.planer.AutowerteWahl.nurAmAutoAntwort().toString());
        return true;
    }

    private static boolean verboten(OutputStream out) throws Exception {
        HttpResponse.sendJson(out, 403, "{\"ok\":false,\"grund\":\"nur_mit_login\"}");
        return true;
    }

    /**
     * Feste Zufallskennung dieser Installation (planner.autoId). Wird einmal erzeugt und gespeichert;
     * stabil über Neustarts, nie aus VIN oder Geräte-ID abgeleitet.
     */
    public static synchronized String autoId() {
        try {
            JSONObject p = UnifiedConfigManager.forceReload().optJSONObject("planner");
            String id = p == null ? "" : p.optString("autoId", "");
            if (gueltigeAutoId(id)) return id;
            String neu = neueAutoId();
            java.util.Map<String, Object> v = new java.util.HashMap<>();
            v.put("autoId", neu);
            if (!UnifiedConfigManager.updateValues("planner", v)) return null;
            JSONObject check = UnifiedConfigManager.forceReload().optJSONObject("planner");
            String gespeichert = check == null ? "" : check.optString("autoId", "");
            return neu.equals(gespeichert) ? neu : null;
        } catch (Exception e) {
            return null;
        }
    }

    static boolean gueltigeAutoId(String id) {
        return id != null && id.matches("^a-[0-9a-f]{16}$");
    }

    static String neueAutoId() {
        byte[] b = new byte[8];
        RANDOM.nextBytes(b);
        StringBuilder sb = new StringBuilder("a-");
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    /**
     * 0.1.43.62 (27.12.): Face ID/Fingerabdruck des Haupt-Handys auch aus einer Vollzugriff-Sitzung freigeben (der
     * Besitzer hat sie in Telegram bestätigt), nicht nur am Autobildschirm. Für jedes andere Handy weiter nur am Auto.
     */
    static boolean passkeyErlaubt(boolean amAuto, boolean fernvoll, boolean zielHaupt) {
        return amAuto || (fernvoll && zielHaupt);
    }

    /**
     * 0.1.43.62: eine Einstellung vom Haupt-Handy, signiert (prüft {@link BesitzerApiHandler}). Gleiche Prüfung und
     * Nachwirkung wie am Autobildschirm. {@code assistent.geraete}/{@code assistent.fensterKofferraum} sind kein Katalog-Feld.
     */
    static final java.util.Set<String> HAUPT_LADEPLAN = new java.util.HashSet<>(java.util.Arrays.asList(
            "freigabe", "ladepunkt", "vorklima", "akkuwarm"));

    /** Woher Updates kommen, Server-Adressen und Schlüssel: auch fürs Haupt-Handy nur am Auto (gleiche Liste in der App). */
    static final java.util.Set<String> HAUPT_NIE = new java.util.HashSet<>(java.util.Arrays.asList(
            "update.quelle", "update.repo", "update.token", "zaehlen.url", "ladekurve.url", "planner.memberToken"));

    static JSONObject vomHauptHandy(String key, Object wert, boolean feldBestaetigt, String kid) throws Exception {
        if (key.startsWith(AssistentSchalter.ABSCHNITT + ".")) {
            boolean geraete = key.equals("assistent.geraete");
            if (!geraete && !key.equals("assistent.fensterKofferraum")) return new JSONObject().put("ok", false).put("grund", "unbekannt").put("_status", 400);
            if (!(wert instanceof Boolean)) return new JSONObject().put("ok", false).put("grund", "werte").put("_status", 400);
            if (!AssistentSchalter.setzen(null, null, geraete ? null : (Boolean) wert, geraete ? (Boolean) wert : null)) {
                return new JSONObject().put("ok", false).put("grund", "speichern").put("_status", 500);
            }
            BesitzerMeldung.melde(Messages.text("besitzer.einstellung_geaendert", "Einstellung {0} geändert vom Gerät {1}.",
                    geraete ? Messages.text("besitzer.ki_geraete", "„KI darf auf meinen Geräten steuern“")
                            : Messages.text("besitzer.ki_fenster", "„Fenster und Kofferraum per Assistent“"),
                    Kopplungen.get().anzeigeName(kid)));
            return new JSONObject().put("ok", true);
        }
        if (key.startsWith("ladeplan.")) {
            // Freigabe, Ladepunkt, Klima und Akku-Heizen zur Abfahrt: sonst nur am Auto oder mit Login
            String was = key.substring("ladeplan.".length());
            if (!HAUPT_LADEPLAN.contains(was)) return new JSONObject().put("ok", false).put("grund", "unbekannt").put("_status", 400);
            String f = at.greenchili.surfmate.ladeplan.Ladeplan.dienst().aendere(new JSONObject().put(was, wert), false);
            if (f != null) return new JSONObject().put("ok", false).put("grund", "einstellung").put("fehler", new JSONObject().put(key, f)).put("_status", 400);
            BesitzerMeldung.melde(Messages.text("besitzer.einstellung_geaendert", "Einstellung {0} geändert vom Gerät {1}.",
                    Messages.text("besitzer.ladeplan", "„Ladeplan“"), Kopplungen.get().anzeigeName(kid)));
            return new JSONObject().put("ok", true);
        }
        if (HAUPT_NIE.contains(key)) return new JSONObject().put("ok", false).put("grund", "einstellung").put("fehler", new JSONObject().put(key, "nurAmAuto")).put("_status", 400);
        JSONObject root = UnifiedConfigManager.forceReload();
        Katalog.Kontext k = kontext(root);
        JSONObject req = new JSONObject().put("werte", new JSONObject().put(key, wert));
        if (feldBestaetigt) req.put("bestaetigt", new org.json.JSONArray().put(key));
        Einstellungen.Ergebnis e = Einstellungen.aendern(Katalog.felder(k), root, k, req,
                Einstellungen.Stufe.LOGIN, EinstellungenApiHandler::schreibe, System.currentTimeMillis());
        nachwirkungen(e);
        BesitzerMeldung.einstellungen(Katalog.felder(k), e.gespeichert, kid);
        JSONObject r = new JSONObject().put("ok", e.ok()).put("etag", e.etag);
        if (!e.ok()) r.put("grund", "einstellung").put("fehler", e.fehler).put("_status", 400);
        return r;
    }

    private static boolean schreibe(String abschnitt, Map<String, Object> werte) {
        try {
            return UnifiedConfigManager.updateValues(abschnitt, werte);
        } catch (Exception e) {
            return false;
        }
    }

    /** Nachwirkungen gespeicherter Werte (keine Befehle ans Auto). */
    private static void nachwirkungen(Einstellungen.Ergebnis e) {
        // 0.1.38.8 Wächter-Hauptschalter: dieselbe Wirkung wie Telegram /waechter (Zündung an → erst beim Parken)
        if (e.gespeichert.has("surveillance.surveillanceEnabled")) {
            try {
                SurveillanceApiHandler.waechterSetzen(e.gespeichert.optBoolean("surveillance.surveillanceEnabled", false),
                        new java.io.ByteArrayOutputStream());
            } catch (Throwable ignored) {
            }
        }
        // 0.1.43.51 „Nur Wächter“ sofort umsetzen (sonst spätestens nach 5 s, EreignisMonitor)
        if (e.gespeichert.has("recording." + at.greenchili.surfmate.recording.NurWaechter.SCHALTER)) {
            at.greenchili.surfmate.recording.RecordingModeManager rmm =
                    at.greenchili.surfmate.daemon.CameraDaemon.getRecordingModeManager();
            if (rmm != null) rmm.nurWaechterAbgleichen();
        }
        // 0.1.39 „Am PC anmelden“: sofort neu lesen; aus = alle PC-Kopplungen widerrufen (Zugang über die Brücke zu)
        if (e.gespeichert.has(at.greenchili.surfmate.auth.PcZugang.SCHALTER)
                || e.gespeichert.has(at.greenchili.surfmate.auth.PcZugang.TAGES_MB_SCHLUESSEL)) {
            at.greenchili.surfmate.auth.PcZugang.vergessen();
            if (e.gespeichert.has(at.greenchili.surfmate.auth.PcZugang.SCHALTER)
                    && !e.gespeichert.optBoolean(at.greenchili.surfmate.auth.PcZugang.SCHALTER, false)) {
                try {
                    at.greenchili.surfmate.auth.Kopplungen.get().pcAlleWiderrufen();
                } catch (Throwable ignored) {
                }
            }
        }
        if (e.gespeichert.has("deterrent.light") || e.gespeichert.has("deterrent.horn")) {
            try {
                at.greenchili.surfmate.byd.cloud.BydCloudDeterrent.getInstance().reset();
            } catch (Throwable ignored) {
            }
        }
        // 0.1.31 Regel 2: Widerruf nicht bis zum Stundentakt liegen lassen (ohne Netz bleibt er in der Löschliste)
        if (e.gespeichert.has("zaehlen.an") || e.gespeichert.has("zaehlen.kennungAktion")) {
            new Thread(() -> at.greenchili.surfmate.analytics.Mitzaehlen.taktImDaemon(System.currentTimeMillis()),
                    "ZaehlenSofort").start();
        }
    }

    /** {darstellung, startAnsicht, thema, befehleAnsicht, fahrzeugAnsicht}: gültige Werte aus dem Kern, sonst die Standards. */
    public static JSONObject anzeigeStand(JSONObject root) throws Exception {
        JSONObject a = root == null ? null : root.optJSONObject("anzeige");
        String d = a == null ? "" : a.optString("darstellung", "");
        String s = a == null ? "" : a.optString("startAnsicht", "");
        String t = a == null ? "" : a.optString("thema", "");
        String b = a == null ? "" : a.optString("befehleAnsicht", "");
        String v = a == null ? "" : a.optString("fahrzeugAnsicht", "");
        boolean sOk = false;
        for (String p : new String[]{"panoptes", "fahren", "fahrzeug", "kompakt", "cockpit"}) sOk |= p.equals(s);
        return new JSONObject()
                .put("darstellung", "voll".equals(d) ? "voll" : "leicht")
                .put("startAnsicht", sOk ? s : "panoptes")
                .put("thema", "dark".equals(t) || "light".equals(t) ? t : "auto")
                .put("befehleAnsicht", "auto".equals(b) || "kacheln".equals(b) ? b : "automatisch")
                .put("fahrzeugAnsicht", "immersive".equals(v) ? "immersive" : "lite");
    }

    static Katalog.Kontext kontext(JSONObject root) {
        Katalog.Kontext k = new Katalog.Kontext();
        k.land = Laenderprofil.aktuell();
        k.akkuChemie = AkkuChemie.aktuell(root);
        try {
            JSONObject caps = VehicleCapabilities.get();
            k.cluster = caps.optBoolean("cluster", false);
            k.hud = caps.optBoolean("hud", false);
        } catch (Throwable ignored) {
        }
        try {
            // Nur wenn der HAL die Rate nachweislich nicht setzen kann: höhere Stufen ehrlich sperren
            JSONObject f = at.greenchili.surfmate.camera.KameraFpsStatus.alsJson();
            // (HAL lehnt ab UND liefert schon die aktuelle Anforderung nicht, z. B. DiLink 4 fest ~4,5 fps)
            double geliefert = f.optDouble("geliefert", -1);
            int angefordert = f.optInt("angefordert", 0);
            if (Boolean.FALSE.equals(f.opt("halSetzbar")) && geliefert > 0 && angefordert > 0
                    && geliefert < angefordert * 0.8) {
                k.kameraHalMaxFps = at.greenchili.surfmate.camera.KameraFpsStatus.halMaxFps();
            }
        } catch (Throwable ignored) {
        }
        try {
            k.kameraDauerhaft = at.greenchili.surfmate.daemon.CameraDaemon.isDilink4ModeActiveStatic()
                    || at.greenchili.surfmate.camera.dilink5.DiLink5Platform.isEnabled();
        } catch (Throwable ignored) {
        }
        return k;
    }

    /**
     * 0.1.38.3: Warum der QR-Code nicht unterwegs geht: {@code aus} (Brücke aus, nur gleiches WLAN), {@code kein_internet}
     * (Brücke an, aber der Einmal-Zugang ließ sich gerade nicht anlegen) oder null (geht auch unterwegs).
     */
    static String einmalGrund(boolean brueckeEin, boolean einmalDa) {
        if (!brueckeEin) return "aus";
        return einmalDa ? null : "kein_internet";
    }

    static String sprache(String query) {
        for (String p : query.split("&")) {
            if (p.startsWith("sprache=")) {
                String l = p.substring(8).trim().toLowerCase(java.util.Locale.ROOT);
                if (LocaleManager.isSupported(l)) return l;
            }
        }
        return LocaleManager.get();
    }

    /**
     * 0.1.43.27 (Speicher, SPEICHER_ANLAUF_014327): Die Kataloge werden je Anfrage einmal geparst und dann gemerkt.
     * Vorher las und parste jede fehlende Übersetzung den ganzen Web-Katalog (de.json ~470 KB) neu: ein Aufruf von
     * GET /api/einstellungen/schema allokierte im Emulator ~220 MB und trieb beim App-Start die Heap-Spitze des
     * Kamera-Daemons. Pro Anfrage gemerkt (nicht prozessweit), damit ein neuer Stand nach einem Update sofort gilt.
     */
    static Einstellungen.Texte texte(String lang) {
        return new KatalogTexte(lang);
    }

    static final class KatalogTexte implements Einstellungen.Texte {
        private final String lang;
        private JSONObject web;
        private boolean webGeladen;
        private final java.util.Map<String, JSONObject> server = new java.util.HashMap<>();
        int ladeVorgaenge;   // für Tests: wie oft eine Datei geparst wurde

        KatalogTexte(String lang) { this.lang = lang; }

        private JSONObject web() {
            if (!webGeladen) {
                web = webKatalog(lang);
                webGeladen = true;
                ladeVorgaenge++;
            }
            return web;
        }

        private JSONObject server(String l) {
            if (!server.containsKey(l)) {
                server.put(l, serverKatalog(l));
                ladeVorgaenge++;
            }
            return server.get(l);
        }

        public String text(String key) {
            String s = Messages.get(key);
            if (s != null && !s.equals(key)) return s;
            Object o = walk(web(), key);
            return o instanceof String ? (String) o : "";
        }

        public JSONObject unter(String praefix) {
            JSONObject w = webUnter(web(), praefix);
            if (w.length() > 0) return w;
            JSONObject res = new JSONObject();
            for (String l : new String[] {lang, "de", "en"}) {
                try {
                    Object nested = walk(server(l), praefix);
                    if (nested instanceof JSONObject && ((JSONObject) nested).length() > 0) {
                        flatten((JSONObject) nested, "", res);
                        return res;
                    }
                } catch (Exception ignored) {
                }
            }
            return res;
        }
    }

    // ---------------------------------------------------------------- Web-Texte (guardLegal.* u. a.)

    private static JSONObject webKatalog(String lang) {
        String base = at.greenchili.surfmate.util.DaemonStorage.rebase(
                "/data/user_de/0/com.android.shell/surfmate/web/i18n/");
        for (String l : new String[] {lang, "de", "en"}) {
            try {
                File f = new File(base + l + ".json");
                if (f.isFile()) return new JSONObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private static Object walk(JSONObject cat, String key) {
        if (cat == null) return null;
        if (cat.has(key)) return cat.opt(key);
        Object cur = cat;
        for (String part : key.split("\\.")) {
            if (!(cur instanceof JSONObject)) return null;
            cur = ((JSONObject) cur).opt(part);
            if (cur == null) return null;
        }
        return cur;
    }

    /** Rückfall für Bestätigungstexte aus server-i18n (gleiches Format wie der Web-Katalog); null, wenn sie fehlt. */
    private static JSONObject serverKatalog(String l) {
        String base = at.greenchili.surfmate.util.DaemonStorage.rebase(
                "/data/user_de/0/com.android.shell/surfmate/web/server-i18n/");
        try {
            File f = new File(base + l + ".json");
            if (!f.isFile()) return null;
            return new JSONObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
        } catch (Exception ignored) {
            return null;
        }
    }

    private static JSONObject webUnter(JSONObject cat, String praefix) {
        JSONObject res = new JSONObject();
        if (cat == null) return res;
        try {
            Object nested = walk(cat, praefix);
            if (nested instanceof JSONObject) flatten((JSONObject) nested, "", res);
            java.util.Iterator<String> it = cat.keys();
            while (it.hasNext()) {
                String k = it.next();
                if (k.startsWith(praefix + ".") && cat.opt(k) instanceof String) {
                    res.put(k.substring(praefix.length() + 1), cat.optString(k));
                }
            }
        } catch (Exception ignored) {
        }
        return res;
    }

    private static void flatten(JSONObject o, String prefix, JSONObject out) throws Exception {
        java.util.Iterator<String> it = o.keys();
        while (it.hasNext()) {
            String k = it.next();
            Object v = o.opt(k);
            String key = prefix.isEmpty() ? k : prefix + "." + k;
            if (v instanceof JSONObject) flatten((JSONObject) v, key, out);
            else if (v instanceof String) out.put(key, v);
        }
    }
}
