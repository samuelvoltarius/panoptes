package at.greenchili.surfmate.server;

import at.greenchili.surfmate.auth.Kopplungen;
import at.greenchili.surfmate.byd.BydDataCollector;
import at.greenchili.surfmate.byd.routing.CloudPowerGate;
import at.greenchili.surfmate.byd.routing.FahrzeugAktionen;
import at.greenchili.surfmate.byd.routing.VehicleCommandRouter;
import at.greenchili.surfmate.handy.HandyRatenlimit;
import at.greenchili.surfmate.handy.HandySignatur;
import at.greenchili.surfmate.handy.PasskeyFenster;
import at.greenchili.surfmate.handy.WebAuthn;

import org.json.JSONObject;

import java.io.OutputStream;
import java.util.Base64;

/**
 * 0.1.18: Handy-Rechte {@code /api/handy/v1/*} nach HANDY_API_VERTRAG.md (Handy-App-Repository, docs).
 *
 * <ul>
 *   <li>Nur für Kopplungen der Art {@code handy} (ExternGuard lässt genau diese Pfade nur dafür durch; hier noch
 *       einmal geprüft). Rechte je Kopplung: klima, zusperren, aufsperren (Standard aus), push.</li>
 *   <li>Alle Fahrzeugbefehle über den bestehenden {@link VehicleCommandRouter} (localOnlyWhenAwake,
 *       CloudPowerGate, Echo) – keine Doppelung.</li>
 *   <li>Aufsperren (27.10.: „es soll aufsperren können“): nur mit gültiger Biometrie-Signatur des
 *       hinterlegten Geräteschlüssels (P-256, ±30 s, Nonce), Recht „aufsperren“, Ratenlimit, und nur über
 *       {@link VehicleCommandRouter.HandyUnlockCommand} (Cloud hinter CloudPowerGate). Telegram bei JEDEM Versuch.</li>
 * </ul>
 * Antwort immer 200 mit {@code {ok:true, weg, bestaetigt}} bzw. {@code {ok:false, grund}}; 403/405/409 nur für
 * Zugriff, Methode bzw. „schon gemeldet“.
 */
public final class HandyApiHandler {

    /** Fahrzeug, Gate, Echo, Meldungen und Uhr – im Test ersetzt. */
    interface Umgebung {
        VehicleCommandRouter.CommandResult ausfuehren(VehicleCommandRouter.VehicleCommand cmd);
        /** Gate vorab nur lesen, damit die App die Kennung (cloud_gate_*) bekommt; verbindlich prüft der Router. */
        CloudPowerGate.Decision gate(String befehl);
        /** Echo nach dem Befehl: BydDataCollector.ECHO_OK | ECHO_AUS | ECHO_UNBEKANNT. */
        int echo(String aktion);
        void telegram(String key, Object... args);
        String pushAnlegen(String endpoint, byte[] p256dh, byte[] auth, String label);
        void pushEntfernen(String id);
        long jetzt();

        /**
         * 0.1.21 Sitzheizung: Befehl wie {@code /api/vehicle/seat} – je Sitz lokal; der Cloud-Sammelbefehl bekommt nur
         * einen frischen, vollständigen Sitzzustand als Grundlage (sonst prüft der Router selbst). Ohne Snapshot: Nullen.
         */
        default VehicleCommandRouter.VehicleCommand sitzheizung(int position, int stufe) {
            return new VehicleCommandRouter.SeatHeatCommand(position, stufe,
                    position == 1 ? stufe : 0, 0, position == 2 ? stufe : 0, 0, true, 0L);
        }

        /** Echo der Sitzheizung (live gelesen): ECHO_OK, wenn der Sitz die Stufe meldet. */
        default int echoSitz(int position, int stufe) {
            return BydDataCollector.ECHO_UNBEKANNT;
        }

        /**
         * 0.1.25 Wallbox (Recht „wallbox“): {@code {ladepunkt?, aktion:"modus"|"strom", wert}} über den eng begrenzten
         * Weg des Wallbox-Dienstes (Herkunft „handy“). Antwort {@code {status, json}} wie {@code WallboxDienst.Ergebnis}.
         */
        /** 0.1.25 Route ins Auto schicken (Recht „route“): sofort {ok, status:"plant"} oder {ok:false, grund}. */
        default JSONObject route(String kid, JSONObject req, long jetzt) throws Exception {
            return at.greenchili.surfmate.planer.HandyRoute.get().starten(kid, req, jetzt);
        }

        /** Tiermodus schalten: {@code was} = an | aus | gesehen. Antwort wie {@code Tiermodus} ({ok} bzw. {ok:false, fehler}). */
        default JSONObject tiermodus(String was, String quelle) {
            if ("an".equals(was)) return at.greenchili.surfmate.camping.Tiermodus.ein(quelle);
            if ("aus".equals(was)) return at.greenchili.surfmate.camping.Tiermodus.aus(quelle);
            return at.greenchili.surfmate.camping.Tiermodus.quittieren(quelle);
        }

        /** Haftungshinweis bestätigen (nur aktuelle Textversion). */
        default JSONObject tiermodusHinweis(String version) {
            return at.greenchili.surfmate.camping.Tiermodus.hinweisBestaetigen(version);
        }

        /** Stand des Tiermodus (wie {@code GET /api/tiermodus}). */
        default JSONObject tiermodusStand() {
            return at.greenchili.surfmate.camping.Tiermodus.status();
        }

        /** 0.1.38.6 Plan-Vorschau über Panoptes (Recht „route“): sofort {ok, status:"plant"} oder {ok:false, grund}. */
        default JSONObject planVorschau(String kid, JSONObject req, long jetzt) throws Exception {
            return at.greenchili.surfmate.planer.HandyPlanVorschau.get().starten(kid, req, jetzt);
        }

        /** 0.1.38.6 Stand der Plan-Vorschau dieser Kopplung (plan-ergebnis/1 samt plan_id, wenn bereit). */
        default JSONObject planVorschauStand(String kid) throws Exception {
            return at.greenchili.surfmate.planer.HandyPlanVorschau.get().stand(kid);
        }

        /** 0.1.38.8: läuft ein Fern-Start laut Befehl noch? Dann geht „Heizen stoppen“ über die Cloud (CLOSEAIR), nicht lokal. */
        default boolean fernKlimaAktiv() {
            org.json.JSONObject f = at.greenchili.surfmate.byd.KlimaZustand.fernJson();
            return f != null && f.optBoolean("aktiv", false);
        }

        /**
         * 0.1.43.28 Komfort (Recht „klima“): dieselbe enge Liste wie der Launcher ({@link LauncherKlimaBefehl}), Antwort
         * {@code {status, json}}. Eigenes Kennwort im Befehls-Log.
         */
        default Object[] komfort(String body, long jetzt) throws Exception {
            return LauncherKlimaBefehl.ausfuehren(body, jetzt, "handy.komfort.");
        }

        /** 0.1.43.28 Fenster (Recht „fenster“): wie der Launcher ({@link LauncherFensterBefehl}), nur im Stand. */
        default Object[] fenster(String body, long jetzt) {
            return LauncherFensterBefehl.ausfuehren(body, jetzt, "handy.fenster.", true);
        }

        /** 0.1.43.28: steht das Auto (Tempo ≤ 0,5 km/h und Gang P bzw. Zündung aus)? Wie {@link LauncherFensterBefehl#imStand}. */
        default boolean imStand() {
            LauncherFensterBefehl.Auto a = LauncherFensterBefehl.auto;
            return LauncherFensterBefehl.imStand(a.gang(), a.zuendungAn(), a.tempo());
        }

        /**
         * 0.1.43.28 Ladegrenze: Bereich, den das Auto meldet ({@code {min, max}}, innerhalb 50–100), sonst 50–100 wie
         * {@code /api/vehicle/charge-cap}. Nie außerhalb des BYD-Bereichs.
         */
        default int[] ladegrenzeBereich() {
            try {
                BydDataCollector c = BydDataCollector.getInstance();
                int min = c.getChargeCapMinimumPercent(), max = c.getChargeCapMaximumPercent();
                if (min >= LADEGRENZE_MIN && max >= min && max <= LADEGRENZE_MAX) return new int[]{min, max};
            } catch (Throwable ignored) { }
            return new int[]{LADEGRENZE_MIN, LADEGRENZE_MAX};
        }

        /** 0.1.43.25: {@code climate.fern} (laut Befehl) für den Timer-Hinweis bei gesperrtem Klima-Aus. */
        default JSONObject fernJson() {
            return at.greenchili.surfmate.byd.KlimaZustand.fernJson();
        }

        /** 0.1.38.8: Auto schläft nachweislich (Zündung aus, Wert bekannt)? Dann geht kein lokaler Befehl hin. */
        default boolean autoSchlaeft() {
            at.greenchili.surfmate.byd.BydVehicleData d = at.greenchili.surfmate.byd.BydDataCollector.getInstance().getData();
            return d != null && at.greenchili.surfmate.byd.StoppKnopf.schlaeft(
                    d.powerLevel != at.greenchili.surfmate.byd.BydVehicleData.UNAVAILABLE, d.powerLevel);
        }

        /** 0.1.25 Stand der letzten Handy-Route dieser Kopplung. */
        default JSONObject routeStand(String kid) throws Exception {
            return at.greenchili.surfmate.planer.HandyRoute.get().stand(kid);
        }

        /** 0.1.38.8 Schalter einer Fahrzeug-Aktion ({@link FahrzeugAktionen}). */
        default boolean aktionAn(String funktion) {
            return FahrzeugAktionen.an(funktion);
        }

        /** 0.1.38.8 Außen sichtbarer Befehl nur in einer Auslösung (Handy-Tipp + Rückfrage bzw. Biometrie). */
        default VehicleCommandRouter.CommandResult ausloesen(VehicleCommandRouter.VehicleCommand cmd, String wer) {
            return FahrzeugAktionen.ausloesen(cmd, FahrzeugAktionen.QUELLE_HANDY, wer, true, this::ausfuehren);
        }

        default JSONObject[] wallbox(JSONObject befehl) throws Exception {
            at.greenchili.surfmate.wallbox.WallboxDienst.Ergebnis e =
                    at.greenchili.surfmate.server.WallboxApiHandler.dienst().steuernHandy(befehl);
            return new JSONObject[]{new JSONObject().put("status", e.status), e.json};
        }
    }

