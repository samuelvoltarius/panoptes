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

/**
 * 0.1.43.30 Tacho-Design-Format Version 3 (neue Elemente segmente, leds, symbol, text, modus, kamera; neue Felder an
 * rund und flaeche; Wert akkutemp). Regeln des Kerns ({@link TachoFrei}); der Vertrag mit der Oberflaeche
 * ({@code PanoptesTacho.pruefeFrei}) steht in {@code TachoFreiV3VertragTest} mit den gemeinsamen Faellen.
 */
public class TachoFreiV3Test {

    private static JSONObject design(int version, JSONObject... el) throws Exception {
        JSONArray a = new JSONArray();
        for (JSONObject e : el) a.put(e);
        return new JSONObject().put("format", TachoEigen.FORMAT).put("version", version)
                .put("hintergrund", new JSONObject().put("art", "farbe").put("farbe", "#0E1620")).put("elemente", a);
    }

    private static JSONObject tempo() throws Exception {
        return new JSONObject().put("typ", "zahl").put("wert", "tempo").put("x", 600).put("y", 150).put("b", 260).put("h", 150);
    }

    private static JSONObject el(String typ, int x, int y, int b, int h) throws Exception {
        return new JSONObject().put("typ", typ).put("x", x).put("y", y).put("b", b).put("h", h);
    }

    private static List<JSONObject> elemente(TachoEigen.Ergebnis e) throws Exception {
        JSONArray a = e.eigen.getJSONArray("elemente");
        List<JSONObject> l = new ArrayList<>();
        for (int i = 0; i < a.length(); i++) l.add(a.getJSONObject(i));
        return l;
    }

    private static JSONObject erstes(TachoEigen.Ergebnis e, String typ) throws Exception {
        for (JSONObject x : elemente(e)) if (typ.equals(x.getString("typ"))) return x;
        return null;
    }

    @Test
    public void ohneNeuesBleibtVersion2() throws Exception {
        TachoEigen.Ergebnis e = TachoEigen.pruefen(design(2, tempo(),
                el("rund", 20, 20, 260, 260).put("wert", "leistung"),
                el("flaeche", 0, 0, 100, 100).put("rand", 0)));
        assertEquals(2, e.eigen.getInt("version"));
        JSONObject r = erstes(e, "rund");
        assertFalse(r.has("zahlen") || r.has("zone") || r.has("zonenfarbe") || r.has("akzent2"));
        assertFalse(erstes(e, "flaeche").has("rand"));
        // Auch eine als 3 markierte Datei ohne Neues wird als 2 gespeichert (aeltere Panoptes laden sie weiter).
        assertEquals(2, TachoEigen.pruefen(design(3, tempo())).eigen.getInt("version"));
    }

    @Test
    public void neuesMachtVersion3() throws Exception {
        JSONObject[] neu = {
            el("segmente", 0, 0, 300, 40).put("wert", "akku"),
            el("leds", 0, 0, 40, 200).put("wert", "leistung"),
            el("symbol", 0, 0, 80, 80).put("zeichen", "blitz"),
            el("text", 0, 0, 200, 40).put("wort", "akku"),
            el("modus", 0, 0, 160, 50),
            el("kamera", 0, 0, 300, 200),
            el("zahl", 0, 0, 160, 60).put("wert", "akkutemp"),
            el("rund", 0, 0, 200, 200).put("wert", "akku").put("zahlen", true),
            el("rund", 0, 0, 200, 200).put("wert", "akku").put("zone", 80),
            el("rund", 0, 0, 200, 200).put("wert", "akku").put("akzent2", "#ff0000"),
            el("flaeche", 0, 300, 200, 100).put("rand", 3),
        };
        for (JSONObject n : neu) {
            TachoEigen.Ergebnis e = TachoEigen.pruefen(design(2, tempo(), n));
            assertNotNull(n.toString(), e);
            assertEquals(n.toString(), 3, e.eigen.getInt("version"));
            // Die gepruefte Datei laedt wieder (Datei-Import, Teilen) und bleibt gleich.
            TachoEigen.Ergebnis w = TachoEigen.pruefenText(e.eigen.toString());
            assertNotNull(w);
            assertTrue(TachoFreiTest.gleich(e.eigen, w.eigen));
        }
    }

