package at.greenchili.surfmate.tacho;

import at.greenchili.surfmate.parking.ParkingSession;
import at.greenchili.surfmate.parking.RueckkehrKarte;

import org.json.JSONObject;
import org.junit.Assume;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * 0.1.43.30: Kamera und Diebstahl-/Waechter-Meldung im Panoptes-Tacho.
 * <ul>
 *   <li>Kamera auch in der Mitte-Ansicht (Mittelbildschirm, z. B. Dolphin Surf): eigener Schalter, ab Werk aus, Einschalten
 *       nur im Stand, gleiche Regeln, nie Video, nie gegen eine laufende Projektion, Ausblenden nur des eigenen Bilds.</li>
 *   <li>Waechter-Meldung „Waehrend du weg warst: n Aufnahmen“ als Element (Vorschaubild nur in P) und Hinweiszeile (nur in P),
 *       Rueckkehr-Karte am Mittelbildschirm mit Vorschaubild und „Abschreckung lief n-mal“.</li>
 * </ul>
 */
public class TachoKameraDiebstahlTest {

    private static final String ID = "0123456789abcdef0123456789abcdef";

    private static TachoKameraAnsicht.Wahl wahl(boolean kamera, boolean mitte) {
        return new TachoKameraAnsicht.Wahl(kamera, true, true, true, true, false, "", mitte);
    }

    private static String lies(String pfad) throws Exception { return TachoFaehigkeitTest.lies(pfad); }

    // ------------------------------------------------------------ Kamera am Mittelbildschirm

    @Test
    public void mitteAbWerkAusUndNurMitEigenemSchalter() throws Exception {
        assertFalse(TachoKameraAnsicht.Wahl.aus(null).mitte);
        assertFalse("ab Werk", TachoKameraAnsicht.mitteDarf(TachoKameraAnsicht.Wahl.aus(null), false));
        assertFalse("Kamera aus", TachoKameraAnsicht.mitteDarf(wahl(false, true), false));
        assertFalse("Mitte-Schalter aus", TachoKameraAnsicht.mitteDarf(wahl(true, false), false));
        assertTrue(TachoKameraAnsicht.mitteDarf(wahl(true, true), false));
        assertFalse("Projektion hat Vorrang", TachoKameraAnsicht.mitteDarf(wahl(true, true), true));
        assertTrue(TachoKameraAnsicht.Wahl.aus(new JSONObject().put("kameraMitte", true)).mitte);
        assertTrue(wahl(true, true).json().getBoolean("kameraMitte"));
    }

    @Test
    public void mitteEinschaltenNurImStand() throws Exception {
        assertEquals("nur_im_stand", TachoKameraAnsicht.speichern(new JSONObject().put("kameraMitte", true), false));
    }

    @Test
    public void mitteZeigtUeberDenselbenKameraWegAmInfotainment() throws Exception {
        int[] f = {10, 20, 300, 200};
        assertEquals("/api/camview/show?cam=bs_left&target=head_unit&geometry=10/20/300/200&persist=0&autoHide=0",
                TachoKameraAnsicht.showPfad(TachoKameraAnsicht.LINKS, f, TachoKameraAnsicht.ZIEL_MITTE));
        assertEquals("Kombi wie bisher", "/api/camview/show?cam=rear&target=cluster&geometry=10/20/300/200&persist=0&autoHide=0",
                TachoKameraAnsicht.showPfad(TachoKameraAnsicht.HECK, f));
        assertTrue("Unbekanntes Ziel = Fahrerdisplay",
                TachoKameraAnsicht.showPfad(TachoKameraAnsicht.HECK, f, "anders").contains("&target=cluster&"));
    }

    @Test
    public void ohneTaktDesZielsKameraWeg() {
        long t = 10_000;
        assertFalse(TachoKameraAnsicht.taktFehlt(TachoKameraAnsicht.ZIEL_MITTE, t, 0, t - 1000));
        assertTrue(TachoKameraAnsicht.taktFehlt(TachoKameraAnsicht.ZIEL_MITTE, t, t, t - 1600));
        assertTrue("Kombi-Takt zaehlt nicht fuer die Mitte",
                TachoKameraAnsicht.taktFehlt(TachoKameraAnsicht.ZIEL_MITTE, t, t, 0));
        assertFalse(TachoKameraAnsicht.taktFehlt(TachoKameraAnsicht.ZIEL_KOMBI, t, t - 1000, 0));
    }