    static volatile Umgebung umgebung = new Echt();
    /** 0.1.26.1 Update von außen; im Test ersetzt. */
    static volatile at.greenchili.surfmate.appupdate.FernUpdate fernUpdate;

    private static at.greenchili.surfmate.appupdate.FernUpdate update() {
        at.greenchili.surfmate.appupdate.FernUpdate f = fernUpdate;
        return f != null ? f : at.greenchili.surfmate.appupdate.FernUpdate.get();
    }
    static volatile Kopplungen kopplungen;
    static final HandySignatur SIGNATUR = new HandySignatur();
    static final HandyRatenlimit LIMIT = new HandyRatenlimit();
    /** 0.1.34 Befehls-Log lesen: gleiche Grenze wie Aktionen, aber eigener Zähler (Lesen sperrt nie das Aufsperren). */
    static final HandyRatenlimit PROTOKOLL_LIMIT = new HandyRatenlimit();

    private HandyApiHandler() {}

    static Kopplungen k() {
        Kopplungen x = kopplungen;
        return x != null ? x : Kopplungen.get();
    }

    public static boolean handle(String method, String path, String body, OutputStream out, String kopplungId)
            throws Exception {
        String p = path.contains("?") ? path.substring(0, path.indexOf('?')) : path;
        if (!p.startsWith("/api/handy/v1/")) return false;
        // 0.1.38.8 Besitzer-Handy: Kopplungen, Anfragen, Dienste, Wächter (prüft Art handy + Recht besitzer selbst)
        if (BesitzerApiHandler.handle(method, p, body, kopplungId, out)) return true;
        // P4 Wächter-Radar (VERTRAG_P4 §2): nur lesen, Recht standbild/kamera prüft der Handler
        if (WaechterApiHandler.handyRadar(method, path, out, kopplungId)) return true;
        // 0.1.26.1 Update-Stand lesen (HANDY_API_VERTRAG §8): einziger GET-Pfad, jede Handy-Kopplung; „darf“ = Recht
        if ("/api/handy/v1/update".equals(p) && "GET".equals(method)) {
            if (kopplungId == null || !k().istHandy(kopplungId)) {
                HttpResponse.sendJson(out, 403, fehler("nur_handy").toString());
                return true;
            }
            String q = path.contains("?") ? path.substring(path.indexOf('?') + 1) : "";
            HttpResponse.sendJson(out, update().stand(EinstellungenApiHandler.sprache(q.replace("lang=", "sprache=")),
                    k().hatRecht(kopplungId, Kopplungen.RECHT_UPDATE)).toString());
            return true;
        }
        // 0.1.34 Befehls-Log: eigene Einträge; alle Geräte nur mit Recht „protokoll“ (Standard aus)
        if ("/api/handy/v1/protokoll".equals(p) && "GET".equals(method)) {
            if (kopplungId == null || !k().istHandy(kopplungId)) {
                HttpResponse.sendJson(out, 403, fehler("nur_handy").toString());
                return true;
            }
            protokoll(path, kopplungId, out);
            return true;
        }
        // 0.1.43.31 Tacho-Design übers Handy ans Auto (TACHO_DESIGN_HANDY): Status lesen (jede Handy-Kopplung) und senden
        // (Recht „tacho_design“, nur im Stand, Prüfung wie Datei-/Galerie-Import, Ratenlimit, Meldung mit Rückgängig)
        if (p.equals(at.greenchili.surfmate.tacho.TachoHandyDesign.PFAD) || p.equals(at.greenchili.surfmate.tacho.TachoHandyDesign.STATUS)) {
            tachoDesign(method, p, body, out, kopplungId);
            return true;
        }
        // 06.12.2026 Vertrag agent/1: Werkzeuge dieser Kopplung lesen (nur Art handy, gefiltert nach Rechten)
        if (AgentApiHandler.WERKZEUGE_PFAD.equals(p) && "GET".equals(method)) {
            JSONObject w = AgentApiHandler.werkzeuge(kopplungId);
            HttpResponse.sendJson(out, w == null ? 403 : 200, (w == null ? fehler("nur_handy") : w).toString());
            return true;
        }
        // 0.1.43.57 Meldeabstand: jedes Handy nur für sich selbst (lesen und ändern)
        if (MeldeabstandApiHandler.HANDY.equals(p)) {
            MeldeabstandApiHandler.handy(method, body, out, kopplungId);
            return true;
        }
        // P3 06.12.2026 (VERTRAG_P3): SIM-Daten, Innenklang-Stand und Fähigkeiten lesen (jede Handy-Kopplung, nur lesen)
        if ("/api/handy/v1/p3".equals(p) && "GET".equals(method)) {
            if (kopplungId == null || !k().istHandy(kopplungId)) {
                HttpResponse.sendJson(out, 403, fehler("nur_handy").toString());
                return true;
            }
            HttpResponse.sendJson(out, P3ApiHandler.handyStand().toString());
            return true;
        }
        if (!"POST".equals(method)) {
            HttpResponse.sendJson(out, 405, fehler("nur_post").toString());
            return true;
        }
        // 0.1.39 PC über die Brücke: nur Brücken-Schlüssel, Abmelden und Web-Sitzung (ExternGuard.PC_SCHREIBEN)
        boolean pcErlaubt = kopplungId != null && k().istPc(kopplungId) && ExternGuard.PC_SCHREIBEN.contains(p);
        if (kopplungId == null || (!k().istHandy(kopplungId) && !pcErlaubt)) {
            HttpResponse.sendJson(out, 403, fehler("nur_handy").toString());
            return true;
        }
        JSONObject req;
        try {
            req = new JSONObject(body == null || body.isEmpty() ? "{}" : body);
        } catch (Exception e) {
            HttpResponse.sendJson(out, 400, fehler("json").toString());
            return true;
        }
        switch (p) {
            case "/api/handy/v1/geraet":
                geraet(req, out, kopplungId);
                return true;
            case "/api/handy/v1/passkey/start":
                passkeyStart(out, kopplungId);
                return true;
            case "/api/handy/v1/passkey":
                passkeyMelden(req, out, kopplungId);
                return true;
            case "/api/handy/v1/passkey/nur-passkey":
                HttpResponse.sendJson(out, (k().nurPasskeySetzen(kopplungId, true)
                        ? new JSONObject().put("ok", true) : fehler("speichern")).toString());
                return true;
            case "/api/handy/v1/aktion":
                HttpResponse.sendJson(out, aktion(req, kopplungId).toString());
                return true;
            case AgentApiHandler.PFAD: {
                // 06.12.2026 Vertrag agent/1: Der Agent denkt im Auto und schlägt nur vor (keine Wirkung hier)
                Object[] r = AgentApiHandler.fragen(kopplungId, req, System.currentTimeMillis());
                HttpResponse.sendJson(out, (Integer) r[0], r[1].toString());
                return true;
            }
            case "/api/handy/v1/gewohnheit": {
                // 0.1.23 Gewohnheiten E3: ohne „antwort“ die Karte, mit „antwort“ beantworten (wie /api/gewohnheiten/antwort)
                at.greenchili.surfmate.gewohnheiten.Gewohnheiten g = at.greenchili.surfmate.gewohnheiten.Gewohnheiten.get();
                JSONObject r = req.has("antwort") ? g.angebot().antworte(req) : GewohnheitenApiHandler.karte();
                HttpResponse.sendJson(out, r.toString());
                return true;
            }
            case "/api/handy/v1/push":
                HttpResponse.sendJson(out, push(req, kopplungId).toString());
                return true;
            case "/api/handy/v1/push/aus":
                HttpResponse.sendJson(out, pushAus(kopplungId).toString());
                return true;
            case "/api/handy/v1/websitzung":
                websitzung(req, out, kopplungId);
                return true;
            case "/api/handy/v1/bruecke":
                bruecke(req, out, kopplungId);
                return true;
            case "/api/handy/v1/bruecke/aus":
                at.greenchili.surfmate.bruecke.Bruecke.get().handyEntfernen(kopplungId);
                HttpResponse.sendJson(out, new JSONObject().put("ok", true).toString());
                return true;
            default:
                HttpResponse.sendJson(out, 404, fehler("unbekannt").toString());
                return true;
        }
    }

    // ------------------------------------------------------------------ 0.1.43.31 Tacho-Design vom Handy

    static void tachoDesign(String method, String p, String body, OutputStream out, String kid) throws Exception {
        if (kid == null || !k().istHandy(kid)) {
            HttpResponse.sendJson(out, 403, fehler("nur_handy").toString());
            return;
        }
        at.greenchili.surfmate.tacho.TachoHandyDesign t = at.greenchili.surfmate.tacho.TachoHandyDesign.get();
        boolean recht = k().hatRecht(kid, Kopplungen.RECHT_TACHO_DESIGN);
        if (p.equals(at.greenchili.surfmate.tacho.TachoHandyDesign.STATUS)) {
            if (!"GET".equals(method)) {
                HttpResponse.sendJson(out, 405, fehler("nur_get").toString());
                return;
            }
            HttpResponse.sendJson(out, t.status(recht).toString());
            return;
        }
        if (!"POST".equals(method)) {
            HttpResponse.sendJson(out, 405, fehler("nur_post").toString());
            return;
        }
        at.greenchili.surfmate.tacho.TachoHandyDesign.Antwort a = t.senden(body, kid, recht);
        HttpResponse.sendJson(out, a.status, a.json.toString());
    }

    // ------------------------------------------------------------------ §2 Geräteschlüssel

    static void geraet(JSONObject req, OutputStream out, String kid) throws Exception {
        String schluessel = req.optString("oeffentlicherSchluessel", "");
        if (HandySignatur.schluessel(schluessel) == null) {
            HttpResponse.sendJson(out, 400, fehler("schluessel").toString());
            return;
        }
        int r = k().schluesselMelden(kid, schluessel, req.optString("plattform", "android"),
                req.optString("name", ""));
        if (r == Kopplungen.SCHLUESSEL_SCHON) {
            HttpResponse.sendJson(out, 409, fehler("schon_gemeldet").toString());
            return;
        }
        if (r == Kopplungen.SCHLUESSEL_NUR_PASSKEY) {
            HttpResponse.sendJson(out, 403, fehler("nicht_erlaubt").toString());
            return;
        }
        if (r != Kopplungen.SCHLUESSEL_GESPEICHERT) {
            HttpResponse.sendJson(out, 500, fehler("speichern").toString());
            return;
        }
        // damit ein fremder Eintrag auffällt
        umgebung.telegram("handy.schluessel", k().anzeigeName(kid));
        HttpResponse.sendJson(out, new JSONObject().put("ok", true).toString());
    }

