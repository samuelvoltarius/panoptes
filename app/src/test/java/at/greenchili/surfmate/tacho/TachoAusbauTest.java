package at.greenchili.surfmate.tacho;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 0.1.43.28 Tacho-Ausbau: neue Werte (Punkt 1), Warnhervorhebung mit Hysterese (Punkt 2), „3 Abschnitte“ (Punkt 3),
 * Tacho am Mittelbildschirm (Punkt 4), Kartenstil Tag/Nacht (Punkt 5b).
 *
 * <p>Kern = Oberflaeche: Die Faelle in {@code src/test/resources/tacho-ausbau-faelle.json} hat die Oberflaeche
 * ({@code PanoptesTacho.pruefeFrei}, {@code abschnittePruefen}, {@code abschnitteDesign} in tacho-designs.js) mit node
 * erzeugt; der Kern muss genau dasselbe liefern.
 */
public class TachoAusbauTest {

    private static final String JS = "app/src/main/assets/web/shared/tacho-designs.js";
    private static final String AUSBAU = "app/src/main/assets/web/shared/tacho-ausbau.js";
    private static final String EDITOR = "app/src/main/assets/web/shared/tacho-gestalten.js";
    private static final String[] SPRACHEN = {"de", "en", "fr", "it", "nl", "es", "pt", "tr", "pl", "hu"};

    private static String lies(String r) throws Exception { return TachoFaehigkeitTest.lies(r).replace("\r\n", "\n"); }

    private static JSONObject faelle() throws Exception { return new JSONObject(lies("app/src/test/resources/tacho-ausbau-faelle.json")); }

    private static List<String> liste(JSONArray a) throws Exception {
        List<String> l = new ArrayList<>();
        for (int i = 0; i < a.length(); i++) l.add(a.getString(i));
        return l;
    }

    // ------------------------------------------------------------ Punkt 1: neue Werte im Format V2

    @Test
    public void neueElementeKernWieOberflaeche() throws Exception {
        JSONArray f = faelle().getJSONArray("frei");
        assertTrue(f.length() >= 3);
        for (int i = 0; i < f.length(); i++) {
            JSONObject fall = f.getJSONObject(i);
            TachoEigen.Ergebnis e = TachoFrei.pruefen(fall.getJSONObject("ein"));
            assertNotNull(fall.getString("name"), e);
            assertTrue(fall.getString("name") + "\nKern: " + e.eigen + "\nSeite: " + fall.getJSONObject("aus"),
                    TachoFreiTest.gleich(e.eigen, fall.getJSONObject("aus")));
            assertEquals(fall.getString("name"), liste(fall.getJSONArray("warnungen")), e.warnungen);
        }
    }

    @Test
    public void neueTypenMitKontrastUndOhneTakt() throws Exception {
        for (String t : new String[] {"reifen", "verbrauch", "limit", "medien"}) {
            assertTrue(t, TachoFrei.TYPEN.contains(t));
            assertTrue(t + " traegt Information", TachoFrei.info(t));
        }
        assertEquals(TachoFrei.VERBRAUCH_ARTEN, java.util.Arrays.asList("beide", "fahrt", "gleitend"));
        assertTrue(lies(JS).contains("VERBRAUCH_ARTEN: ['beide', 'fahrt', 'gleitend'],"));
        // Ein unbekanntes Takt-/Blinkfeld kommt nie durch
        JSONObject aus = faelle().getJSONArray("frei").getJSONObject(1).getJSONObject("aus");
        assertFalse(aus.toString().contains("takt"));
        assertFalse(aus.toString().contains("blinken"));
    }

