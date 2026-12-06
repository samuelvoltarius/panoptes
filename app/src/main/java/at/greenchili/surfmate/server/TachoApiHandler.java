package at.greenchili.surfmate.server;

import at.greenchili.surfmate.tacho.DiLink5TachoAbnahme;
import at.greenchili.surfmate.tacho.TachoAnsicht;
import at.greenchili.surfmate.tacho.TachoAuswahl;
import at.greenchili.surfmate.tacho.TachoEigen;
import at.greenchili.surfmate.tacho.TachoRueckmeldung;
import at.greenchili.surfmate.tacho.TachoTeilen;
import at.greenchili.surfmate.tacho.TachoFaehigkeit;
import at.greenchili.surfmate.tacho.TachoNaviApp;

import org.json.JSONObject;

import java.io.OutputStream;
import java.net.URLDecoder;

/**
 * Fähigkeitstest und paketbezogene App-Freigabe fuer das Fahrerdisplay.
 *
 * <ul>
 *   <li>{@code GET  /api/tacho/faehigkeit} – nur lesend, nur im Stand; mit {@code text} zum Kopieren.</li>
 *   <li>{@code GET  /api/tacho/navi} – Schalter, gewählte App, startbare Apps und Freigaben.</li>
 *   <li>{@code GET  /api/tacho/dilink5-abnahme?paket=...} – nur lesender, nicht startbarer
 *       Messvertrag fuer eine spaetere physische DiLink-5-Abnahme.</li>
 *   <li>{@code PUT  /api/tacho/navi} {@code {an, paket}} – Ausschalten immer, Einschalten nur im Stand und
 *       nur fuer eine zuvor in P gepruefte und freigegebene App.</li>
 *   <li>{@code POST /api/tacho/navi/probe} {@code {paket}} – 20 s im Stand, dann von selbst zurück.</li>
 *   <li>{@code POST /api/tacho/rueckmeldung} {@code {einwilligung: true, text}} – Tacho-Test-Ergebnis
 *       ueber „Fehler melden“; nur mit Einwilligung und nur exakt der gezeigte Text.</li>
 *   <li>{@code PUT  /api/tacho/navi/hinweis} {@code {verstanden: true}} – einmaliger Hinweis vor der
 *       ersten Probe bzw. dem ersten Start.</li>
 *   <li>{@code PUT  /api/tacho/ansicht} {@code {design}} – Design der Panoptes-Tacho-Ansicht.</li>
 *   <li>{@code GET/PUT /api/tacho/eigen} {@code {eigen, waehlen}}, {@code POST /api/tacho/eigen/pruefen}, 0.1.43.30 {@code POST /api/tacho/eigen/link} {@code {link}} (Galerie, nichts speichern)
 *       {@code {text}} – 0.1.41 „Tacho gestalten“ ({@link TachoEigen}); speichern nur im Stand.</li>
 *   <li>{@code GET/PUT /api/tacho/groesse} {@code {profil: 0|29|31|30}} – „Größe im Fahrerdisplay“ (0.1.38.11),
 *       setzen nur im Stand, zeigt die Größe sofort ({@link at.greenchili.surfmate.tacho.TachoGroesse}).</li>
 *   <li>{@code GET  /api/tacho/auswahl}, {@code POST /api/tacho/auswahl} {@code {id}} – „Was zeigt der
 *       Tacho?“: Designs, Navi- und freigegebene Apps, {@code normal} ({@link TachoAuswahl}).</li>
 *   <li>{@code GET/POST /api/tacho/sicht} {@code {antwort: ja|nein|unbekannt}}, {@code POST /api/tacho/sicht/neu},
 *       {@code POST /api/tacho/sicht/tester} {@code {an}} (gerätegebunden, startet die Probe),
 *       {@code POST /api/tacho/sicht/hinweis} (einmaliger „pausiert“-Hinweis gesehen) – 0.1.43.20 Kohorten-Gate und Pflichtfrage
 *       „Warnleuchten und Tempo sichtbar?“ ({@link at.greenchili.surfmate.tacho.TachoSicht}); nein/Frist → 18 → 0.</li>
 *   <li>{@code GET/PUT /api/tacho/abschnitte} {@code {links, mitte, rechts, waehlen}} – 0.1.43.28 „3 Abschnitte“
 *       ({@link at.greenchili.surfmate.tacho.TachoAbschnitte}); speichern nur im Stand.</li>
 *   <li>{@code GET/PUT /api/tacho/optionen} – 0.1.43.28 Warnhervorhebung je Warnung, Tacho am Mittelbildschirm (Standard aus),
 *       Kartenstil auto/tag/nacht ({@link at.greenchili.surfmate.tacho.TachoOptionen}); {@code POST /api/tacho/mitte/oeffnen}.</li>
 *   <li>{@code GET/PUT /api/tacho/seite} {@code {seite: tacho|umgebung|steigung|navi|weiter, umgebung}} – P2 Seiten-Reiter
 *       des Designs „Zwilling“ ({@link at.greenchili.surfmate.tacho.TachoSeiten}); Regeln nur {@code seite}.</li>
 *   <li>{@code PUT  /api/tacho/navi/warnleuchten} {@code {frei: ja|nein, paket}} – Antwort nach
 *       der Probe oder paketbezogener Widerruf.</li>
 * </ul>
 * Nur Login/lokal, nie Kopplungs-Zugänge. An einen Server geht nur die Tacho-Rueckmeldung, und nur
 * nach ausdruecklicher Einwilligung je Sendung.
 */