    // ------------------------------------------------------------------ 0.1.33 Web-Aufsperren: Einrichten

    /** Grund, warum diese Kopplung gerade keinen Passkey anlegen darf, sonst null. */
    private static String passkeyGesperrt(String kid, long jetzt) {
        if (!k().hatRecht(kid, Kopplungen.RECHT_AUFSPERREN)) return "nicht_erlaubt";
        if (k().schluessel(kid) != null) return "schon_gemeldet";
        PasskeyFenster f = PasskeyFenster.get();
        if (!f.istOffen(kid, jetzt)) return "nicht_erlaubt";
        return f.wartend(kid, jetzt) != null ? "schon_gemeldet" : null;
    }

    private static void passkeyFehler(OutputStream out, String grund) throws Exception {
        HttpResponse.sendJson(out, "schon_gemeldet".equals(grund) ? 409 : 403, fehler(grund).toString());
    }

    static void passkeyStart(OutputStream out, String kid) throws Exception {
        long jetzt = umgebung.jetzt();
        String g = passkeyGesperrt(kid, jetzt);
        if (g != null) {
            passkeyFehler(out, g);
            return;
        }
        if (!LIMIT.erlauben(kid, false, jetzt)) {
            HttpResponse.sendJson(out, 429, fehler("ratenlimit").toString());
            return;
        }
        String challenge = PasskeyFenster.get().neueChallenge(kid, jetzt);
        if (challenge == null) {
            passkeyFehler(out, "nicht_erlaubt");
            return;
        }
        HttpResponse.sendJson(out, new JSONObject().put("ok", true).put("challenge", challenge)
                .put("rpId", WebAuthn.RP_ID)
                .put("userId", WebAuthn.kodiere(WebAuthn.sha256(kid.getBytes(java.nio.charset.StandardCharsets.UTF_8))))
                .put("gueltigMs", PasskeyFenster.CHALLENGE_MS).toString());
    }

    /** Geprüfte Anlage wartet auf „Stimmt“ am Auto; aktiv ist sie erst nach {@link #passkeyBestaetigen}. */
    static void passkeyMelden(JSONObject req, OutputStream out, String kid) throws Exception {
        long jetzt = umgebung.jetzt();
        String g = passkeyGesperrt(kid, jetzt);
        if (g != null) {
            passkeyFehler(out, g);
            return;
        }
        PasskeyFenster f = PasskeyFenster.get();
        String challenge = f.challengeNehmen(kid, jetzt);
        if (challenge == null) {
            passkeyFehler(out, "nicht_erlaubt");
            return;
        }
        WebAuthn.Pruefung p = WebAuthn.pruefeAnlage(challenge, req.optString("credentialId", ""),
                req.optString("clientDataJSON", ""), req.optString("authenticatorData", ""));
        if (p.grund != null) {
            HttpResponse.sendJson(out, 400, fehler(p.grund).toString());
            return;
        }
        if (!f.anlageMerken(kid, p.anlage, req.optString("name", ""), jetzt)) {
            passkeyFehler(out, "nicht_erlaubt");
            return;
        }
        HttpResponse.sendJson(out, new JSONObject().put("ok", true).put("pruefzahl", p.anlage.pruefzahl).toString());
    }

    /** Am Auto: Recht setzen, alten Schlüssel-Weg sperren, Fenster öffnen. Die Seite fragt vorher mit den Risiken nach. */
    static JSONObject passkeyOeffnen(String id) throws Exception {
        if (!k().istHandy(id)) return fehler("nicht_erlaubt");
        if (k().schluessel(id) != null) return fehler("schon_gemeldet");
        java.util.List<String> rechte = k().rechte(id);
        if (!rechte.contains(Kopplungen.RECHT_AUFSPERREN)) rechte.add(Kopplungen.RECHT_AUFSPERREN);
        if (!k().rechteSetzen(id, rechte) || !k().nurPasskeySetzen(id, true)) return fehler("speichern");
        PasskeyFenster.get().oeffnen(id, umgebung.jetzt());
        return new JSONObject().put("ok", true).put("gueltigMs", PasskeyFenster.FENSTER_MS);
    }

    /** Am Auto: Prüfzahl bestätigt oder verworfen. Das Fenster schließt in beiden Fällen. */
    static JSONObject passkeyBestaetigen(String id, boolean stimmt) throws Exception {
        PasskeyFenster f = PasskeyFenster.get();
        long jetzt = umgebung.jetzt();
        WebAuthn.Anlage a = f.wartend(id, jetzt);
        String name = f.wartendName(id, jetzt);
        f.schliessen(id);
        if (a == null) return fehler("nicht_erlaubt");
        if (!stimmt) return new JSONObject().put("ok", true).put("aktiv", false);
        if (!k().hatRecht(id, Kopplungen.RECHT_AUFSPERREN)) return fehler("nicht_erlaubt");
        int r = k().passkeyHinterlegen(id, a, name);
        if (r == Kopplungen.SCHLUESSEL_SCHON) return fehler("schon_gemeldet");
        if (r != Kopplungen.SCHLUESSEL_GESPEICHERT) return fehler("speichern");
        umgebung.telegram("handy.schluessel", k().anzeigeName(id));
        return new JSONObject().put("ok", true).put("aktiv", true);
    }

    /** Am Auto: Einrichtung zurücknehmen, solange kein Schlüssel hinterlegt ist. Das Recht geht mit. */
    static JSONObject passkeyZuruecknehmen(String id) throws Exception {
        if (!k().istHandy(id)) return fehler("nicht_erlaubt");
        PasskeyFenster.get().schliessen(id);
        if (k().schluessel(id) != null) return fehler("schon_gemeldet");
        java.util.List<String> rechte = k().rechte(id);
        rechte.remove(Kopplungen.RECHT_AUFSPERREN);
        if (!k().rechteSetzen(id, rechte) || !k().nurPasskeySetzen(id, false)) return fehler("speichern");
        return new JSONObject().put("ok", true);
    }

    // ------------------------------------------------------------------ 0.1.20 Web-Sitzung (Stufe B)

    private static final java.util.Map<String, Long> WEB_GEMELDET = new java.util.HashMap<>();

    /**
     * Einmal-Code (60 s) für {@code /auth/web}; nur mit Recht „web“, Ratenlimit je Kopplung. Optional
     * {@code {"ziel":"/trips.html"}} – geprüft wird beim Einlösen ({@code WebSitzung.ziel}: nur Pfade dieses Panoptes).
     */
    /**
     * Darf diese Kopplung jetzt einen Vollzugriff-Code holen? null = ja, sonst Grund: {@code nicht_besitzer} (kein
     * Handy, kein Besitzer, Schlüssel nicht am Auto bestätigt), {@code vollzugriff_aus} (Schalter), oder ein Grund der
     * Signaturprüfung ({@code signatur_noetig}, {@code schluessel_*}, {@code signatur*}, {@code zu_oft}).
     */
    static String vollzugriffGrund(Kopplungen kk, String kid, JSONObject req, long jetzt) {
        if (!kk.istHandy(kid) || !at.greenchili.surfmate.auth.AuthManager.vollzugriffArtOk(kk, kid)) return "nicht_besitzer";
        if (!at.greenchili.surfmate.auth.FernVollzugriff.get().schalter()) return "vollzugriff_aus";
        return BesitzerSignatur.pruefe(kk, kid, BesitzerSignatur.PFAD_WEBVOLL, req, jetzt);
    }

    static void websitzung(JSONObject req, OutputStream out, String kid) throws Exception {
        if (!k().hatRecht(kid, Kopplungen.RECHT_WEB)) {
            HttpResponse.sendJson(out, 403, fehler("nicht_erlaubt").toString());
            return;
        }
        long jetzt = System.currentTimeMillis();
        // 07.12.2026 Fern-Vollzugriff: {"voll":true} nur vom Besitzer-Handy mit bestätigtem Schlüssel, Schalter an und
        // Biometrie-Signatur (Zweck besitzer.webvoll); sonst klare Ablehnung, nie stiller Rückfall auf die Web-Sitzung
        boolean voll = req.optBoolean("voll", false);
        if (voll) {
            String g = vollzugriffGrund(k(), kid, req, jetzt);
            if (g != null) {
                HttpResponse.sendJson(out, "vollzugriff_aus".equals(g) ? 409 : 403, fehler(g).toString());
                return;
            }
            BefehlsLog.fernvoll("handy", at.greenchili.surfmate.auth.FernVollzugriff.WEG_HANDY, null);
        }
        String code = at.greenchili.surfmate.auth.WebSitzung.get().erzeugen(kid, jetzt, voll);
        if (code == null) {
            HttpResponse.sendJson(out, 429, fehler("ratenlimit").toString());
            return;
        }
        // Protokoll: einmal am Tag je Handy
        synchronized (WEB_GEMELDET) {
            Long zuletzt = WEB_GEMELDET.get(kid);
            if (zuletzt == null || jetzt - zuletzt > 24L * 3600_000L) {
                WEB_GEMELDET.put(kid, jetzt);
                at.greenchili.surfmate.logging.DaemonLogger.getInstance("HandyWeb").info("Handy „" + k().anzeigeName(kid) + "“ hat die Weboberfläche geöffnet");
            }
        }
        JSONObject r = new JSONObject().put("ok", true)
                .put("url", "/auth/web?einmal=" + code + (req.optString("ziel", "").isEmpty() ? ""
                        : "&ziel=" + java.net.URLEncoder.encode(req.optString("ziel"), "UTF-8")))
                .put("gueltigS", at.greenchili.surfmate.auth.WebSitzung.GUELTIG_CODE_MS / 1000)
                .put("sitzungS", voll ? at.greenchili.surfmate.auth.FernVollzugriff.JWT_S
                        : at.greenchili.surfmate.auth.WebSitzung.GUELTIG_JWT_S)
                .put("voll", voll);
        HttpResponse.sendJson(out, r.toString());
    }

