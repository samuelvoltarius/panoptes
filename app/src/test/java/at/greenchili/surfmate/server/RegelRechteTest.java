package at.greenchili.surfmate.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.auth.Kopplungen;
import at.greenchili.surfmate.automation.action.Action;
import at.greenchili.surfmate.automation.action.Actions;
import at.greenchili.surfmate.automation.action.ApiAction;
import at.greenchili.surfmate.mqtt.VehicleControlCatalog;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/** 0.1.43.56: Über Regeln, Gruppen, Tasten und Knöpfe darf ein Handy nicht mehr als direkt ({@link RegelRechte}). */
public class RegelRechteTest {

    final JSONArray[] gespeichert = {new JSONArray()};
    Kopplungen k;
    JSONObject regeln = new JSONObject(), gruppen = new JSONObject(), tasten = new JSONObject();
    JSONArray knoepfe = new JSONArray();

    @Before
    public void auf() {
        k = new Kopplungen(new Kopplungen.Speicher() {
            public JSONArray lade() { return gespeichert[0]; }
            public boolean speichere(JSONArray g) { gespeichert[0] = g; return true; }
        });
        RegelRechte.quelle = new RegelRechte.Quelle() {
            public JSONObject regeln() { return regeln; }
            public JSONObject gruppen() { return gruppen; }
            public JSONObject tasten() { return tasten; }
            public JSONArray knoepfe() { return knoepfe; }
        };
    }

    @After
    public void ab() { RegelRechte.quelle = RegelRechte.SPEICHER; }

    String handy(String... mehr) {
        List<String> r = new ArrayList<>(Arrays.asList(Kopplungen.RECHT_WEB, Kopplungen.RECHT_EINSTELLUNGEN));
        r.addAll(Arrays.asList(mehr));
        String id = k.anlegen("Handy", Kopplungen.ART_HANDY, 1_000L);
        assertTrue(k.rechteSetzen(id, r));
        return id;
    }

    String alleRechte() {
        String id = k.anlegen("Alles", Kopplungen.ART_HANDY, 1_000L);
        assertTrue(k.rechteSetzen(id, new ArrayList<>(Kopplungen.RECHTE)));
        return id;
    }

    /** Grund der Ablehnung oder null. */
    String grund(String method, String pfad, Object body, String kid) {
        JSONObject a = WebSitzungRechte.pruefe(method, pfad, body.toString(), kid, k, 1L);
        return a == null ? null : a.optString("grund", "leer") + (a.has("recht") ? ":" + a.optString("recht") : "");
    }

    static JSONObject aktion(String typ, Object... variablen) throws Exception {
        JSONObject v = new JSONObject();
        for (int i = 0; i < variablen.length; i += 2) v.put((String) variablen[i], variablen[i + 1]);
        return new JSONObject().put("type", typ).put("variables", v);
    }

    static JSONObject regel(JSONObject... aktionen) throws Exception {
        return new JSONObject().put("name", "x").put("actions", new JSONArray(Arrays.asList(aktionen)));
    }

    static final String NEU = "/api/automations/automation";

    @SuppressWarnings("unchecked")
    static Map<String, Action> katalog() throws Exception {
        Field f = Actions.class.getDeclaredField("actions");
        f.setAccessible(true);
        return (Map<String, Action>) f.get(new Actions());
    }

