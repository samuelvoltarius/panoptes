package at.greenchili.surfmate.remote;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Fernansicht ganzes Display (05.12.): Quellvertrag der Verdrahtung über mehrere Dateien – Rückfrage am Display,
 * Brücken-Befehle, Band als Bedingung, Bild nie auf der Platte, Texte in 5 Sprachen.
 */
public class FernansichtVerdrahtungTest {

    private static final Path MAIN = Paths.get("src/main");
    private static final Path JAVA = MAIN.resolve("java/at/greenchili/surfmate");

    private static String lies(Path p) throws Exception {
        return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
    }

    @Test
    public void rueckfrageAmDisplayNimmtNurDiesenPfad() throws Exception {
        String ctl = lies(JAVA.resolve("byd/MessageOverlayController.java"));
        String dienst = lies(JAVA.resolve("overlay/MessageOverlayService.java"));
        assertTrue(ctl.contains("(\"/api/fernansicht/r-\" + ref).equals(pfad)"));
        assertTrue(dienst.contains("!pfad.equals(\"/api/fernansicht/r-\" + ref)"));
    }

    @Test
    public void bruecke() throws Exception {
        String b = lies(JAVA.resolve("remote/RemoteDevViewBridgeService.kt"));
        assertTrue(b.contains("\"fernansicht_band\" ->"));
        assertTrue(b.contains("\"fernansicht_eingabe\" ->"));
        assertTrue(b.contains("FernansichtBand.setzen("));
        assertTrue(b.contains("FernansichtEingabe.ausfuehren("));
        // Band-Knopf beendet über den Daemon (Loopback), nicht nur lokal
        String band = lies(JAVA.resolve("remote/FernansichtBand.java"));
        assertTrue(band.contains("\"/api/fernansicht/ende\""));
        assertTrue(band.contains("FLAG_NOT_FOCUSABLE"));
        assertFalse("Knopf muss tippbar sein", band.contains("FLAG_NOT_TOUCHABLE"));
    }

    @Test
    public void bildNieAufDerPlatte() throws Exception {
        String s = lies(JAVA.resolve("surveillance/DisplayScreenshot.java"));
        int a = s.indexOf("public static Jpeg headUnitJpeg(");
        int e = s.indexOf("public static Point headUnitGroesse(");
        assertTrue(a > 0 && e > a);
        String teil = s.substring(a, e);
        assertFalse(teil.contains("File"));
        assertFalse(teil.contains("writePng"));
        assertTrue(teil.contains("ByteArrayOutputStream"));
    }

    @Test
    public void direktAmAutoZaehltNichtWaehrendFernbedienung() throws Exception {
        String s = lies(JAVA.resolve("server/AuthMiddleware.java"));
        assertTrue(s.contains("return isLoopbackAmAuto() && !FernansichtApiHandler.fernbedienungLaeuft();"));
        String h = lies(JAVA.resolve("server/HttpServer.java"));
        assertTrue(h.contains("FernansichtApiHandler.setzeWeg("));
        assertTrue(h.contains("FernansichtApiHandler.handle(method, path, body, out)"));
    }

    @Test
    public void texteInAllenSprachen() throws Exception {
        String[] web = {"titel", "starten", "beenden", "recht_wort", "recht_info", "recht_confirm", "dauer_confirm"};
        String[] server = {"frage_text", "band_text", "band_beenden", "frage_erlauben", "frage_ablehnen", "fahrt",
                "recht_fehlt", "unverschluesselt", "hinweis_fehlt"};
        for (String l : new String[]{"de", "en", "fr", "it", "nl", "es", "pt", "tr", "pl", "hu"}) {
            JSONObject w = new JSONObject(lies(MAIN.resolve("assets/web/i18n/" + l + ".json"))).getJSONObject("fernansicht");
            for (String k : web) assertTrue(l + " web " + k, !w.optString(k).isEmpty());
            assertTrue(l, !new JSONObject(lies(MAIN.resolve("assets/web/i18n/" + l + ".json"))).getJSONObject("shell")
                    .optString("page_fernansicht").isEmpty());
            JSONObject s = new JSONObject(lies(MAIN.resolve("assets/server-i18n/" + l + ".json"))).getJSONObject("fernansicht");
            for (String k : server) assertTrue(l + " server " + k, !s.optString(k).isEmpty());
            // MessageFormat: Apostroph würde {0} verschlucken
            assertTrue(l, s.getString("frage_text").contains("{0}") && !s.getString("frage_text").contains("'"));
            assertTrue(l, s.getString("band_text").contains("{0}") && !s.getString("band_text").contains("'"));
        }
    }

    @Test
    public void seiteNutztNurDieFernansichtApi() throws Exception {
        String s = lies(MAIN.resolve("assets/web/local/fernansicht.html"));
        assertTrue(s.contains("var API = '/api/fernansicht';"));
        assertFalse(s.contains("/api/dev-view"));
        // Tab im Hintergrund holt keine Bilder (Leerlauf beendet dann nach 60 s)
        assertTrue(s.contains("document.hidden"));
        String sys = lies(MAIN.resolve("assets/web/local/system.html"));
        assertTrue(sys.contains("'fernansicht'"));
        assertTrue(sys.contains("fernansicht.recht_confirm"));
    }
}
