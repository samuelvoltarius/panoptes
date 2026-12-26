package at.greenchili.surfmate.planer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.server.ExternGuard;

import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

/**
 * 0.1.43.40 Autowerte: die App-Seite gegen die Vertragsbeispiele aus panoptes-gemeinsam 59dd58a
 * ({@code web/shared/gemeinsam/vertraege/auto-planer/}, AUTOWERTE_VERTRAG §5).
 */
public class AutowerteVertragTest {

    private static JSONObject vertrag(String name) throws Exception {
        return new JSONObject(GemeinsamFahrzeugeTest.lies(GemeinsamFahrzeugeTest.gemeinsam("vertraege/auto-planer/" + name)));
    }

    private static Set<String> schluessel(JSONObject o) {
        Set<String> s = new HashSet<>();
        Iterator<String> it = o.keys();
        while (it.hasNext()) s.add(it.next());
        return s;
    }

    private static void gleicheArt(JSONObject soll, JSONObject ist) throws Exception {
        for (String k : schluessel(ist)) {
            if (!soll.has(k)) continue;
            Object a = soll.get(k), b = ist.get(k);
            assertEquals(k, a instanceof Number, b instanceof Number);
            assertEquals(k, a instanceof String, b instanceof String);
            assertEquals(k, a instanceof Boolean, b instanceof Boolean);
        }
    }

    // ------------------------------------------------------------ auto-zustand

    private static final class Env implements AutoZustand.Umgebung {
        boolean autowerte = true;
        AutoZustand.Messung m;
        boolean gesendet;
        public boolean einwilligung() { return true; }
        public boolean positionEinwilligung() { return false; }
        public String autoId() { return "a-0123456789abcdef"; }
        public String[] geraeteToken() { return AutoZustandTest.TOKEN; }
        public AutoZustand.Messung messung() { return m; }
        public boolean hatGesendet() { return gesendet; }
        public void merkeGesendet(boolean v) { gesendet = v; }
        public boolean hatPositionGesendet() { return false; }
        public void merkePositionGesendet(boolean v) { }
        @Override public String fahrzeug() { return "BYD Dolphin Surf Comfort"; }
        @Override public boolean autowerteEinwilligung() { return autowerte; }
    }

    private static AutoZustand.Messung messung(long t, Boolean acc) {
        return new AutoZustand.Messung(64.5, 182, false, Double.NaN, t).mitAcc(acc).mitAutowerten(96.4, 3.5, 8.0);
    }

    @Test
    public void geparktMitSohUndTemperaturenWieImVertrag() throws Exception {
        JSONObject soll = vertrag("auto-zustand-autowerte.anfrage.json");
        AutoZustandTest.Netz n = new AutoZustandTest.Netz();
        Env e = new Env();
        AutoZustand z = new AutoZustand(n, e);
        e.m = messung(1_000L, true);
        z.takt(1_000L);                       // fährt
        e.m = messung(400_000L, false);
        z.takt(400_000L);                     // abgestellt
        JSONObject b = n.bodies.get(n.bodies.size() - 1);
        assertEquals("geparkt", b.getString("zustand"));
        assertTrue(b.getBoolean("abgestellt"));
        assertEquals(64.5, b.getDouble("soc"), 1e-9);
        assertEquals("BYD Dolphin Surf Comfort", b.getString("fahrzeug"));
        assertEquals(96.4, b.getDouble("soh"), 1e-9);
        assertEquals(3.5, b.getDouble("aussen_c"), 1e-9);
        assertEquals(8.0, b.getDouble("akku_c"), 1e-9);
        Set<String> erlaubt = schluessel(soll);
        erlaubt.addAll(Arrays.asList("abgestellt", "modell_id", "variante", "akku_kwh", "akku_quelle"));
        for (String k : schluessel(b)) assertTrue("nicht im Vertrag: " + k, erlaubt.contains(k));
        gleicheArt(soll, b);
        // Fahrt-Meldung trägt "faehrt"
        JSONObject f = n.bodies.get(0);
        assertEquals("faehrt", f.getString("zustand"));
        assertFalse(f.has("position"));
    }