    /** Jede Aktion mit Ziel-Pfad verlangt dasselbe wie der direkte Weg; neue Aktionen müssen hier eingeordnet werden. */
    @Test
    public void jedeAktionWieDerDirekteWeg() throws Exception {
        Field pfad = ApiAction.class.getDeclaredField("path"), rumpf = ApiAction.class.getDeclaredField("body");
        pfad.setAccessible(true);
        rumpf.setAccessible(true);
        Map<String, Action> alle = katalog();
        TreeSet<String> zu = new TreeSet<>();
        int api = 0;
        for (Map.Entry<String, Action> e : alle.entrySet()) {
            String r = RegelRechte.AKTIONEN.get(e.getKey());
            if (r == null) zu.add(e.getKey());
            if (!(e.getValue() instanceof ApiAction)) continue;
            api++;
            String p = (String) pfad.get(e.getValue());
            assertEquals(e.getKey() + " " + p, r == null ? WebSitzungRechte.NIE : r,
                    RegelRechte.pfadRecht(p.replace("${action}", "enable"), (String) rumpf.get(e.getValue())));
        }
        assertTrue("" + api, api > 60);
        assertEquals("gesperrte Aktionen; neue bewusst einordnen", new TreeSet<>(Arrays.asList(
                "adas_aeb", "adas_bsd", "adas_dow", "adas_elka", "adas_fcta", "adas_fctb", "adas_fcw", "adas_islc", "adas_rcta",
                "adas_rctb", "adas_rcw", "adas_slw", "adas_tla", "adas_tsr", "battery_hold", "brake_feel", "child_lock", "cpd",
                "drive_mode", "drl", "esp_control", "findCar", "flash", "hazard", "headlightLevel", "headlight_mode",
                "hold_battery", "httpExtern", "infotainment_rotation", "itac", "iviReboot", "lane_assist",
                "mirror_auto_follow_up", "mirror_fold", "moveAppToDisplay", "mqttPublish", "native_camera_view",
                "powertrain_mode", "radio", "regen_level", "screenshot", "shell", "steering_mode", "stopClusterCast", "sunroof",
                "sunshade", "tachoSeite", "tailgate", "uiNav", "welcomeLight", "windows", "windowsAll", "windowsPreset",
                "windowsVent", "wireless_charging", "wireless_charging_left", "wireless_charging_right")), zu);
        for (String id : RegelRechte.AKTIONEN.keySet()) assertTrue("gibt es nicht: " + id, alle.containsKey(id));
        for (String id : RegelRechte.TASTEN.keySet()) assertNotNull("gibt es nicht: " + id, VehicleControlCatalog.get(id));
    }

    @Test
    public void gesperrtesNichtSpeichernAuchMitAllenRechten() throws Exception {
        String h = alleRechte();
        for (String typ : new String[]{"windows", "windowsAll", "tailgate", "sunroof", "flash", "findCar", "hazard", "iviReboot",
                "shell", "mqttPublish", "httpExtern", "radio", "gibtsnicht", ""}) {
            assertEquals(typ, "nie_web", grund("POST", NEU, regel(aktion(typ)), h));
            assertEquals(typ, "nie_web", grund("PUT", NEU + "/abc", regel(aktion(typ)), h));
            assertEquals(typ, "nie_web", grund("POST", "/api/action-groups", regel(aktion(typ)), h));
            assertEquals(typ, "nie_web", grund("PUT", "/api/action-groups/g", regel(aktion(typ)), h));
        }
        assertTrue(WebSitzungRechte.pruefe("POST", NEU, regel(aktion("windows")).toString(), h, k, 1L).getString("text").length() > 20);
        // sonst-Zweig, Wenn/Schleife in beiden Zweigen
        assertEquals("nie_web", grund("POST", NEU, regel(aktion("showToast")).put("elseActions",
                new JSONArray().put(aktion("windows"))), h));
        for (String zweig : new String[]{"childActions", "elseActions"}) {
            JSONObject tief = aktion("loop").put(zweig, new JSONArray().put(aktion("tailgate")));
            assertEquals(zweig, "nie_web", grund("POST", NEU, regel(aktion("if").put(zweig, new JSONArray().put(tief))), h));
        }
        // zu tief oder falsche Form: nie durch
        JSONObject x = aktion("notification");
        for (int i = 0; i < 20; i++) x = aktion("if").put("childActions", new JSONArray().put(x));
        assertEquals("nie_web", grund("POST", NEU, regel(x), h));
        assertEquals("nie_web", grund("POST", NEU, new JSONObject().put("actions", "text"), h));
    }

