package at.greenchili.surfmate.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.auth.Kopplungen;
import at.greenchili.surfmate.tacho.TachoHandyDesign;
import at.greenchili.surfmate.testutil.Quelltext;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.nio.file.Paths;
import java.util.Arrays;

/**
 * 0.1.43.31 Tacho-Design übers Handy: Wege und Wächter. Recht {@code tacho_design} ab Werk aus und nur am Display,
 * Pfade nur für Kopplungen der Art {@code handy}, Rückgängig nie von außen, Demo-Profil zu, Body-Grenze 64 KB.
 */
public class TachoHandyDesignRoutenTest {

    private static Kopplungen kopplungen() {
        final JSONArray[] platte = {new JSONArray()};
        return new Kopplungen(new Kopplungen.Speicher() {
            public JSONArray lade() { return platte[0]; }
            public boolean speichere(JSONArray g) { platte[0] = g; return true; }
        });
    }

    @Test
    public void rechtAbWerkAusUndNurAmDisplay() {
        assertTrue(Kopplungen.RECHTE.contains(Kopplungen.RECHT_TACHO_DESIGN));
        assertTrue(Kopplungen.NUR_DISPLAY_RECHTE.contains(Kopplungen.RECHT_TACHO_DESIGN));
        assertFalse(Kopplungen.BESITZER_BUENDEL.contains(Kopplungen.RECHT_TACHO_DESIGN));
        assertFalse(Kopplungen.BESITZER_SELBST.contains(Kopplungen.RECHT_TACHO_DESIGN));
        for (String art : new String[]{"cockpit", "homeassistant", "dienst", "web", "pc"}) {
            assertFalse(art, Kopplungen.rechteDerArt(art).contains(Kopplungen.RECHT_TACHO_DESIGN));
        }
        Kopplungen k = kopplungen();
        String erstes = k.anlegen("Handy", Kopplungen.ART_HANDY, 1L, true);
        assertFalse("auch das Besitzer-Handy nicht automatisch", k.hatRecht(erstes, Kopplungen.RECHT_TACHO_DESIGN));
        String gebunden = k.anlegenGebunden("Handy 2", Kopplungen.ART_HANDY, Arrays.asList("push", "tacho_design"), 2L);
        assertFalse("per Code verworfen", k.hatRecht(gebunden, Kopplungen.RECHT_TACHO_DESIGN));
        assertEquals(Kopplungen.GERAET_NUR_DISPLAY,
                k.besitzerGeraetRechte(erstes, gebunden, Arrays.asList("push", "tacho_design")));
        assertTrue(k.rechteSetzen(erstes, Arrays.asList("besitzer", "tacho_design")));
        assertTrue(k.hatRecht(erstes, Kopplungen.RECHT_TACHO_DESIGN));
    }

    @Test
    public void nurHandyKopplungenErreichenDiePfade() {
        String senden = TachoHandyDesign.PFAD, status = TachoHandyDesign.STATUS;
        assertFalse(ExternGuard.blocks("POST", senden, Kopplungen.ART_HANDY));
        assertFalse(ExternGuard.blocks("GET", status, Kopplungen.ART_HANDY));
        assertTrue(ExternGuard.blocks("GET", senden, Kopplungen.ART_HANDY));
        assertTrue(ExternGuard.blocks("PUT", senden, Kopplungen.ART_HANDY));
        for (String art : new String[]{"cockpit", "homeassistant", Kopplungen.ART_DIENST, Kopplungen.ART_PC, null}) {
            assertTrue(art + " senden", ExternGuard.blocks("POST", senden, art));
            assertTrue(art + " status", ExternGuard.blocks("GET", status, art));
        }
        // Rückgängig: nie über eine Kopplung, nie aus der Web-Sitzung der Handy-App
        String rueck = TachoHandyDesign.RUECKFRAGE_PRAEFIX + "0123456789abcdef/ablehnen";
        for (String art : new String[]{Kopplungen.ART_HANDY, "cockpit", "homeassistant", Kopplungen.ART_PC}) {
            assertTrue(art, ExternGuard.blocks("POST", rueck, art));
        }
        assertTrue(WebHandyGuard.blocks("POST", rueck));
        assertTrue(WebHandyGuard.blocks("POST", senden));
        assertTrue(WebHandyGuard.blocks("GET", status));
    }

