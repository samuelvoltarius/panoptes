package at.greenchili.surfmate.tacho;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 0.1.43.30 Vertrag Format Version 3: Kern ({@link TachoFrei}) = Oberflaeche ({@code PanoptesTacho.pruefeFrei} in
 * {@code web/shared/tacho-designs.js}, gleiche Datei wie im Designer-Kit der Webseite). Die Faelle in
 * {@code src/test/resources/tacho-v3-faelle.json} hat die Seite erzeugt (node, Designer-Kit
 * {@code website/designer_test/faelle_v3_bauen.js}); der Kern muss genau dasselbe liefern.
 */
public class TachoFreiV3VertragTest {

    private static final String JS = "app/src/main/assets/web/shared/tacho-designs.js";

    private static String lies(String r) throws Exception { return TachoFaehigkeitTest.lies(r).replace("\r\n", "\n"); }

    private static JSONArray faelle() throws Exception { return new JSONArray(lies("app/src/test/resources/tacho-v3-faelle.json")); }

    private static List<String> liste(JSONArray a) throws Exception {
        List<String> l = new ArrayList<>();
        for (int i = 0; i < a.length(); i++) l.add(a.getString(i));
        return l;
    }

    @Test
    public void kernPrueftWieDieOberflaeche() throws Exception {
        JSONArray f = faelle();
        assertTrue(f.length() >= 25);
        boolean v2 = false, v3 = false;
        for (int i = 0; i < f.length(); i++) {
            JSONObject fall = f.getJSONObject(i);
            String name = fall.getString("name");
            TachoEigen.Ergebnis e = TachoEigen.pruefen(fall.getJSONObject("ein"));
            assertNotNull(name, e);
            assertTrue(name + "\nKern: " + e.eigen + "\nSeite: " + fall.getJSONObject("aus"),
                    TachoFreiTest.gleich(e.eigen, fall.getJSONObject("aus")));
            assertEquals(name, liste(fall.getJSONArray("warnungen")), e.warnungen);
            // Die gepruefte Datei laedt als Text wieder (Import, Teilen) und bleibt gleich.
            TachoEigen.Ergebnis w = TachoEigen.pruefenText(e.eigen.toString());
            assertNotNull(name, w);
            assertTrue(name, TachoFreiTest.gleich(e.eigen, w.eigen));
            int v = e.eigen.getInt("version");
            v2 |= v == TachoFrei.VERSION;
            v3 |= v == TachoFrei.VERSION_V3;
        }
        assertTrue("Faelle mit Ausgabe 2 und 3", v2 && v3);
    }

    private static List<String> jsListe(String js, String name) {
        Matcher m = Pattern.compile("\\b" + name + ": \\[([^\\]]*)\\]").matcher(js);
        assertTrue(name, m.find());
        List<String> l = new ArrayList<>();
        Matcher w = Pattern.compile("'([a-z_0-9]+)'").matcher(m.group(1));
        while (w.find()) l.add(w.group(1));
        return l;
    }

    @Test
    public void dieselbenListenUndGrenzen() throws Exception {
        String js = lies(JS);
        assertEquals(TachoFrei.V3_TYPEN, jsListe(js, "V3_TYPEN"));
        assertEquals(TachoFrei.SEGMENT_WERTE, jsListe(js, "SEGMENT_WERTE"));
        assertEquals(TachoFrei.LED_WERTE, jsListe(js, "LED_WERTE"));
        assertEquals(TachoFrei.SYMBOLE, jsListe(js, "SYMBOLE"));
        assertEquals(TachoFrei.SYMBOL_FORMEN, jsListe(js, "SYMBOL_FORMEN"));
        assertEquals(TachoFrei.WOERTER, jsListe(js, "WOERTER"));
        assertEquals(TachoFrei.MODI, jsListe(js, "MODI"));
        String[][] zahlen = {{"VERSION_V3", "" + TachoFrei.VERSION_V3}, {"MAX_TEXT", "" + TachoFrei.MAX_TEXT},
            {"KAMERA_MIN_BREITE", "" + TachoFrei.KAMERA_MIN_BREITE}, {"KAMERA_MIN_HOEHE", "" + TachoFrei.KAMERA_MIN_HOEHE},
            {"KAMERA_MAX_RAHMEN", "" + TachoFrei.KAMERA_MAX_RAHMEN}};
        for (String[] z : zahlen) assertTrue(z[0], js.contains("        " + z[0] + ": " + z[1] + ","));
        // Grenzen, die im JS als Zahl im Code stehen
        assertTrue(js.contains("e.anzahl = klemme(ganz(r, 'anzahl', " + TachoFrei.SEGMENTE_STD + "), " + TachoFrei.SEGMENTE_MIN + ", " + TachoFrei.SEGMENTE_MAX + ");"));
        assertTrue(js.contains("e.anzahl = klemme(ganz(r, 'anzahl', " + TachoFrei.LEDS_STD + "), " + TachoFrei.LEDS_MIN + ", " + TachoFrei.LEDS_MAX + ");"));
        assertTrue(js.contains("e.luecke = klemme(ganz(r, 'luecke', 25), 0, " + TachoFrei.LUECKE_MAX + ");"));
        // Skalen
        assertTrue(js.contains("w === 'akkutemp' ? [-20, 60] : w === 'reichweite' ? [0, 500]"));
        assertEquals(-20, TachoFrei.skala("akkutemp")[0]);
        assertEquals(500, TachoFrei.skala("reichweite")[1]);
        // Fahrmodi der Antwort = Liste des Formats
        for (int m = 1; m <= 4; m++) assertTrue(TachoFrei.MODI.contains(TachoAnsicht.fahrmodus(m)));
    }

