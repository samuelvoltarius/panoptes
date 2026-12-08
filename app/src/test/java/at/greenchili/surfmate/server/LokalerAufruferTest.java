package at.greenchili.surfmate.server;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * Rundgang 08.12. C-3: Loopback ohne Login nur noch für eigene Aufrufer (App, Launcher mit Panoptes-Signatur,
 * uid 1000, uid 2000). Fremde Apps im Auto brauchen einen Login wie ein Gerät im Netz.
 */
public class LokalerAufruferTest {

    static final int APP = 10123;
    static final int LAUNCHER = 10150;
    static final int FREMD = 10777;

    private LauncherAufrufer.Quelle alteLauncherQuelle;
    private AuthMiddleware.RelayProbe alteRelay;
    private AuthMiddleware.AufruferProbe alteAufrufer;

    @Before
    public void vorher() {
        alteLauncherQuelle = LauncherAufrufer.quelle;
        alteRelay = AuthMiddleware.relayProbe;
        alteAufrufer = AuthMiddleware.aufruferProbe;
        LauncherKlimaWegTest.Geraet g = new LauncherKlimaWegTest.Geraet();
        g.launcherUid = LAUNCHER;
        LauncherAufrufer.quelle = g;
        LauncherAufrufer.vergessen();
        LokalerAufrufer.vergessen();
    }

    @After
    public void nachher() {
        LauncherAufrufer.quelle = alteLauncherQuelle;
        LauncherAufrufer.vergessen();
        LokalerAufrufer.vergessen();
        AuthMiddleware.relayProbe = alteRelay;
        AuthMiddleware.aufruferProbe = alteAufrufer;
        AuthMiddleware.setRequestPeerForTest(null);
    }

    private static IpcAufrufer.Quelle q(int uid) {
        return IpcAufruferTest.q(uid, false, APP, APP, false);
    }

    @Test
    public void eigeneAufruferBleibenDrin() {
        assertTrue("Wächter-Daemons", LokalerAufrufer.vertraut(1, 8180, q(1000)));
        assertTrue("Kamera-/Telegram-Daemon, adb shell", LokalerAufrufer.vertraut(1, 8180, q(2000)));
        assertTrue("App (WebView, native Aufrufe)", LokalerAufrufer.vertraut(1, 8180, q(APP)));
        assertTrue("Launcher mit Panoptes-Signatur", LokalerAufrufer.vertraut(1, 8180, q(LAUNCHER)));
        assertTrue("App neu installiert", LokalerAufrufer.vertraut(1, 8180,
                IpcAufruferTest.q(10200, false, APP, 10200, false)));
    }

    @Test
    public void fremdeAppsUndUnbekannteDraussen() {
        assertFalse("fremde App", LokalerAufrufer.vertraut(1, 8180, q(FREMD)));
        assertFalse("uid nicht gefunden", LokalerAufrufer.vertraut(1, 8180, q(-1)));
        assertFalse("uid 0 / TIME_WAIT", LokalerAufrufer.vertraut(1, 8180, q(0)));
        assertFalse("anderes Systemkonto", LokalerAufrufer.vertraut(1, 8180, q(1001)));
    }

    @Test
    public void launcherMitFremderSignaturDraussen() {
        LauncherKlimaWegTest.Geraet g = new LauncherKlimaWegTest.Geraet();
        g.launcherUid = LAUNCHER;
        g.fremd = "b".repeat(64);
        LauncherAufrufer.quelle = g;
        LauncherAufrufer.vergessen();
        assertFalse(LokalerAufrufer.vertraut(1, 8180, q(LAUNCHER)));
    }

    @Test
    public void fremdeUidWirdGemerktOhneNeuePaketabfrage() {
        LauncherKlimaWegTest.Geraet g = new LauncherKlimaWegTest.Geraet();
        g.launcherUid = LAUNCHER;
        LauncherAufrufer.quelle = g;
        assertFalse(LokalerAufrufer.vertraut(1, 8180, q(FREMD)));
        int abfragen = g.paketAbfragen;
        for (int i = 0; i < 20; i++) assertFalse(LokalerAufrufer.vertraut(1, 8180, q(FREMD)));
        assertTrue("höchstens eine Paketabfrage je Minute", g.paketAbfragen == abfragen);
    }

    @Test
    public void notschalterLaesstDurch() {
        assertTrue(LokalerAufrufer.vertraut(1, 8180, IpcAufruferTest.q(FREMD, false, APP, APP, true)));
    }

    @Test
    public void loginNoetigFuerFremdeAppUeberLoopback() throws Exception {
        AuthMiddleware.relayProbe = (c, s) -> false;
        InetSocketAddress lokal = new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 41000);

        AuthMiddleware.aufruferProbe = (c, s) -> false;   // fremde App
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertFalse(AuthMiddleware.checkAuth("/api/vehicle/state", null, null, out, lokal, false));
        AuthMiddleware.setRequestPeerForTest(lokal);
        assertFalse("fremde App ist nie „direkt am Auto“", AuthMiddleware.isLoopbackAmAuto());

        AuthMiddleware.aufruferProbe = (c, s) -> true;    // eigene App
        out = new ByteArrayOutputStream();
        assertTrue(AuthMiddleware.checkAuth("/api/vehicle/state", null, null, out, lokal, false));
        AuthMiddleware.setRequestPeerForTest(lokal);
        assertTrue(AuthMiddleware.isLoopbackAmAuto());
    }

    @Test
    public void webBrueckeSchicktNurAnDenEigenenServer() throws Exception {
        String s = new String(Files.readAllBytes(Paths.get(
                "src/main/java/at/greenchili/surfmate/ui/fragment/WebViewFragment.kt")), StandardCharsets.UTF_8);
        int start = s.indexOf("fun httpRequest(urlStr: String");
        int ende = s.indexOf("conn = url.openConnection", start);
        assertTrue(start > 0 && ende > start);
        assertTrue("httpRequest prüft das Ziel vor dem Öffnen der Verbindung",
                s.substring(start, ende).contains("WebBrueckeZiel.lokal("));
    }
}