    // ------------------------------------------------------------------ 0.1.20 Brücke (BRUECKE_VERTRAG §2.4)

    /** {@code {h_pub, g_handy}} (je 32 Byte base64url): Handy-Schlüssel dieser Kopplung + Server-Zugang. */
    static void bruecke(JSONObject req, OutputStream out, String kid) throws Exception {
        at.greenchili.surfmate.bruecke.Bruecke b = at.greenchili.surfmate.bruecke.Bruecke.get();
        at.greenchili.surfmate.bruecke.Bruecke.HandyErgebnis e = b.handyAnmelden(kid, req.optString("h_pub", ""), req.optString("g_handy", ""));
        switch (e) {
            case OK:
                JSONObject r = new JSONObject().put("ok", true);
                JSONObject block = b.kopplungsBlock();
                if (block != null) r.put("bruecke", block);
                HttpResponse.sendJson(out, r.toString());
                return;
            case AUS:
                HttpResponse.sendJson(out, 409, fehler("bruecke_aus").toString());
                return;
            case UNGUELTIG:
                HttpResponse.sendJson(out, 400, fehler("schluessel").toString());
                return;
            case SERVER_NICHT_ERREICHBAR:
                HttpResponse.sendJson(out, 503, fehler("server_nicht_erreichbar").toString());
                return;
            default:
                HttpResponse.sendJson(out, 502, fehler(e.name().toLowerCase(java.util.Locale.ROOT)).toString());
        }
    }

    /**
     * 0.1.34 Befehls-Log für Handy und Web-Sitzung dahinter: höchstens {@link BefehlsLog#MAX_HANDY} Einträge,
     * Ratenlimit je Kopplung; ohne Recht „protokoll“ nur die eigenen.
     */
    static void protokoll(String path, String kid, OutputStream out) throws Exception {
        if (!PROTOKOLL_LIMIT.erlauben(kid, false, umgebung.jetzt())) {
            HttpResponse.sendJson(out, 429, fehler("ratenlimit").toString());
            return;
        }
        int max = BefehlsLog.MAX_HANDY;
        int q = path.indexOf("max=");
        if (q > 0) {
            try {
                max = Integer.parseInt(path.substring(q + 4).replaceAll("[^0-9].*$", ""));
            } catch (NumberFormatException ignored) {
            }
        }
        HttpResponse.sendJson(out, BefehlsLog.fuerKopplung(kid, k().hatRecht(kid, Kopplungen.RECHT_PROTOKOLL), max,
                umgebung.jetzt()).toString());
    }

    // ------------------------------------------------------------------ §3 Aktionen

    static JSONObject aktion(JSONObject req, String kid) throws Exception {
        String aktion = req.optString("aktion", "");
        Umgebung u = umgebung;
        long jetzt = u.jetzt();
        // 06.12.2026 agent/1: Bestätigung eines Assistenten-Vorschlags. Eine mitgeschickte Marke muss gültig sein (einmal,
        // 2 min, gleiche Aktion und Kopplung); danach gelten alle Prüfungen wie bei einem Tipp. Ohne Marke wie bisher.
        if (req.has("marke") && !AgentApiHandler.markeGueltig(req.optString("marke"), aktion, kid, jetzt)) {
            return fehler("marke");
        }
        boolean aufsperren = "aufsperren".equals(aktion);
        // 0.1.43.28: Kofferraum öffnen ist ein Zugang zum Auto – Schalter, Ratenlimit und Signatur wie beim Aufsperren
        boolean zugang = aufsperren || "kofferraum".equals(aktion);
        // 0.1.38.8 Fahrzeug-Aktionen: Stand lesen und sofort abschalten geht für jede Handy-Kopplung, ohne Recht und
        // ohne Ratenlimit (Abschalten muss immer gehen)
        if ("aktionen_stand".equals(aktion)) {
            return new JSONObject().put("ok", true).put("schalter", FahrzeugAktionen.stand())
                    .put("signal", k().hatRecht(kid, Kopplungen.RECHT_SIGNAL));
        }
        if ("aktionen_aus".equals(aktion) || "annaeherung_aus".equals(aktion)) {
            boolean ok = FahrzeugAktionen.allesAus("annaeherung_aus".equals(aktion), FahrzeugAktionen.QUELLE_HANDY);
            return ok ? new JSONObject().put("ok", true).put("schalter", FahrzeugAktionen.stand()) : fehler("speichern");
        }
        // 0.1.38.8 Aufsperren beim Annähern (ANNAEHERUNG_VERTRAG): Abmelden geht immer, der Rest prüft selbst
        if ("naehe_abmelden".equals(aktion)) {
            return k().naeheLoeschen(kid) ? new JSONObject().put("ok", true) : fehler("speichern");
        }
        if ("annaeherung_stand".equals(aktion)) return at.greenchili.surfmate.handy.Annaeherung.stand(kid);
        if ("annaeherung".equals(aktion)) return at.greenchili.surfmate.handy.Annaeherung.melden(req, kid, k(), annaeherung());
        if ("naehe_anmelden".equals(aktion)) return naeheAnmelden(req, kid, u, jetzt);
        // P4 Wächter (VERTRAG_P4 §3/§4): Moment markieren, Warnung am Autobildschirm – eigene Rechte und eigenes Limit
        JSONObject waechter = WaechterApiHandler.handyAktion(aktion, req, kid);
        if (waechter != null) return waechter;
        // 0.1.38.10: Aktion → Recht steht in WebSitzungRechte (eine Quelle mit der Web-Sitzung). Klima schließt
        // Sitzheizung, Akku heizen, Heizen stoppen und den Tiermodus ein; Route die Plan-Vorschau.
        String recht = WebSitzungRechte.fuerHandyAktion(aktion);
        if (recht == null) return fehler("aktion");
        if (!k().hatRecht(kid, recht)) {
            if (aufsperren) u.telegram("handy.aufsperren_abgelehnt", k().anzeigeName(kid), "nicht_erlaubt");
            return fehler("nicht_erlaubt");
        }
        // 0.1.25: Stand der Handy-Route nur lesen – zählt nicht zum Ratenlimit (die App fragt nach)
        if ("route_stand".equals(aktion)) return u.routeStand(kid);
        if ("plan_vorschau_stand".equals(aktion)) return u.planVorschauStand(kid);
        // Tiermodus: Stand lesen und „Gesehen“ zählen nicht zum Ratenlimit (Meldungen wiederholen sich)
        if ("tiermodus_stand".equals(aktion)) return u.tiermodusStand();
        if ("tiermodus".equals(aktion) && !"an".equals(req.optString("was", ""))
                && !"aus".equals(req.optString("was", ""))) {
            return tiermodus(req, kid, u);
        }
        // 0.1.38.8: Schalter der Funktion zuerst – ist er aus, wird nichts gezählt und nichts geprüft
        if (zugang && !u.aktionAn(FahrzeugAktionen.AUFSPERREN)) {
            u.telegram("handy.aufsperren_abgelehnt", k().anzeigeName(kid), FahrzeugAktionen.GRUND_AUS);
            return fehler(FahrzeugAktionen.GRUND_AUS);
        }
        String signal = FahrzeugAktionen.ausHandyAktion(aktion);
        if (signal != null && !u.aktionAn(signal)) return fehler(FahrzeugAktionen.GRUND_AUS);
        if (!LIMIT.erlauben(kid, zugang, jetzt)) {
            if (zugang) u.telegram("handy.aufsperren_abgelehnt", k().anzeigeName(kid), "ratenlimit");
            return fehler("ratenlimit");
        }
        switch (aktion) {
            case "klima_an": {
                // 0.1.26: stufe 1–17 wie im Display (bevorzugt) oder tempC in der SDK-Skala 17–33
                double t = at.greenchili.surfmate.byd.KlimaStufe.sdkAusAnfrage(req, "tempC", Double.NaN);
                int min = req.optInt("minuten", 20);
                if (Double.isNaN(t) || min < 5 || min > 30) {
                    return fehler("werte");
                }
                return ergebnis(u, aktion, new VehicleCommandRouter.ClimateOnCommand(t, min));
            }
            case "klima_aus":
                at.greenchili.surfmate.byd.VorheizenEntfrosten.vorKlimaAusFallsAktiv();   // 0.1.43.25: Entfrosten zuerst aus
                return timerStattFehler(ergebnis(u, aktion, new VehicleCommandRouter.ClimateOffCommand()),
                        u.fernJson(), jetzt);
            case "vorheizen_entfrosten":
                return vorheizenEntfrosten(req);
            case "sitzheizung":
                return sitzheizung(req, u);
            case "akku_heizen":
                return akkuHeizen(req, u);
            case "heizen_stoppen":
                return heizenStoppen(u);
            case "wallbox":
                return wallbox(req, kid, u);
            case "update_starten":
                return update().starten(req.optString("version", null), req.optBoolean("bestaetigt", false),
                        req.optBoolean("mobil", false), k().anzeigeName(kid), EinstellungenApiHandler.sprache("sprache=" + req.optString("sprache", "")));
            case "tiermodus":
                return tiermodus(req, kid, u);
            case "plan_vorschau":
                // 0.1.38.6 Weg B (Koordination 04.11.): plan-ergebnis/1 über Panoptes, Standort nur vom Auto
                return u.planVorschau(kid, req, jetzt);
            case "route":
                // Weg A (Koordination 28.10.): planen ab Auto-Position, ins Planer-Postfach; Karte am Display bleibt der
                // einzige Weg ins Navi – nichts startet von selbst
                return u.route(kid, req, jetzt);
            case "auto_finden":
            case "licht":
            case "warnblinker":
                return signal(req, kid, u, aktion);
            case "komfort":
                return komfort(req, u, jetzt);
            case "fenster":
                return fenster(req, u, jetzt);
            case "kofferraum":
                return kofferraum(req, kid, u, jetzt);
            case "ladegrenze":
                return ladegrenze(req, u);
            case "zusperren": {
                VehicleCommandRouter.LockCommand cmd = new VehicleCommandRouter.LockCommand();
                CloudPowerGate.Decision d = u.gate(cmd.name());
                if (!d.allowed) return gateFehler(d);
                return ergebnis(u, aktion, cmd);
            }
            default:
                return aufsperren(req, kid, u, jetzt);
        }
    }