    @Test
    public void mitteQuelltextRegeln() throws Exception {
        String q = lies("app/src/main/java/at/greenchili/surfmate/tacho/TachoKameraAnsicht.java");
        String sm = q.substring(q.indexOf("static JSONObject schrittMitte("), q.indexOf("private static String seiteJetzt("));
        assertFalse("nie Video in der Mitte", sm.contains("videoErlaubt("));
        assertTrue(sm.contains(".put(\"video\", false)"));
        assertTrue("gleiche Regeln", sm.contains("entscheide(w, gang, seite, bydHatKamera(), kernSeitenblick(), guardGrund())"));
        assertTrue("Projektion nie anfassen", sm.contains("if (!projektionAktiv) anwenden(ziel, feld, ZIEL_MITTE);"));
        String an = q.substring(q.indexOf("private static void anwenden("), q.indexOf("private static void camview("));
        assertTrue("nur das eigene Bild ausblenden", an.contains("if (KEINE.equals(gezeigt) || !target.equals(gezeigtZiel)) return;"));
        assertTrue(an.contains("camview(\"POST\", \"/api/camview/hide?persist=0\");"));
        String tcp = lies("app/src/main/java/at/greenchili/surfmate/server/TcpCommandServer.java");
        int i = tcp.indexOf("case \"tachoMitteKameraEnde\":");
        assertTrue(i > 0 && tcp.indexOf("TachoKameraAnsicht.endeMitte();", i) > i
                && tcp.indexOf("TachoKameraAnsicht.endeMitte();", i) < tcp.indexOf("break;", i));
        for (String v : new String[] {"android.hardware.camera", "Camera2", "CameraManager", "setTurn", "Horn", "cluster.spi",
                "BYDAutoTestDevice", "FissionHostSvc", "service call"})
            assertFalse(v, q.contains(v));
    }

    // ------------------------------------------------------------ Waechter-Meldung

    @Test
    public void meldungGiltZwanzigMinutenUndNurMitAufnahmen() throws Exception {
        TachoWaechter.Meldung m = new TachoWaechter.Meldung(2, 1, ID, 1_000_000L);
        assertTrue(TachoWaechter.gilt(m, 1_000_000L));
        assertTrue(TachoWaechter.gilt(m, 1_000_000L + TachoWaechter.ZEIGEN_MS - 1));
        assertFalse(TachoWaechter.gilt(m, 1_000_000L + TachoWaechter.ZEIGEN_MS));
        assertFalse("Uhr rueckwaerts", TachoWaechter.gilt(m, 999_999L));
        assertFalse(TachoWaechter.gilt(new TachoWaechter.Meldung(0, 0, ID, 1_000_000L), 1_000_000L));
        assertNull(TachoWaechter.json(null, 1, "P", ""));
        JSONObject o = TachoWaechter.json(m, 1_000_000L + 60_000, "D", "");
        assertEquals(2, o.getInt("n"));
        assertEquals(1, o.getInt("abschreckung"));
        assertFalse(o.getBoolean("p"));
        assertEquals(20 * 60_000L, TachoWaechter.ZEIGEN_MS);
    }

    @Test
    public void vorschaubildNurInPUndNurEinmal() throws Exception {
        TachoWaechter.Meldung m = new TachoWaechter.Meldung(3, 0, ID, 5_000L);
        m.bild = "data:image/jpeg;base64,AAAA";
        assertFalse("fahrend kein Bild", TachoWaechter.json(m, 6_000L, "D", "").has("bild"));
        assertFalse("Gang unbekannt kein Bild", TachoWaechter.json(m, 6_000L, null, "").has("bild"));
        JSONObject p = TachoWaechter.json(m, 6_000L, "P", "");
        assertEquals(m.bild, p.getString("bild"));
        assertFalse("Ansicht hat es schon", TachoWaechter.json(m, 6_000L, "P", p.getString("stand")).has("bild"));
        TachoWaechter.Meldung neu = new TachoWaechter.Meldung(3, 0, ID, 9_000L);
        assertFalse("neue Meldung, neuer Stand", neu.stand.equals(m.stand));
    }