    @Test
    public void werteAusDemKern() throws Exception {
        JSONObject r = new JSONObject();
        TachoOptionen o = TachoOptionen.aus(null);
        JSONObject design = new JSONObject().put("elemente", new JSONArray().put(new JSONObject().put("typ", "reifen")));
        TachoAnsicht.werte(r, design, new int[] {240, 238, at.greenchili.surfmate.byd.BydVehicleData.UNAVAILABLE, 700},
                16.14, 0, 0, 60, o, 1_000L);
        JSONArray re = r.getJSONArray("reifen");
        assertEquals(2.4, re.getDouble(0), 1e-9);
        assertEquals(2.4, re.getDouble(1), 1e-9);
        assertTrue("unbekannt", re.isNull(2));
        assertTrue("unplausibel", re.isNull(3));
        assertEquals(16.1, r.getJSONObject("verbrauch").getDouble("auto"), 1e-9);
        assertFalse("ohne belegtes Limit kein Limit", r.has("limit"));
        assertFalse("Medien nur mit Medienfeld", r.has("medien"));
        assertTrue(r.getJSONObject("warn").has("hinweis"));
        assertEquals("Grazer Kammerorchester", TachoAnsicht.kurz("Grazer\tKammerorchester ", 40));
        assertEquals(5, TachoAnsicht.kurz("abcdefghij", 5).length());
        assertNull(TachoAnsicht.kurz("  ", 5));
    }

    // ------------------------------------------------------------ Punkt 1: Verbrauch

    @Test
    public void verbrauchAusLeistungUndTempo() {
        TachoVerbrauch v = new TachoVerbrauch();
        long t = 0;
        // 15 kW bei 100 km/h = 15 kWh/100 km; 250-ms-Takt, 60 s = 1,67 km
        for (int i = 0; i <= 240; i++, t += 250) v.schritt(15, 100, t);
        assertEquals(15.0, v.fahrt(), 0.05);
        assertEquals(15.0, v.gleitend(), 0.05);
        // Lücke (Ansicht pausiert) wird nicht überbrückt
        t += 60_000;
        v.schritt(500, 100, t);
        assertEquals(15.0, v.fahrt(), 0.05);
        // 30 min Stillstand = neue Fahrt, davor NaN bis 1 km
        for (int i = 0; i < 4; i++, t += 1000) v.schritt(0, 0, t);
        t += TachoVerbrauch.PAUSE_NEU_MS;
        v.schritt(0, 0, t);
        v.schritt(10, 50, t += 250);
        assertTrue(Double.isNaN(v.fahrt()));
        assertTrue(Double.isNaN(new TachoVerbrauch().gleitend()));
    }

    // ------------------------------------------------------------ Punkt 2: Warnungen, Hysterese 10 s

    @Test
    public void warnungErstNachZehnSekundenStabil() throws Exception {
        TachoWarnung w = new TachoWarnung();
        TachoOptionen o = TachoOptionen.aus(null);
        double[] ok = {2.4, 2.4, 2.4, 2.4}, tief = {1.7, 2.4, 2.4, 2.4};
        assertFalse(w.schritt(tief, 50, 50, -1, o, 0).getBoolean("reifen"));
        assertFalse(w.schritt(tief, 50, 50, -1, o, 9_999).getBoolean("reifen"));
        JSONObject an = w.schritt(tief, 50, 50, -1, o, 10_000);
        assertTrue(an.getBoolean("reifen"));
        assertEquals("reifen", an.getString("hinweis"));
        assertTrue(an.getJSONArray("raeder").getBoolean(0));
        assertFalse(an.getJSONArray("raeder").getBoolean(1));
        // kurzer Ausreisser zurück zu ok schaltet nichts aus
        assertTrue(w.schritt(ok, 50, 50, -1, o, 12_000).getBoolean("reifen"));
        assertTrue(w.schritt(tief, 50, 50, -1, o, 13_000).getBoolean("reifen"));
        // erst 10 s stabil ok → aus
        assertTrue(w.schritt(ok, 50, 50, -1, o, 14_000).getBoolean("reifen"));
        assertTrue(w.schritt(ok, 50, 50, -1, o, 23_999).getBoolean("reifen"));
        assertFalse(w.schritt(ok, 50, 50, -1, o, 24_000).getBoolean("reifen"));
    }

    @Test
    public void kurzerAusreisserSchaltetNichtsEin() throws Exception {
        TachoWarnung w = new TachoWarnung();
        TachoOptionen o = TachoOptionen.aus(null);
        for (long t = 0; t < 60_000; t += 250) {
            boolean spitze = (t / 1000) % 9 == 0;   // alle 9 s eine Sekunde zu schnell
            assertFalse(w.schritt(null, 50, spitze ? 70 : 50, 50, o, t).getBoolean("tempo"));
        }
    }