    /**
     * Tiermodus (03.11.2026) {@code {aktion:"tiermodus", was:"an"|"aus"|"gesehen"|"hinweis", version?}} mit Recht „klima“ – der einzige Weg
     * aus der Ferne, den Tiermodus zu starten (Display ist der andere). Die Startbedingungen (P, 0 km/h, Auto an, kein
     * Camping, kein Schutz) prüft {@code Tiermodus} selbst. Jede Änderung von außen meldet Telegram.
     */
    static JSONObject tiermodus(JSONObject req, String kid, Umgebung u) throws Exception {
        String was = req.optString("was", "");
        String quelle = "handy:" + k().anzeigeName(kid);
        JSONObject r;
        switch (was) {
            case "an":
                r = u.tiermodus("an", quelle);
                break;
            case "aus":
                r = u.tiermodus("aus", quelle);
                break;
            case "gesehen":
                r = u.tiermodus("gesehen", quelle);
                break;
            case "hinweis":   // Haftungshinweis bestätigen ({version}); Pflicht vor dem ersten Start
                r = u.tiermodusHinweis(req.optString("version", ""));
                break;
            default:
                return fehler("werte");
        }
        if (r == null) return fehler("fehlgeschlagen");
        if (r.optBoolean("ok", false) && ("an".equals(was) || "aus".equals(was))) {
            u.telegram("handy.tiermodus_" + was, k().anzeigeName(kid));
        }
        JSONObject o = r.optBoolean("ok", false) ? new JSONObject().put("ok", true)
                : fehler(r.optString("fehler", "fehlgeschlagen"));
        return o.put("was", was).put("stand", u.tiermodusStand());
    }

    /**
     * 0.1.25 {@code {aktion:"wallbox", was:"start"|"stop"|"strom", strom?:int, ladepunkt?}} (Recht „wallbox“):
     * Start = Modus „sofort“, Stop = Modus „aus“, Ladestrom nur in den erlaubten Stufen. Nicht während der Fahrt, nur ein
     * freigegebener Ladepunkt, Erfolg nur mit Echo ({@code bestaetigt}). Jede Änderung von außen meldet Telegram.
     */
    static JSONObject wallbox(JSONObject req, String kid, Umgebung u) throws Exception {
        String was = req.optString("was", "");
        JSONObject b = new JSONObject();
        if (!req.optString("ladepunkt", "").isEmpty()) b.put("ladepunkt", req.optString("ladepunkt"));
        switch (was) {
            case "start":
                b.put("aktion", "modus").put("wert", at.greenchili.surfmate.wallbox.WallboxQuelle.MODUS_SOFORT);
                break;
            case "stop":
                b.put("aktion", "modus").put("wert", at.greenchili.surfmate.wallbox.WallboxQuelle.MODUS_AUS);
                break;
            case "strom": {
                Object s = req.opt("strom");
                if (!(s instanceof Integer)) return fehler("werte");
                b.put("aktion", "strom").put("wert", s);
                break;
            }
            default:
                return fehler("werte");
        }
        JSONObject[] e = u.wallbox(b);
        JSONObject r = e[1];
        if (!r.optBoolean("ok", false)) {
            JSONObject f = fehler(r.optString("grund", "fehlgeschlagen"));
            return f.put("was", was);
        }
        boolean bestaetigt = r.optBoolean("uebernommen", false);
        u.telegram("handy.wallbox", k().anzeigeName(kid), was + ("strom".equals(was) ? " " + b.get("wert") + " A" : ""));
        JSONObject o = new JSONObject().put("ok", true).put("was", was).put("bestaetigt", bestaetigt);
        if ("strom".equals(was)) o.put("strom", b.get("wert"));
        return o;
    }

    static JSONObject aufsperren(JSONObject req, String kid, Umgebung u, long jetzt) throws Exception {
        String name = k().anzeigeName(kid);
        String schluessel = k().schluessel(kid);
        boolean passkey = k().istPasskey(kid);
        // 0.1.33: Kopplung nur mit Passkey, aber ein alter Schlüssel liegt noch da: gilt nicht
        if (schluessel == null || (k().nurPasskey(kid) && !passkey)) {
            u.telegram("handy.aufsperren_abgelehnt", name, HandySignatur.GRUND_KEIN_GERAET);
            return fehler(HandySignatur.GRUND_KEIN_GERAET);
        }
        // 0.1.33: Die beiden Wege vertreten sich nie, jede Kopplung hat genau einen
        JSONObject s = req.optJSONObject("signatur"), w = req.optJSONObject("webauthn");
        HandySignatur.Ergebnis e = null;
        if (passkey && w != null && !req.has("signatur")) {
            e = SIGNATUR.pruefeAufsperrenWebauthn(schluessel, k().credentialId(kid), k().zaehler(kid), kid,
                    w.optLong("zeit", -1), w.optString("nonce", ""), w.optString("credentialId", ""),
                    w.optString("clientDataJSON", ""), w.optString("authenticatorData", ""),
                    w.optString("signature", ""), name, jetzt);
        } else if (!passkey && s != null && !req.has("webauthn")) {
            e = SIGNATUR.pruefeAufsperren(schluessel, kid, s.optLong("zeit", -1), s.optString("nonce", ""),
                    s.optString("sig", ""), name, jetzt);
        }
        if (e == null || e.grund != null) {
            String g = e == null ? HandySignatur.GRUND_SIGNATUR : e.grund;
            u.telegram("handy.aufsperren_abgelehnt", name, g);
            return fehler(g);
        }
        if (passkey && e.zaehler > 0 && !k().zaehlerSetzen(kid, e.zaehler)) {
            u.telegram("handy.aufsperren_abgelehnt", name, "speichern");
            return fehler("speichern");
        }
        VehicleCommandRouter.HandyUnlockCommand cmd = new VehicleCommandRouter.HandyUnlockCommand(e.freigabe);
        CloudPowerGate.Decision d = u.gate(cmd.name());
        if (!d.allowed) {
            u.telegram("handy.aufsperren_abgelehnt", name, d.reasonKey);
            return gateFehler(d);
        }
        VehicleCommandRouter.CommandResult rr = u.ausloesen(cmd, name);
        JSONObject r = rr != null && rr.grund != null && rr.grund.startsWith("aktion_") ? fehler(rr.grund)
                : abbilden(rr, () -> u.echo("aufsperren"));
        if (r.optBoolean("ok")) {
            u.telegram(r.optBoolean("bestaetigt") ? "handy.aufsperren_ok" : "handy.aufsperren_unbestaetigt", name);
        } else {
            u.telegram("handy.aufsperren_abgelehnt", name, r.optString("grund"));
        }
        return r;
    }

    // ------------------------------------------------------------------ 0.1.43.28 Komfort, Fenster, Kofferraum, Ladegrenze

    /** Ladegrenze: äußerster Bereich wie {@code /api/vehicle/charge-cap} (BYD charge-stop, 50–100 %). */
    static final int LADEGRENZE_MIN = 50, LADEGRENZE_MAX = 100;

    /** Bereich der Ladegrenze für {@code /api/system/capabilities} (dieselbe Quelle wie die Prüfung). */
    public static int[] umgebungLadegrenze() {
        return umgebung.ladegrenzeBereich();
    }

    /** Komfort-Aktionen fürs Handy: die Launcher-Liste ohne Klima an/aus (die laufen über klima_an/klima_aus). */
    static final java.util.Set<String> KOMFORT;
    static {
        java.util.Set<String> m = new java.util.HashSet<>(LauncherKlimaBefehl.AKTIONEN);
        m.remove("an");
        m.remove("aus");
        KOMFORT = java.util.Collections.unmodifiableSet(m);
    }

    /** Antwort {@code {status, json}} der Launcher-Wege in den Handy-Vertrag: {@code {ok, weg}} bzw. {@code {ok:false, grund}}. */
    static JSONObject alsHandy(Object[] r) throws Exception {
        JSONObject j = r == null || r.length < 2 || !(r[1] instanceof JSONObject) ? null : (JSONObject) r[1];
        if (j == null) return fehler("fehlgeschlagen");
        if (j.optBoolean("ok", false)) {
            JSONObject o = new JSONObject().put("ok", true).put("weg", "cloud".equals(j.optString("weg")) ? "cloud" : "lokal")
                    .put("bestaetigt", false);
            for (String k : new String[]{"fenster", "ziel", "aktion"}) if (j.has(k)) o.put(k, j.get(k));
            return o;
        }
        String g = j.optString("grund", "fehlgeschlagen");
        if ("blocked_driving".equals(g) || "fahrt".equals(g)) g = "nicht_im_stand";
        else if ("not_supported".equals(g)) g = "nicht_unterstuetzt";
        else if ("rate_limited".equals(g)) g = "ratenlimit_cloud";
        else if ("auth_required".equals(g)) g = "kein_cloud_konto";
        else if ("vehicle_unreachable".equals(g)) g = "cloud_nicht_erreichbar";
        else if ("failed".equals(g) || "error".equals(g)) g = "fehlgeschlagen";
        return fehler(g);
    }

    /**
     * 0.1.43.28 {@code {aktion:"komfort", was}} (Recht „klima“): Sitzheizung/-lüftung je Sitz, Lenkradheizung, Umluft,
     * Auto-Modus, Entfrosten vorn/hinten, Nur-Gebläse, Temperatur und Gebläse ±1 – genau die Launcher-Liste
     * ({@link LauncherKlimaBefehl}), dort alle Sperren des Routers (Fahrsperren, CloudPowerGate). Nie Klima an/aus.
     */
    static JSONObject komfort(JSONObject req, Umgebung u, long jetzt) throws Exception {
        String was = req.optString("was", "");
        if (!KOMFORT.contains(was)) return fehler("werte");
        JSONObject o = alsHandy(u.komfort(new JSONObject().put("aktion", was).toString(), jetzt));
        return o.put("was", was);
    }

