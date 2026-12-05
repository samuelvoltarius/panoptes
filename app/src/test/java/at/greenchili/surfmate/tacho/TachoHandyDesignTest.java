package at.greenchili.surfmate.tacho;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * 0.1.43.31 Tacho-Design übers Handy ans Auto ({@link TachoHandyDesign}, Schnittstelle TACHO_DESIGN_HANDY):
 * Recht, Stand, Prüfung wie Datei-/Galerie-Import, Speichern, Aktivieren, Rückgängig, Ratenlimit, Größe.
 */
public class TachoHandyDesignTest {

    /** Auto im Speicher: Fahrsperre, Design-Auswahl, eigenes Design, Meldungen und Log. */
    static final class Auto implements TachoHandyDesign.Umgebung {
        String sperre = null;
        String design = TachoAnsicht.KLAR;
        String eigen = "";
        long jetzt = 1_000_000L;
        final List<String[]> meldungen = new ArrayList<>();
        final List<String> log = new ArrayList<>();

        @Override public String fahrsperre() { return sperre; }
        @Override public String aktivesDesign() { return design; }
        @Override public boolean setzeDesign(String name) { design = name; return true; }
        @Override public String eigenRoh() { return eigen; }
        @Override public boolean setzeEigenRoh(String text) { eigen = text; return true; }
        @Override public String geraetName(String kid) { return "Pixel von Graz"; }
        @Override public void melden(String ref, String pfad, String titel, String text) {
            meldungen.add(new String[]{ref, pfad, titel, text});
        }
        @Override public void log(String was, String ergebnis, String kid, String name) {
            log.add(was + ":" + ergebnis + ":" + kid);
        }
        @Override public long jetzt() { return jetzt; }
    }

    static JSONObject v2() throws Exception {
        JSONArray el = new JSONArray().put(new JSONObject().put("typ", "zahl").put("wert", "tempo")
                .put("x", 600).put("y", 150).put("b", 260).put("h", 150));
        return new JSONObject().put("format", TachoEigen.FORMAT).put("version", TachoFrei.VERSION)
                .put("hintergrund", new JSONObject().put("art", "farbe").put("farbe", "#0E1620")).put("elemente", el);
    }

    /** Version 3 mit einem Element, das es nur in Version 3 gibt (sonst schreibt der Kern Version 2). */
    static JSONObject v3() throws Exception {
        JSONObject d = v2().put("version", TachoFrei.VERSION_V3);
        d.getJSONArray("elemente").put(new JSONObject().put("typ", "modus").put("x", 0).put("y", 0).put("b", 160).put("h", 50));
        return d;
    }

    static String body(Object design, String name, boolean aktivieren) throws Exception {
        return new JSONObject().put("design", design).put("name", name).put("aktivieren", aktivieren).toString();
    }

    @Test
    public void ohneRecht403UndNichtsGespeichert() throws Exception {
        Auto a = new Auto();
        TachoHandyDesign t = new TachoHandyDesign(a);
        TachoHandyDesign.Antwort r = t.senden(body(v3(), "Blau", true), "k1", false);
        assertEquals(403, r.status);
        assertEquals("kein_recht", r.json.getString("grund"));
        assertEquals("", a.eigen);
        assertEquals(TachoAnsicht.KLAR, a.design);
        assertTrue(a.meldungen.isEmpty());
        assertEquals("tacho.design.handy:kein_recht:k1", a.log.get(0));
    }

    @Test
    public void inFahrt409() throws Exception {
        Auto a = new Auto();
        a.sperre = "moving";
        TachoHandyDesign t = new TachoHandyDesign(a);
        TachoHandyDesign.Antwort r = t.senden(body(v3(), "Blau", true), "k1", true);
        assertEquals(409, r.status);
        assertEquals("nur_im_stand", r.json.getString("grund"));
        assertEquals("", a.eigen);
        assertTrue(a.meldungen.isEmpty());
        // unbekannter Zustand gilt wie Fahrt
        a.sperre = "state_unknown";
        assertEquals(409, t.senden(body(v3(), "Blau", true), "k1", true).status);
    }