    @Test
    public void regelnJeWarnung() {
        assertTrue(TachoWarnung.einer(TachoWarnung.raederNiedrig(new double[] {2.0, 2.4, 2.4, 2.4}, 1.8)));
        assertFalse("0,3 bar genau ist noch keine Abweichung",
                TachoWarnung.einer(TachoWarnung.raederNiedrig(new double[] {2.1, 2.4, 2.4, 2.4}, 1.8)));
        assertFalse("zu wenig bekannte Raeder fuer den Vergleich",
                TachoWarnung.einer(TachoWarnung.raederNiedrig(new double[] {2.0, 2.4, Double.NaN, Double.NaN}, 1.8)));
        assertFalse(TachoWarnung.einer(TachoWarnung.raederNiedrig(null, 2.0)));
        assertTrue(TachoWarnung.akkuNiedrig(14));
        assertFalse(TachoWarnung.akkuNiedrig(15));
        assertFalse("unbekannt", TachoWarnung.akkuNiedrig(Double.NaN));
        assertTrue(TachoWarnung.zuSchnell(56, 50));
        assertFalse(TachoWarnung.zuSchnell(55, 50));
        assertFalse("ohne Limit nie", TachoWarnung.zuSchnell(180, -1));
    }

    @Test
    public void abgeschalteteWarnungSofortAus() throws Exception {
        TachoWarnung w = new TachoWarnung();
        TachoOptionen an = TachoOptionen.aus(null);
        TachoOptionen aus = TachoOptionen.aus(new JSONObject().put(TachoOptionen.WARN_AKKU, false));
        w.schritt(null, 10, 0, -1, an, 0);
        assertTrue(w.schritt(null, 10, 0, -1, an, 10_000).getBoolean("akku"));
        assertFalse(w.schritt(null, 10, 0, -1, aus, 10_250).getBoolean("akku"));
        assertEquals("", w.schritt(null, 10, 0, -1, aus, 10_500).getString("hinweis"));
    }

    @Test
    public void nichtsBlinktUndEhrlicherHinweis() throws Exception {
        String js = lies(JS);
        int a = js.indexOf("// ------------------------------------------------------------ 0.1.43.28 neue Werte und Warnhervorhebung");
        int b = js.indexOf("// ------------------------------------------------------------ 0.1.43.28 „3 Abschnitte“");
        assertTrue(a > 0 && b > a);
        String teil = js.substring(a, b);
        for (String v : new String[] {"setInterval", "setTimeout", "Date.now", "requestAnimationFrame", "jetzt", "Math.sin"})
            assertFalse("Warnung ohne Zeitbezug: " + v, teil.contains(v));
        for (String l : SPRACHEN) {
            String s = new JSONObject(lies("app/src/main/assets/web/i18n/" + l + ".json")).getJSONObject("tacho_ausbau").getString("warn_ehrlich");
            assertTrue(l, s.contains("BYD") && s.contains("10"));
        }
        assertTrue(lies(AUSBAU).contains("t('tacho_ausbau.warn_ehrlich',"));
        assertEquals(10_000L, TachoWarnung.HYSTERESE_MS);
    }

    // ------------------------------------------------------------ Punkt 3: „3 Abschnitte“

    @Test
    public void abschnitteKernWieOberflaeche() throws Exception {
        JSONArray f = faelle().getJSONArray("abschnitte");
        assertTrue(f.length() >= 8);
        for (int i = 0; i < f.length(); i++) {
            JSONObject fall = f.getJSONObject(i);
            String name = fall.getString("name");
            TachoAbschnitte.Wahl w = TachoAbschnitte.pruefen(fall.isNull("ein") ? null : fall.getJSONObject("ein"));
            assertTrue(name, TachoFreiTest.gleich(w.json(), fall.getJSONObject("wahl")));
            assertEquals(name, liste(fall.getJSONArray("warnungen")), w.warnungen);
            JSONObject d = TachoAbschnitte.design(w);
            assertNotNull(name, d);
            assertTrue(name + "\nKern: " + d + "\nSeite: " + fall.getJSONObject("eigen"), TachoFreiTest.gleich(d, fall.getJSONObject("eigen")));
        }
    }