    /**
     * 0.1.43.28 {@code {aktion:"fenster", fenster:vl|vr|hl|hr|dach, ziel:auf|zu, bestaetigt}} (Recht „fenster“): wie der
     * Launcher nur im Stand (Tempo ≤ 0,5 km/h und P bzw. Zündung aus), Öffnen nur nach der Rückfrage in der App.
     */
    static JSONObject fenster(JSONObject req, Umgebung u, long jetzt) throws Exception {
        String f = req.optString("fenster", ""), ziel = req.optString("ziel", "");
        // 0.1.43.30: dazu der Sammelknopf „alle“ (auf, zu, spalt) wie am Launcher; Öffnen und Spalt nur mit Rückfrage
        boolean alle = LauncherFensterBefehl.ALLE.equals(f);
        if (alle ? !LauncherFensterBefehl.ALLE_ZIELE.contains(ziel)
                : !LauncherFensterBefehl.FENSTER.contains(f) || !LauncherFensterBefehl.ZIELE.contains(ziel)) {
            return fehler("werte");
        }
        if (!"zu".equals(ziel) && !req.optBoolean("bestaetigt", false)) return fehler(FahrzeugAktionen.GRUND_BESTAETIGUNG);
        if (!u.imStand()) {
            BefehlsLog.grund("fahrt");
            return fehler("nicht_im_stand");
        }
        return alsHandy(u.fenster(new JSONObject().put("fenster", f).put("ziel", ziel).toString(), jetzt));
    }

    /**
     * 0.1.43.28 {@code {aktion:"kofferraum", bestaetigt, signatur|webauthn}} (Recht „aufsperren“, Schalter Aufsperren):
     * nur Öffnen, nur im Stand, nur nach der Rückfrage und mit frischer Signatur des Geräteschlüssels bzw. Passkeys für
     * den eigenen Zweck {@link WebSitzungRechte#KOFFERRAUM} (gilt nie als Aufsperren und umgekehrt). Befehl wie
     * {@code /api/vehicle/trunk} (SDK zuerst, Cloud nur durch das CloudPowerGate). Telegram wie beim Aufsperren.
     */
    static JSONObject kofferraum(JSONObject req, String kid, Umgebung u, long jetzt) throws Exception {
        String name = k().anzeigeName(kid);
        if (!req.optBoolean("bestaetigt", false)) return fehler(FahrzeugAktionen.GRUND_BESTAETIGUNG);
        if (!u.imStand()) {
            BefehlsLog.grund("fahrt");
            return fehler("nicht_im_stand");
        }
        String schluessel = k().schluessel(kid);
        boolean passkey = k().istPasskey(kid);
        if (schluessel == null || (k().nurPasskey(kid) && !passkey)) {
            u.telegram("handy.kofferraum_abgelehnt", name, HandySignatur.GRUND_KEIN_GERAET);
            return fehler(HandySignatur.GRUND_KEIN_GERAET);
        }
        JSONObject s = req.optJSONObject("signatur"), w = req.optJSONObject("webauthn");
        String g;
        long zaehler = 0;
        if (passkey && w != null && !req.has("signatur")) {
            HandySignatur.Ergebnis e = SIGNATUR.pruefeWebauthn(WebSitzungRechte.KOFFERRAUM, schluessel,
                    k().credentialId(kid), k().zaehler(kid), kid, w.optLong("zeit", -1), w.optString("nonce", ""),
                    w.optString("credentialId", ""), w.optString("clientDataJSON", ""),
                    w.optString("authenticatorData", ""), w.optString("signature", ""), name, jetzt);
            g = e.grund;
            zaehler = e.zaehler;
        } else if (!passkey && s != null && !req.has("webauthn")) {
            g = SIGNATUR.pruefe(schluessel, WebSitzungRechte.KOFFERRAUM, kid, s.optLong("zeit", -1),
                    s.optString("nonce", ""), s.optString("sig", ""), jetzt);
        } else {
            g = HandySignatur.GRUND_SIGNATUR;
        }
        if (g != null) {
            u.telegram("handy.kofferraum_abgelehnt", name, g);
            return fehler(g);
        }
        if (passkey && zaehler > 0 && !k().zaehlerSetzen(kid, zaehler)) return fehler("speichern");
        BefehlsLog.ereignis("handy.kofferraum_signiert", null, null, null);
        VehicleCommandRouter.TrunkOpenCommand cmd = new VehicleCommandRouter.TrunkOpenCommand();
        CloudPowerGate.Decision d = u.gate(cmd.name());
        if (!d.allowed) {
            u.telegram("handy.kofferraum_abgelehnt", name, d.reasonKey);
            return gateFehler(d);
        }
        JSONObject r = abbilden(u.ausfuehren(cmd), () -> BydDataCollector.ECHO_UNBEKANNT);
        if (r.optBoolean("ok")) u.telegram("handy.kofferraum_ok", name);
        else u.telegram("handy.kofferraum_abgelehnt", name, r.optString("grund"));
        return r;
    }

    /**
     * 0.1.43.28 {@code {aktion:"ladegrenze", prozent}} (Recht „laden“): nur ganze Prozent im Bereich, den das Auto
     * meldet (höchstens 50–100 wie {@code /api/vehicle/charge-cap}); Befehl {@code charge-cap-percent}, nur lokal (SDK).
     */
    static JSONObject ladegrenze(JSONObject req, Umgebung u) throws Exception {
        Object roh = req.opt("prozent");
        int[] b = u.ladegrenzeBereich();
        if (!(roh instanceof Integer || roh instanceof Long)) return fehler("werte");
        long p = ((Number) roh).longValue();
        if (p < b[0] || p > b[1] || p < LADEGRENZE_MIN || p > LADEGRENZE_MAX) {
            return fehler("werte").put("min", b[0]).put("max", b[1]);
        }
        JSONObject o = abbilden(u.ausfuehren(new VehicleCommandRouter.ChargeCapPercentCommand((int) p)),
                () -> BydDataCollector.ECHO_UNBEKANNT);
        return o.put("prozent", (int) p);
    }

    /** Höchste Gültigkeit eines Nähe-Schlüssels. */
    static final int NAEHE_MAX_TAGE = 90;

    /**
     * 0.1.38.8 {@code {aktion:"naehe_anmelden", schluessel, gueltigTage, signatur:{zeit, nonce, sig}}}: zweiter Schlüssel
     * fürs Annähern, gebunden an den Biometrie-Geräteschlüssel (signiert wird {@code naehe_anmelden.<fp>} mit dem
     * Fingerabdruck des neuen Schlüssels). Nur mit Recht und Schalter, nicht für Passkey-Kopplungen (Web-App kann keine
     * Bake senden). Antwort einmalig mit dem Bake-Geheimnis.
     */
    static JSONObject naeheAnmelden(JSONObject req, String kid, Umgebung u, long jetzt) throws Exception {
        String name = k().anzeigeName(kid);
        if (!k().hatRecht(kid, Kopplungen.RECHT_AUFSPERREN) || !u.aktionAn(FahrzeugAktionen.ANNAEHERUNG)) {
            return fehler("nicht_erlaubt");
        }
        String geraet = k().schluessel(kid);
        if (geraet == null || k().istPasskey(kid) || k().nurPasskey(kid)) return fehler(HandySignatur.GRUND_KEIN_GERAET);
        // 0.1.43.29 (HANDY_SCHLUESSEL_PASSIV): Einrichtung hängt am Auto. Der Geräteschlüssel muss beim Koppeln am Auto
        // entstanden oder am Autobildschirm bestätigt sein, sonst könnte ein später (fremd) gemeldeter Schlüssel die
        // Automatik anmelden.
        if (!k().schluesselBesitzer(kid)) return fehler(BesitzerSignatur.GRUND_UNBESTAETIGT);
        String neu = req.optString("schluessel", "");
        java.security.PublicKey pk = HandySignatur.schluessel(neu);
        int tage = req.optInt("gueltigTage", 30);
        if (pk == null || tage < 1 || tage > NAEHE_MAX_TAGE) return fehler("schluessel");
        if (!LIMIT.erlauben(kid, true, jetzt)) return fehler("ratenlimit");
        JSONObject s = req.optJSONObject("signatur");
        String g = s == null ? HandySignatur.GRUND_SIGNATUR : SIGNATUR.pruefe(geraet, naeheZweck(pk), kid,
                s.optLong("zeit", -1), s.optString("nonce", ""), s.optString("sig", ""), jetzt);
        if (g != null) {
            u.telegram("handy.aufsperren_abgelehnt", name, g);
            return fehler(g);
        }
        byte[] bake = new byte[32];
        new java.security.SecureRandom().nextBytes(bake);
        long bis = jetzt + tage * 86_400_000L;
        if (!k().naeheSetzen(kid, neu, bis, Base64.getEncoder().encodeToString(bake))) return fehler("speichern");
        // damit ein fremder Eintrag auffällt (wie beim Geräteschlüssel)
        u.telegram("handy.naehe_schluessel", name);
        return new JSONObject().put("ok", true).put("bake", Base64.getEncoder().encodeToString(bake))
                .put("gueltigBis", bis);
    }

    /** Signierter Zweck der Nähe-Anmeldung: {@code naehe_anmelden.} plus 16 Hex von SHA-256(DER). */
    static String naeheZweck(java.security.PublicKey pk) throws Exception {
        byte[] h = java.security.MessageDigest.getInstance("SHA-256").digest(pk.getEncoded());
        StringBuilder sb = new StringBuilder("naehe_anmelden.");
        for (int i = 0; i < 8; i++) sb.append(String.format("%02x", h[i] & 0xff));
        return sb.toString();
    }

    /** 0.1.38.8 Umgebung der Annäherung; im Test ersetzt. */
    static volatile at.greenchili.surfmate.handy.Annaeherung.Umgebung annaeherungUmgebung;

    private static at.greenchili.surfmate.handy.Annaeherung.Umgebung annaeherung() {
        at.greenchili.surfmate.handy.Annaeherung.Umgebung x = annaeherungUmgebung;
        return x != null ? x : new AnnaeherungEcht();
    }