    @Test
    public void ohneEinwilligungKeineAutowerte() throws Exception {
        AutoZustandTest.Netz n = new AutoZustandTest.Netz();
        Env e = new Env();
        e.autowerte = false;
        e.m = messung(1_000L, null);
        new AutoZustand(n, e).takt(1_000L);
        JSONObject b = n.bodies.get(0);
        for (String k : new String[] {"soh", "aussen_c", "akku_c", "zustand"}) assertFalse(k, b.has(k));
        assertEquals("BYD Dolphin Surf Comfort", b.getString("fahrzeug"));
    }

    @Test
    public void temperaturenNurZusammenUndImBereich() throws Exception {
        JSONObject b = new JSONObject();
        AutoZustand.autowerteEinsetzen(b, new AutoZustand.Messung(50, 0, false, 0, 0).mitAutowerten(96, 3, Double.NaN));
        assertTrue(b.has("soh"));
        assertFalse(b.has("aussen_c"));
        assertFalse(b.has("akku_c"));
        b = new JSONObject();
        AutoZustand.autowerteEinsetzen(b, new AutoZustand.Messung(50, 0, false, 0, 0).mitAutowerten(40, 3, 99));
        assertEquals(0, b.length());   // soh < 50, Akku > 80
    }

    @Test
    public void temperaturAenderungZaehltNurMitAutowerten() {
        AutoZustand.Messung alt = new AutoZustand.Messung(60, 0, false, 0, 0).mitAutowerten(96, 3.0, 8.0);
        AutoZustand.Messung neu = new AutoZustand.Messung(60, 0, false, 0, 0).mitAutowerten(96, 4.2, 8.0);
        assertTrue(AutoZustand.geaendert(neu, alt, true));
        assertFalse(AutoZustand.geaendert(neu, alt, false));
        AutoZustand.Messung klein = new AutoZustand.Messung(60, 0, false, 0, 0).mitAutowerten(96, 3.6, 8.4);
        assertFalse(AutoZustand.geaendert(klein, alt, true));
    }

    @Test
    public void planerWerteAusDemAbrpWeg() {
        double[] w = at.greenchili.surfmate.abrp.AbrpTelemetryService.planerWerte(null, 96.4);
        assertEquals(96.4, w[0], 1e-9);
        assertTrue(Double.isNaN(w[1]) && Double.isNaN(w[2]));
        assertTrue(Double.isNaN(at.greenchili.surfmate.abrp.AbrpTelemetryService.planerWerte(null, 0)[0]));
    }

    // ------------------------------------------------------------ fahrt-kennzahlen (über FaktorLernen, ein Versand)

    private static final class FEnv implements FaktorLernen.Umgebung {
        boolean ein = true, autowerte = true, ausGerufen;
        JSONObject datei;
        public boolean einwilligung() { return ein; }
        public String[] geraeteToken() { return AutoZustandTest.TOKEN; }
        public String fahrzeug() { return "BYD Dolphin Surf Comfort"; }
        public String autoId() { return "a-0123456789abcdef"; }
        public JSONObject lade() {
            try { return datei == null ? null : new JSONObject(datei.toString()); } catch (Exception e) { throw new RuntimeException(e); }
        }
        public void speichere(JSONObject z) {
            try { datei = new JSONObject(z.toString()); } catch (Exception e) { throw new RuntimeException(e); }
        }
        @Override public boolean autowerte() { return autowerte; }
        @Override public void einwilligungAus() { ein = false; ausGerufen = true; }
    }

    private static FaktorLernen.Fahrt fahrt() {
        FaktorLernen.Fahrt f = new FaktorLernen.Fahrt();
        f.km = 82.4; f.dauerMin = 55; f.socStart = 80; f.socEnde = 52; f.kwhStart = 30.0; f.kwhEnde = 18.1;
        f.tempC = 4.0; f.aufM = 120.0; f.abM = 90.0;
        return f;
    }