    @Test
    public void jeAktionDasRechtDesDirektenWegs() throws Exception {
        String ohne = handy();
        assertNull(grund("POST", NEU, regel(aktion("notification"), aktion("pause"), aktion("surveillance")), ohne));
        String[][] f = {{"lock", Kopplungen.RECHT_ZUSPERREN}, {"setAc", Kopplungen.RECHT_KLIMA}, {"seat", Kopplungen.RECHT_KLIMA},
                {"showToast", Kopplungen.RECHT_SIGNAL}, {"readingLight", Kopplungen.RECHT_SIGNAL},
                {"startChargingNow", Kopplungen.RECHT_LADEN}, {"wallboxStrom", Kopplungen.RECHT_WALLBOX}};
        for (String[] e : f) {
            assertEquals("recht_fehlt:" + e[1], grund("POST", NEU, regel(aktion("notification"), aktion(e[0])), ohne));
            assertNull(e[0], grund("POST", NEU, regel(aktion("notification"), aktion(e[0])), handy(e[1])));
        }
        // ohne das Recht „Einstellungen“ gar keine Regel, auch keine harmlose
        String web = k.anlegen("Web", Kopplungen.ART_HANDY, 1L);
        assertTrue(k.rechteSetzen(web, Arrays.asList(Kopplungen.RECHT_WEB)));
        assertEquals("recht_fehlt:einstellungen", grund("POST", NEU, regel(aktion("notification")), web));
    }

    @Test
    public void ueberGruppenUndAndereRegeln() throws Exception {
        String h = alleRechte();
        gruppen.put("g1", regel(aktion("actionGroup", "groupId", "g2"))).put("g2", regel(aktion("windowsAll")))
                .put("kreis", regel(aktion("actionGroup", "groupId", "kreis")));
        regeln.put("auf", regel(aktion("tailgate"))).put("ok", regel(aktion("notification")));
        assertEquals("nie_web", grund("POST", NEU, regel(aktion("actionGroup", "groupId", "g1")), h));
        assertEquals("nie_web", grund("POST", NEU, regel(aktion("actionGroup", "groupId", "unbekannt")), h));
        assertNull(grund("POST", NEU, regel(aktion("actionGroup", "groupId", "kreis")), h));
        for (String a : new String[]{"enable", "toggle", ""}) {
            assertEquals(a, "nie_web", grund("POST", NEU, regel(aktion("automationControl", "target", "auf", "action", a)), h));
        }
        assertNull(grund("POST", NEU, regel(aktion("automationControl", "target", "auf", "action", "disable")), h));
        assertNull(grund("POST", NEU, regel(aktion("automationControl", "target", "ok", "action", "enable")), h));
        // Einspielen: jede Regel und Gruppe, verpackt oder blank
        JSONObject m = new JSONObject().put("a", regel(aktion("notification"))).put("b", regel(aktion("windows")));
        for (String p : new String[]{"/api/automations/import", "/api/action-groups/import"}) {
            String feld = p.contains("groups") ? "actionGroups" : "automations";
            assertEquals(p, "nie_web", grund("POST", p, m, h));
            assertEquals(p, "nie_web", grund("POST", p, new JSONObject().put(feld, m).put("replace", true), h));
            assertNull(p, grund("POST", p, new JSONObject().put(feld, new JSONObject().put("a", regel(aktion("notification")))), h));
        }
        // Gruppen derselben Datei kennen einander
        assertNull(grund("POST", "/api/action-groups/import", new JSONObject()
                .put("n1", regel(aktion("actionGroup", "groupId", "n2"))).put("n2", regel(aktion("notification"))), h));
    }

