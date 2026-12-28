package at.greenchili.surfmate.server;

import at.greenchili.surfmate.auth.Kopplungen;
import at.greenchili.surfmate.handy.HandySignatur;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 0.1.38.10 (Koordination 05.11., ENTWURF_WEBSITZUNG_RECHTE): Die Web-Sitzung einer Handy-Kopplung (scope
 * {@code handyweb}) darf an Fahrzeug-Wegen genau, was die Kopplung dahinter darf – eine Quelle für die Prüfung im Kern,
 * die Handy-App ({@link #fuerHandyAktion}) und das Ausblenden in der Oberfläche ({@code GET /api/sitzung/rechte}).
 *
 * <ul>
 *   <li>Login am Display oder im Browser (kein scope) bleibt voll; diese Klasse greift dort nie.</li>
 *   <li>Schreibend unter {@link #BEREICHE} ist eine <b>Erlaubnisliste</b>: ein Pfad, der in {@link #PFADE} fehlt, ist
 *       für die Web-Sitzung zu, bis er bewusst eingeordnet ist.</li>
 *   <li>Fenster, Fahrzeug-Einstellungen und System nie über die Web-Sitzung ({@link #NIE}).</li>
 *   <li>Außen Sicht- oder Hörbares ({@link #AUSSEN}) zusätzlich nur mit Rückfrage ({@code bestaetigt:true}) und
 *       Eintrag im Befehls-Log (REGEL A+); Ausschalten geht ohne.</li>
 *   <li>Kofferraum nur mit {@code aufsperren} und frischer Passkey-Bestätigung ({@link #PASSKEY}).</li>
 *   <li>0.1.43.56 Haupt-Handy ({@link Kopplungen#istHauptHandy}): alles davon, dazu {@link #HAUPT} und jede Regel-Aktion.
 *       Fenster, Kofferraum, Assistenz und Probeläufe nur im Stand, Öffnen und außen Sicht-/Hörbares mit Rückfrage.</li>
 * </ul>
 * Ein PC bleibt strenger bei {@link WebHandyGuard#PC_WEB_SCHREIBEN}.
 */
public final class WebSitzungRechte {

    private WebSitzungRechte() {}

    /** Nie über die Web-Sitzung, nur am Display oder mit Login. */
    public static final String NIE = "nie";
    /** Ohne eigenes Recht (Stoppen ist sicher). */
    public static final String FREI = "frei";

    /** Bereiche, deren schreibende Pfade diese Tabelle regelt (Präfix bzw. genauer Pfad). */
    static final String[] BEREICHE = {
            "/api/vehicle", "/api/camping", "/api/navi",
            "/api/system/ivi-reboot", "/api/system/background-access",
            "/api/audio/engine-sound", "/api/audio/avas-tone",
            // 0.1.43.56: Wächter, seine Einstellungen und die Wege, hinter denen er sich ebenfalls schalten lässt
            "/api/surveillance", "/api/recording/mode", "/api/stop", "/api/stopall", "/api/settings/unified",
            "/api/automations", "/api/action-groups", "/api/keymap", "/api/quick-controls", "/api/oem-dashcam",
            // hier legt bzw. löst auch der KI-Assistent Regeln und Aktionen aus (Inhalt prüft RegelRechte)
            RegelRechte.KI_REGEL, RegelRechte.KI_AKTION};

    /**
     * 0.1.43.56: In diesen Bereichen gilt für jeden nicht einzeln eingeordneten Schreibpfad das Recht
     * {@code einstellungen}, dasselbe wie für {@code /api/einstellungen} ({@link Kopplungen#einstellungenSchreiben}).
     */
    static final String[] NUR_EINSTELLUNGEN = {
            "/api/surveillance", "/api/recording/mode", "/api/stop", "/api/stopall", "/api/settings/unified",
            "/api/automations", "/api/action-groups", "/api/keymap", "/api/quick-controls", "/api/oem-dashcam"};

    /** Diese Wege schalten mit jeder Methode, auch mit GET: hier zählt Lesen nicht als harmlos. */
    static final String[] SCHALTET_IMMER = {
            "/api/surveillance/enable", "/api/surveillance/disable", "/api/stop", "/api/stopall"};

    /** Schreibender Pfad → nötiges Recht, {@link #NIE} oder {@link #FREI}. */
    static final Map<String, String> PFADE;
    static {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("/api/vehicle/lock", Kopplungen.RECHT_ZUSPERREN);
        for (String p : new String[]{"climate", "climate-schedule", "seat", "battery-heat"}) {
            m.put("/api/vehicle/" + p, Kopplungen.RECHT_KLIMA);
        }
        m.put("/api/vehicle/trunk", Kopplungen.RECHT_AUFSPERREN);
        m.put("/api/vehicle/window", NIE);
        for (String p : new String[]{"flash", "find-car", "warnblinker", "lights", "media", "play-audio", "speak", "message"}) {
            m.put("/api/vehicle/" + p, Kopplungen.RECHT_SIGNAL);
        }
        m.put("/api/vehicle/stop-audio", FREI);
        for (String p : new String[]{"start-charging", "charging-schedule", "charge-cap", "ac-charge-current-limit"}) {
            m.put("/api/vehicle/" + p, Kopplungen.RECHT_LADEN);
        }
        m.put("/api/vehicle/setting", NIE);
        m.put("/api/vehicle/adas", NIE);
        m.put("/api/vehicle/system", NIE);
        for (String p : new String[]{"cluster-cast", "cluster-stop", "cluster-resize", "cluster-window", "cluster-mirror",
                "cluster-touch"}) {
            m.put("/api/vehicle/" + p, Kopplungen.RECHT_TACHO);
        }
        m.put("/api/system/ivi-reboot", NIE);
        m.put("/api/system/background-access", NIE);
        m.put("/api/audio/engine-sound", Kopplungen.RECHT_SIGNAL);
        m.put("/api/audio/avas-tone", Kopplungen.RECHT_SIGNAL);
        for (String p : new String[]{"", "/plan", "/weiter", "/rueckmeldung"}) m.put("/api/camping" + p, Kopplungen.RECHT_KLIMA);
        for (String p : new String[]{"unterwegs/ablehnen", "planer-route/annehmen", "planer-route/ablehnen", "link", "orte", "adresse",
                "plan", "umkreis"}) {
            m.put("/api/navi/" + p, Kopplungen.RECHT_ROUTE);
        }
        // 0.1.38.10 Integration B: Panoptes-Führung (G2) nur am Display oder mit Login, nie aus der Web-Sitzung
        m.put("/api/navi/fuehrung", NIE);
        // 0.1.44 (P3b): das Tempolimit der Führung meldet nur die App am Auto selbst, nie eine Web-Sitzung
        m.put("/api/navi/tempolimit", NIE);
        m.put("/api/navi/fahrt", NIE);
        m.put("/api/navi/fahrt/stand", NIE);
        m.put("/api/navi/auftrag", NIE);   // 0.1.43.64: nur der Führungsdienst der App
        // 0.1.43.39 (V-5): „Ankunft teilen“ nur am Display oder mit Login; den Stand meldet nur die App am Auto
        m.put("/api/navi/ankunft", NIE);
        m.put("/api/navi/ankunft/stand", NIE);
        // 0.1.43.56 Wächter: ein Handy ohne das Recht „Einstellungen“ schaltet ihn auch im Browser nicht und pausiert nichts
        for (String p : new String[]{"enable", "disable", "standard-an", "config", "abschlepp-pause", "safe-locations"}) {
            m.put("/api/surveillance/" + p, Kopplungen.RECHT_EINSTELLUNGEN);
        }
        // Neustart der Kamera vorbereiten: nur Panoptes selbst (Updater, Telegram)
        m.put("/api/surveillance/prepare-restart", NIE);
        m.put("/api/surveillance/abort-restart", NIE);
        m.put("/api/settings/unified", Kopplungen.RECHT_EINSTELLUNGEN);
        // 0.1.43.56 Regeln und Tasten: Ereignisse und Tastendrücke meldet nur die App am Auto selbst
        m.put("/api/automations/event", NIE);
        m.put("/api/keymap/inject", NIE);
        m.put(RegelRechte.KI_REGEL, Kopplungen.RECHT_EINSTELLUNGEN);
        m.put(RegelRechte.KI_AKTION, FREI);   // das Recht je Aktion verlangt RegelRechte
        PFADE = Collections.unmodifiableMap(m);
    }

    /** Außen sicht- oder hörbar: Rückfrage im Moment (REGEL A+). Hupe/Blinker/Warnblinker prüft FahrzeugAktionen. */
    static final Set<String> AUSSEN = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "/api/vehicle/lights", "/api/audio/engine-sound", "/api/audio/avas-tone")));

    /** Nur mit frischer Passkey-Bestätigung (wie das Web-Aufsperren 0.1.33). */
    static final Set<String> PASSKEY = Collections.singleton("/api/vehicle/trunk");

    /** Sonst {@link #NIE}, für das Haupt-Handy offen. Der Rest von NIE meldet nur die App am Auto selbst. */
    static final Set<String> HAUPT = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "/api/vehicle/window", "/api/vehicle/setting", "/api/vehicle/adas", "/api/vehicle/system",
            "/api/system/ivi-reboot")));

    /** Vom Haupt-Handy nur im Stand (nie aus der Ferne ins Fahren eingreifen). */
    static final Set<String> HAUPT_IM_STAND = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "/api/vehicle/window", "/api/vehicle/trunk", "/api/vehicle/setting", "/api/vehicle/adas")));

    /** Steht das Auto? Wie beim Fenster-Knopf der Handy-App; im Test ersetzbar. Fehler = nein. */
    static volatile java.util.function.BooleanSupplier imStand = () -> HandyApiHandler.umgebung.imStand();

    static boolean steht() {
        try {
            return imStand.getAsBoolean();
        } catch (Throwable t) {
            return false;
        }
    }

    /** Handy-App ({@code /api/handy/v1/aktion}): Aktion → nötiges Recht; unbekannt = null. */
    static final Map<String, String> HANDY_AKTIONEN;
    static {
        Map<String, String> m = new LinkedHashMap<>();
        for (String a : new String[]{"klima_an", "klima_aus", "sitzheizung", "akku_heizen", "heizen_stoppen", "tiermodus",
                "tiermodus_stand", "vorheizen_entfrosten", "komfort"}) {
            m.put(a, Kopplungen.RECHT_KLIMA);
        }
        m.put("zusperren", Kopplungen.RECHT_ZUSPERREN);
        m.put("aufsperren", Kopplungen.RECHT_AUFSPERREN);
        for (String a : new String[]{"auto_finden", "licht", "warnblinker"}) m.put(a, Kopplungen.RECHT_SIGNAL);
        m.put("wallbox", Kopplungen.RECHT_WALLBOX);
        // 0.1.43.28 (03.12.): Fenster eigenes Recht, Kofferraum wie Aufsperren (signiert, Zweck „kofferraum“),
        // Ladegrenze unter „laden“. Komfort (Lenkrad, Sitzlüftung, Umluft, Entfrosten …) unter „klima“, siehe oben.
        m.put("fenster", Kopplungen.RECHT_FENSTER);
        m.put("kofferraum", Kopplungen.RECHT_AUFSPERREN);
        m.put("ladegrenze", Kopplungen.RECHT_LADEN);
        for (String a : new String[]{"route", "route_stand", "plan_vorschau", "plan_vorschau_stand"}) {
            m.put(a, Kopplungen.RECHT_ROUTE);
        }
        m.put("update_starten", Kopplungen.RECHT_UPDATE);
        HANDY_AKTIONEN = Collections.unmodifiableMap(m);
    }

    /** Signierter Zweck der Kofferraum-Bestätigung (eigener Zweck, nie als Aufsperren verwendbar). */
    public static final String KOFFERRAUM = "kofferraum";

    public static String fuerHandyAktion(String aktion) {
        return aktion == null ? null : HANDY_AKTIONEN.get(aktion);
    }

    static String reinerPfad(String pathOnly) {
        if (pathOnly == null) return null;
        String p = pathOnly;
        int q = p.indexOf('?');
        if (q >= 0) p = p.substring(0, q);
        if (p.length() > 1 && p.endsWith("/")) p = p.substring(0, p.length() - 1);
        return p;
    }

    static boolean lesend(String method) {
        return "GET".equals(method) || "HEAD".equals(method) || "OPTIONS".equals(method);
    }

    /** Regelt diese Tabelle den Pfad? */
    public static boolean geregelt(String pathOnly) {
        String p = reinerPfad(pathOnly);
        return p != null && in(BEREICHE, p);
    }

    private static boolean in(String[] bereiche, String p) {
        for (String b : bereiche) if (p.equals(b) || p.startsWith(b + "/")) return true;
        return false;
    }

    /** Trägt die Kopplung dieses Recht? {@code einstellungen} mit derselben Regel wie {@code /api/einstellungen}. */
    static boolean hat(Kopplungen k, String kid, String recht) {
        if (kid == null) return false;
        if (!Kopplungen.RECHT_EINSTELLUNGEN.equals(recht)) return k.hatRecht(kid, recht);
        return Kopplungen.ART_WEB.equals(k.art(kid)) || k.einstellungenSchreiben(kid);
    }

    /**
     * Nötiges Recht für eine Anfrage der Web-Sitzung: null = diese Tabelle regelt sie nicht (lesend oder anderer
     * Bereich), sonst ein Recht, {@link #NIE} oder {@link #FREI}. Nicht eingeordnete Pfade im Bereich: {@link #NIE}.
     */
    public static String noetig(String method, String pathOnly) {
        if (!geregelt(pathOnly)) return null;
        String p = reinerPfad(pathOnly);
        if (lesend(method) && !in(SCHALTET_IMMER, p)) return null;
        if (p.contains("..") || p.contains("//")) return NIE;
        String r = PFADE.get(p);
        if (r != null) return r;
        return in(NUR_EINSTELLUNGEN, p) ? Kopplungen.RECHT_EINSTELLUNGEN : NIE;
    }

    /** Prüf-Umgebung (Kofferraum-Passkey); im Test ersetzbar. */
    interface Passkey {
        /** null = gültig (Nonce verbraucht, Zähler gespeichert), sonst Grund. */
        String pruefe(Kopplungen k, String kid, JSONObject webauthn, long jetzt);
    }

    static Passkey passkey = (k, kid, w, jetzt) -> {
        if (!k.istPasskey(kid)) return HandySignatur.GRUND_KEIN_GERAET;
        HandySignatur.Ergebnis e = HandyApiHandler.SIGNATUR.pruefeWebauthn(KOFFERRAUM, k.schluessel(kid),
                k.credentialId(kid), k.zaehler(kid), kid, w.optLong("zeit", -1), w.optString("nonce", ""),
                w.optString("credentialId", ""), w.optString("clientDataJSON", ""), w.optString("authenticatorData", ""),
                w.optString("signature", ""), k.anzeigeName(kid), jetzt);
        if (e.grund != null) return e.grund;
        if (e.zaehler > 0 && !k.zaehlerSetzen(kid, e.zaehler)) return "speichern";
        return null;
    };

    /**
     * Prüft eine Anfrage der Web-Sitzung (nicht PC). null = darf weiter; sonst die Antwort samt {@code status}
     * (403 Recht fehlt / nie, 409 Rückfrage nötig) – {@code status} entfernt der Aufrufer vor dem Senden.
     */
    public static JSONObject pruefe(String method, String pathOnly, String body, String kid, Kopplungen k, long jetzt) {
        String noetig = noetig(method, pathOnly);
        boolean haupt = kid != null && k.istHauptHandy(kid);
        String p = reinerPfad(pathOnly);
        try {
            if (haupt && !lesend(method) && (HAUPT_IM_STAND.contains(p) || WebHandyGuard.startetRegel(p)) && !steht()) {
                return new JSONObject().put("status", 409).put("ok", false).put("grund", "nicht_im_stand")
                        .put("text", Messages.text("websitzung.nur_im_stand", "Das geht vom Handy aus nur, wenn das Auto steht."));
            }
            if (noetig == null) return null;
            if (haupt && HAUPT.contains(p)) noetig = FREI;
            // Ein PC schaltet den Wächter nie (WebHandyGuard.PC_WEB_SCHREIBEN), auch nicht über einen GET-Weg
            if (NIE.equals(noetig) || (kid != null && k.istPc(kid) && WebHandyGuard.pcBlocks("POST", p))) {
                return new JSONObject().put("status", 403).put("ok", false).put("grund", "nie_web")
                        .put("text", Messages.text("websitzung.nie_web",
                                "Das geht nur am Autobildschirm oder mit Login, nicht in der Weboberfläche der App."));
            }
            if (!haupt && !FREI.equals(noetig) && !hat(k, kid, noetig)) return rechtFehlt(noetig);
            JSONObject req = null;
            try {
                req = new JSONObject(body == null || body.isEmpty() ? "{}" : body);
            } catch (Exception ignored) {
                req = new JSONObject();
            }
            // 0.1.43.56: eine gespeicherte oder scharf geschaltete Regel, Gruppe oder Taste darf nicht mehr als das Handy selbst
            RegelRechte.Bedarf bedarf = haupt ? new RegelRechte.Bedarf() : RegelRechte.bedarf(method, p, req);
            if (bedarf.nie) {
                return new JSONObject().put("status", 403).put("ok", false).put("grund", "nie_web")
                        .put("text", Messages.text("websitzung.regel_nie",
                                "Das löst etwas aus, das vom Handy aus gesperrt ist (zum Beispiel Fenster, Kofferraum, Hupe, Licht außen oder Shell). Speichern und Einschalten geht nur am Autobildschirm oder mit Login."));
            }
            for (String recht : bedarf.rechte) if (!hat(k, kid, recht)) return rechtFehlt(recht);
            if (PASSKEY.contains(p) && !haupt) {
                JSONObject w = req.optJSONObject("webauthn");
                String g = w == null ? "passkey_noetig" : passkey.pruefe(k, kid, w, jetzt);
                if (g != null) {
                    return new JSONObject().put("status", 403).put("ok", false).put("grund", "passkey_noetig")
                            .put("detail", g).put("text", Messages.text("websitzung.passkey_noetig",
                                    "Den Kofferraum öffnet die Weboberfläche nur mit dem Recht „Aufsperren“ und einer frischen Bestätigung mit Fingerabdruck oder Face ID."));
                }
                BefehlsLog.ereignis("kofferraum_passkey", null, null, null);   // Protokoll: mit Passkey bestätigt
            }
            boolean oeffnet = haupt && (PASSKEY.contains(p) || "/api/vehicle/window".equals(p));
            if ((AUSSEN.contains(p) || oeffnet) && !aus(p, req)) {
                if (!req.optBoolean("bestaetigt", false)) {
                    return new JSONObject().put("status", 409).put("ok", false).put("grund", "aktion_bestaetigen")
                            .put("frage", Messages.text("websitzung.rueckfrage",
                                    "Das ist außen am Auto zu sehen oder zu hören. Jetzt auslösen?"));
                }
                BefehlsLog.ereignis("aussen_bestaetigt", null, null, null);   // Protokoll (REGEL A+)
            }
            return null;
        } catch (Exception e) {
            return new JSONObject();   // nie offen: leere Antwort heißt gesperrt
        }
    }

    /** Ausschalten braucht keine Rückfrage (Stoppen ist sicher). */
    static boolean aus(String p, JSONObject req) {
        if ("/api/audio/avas-tone".equals(p)) return req.optBoolean("stop", false);
        if ("/api/vehicle/window".equals(p)) {   // schließen oder anhalten
            if (req.has("action")) return false;
            if (req.has("targetPercent")) return req.optInt("targetPercent", 100) == 0;
            int c = req.optInt("command", 1);
            return c == 2 || c == 3;
        }
        if ("/api/vehicle/lights".equals(p)) {
            return "dayTimeLight".equals(req.optString("target")) && req.has("enable") && !req.optBoolean("enable", true);
        }
        return false;
    }

    static JSONObject rechtFehlt(String recht) throws Exception {
        String wort = Messages.text("websitzung.recht_wort." + recht, recht);
        return new JSONObject().put("status", 403).put("ok", false).put("grund", "recht_fehlt").put("recht", recht)
                .put("text", Messages.text("websitzung.recht_fehlt",
                        "Dafür fehlt diesem Handy das Recht „{0}“. Einschalten: am Auto unter Gekoppelte Geräte.", wort));
    }

    /** Antwort senden (Status aus dem Objekt). */
    public static void sende(java.io.OutputStream out, JSONObject antwort) throws Exception {
        int status = antwort.optInt("status", 403);
        antwort.remove("status");
        if (!antwort.has("ok")) antwort.put("ok", false).put("grund", "gesperrt");
        HttpResponse.sendJson(out, status, antwort.toString());
    }

    /**
     * {@code GET /api/sitzung/rechte}: Login → {@code {web:false}}; Web-Sitzung → Art, Rechte und die geregelten Pfade,
     * die sie nicht nutzen darf ({@code gesperrt}); dazu {@code rueckfrage} und {@code passkey}. Die Oberfläche blendet
     * danach aus; der Kern prüft trotzdem jede Anfrage.
     */
    public static JSONObject stand(boolean web, String kid, Kopplungen k) throws Exception {
        JSONObject o = new JSONObject().put("ok", true).put("web", web);
        if (!web) return o;
        boolean pc = kid != null && k.istPc(kid), haupt = kid != null && k.istHauptHandy(kid);
        List<String> rechte = kid == null ? Collections.<String>emptyList() : k.rechte(kid);
        JSONArray gesperrt = new JSONArray();
        for (Map.Entry<String, String> e : PFADE.entrySet()) {
            String r = e.getValue();
            boolean zu = haupt ? NIE.equals(r) && !HAUPT.contains(e.getKey())
                    : pc ? WebHandyGuard.pcBlocks("POST", e.getKey())
                    : NIE.equals(r) || (!FREI.equals(r) && !hat(k, kid, r))
                    // Kofferraum: die Oberfläche kann den Passkey noch nicht liefern, also Knopf weg (Kern prüft trotzdem)
                    || PASSKEY.contains(e.getKey());
            if (zu) gesperrt.put(e.getKey());
        }
        return o.put("art", kid == null ? JSONObject.NULL : (Object) (k.art(kid) == null ? "" : k.art(kid)))
                .put("rechte", new JSONArray(rechte)).put("gesperrt", gesperrt).put("haupt", haupt)
                .put("rueckfrage", new JSONArray(AUSSEN)).put("passkey", new JSONArray(PASSKEY));
    }
}