    private static List<String> ohne(List<String> ops, String op) {
        List<String> l = new ArrayList<>(ops);
        l.removeIf(op::equals);
        return l;
    }

    @Test
    public void rumpfHatGenauDieVertragsfelder() throws Exception {
        JSONObject soll = vertrag("fahrt-kennzahlen.anfrage.json");
        JSONObject b = FahrtKennzahlen.anfrage("a-0123456789abcdef", fahrt(), FahrtKennzahlen.zufall());
        assertEquals(schluessel(soll), schluessel(b));
        gleicheArt(soll, b);
        assertEquals(11.9, b.getDouble("kwh"), 1e-9);
        for (String k : schluessel(soll)) assertTrue("Vertragsfeld erlaubt: " + k, FahrtKennzahlen.ERLAUBT.contains(k));
        FaktorLernen.Fahrt f = fahrt();
        f.kwhStart = 0; f.kwhEnde = 0;
        JSONObject e = FahrtKennzahlen.anfrage("a-0123456789abcdef", f, FahrtKennzahlen.zufall());
        assertTrue(e.has("soc_start") && e.has("soc_ende") && !e.has("kwh"));
        for (String k : schluessel(e)) assertTrue("nicht erlaubt: " + k, FahrtKennzahlen.ERLAUBT.contains(k));
        for (String verboten : new String[] {"start", "ziel", "position", "lat", "lon", "zeit", "datum", "uhrzeit", "kennzeichen", "vin"}) {
            assertFalse(verboten, FahrtKennzahlen.ERLAUBT.contains(verboten));
        }
    }

    @Test
    public void fahrtIdZufaelligUndGueltig() {
        String a = FahrtKennzahlen.zufall(), b = FahrtKennzahlen.zufall();
        assertTrue(a.matches("^[0-9a-f]{16}$"));
        assertTrue(FahrtKennzahlen.idGueltig(a));
        assertNotEquals(a, b);
    }

    @Test
    public void nurFahrtenAb10KmUnd8MinOhneLaden() {
        assertTrue(FahrtKennzahlen.taugt(fahrt()));
        FaktorLernen.Fahrt kurz = fahrt(); kurz.km = 9.9; kurz.dauerMin = 20;
        assertFalse(FahrtKennzahlen.taugt(kurz));
        FaktorLernen.Fahrt schnell = fahrt(); schnell.km = 12; schnell.dauerMin = 7.5;
        assertFalse(FahrtKennzahlen.taugt(schnell));
        FaktorLernen.Fahrt geladen = fahrt(); geladen.socEnde = 85;
        assertFalse(FahrtKennzahlen.taugt(geladen));
        FaktorLernen.Fahrt langsam = fahrt(); langsam.km = 10; langsam.dauerMin = 60;   // 10 km/h
        assertFalse(FahrtKennzahlen.taugt(langsam));
    }

    @Test
    public void einVersandJeFahrtStattModellVerbrauch() throws Exception {
        AutoZustandTest.Netz n = new AutoZustandTest.Netz();
        FEnv e = new FEnv();
        FaktorLernen fl = new FaktorLernen(n, e);
        fl.fahrtBeendet(fahrt());
        n.antworten.add(new PlanerVerbindung.Antwort(200, new JSONObject()));                     // autowerte/lernen an
        n.antworten.add(new PlanerVerbindung.Antwort(0, null));                                   // Netzfehler
        fl.takt(1_000L);
        assertEquals(Arrays.asList("autowerte/lernen", "fahrt-kennzahlen"), n.ops);
        assertEquals(schluessel(vertrag("autowerte-lernen.anfrage.json")), schluessel(n.bodies.get(0)));
        assertTrue(n.bodies.get(0).getBoolean("an"));
        String id = n.bodies.get(1).getString("fahrt_id");
        fl.takt(2_000L);                                                                           // Backoff
        assertEquals(2, n.ops.size());
        n.antworten.add(new PlanerVerbindung.Antwort(200, vertrag("fahrt-kennzahlen.antwort.json")));
        fl.takt(1_000L + 61_000L);
        assertEquals("fahrt-kennzahlen", n.ops.get(2));
        assertEquals("gleiche fahrt_id nach Netzfehler", id, n.bodies.get(2).getString("fahrt_id"));
        assertEquals("a-0123456789abcdef", n.bodies.get(2).getString("auto"));
        assertFalse("kein zweiter Versand der Fahrt", n.ops.contains("modell-verbrauch"));
        assertEquals("danach wie bisher genau der Faktor", "mein-faktor", n.ops.get(n.ops.size() - 1));
        JSONObject st = fl.stand();
        assertEquals(0, st.getInt("offen"));
        assertEquals(4, st.getJSONObject("gelernt").getInt("fahrten"));
        assertEquals(1, st.getInt("fahrten"));   // Verhältnis 1,12 aus der Antwort in der eigenen Liste
    }

