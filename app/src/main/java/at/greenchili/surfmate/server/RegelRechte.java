package at.greenchili.surfmate.server;

import at.greenchili.surfmate.auth.Kopplungen;
import at.greenchili.surfmate.automation.ActionGroups;
import at.greenchili.surfmate.automation.Automations;
import at.greenchili.surfmate.config.UnifiedConfigManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 0.1.43.56 (26.12.2026): Regeln, Aktionsgruppen, Tasten und Schnellknöpfe laufen im Daemon ohne Anmeldung
 * ({@link HttpServer#automationApiRequest}). Damit ein Handy über eine selbst angelegte Regel nicht mehr darf als direkt,
 * prüft {@link WebSitzungRechte#pruefe} hier jede Aktion, die eine Web-Sitzung speichert oder scharf schaltet.
 *
 * <ul>
 *   <li>Je Aktion ein Recht aus {@link #AKTIONEN} (Regeln) bzw. {@link #TASTEN} (Katalog der Tasten): ein Recht der
 *       Kopplung, {@link WebSitzungRechte#FREI} oder {@link WebSitzungRechte#NIE}. Was fehlt, ist {@code NIE}.</li>
 *   <li>Wenn/Schleife (beide Zweige), Aktionsgruppen und „Regel einschalten“ werden mitgeprüft.</li>
 *   <li>Außen Sicht- oder Hörbares ist {@code NIE}: direkt braucht es eine Rückfrage, eine Regel kann keine stellen.</li>
 *   <li>Ausschalten, Löschen und Probelauf gehen immer. Unveränderte Tasten und Knöpfe bleiben beim Speichern erlaubt.</li>
 * </ul>
 * Autobildschirm, Login und Vollzugriff kommen hier nie an.
 */
final class RegelRechte {

    private RegelRechte() {}

    private static final String NIE = WebSitzungRechte.NIE, FREI = WebSitzungRechte.FREI;

    static final String REGEL = "/api/automations/automation", IMPORT = "/api/automations/import",
            MODUS = "/api/automations/mode/", AUS = "/api/automations/disable/", SCHALTER = "/api/automations/settings",
            GRUPPEN = "/api/action-groups", GRUPPEN_IMPORT = "/api/action-groups/import", TASTE = "/api/keymap/config",
            KNOPF = "/api/quick-controls", ROH = "/api/settings/unified", KI_REGEL = "/api/genai/automation/commit",
            KI_AKTION = "/api/genai/action/execute";

    /** Höchste Verschachtelung; darüber gesperrt (Regeln erlauben beim Einlesen 8 Ebenen). */
    static final int MAX_TIEFE = 12;

    /** Regel-Aktion (id aus {@code Actions}) → Recht. Nicht genannt = {@link WebSitzungRechte#NIE}. */
    static final Map<String, String> AKTIONEN;
    /** Katalog-Schlüssel der Tasten ({@code VehicleControlCatalog}) → Recht. Nicht genannt = {@link WebSitzungRechte#NIE}. */
    static final Map<String, String> TASTEN;

    static {
        Map<String, String> m = new LinkedHashMap<>();
        // Anzeige, Ablauf, Aufnahme von Hand, Apps und Kamerabild am Autobildschirm: direkt auch ohne eigenes Recht
        alle(m, FREI, "notification", "genAiInsight", "pause", "waitUntil", "waitUntilState", "setVariable",
                "incrementVariable", "computeVariable", "captureVariable", "loop", "if", "actionGroup", "automationControl",
                "manualClip", "stopAudio", "openApp", "openAppSplit", "openAppsSplit", "applySeatPosition",
                "showCameraFeed", "setCameraViewSize", "setBlindSpotOverlaySize", "showBlindSpotCameraFeed", "showCameraView",
                "hideCameraView", "blindSpotFisheye", "blindSpotFisheyeStep", "blindSpotCameras", "blindSpotRotation",
                "blindSpotEnable", "blindSpotDismiss");
        alle(m, Kopplungen.RECHT_ZUSPERREN, "lock");
        alle(m, Kopplungen.RECHT_KLIMA, "acAuto", "acSync", "acAutoOff", "fanOnly", "steeringHeat", "frontDefrost",
                "rearDefrost", "recirculation", "setAc", "preheatDefrost", "remoteClimateSchedule",
                "remoteClimateScheduleUpdate", "remoteClimateScheduleDelete", "setAcTemp", "stepAcTemp", "setAcFan",
                "stepAcFan", "seat", "seatPosition", "seatSave", "camping");
        // nur innen; Licht außen, Hupe und „Auto finden“ fehlen hier mit Absicht
        alle(m, Kopplungen.RECHT_SIGNAL, "readingLight", "ambientMusic", "setAmbient", "ambientBrightness", "ambientPower",
                "mediaVolume", "screenBrightness", "clusterBrightness", "hudBrightness", "hudPower", "screenPower",
                "channelVolume", "mediaControl", "volumeStep", "playAudio", "playVideo", "speak", "showToast", "showDialog");
        alle(m, Kopplungen.RECHT_LADEN, "target_soc", "charge_cap_percent", "charge_cap_enabled", "acChargeCurrentLimit",
                "smartCharging", "chargingSchedule", "startChargingNow", "ladeplan");
        alle(m, Kopplungen.RECHT_WALLBOX, "wallboxModus", "wallboxStrom");
        alle(m, Kopplungen.RECHT_EINSTELLUNGEN, "surveillance", "operatingMode", "recording");
        AKTIONEN = Collections.unmodifiableMap(m);

        Map<String, String> t = new LinkedHashMap<>();
        alle(t, Kopplungen.RECHT_KLIMA, "climate", "remote_climate_start", "remote_climate_schedule", "seat_heat_driver",
                "seat_heat_passenger", "seat_vent_driver", "seat_vent_passenger", "steering_heat", "seat_memory_driver");
        alle(t, Kopplungen.RECHT_SIGNAL, "ambient_colour", "ambient_power", "ambient_brightness");
        alle(t, Kopplungen.RECHT_LADEN, "target_soc", "charge_cap_percent", "charge_cap_enabled", "smart_charging",
                "start_charging_now", "smart_charge_schedule");
        TASTEN = Collections.unmodifiableMap(t);
    }

    private static void alle(Map<String, String> m, String recht, String... ids) {
        for (String id : ids) m.put(id, recht);
    }

    /** Gespeicherter Stand (im Daemon der echte, in Tests ersetzbar). */
    interface Quelle {
        JSONObject regeln();

        JSONObject gruppen();

        JSONObject tasten();

        JSONArray knoepfe();
    }

    static final Quelle SPEICHER = new Quelle() {
        @Override public JSONObject regeln() { return Automations.toJson(); }

        @Override public JSONObject gruppen() { return ActionGroups.toJson(); }

        @Override public JSONObject tasten() { return UnifiedConfigManager.getKeymap(); }

        @Override public JSONArray knoepfe() { return UnifiedConfigManager.getQuickControlButtons(); }
    };

    static volatile Quelle quelle = SPEICHER;

    /** Nötige Rechte einer Anfrage; {@code nie}: enthält etwas, das ein Handy gar nicht speichern darf. */
    static final class Bedarf {
        boolean nie;
        final Set<String> rechte = new java.util.LinkedHashSet<>();

        void dazu(String recht) {
            if (recht == null || NIE.equals(recht)) nie = true;
            else if (!FREI.equals(recht)) rechte.add(recht);
        }
    }

    /** Was verlangt diese Anfrage über das Recht ihres Pfads hinaus? Ein Fehler beim Lesen gilt als {@code nie}. */
    static Bedarf bedarf(String method, String p, JSONObject req) {
        Bedarf b = new Bedarf();
        if (p == null || req == null || "DELETE".equals(method) || WebSitzungRechte.lesend(method)) return b;
        try {
            Lauf l = new Lauf(b);
            if (p.equals(REGEL) || p.startsWith(REGEL + "/")) {
                l.regel(req, 0);
            } else if (p.equals(IMPORT)) {
                JSONObject alle = req.optJSONObject("automations");
                if (alle == null) alle = req;
                l.mitRegeln(alle);
                for (String id : schluessel(alle)) l.regel(alle.optJSONObject(id), 0);
            } else if (p.startsWith(MODUS)) {
                String modus = req.optString("mode", "");
                if (!"disabled".equals(modus) && !"manual".equals(modus) && !"probe".equals(modus)) l.ziel(id(p, MODUS), 0);
            } else if (p.startsWith(AUS)) {
                if (Boolean.FALSE.equals(req.opt("disabled"))) l.ziel(id(p, AUS), 0);
            } else if (p.equals(SCHALTER)) {
                if (req.has("drivingSafety")) l.fahrschutz(req.optJSONObject("drivingSafety"));
            } else if (p.equals(GRUPPEN_IMPORT)) {
                JSONObject alle = req.optJSONObject("actionGroups");
                if (alle == null) alle = req;
                l.mitGruppen(alle);
                for (String id : schluessel(alle)) {
                    JSONObject g = alle.optJSONObject(id);
                    if (g != null) l.liste(g.opt("actions"), 0);
                }
            } else if (p.equals(GRUPPEN) || p.startsWith(GRUPPEN + "/")) {
                l.liste(req.opt("actions"), 0);
            } else if (p.equals(TASTE)) {
                l.tasten(req);
            } else if (p.equals(KNOPF)) {
                l.knoepfe(req);
            } else if (p.equals(ROH)) {
                String abschnitt = req.optString("section", "").trim();
                JSONObject daten = req.optJSONObject("data");
                if ("keymap".equalsIgnoreCase(abschnitt)) l.tasten(daten);
                else if ("quickControls".equalsIgnoreCase(abschnitt)) l.knoepfe(daten);
                else if ("drivingSafety".equalsIgnoreCase(abschnitt)) l.fahrschutz(daten);
                else if (abschnitt.startsWith("_")) b.nie = true;   // interne Abschnitte (ganze Konfiguration)
            } else if (p.equals(KI_REGEL)) {
                l.regel(req.optJSONObject("automation"), 0);
            } else if (p.equals(KI_AKTION)) {
                JSONObject a = req.optJSONObject("action");
                String typ = a == null ? "" : a.optString("type", "");
                if ("climate_temperature".equals(typ)) b.dazu(Kopplungen.RECHT_KLIMA);
                else if ("run_automation".equals(typ)) l.ziel(a.optString("automationId", "").trim(), 0);
                else if (a != null) b.nie = true;
            }
        } catch (Throwable t) {
            b.nie = true;
        }
        return b;
    }

    private static String id(String p, String vor) throws Exception {
        return java.net.URLDecoder.decode(p.substring(vor.length()), "UTF-8").trim();
    }

    private static List<String> schluessel(JSONObject o) {
        List<String> r = new ArrayList<>();
        for (Iterator<String> it = o.keys(); it.hasNext(); ) r.add(it.next());
        return r;
    }

    /** Recht für einen API-Weg, den eine Taste direkt aufruft (Rumpf nur für Innen- oder Außenlicht wichtig). */
    static String pfadRecht(String pfad, String rumpf) {
        String p = WebSitzungRechte.reinerPfad(pfad);
        if (p == null || p.contains("..") || p.contains("//") || p.contains("%")) return NIE;
        if (WebHandyGuard.blocks("POST", p) || WebSitzungRechte.PASSKEY.contains(p)) return NIE;
        switch (p) {
            case "/api/vehicle/flash":
            case "/api/vehicle/find-car":
            case "/api/vehicle/warnblinker":
                return NIE;
            case "/api/vehicle/lights": {
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"target\"\\s*:\\s*\"(\\w+)\"")
                        .matcher(rumpf == null ? "" : rumpf);
                if (!m.find()) return NIE;
                String ziel = m.group(1);
                if (m.find()) return NIE;   // doppeltes Ziel: nie raten
                return "readingLight".equals(ziel) || ziel.startsWith("ambient") ? Kopplungen.RECHT_SIGNAL : NIE;
            }
            case "/api/wallbox/automation":
                return Kopplungen.RECHT_WALLBOX;
            case "/api/ladeplan":
                return Kopplungen.RECHT_LADEN;
            case "/api/apps/launch":
            case "/api/positions/apply":
                return FREI;
            default:
        }
        if (WebSitzungRechte.AUSSEN.contains(p)) return NIE;
        if (p.startsWith("/api/camview/") || p.startsWith("/api/bs/")) return FREI;
        String r = WebSitzungRechte.noetig("POST", p);
        return r == null ? NIE : r;
    }

    /** Ein Durchgang: sammelt den Bedarf, jede Regel und Gruppe höchstens einmal. */
    private static final class Lauf {
        private final Bedarf b;
        private JSONObject neueRegeln, neueGruppen, regeln, gruppen;
        private final Set<String> regelnGesehen = new HashSet<>(), gruppenGesehen = new HashSet<>();

        Lauf(Bedarf b) { this.b = b; }

        void mitRegeln(JSONObject neu) { neueRegeln = neu; }

        void mitGruppen(JSONObject neu) { neueGruppen = neu; }

        void regel(JSONObject r, int tiefe) {
            if (r == null) return;
            liste(r.opt("actions"), tiefe);
            liste(r.opt("elseActions"), tiefe);
        }

        /** Gespeicherte Regel, die scharf geschaltet oder gestartet wird. Unbekannt = nichts zu tun (Kern: 404). */
        void ziel(String id, int tiefe) {
            if (id == null || id.isEmpty() || !regelnGesehen.add(id)) return;
            if (tiefe > MAX_TIEFE) { b.nie = true; return; }
            if (regeln == null) regeln = quelle.regeln();
            JSONObject neu = neueRegeln == null ? null : neueRegeln.optJSONObject(id);
            regel(neu != null ? neu : regeln == null ? null : regeln.optJSONObject(id), tiefe + 1);
        }

        /** Aktionsgruppe über ihre id; eine unbekannte ist gesperrt (sie könnte später etwas anderes enthalten). */
        void gruppe(String id, int tiefe) {
            if (id == null || id.isEmpty() || !gruppenGesehen.add(id)) return;
            if (gruppen == null) gruppen = quelle.gruppen();
            JSONObject g = neueGruppen == null ? null : neueGruppen.optJSONObject(id);
            if (g == null && gruppen != null) g = gruppen.optJSONObject(id);
            if (g == null) b.nie = true;
            else liste(g.opt("actions"), tiefe + 1);
        }

        void liste(Object o, int tiefe) {
            if (o == null || o == JSONObject.NULL) return;
            if (!(o instanceof JSONArray) || tiefe > MAX_TIEFE) { b.nie = true; return; }
            JSONArray a = (JSONArray) o;
            for (int i = 0; i < a.length(); i++) {
                JSONObject x = a.optJSONObject(i);
                if (x == null) continue;
                String typ = x.optString("type", "");
                JSONObject v = x.optJSONObject("variables");
                b.dazu(AKTIONEN.get(typ));
                liste(x.opt("childActions"), tiefe + 1);
                liste(x.opt("elseActions"), tiefe + 1);
                if (v == null) continue;
                if ("actionGroup".equals(typ)) gruppe(v.optString("groupId", "").trim(), tiefe);
                // Ausschalten ist harmlos; Einschalten und Umschalten machen die Ziel-Regel scharf
                if ("automationControl".equals(typ) && !"disable".equals(v.optString("action", "").trim())) {
                    ziel(v.optString("target", "").trim(), tiefe);
                }
            }
        }

        /** Fahr-Schutz nur einschalten; ausschalten geht nur am Auto oder mit Login. */
        void fahrschutz(JSONObject d) {
            if (d == null) return;
            for (String k : schluessel(d)) if (!Boolean.TRUE.equals(d.opt(k))) b.nie = true;
        }

        void tasten(JSONObject d) {
            if (d == null || (!d.has("bindings") && !d.optBoolean("allowAdvanced", false))) return;
            JSONObject alt = quelle.tasten();
            if (alt == null) alt = new JSONObject();
            // Shell auf Tasten freigeben: nur am Auto oder mit Login
            if (d.optBoolean("allowAdvanced", false) && !alt.optBoolean("allowAdvanced", false)) b.nie = true;
            schritte(d.opt("bindings"), alt.optJSONArray("bindings"));
        }

        void knoepfe(JSONObject d) {
            if (d != null && d.has("buttons")) schritte(d.opt("buttons"), quelle.knoepfe());
        }

        /** Belegungen bzw. Knöpfe: geprüft wird, was es so noch nicht gibt. */
        void schritte(Object neu, JSONArray alt) {
            if (neu == null || neu == JSONObject.NULL) return;
            if (!(neu instanceof JSONArray)) { b.nie = true; return; }
            JSONArray a = (JSONArray) neu;
            for (int i = 0; i < a.length(); i++) {
                JSONObject x = a.optJSONObject(i);
                if (x == null) continue;
                boolean unveraendert = false;
                for (int j = 0; alt != null && j < alt.length() && !unveraendert; j++) unveraendert = gleich(x, alt.opt(j));
                if (!unveraendert) schritt(x.opt("action"), 0);
            }
        }

        private void schritt(Object o, int tiefe) {
            if (o == null || o == JSONObject.NULL) return;
            if (!(o instanceof JSONObject) || tiefe > MAX_TIEFE) { b.nie = true; return; }
            JSONObject s = (JSONObject) o;
            switch (s.optString("kind", "")) {
                case "sequence": {
                    JSONArray a = s.optJSONArray("steps");
                    for (int i = 0; a != null && i < a.length(); i++) schritt(a.opt(i), tiefe + 1);
                    break;
                }
                case "catalog": b.dazu(TASTEN.get(s.optString("key", ""))); break;
                case "vehicle": b.dazu("lock".equals(s.optString("action", "")) ? Kopplungen.RECHT_ZUSPERREN : NIE); break;
                case "api": b.dazu(pfadRecht(s.optString("path", ""), s.optString("body", ""))); break;
                case "automation": ziel(s.optString("id", "").trim(), tiefe); break;
                case "actionGroup": gruppe(s.optString("id", "").trim(), tiefe); break;
                case "manualClip":
                case "openApp": break;
                default: b.nie = true;   // Shell, Funk (WLAN/Bluetooth/Daten) und alles Neue
            }
        }
    }

    /** Gleicher Inhalt, unabhängig von der Reihenfolge der Felder und der Zahlenart. */
    static boolean gleich(Object a, Object b) {
        if (a instanceof JSONObject && b instanceof JSONObject) {
            JSONObject x = (JSONObject) a, y = (JSONObject) b;
            if (x.length() != y.length()) return false;
            for (String k : schluessel(x)) if (!y.has(k) || !gleich(x.opt(k), y.opt(k))) return false;
            return true;
        }
        if (a instanceof JSONArray && b instanceof JSONArray) {
            JSONArray x = (JSONArray) a, y = (JSONArray) b;
            if (x.length() != y.length()) return false;
            for (int i = 0; i < x.length(); i++) if (!gleich(x.opt(i), y.opt(i))) return false;
            return true;
        }
        if (a instanceof Number && b instanceof Number) return ((Number) a).doubleValue() == ((Number) b).doubleValue();
        return a == b || (a != null && a.equals(b));
    }
}