    @Test
    public void gueltigesV2UndV3WerdenGespeichert() throws Exception {
        for (JSONObject d : new JSONObject[]{v2(), v3()}) {
            Auto a = new Auto();
            TachoHandyDesign t = new TachoHandyDesign(a);
            TachoHandyDesign.Antwort r = t.senden(body(d, "Nachtblau", false), "k1", true);
            assertEquals(r.json.toString(), 200, r.status);
            assertTrue(r.json.getBoolean("ok"));
            assertEquals(TachoEigen.NAME, r.json.getString("id"));
            assertFalse("aktivieren:false lässt die Auswahl", r.json.getBoolean("aktiv"));
            assertEquals(TachoAnsicht.KLAR, a.design);
            // gespeichert ist das geprüfte Design, und es ist wieder ladbar wie aus einer Datei
            TachoEigen.Ergebnis e = TachoEigen.pruefenText(a.eigen);
            assertNotNull(e);
            assertEquals(d.getInt("version"), e.eigen.getInt("version"));
            assertEquals("tacho.design.handy:gespeichert:k1", a.log.get(0));
            assertEquals(1, a.meldungen.size());
            String[] m = a.meldungen.get(0);
            assertEquals(TachoHandyDesign.RUECKFRAGE_PRAEFIX + m[0], m[1]);
            assertTrue(m[0].matches("[0-9a-f]{16}"));
            assertTrue(m[2], m[2].contains("Nachtblau") && m[2].contains("Pixel von Graz"));
        }
    }

    @Test
    public void aktivierenSetztDasDesignAktiv() throws Exception {
        Auto a = new Auto();
        TachoHandyDesign t = new TachoHandyDesign(a);
        TachoHandyDesign.Antwort r = t.senden(body(v3(), "Sport rot", true), "k1", true);
        assertEquals(200, r.status);
        assertTrue(r.json.getBoolean("aktiv"));
        assertEquals(TachoEigen.NAME, a.design);
        assertEquals("tacho.design.handy:aktiv:k1", a.log.get(0));
        JSONObject s = t.status(true);
        assertTrue(s.getBoolean("recht"));
        assertTrue(s.getBoolean("im_stand"));
        assertEquals("Sport rot", s.getString("aktiv_name"));
        // war „eigen“ schon aktiv, ist auch ohne aktivieren das neue Design sichtbar – ehrlich gemeldet
        assertTrue(t.senden(body(v2(), "Zweites", false), "k1", true).json.getBoolean("aktiv"));
        assertEquals("Zweites", t.status(true).getString("aktiv_name"));
    }

    @Test
    public void statusOhneRechtUndInFahrt() throws Exception {
        Auto a = new Auto();
        a.sperre = "moving";
        a.design = TachoAnsicht.SPORT;
        JSONObject s = new TachoHandyDesign(a).status(false);
        assertFalse(s.getBoolean("recht"));
        assertFalse(s.getBoolean("im_stand"));
        assertEquals(TachoAnsicht.SPORT, s.getString("aktiv_name"));
        // eigenes Design, das nicht vom Handy kam: Name „eigen“
        a.design = TachoEigen.NAME;
        a.eigen = v2().toString();
        assertEquals(TachoEigen.NAME, new TachoHandyDesign(a).status(true).getString("aktiv_name"));
    }

    @Test
    public void rueckgaengigHoltVorigesDesignUndAuswahlZurueck() throws Exception {
        Auto a = new Auto();
        a.design = TachoAnsicht.NACHT;
        String vorher = TachoEigen.pruefen(v2()).eigen.toString();
        a.eigen = vorher;
        TachoHandyDesign t = new TachoHandyDesign(a);
        assertEquals(200, t.senden(body(v3(), "Neu", true), "k1", true).status);
        assertEquals(TachoEigen.NAME, a.design);
        assertFalse(vorher.equals(a.eigen));
        String ref = a.meldungen.get(0)[0];

        // falscher Griff, falsche Form
        assertEquals(410, t.rueckfrage(TachoHandyDesign.RUECKFRAGE_PRAEFIX + "0123456789abcdef/ablehnen").status);
        assertEquals(400, t.rueckfrage(TachoHandyDesign.RUECKFRAGE_PRAEFIX + ref + "/loeschen").status);
        assertEquals(400, t.rueckfrage(TachoHandyDesign.RUECKFRAGE_PRAEFIX + "../x/ablehnen").status);

        TachoHandyDesign.Antwort r = t.rueckfrage(TachoHandyDesign.RUECKFRAGE_PRAEFIX + ref + "/ablehnen");
        assertEquals(200, r.status);
        assertEquals("rueckgaengig", r.json.getString("status"));
        assertEquals(vorher, a.eigen);
        assertEquals(TachoAnsicht.NACHT, a.design);
        assertTrue(a.log.contains("tacho.design.rueckgaengig:ok:null"));
        // nur einmal einlösbar
        assertEquals(410, t.rueckfrage(TachoHandyDesign.RUECKFRAGE_PRAEFIX + ref + "/ablehnen").status);
    }

