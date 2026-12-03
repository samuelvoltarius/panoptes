package at.greenchili.surfmate.ui;

import static org.junit.Assert.assertTrue;

import org.junit.Assume;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 0.1.43.26 (Befund INTEG 03.12.: {@code fahrt-statistik.js} hatte in 0.1.43.25 einen Syntaxfehler, der Reiter „Statistik“
 * der Fahrten-Seite lud nicht – kein Test hatte es gemerkt): jede {@code .js}-Datei unter {@code app/src/main/assets} und
 * jedes Inline-Skript der Web-Seiten muss sich parsen lassen ({@code node --check}).
 *
 * <p>Ohne Node.js auf dem Rechner wird der Test übersprungen (Assume), nie still grün gemeldet. Temporäre Dateien nur im
 * Testordner.
 */
public class JsSyntaxTest {

    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    private static String node;

    @BeforeClass
    public static void nodeSuchen() {
        for (String kandidat : new String[] {"node", "node.exe"}) {
            try {
                Process p = new ProcessBuilder(kandidat, "--version").redirectErrorStream(true).start();
                lies(p.getInputStream());
                if (p.waitFor(20, TimeUnit.SECONDS) && p.exitValue() == 0) {
                    node = kandidat;
                    return;
                }
            } catch (Exception ignored) {
                // nächster Kandidat
            }
        }
    }

    private static File assets() {
        File f = new File("src/main/assets");
        if (!f.isDirectory()) f = new File("app/src/main/assets");
        return f;
    }

    private static void sammle(File ordner, String endung, List<File> aus) {
        File[] liste = ordner.listFiles();
        if (liste == null) return;
        for (File f : liste) {
            if (f.isDirectory()) {
                if (!f.getName().equals("node_modules")) sammle(f, endung, aus);
            } else if (f.getName().endsWith(endung)) {
                aus.add(f);
            }
        }
    }

    private static String lies(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        byte[] b = new byte[8192];
        int n;
        while ((n = in.read(b)) > 0) o.write(b, 0, n);
        return new String(o.toByteArray(), StandardCharsets.UTF_8);
    }

    /** null = in Ordnung, sonst die letzte Fehlerzeile von node. */
    private static String pruefe(File js) throws Exception {
        Process p = new ProcessBuilder(node, "--check", js.getAbsolutePath()).redirectErrorStream(true).start();
        String ausgabe = lies(p.getInputStream());
        if (!p.waitFor(60, TimeUnit.SECONDS)) {
            p.destroyForcibly();
            return "Zeitüberschreitung";
        }
        if (p.exitValue() == 0) return null;
        String[] zeilen = ausgabe.trim().split("\\r?\\n");
        for (String z : zeilen) if (z.contains("Error")) return z.trim();
        return zeilen.length == 0 ? "Fehler" : zeilen[zeilen.length - 1];
    }

    @Test
    public void alleJsDateienParsen() throws Exception {
        Assume.assumeTrue("Node.js nicht gefunden – Syntaxprüfung übersprungen", node != null);
        List<File> dateien = new ArrayList<>();
        sammle(assets(), ".js", dateien);
        assertTrue("Aufzählung greift (" + dateien.size() + ")", dateien.size() > 50);
        List<String> fehler = new ArrayList<>();
        for (File f : dateien) {
            String e = pruefe(f);
            if (e != null) fehler.add(f.getPath() + ": " + e);
        }
        assertTrue("Syntaxfehler in JS-Dateien:\n" + String.join("\n", fehler), fehler.isEmpty());
    }

    private static final Pattern INLINE = Pattern.compile(
            "<script(?![^>]*\\bsrc=)(?![^>]*type=\"(?:application/json|application/ld\\+json|text/template)\")[^>]*>(.*?)</script>",
            Pattern.DOTALL);

    @Test
    public void alleInlineSkripteParsen() throws Exception {
        Assume.assumeTrue("Node.js nicht gefunden – Syntaxprüfung übersprungen", node != null);
        List<File> seiten = new ArrayList<>();
        sammle(new File(assets(), "web"), ".html", seiten);
        assertTrue("Aufzählung greift (" + seiten.size() + ")", seiten.size() > 20);
        List<String> fehler = new ArrayList<>();
        int n = 0;
        for (File seite : seiten) {
            String html = new String(Files.readAllBytes(seite.toPath()), StandardCharsets.UTF_8);
            Matcher m = INLINE.matcher(html);
            int i = 0;
            while (m.find()) {
                File js = tmp.newFile("inline-" + (n++) + ".js");
                Files.write(js.toPath(), m.group(1).getBytes(StandardCharsets.UTF_8));
                String e = pruefe(js);
                if (e != null) fehler.add(seite.getName() + " Skript " + i + ": " + e);
                i++;
            }
        }
        assertTrue("Aufzählung greift (" + n + " Inline-Skripte)", n > 20);
        assertTrue("Syntaxfehler in Inline-Skripten:\n" + String.join("\n", fehler), fehler.isEmpty());
    }
}
