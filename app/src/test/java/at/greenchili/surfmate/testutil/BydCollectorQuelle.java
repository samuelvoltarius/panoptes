package at.greenchili.surfmate.testutil;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Q-5 (0.1.43.41): {@code BydDataCollector} ist auf eine Kette von Teilklassen verteilt
 * ({@code BydDataCollectorBasis} → Teile → {@code BydDataCollector}). Vertragstests, die früher den
 * Quelltext der einen Datei gelesen haben, lesen hier die ganze Kette in Vererbungsreihenfolge
 * (Basis zuerst, Kern zuletzt). Die Dateien bleiben roh (keine Zeilenend-Umwandlung), damit sich
 * die Tests genauso verhalten wie vorher mit {@code Files.readAllBytes}.
 */
public final class BydCollectorQuelle {

    private static final Pattern EXTENDS =
            Pattern.compile("public (?:abstract )?class (BydDataCollector\\w*) extends (BydDataCollector\\w*)");

    private BydCollectorQuelle() {}

    /** @param kern Pfad zu {@code BydDataCollector.java}, relativ zum Modul ({@code src/…}) oder zum Repo ({@code app/src/…}). */
    public static String lies(String kern) throws IOException {
        return lies(finde(kern));
    }

    public static String lies(Path kern) throws IOException {
        Path datei = kern;
        if (!Files.isRegularFile(datei)) datei = finde(kern.toString().replace('\\', '/'));
        Path ordner = datei.toAbsolutePath().getParent();
        List<String> teile = new ArrayList<>();
        String name = "BydDataCollector";
        for (int i = 0; i < 64; i++) {
            String text = new String(Files.readAllBytes(ordner.resolve(name + ".java")), StandardCharsets.UTF_8);
            teile.add(text);
            Matcher m = EXTENDS.matcher(text);
            if (!m.find() || !m.group(1).equals(name)) break;
            name = m.group(2);
        }
        Collections.reverse(teile);
        return String.join("\n", teile);
    }

    /** Alle Dateien der Kette, Basis zuerst. */
    public static List<Path> dateien(String kern) throws IOException {
        Path ordner = finde(kern).toAbsolutePath().getParent();
        List<Path> out = new ArrayList<>();
        String name = "BydDataCollector";
        for (int i = 0; i < 64; i++) {
            Path p = ordner.resolve(name + ".java");
            out.add(p);
            Matcher m = EXTENDS.matcher(new String(Files.readAllBytes(p), StandardCharsets.UTF_8));
            if (!m.find() || !m.group(1).equals(name)) break;
            name = m.group(2);
        }
        Collections.reverse(out);
        return out;
    }

    private static Path finde(String rel) {
        String r = rel.replace('\\', '/');
        String modul = r.startsWith("app/") ? r.substring(4) : r;
        Path p = Paths.get(System.getProperty("user.dir")).toAbsolutePath();
        while (p != null) {
            if (Files.isRegularFile(p.resolve(modul))) return p.resolve(modul);
            if (Files.isRegularFile(p.resolve("app/" + modul))) return p.resolve("app/" + modul);
            p = RepoWurzel.hoch(p);
        }
        throw new IllegalStateException("nicht gefunden: " + rel);
    }
}