    @Test
    public void abschnitteTempoGenauEinmalUndGenugGross() throws Exception {
        for (String a : TachoAbschnitte.WAHL) for (String b : TachoAbschnitte.WAHL) for (String c : TachoAbschnitte.WAHL) {
            TachoAbschnitte.Wahl w = TachoAbschnitte.pruefen(new JSONObject().put("links", a).put("mitte", b).put("rechts", c));
            int tempo = 0, karte = 0;
            for (String x : w.inhalt) { if ("tempo".equals(x)) tempo++; if ("karte".equals(x)) karte++; }
            assertEquals(a + b + c, 1, tempo);
            assertTrue(karte <= 1);
            TachoEigen.Ergebnis e = TachoFrei.pruefen(TachoAbschnitte.alsFrei(w));
            assertFalse("Vorlage braucht keine Korrektur: " + e.warnungen, e.warnungen.contains("tempo_groesse")
                    || e.warnungen.contains("karte_groesse") || e.warnungen.contains("tempo_pflicht") || e.warnungen.contains("kontrast"));
        }
        assertEquals(java.util.Arrays.asList("tempo", "karte", "navi", "medien", "reifen", "verbrauch", "uhr"), TachoAbschnitte.WAHL);
        assertTrue(lies(JS).contains("WAHL: ['tempo', 'karte', 'navi', 'medien', 'reifen', 'verbrauch', 'uhr'],"));
    }

    @Test
    public void abschnitteAlsDesignWaehlbar() throws Exception {
        assertEquals(TachoAbschnitte.NAME, TachoAnsicht.design("abschnitte"));
        JSONObject l = TachoAuswahl.liste(new JSONObject().put("angeboten", true), "abschnitte", false, true);
        boolean da = false;
        JSONArray e = l.getJSONArray("eintraege");
        for (int i = 0; i < e.length(); i++) if ("design:abschnitte".equals(e.getJSONObject(i).getString("id"))) da = true;
        assertTrue(da);
        // Die Karte im Abschnitt kommt bei der Ansicht an (Kasten fuer TachoKarteBild)
        JSONObject d = TachoAbschnitte.design(TachoAbschnitte.pruefen(new JSONObject().put("links", "karte")));
        assertNotNull(TachoKachelKarte.kasten(TachoEigen.NAME, d));
        // Speichern nur im Stand, Handy-Web gesperrt
        String api = lies("app/src/main/java/at/greenchili/surfmate/server/TachoApiHandler.java");
        int i = api.indexOf("if (p.equals(\"/api/tacho/abschnitte\") && (method.equals(\"PUT\")");
        assertTrue(i > 0 && api.indexOf("\"nur_im_stand\"", i) > i && api.indexOf("\"nur_im_stand\"", i) < i + 600);
        assertTrue(lies("app/src/main/java/at/greenchili/surfmate/server/WebHandyGuard.java").contains("\"/api/tacho/abschnitte\","));
    }

    // ------------------------------------------------------------ Punkt 4: Mittelbildschirm

