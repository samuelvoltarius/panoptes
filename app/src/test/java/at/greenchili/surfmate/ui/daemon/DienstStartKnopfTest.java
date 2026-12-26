package at.greenchili.surfmate.ui.daemon;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Rundgang U-13 (08.12.2026): „Kameradienst ist aus“ bekommt den Knopf „Dienst starten“ direkt in der Meldung.
 * Der Knopf nutzt den bestehenden Nutzer-Start der Seite „Dienste“, beachtet den Hard-Reset und sagt, wenn der Nutzer
 * den Dienst bewusst angehalten hat (gestartet wird dann nur nach einem Tipp).
 */
public class DienstStartKnopfTest {

    @Test
    public void anzeigeJeZustand() {
        assertEquals(DienstStartKnopf.Anzeige.STARTEN, DienstStartKnopf.anzeige(true, null, false, false));
        assertEquals("Maschinen-Marke ist kein Nutzer-Stopp",
                DienstStartKnopf.Anzeige.STARTEN, DienstStartKnopf.anzeige(true, "disabled by parked at x", false, false));
        assertEquals(DienstStartKnopf.Anzeige.BEWUSST_AUS,
                DienstStartKnopf.anzeige(true, "disabled by ui at Mon Dec 8", false, false));
        assertEquals("leere Marke gilt als angehalten",
                DienstStartKnopf.Anzeige.BEWUSST_AUS, DienstStartKnopf.anzeige(true, "", false, false));
        assertEquals(DienstStartKnopf.Anzeige.BEWUSST_AUS, DienstStartKnopf.anzeige(true, null, true, false));
        assertEquals("Hard-Reset hält jeden Start an",
                DienstStartKnopf.Anzeige.UPDATE_LAEUFT, DienstStartKnopf.anzeige(false, null, false, false));
        assertEquals(DienstStartKnopf.Anzeige.STARTET, DienstStartKnopf.anzeige(true, null, false, true));
    }

    @Test
    public void nurStartenUndBewusstAusSindTippbar() {
        assertTrue(DienstStartKnopf.tippbar(DienstStartKnopf.Anzeige.STARTEN));
        assertTrue("bewusst aus: Start nur nach Tipp", DienstStartKnopf.tippbar(DienstStartKnopf.Anzeige.BEWUSST_AUS));
        assertFalse(DienstStartKnopf.tippbar(DienstStartKnopf.Anzeige.UPDATE_LAEUFT));
        assertFalse(DienstStartKnopf.tippbar(DienstStartKnopf.Anzeige.STARTET));
    }

    private static String lies(String rel) throws Exception {
        Path p = Paths.get(rel);
        if (!Files.exists(p)) p = Paths.get("app").resolve(rel);
        return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
    }

    @Test
    public void webViewMeldungNutztDenBestehendenStartweg() throws Exception {
        String frag = lies("src/main/java/at/greenchili/surfmate/ui/fragment/WebViewFragment.kt");
        assertTrue("derselbe Nutzer-Start wie die Seite „Dienste“",
                frag.contains("vm.startDaemon(at.greenchili.surfmate.ui.model.DaemonType.CAMERA_DAEMON, userInitiated = true)"));
        assertTrue("Hard-Reset beachtet", frag.contains("HardResetTor.frei(android.os.SystemClock.elapsedRealtime())"));
        assertTrue("Stopp-Marke im Speicher", frag.contains("in at.greenchili.surfmate.ui.daemon.DaemonStartupManager.userStoppedDaemons"));
        assertTrue("Knopf in der Fehleransicht", frag.contains("btnDienstStarten?.setOnClickListener { dienstStarten() }"));
        assertTrue("danach wartet die Startansicht auf den Webserver", frag.contains("if (view != null) zeigeStart()"));
        assertFalse("kein eigener Startweg (kein Shell-Aufruf hier)", frag.contains("start_cam_daemon.sh\" "));

        String layout = lies("src/main/res/layout/fragment_webview.xml");
        assertTrue(layout.contains("android:id=\"@+id/btnDienstStarten\""));
        assertTrue(layout.contains("android:text=\"@string/webview_dienst_starten\""));

        for (String ordner : new String[] {"values", "values-de", "values-fr", "values-it", "values-nl", "values-es", "values-pt", "values-tr", "values-pl", "values-hu"}) {
            String s = lies("src/main/res/" + ordner + "/strings.xml");
            for (String k : new String[] {"webview_dienst_starten", "webview_dienst_bewusst_aus", "webview_dienst_update",
                    "webview_dienst_startet"}) {
                assertTrue(ordner + " " + k, s.contains("name=\"" + k + "\""));
            }
        }
        String de = lies("src/main/res/values-de/strings.xml");
        assertFalse("kein Verweis mehr auf einen Bereich „Dienste“, den es im Menü nicht gibt",
                de.contains("Starte den Kameradienst im Bereich Dienste"));
    }
}