    @Test
    public void felderUndGrenzen() throws Exception {
        TachoEigen.Ergebnis e = TachoEigen.pruefen(design(3, tempo(),
                el("segmente", 0, 0, 300, 40).put("wert", "akkutemp").put("anzahl", 99).put("luecke", 80).put("richtung", "quer"),
                el("leds", 0, 100, 40, 200).put("wert", "tempo").put("anzahl", 1),
                el("symbol", 400, 0, 80, 80).put("zeichen", "rakete").put("form", "stern").put("rahmen", 50),
                el("kamera", 0, 300, 100, 50).put("rahmen", -3)));
        JSONObject s = erstes(e, "segmente");
        assertEquals(40, s.getInt("anzahl"));
        assertEquals(60, s.getInt("luecke"));
        assertEquals("waagrecht", s.getString("richtung"));
        assertEquals(-20, s.getInt("min"));
        assertEquals(60, s.getInt("max"));
        assertEquals("#B5F23D", s.getString("akzent"));
        assertFalse("akzent2 nur wenn gesetzt", s.has("akzent2"));
        JSONObject l = erstes(e, "leds");
        assertEquals(3, l.getInt("anzahl"));
        assertEquals("senkrecht", l.getString("richtung"));
        assertEquals("#3DD66B", l.getString("akzent"));
        assertEquals("#FF4B3E", l.getString("akzent2"));
        assertFalse(l.has("luecke"));
        assertEquals(0, l.getInt("min"));
        assertEquals(200, l.getInt("max"));
        JSONObject y = erstes(e, "symbol");
        assertEquals("akku", y.getString("zeichen"));
        assertEquals("frei", y.getString("form"));
        assertEquals(12, y.getInt("rahmen"));
        assertEquals("#35D0E6", y.getString("akzent"));
        JSONObject k = erstes(e, "kamera");
        assertEquals(0, k.getInt("rahmen"));
        assertTrue(k.getInt("b") >= TachoFrei.KAMERA_MIN_BREITE && k.getInt("h") >= TachoFrei.KAMERA_MIN_HOEHE);
        assertTrue(e.warnungen.contains("kamera_groesse"));
        // rund: zone in der Skala, Zonenfarbe nur mit Zone
        TachoEigen.Ergebnis r = TachoEigen.pruefen(design(3, tempo(),
                el("rund", 0, 0, 260, 260).put("wert", "leistung").put("zone", 999).put("zahlen", "ja")));
        JSONObject ru = erstes(r, "rund");
        assertEquals(150, ru.getInt("zone"));
        assertEquals("#FF4B3E", ru.getString("zonenfarbe"));
        assertFalse("zahlen nur bei true", ru.has("zahlen"));
        // ungueltiges akzent2 faellt weg, mit Warnung
        TachoEigen.Ergebnis f = TachoEigen.pruefen(design(3, tempo(),
                el("rund", 0, 0, 260, 260).put("wert", "akku").put("akzent2", "rot")));
        assertFalse(erstes(f, "rund").has("akzent2"));
        assertTrue(f.warnungen.contains("farbe_ungueltig"));
        // flaeche: Rand begrenzt, Randfarbe Standard
        TachoEigen.Ergebnis fl = TachoEigen.pruefen(design(3, tempo(), el("flaeche", 0, 300, 200, 100).put("rand", 40)));
        assertEquals(12, erstes(fl, "flaeche").getInt("rand"));
        assertEquals("#35D0E6", erstes(fl, "flaeche").getString("randfarbe"));
    }

    @Test
    public void nurFesteWoerterKeinFreierText() throws Exception {
        TachoEigen.Ergebnis e = TachoEigen.pruefen(design(3, tempo(),
                el("text", 0, 0, 200, 40).put("wort", "Hallo Welt"),
                el("text", 0, 50, 200, 40).put("wort", "AKKU").put("text", "geheim"),
                el("modus", 0, 100, 160, 50).put("text", "Sport!")));
        List<JSONObject> l = elemente(e);
        int texte = 0;
        for (JSONObject x : l) if ("text".equals(x.getString("typ"))) { texte++; assertEquals("akku", x.getString("wort")); }
        assertEquals("unbekanntes Wort = Element weg", 1, texte);
        String s = e.eigen.toString();
        assertFalse(s.contains("geheim") || s.contains("Hallo") || s.contains("Sport!"));
        assertEquals("links", erstes(e, "text").getString("ausrichtung"));
        assertEquals("mitte", erstes(e, "modus").getString("ausrichtung"));
    }

    @Test
    public void hoechstens20Texte() throws Exception {
        JSONObject[] el = new JSONObject[26];
        el[0] = tempo();
        for (int i = 1; i < el.length; i++) el[i] = el("text", 0, i * 10, 100, 30).put("wort", "akku");
        TachoEigen.Ergebnis e = TachoEigen.pruefen(design(3, el));
        int n = 0;
        for (JSONObject x : elemente(e)) if ("text".equals(x.getString("typ"))) n++;
        assertEquals(TachoFrei.MAX_TEXT, n);
        assertEquals(1, e.warnungen.stream().filter("text_zu_viele"::equals).count());
    }

    @Test
    public void segmenteUndLedsErsetzenDasTempoNicht() throws Exception {
        // Nur Leuchtpunkte mit tempo: Pflicht-Tempo kommt dazu, die Punkte bleiben.
        TachoEigen.Ergebnis e = TachoEigen.pruefen(design(3, el("leds", 0, 0, 40, 200).put("wert", "tempo")));
        assertTrue(e.warnungen.contains("tempo_pflicht"));
        assertNotNull(erstes(e, "leds"));
        int tempo = 0;
        for (JSONObject x : elemente(e)) if (TachoFrei.istTempo(x)) tempo++;
        assertEquals(1, tempo);
        // Zahl + Segmente mit tempo: kein tempo_einmal, beide bleiben
        TachoEigen.Ergebnis z = TachoEigen.pruefen(design(3, tempo(), el("segmente", 0, 400, 300, 40).put("wert", "tempo")));
        assertFalse(z.warnungen.contains("tempo_einmal"));
        assertNotNull(erstes(z, "segmente"));
    }