    @Test
    public void ohneBestaetigtenSatzAllesWieBisher() throws Exception {
        AutoZustandTest.Netz n = new AutoZustandTest.Netz();
        FEnv e = new FEnv();
        e.autowerte = false;
        n.antworten.add(new PlanerVerbindung.Antwort(200, new JSONObject().put("modell_kwh", 10.0).put("modell", "physik-1")));
        FaktorLernen fl = new FaktorLernen(n, e);
        fl.fahrtBeendet(fahrt());
        fl.takt(1_000L);
        assertEquals(Arrays.asList("modell-verbrauch", "mein-faktor"), n.ops);
    }

    @Test
    public void antwort409SchaltetDenSchalterAus() throws Exception {
        AutoZustandTest.Netz n = new AutoZustandTest.Netz();
        FEnv e = new FEnv();
        FaktorLernen fl = new FaktorLernen(n, e);
        fl.fahrtBeendet(fahrt());
        fl.fahrtBeendet(fahrt());
        n.antworten.add(new PlanerVerbindung.Antwort(200, new JSONObject()));
        n.antworten.add(new PlanerVerbindung.Antwort(409, new JSONObject().put("fehler", "aus")));
        fl.takt(1_000L);
        assertTrue(e.ausGerufen);
        assertFalse(e.ein);
        assertEquals("am_konto_aus", fl.stand().getString("status"));
        assertEquals(0, fl.stand().getInt("offen"));
        int vorher = n.ops.size();
        fl.fahrtBeendet(fahrt());
        fl.takt(5_000_000L);
        assertEquals("nach 409 nichts mehr senden (auch kein lernen:aus)", vorher, n.ops.size());
    }

    @Test
    public void antwort400VerwirftNurDieseFahrt() throws Exception {
        AutoZustandTest.Netz n = new AutoZustandTest.Netz();
        FEnv e = new FEnv();
        FaktorLernen fl = new FaktorLernen(n, e);
        fl.fahrtBeendet(fahrt());
        fl.fahrtBeendet(fahrt());
        n.antworten.add(new PlanerVerbindung.Antwort(200, new JSONObject()));
        n.antworten.add(new PlanerVerbindung.Antwort(400, new JSONObject().put("fehler", "unplausibel")));
        n.antworten.add(new PlanerVerbindung.Antwort(200, vertrag("fahrt-kennzahlen.antwort.json")));
        fl.takt(1_000L);
        List<String> fk = new ArrayList<>();
        for (int i = 0; i < n.ops.size(); i++) if ("fahrt-kennzahlen".equals(n.ops.get(i))) fk.add(n.bodies.get(i).getString("fahrt_id"));
        assertEquals(2, fk.size());
        assertNotEquals(fk.get(0), fk.get(1));
        assertEquals(0, fl.stand().getInt("offen"));
    }