    @Test
    public void mitteStandardAusUndOhneKameraVideoApp() throws Exception {
        TachoOptionen o = TachoOptionen.aus(null);
        assertFalse(o.mitteAn);
        assertFalse(o.mitteNachZuendung);
        assertFalse("nach der Zuendung nur mit Mitte an",
                TachoOptionen.aus(new JSONObject().put(TachoOptionen.MITTE_ZUENDUNG, true)).mitteNachZuendung);
        assertEquals("am start --user 0 --display 0 -n at.greenchili.surfmate/.tacho.TachoMitteActivity", TachoMitte.befehl());
        String kern = lies("app/src/main/java/at/greenchili/surfmate/tacho/TachoAnsicht.java");
        assertTrue(kern.contains("if (mitte && !opt.mitteAn) return new JSONObject().put(\"status\", \"aus\");"));
        int m = kern.indexOf("if (mitte) {");
        int k = kern.indexOf("TachoKameraAnsicht.schritt(");
        int af = kern.indexOf("TachoAppFenster.schritt(");
        assertTrue("Mitte kehrt vor Kombi-Kamera, Video und App-Fenster zurueck",
                m > 0 && k > m && af > m && kern.indexOf("return r;", m) < k && kern.indexOf("return r;", m) < af);
        // 0.1.43.30: Kamera in der Mitte nur ueber schrittMitte (eigener Schalter, nie Video)
        String mitteTeil = kern.substring(m, kern.indexOf("return r;", m));
        assertTrue(mitteTeil.contains("TachoKameraAnsicht.schrittMitte(aktiv, gang(gang),"));
        assertTrue(mitteTeil.contains(".put(\"video\", false).put(\"videoId\", \"\")"));
        String act = lies("app/src/main/java/at/greenchili/surfmate/tacho/TachoAnsichtActivity.kt");
        assertTrue(act.contains("if (!mitte && aufDisplayNull()) { beenden(); return }"));
        assertTrue(act.contains("class TachoMitteActivity : TachoAnsichtActivity()"));
        assertTrue("Mitte stoert die Projektion nie (eigenes Ende-Signal)",
                act.contains("val cmd = if (mitte) \"tachoMitteKameraEnde\" else \"tachoAnsichtEnde\""));
        String mf = lies("app/src/main/AndroidManifest.xml");
        int a = mf.indexOf("at.greenchili.surfmate.tacho.TachoMitteActivity");
        assertTrue(a > 0 && mf.substring(a, a + 300).contains("taskAffinity=\"at.greenchili.surfmate.tachomitte\""));
        assertTrue(lies("app/src/main/java/at/greenchili/surfmate/monitor/AccMonitor.java").contains("TachoMitte.nachZuendung(\"ACC-on edge\")"));
        for (String l : new String[] {"", "-de", "-fr", "-it", "-nl"})
            assertTrue(l, lies("app/src/main/res/values" + l + "/strings.xml").contains("name=\"tacho_mitte_nur_hier\""));
    }

    @Test
    public void optionenNurGepruefteWerte() throws Exception {
        Map<String, Object> w = TachoOptionen.pruefen(new JSONObject().put("warnReifen", false).put("warnReifenBar", 9.0)
                .put("karteStil", "satellit").put("mitteAn", "ja").put("fremd", true).put("warnTempo", true));
        assertEquals(2, w.size());
        assertEquals(false, w.get("warnReifen"));
        assertEquals(true, w.get("warnTempo"));
        assertEquals(2.3, TachoOptionen.pruefen(new JSONObject().put("warnReifenBar", 2.34)).get("warnReifenBar"));
        assertEquals("nacht", TachoOptionen.pruefen(new JSONObject().put("karteStil", "nacht")).get("karteStil"));
        assertEquals(TachoOptionen.STIL_AUTO, TachoOptionen.aus(null).karteStil);
        assertEquals(2.0, TachoOptionen.aus(new JSONObject().put("warnReifenBar", 0.2)).reifenBar, 1e-9);
    }

    // ------------------------------------------------------------ Punkt 5b: Kartenstil

    @Test
    public void sonnenstandGraz() {
        double lat = 47.07, lon = 15.44;
        // 21.06.2026 11:00 UTC ≈ Mittag in Graz: Sonne hoch; 21.06. 23:00 UTC: Nacht
        long mittag = java.time.Instant.parse("2026-06-21T11:00:00Z").toEpochMilli();
        long nacht = java.time.Instant.parse("2026-06-21T23:00:00Z").toEpochMilli();
        double h = TachoNacht.sonnenhoehe(lat, lon, mittag);
        assertTrue("Mittagshoehe ~66°: " + h, h > 63 && h < 68);
        assertTrue(TachoNacht.sonnenhoehe(lat, lon, nacht) < -10);
        // 21.12. 11:00 UTC: tiefer Wintermittag ~19,5°
        double w = TachoNacht.sonnenhoehe(lat, lon, java.time.Instant.parse("2026-12-21T11:00:00Z").toEpochMilli());
        assertTrue("Wintermittag: " + w, w > 17 && w < 22);
        assertFalse(TachoNacht.istNacht("auto", lat, lon, mittag, true));
        assertTrue(TachoNacht.istNacht("auto", lat, lon, nacht, false));
        assertTrue("ohne Position bleibt der Stil", TachoNacht.istNacht("auto", Double.NaN, lon, mittag, true));
        assertTrue(TachoNacht.istNacht("nacht", lat, lon, mittag, false));
        assertFalse(TachoNacht.istNacht("tag", lat, lon, nacht, true));
    }