    /**
     * 0.1.38.8 {@code {aktion:"auto_finden"|"licht"|"warnblinker", bestaetigt:true, an?}} (Recht „signal“, Schalter der
     * Funktion): nur nach der Rückfrage in der App ({@code bestaetigt}); Warnblinker {@code an:false} schaltet aus und
     * braucht keine Rückfrage. Protokoll, Telegram und Push macht {@link FahrzeugAktionen#ausloesen}.
     */
    static JSONObject signal(JSONObject req, String kid, Umgebung u, String aktion) throws Exception {
        VehicleCommandRouter.VehicleCommand cmd;
        if ("auto_finden".equals(aktion)) cmd = new VehicleCommandRouter.FindCarCommand();
        else if ("licht".equals(aktion)) cmd = new VehicleCommandRouter.FlashLightsCommand();
        else {
            Object an = req.has("an") ? req.opt("an") : Boolean.TRUE;
            if (!(an instanceof Boolean)) return fehler("werte");
            cmd = new VehicleCommandRouter.HazardCommand((Boolean) an);
            if (!(Boolean) an) return ergebnis(u, aktion, cmd).put("an", false);
        }
        if (!req.optBoolean("bestaetigt", false)) return fehler(FahrzeugAktionen.GRUND_BESTAETIGUNG);
        VehicleCommandRouter.CommandResult r = u.ausloesen(cmd, k().anzeigeName(kid));
        if (r != null && r.grund != null && r.grund.startsWith("aktion_")) return fehler(r.grund);
        if (r != null && r.outcome == VehicleCommandRouter.Outcome.BLOCKED_DRIVING) {
            CloudPowerGate.Decision d = u.gate(cmd.name());
            if (d != null && !d.allowed) return gateFehler(d);
        }
        return abbilden(r, () -> BydDataCollector.ECHO_UNBEKANNT);
    }

    /**
     * 0.1.21 {@code {aktion:"sitzheizung", sitz:"fahrer"|"beifahrer", stufe:0|1|2}}: über den Router wie das Klima
     * (wach → nur lokal je Sitz; Auto aus → BYD-Cloud nur über CloudPowerGate). Sperrt das Gate den Cloud-Weg, kommt
     * dessen Grund (z. B. {@code auto_laeuft}) statt eines allgemeinen „gate“.
     */
    static JSONObject sitzheizung(JSONObject req, Umgebung u) throws Exception {
        String sitz = req.optString("sitz", "");
        int position = "fahrer".equals(sitz) ? 1 : "beifahrer".equals(sitz) ? 2 : 0;
        Object roh = req.opt("stufe");
        int stufe = roh instanceof Integer || roh instanceof Long ? ((Number) roh).intValue() : -1;
        if (position == 0 || stufe < 0 || stufe > 2) return fehler("werte");
        VehicleCommandRouter.VehicleCommand cmd = u.sitzheizung(position, stufe);
        VehicleCommandRouter.CommandResult r = u.ausfuehren(cmd);
        if (r != null && r.outcome == VehicleCommandRouter.Outcome.BLOCKED_DRIVING) {
            CloudPowerGate.Decision d = u.gate(cmd.name());
            if (d != null && !d.allowed) return gateFehler(d).put("sitz", sitz).put("stufe", stufe);
        }
        JSONObject o = abbilden(r, () -> u.echoSitz(position, stufe));
        return o.put("sitz", sitz).put("stufe", stufe);
    }

    /**
     * 0.1.26 {@code {aktion:"akku_heizen", an:true|false}}: wie {@code /api/vehicle/battery-heat} – nur über die
     * BYD-Cloud (CLOUD_ONLY, also immer durch das CloudPowerGate). Es gibt keine lokale Rückmeldung, daher
     * {@code bestaetigt:false}; den Zustand liest die App aus {@code batteryHeat} in {@code /api/vehicle/state}.
     */
    static JSONObject akkuHeizen(JSONObject req, Umgebung u) throws Exception {
        Object an = req.opt("an");
        if (!(an instanceof Boolean)) return fehler("werte");
        return mitGate(u, "akku_heizen", new VehicleCommandRouter.BatteryHeatCommand((Boolean) an)).put("an", an);
    }

    /**
     * 0.1.26 {@code {aktion:"heizen_stoppen"}}: erst Klima aus, dann Akku heizen aus – immer beide, auch wenn der
     * Zustand unbekannt ist. Cloud nur wie sonst über Router + CloudPowerGate (bei Auto aus erlaubt). Antwort
     * {@code {ok, klima:{…}, akku:{…}}}; {@code ok}, sobald einer der beiden Befehle durchging, sonst der Grund des
     * Klimas (samt {@code einrichten}).
     */
    /**
     * 0.1.43.25 {@code {aktion:"vorheizen_entfrosten", stufe|tempC, minuten 10–30}} bzw. {@code {…, was:"aus"}}: genau ein
     * OPENAIR, erst nach Erfolg und 25 s Entfrosten vorne lokal; scheitert OPENAIR, kein Entfrosten (Grund im Feld
     * {@code fehler}). Aus: Entfrosten aus, dann CLOSEAIR. Recht „klima“ wie {@code klima_an}.
     */
    static JSONObject vorheizenEntfrosten(JSONObject req) throws Exception {
        at.greenchili.surfmate.byd.VorheizenEntfrosten v = at.greenchili.surfmate.byd.VorheizenEntfrosten.laufzeit();
        if ("aus".equals(req.optString("was", ""))) return mitHandyGrund(v.stoppen(), GRUND_PD_AUS);
        double t = at.greenchili.surfmate.byd.KlimaStufe.sdkAusAnfrage(req, "tempC", Double.NaN);
        return mitHandyGrund(v.starten(t, req.optInt("minuten", 20)), null);
    }

    /** 0.1.43.28: Stopp von „Vorheizen + Entfrosten“ ging nicht durch (kein Timer-Hinweis, kein genauerer Grund). */
    static final String GRUND_PD_AUS = "aus_fehlgeschlagen";

    /**
     * 0.1.43.28: Die Handy-Apps lesen bei {@code ok:false} das Feld {@code grund} (Vertrag wie {@link #fehler}). Der Kern
     * von „Vorheizen + Entfrosten“ meldet {@code fehler}; der genauere Router-Grund (z. B. Gast abgelehnt) bleibt vorn.
     */
    static JSONObject mitHandyGrund(JSONObject r, String ersatz) throws Exception {
        if (r == null || r.optBoolean("ok", false) || r.has("grund")) return r;
        String g = r.optString("fehler", "");
        if (g.isEmpty()) g = ersatz;
        if (g != null && !g.isEmpty()) r.put("grund", g);
        return r;
    }

    static JSONObject heizenStoppen(Umgebung u) throws Exception {
        at.greenchili.surfmate.byd.VorheizenEntfrosten.vorKlimaAusFallsAktiv();   // 0.1.43.25: Entfrosten zuerst aus
        // 0.1.38.8: bei laufender Fern-Sitzung muss der Stopp über die Cloud gehen (lokal schläft das Auto und nimmt ihn nicht an)
        String weg = at.greenchili.surfmate.byd.StoppKnopf.stoppWeg(u.autoSchlaeft(), u.fernKlimaAktiv());
        // schläft das Auto und läuft keine Fern-Sitzung: kein lokaler Befehl (weckt Auto und Display), nichts zu stoppen
        VehicleCommandRouter.VehicleCommand aus = at.greenchili.surfmate.byd.StoppKnopf.WEG_NICHTS.equals(weg) ? null
                : u.fernKlimaAktiv() || at.greenchili.surfmate.byd.StoppKnopf.WEG_CLOUD.equals(weg)
                ? new VehicleCommandRouter.ClimateRemoteOffCommand() : new VehicleCommandRouter.ClimateOffCommand();
        JSONObject klima = aus == null ? fehler("nichts_zu_stoppen").put("weg", "nichts") : mitGate(u, "klima_aus", aus);
        klima = timerStattFehler(klima, u.fernJson(), u.jetzt());
        JSONObject akku = mitGate(u, "akku_heizen", new VehicleCommandRouter.BatteryHeatCommand(false));
        JSONObject o = klima.optBoolean("ok") || akku.optBoolean("ok")
                ? new JSONObject().put("ok", true)
                : new JSONObject(klima.toString());
        return o.put("klima", klima).put("akku", akku);
    }

    /**
     * 0.1.43.25: Scheitert ein Klima-Aus (Tor zu, Zustand unklar) während eine Fern-Sitzung laut Befehl läuft, ist das kein
     * Fehler: die Cloud schaltet zum Ende der Laufzeit von selbst ab. Statt der Fehlermeldung {@code ok:true,
     * gesendet:false, timer:{uhrzeit, restMinuten, text}} – kein Fehlerton, kein Wiederholversuch. Das Tor bleibt unverändert.
     */
    static JSONObject timerStattFehler(JSONObject r, JSONObject fern, long jetzt) throws Exception {
        if (r == null || r.optBoolean("ok", false)) return r;
        JSONObject t = at.greenchili.surfmate.byd.FernKlima.timer(fern, jetzt, null);
        if (t == null) return r;
        JSONObject o = new JSONObject().put("ok", true).put("gesendet", false).put("timer", t)
                .put("text", t.optString("text"));
        if (r.has("fehler")) o.put("gesperrt", r.opt("fehler"));
        return o;
    }

    /** Router ausführen; sperrt das Gate den Cloud-Weg, dessen Grund (z. B. auto_laeuft) statt „gate“. */
    private static JSONObject mitGate(Umgebung u, String aktion, VehicleCommandRouter.VehicleCommand cmd)
            throws Exception {
        VehicleCommandRouter.CommandResult r = u.ausfuehren(cmd);
        if (r != null && r.outcome == VehicleCommandRouter.Outcome.BLOCKED_DRIVING) {
            CloudPowerGate.Decision d = u.gate(cmd.name());
            if (d != null && !d.allowed) return gateFehler(d);
        }
        return abbilden(r, () -> u.echo(aktion));
    }

    /** Router ausführen und das Ergebnis vertragsgemäß abbilden; Erfolg ohne Echo = bestaetigt:false. */
    static JSONObject ergebnis(Umgebung u, String aktion, VehicleCommandRouter.VehicleCommand cmd) throws Exception {
        return abbilden(u.ausfuehren(cmd), () -> u.echo(aktion));
    }