    @Test
    public void ausschaltenImAutoLoeschtAmPlanerEinmal() throws Exception {
        AutoZustandTest.Netz n = new AutoZustandTest.Netz();
        FEnv e = new FEnv();
        FaktorLernen fl = new FaktorLernen(n, e);
        fl.takt(1_000L);                     // lernen:an
        e.ein = false;
        fl.fahrtBeendet(fahrt());            // ohne Einwilligung: nichts liegen lassen
        fl.takt(2_000L);
        fl.takt(3_000L);
        assertEquals(Arrays.asList("autowerte/lernen", "autowerte/lernen"), n.ops);
        assertEquals(vertrag("autowerte-lernen.anfrage.json").toString(), n.bodies.get(1).toString());
    }

    @Test
    public void ohneEinwilligungNieEinAufruf() {
        AutoZustandTest.Netz n = new AutoZustandTest.Netz();
        FEnv e = new FEnv();
        e.ein = false;
        FaktorLernen fl = new FaktorLernen(n, e);
        fl.fahrtBeendet(fahrt());
        fl.takt(1_000L);
        fl.takt(100_000_000L);
        assertTrue(n.ops.isEmpty());
    }

    // ------------------------------------------------------------ plan

    @Test
    public void planMitSocStartAutoWieImVertrag() throws Exception {
        JSONObject soll = vertrag("plan-autowerte.anfrage.json");
        String body = "{\"start\":[47,13],\"ziel\":[48,16],\"soc_start\":\"auto\",\"_soc_jetzt\":64,\"soc_ziel_min\":15}";
        JSONObject b = new JSONObject(AutowertePlan.einsetzen(body, true, "a-0123456789abcdef"));
        assertEquals("auto", b.getString("soc_start"));
        assertEquals("a-0123456789abcdef", b.getString("auto"));
        assertFalse(b.has(AutowertePlan.FELD_JETZT));
        gleicheArt(soll, b);
        // ohne Einwilligung/Schlüssel: die Zahl wie bisher
        JSONObject o = new JSONObject(AutowertePlan.einsetzen(body, false, null));
        assertEquals(64, o.getInt("soc_start"));
        assertFalse(o.has("auto"));
        assertFalse(o.has(AutowertePlan.FELD_JETZT));
        JSONObject ohneSoc = new JSONObject(AutowertePlan.einsetzen(
                "{\"soc_start\":\"auto\",\"_soc_jetzt\":null}", false, null));
        assertEquals(80, ohneSoc.getInt("soc_start"));
        // eine Zahl gewinnt immer
        JSONObject zahl = new JSONObject(AutowertePlan.einsetzen("{\"soc_start\":55}", true, "a-1"));
        assertEquals(55, zahl.getInt("soc_start"));
        assertFalse(zahl.has("auto"));
    }

    @Test
    public void antwortBlockAutowerteHatWasDieAnzeigeBraucht() throws Exception {
        JSONObject aw = vertrag("plan-autowerte.antwort.json").getJSONObject("autowerte");
        JSONObject s = aw.getJSONObject("soc_start");
        assertEquals("auto", s.getString("quelle"));
        assertTrue(s.get("wert") instanceof Number);
        assertTrue(s.get("alter_s") instanceof Number);
        assertTrue(aw.get("akku_soh") instanceof Number);
        assertTrue(aw.getJSONObject("verbrauch").get("faktor") instanceof Number);
        assertTrue(aw.getJSONObject("verbrauch").get("fahrten") instanceof Number);
        assertTrue(aw.getJSONObject("temperatur").has("verwendet"));
        String navi = GemeinsamFahrzeugeTest.lies(new java.io.File(
                GemeinsamFahrzeugeTest.gemeinsam("QUELLE.txt").getParentFile().getParentFile().getParentFile(), "local/navi.html"));
        assertTrue(navi.contains("soc_start: 'auto'"));
        for (String k : new String[] {"aw.soc_start", "aw.akku_soh", "aw.temperatur", "aw.verbrauch", "s.alter_s", "s.quelle"}) {
            assertTrue("navi.html liest " + k, navi.contains(k));
        }
    }