    @Test
    public void scharfSchaltenNurErlaubtesAusImmer() throws Exception {
        String h = alleRechte();
        regeln.put("auf", regel(aktion("windows"))).put("ok", regel(aktion("notification")));
        assertEquals("nie_web", grund("POST", "/api/automations/disable/auf", "{\"disabled\":false}", h));
        assertNull(grund("POST", "/api/automations/disable/auf", "{\"disabled\":true}", h));
        assertNull(grund("POST", "/api/automations/disable/ok", "{\"disabled\":false}", h));
        assertEquals("nie_web", grund("POST", "/api/automations/disable/%61uf", "{\"disabled\":false}", h));
        assertEquals("nie_web", grund("POST", "/api/automations/mode/auf", "{\"mode\":\"automatic\"}", h));
        for (String m : new String[]{"manual", "disabled", "probe"}) {
            assertNull(m, grund("POST", "/api/automations/mode/auf", "{\"mode\":\"" + m + "\"}", h));
        }
        assertNull(grund("DELETE", NEU + "/auf", "", h));
        // Fahr-Schutz: einschalten ja, ausschalten nein – auch nicht über die Roh-Einstellungen
        assertNull(grund("POST", "/api/automations/settings", "{\"drivingSafety\":{\"windows\":true}}", h));
        assertEquals("nie_web", grund("POST", "/api/automations/settings", "{\"drivingSafety\":{\"windows\":false}}", h));
        assertEquals("nie_web", grund("POST", "/api/settings/unified",
                "{\"section\":\"drivingSafety\",\"data\":{\"windows\":false}}", h));
        // Ereignisse und Tastendrücke meldet nur die App am Auto
        assertEquals("nie_web", grund("POST", "/api/automations/event", "{\"event\":\"callState\",\"value\":\"ringing\"}", h));
        assertEquals("nie_web", grund("POST", "/api/keymap/inject", "{\"keycode\":3}", h));
    }

    static JSONObject taste(int code, JSONObject aktion) throws Exception {
        return new JSONObject().put("keycode", code).put("action", aktion);
    }

    static JSONObject schritt(String kind, String... felder) throws Exception {
        JSONObject o = new JSONObject().put("kind", kind);
        for (int i = 0; i < felder.length; i += 2) o.put(felder[i], felder[i + 1]);
        return o;
    }

    @Test
    public void tastenUndKnoepfe() throws Exception {
        String h = alleRechte();
        gruppen.put("g", regel(aktion("windows")));
        regeln.put("auf", regel(aktion("tailgate")));
        JSONObject[] zu = {schritt("catalog", "key", "windows_all", "payload", "OPEN"), schritt("catalog", "key", "tailgate"),
                schritt("catalog", "key", "hazard"), schritt("catalog", "key", "gibtsnicht"), schritt("vehicle", "action", "flash"),
                schritt("vehicle", "action", "find_car"), schritt("api", "path", "/api/vehicle/window"),
                schritt("api", "path", "/api/vehicle/trunk"), schritt("api", "path", "/api/vehicle/lights", "body", "{\"target\":\"dayTimeLight\"}"),
                schritt("api", "path", "/api/system/ivi-reboot"), schritt("api", "path", "/api/bs/../vehicle/window"),
                schritt("api", "path", "/api/gibtsnicht"), schritt("shell", "command", "id"), schritt("radio"), schritt("neu"),
                schritt("actionGroup", "id", "g"), schritt("actionGroup", "id", "weg"), schritt("automation", "id", "auf")};
        for (JSONObject z : zu) {
            JSONObject folge = new JSONObject().put("kind", "sequence").put("steps", new JSONArray()
                    .put(schritt("openApp", "package", "a.b")).put(z));
            for (JSONObject a : new JSONObject[]{z, folge}) {
                JSONObject t = new JSONObject().put("bindings", new JSONArray().put(taste(1, a)));
                JSONObject kn = new JSONObject().put("buttons", new JSONArray().put(new JSONObject().put("id", "b").put("action", a)));
                assertEquals(a.toString(), "nie_web", grund("POST", "/api/keymap/config", t, h));
                assertEquals(a.toString(), "nie_web", grund("POST", "/api/quick-controls", kn, h));
                assertEquals(a.toString(), "nie_web", grund("POST", "/api/settings/unified",
                        new JSONObject().put("section", "keymap").put("data", t), h));
                assertEquals(a.toString(), "nie_web", grund("POST", "/api/settings/unified",
                        new JSONObject().put("section", "quickControls").put("data", kn), h));
            }
        }
        JSONArray gut = new JSONArray().put(taste(1, schritt("catalog", "key", "seat_heat_driver", "payload", "low")))
                .put(taste(2, schritt("openApp", "package", "a.b"))).put(taste(3, schritt("vehicle", "action", "lock")));
        assertNull(grund("POST", "/api/keymap/config", new JSONObject().put("bindings", gut), h));
        assertEquals("recht_fehlt:klima", grund("POST", "/api/keymap/config", new JSONObject().put("bindings", gut),
                handy(Kopplungen.RECHT_ZUSPERREN)));
    }