    @Test
    public void daemmerungMitHysterese() {
        double lat = 47.07, lon = 15.44;
        // Abend 03.12.2026: Sonnenuntergang Graz ~15:19 UTC; Minute fuer Minute einmal durch die Daemmerung
        long t0 = java.time.Instant.parse("2026-12-03T15:00:00Z").toEpochMilli();
        boolean n = false;
        int wechsel = 0;
        for (int m = 0; m < 90; m++) {
            boolean neu = TachoNacht.istNacht("auto", lat, lon, t0 + m * 60_000L, n);
            if (neu != n) wechsel++;
            n = neu;
        }
        assertTrue(n);
        assertEquals("genau ein Wechsel", 1, wechsel);
        // An der Schwelle springt nichts hin und her
        long schwelle = t0;
        for (int m = 0; m < 90; m++) {
            if (TachoNacht.sonnenhoehe(lat, lon, t0 + m * 60_000L) < TachoNacht.NACHT_GRAD) { schwelle = t0 + m * 60_000L; break; }
        }
        assertFalse("Tag bleibt bis unter die untere Schwelle", TachoNacht.istNacht("auto", lat, lon, schwelle, false));
        assertTrue("Nacht bleibt ueber der Schwelle", TachoNacht.istNacht("auto", lat, lon, schwelle, true));
        String act = lies2("app/src/main/java/at/greenchili/surfmate/tacho/TachoAnsichtActivity.kt");
        assertTrue(act.contains("a.optBoolean(\"karteNacht\", true)"));
    }

    private static String lies2(String r) {
        try { return lies(r); } catch (Exception e) { throw new AssertionError(e); }
    }

    // ------------------------------------------------------------ Oberflaeche

    @Test
    public void editorUndBedienungVollstaendig() throws Exception {
        String ed = lies(EDITOR), ab = lies(AUSBAU);
        for (String n : new String[] {"n_reifen", "n_verbrauch", "n_limit", "n_medien"}) {
            assertTrue(n, ed.contains("['" + n + "', "));
            for (String l : SPRACHEN)
                assertTrue(l + ": " + n, new JSONObject(lies("app/src/main/assets/web/i18n/" + l + ".json"))
                        .getJSONObject("tacho_gestalten").optString(n, "").length() > 0);
        }
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("t\\('tacho_ausbau\\.([a-z_]+)'").matcher(ab);
        int n = 0;
        while (m.find()) {
            n++;
            for (String l : SPRACHEN)
                assertTrue(l + ": " + m.group(1), new JSONObject(lies("app/src/main/assets/web/i18n/" + l + ".json"))
                        .getJSONObject("tacho_ausbau").optString(m.group(1), "").length() > 0);
        }
        assertTrue(n > 20);
        for (String v : new String[] {"?.", "??", "=>", "aspect-ratio", "inset:", "`", "let ", "const "}) {
            assertFalse("ES5 Bedienung: " + v, ab.contains(v));
        }
        String html = lies("app/src/main/assets/web/local/display.html");
        assertTrue(html.contains("<section id=\"tachoAusbau\"") && html.contains("tacho-ausbau.js?v=2"));
        for (String l : SPRACHEN)
            assertTrue(l, new JSONObject(lies("app/src/main/assets/web/i18n/" + l + ".json")).getJSONObject("vehicle_control")
                    .optString("cluster_design_abschnitte", "").length() > 0);
    }
}