    @Test
    public void rueckgaengigOhneVorigesDesignLeertDenPlatz() throws Exception {
        Auto a = new Auto();
        TachoHandyDesign t = new TachoHandyDesign(a);
        t.senden(body(v2(), "Erstes", false), "k1", true);
        String ref = a.meldungen.get(0)[0];
        assertEquals(200, t.rueckfrage(TachoHandyDesign.RUECKFRAGE_PRAEFIX + ref + "/ablehnen").status);
        assertEquals("", a.eigen);
        assertEquals(TachoAnsicht.KLAR, a.design);
    }

    @Test
    public void behaltenUndAbgelaufen() throws Exception {
        Auto a = new Auto();
        TachoHandyDesign t = new TachoHandyDesign(a);
        t.senden(body(v2(), "A", true), "k1", true);
        String ref = a.meldungen.get(0)[0];
        TachoHandyDesign.Antwort b = t.rueckfrage(TachoHandyDesign.RUECKFRAGE_PRAEFIX + ref + "/erlauben");
        assertEquals(200, b.status);
        assertEquals("behalten", b.json.getString("status"));
        assertEquals(410, t.rueckfrage(TachoHandyDesign.RUECKFRAGE_PRAEFIX + ref + "/ablehnen").status);
        assertEquals(TachoEigen.NAME, a.design);

        a.jetzt += 60_000L;   // Ratenfenster frei
        t.senden(body(v3(), "B", true), "k1", true);
        String ref2 = a.meldungen.get(1)[0];
        a.jetzt += TachoHandyDesign.RUECKGAENGIG_MS + 1;
        assertEquals(410, t.rueckfrage(TachoHandyDesign.RUECKFRAGE_PRAEFIX + ref2 + "/ablehnen").status);
    }

    @Test
    public void ratenlimitZehnJeMinuteUndKopplung() throws Exception {
        Auto a = new Auto();
        TachoHandyDesign t = new TachoHandyDesign(a);
        int ok = 0, limit = 0;
        for (int i = 0; i < TachoHandyDesign.JE_MINUTE + 3; i++) {
            int s = t.senden(body(v3(), "D" + i, false), "k1", true).status;
            if (s == 200) ok++;
            if (s == 429) limit++;
        }
        assertEquals(10, TachoHandyDesign.JE_MINUTE);
        assertEquals(TachoHandyDesign.JE_MINUTE, ok);
        assertEquals(3, limit);
        // andere Kopplung hat ihr eigenes Fenster
        assertEquals(200, t.senden(body(v3(), "X", false), "k2", true).status);
        // auch ungültige zählen mit
        a.jetzt += 60_001L;
        for (int i = 0; i < TachoHandyDesign.JE_MINUTE; i++) t.senden("{\"design\":{\"foo\":1}}", "k1", true);
        TachoHandyDesign.Antwort r = t.senden(body(v3(), "Z", false), "k1", true);
        assertEquals(429, r.status);
        assertEquals("ratenlimit", r.json.getString("grund"));
        // nach einer Minute wieder frei
        a.jetzt += 60_001L;
        assertEquals(200, t.senden(body(v3(), "Z", false), "k1", true).status);
    }

    @Test
    public void zuGross() throws Exception {
        Auto a = new Auto();
        TachoHandyDesign t = new TachoHandyDesign(a);
        StringBuilder sb = new StringBuilder();
        while (sb.length() <= TachoHandyDesign.MAX_BYTES) sb.append("aaaaaaaaaa");
        JSONObject d = v3().put("titel", sb.toString());
        TachoHandyDesign.Antwort r = t.senden(body(d, "Gross", true), "k1", true);
        assertEquals(413, r.status);
        assertEquals("zu_gross", r.json.getString("grund"));
        assertEquals("", a.eigen);
        // unter 64 KB, aber größer als eine Design-Datei sein darf: 422 wie beim Import
        StringBuilder mittel = new StringBuilder();
        while (mittel.length() <= TachoEigen.MAX_ZEICHEN) mittel.append("bbbbbbbbbb");
        r = t.senden(body(v3().put("titel", mittel.toString()), "Mittel", true), "k1", true);
        assertEquals(422, r.status);
        assertEquals("ungueltig", r.json.getString("grund"));
        assertEquals("zu_gross", r.json.getString("detail"));
        // Grenze in Bytes, nicht in Zeichen (Umlaute zählen doppelt)
        StringBuilder umlaut = new StringBuilder("{\"design\":\"");
        for (int i = 0; i < TachoHandyDesign.MAX_BYTES / 2 + 10; i++) umlaut.append('ä');
        assertTrue("weniger Zeichen als die Grenze", umlaut.length() < TachoHandyDesign.MAX_BYTES);
        assertEquals(413, t.senden(umlaut.append("\"}").toString(), "k1", true).status);
    }