    /** Am Auto belegte Tasten stören das Speichern vom Handy nicht, solange sie bleiben, wie sie sind. */
    @Test
    public void unveraenderteTastenBleibenErlaubt() throws Exception {
        String h = alleRechte();
        tasten = new JSONObject("{\"allowAdvanced\":true,\"bindings\":[{\"keycode\":7,\"action\":{\"kind\":\"catalog\",\"key\":\"windows_all\"}}]}");
        String alt = "{\"action\":{\"key\":\"windows_all\",\"kind\":\"catalog\"},\"keycode\":7}";
        String neu = "{\"keycode\":8,\"action\":{\"kind\":\"openApp\",\"package\":\"a.b\"}}";
        assertNull(grund("POST", "/api/keymap/config", "{\"allowAdvanced\":true,\"bindings\":[" + alt + "," + neu + "]}", h));
        assertEquals("nie_web", grund("POST", "/api/keymap/config",
                "{\"bindings\":[" + alt.replace("7", "9") + "]}", h));
        tasten = new JSONObject();
        assertEquals("Shell auf Tasten nur am Auto", "nie_web",
                grund("POST", "/api/keymap/config", "{\"allowAdvanced\":true,\"bindings\":[]}", h));
        knoepfe = new JSONArray("[{\"id\":\"b\",\"action\":{\"kind\":\"vehicle\",\"action\":\"flash\"}}]");
        assertNull(grund("POST", "/api/quick-controls", new JSONObject().put("buttons", knoepfe), h));
    }

    @Test
    public void ueberDenAssistenten() throws Exception {
        String klima = handy(Kopplungen.RECHT_KLIMA), ohne = handy();
        String temp = "{\"action\":{\"type\":\"climate_temperature\",\"temperatureC\":21,\"zone\":0}}";
        assertNull(grund("POST", RegelRechte.KI_AKTION, temp, klima));
        assertEquals("recht_fehlt:klima", grund("POST", RegelRechte.KI_AKTION, temp, ohne));
        assertEquals("nie_web", grund("POST", RegelRechte.KI_AKTION, "{\"action\":{\"type\":\"sunshade\",\"operation\":\"open\"}}", klima));
        regeln.put("a", regel(aktion("setAc")));
        String start = "{\"action\":{\"type\":\"run_automation\",\"automationId\":\"a\"}}";
        assertNull(grund("POST", RegelRechte.KI_AKTION, start, klima));
        assertEquals("recht_fehlt:klima", grund("POST", RegelRechte.KI_AKTION, start, ohne));
        assertEquals("nie_web", grund("POST", RegelRechte.KI_REGEL,
                new JSONObject().put("automation", regel(aktion("windows"))), klima));
        // der Weg des Assistenten zum Kern ist genau dieser
        assertFalse(WebSitzungRechte.geregelt("/api/genai/chat"));
    }

    @Test
    public void leseFehlerSperrt() {
        RegelRechte.quelle = new RegelRechte.Quelle() {
            public JSONObject regeln() { throw new IllegalStateException(); }
            public JSONObject gruppen() { throw new IllegalStateException(); }
            public JSONObject tasten() { throw new IllegalStateException(); }
            public JSONArray knoepfe() { throw new IllegalStateException(); }
        };
        String h = alleRechte();
        assertEquals("nie_web", grund("POST", "/api/automations/mode/a", "{\"mode\":\"automatic\"}", h));
        assertEquals("nie_web", grund("POST", "/api/keymap/config", "{\"bindings\":[]}", h));
    }
}
