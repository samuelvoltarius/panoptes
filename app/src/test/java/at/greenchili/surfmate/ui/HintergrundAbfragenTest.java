package at.greenchili.surfmate.ui;

import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * 0.1.43.27 (Speicher, SPEICHER_ANLAUF_014327): Die App-WebView läuft am Auto ab dem Boot minimiert weiter. Abfragen im
 * Takt müssen dann ruhen ({@code window.pnPausiert} setzt WebViewFragment.onPause, weil WebView 74 {@code hidden} nicht
 * sicher meldet). Gemessen im Emulator (0.1.43.26): App im Hintergrund 178 MB/min Allokation im Kamera-Daemon, ohne
 * App 69 MB/min; die Tacho-Sicht fragte als einzige weiter, alle 4 s.
 */
public class HintergrundAbfragenTest {

    @Test
    public void tachoSichtFragtImHintergrundNichtAberTicktWeiter() throws Exception {
        String f = funktion(lies("app/src/main/assets/web/shared/tacho-sicht.js"), "function pruefen()");
        int sperre = f.indexOf("if (document.hidden || window.pnPausiert)");
        int abfrage = f.indexOf("fetch('/api/tacho/sicht'");
        assertTrue("Sperre vor der Abfrage", sperre > 0 && abfrage > sperre);
        String zweig = f.substring(sperre, abfrage);
        assertTrue("Takt läuft leer weiter", zweig.contains("setTimeout(pruefen, 4000)") && zweig.contains("return;"));
    }

    @Test
    public void statusUndAnzeigeRuhenBeiPause() throws Exception {
        String anzeige = funktion(lies("app/src/main/assets/web/shared/anzeige.js"), "function pruefen()");
        assertTrue(anzeige.indexOf("window.pnPausiert") < anzeige.indexOf("fetch('/status'"));
        assertTrue(anzeige.contains("window.pnPausiert"));
        String shell = lies("app/src/main/assets/web/shared/app-shell.js");
        String az = funktion(shell, "function anzeigeAbfragen()");
        assertTrue(az.contains("window.pnPausiert") && az.indexOf("window.pnPausiert") < az.indexOf("fetch("));
        int tick = shell.indexOf("setTimeout(function tick() {");
        String t = shell.substring(tick, shell.indexOf("}, 3500);", tick));
        int sperre = t.indexOf("if (document.hidden || window.pnPausiert) { setTimeout(tick, 30000); return; }");
        assertTrue("Status-Takt: Sperre vor fetch, Kette reißt nicht ab", sperre > 0 && sperre < t.indexOf("fetch('/status'"));
    }

    @Test
    public void appSetztPauseBeimMinimieren() throws Exception {
        String w = lies("app/src/main/java/at/greenchili/surfmate/ui/fragment/WebViewFragment.kt");
        assertTrue(w.contains("window.pnPausiert=true"));
        assertTrue(w.contains("window.pnPausiert=false"));
    }

    private static String funktion(String s, String kopf) {
        int a = s.indexOf(kopf);
        assertTrue(kopf, a >= 0);
        int tiefe = 0;
        for (int i = s.indexOf('{', a); i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '{') tiefe++;
            else if (c == '}' && --tiefe == 0) return s.substring(a, i + 1);
        }
        throw new AssertionError("Ende nicht gefunden: " + kopf);
    }

    private static String lies(String rel) throws Exception {
        Path p = Paths.get(System.getProperty("user.dir")).toAbsolutePath().normalize();
        while (p != null) {
            for (Path c : new Path[] {p.resolve(rel), p.resolve(rel.replaceFirst("^app/", ""))}) {
                if (Files.isRegularFile(c)) return new String(Files.readAllBytes(c), "UTF-8");
            }
            p = at.greenchili.surfmate.testutil.RepoWurzel.hoch(p);
        }
        throw new java.io.FileNotFoundException(rel);
    }
}
