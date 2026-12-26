package at.greenchili.surfmate.planer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/**
 * 0.1.43.41 Rundgang: (1) Bestätigen der Autowerte von außen bleibt gesperrt, scheitert aber nie still;
 * (2) Versandstatus von {@code auto-zustand} und je Fahrt lesbar über {@code GET /api/planer/verbindung} – Zeit,
 * HTTP-Code, Feldnamen, nie Koordinaten oder Werte.
 */
public class PlanerVersandStatusTest {

    /** Pfade ab dem Repo (app/…); Tests laufen im Modul app, daher ohne den Vorsatz. */
    private static String lies(String rel) throws Exception {
        String r = rel.startsWith("app/") ? rel.substring(4) : rel;
        return new String(Files.readAllBytes(Paths.get(r)), StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------ (1) nie still scheitern

    @Test
    public void vonAussenGesperrtMitGrundUndSatz() throws Exception {
        JSONObject a = AutowerteWahl.nurAmAutoAntwort();
        assertFalse(a.getBoolean("ok"));
        assertEquals(AutowerteWahl.GRUND_NUR_AM_AUTO, a.getString("grund"));
        assertTrue(a.getString("text").length() > 10);
        assertTrue(AutowerteWahl.nurAmAutoPfad("/api/planer/autowerte"));
        assertTrue(AutowerteWahl.nurAmAutoPfad("/api/planer/verbinden"));
        assertFalse(AutowerteWahl.nurAmAutoPfad("/api/planer/verbindung"));
        // Sperre bleibt: Kopplungen dürfen nicht bestätigen
        assertTrue(at.greenchili.surfmate.server.ExternGuard.blocks("POST", "/api/planer/autowerte"));
        assertTrue(at.greenchili.surfmate.server.ExternGuard.blocks("POST", "/api/planer/verbinden"));
    }

    @Test
    public void serverAntwortetMitGrundStattStumm() throws Exception {
        String h = lies("app/src/main/java/at/greenchili/surfmate/server/EinstellungenApiHandler.java");
        int i = h.indexOf("\"/api/planer/autowerte\") && method.equals(\"POST\")");
        assertTrue(i > 0);
        assertTrue("autowerte von außen → nurAmAuto", h.substring(i, i + 300).contains("nurAmAuto(out)"));
        String s = lies("app/src/main/java/at/greenchili/surfmate/server/HttpServer.java");
        assertTrue("ExternGuard-Sperre gibt für Planer-Einwilligung JSON mit Grund",
                s.contains("AutowerteWahl.nurAmAutoPfad(pathOnly)"));
        for (String l : new String[] {"de", "en", "fr", "it", "nl", "es", "pt", "tr", "pl", "hu"}) {
            JSONObject k = new JSONObject(lies("app/src/main/assets/server-i18n/" + l + ".json"));
            assertTrue(l, k.getJSONObject("errors").getString("planer_nur_am_auto").length() > 10);
        }
    }

    @Test
    public void oberflaecheSagtNurAmAutoOderImHeimnetz() throws Exception {
        String s = lies("app/src/main/assets/web/local/system.html");
        assertTrue(s.contains("id=\"planerAwNurAuto\""));
        assertTrue(s.contains("Nur am Auto oder im Heimnetz bestätigen."));
        assertTrue("Fehler bleibt sichtbar stehen", s.contains("id=\"planerFehler\""));
        assertTrue(s.contains("nur_am_auto_oder_heimnetz"));
        assertTrue("Versandstatus klein in der Karte", s.contains("id=\"planerVersand\""));
        for (String l : new String[] {"de", "en", "fr", "it", "nl", "es", "pt", "tr", "pl", "hu"}) {
            JSONObject sys = new JSONObject(lies("app/src/main/assets/web/i18n/" + l + ".json")).getJSONObject("system");
            for (String k : new String[] {"planer_aw_nur_auto", "planer_aw_nur_auto_fehler", "planer_versand_zustand",
                    "planer_versand_fahrt", "planer_versand_ok", "planer_versand_teile", "planer_versand_nichts",
                    "planer_versand_kein_netz"}) {
                assertTrue(l + ":" + k, sys.optString(k, "").length() > 0);
            }
        }
    }

    // ------------------------------------------------------------ (2) Versandstatus

    private static final class FEnv implements FaktorLernen.Umgebung {
        JSONObject datei;
        public boolean einwilligung() { return true; }
        public String[] geraeteToken() { return AutoZustandTest.TOKEN; }
        public String fahrzeug() { return "BYD Dolphin Surf Comfort"; }
        public String autoId() { return "a-0123456789abcdef"; }
        public JSONObject lade() {
            try { return datei == null ? null : new JSONObject(datei.toString()); } catch (Exception e) { throw new RuntimeException(e); }
        }
        public void speichere(JSONObject z) {
            try { datei = new JSONObject(z.toString()); } catch (Exception e) { throw new RuntimeException(e); }
        }
        @Override public boolean autowerte() { return true; }
        @Override public void einwilligungAus() { }
    }

    @Test
    public void zustandMitZeitCodeUndFeldnamenOhneKoordinaten() throws Exception {
        AutoZustandTest.Netz n = new AutoZustandTest.Netz();
        AutoZustandTest.Env e = new AutoZustandTest.Env();
        e.positionEin = true;
        AutoZustand z = new AutoZustand(n, e);
        e.m = new AutoZustand.Messung(64.5, 182, false, Double.NaN, 1_000L).mitPosition(48.2, 16.37, 1_000L);
        z.takt(1_000L);
        assertTrue("es ging etwas raus", n.ops.contains("auto-zustand"));
        JSONObject st = z.zustand();
        assertEquals(200, st.getInt("code"));
        assertEquals(1_000L, st.getLong("letzterVersuch"));
        assertEquals(1_000L, st.getLong("letzterVersand"));
        JSONArray t = st.getJSONArray("teile");
        String text = st.toString();
        assertTrue(text.contains("\"soc\""));
        assertFalse("keine Kennung", text.contains("a-0123456789abcdef"));
        assertFalse("keine Koordinate", text.contains("48.2") || text.contains("16.37") || text.contains("\"lat\""));
        for (int i = 0; i < t.length(); i++) assertFalse(t.getString(i).equals("auto") || t.getString(i).equals("zeit"));
    }

    @Test
    public void zustandMerktNetzfehlerAlsCodeNull() throws Exception {
        AutoZustandTest.Netz n = new AutoZustandTest.Netz();
        n.standardCode = -1;   // kein Netz
        AutoZustandTest.Env e = new AutoZustandTest.Env();
        AutoZustand z = new AutoZustand(n, e);
        e.m = new AutoZustand.Messung(50, 100, false, Double.NaN, 5_000L);
        z.takt(5_000L);
        JSONObject st = z.zustand();
        assertEquals(0, st.getInt("code"));
        assertEquals(5_000L, st.getLong("letzterVersuch"));
        assertFalse("nie angekommen", st.has("letzterVersand"));
    }

    @Test
    public void fahrtMitWegCodeUndFeldnamen() throws Exception {
        AutoZustandTest.Netz n = new AutoZustandTest.Netz();
        FEnv e = new FEnv();
        FaktorLernen fl = new FaktorLernen(n, e);
        FaktorLernen.Fahrt f = new FaktorLernen.Fahrt();
        f.km = 82.4; f.dauerMin = 55; f.socStart = 80; f.socEnde = 52; f.kwhStart = 30.0; f.kwhEnde = 18.1;
        f.tempC = 4.0; f.aufM = 120.0; f.abM = 90.0;
        fl.fahrtBeendet(f);
        fl.takt(10_000L);
        JSONObject st = fl.stand();
        assertEquals("fahrt-kennzahlen", st.getString("weg"));
        assertEquals(200, st.getInt("code"));
        assertEquals(10_000L, st.getLong("letzterVersand"));
        String t = st.getJSONArray("teile").toString();
        assertTrue(t.contains("\"km\"") && t.contains("\"dauer_min\""));
        assertFalse("keine fahrt_id", t.contains("fahrt_id"));
        assertFalse("keine Kennung", st.toString().contains("a-0123456789abcdef"));
    }

    @Test
    public void verbindungsApiTraegtVersand() throws Exception {
        String h = lies("app/src/main/java/at/greenchili/surfmate/server/EinstellungenApiHandler.java");
        int i = h.indexOf("\"/api/planer/verbindung\") && method.equals(\"GET\")");
        assertTrue(i > 0);
        String block = h.substring(i, h.indexOf("return true;", i));
        assertTrue(block.contains("st.put(\"versand\", at.greenchili.surfmate.planer.AutowerteWahl.versand())"));
        assertTrue("weiter nie extern", block.contains("isExternRequest()"));
    }

    // ------------------------------------------------------------ 0.1.43.43 Form der Antwort

    /** Oben genau {@code zustand} und {@code fahrt}, jeder Teil immer mit nicht leerem {@code status}. */
    private static void formFest(JSONObject v) {
        assertEquals("oben nur zustand und fahrt (kein versand.status)", 2, v.length());
        assertFalse(v.has("status"));
        for (String k : new String[] {"zustand", "fahrt"}) {
            JSONObject t = v.optJSONObject(k);
            assertTrue(k + " ist ein Objekt", t != null);
            assertTrue(k + ".status nicht leer", t.optString("status", "").length() > 0);
        }
    }

    @Test
    public void versandFehlenDieTeile_stehtNochNichtGestartet() throws Exception {
        JSONObject v = AutowerteWahl.versand(null, null);
        formFest(v);
        assertEquals(AutowerteWahl.NOCH_NICHT_GESTARTET, v.getJSONObject("zustand").getString("status"));
        assertEquals(AutowerteWahl.NOCH_NICHT_GESTARTET, v.getJSONObject("fahrt").getString("status"));
        assertEquals("nur der Status", 1, v.getJSONObject("zustand").length());
        assertEquals("nur der Status", 1, v.getJSONObject("fahrt").length());
    }

    @Test
    public void versandLeereTeileOderOhneStatus_stehtNochNichtGestartet() throws Exception {
        JSONObject v = AutowerteWahl.versand(new JSONObject(), new JSONObject().put("offen", 0).put("status", ""));
        formFest(v);
        assertEquals(AutowerteWahl.NOCH_NICHT_GESTARTET, v.getJSONObject("zustand").getString("status"));
        assertEquals(AutowerteWahl.NOCH_NICHT_GESTARTET, v.getJSONObject("fahrt").getString("status"));
        assertEquals("übrige Felder bleiben", 0, v.getJSONObject("fahrt").getInt("offen"));
    }

    @Test
    public void versandMitDaten_bleibtUnveraendert() throws Exception {
        JSONObject z = new JSONObject().put("status", "geparkt").put("letzterVersand", 1000L).put("code", 200);
        JSONObject f = new JSONObject().put("status", "aktuell").put("fahrten", 0).put("offen", 0);
        JSONObject v = AutowerteWahl.versand(z, f);
        formFest(v);
        assertEquals("geparkt", v.getJSONObject("zustand").getString("status"));
        assertEquals(200, v.getJSONObject("zustand").getInt("code"));
        assertEquals("aktuell", v.getJSONObject("fahrt").getString("status"));
        assertEquals(0, v.getJSONObject("fahrt").getInt("fahrten"));
    }

    @Test
    public void versandEchteTeileVorDemErstenTakt_habenStatus() throws Exception {
        // frisch gebaut, noch kein Takt: Startwert „aus“ in beiden Teilen, nie leer
        AutoZustand z = new AutoZustand(new AutoZustandTest.Netz(), new AutoZustandTest.Env());
        FaktorLernen fl = new FaktorLernen(new AutoZustandTest.Netz(), new FEnv());
        JSONObject v = AutowerteWahl.versand(z.zustand(), fl.stand());
        formFest(v);
        assertEquals("aus", v.getJSONObject("zustand").getString("status"));
        assertEquals("aus", v.getJSONObject("fahrt").getString("status"));
    }

    @Test
    public void versandAusnahmenLandenInDerFestenForm() throws Exception {
        String w = lies("app/src/main/java/at/greenchili/surfmate/planer/AutowerteWahl.java");
        int i = w.indexOf("public static JSONObject versand()");
        assertTrue(i > 0);
        String block = w.substring(i, w.indexOf("return versand(zustand, fahrt);", i));
        assertTrue("beide Teile einzeln abgefangen", block.contains("catch (Throwable"));
        assertTrue(block.contains("AutoZustand.laufzeit().zustand()") && block.contains("FaktorLernen.laufzeit().stand()"));
    }
}