public final class TachoApiHandler {

    /** Gemeinsame Auswahl fuer Web, Handy-Apps und Cockpit (Vertrag TACHO_AUSWAHL_API.md). */
    public static final String AUSWAHL = "/api/tacho/auswahl";

    private TachoApiHandler() {}

    public static boolean handle(String method, String path, String body, OutputStream out) throws Exception {
        String p = path;
        int q = p.indexOf('?');
        if (q >= 0) p = p.substring(0, q);
        if (!p.startsWith("/api/tacho/")) return false;
        if (AuthMiddleware.isExternRequest() && !kopplungDarf(p)) {
            HttpResponse.sendJson(out, 403, "{\"ok\":false,\"grund\":\"nur_mit_login\"}");
            return true;
        }
        JSONObject in = parse(body);

        if (p.equals("/api/tacho/faehigkeit") && method.equals("GET")) {
            String bewegung = bewegungsGrund();
            if (bewegung != null) {
                HttpResponse.sendJson(out, 409, new JSONObject().put("success", false)
                        .put("grund", "nur_im_stand").put("detail", bewegung).toString());
                return true;
            }
            JSONObject r = TachoFaehigkeit.bewerte(TachoFaehigkeit.erhebe());
            r.put("text", TachoFaehigkeit.alsText(r));
            r.put("rueckmeldung", TachoRueckmeldung.text(r));
            HttpResponse.sendJson(out, r.toString());
            return true;
        }
        if (p.equals("/api/tacho/rueckmeldung") && method.equals("POST")) {
            // Nur mit Einwilligung fuer genau diese Sendung und nur exakt der gezeigte Text.
            String aktuell = TachoRueckmeldung.text(TachoFaehigkeit.bewerte(TachoFaehigkeit.erhebe()));
            JSONObject r = TachoRueckmeldung.senden(in.opt("einwilligung"), in.optString("text", ""),
                    aktuell, RueckmeldungApiHandler::sendeTachoTest);
            String grund = r.optString("grund");
            int status = r.optBoolean("ok") ? 200 : "keine_einwilligung".equals(grund) ? 400
                    : "vorschau_alt".equals(grund) ? 409 : "zuviel".equals(r.optString("stand")) ? 429 : 502;
            HttpResponse.sendJson(out, status, r.toString());
            return true;
        }
        // 0.1.37 „Was zeigt der Tacho?“: eine Auswahl aus Designs, Navi- und freigegebenen Apps.
        if (p.equals(AUSWAHL) && method.equals("GET")) {
            HttpResponse.sendJson(out, TachoAuswahl.liste().toString());
            return true;
        }
        if (p.equals(AUSWAHL) && (method.equals("PUT") || method.equals("POST"))) {
            JSONObject r = TachoAuswahl.waehle(in.optString("id", ""));
            HttpResponse.sendJson(out, r.optBoolean("ok") ? 200
                    : "ungueltige_auswahl".equals(r.optString("grund")) ? 400 : 409, r.toString());
            return true;
        }
        // 0.1.38.11 „Größe im Fahrerdisplay“: lesen jederzeit, setzen nur im Stand (sendet sofort ans Fahrerdisplay)
        if (p.equals("/api/tacho/groesse") && method.equals("GET")) {
            HttpResponse.sendJson(out, at.greenchili.surfmate.tacho.TachoGroesse.stand().toString());
            return true;
        }
        if (p.equals("/api/tacho/groesse") && (method.equals("PUT") || method.equals("POST"))) {
            String bewegung = bewegungsGrund();
            if (bewegung != null) {
                HttpResponse.sendJson(out, 409, new JSONObject().put("ok", false)
                        .put("grund", "nur_im_stand").put("detail", bewegung).toString());
                return true;
            }
            JSONObject r = at.greenchili.surfmate.tacho.TachoGroesse.setze(in.optInt("profil", -1));
            HttpResponse.sendJson(out, r.optBoolean("ok") ? 200 : 400, r.toString());
            return true;
        }
        // 0.1.43.20 (P3/P4): Kohorten-Gate und Pflichtfrage „Warnleuchten und Tempo sichtbar?“. Nur am Auto bzw.
        // mit Login (Kopplungen oben abgewiesen, Handy-Web per WebHandyGuard): antworten soll, wer den Tacho sieht.
        if (p.equals("/api/tacho/sicht") && method.equals("GET")) {
            // Die Seiten fragen alle paar Sekunden; ohne offene Frage nichts erheben (kein Hash, kein dumpsys).
            if (!path.contains("voll=1") && !at.greenchili.surfmate.tacho.TachoSicht.offen()) {
                HttpResponse.sendJson(out, "{\"ok\":true,\"offen\":false}");
                return true;
            }
            at.greenchili.surfmate.tacho.TachoKohorte.Schluessel k =
                    at.greenchili.surfmate.tacho.TachoKohorte.schluessel();
            JSONObject r = at.greenchili.surfmate.tacho.TachoSicht.stand(k.id());
            JSONObject kohorte = at.greenchili.surfmate.tacho.TachoKohorte.stand();
            r.put("ok", true).put("kohorte", kohorte);
            if (path.contains("voll=1")) {
                // Tester-Knopf nur, wenn das Auto eine Projektion anbietet und nicht in der Liste steht.
                JSONObject plattform = TachoFaehigkeit.bewerte(TachoFaehigkeit.erhebe()).optJSONObject("plattform");
                at.greenchili.surfmate.tacho.TachoKohorte.Urteil u =
                        at.greenchili.surfmate.tacho.TachoKohorte.urteil();
                r.put("testerAngebot", at.greenchili.surfmate.tacho.TachoKohorte.testerAngebot(plattform))
                        .put("testerAktiv", at.greenchili.surfmate.tacho.TachoSicht.testerFreigabe(k.id()))
                        .put("inListe", at.greenchili.surfmate.tacho.TachoKohorte.inListe())
                        .put("pausiertHinweis", at.greenchili.surfmate.tacho.TachoSicht.pausiertHinweisFaellig(
                                at.greenchili.surfmate.tacho.TachoSicht.bisherGenutzt(), u));
            }
            HttpResponse.sendJson(out, r.toString());
            return true;
        }
        if (p.equals("/api/tacho/sicht") && (method.equals("PUT") || method.equals("POST"))) {
            JSONObject r = at.greenchili.surfmate.tacho.TachoSicht.beantworte(in.optString("antwort", ""));
            HttpResponse.sendJson(out, r.optBoolean("ok") ? 200
                    : "ungueltige_antwort".equals(r.optString("grund")) ? 400 : 409, r.toString());
            return true;
        }
        if (p.equals("/api/tacho/sicht/neu") && method.equals("POST")) {
            String bewegung = bewegungsGrund();
            if (bewegung != null) {
                HttpResponse.sendJson(out, 409, new JSONObject().put("ok", false)
                        .put("grund", "nur_im_stand").put("detail", bewegung).toString());
                return true;
            }
            JSONObject r = at.greenchili.surfmate.tacho.TachoSicht.zuruecksetzen(
                    at.greenchili.surfmate.tacho.TachoKohorte.schluessel().id());
            HttpResponse.sendJson(out, r.toString());
            return true;
        }
        if (p.equals("/api/tacho/sicht/tester") && (method.equals("PUT") || method.equals("POST"))) {
            boolean an = in.optBoolean("an", false);
            if (an && bewegungsGrund() != null) {
                HttpResponse.sendJson(out, 409, "{\"ok\":false,\"grund\":\"nur_im_stand\"}");
                return true;
            }
            String id = at.greenchili.surfmate.tacho.TachoKohorte.schluessel().id();
            boolean ok = at.greenchili.surfmate.tacho.TachoSicht.setzeTesterFreigabe(an, id);
            JSONObject r = new JSONObject().put("ok", ok).put("an", an);
            // Gleich danach prüfen: Probe-Projektion, das Gate öffnet die Pflichtfrage.
            if (ok && an) r.put("pruefung", at.greenchili.surfmate.tacho.TachoSicht.starteSichtprobe(id));
            if (!an) at.greenchili.surfmate.tacho.TachoNaviApp.tachoNormal();
            HttpResponse.sendJson(out, r.toString());
            return true;
        }
        if (p.equals("/api/tacho/sicht/hinweis") && method.equals("POST")) {
            HttpResponse.sendJson(out, new JSONObject()
                    .put("ok", at.greenchili.surfmate.tacho.TachoSicht.pausiertGesehen()).toString());
            return true;
        }
        // 0.1.37 „Tacho wieder normal“, ab 0.1.43.20 „Zurück zur BYD-Anzeige“: stoppt jede Projektion (App,
        // Spiegel, Karte) und schickt 18 → 0, Instrumentenanzeige zurueck.
        if (p.equals("/api/tacho/normal") && method.equals("POST")) {
            HttpResponse.sendJson(out, TachoNaviApp.tachoNormal().toString());
            return true;
        }
        // 0.1.37 „auch beim Fahren“ je App: eigener Haftungshinweis, dann Option setzen. Nur mit Login
        // (Kopplungen oben abgewiesen, Handy-Web per WebHandyGuard, Automation/KI nicht in der Erlaubnisliste).
        if (p.equals("/api/tacho/navi/fahrt/hinweis") && (method.equals("PUT") || method.equals("POST"))) {
            JSONObject r = TachoNaviApp.fahrtHinweisBestaetigen(in.optString("version", ""));
            HttpResponse.sendJson(out, r.optBoolean("ok") ? 200 : 400, r.toString());
            return true;
        }
        if (p.equals("/api/tacho/navi/fahrt") && (method.equals("PUT") || method.equals("POST"))) {
            JSONObject r = TachoNaviApp.setzeFahrt(in.optString("paket", ""), in.optBoolean("an", false));
            HttpResponse.sendJson(out, r.optBoolean("ok") ? 200 : 409, r.toString());
            return true;
        }
        if (p.equals("/api/tacho/navi/hinweis") && (method.equals("PUT") || method.equals("POST"))) {
            if (!in.optBoolean("verstanden", false)) {
                HttpResponse.sendJson(out, 400, "{\"ok\":false,\"grund\":\"verstanden_noetig\"}");
                return true;
            }
            HttpResponse.sendJson(out, TachoNaviApp.hinweisBestaetigen().toString());
            return true;
        }
        if (p.equals("/api/tacho/ansicht") && (method.equals("PUT") || method.equals("POST"))) {
            boolean ok = TachoAnsicht.setzeDesign(in.optString("design", ""));
            HttpResponse.sendJson(out, ok ? 200 : 400, new JSONObject().put("ok", ok)
                    .put("design", TachoAnsicht.design()).toString());
            return true;
        }
        // 0.1.41 „Tacho gestalten“: lesen jederzeit; speichern nur im Stand und nur geprueft (TachoEigen.pruefen).
        if (p.equals("/api/tacho/eigen") && method.equals("GET")) {
            JSONObject e = TachoEigen.gespeichert();
            HttpResponse.sendJson(out, new JSONObject().put("ok", true).put("gespeichert", e != null)
                    .put("eigen", e != null ? e : TachoEigen.standard())
                    .put("standard", TachoEigen.standard())
                    .put("imStand", bewegungsGrund() == null).toString());
            return true;
        }
        if (p.equals("/api/tacho/eigen/pruefen") && method.equals("POST")) {
            // Nur pruefen (Datei-Import), nichts speichern: geht auch in Fahrt, aendert nichts.
            TachoEigen.Ergebnis e = TachoEigen.pruefenText(in.optString("text", ""));
            if (e == null) {
                HttpResponse.sendJson(out, 400, "{\"ok\":false,\"grund\":\"datei_ungueltig\"}");
                return true;
            }
            HttpResponse.sendJson(out, new JSONObject().put("ok", true).put("eigen", e.eigen)
                    .put("warnungen", new org.json.JSONArray(e.warnungen)).toString());
            return true;
        }
        if (p.startsWith(at.greenchili.surfmate.tacho.TachoHandyDesign.RUECKFRAGE_PRAEFIX) && method.equals("POST")) {
            // 0.1.43.31 Knopf der Meldung „Neues Tacho-Design vom Handy“: Rückgängig (ablehnen) bzw. Behalten (erlauben).
            // Nur Login bzw. Autobildschirm: Kopplungen weist kopplungDarf oben ab, Handy-Web sperrt WebHandyGuard.
            at.greenchili.surfmate.tacho.TachoHandyDesign.Antwort a =
                    at.greenchili.surfmate.tacho.TachoHandyDesign.get().rueckfrage(p);
            HttpResponse.sendJson(out, a.status, a.json.toString());
            return true;
        }
        if (p.equals("/api/tacho/eigen/link") && method.equals("POST")) {
            // 0.1.43.30 Design aus der Galerie (Link, Kennung, QR): strenger pruefen als die Datei, nichts speichern.
            // Abruf nur HTTPS von der festen Erlaubt-Liste (TachoTeilen); ein Link mit dem Design im Anker braucht kein Netz.
            TachoTeilen.Antwort a = TachoTeilen.laden(in.optString("link", ""), TachoTeilen.NETZ);
            HttpResponse.sendJson(out, a.ok() ? 200 : 400, a.alsJson().toString());
            return true;
        }
        // 0.1.43.9 (T2) App-Fenster im Tacho: nur lesen (Zustand, Grund, ob das Auto Fenster kann). Gesteuert wird es
        // ausschliesslich ueber das gespeicherte Design und den Takt der Tacho-Ansicht.
        if (p.equals("/api/tacho/appfenster") && method.equals("GET")) {
            HttpResponse.sendJson(out, at.greenchili.surfmate.tacho.TachoAppFenster.status().put("ok", true)
                    .put("imStand", bewegungsGrund() == null).toString());
            return true;
        }
        // 0.1.42 (T3) Kamera-/Video-Ansicht im Tacho: lesen jederzeit; einschalten nur im Stand, ausschalten immer.
        if (p.equals("/api/tacho/kamera") && method.equals("GET")) {
            HttpResponse.sendJson(out, new JSONObject().put("ok", true)
                    .put("wahl", at.greenchili.surfmate.tacho.TachoKameraAnsicht.wahl().json())
                    .put("imStand", bewegungsGrund() == null).toString());
            return true;
        }
        if (p.equals("/api/tacho/kamera") && (method.equals("PUT") || method.equals("POST"))) {
            String grund = at.greenchili.surfmate.tacho.TachoKameraAnsicht.speichern(in, bewegungsGrund() == null);
            HttpResponse.sendJson(out, grund == null ? 200 : ("nur_im_stand".equals(grund) ? 409 : 400),
                    new JSONObject().put("ok", grund == null).put("grund", grund == null ? "" : grund)
                            .put("wahl", at.greenchili.surfmate.tacho.TachoKameraAnsicht.wahl().json()).toString());
            return true;
        }
        if (p.equals("/api/tacho/eigen") && (method.equals("PUT") || method.equals("POST"))) {
            String bewegung = bewegungsGrund();
            if (bewegung != null) {
                HttpResponse.sendJson(out, 409, new JSONObject().put("ok", false)
                        .put("grund", "nur_im_stand").put("detail", bewegung).toString());
                return true;
            }
            TachoEigen.Ergebnis e = TachoEigen.pruefen(in.optJSONObject("eigen"));
            if (e == null) {
                HttpResponse.sendJson(out, 400, "{\"ok\":false,\"grund\":\"datei_ungueltig\"}");
                return true;
            }
            boolean ok = TachoEigen.speichern(e.eigen);
            if (ok && in.optBoolean("waehlen", false)) ok = TachoAnsicht.setzeDesign(TachoEigen.NAME);
            HttpResponse.sendJson(out, ok ? 200 : 500, new JSONObject().put("ok", ok)
                    .put("grund", ok ? "" : "nicht_gespeichert").put("eigen", e.eigen)
                    .put("warnungen", new org.json.JSONArray(e.warnungen)).toString());
            return true;
        }
        // 0.1.43.28 (Punkt 3) „3 Abschnitte“: lesen jederzeit; speichern nur im Stand und nur geprueft (TachoAbschnitte).
        if (p.equals("/api/tacho/abschnitte") && method.equals("GET")) {
            at.greenchili.surfmate.tacho.TachoAbschnitte.Wahl w = at.greenchili.surfmate.tacho.TachoAbschnitte.aktuell();
            HttpResponse.sendJson(out, new JSONObject().put("ok", true)
                    .put("gespeichert", at.greenchili.surfmate.tacho.TachoAbschnitte.gespeichert() != null)
                    .put("wahl", w.json())
                    .put("liste", new org.json.JSONArray(at.greenchili.surfmate.tacho.TachoAbschnitte.WAHL))
                    .put("gewaehlt", at.greenchili.surfmate.tacho.TachoAbschnitte.NAME.equals(TachoAnsicht.design()))
                    .put("imStand", bewegungsGrund() == null).toString());
            return true;
        }
        if (p.equals("/api/tacho/abschnitte") && (method.equals("PUT") || method.equals("POST"))) {
            String bewegung = bewegungsGrund();
            if (bewegung != null) {
                HttpResponse.sendJson(out, 409, new JSONObject().put("ok", false)
                        .put("grund", "nur_im_stand").put("detail", bewegung).toString());
                return true;
            }
            at.greenchili.surfmate.tacho.TachoAbschnitte.Wahl w = at.greenchili.surfmate.tacho.TachoAbschnitte.pruefen(in);
            boolean ok = at.greenchili.surfmate.tacho.TachoAbschnitte.speichern(w);
            if (ok && in.optBoolean("waehlen", false)) ok = TachoAnsicht.setzeDesign(at.greenchili.surfmate.tacho.TachoAbschnitte.NAME);
            HttpResponse.sendJson(out, ok ? 200 : 500, new JSONObject().put("ok", ok)
                    .put("grund", ok ? "" : "nicht_gespeichert").put("wahl", w.json())
                    .put("warnungen", new org.json.JSONArray(w.warnungen)).toString());
            return true;
        }
        // P2 (06.12.2026): Seiten-Reiter des Designs „Zwilling“ (TachoSeiten). Kopplungen oben abgewiesen, Handy-Web per
        // WebHandyGuard gesperrt. Eine Regel (Lenkradtaste) darf nur die Seite wechseln, nie die Live-Umgebung schalten.
        if (p.equals("/api/tacho/seite") && method.equals("GET")) {
            HttpResponse.sendJson(out, at.greenchili.surfmate.tacho.TachoSeiten.json().toString());
            return true;
        }
        if (p.equals("/api/tacho/seite") && (method.equals("PUT") || method.equals("POST"))) {
            boolean ok = true;
            if (in.has("seite")) ok = at.greenchili.surfmate.tacho.TachoSeiten.setze(in.optString("seite", ""));
            if (ok && in.has("umgebung")) {
                if (HttpServer.isAutomationRequest()) ok = false;
                else ok = at.greenchili.surfmate.surveillance.LiveUmgebung.schalten(in.optBoolean("umgebung", false));
            }
            HttpResponse.sendJson(out, ok ? 200 : 400, at.greenchili.surfmate.tacho.TachoSeiten.json()
                    .put("ok", ok).put("grund", ok ? "" : "ungueltig").toString());
            return true;
        }
        // 0.1.43.28 (Punkte 2, 4, 5b): Warnungen je abschaltbar, Tacho am Mittelbildschirm (Standard aus), Kartenstil.
        if (p.equals("/api/tacho/optionen") && method.equals("GET")) {
            HttpResponse.sendJson(out, at.greenchili.surfmate.tacho.TachoOptionen.jetzt().json().put("ok", true).toString());
            return true;
        }
        if (p.equals("/api/tacho/optionen") && (method.equals("PUT") || method.equals("POST"))) {
            boolean ok = at.greenchili.surfmate.tacho.TachoOptionen.speichern(in);
            HttpResponse.sendJson(out, ok ? 200 : 400, at.greenchili.surfmate.tacho.TachoOptionen.jetzt().json()
                    .put("ok", ok).put("grund", ok ? "" : "ungueltig").toString());
            return true;
        }
        // 0.1.43.28 (DashCast Nr. 6) HUD-Pfeile: inoffiziell, Standard aus; Gate (DiLink 3, Kohorte) prueft der Kern.
        if (p.equals("/api/tacho/hud") && method.equals("GET")) {
            HttpResponse.sendJson(out, at.greenchili.surfmate.tacho.oem.HudPfeile.stand().put("ok", true).toString());
            return true;
        }
        if (p.equals("/api/tacho/hud") && (method.equals("PUT") || method.equals("POST"))) {
            Object an = in.opt("an");
            if (!(an instanceof Boolean) || ((Boolean) an && !in.optBoolean("risikoVerstanden", false))) {
                HttpResponse.sendJson(out, 400, "{\"ok\":false,\"grund\":\"risiko_bestaetigen\"}");
                return true;
            }
            java.util.Map<String, Object> w = new java.util.HashMap<>();
            w.put(at.greenchili.surfmate.tacho.oem.HudPfeile.SCHALTER, an);
            boolean ok = at.greenchili.surfmate.config.UnifiedConfigManager.updateValues("navMap", w);
            if (!(Boolean) an) at.greenchili.surfmate.tacho.oem.HudPfeile.notAus("schalter_aus");
            HttpResponse.sendJson(out, ok ? 200 : 500, at.greenchili.surfmate.tacho.oem.HudPfeile.stand().put("ok", ok).toString());
            return true;
        }
        if (p.equals("/api/tacho/mitte/oeffnen") && method.equals("POST")) {
            String grund = at.greenchili.surfmate.tacho.TachoMitte.oeffnen();
            HttpResponse.sendJson(out, grund == null ? 200 : ("aus".equals(grund) ? 409 : 500), new JSONObject()
                    .put("ok", grund == null).put("grund", grund == null ? "" : grund).toString());
            return true;
        }
        if (p.equals("/api/tacho/dilink5-abnahme") && method.equals("GET")) {
            String bewegung = bewegungsGrund();
            if (bewegung != null) {
                HttpResponse.sendJson(out, 409, new JSONObject().put("success", false)
                        .put("grund", "nur_im_stand").put("detail", bewegung).toString());
                return true;
            }
            TachoFaehigkeit.Eingaben raw = TachoFaehigkeit.erhebe();
            JSONObject capability = TachoFaehigkeit.bewerte(raw);
            JSONObject contract = DiLink5TachoAbnahme.messvertrag(
                    capability.optJSONObject("plattform"), query(path, "paket"));
            HttpResponse.sendJson(out, contract.toString());
            return true;
        }
        if (p.equals("/api/tacho/navi") && method.equals("GET")) {
            HttpResponse.sendJson(out, TachoNaviApp.status().toString());
            return true;
        }
        if (p.equals("/api/tacho/navi") && (method.equals("PUT") || method.equals("POST"))) {
            JSONObject r = TachoNaviApp.setze(in.optBoolean("an", false), in.optString("paket", ""));
            HttpResponse.sendJson(out, r.optBoolean("ok") ? 200 : 409, r.toString());
            return true;
        }
        if (p.equals("/api/tacho/navi/probe") && method.equals("POST")) {
            JSONObject r = TachoNaviApp.probe(in.optString("paket", ""));
            HttpResponse.sendJson(out, r.optBoolean("ok") ? 200 : 409, r.toString());
            return true;
        }
        if (p.equals("/api/tacho/navi/warnleuchten") && (method.equals("PUT") || method.equals("POST"))) {
            JSONObject r = TachoNaviApp.bestaetige(
                    in.optString("frei", ""), in.optString("paket", ""));
            HttpResponse.sendJson(out, r.optBoolean("ok") ? 200 : 400, r.toString());
            return true;
        }
        return false;
    }