    // ------------------------------------------------------------ Einwilligung

    @Test
    public void wahlSetztSchalterUndGesehen() throws Exception {
        java.util.Map<String, Object> ja = AutowerteWahl.aenderungen(true);
        assertEquals(Boolean.TRUE, ja.get("faktorSenden"));
        assertEquals(Boolean.TRUE, ja.get("zustandSenden"));
        assertEquals(Boolean.TRUE, ja.get("autowerteGesehen"));
        java.util.Map<String, Object> nein = AutowerteWahl.aenderungen(false);
        assertEquals(Boolean.FALSE, nein.get("faktorSenden"));
        assertFalse("nein = nur Ladestand wie bisher: zustandSenden unverändert", nein.containsKey("zustandSenden"));
        assertEquals(Boolean.TRUE, nein.get("autowerteGesehen"));

        assertTrue(AutowerteWahl.stand(new JSONObject(), true).getBoolean("hinweis"));
        assertFalse("nicht verbunden: Satz auf der Koppel-Seite, keine Karte",
                AutowerteWahl.stand(new JSONObject(), false).getBoolean("hinweis"));
        assertFalse(AutowerteWahl.stand(new JSONObject().put("autowerteGesehen", true), true).getBoolean("hinweis"));
        assertTrue("faktorSenden schon an, Satz nie gesehen: Karte", AutowerteWahl.stand(new JSONObject().put("faktorSenden", true), true).getBoolean("hinweis"));
        assertFalse("alter Schalter allein startet nichts Neues", AutowerteWahl.aktiv(new JSONObject().put("faktorSenden", true)));
        assertTrue(AutowerteWahl.aktiv(new JSONObject().put("faktorSenden", true).put("autowerteGesehen", true)));
        assertTrue("Einschalten mit dem neuen Text zählt", AutowerteWahl.aktiv(new JSONObject().put("faktorSenden", true).put("faktorBestaetigtAm", "2026-12-09T10:00:00Z")));
        assertFalse(AutowerteWahl.aktiv(new JSONObject().put("autowerteGesehen", true)));
    }

    @Test
    public void autowerteWahlNieVonAussen() {
        assertTrue(ExternGuard.blocks("POST", "/api/planer/autowerte"));
    }

    @Test
    public void satzUndKartenTexteInFuenfSprachen() throws Exception {
        java.io.File web = GemeinsamFahrzeugeTest.gemeinsam("QUELLE.txt").getParentFile().getParentFile().getParentFile();
        for (String l : new String[] {"de", "en", "fr", "it", "nl", "es", "pt", "tr", "pl", "hu"}) {
            JSONObject j = new JSONObject(GemeinsamFahrzeugeTest.lies(new java.io.File(web, "i18n/" + l + ".json")));
            JSONObject sys = j.getJSONObject("system"), navi = j.getJSONObject("navi");
            for (String k : new String[] {"planer_aw_satz", "planer_aw_titel", "planer_aw_hinweis", "planer_aw_ja", "planer_aw_nein"}) {
                assertTrue(l + " " + k, sys.optString(k, "").length() > 0);
            }
            for (String k : new String[] {"aw_titel", "aw_soc", "aw_soh", "aw_temp", "aw_faktor"}) {
                assertTrue(l + " navi." + k, navi.optString(k, "").length() > 0);
            }
            String satz = sys.getString("planer_aw_satz");
            assertTrue(l + ": Satz nennt km und kWh", satz.contains("km") && satz.contains("kWh"));
        }
        String de = new JSONObject(GemeinsamFahrzeugeTest.lies(new java.io.File(web, "i18n/de.json")))
                .getJSONObject("system").getString("planer_aw_satz");
        assertEquals("Planer rechnet mit den Werten meines Autos: Akku in Prozent, Akku-Gesundheit, Temperatur und Verbrauch aus "
                + "meinen Fahrten (nur km, kWh, Dauer, Temperatur, Höhenmeter – kein Ort, keine Uhrzeit).", de);
    }
}