    @Test
    public void ungueltigGibt422MitDenselbenFaellenWieDerImport() throws Exception {
        JSONArray faelle = TachoTeilenTest.faelle().getJSONArray("designs");
        int geprueft = 0;
        for (int i = 0; i < faelle.length(); i++) {
            JSONObject f = faelle.getJSONObject(i);
            String text = f.getString("text");
            String erwartet = TachoTeilen.pruefeGeteilt(text, "link").grund;   // Galerie-Import
            assertEquals(f.getString("name"), f.isNull("grund") ? null : f.getString("grund"), erwartet);
            // als Text im Feld „design“
            Auto a = new Auto();
            TachoHandyDesign.Antwort r = new TachoHandyDesign(a).senden(
                    new JSONObject().put("design", text).toString(), "k1", true);
            pruefe(f.getString("name") + " (Text)", erwartet, r, a);
            // als JSON-Objekt (so schickt es die Handy-App), wenn der Text eines ist
            Object o = objekt(text);
            if (o != null) {
                a = new Auto();
                r = new TachoHandyDesign(a).senden(new JSONObject().put("design", o).toString(), "k1", true);
                // dieselbe Galerie-Prüfung des neu geschriebenen Objekts; in aller Regel derselbe Grund wie der Text
                pruefe(f.getString("name") + " (Objekt)", TachoTeilen.pruefeGeteilt(o.toString(), "link").grund, r, a);
            }
            geprueft++;
        }
        assertTrue(geprueft >= 25);
    }

    @Test
    public void dateiImportAblehnungenSindAuchHierAbgelehnt() throws Exception {
        String[] falsch = {
                "{\"foo\":1}",                                                  // fremdes JSON
                "{\"format\":\"panoptes-tacho-design\"}",                       // ohne Version
                "{\"version\":2}",                                              // ohne Format
                "{\"format\":\"anderes\",\"version\":2}",
                "{\"format\":\"panoptes-tacho-design\",\"version\":9}",
                "{\"format\":\"panoptes-tacho-design\",\"version\":\"2\"}",
                "[1,2,3]", "kein json", ""};
        for (String s : falsch) {
            assertNull(s, TachoEigen.pruefenText(s));
            Auto a = new Auto();
            TachoHandyDesign.Antwort r = new TachoHandyDesign(a).senden(
                    new JSONObject().put("design", s).toString(), "k1", true);
            assertEquals(s, 422, r.status);
            assertEquals("ungueltig", r.json.getString("grund"));
            assertTrue(r.json.has("detail"));
            assertEquals("", a.eigen);
        }
        // ohne Feld „design“ oder kaputter Rumpf
        assertEquals(422, new TachoHandyDesign(new Auto()).senden("{\"name\":\"x\"}", "k1", true).status);
        assertEquals(422, new TachoHandyDesign(new Auto()).senden("{kaputt", "k1", true).status);
        assertEquals(422, new TachoHandyDesign(new Auto()).senden("{\"design\":42}", "k1", true).status);
    }

    @Test
    public void nameWirdBereinigt() {
        assertEquals("ab", TachoHandyDesign.name("<a\nb>").replace(" ", ""));
        assertTrue(TachoHandyDesign.name(String.format("%080d", 0)).length() <= TachoHandyDesign.MAX_NAME + 1);
        assertFalse(TachoHandyDesign.name("").isEmpty());
        assertFalse(TachoHandyDesign.name("a b").contains(" "));
    }

    private static void pruefe(String name, String erwartet, TachoHandyDesign.Antwort r, Auto a) throws Exception {
        if (erwartet == null) {
            assertEquals(name + " " + r.json, 200, r.status);
            assertFalse(name, a.eigen.isEmpty());
        } else {
            assertEquals(name + " " + r.json, 422, r.status);
            assertEquals(name, "ungueltig", r.json.getString("grund"));
            assertEquals(name, erwartet, r.json.getString("detail"));
            assertEquals(name, "", a.eigen);
            assertTrue(name, a.meldungen.isEmpty());
        }
    }

    private static Object objekt(String text) {
        try {
            JSONTokener tk = new JSONTokener(text.trim());
            Object o = tk.nextValue();
            if (tk.more() || !(o instanceof JSONObject)) return null;
            return o;
        } catch (Exception e) {
            return null;
        }
    }
}