    /**
     * Kopplungen nur fuer Auswahl und „Tacho wieder normal“, und nur mit Recht {@code tacho}. HttpServer prueft
     * das schon ueber {@code ExternGuard}; hier noch einmal, damit dieser Handler allein dicht ist.
     */
    private static boolean kopplungDarf(String p) {
        if (!AUSWAHL.equals(p) && !"/api/tacho/normal".equals(p)) return false;
        try {
            return at.greenchili.surfmate.auth.Kopplungen.get().hatRecht(AuthMiddleware.requestKopplungsId(),
                    at.greenchili.surfmate.auth.Kopplungen.RECHT_TACHO);
        } catch (Throwable t) {
            return false;
        }
    }

    private static String bewegungsGrund() {
        try {
            return at.greenchili.surfmate.byd.routing.DrivingSafetyGuard.getMovementBlockReason();
        } catch (Throwable t) {
            return "state_unknown";
        }
    }

    private static JSONObject parse(String body) {
        try {
            return new JSONObject(body == null || body.isEmpty() ? "{}" : body);
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private static String query(String path, String key) {
        if (path == null) return "";
        int q = path.indexOf('?');
        if (q < 0 || q == path.length() - 1) return "";
        for (String part : path.substring(q + 1).split("&")) {
            int eq = part.indexOf('=');
            String name = eq < 0 ? part : part.substring(0, eq);
            if (!key.equals(decode(name))) continue;
            String value = eq < 0 ? "" : part.substring(eq + 1);
            return decode(value);
        }
        return "";
    }

    private static String decode(String value) {
        try {
            return URLDecoder.decode(value, "UTF-8");
        } catch (Exception ignored) {
            return "";
        }
    }
}
