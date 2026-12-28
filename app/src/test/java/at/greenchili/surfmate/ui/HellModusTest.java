package at.greenchili.surfmate.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 0.1.43.62 (27.12.: „umschalten auf hell geht nicht richtig“): Startkarte, Navigation und Landkarten blieben dunkel,
 * hellblaue Links waren auf Weiß kaum lesbar. Diese Prüfungen halten die Ursachen fest.
 */
public class HellModusTest {

    private static final String WEB = "app/src/main/assets/web/";
    private static final String HELL = ":root[data-theme=\"light\"]";

    @Test
    public void akzentfarbenSindAufHellLesbar() throws Exception {
        String css = read(WEB + "shared/design-tokens.css");
        String hell = css.substring(css.indexOf(HELL + " {"));
        hell = hell.substring(0, hell.indexOf('}'));
        for (String name : new String[]{"sm-aqua", "sm-lime", "status-success", "status-warning", "status-danger", "status-info",
                "text-gruen", "text-blau", "text-rot", "text-himmel", "on-surface", "on-surface-variant"}) {
            assertTrue(name + " zu hell für weißen Grund", kontrast(farbe(hell, name), "#FFFFFF") >= 4.5);
        }
        assertTrue(kontrast(farbe(hell, "sm-auf-lime"), farbe(hell, "sm-lime")) >= 4.5);
        assertTrue(kontrast(farbe(hell, "sm-auf-aqua"), farbe(hell, "sm-aqua")) >= 4.5);
    }

    @Test
    public void keineFesteDunkleSchriftAufAkzentflaechen() throws Exception {
        List<String> schlecht = new ArrayList<>();
        Pattern flaeche = Pattern.compile("background[a-z-]*: *var\\(--(sm-lime|sm-aqua|brand-primary)\\b");
        Pattern schrift = Pattern.compile("(?<![-\\w])color: *#(1d2a00|04101b|071a2b|06202f)", Pattern.CASE_INSENSITIVE);
        for (Path p : webDateien()) {
            for (String z : new String(Files.readAllBytes(p), StandardCharsets.UTF_8).split("\n")) {
                if (flaeche.matcher(z).find() && schrift.matcher(z).find()) schlecht.add(p.getFileName() + ": " + z.trim());
            }
        }
        assertEquals("Schrift über --sm-auf-lime / --sm-auf-aqua / --on-primary setzen", new ArrayList<String>(), schlecht);
    }

    @Test
    public void startseiteUndNavigationHabenHelleFlaechen() throws Exception {
        String start = read(WEB + "local/index.html");
        for (String s : new String[]{".c-hero {", ".gauge {", ".map {", ".stat {", ".home-grid[data-home-layout=\"cockpit\"] .hc {"}) {
            assertTrue(s, start.contains(HELL + " " + s));
        }
        String navi = read(WEB + "local/navi.html");
        assertTrue(navi.contains(HELL + " .n-panel {") && navi.contains(HELL + " #nMap {"));
        assertFalse("Navi-Feld nicht mehr fest dunkel", navi.contains("--on-surface: #e6f1f4"));
        assertTrue(read(WEB + "local/orte.html").contains(HELL + " #orMap {"));
    }

    @Test
    public void karteWechseltMitUndZurueck() throws Exception {
        String karte = read(WEB + "shared/panoptes-map.js");
        assertTrue("Wechsel ohne Neuladen", karte.contains("attributeFilter: ['data-theme']"));
        assertTrue("dunkle Werte gemerkt", karte.contains("map.setPaintProperty(id, feld, api._dunkel[k])"));
        assertTrue("Beobachter wird beendet", karte.contains("api._themaWache.disconnect()"));
        assertTrue("Flusslinien nicht als Fläche füllen", karte.contains("map.setFilter('water'"));
    }

    @Test
    public void eigeneWahlBleibtBeimSeitenwechsel() throws Exception {
        String thema = read(WEB + "shared/theme.js");
        assertTrue(thema.contains("localStorage.setItem(EIGEN_KEY, '1')"));
        assertTrue("Wert vom Auto überschreibt die eigene Wahl nicht", thema.contains("if (!j || !j.theme || selbstGewaehlt()) return;"));
    }

    private static String farbe(String block, String name) {
        Matcher m = Pattern.compile("--" + name + ": *(#[0-9A-Fa-f]{6});").matcher(block);
        assertTrue(name + " fehlt im hellen Design", m.find());
        return m.group(1);
    }

    private static double kontrast(String a, String b) {
        double x = helligkeit(a), y = helligkeit(b);
        return (Math.max(x, y) + 0.05) / (Math.min(x, y) + 0.05);
    }

    private static double helligkeit(String hex) {
        double[] f = new double[3];
        for (int i = 0; i < 3; i++) {
            double v = Integer.parseInt(hex.substring(1 + 2 * i, 3 + 2 * i), 16) / 255.0;
            f[i] = v <= 0.03928 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4);
        }
        return 0.2126 * f[0] + 0.7152 * f[1] + 0.0722 * f[2];
    }

    private static List<Path> webDateien() throws Exception {
        Path shared = repositoryPath(WEB + "shared/theme.js").getParent();
        try (Stream<Path> s = Files.walk(shared.getParent())) {
            return s.filter(p -> p.toString().matches(".*\\.(html|css|js)") && !p.toString().contains("vendor")).collect(Collectors.toList());
        }
    }

    private static String read(String relativePath) throws Exception {
        return new String(Files.readAllBytes(repositoryPath(relativePath)), StandardCharsets.UTF_8);
    }

    private static Path repositoryPath(String relativePath) {
        Path current = Paths.get(System.getProperty("user.dir")).toAbsolutePath().normalize();
        while (current != null) {
            Path candidate = current.resolve(relativePath);
            if (Files.isRegularFile(candidate)) return candidate;
            Path fromModule = current.resolve(relativePath.replaceFirst("^app/", ""));
            if (Files.isRegularFile(fromModule)) return fromModule;
            current = at.greenchili.surfmate.testutil.RepoWurzel.hoch(current);
        }
        throw new AssertionError("Could not locate repository file: " + relativePath);
    }

    /** 0.1.43.63 (28.12.: „ich kann nicht mehr auf dunkel umschalten“): fester Knopf in jeder Kopfzeile. */
    @Test
    public void umschaltknopfInDerKopfzeile() throws Exception {
        String shell = read(WEB + "shared/app-shell.js");
        String kopf = shell.substring(shell.indexOf("function buildTopbar("), shell.indexOf("function themaKnopfZeigen("));
        assertTrue(kopf.contains("id=\"pnThema\""));
        assertTrue("Handy und PC: nur dieses Gerät", shell.contains("if (!dstDisplay()) { BYD.theme.set(z); return; }"));
        assertTrue("Auto-Display: im Kern speichern", shell.contains("BYD.theme.kernSetzen(z)"));
        assertTrue(read(WEB + "shared/app-shell.css").contains(".pn-thema { min-height: 48px;"));
    }
}