    @Test
    public void demoProfilSperrtSenden() {
        assertTrue(DemoProfil.gesperrt("POST", TachoHandyDesign.PFAD));
        assertTrue(DemoProfil.gesperrt("POST", TachoHandyDesign.RUECKFRAGE_PRAEFIX + "0123456789abcdef/ablehnen"));
        assertFalse(DemoProfil.GERAET_BESTAETIGT.contains(TachoHandyDesign.PFAD));
    }

    @Test
    public void bodyGrenze64KB() {
        assertEquals(64 * 1024, HttpServer.maxBodyBytesForRequestLine("POST " + TachoHandyDesign.PFAD + " HTTP/1.1"));
        assertEquals(16 * 1024 * 1024, HttpServer.maxBodyBytesForRequestLine("POST /api/handy/v1/aktion HTTP/1.1"));
    }

    @Test
    public void handlerOhneRecht403UndNurHandy() throws Exception {
        Kopplungen k = kopplungen();
        Kopplungen vorher = HandyApiHandler.kopplungen;
        HandyApiHandler.kopplungen = k;
        try {
            String handy = k.anlegen("Handy", Kopplungen.ART_HANDY, 1L);
            String cockpit = k.anlegen("Cockpit", "cockpit", 2L);
            String body = new JSONObject().put("design", new JSONObject().put("format", "panoptes-tacho-design"))
                    .put("aktivieren", true).toString();

            ByteArrayOutputStream o = new ByteArrayOutputStream();
            HandyApiHandler.handle("POST", TachoHandyDesign.PFAD, body, o, handy);
            String s = o.toString("UTF-8");
            assertTrue(s, s.startsWith("HTTP/1.1 403"));
            assertTrue(s, s.contains("\"grund\":\"kein_recht\""));

            o = new ByteArrayOutputStream();
            HandyApiHandler.handle("POST", TachoHandyDesign.PFAD, body, o, cockpit);
            assertTrue(o.toString("UTF-8").startsWith("HTTP/1.1 403"));

            o = new ByteArrayOutputStream();
            HandyApiHandler.handle("GET", TachoHandyDesign.STATUS, null, o, cockpit);
            assertTrue(o.toString("UTF-8").startsWith("HTTP/1.1 403"));

            o = new ByteArrayOutputStream();
            HandyApiHandler.handle("DELETE", TachoHandyDesign.PFAD, null, o, handy);
            assertTrue(o.toString("UTF-8").startsWith("HTTP/1.1 405"));
        } finally {
            HandyApiHandler.kopplungen = vorher;
        }
    }

    @Test
    public void meldungsKnopfIstVerdrahtet() throws Exception {
        String overlay = Quelltext.lies(Paths.get("src/main/java/at/greenchili/surfmate/overlay/MessageOverlayService.java"));
        String controller = Quelltext.lies(Paths.get("src/main/java/at/greenchili/surfmate/byd/MessageOverlayController.java"));
        assertTrue(overlay.contains("\"" + TachoHandyDesign.RUECKFRAGE_PRAEFIX + "\" + ref"));
        assertTrue(controller.contains("\"" + TachoHandyDesign.RUECKFRAGE_PRAEFIX + "\" + ref"));
        String tacho = Quelltext.lies(Paths.get("src/main/java/at/greenchili/surfmate/server/TachoApiHandler.java"));
        assertTrue(tacho.contains("TachoHandyDesign.RUECKFRAGE_PRAEFIX"));
        // Kopplungen kommen im TachoApiHandler nur an Auswahl und „normal“ (kopplungDarf), nie an Rückgängig
        assertTrue(tacho.contains("if (!AUSWAHL.equals(p) && !\"/api/tacho/normal\".equals(p)) return false;"));
    }
}
