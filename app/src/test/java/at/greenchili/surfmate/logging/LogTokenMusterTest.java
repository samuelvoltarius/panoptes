package at.greenchili.surfmate.logging;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.Test;

/**
 * Rundgang 08.12. C-1: Der Geräte-Token stand im Klartext im Log ({@code AuthManager.regenerateToken}).
 *
 * <p>Zwei Prüfungen:
 * <ol>
 *   <li>Quelltext: Keine Log-Zeile im App-Code setzt einen geheimen Wert (Geräte-Token, Geheimnis, JWT, Passwort,
 *   Bot-Token, Mitglieds-/Planer-Token) in den Text. Erlaubt sind nur maskierte Formen und Längen/Prüfungen.</li>
 *   <li>Schwärzung: Was trotzdem ins Log kommt, ist beim Weitergeben geschwärzt (Token-Muster: Geräte-Token nach
 *   „token“, JWT, Bot-Token, Bearer).</li>
 * </ol>
 */
public class LogTokenMusterTest {

    /** Aufrufe, die eine Logzeile schreiben. */
    private static final Pattern LOG_AUFRUF = Pattern.compile(
            "(\\blog\\(|\\bLog\\.[dviwe]\\(|\\blogger\\.(info|warn|error|debug|fine|severe)\\(|System\\.(out|err)\\.print"
                    + "|\\blogW\\(|\\blogE\\(|\\blogI\\(|CameraDaemon\\.log\\()");

    /** Ausdrücke, die einen geheimen Wert liefern. */
    private static final Pattern GEHEIM = Pattern.compile(
            "getDeviceToken\\(\\)|\\.deviceSecret\\b|getDeviceSecret\\(\\)|generateJwt\\(|getBotToken\\(\\)"
                    + "|getPassword\\(\\)|getMemberToken\\(\\)|getPlannerToken\\(\\)|getPlanerToken\\(\\)"
                    + "|getAccessToken\\(\\)|getRefreshToken\\(\\)|getApiKey\\(\\)");

    /** Formen, die nur Länge, Vorhandensein oder eine Maske ausgeben. */
    private static final Pattern HARMLOS = Pattern.compile(
            "(?i)mask|\\.length\\(\\)|isEmpty\\(\\)|!= *null|== *null|schwaerz|redact|kuerz");

    @Test
    public void keineLogZeileSchreibtEinenGeheimenWert() throws IOException {
        Path wurzel = quellWurzel();
        List<String> treffer = new ArrayList<>();
        List<Path> dateien;
        try (Stream<Path> s = Files.walk(wurzel)) {
            dateien = s.filter(p -> {
                String n = p.getFileName().toString();
                return n.endsWith(".java") || n.endsWith(".kt");
            }).collect(Collectors.toList());
        }
        assertTrue("Quelltext nicht gefunden: " + wurzel, dateien.size() > 100);
        for (Path d : dateien) {
            List<String> zeilen = Files.readAllLines(d, StandardCharsets.UTF_8);
            for (int i = 0; i < zeilen.size(); i++) {
                if (!LOG_AUFRUF.matcher(zeilen.get(i)).find()) continue;
                // Log-Aufrufe gehen oft über mehrere Zeilen: bis zum Ende der Anweisung mitnehmen.
                StringBuilder anweisung = new StringBuilder();
                for (int j = i; j < zeilen.size() && j < i + 6; j++) {
                    anweisung.append(zeilen.get(j)).append(' ');
                    if (zeilen.get(j).trim().endsWith(";") || zeilen.get(j).trim().endsWith(")")) break;
                }
                String a = anweisung.toString();
                if (GEHEIM.matcher(a).find() && !HARMLOS.matcher(a).find()) {
                    treffer.add(wurzel.relativize(d) + ":" + (i + 1) + "  " + zeilen.get(i).trim());
                }
            }
        }
        assertEquals("Log-Zeilen mit geheimem Wert:\n" + String.join("\n", treffer), 0, treffer.size());
    }

    @Test
    public void authManagerLoggtDenNeuenTokenNicht() throws IOException {
        Path p = quellWurzel().resolve("at/greenchili/surfmate/auth/AuthManager.java");
        String s = new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
        assertFalse("AuthManager darf den neuen Token nicht loggen", s.contains("New token: "));
        assertTrue(s.contains("Token regenerated (Fassung "));
    }

    @Test
    public void tokenMusterWerdenBeimWeitergebenGeschwaerzt() {
        // Testwerte zur Laufzeit gebaut (gitleaks soll keine Muster im Quelltext finden): kein echtes Geheimnis
        String geraeteToken = "ab" + "12".repeat(5) + "-xyxyxyxy";
        String teil = "eyJ" + "abcdefgh".repeat(3);
        String jwt = teil + "." + teil + "." + "sig" + "nat".repeat(6);
        String bot = "123456789:AAH" + "abcdefghijklmnopqrstuvwxyz0123";

        String[] zeilen = {
                "AUTH: Token regenerated. New token: " + geraeteToken,
                "AUTH: token=" + geraeteToken,
                "Sitzung " + jwt + " angenommen",
                "GET https://api.telegram.org/bot" + bot + "/getUpdates",
                "Authorization: Bearer " + jwt,
                "{\"deviceSecret\":\"Zq8xW3pL\"}",
        };
        for (String z : zeilen) {
            String g = LogUploader.redact(z);
            assertFalse("Geräte-Token sichtbar: " + g, g.contains("Zq8xW3pL"));
            assertFalse("JWT sichtbar: " + g, g.contains("c2lnbmF0dXJl"));
            assertFalse("Bot-Token sichtbar: " + g, g.contains("abcdefghijklmnop"));
        }
        // Gewöhnliche Zeilen bleiben lesbar.
        assertEquals("Fahrt beendet: 12 km, 18 min", LogUploader.redact("Fahrt beendet: 12 km, 18 min"));
    }

    private static Path quellWurzel() {
        for (String k : new String[] {"src/main/java", "app/src/main/java"}) {
            Path p = Paths.get(k);
            if (Files.isDirectory(p)) return p;
        }
        throw new IllegalStateException("app/src/main/java nicht gefunden");
    }
}