    private static JSONObject abbilden(VehicleCommandRouter.CommandResult r, java.util.function.IntSupplier echo)
            throws Exception {
        if (r == null) return fehler("fehlgeschlagen");
        switch (r.outcome) {
            case SUCCESS: {
                String weg = r.path == VehicleCommandRouter.Path.SDK
                        || r.path == VehicleCommandRouter.Path.CLOUD_THEN_SDK ? "lokal" : "cloud";
                boolean bestaetigt = echo.getAsInt() == BydDataCollector.ECHO_OK;
                return new JSONObject().put("ok", true).put("weg", weg).put("bestaetigt", bestaetigt);
            }
            case BLOCKED_DRIVING:
                return fehler("gate");
            case RATE_LIMITED:
                return fehler("ratenlimit_cloud");
            case AUTH_REQUIRED:
                // 0.1.20 P5: Auto aus + keine BYD-Cloud → eigener Grund samt Klartext (Cockpit/Handy zeigen ihn an)
                if (VehicleCommandRouter.CommandResult.GRUND_CLOUD_NICHT_EINGERICHTET.equals(r.grund)) {
                    return fehler(VehicleCommandRouter.CommandResult.GRUND_CLOUD_NICHT_EINGERICHTET)
                            .put("text", r.displayMessage).put("einrichten", "/byd-cloud.html");
                }
                return fehler("kein_cloud_konto");
            case NOT_SUPPORTED:
                return fehler("nicht_unterstuetzt");
            case VEHICLE_UNREACHABLE:
                return fehler("cloud_nicht_erreichbar");   // BYD-Cloud, nicht „Auto offline“
            default:
                // 0.1.43.24: Kontoart-Ablehnung der BYD-Cloud (z. B. Gast-Konto, 1001) mit klarem Grund samt Text
                if (at.greenchili.surfmate.byd.cloud.BydKontoArt.istBefehlsGrund(r.grund)) {
                    return fehler(r.grund).put("text", r.displayMessage);
                }
                return fehler("fehlgeschlagen");
        }
    }

    private static JSONObject gateFehler(CloudPowerGate.Decision d) throws Exception {
        String key = d.reasonKey == null ? CloudPowerGate.REASON_STATE_UNKNOWN : d.reasonKey;
        JSONObject f = fehler(key);
        // „Auto läuft“ ist für die App der häufigste Fall (Vertrag: auto_laeuft)
        if (CloudPowerGate.REASON_CAR_ON.equals(key)) f.put("grund", "auto_laeuft").put("gate", key);
        return f;
    }

    // ------------------------------------------------------------------ §4 Push

    static JSONObject push(JSONObject req, String kid) throws Exception {
        if (!k().hatRecht(kid, Kopplungen.RECHT_PUSH)) return fehler("nicht_erlaubt");
        String endpoint = req.optString("endpoint", "");
        if (!endpoint.startsWith("https://") || endpoint.length() > 1000) return fehler("endpoint");
        byte[] p256dh, auth;
        try {
            p256dh = Base64.getUrlDecoder().decode(ohnePadding(req.optString("p256dh", "")));
            auth = Base64.getUrlDecoder().decode(ohnePadding(req.optString("auth", "")));
        } catch (Exception e) {
            return fehler("schluessel");
        }
        if (p256dh.length != 65 || auth.length != 16) return fehler("schluessel");
        Umgebung u = umgebung;
        String alt = k().pushId(kid);
        if (alt != null) u.pushEntfernen(alt);   // ein Abo je Kopplung
        String label = req.optString("label", "Handy-App");
        String id = u.pushAnlegen(endpoint, p256dh, auth, label.length() > 40 ? label.substring(0, 40) : label);
        if (id == null || !k().pushSetzen(kid, id)) return fehler("speichern");
        return new JSONObject().put("ok", true);
    }

    static JSONObject pushAus(String kid) throws Exception {
        String alt = k().pushId(kid);
        if (alt != null) umgebung.pushEntfernen(alt);
        k().pushSetzen(kid, null);
        return new JSONObject().put("ok", true);
    }

    private static String ohnePadding(String s) {
        return s.replace("=", "").trim();
    }

    static JSONObject fehler(String grund) {
        JSONObject o = new JSONObject();
        try {
            o.put("ok", false).put("grund", grund);
        } catch (Exception ignored) { }
        return o;
    }

    // ------------------------------------------------------------------ echte Umgebung

    /**
     * 0.1.38.8 Echte Umgebung der Annäherung. Hier (und nur hier) entsteht der Aufsperr-Befehl aus der Freigabe der
     * Nähe-Signatur; er läuft durch {@link FahrzeugAktionen#ausloesen} (Quelle Annäherung) und das CloudPowerGate.
     */
    static final class AnnaeherungEcht implements at.greenchili.surfmate.handy.Annaeherung.Umgebung {
        public long jetzt() { return System.currentTimeMillis(); }

        public double[] autoPosition() {
            at.greenchili.surfmate.monitor.GpsMonitor g = at.greenchili.surfmate.monitor.GpsMonitor.getInstance();
            if (g == null || !g.hasLocation()) return null;
            return new double[] {g.getLatitude(), g.getLongitude(), g.getAccuracy()};
        }

        public boolean autoAus() {
            CloudPowerGate.Decision d = CloudPowerGate.evaluateLive(VehicleCommandRouter.HandyUnlockCommand.NAME);
            return d != null && d.allowed;
        }

        public int schloss() {
            int s = BydDataCollector.getInstance().readDoorLockState();
            return s == BydDataCollector.DOOR_STATE_LOCK ? 1 : s == BydDataCollector.DOOR_STATE_UNLOCK ? 0 : -1;
        }

        public boolean waechterEreignis() {
            return at.greenchili.surfmate.daemon.CameraDaemon.waechterNimmtAuf();
        }

        public JSONObject bleSuchen(java.util.List<String> baken) {
            String cmd = at.greenchili.surfmate.ble.BleNaehe.amBefehl(baken);
            if (cmd == null) return null;
            try {
                Process pr = new ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).start();
                java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
                Thread wache = new Thread(() -> {
                    try {
                        if (!pr.waitFor(25, java.util.concurrent.TimeUnit.SECONDS)) pr.destroyForcibly();
                    } catch (InterruptedException ignored) { }
                }, "BleNaehe-Wache");
                wache.setDaemon(true);
                wache.start();
                try (java.io.InputStream in = pr.getInputStream()) {
                    byte[] buf = new byte[2048];
                    int n;
                    while ((n = in.read(buf)) != -1) b.write(buf, 0, n);
                }
                return at.greenchili.surfmate.ble.BleNaehe.ausAmAusgabe(new String(b.toByteArray(),
                        java.nio.charset.StandardCharsets.UTF_8));
            } catch (Exception e) {
                return null;
            }
        }

        public int tuerOffen() {
            return BydDataCollector.getInstance().readTuerenOffen();
        }

        public VehicleCommandRouter.CommandResult aufsperren(HandySignatur.Freigabe f, String wer) {
            return FahrzeugAktionen.ausloesen(new VehicleCommandRouter.HandyUnlockCommand(f),
                    FahrzeugAktionen.QUELLE_ANNAEHERUNG, wer, false, VehicleCommandRouter.getInstance()::execute);
        }

        public VehicleCommandRouter.CommandResult zusperren() {
            return VehicleCommandRouter.getInstance().execute(new VehicleCommandRouter.LockCommand());
        }

        public void melden(String telegramKey, String pushKey, Object... args) {
            FahrzeugAktionen.melden(telegramKey, pushKey, args);
        }

        public void spaeter(Runnable r) {
            Thread t = new Thread(r, "Annaeherung");
            t.setDaemon(true);
            t.start();
        }

        public void warte(long ms) throws InterruptedException {
            Thread.sleep(ms);
        }
    }

    static final class Echt implements Umgebung {
        public VehicleCommandRouter.CommandResult ausfuehren(VehicleCommandRouter.VehicleCommand cmd) {
            return VehicleCommandRouter.getInstance().execute(cmd);
        }

        public CloudPowerGate.Decision gate(String befehl) {
            return CloudPowerGate.evaluateLive(befehl);
        }

        public int echo(String aktion) {
            BydDataCollector c = BydDataCollector.getInstance();
            switch (aktion) {
                case "klima_an":
                    return BydDataCollector.warteAufEcho(c::readAcPowerNow, 1, 2_000L, 250L);
                case "klima_aus":
                    return BydDataCollector.warteAufEcho(c::readAcPowerNow, 0, 2_000L, 250L);
                case "zusperren":
                    return BydDataCollector.warteAufEcho(() -> schloss(c), 1, 15_000L, 500L);
                case "aufsperren":
                    return BydDataCollector.warteAufEcho(() -> schloss(c), 0, 15_000L, 500L);
                default:
                    return BydDataCollector.ECHO_UNBEKANNT;
            }
        }

        /** 1 = zu, 0 = offen, −1 = nicht lesbar. */
        private static int schloss(BydDataCollector c) {
            int s = c.readDoorLockState();
            return s == BydDataCollector.DOOR_STATE_LOCK ? 1 : s == BydDataCollector.DOOR_STATE_UNLOCK ? 0 : -1;
        }

        public void telegram(String key, Object... args) {
            try {
                at.greenchili.surfmate.telegram.TelegramNotifier.sendMessage(
                        at.greenchili.surfmate.telegram.TelegramMessages.get(key, args), "CRITICAL");
            } catch (Throwable ignored) { }
        }

        public String pushAnlegen(String endpoint, byte[] p256dh, byte[] auth, String label) {
            return NotificationApiHandler.handyAboAnlegen(endpoint, p256dh, auth, label);
        }

        public void pushEntfernen(String id) {
            NotificationApiHandler.handyAboEntfernen(id);
        }

        public long jetzt() {
            return System.currentTimeMillis();
        }

        @Override
        public VehicleCommandRouter.VehicleCommand sitzheizung(int position, int stufe) {
            // wie VehicleControlApiHandler (Sitz-Route): Cloud-Grundlage nur aus frischem, vollständigem Zustand
            at.greenchili.surfmate.byd.BydVehicleData snap = BydDataCollector.getInstance().getData();
            if (!VehicleCommandRouter.hasFreshCompleteSeatState(snap)) {
                return Umgebung.super.sitzheizung(position, stufe);
            }
            int[] z = {snap.seatHeat[0], snap.seatCool[0], snap.seatHeat[1], snap.seatCool[1]};
            z[position == 1 ? 0 : 2] = stufe;
            return new VehicleCommandRouter.SeatHeatCommand(position, stufe, z[0], z[1], z[2], z[3], true,
                    snap.seatClimateAtMs);
        }

        @Override
        public int echoSitz(int position, int stufe) {
            BydDataCollector c = BydDataCollector.getInstance();
            return BydDataCollector.warteAufEcho(() -> c.readSeatClimateNow(true, position), stufe, 2_000L, 250L);
        }
    }
}