    @Test
    public void kameraEinmalUndNieUeberDemTempo() throws Exception {
        TachoEigen.Ergebnis e = TachoEigen.pruefen(design(3, tempo(), el("kamera", 0, 0, 300, 200), el("kamera", 0, 220, 300, 200)));
        int n = 0;
        for (JSONObject x : elemente(e)) if ("kamera".equals(x.getString("typ"))) n++;
        assertEquals(1, n);
        assertTrue(e.warnungen.contains("kamera_einmal"));
        TachoEigen.Ergebnis u = TachoEigen.pruefen(design(3, tempo(), el("kamera", 500, 100, 300, 200)));
        assertNull(erstes(u, "kamera"));
        assertTrue(u.warnungen.contains("kamera_tempo"));
        assertFalse("Kamera ohne Kontrastpruefung", TachoFrei.info("kamera"));
    }

    @Test
    public void kontrastFuerAkzentUndVerlauf() throws Exception {
        TachoEigen.Ergebnis e = TachoEigen.pruefen(design(3, tempo(),
                el("segmente", 0, 0, 300, 40).put("wert", "akku").put("akzent", "#101010").put("akzent2", "#111111"),
                el("leds", 0, 100, 40, 200).put("wert", "akku").put("akzent", "#B5F23D").put("akzent2", "#0F0F0F"),
                el("symbol", 400, 0, 80, 80).put("zeichen", "blitz").put("farbe", "#0E1620"),
                el("text", 0, 330, 200, 40).put("wort", "akku").put("farbe", "#123456"),
                el("modus", 300, 330, 160, 50).put("farbe", "#0F1721")));
        assertTrue(e.warnungen.contains("kontrast"));
        JSONObject s = erstes(e, "segmente");
        assertEquals("#FFFFFF", s.getString("akzent"));
        assertEquals("#FFFFFF", s.getString("akzent2"));
        JSONObject l = erstes(e, "leds");
        assertEquals("#B5F23D", l.getString("akzent"));
        assertEquals("#FFFFFF", l.getString("akzent2"));
        assertEquals("#FFFFFF", erstes(e, "symbol").getString("farbe"));
        assertEquals("#FFFFFF", erstes(e, "text").getString("farbe"));
        assertEquals("#FFFFFF", erstes(e, "modus").getString("farbe"));
    }

    @Test
    public void dateiNimmtVersion3AberNicht4() throws Exception {
        String v3 = design(3, tempo(), el("modus", 0, 0, 160, 50)).toString();
        assertNotNull(TachoEigen.pruefenText(v3));
        assertNull(TachoEigen.pruefenText(new JSONObject(v3).put("version", 4).toString()));
        assertNull(TachoEigen.pruefenText(new JSONObject(v3).put("version", "3").toString()));
        assertNotNull("Karte im v3-Design", TachoKachelKarte.kasten(TachoEigen.NAME,
                TachoEigen.pruefen(design(3, tempo(), el("karte", 0, 0, 300, 200), el("modus", 0, 300, 160, 50))).eigen));
    }

    @Test
    public void akkuTempUndFahrmodusNurMitQuelle() throws Exception {
        JSONObject r = new JSONObject();
        TachoAnsicht.akkuUndModus(r, Double.NaN, Double.NaN, Double.NaN, -1);
        assertFalse(r.has("akkuTempC") || r.has("fahrmodus"));
        TachoAnsicht.akkuUndModus(r, 23.4, 30, 20, 3);
        assertEquals(23, r.getInt("akkuTempC"));
        assertEquals("sport", r.getString("fahrmodus"));
        r = new JSONObject();
        TachoAnsicht.akkuUndModus(r, Double.NaN, 30, 20, 4);
        assertEquals(25, r.getInt("akkuTempC"));
        assertEquals("schnee", r.getString("fahrmodus"));
        r = new JSONObject();
        TachoAnsicht.akkuUndModus(r, Double.NaN, 30, Double.NaN, 0);
        assertFalse("nur hoechste Zelle reicht nicht", r.has("akkuTempC"));
        assertFalse(r.has("fahrmodus"));
        r = new JSONObject();
        TachoAnsicht.akkuUndModus(r, 150, Double.NaN, Double.NaN, 9);
        assertFalse("unplausibel", r.has("akkuTempC") || r.has("fahrmodus"));
        for (int m = 1; m <= 4; m++) assertTrue(TachoFrei.MODI.contains(TachoAnsicht.fahrmodus(m)));
    }
}