    /** Daten der Ansicht: neue Felder kommen bei der Seite an, fehlend = „–“. */
    @Test
    public void seiteNimmtAkkuTempUndFahrmodus() throws Exception {
        String js = lies(JS);
        assertTrue(js.contains("'reifen', 'verbrauch', 'limit', 'medien', 'warn', 'akkuTempC', 'fahrmodus', 'limitQuelle', 'blitzer'"));
        // Integration 0.1.43.30: die Ansicht (Activity) reicht die v3-Werte auch wirklich an die Seite weiter
        String act = lies("app/src/main/java/at/greenchili/surfmate/tacho/TachoAnsichtActivity.kt");
        assertTrue(act.contains("\"limitQuelle\", \"blitzer\", \"akkuTempC\", \"fahrmodus\""));
        assertTrue(js.contains("case 'akkutemp': return { v: zahl(d.akkuTempC) ? d.akkuTempC : null, t: zahl(d.akkuTempC) ? Math.round(d.akkuTempC) + '°' : '–', e: 'C' };"));
        assertTrue(js.contains("d.fahrmodus && E.MODI.indexOf(d.fahrmodus) >= 0 ? wort('m_' + d.fahrmodus).toUpperCase() : '–'"));
        String a = lies("app/src/main/java/at/greenchili/surfmate/tacho/TachoAnsicht.java");
        assertTrue(a.contains("akkuUndModus(r, zelleMittel, zelleHoch, zelleTief, modus);"));
        assertFalse("nie Kuehlmittel als Akku-Temperatur", a.contains("waterTempC") || a.contains("getBestBatteryTemp"));
    }

    /**
     * Kamera-Feld: Hat das eigene Design ein kamera-Element, liefert die Seite genau dessen Innenrechteck als freies Feld
     * (gleiche Umrechnung wie zeichneFrei) und zeichnet das Design weiter statt der Leiste. Die Ansicht liest das Feld
     * jeden Takt und schickt es als bereich an den Kern; ohne Kamera-Feld bleibt die Leiste.
     */
    @Test
    public void kameraBildNurImKastenDesDesigns() throws Exception {
        String js = lies(JS);
        assertTrue(js.contains("var kb = anz.design === EIGEN ? kameraBereich(anz.eigen, w, h) : null;"));
        assertTrue(js.contains("return kb || ansichtBereich(w, h);"));
        assertTrue(js.contains("if (d.ansicht && !(dsg === EIGEN && kameraElement(d.eigen))) {"));
        String umrechnung = "var s = Math.min(w / E.BREITE, h / E.HOEHE), ox = (w - E.BREITE * s) / 2, oy = (h - E.HOEHE * s) / 2";
        assertTrue("gleiche Umrechnung wie zeichneFrei", js.contains(umrechnung + ";") && js.contains(umrechnung + ", r = k.rahmen || 0;"));
        assertTrue("Feld innen schwarz, solange das Bild laeuft", js.contains("c.fillStyle = '#000000'; c.fillRect(e.x + r, e.y + r, e.b - 2 * r, e.h - 2 * r);"));
        String act = lies("app/src/main/java/at/greenchili/surfmate/tacho/TachoAnsichtActivity.kt");
        assertTrue(act.contains("var b=i.ansichtBereich();"));
        assertTrue(act.contains("c.put(\"bereich\""));
        // Mindestgroesse des Kerns (TachoKameraAnsicht.bereich: 80 x 60 px) ist bei 240 x 135 Einheiten am Fahrerdisplay erfuellt
        int[] f = TachoAnsicht.inhalt(1920, 720);
        double s = Math.min((double) f[2] / TachoFrei.BREITE, (double) f[3] / TachoFrei.HOEHE);
        int rand = 2 * TachoFrei.KAMERA_MAX_RAHMEN;
        assertTrue((TachoFrei.KAMERA_MIN_BREITE - rand) * s >= 80 && (TachoFrei.KAMERA_MIN_HOEHE - rand) * s >= 60);
    }

    /** Feste Woerter: jedes Wort und jeder Modus hat in allen fuenf Sprachen einen Text (0.1.43.30: in der Sprachdatei). */
    @Test
    public void woerterInAllenSprachen() throws Exception {
        for (String l : new String[] {"de", "en", "fr", "it", "nl", "es", "pt", "tr", "pl", "hu"}) {
            org.json.JSONObject w = new org.json.JSONObject(lies("app/src/main/assets/web/i18n/" + l + ".json")).getJSONObject("tacho_bild");
            for (String x : TachoFrei.WOERTER) assertTrue(l + ": " + x, w.optString("w_" + x, "").length() > 0);
            for (String x : TachoFrei.MODI) assertTrue(l + ": " + x, w.optString("m_" + x, "").length() > 0);
        }
    }
}