    @Test
    public void dataUrlNurEchteKleineJpegs() {
        assertNull(TachoWaechter.dataUrl(null));
        assertNull("kein JPEG", TachoWaechter.dataUrl(new byte[] {(byte) 0x89, 'P', 'N', 'G'}));
        byte[] gross = new byte[TachoWaechter.MAX_BILD + 1];
        gross[0] = (byte) 0xFF; gross[1] = (byte) 0xD8;
        assertNull("zu gross", TachoWaechter.dataUrl(gross));
        String d = TachoWaechter.dataUrl(new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xD9});
        assertEquals("data:image/jpeg;base64,/9j/2Q==", d);
    }

    @Test
    public void ungueltigeAufnahmeOhneBild() throws Exception {
        TachoWaechter.merken(2, 0, "../../x", 1_000L);
        JSONObject o = TachoWaechter.kern(2_000L, "P", "");
        assertNotNull(o);
        assertFalse(o.has("bild"));
        TachoWaechter.merken(0, 3, ID, 1_000L);
        assertEquals("ohne Aufnahmen bleibt die alte Meldung", 2, TachoWaechter.kern(2_000L, "P", "").getInt("n"));
        TachoWaechter.vergessen();
        assertNull(TachoWaechter.kern(2_000L, "P", ""));
    }

    @Test
    public void hinweisStandardAnUndAbschaltbar() throws Exception {
        assertTrue(TachoOptionen.aus(null).waechterHinweis);
        assertFalse(TachoOptionen.aus(new JSONObject().put("waechterHinweis", false)).waechterHinweis);
        assertEquals(false, TachoOptionen.pruefen(new JSONObject().put("waechterHinweis", false)).get("waechterHinweis"));
        assertFalse(TachoOptionen.pruefen(new JSONObject().put("waechterHinweis", "nein")).containsKey("waechterHinweis"));
        assertTrue(TachoOptionen.aus(null).json().getBoolean("waechterHinweis"));
        assertTrue(TachoFrei.TYPEN.contains("waechter"));
        String kern = lies("app/src/main/java/at/greenchili/surfmate/tacho/TachoAnsicht.java");
        assertTrue("nur mit Element oder Hinweis", kern.contains("if (!hatTyp(eigen, \"waechter\") && !opt.waechterHinweis) return;"));
        assertTrue("auch am Mittelbildschirm", kern.indexOf("waechter(r, cmd, eigenDesign, opt, gang(gang), jetzt);")
                < kern.indexOf("if (mitte) {\n            // Mittelbildschirm"));
    }

    @Test
    public void rueckkehrKarteMitAbschreckungUndVorschau() throws Exception {
        RueckkehrKarte k = RueckkehrKarte.entscheide(ParkingSession.SENTRY_ARMED, 2, null, 3_600_000L);
        assertEquals(k.text(), k.textMitAbschreckung(0));
        assertTrue(k.textMitAbschreckung(1).startsWith(k.text() + "\n"));
        assertTrue(k.textMitAbschreckung(3).contains("3"));
        RueckkehrKarte nichts = RueckkehrKarte.entscheide(ParkingSession.SENTRY_ARMED, 0, null, 3_600_000L);
        assertEquals("nur bei Aufnahmen", nichts.text(), nichts.textMitAbschreckung(2));
        String env = lies("app/src/main/java/at/greenchili/surfmate/parking/DaemonParkingEnvironment.java");
        assertTrue(env.contains("TachoWaechter.merken(karte.anzahl, abschreckungen, erste,"));
        assertTrue(env.contains("AbschreckungZaehler.zwischen(von, bis)"));
        assertTrue(env.contains("karte.textMitAbschreckung(abschreckungen)"));
        String sd = lies("app/src/main/java/at/greenchili/surfmate/surveillance/ScreenDeterrent.java");
        int b = sd.indexOf("regel.sitzungBeginnt(nowElapsed, person);");
        assertTrue(b > 0 && sd.indexOf("AbschreckungZaehler.gezeigt(System.currentTimeMillis());", b) - b < 300);
        String ov = lies("app/src/main/java/at/greenchili/surfmate/overlay/MessageOverlayService.java");
        assertTrue("Vorschaubild ueber den geprueften Weg", ov.contains("DaemonHttpClient.open(\"/thumb/id/\" + aufnahme, \"GET\""));
        assertTrue(ov.contains("if (!at.greenchili.surfmate.ui.NavigateZiel.aufnahmeGueltig(aufnahme)) return;"));
        String rec = lies("app/src/main/java/at/greenchili/surfmate/server/RecordingsApiHandler.java");
        String v = rec.substring(rec.indexOf("public static byte[] vorschauFuerId("), rec.indexOf("private static void sendThumbnailGenerating("));
        assertTrue("gleiche Pruefungen wie /thumb/id/", v.contains("validRecordingId(recordingId)")
                && v.contains("indexPathAllowed(videoFile)") && v.contains("ereignisVonAussen(videoFile.getPath())"));
        String w = lies("app/src/main/java/at/greenchili/surfmate/tacho/TachoWaechter.java");
        for (String verboten : new String[] {"Horn", "setHupe", "setTurn", "Alarm(", "latitude", "longitude", "getFixSnapshot"})
            assertFalse(verboten, w.contains(verboten));
    }

    // ------------------------------------------------------------ Oberflaeche und Sprachen

    @Test
    public void einstellungenUndFuenfSprachen() throws Exception {
        String js = lies("app/src/main/assets/web/shared/tacho-ansichten.js");
        assertTrue(js.contains("k: 'kameraMitte'"));
        assertTrue("Einschalten ausserhalb des Stands gesperrt", js.contains("c.disabled = !imStand && !c.checked;"));
        assertTrue(js.contains("body: JSON.stringify({ waechterHinweis: c.checked })"));
        String[] keys = {"mitte", "mitte_hilfe", "ehrlich", "nicht_im_stand", "waechter_titel", "waechter", "waechter_hilfe"};
        for (String l : new String[] {"de", "en", "fr", "it", "nl", "es", "pt", "tr", "pl", "hu"}) {
            JSONObject web = new JSONObject(lies("app/src/main/assets/web/i18n/" + l + ".json"));
            for (String k : keys) {
                assertTrue(l + "/" + k, web.getJSONObject("tacho_ansichten").optString(k, "").length() > 0);
                assertTrue("Schluessel im JS: " + k, js.contains("'tacho_ansichten." + k + "'"));
            }
            assertTrue(l, web.getJSONObject("tacho_gestalten").optString("n_waechter", "").length() > 0);
            JSONObject srv = new JSONObject(lies("app/src/main/assets/server-i18n/" + l + ".json")).getJSONObject("rueckkehr");
            assertTrue(l, srv.optString("abschreckung_einmal", "").length() > 0);
            assertTrue(l, srv.getString("abschreckung_n").contains("{0}"));
        }
        // 0.1.43.30: Woerter im Bild stehen in der Sprachdatei (Abschnitt tacho_bild), nicht mehr im Renderer
        for (String l : new String[] {"de", "en", "fr", "it", "nl", "es", "pt", "tr", "pl", "hu"}) {
            JSONObject w = new JSONObject(lies("app/src/main/assets/web/i18n/" + l + ".json")).getJSONObject("tacho_bild");
            for (String k : new String[] {"waechter_n", "waechter_1", "waechter_weg", "waechter_abschr", "waechter", "waechter_zeile_n", "waechter_zeile_1"})
                assertTrue(l + " " + k, w.optString(k, "").length() > 0);
        }
        assertTrue(lies("app/src/main/assets/web/shared/tacho-gestalten.js").contains("['n_waechter', 'Wächter', { typ: 'waechter'"));
        for (String verboten : new String[] {"?.", "??", "=>", "`", "let ", "const "})
            assertFalse("ES5: " + verboten, js.contains(verboten));
    }

    // ------------------------------------------------------------ node: echter Renderer

    private static String node(String... args) throws Exception {
        String[] cmd = new String[args.length + 1];
        cmd[0] = "node";
        System.arraycopy(args, 0, cmd, 1, args.length);
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream in = p.getInputStream()) {
            byte[] b = new byte[4096];
            int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
        }
        p.waitFor();
        return new String(out.toByteArray(), StandardCharsets.UTF_8).trim();
    }

    private static File datei(String pfad) {
        File f = new File(pfad.replaceFirst("^app/", ""));
        return f.exists() ? f : new File(pfad);
    }

    @Test
    public void rendererZeichnetMeldungNurWieErlaubt() throws Exception {
        String probe;
        try { probe = node("-e", "console.log('ok')"); } catch (Exception e) { probe = ""; }
        Assume.assumeTrue("Node nicht vorhanden", "ok".equals(probe));
        String aus = node(datei("app/src/test/resources/tacho-waechter-node.js").getAbsolutePath(),
                datei("app/src/main/assets/web/shared/tacho-designs.js").getAbsolutePath());
        JSONObject r = new JSONObject(aus);
        assertTrue(r.getBoolean("typ"));
        assertTrue("Pruefung behaelt das Element", r.getBoolean("bleibt"));
        JSONObject el = r.getJSONObject("element");
        assertTrue(el.getJSONArray("texte").toString(), el.getJSONArray("texte").toString().contains("2 Aufnahmen"));
        assertTrue(el.getJSONArray("texte").toString().contains("Abschreckung lief"));
        assertEquals("Vorschaubild in P", 1, el.getInt("bilder"));
        // Umlaute als Escapes: unabhaengig von der Kodierung des Quelltexts
        String weg = "Während du weg warst";
        assertFalse("Element ersetzt die Zeile", texte(el).contains(weg + ":"));
        assertEquals("fahrend kein Bild", 0, r.getJSONObject("elementOhneP").getInt("bilder"));
        assertTrue(texte(r.getJSONObject("elementOhneP")).contains("2 Aufnahmen"));
        assertTrue(texte(r.getJSONObject("elementLeer")), texte(r.getJSONObject("elementLeer")).contains("Wächter  –"));
        assertTrue(texte(r.getJSONObject("zeile")), texte(r.getJSONObject("zeile")).contains(weg + ": 1 Aufnahme"));
        for (String k : new String[] {"zeileFahrt", "zeileAus", "zeileWarn"})
            assertFalse(k, texte(r.getJSONObject(k)).contains(weg));
    }

    private static String texte(JSONObject o) throws Exception {
        StringBuilder b = new StringBuilder();
        org.json.JSONArray a = o.getJSONArray("texte");
        for (int i = 0; i < a.length(); i++) b.append(a.getString(i)).append('|');
        return b.toString();
    }
}
