package at.greenchili.surfmate.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.testutil.Quelltext;
import at.greenchili.surfmate.testutil.RepoWurzel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.Test;

/**
 * Kein Protokoll-Aufruf darf Breite/Länge oder ein ganzes {@code Location}-Objekt schreiben (0.1.43.50; in 0.1.43.49
 * waren sieben Stellen übersehen worden). Geprüft werden die Argumente jedes Aufrufs, auch über mehrere Zeilen, ohne den
 * festen Text; in Kotlin zählen die {@code $}-Einsetzungen mit. Umwege über eine neutral benannte Variable sieht der
 * Test nicht.
 */
public class KeineKoordinatenImProtokollTest {

    private static final Pattern AUFRUF = Pattern.compile(
            "(?<!Math\\.)\\b(?:Log\\.(?:[diwev]|wtf)|CameraDaemon\\.log|(?:LOG|LOGGER|log|logger)(?:\\.(?:info|debug|warn|error|log))?"
                    + "|System\\.(?:out|err)\\.print(?:ln|f)?)\\s*\\(");
    private static final Pattern TEXT = Pattern.compile("\"(?:\\\\.|[^\"\\\\])*\"");
    private static final Pattern EINSETZUNG = Pattern.compile("\\$\\{[^}]*\\}|\\$\\w+");
    private static final Pattern KOORDINATE = Pattern.compile(
            "\\b(?:lat|lon|lng|latitude|longitude)\\b|\\w(?:Lat|Lon|Lng|Latitude|Longitude)\\b"
                    + "|\\bget(?:Latitude|Longitude|GoogleMapsUrl)\\b");
    /** Ganzes Location-Objekt: {@code toString()} enthält die Koordinaten. */
    private static final Pattern LOCATION_OBJEKT = Pattern.compile(
            "\\b(?:location|loc|lastGps|lastNetwork|lastProcessedLocation)\\b(?!\\s*(?:[.(\\[]|[!=]=))");
    /** Nur „ist da / ist NaN“, kein Wert. */
    private static final Pattern NUR_VORHANDEN = Pattern.compile("(?:Double\\.)?isNaN\\([^()]*\\)");

    static List<String> treffer(String quelle) {
        List<String> aus = new ArrayList<>();
        Matcher m = AUFRUF.matcher(quelle);
        while (m.find()) {
            String argumente = quelle.substring(m.end(), ende(quelle, m.end()));
            StringBuffer code = new StringBuffer();
            Matcher t = TEXT.matcher(argumente);
            while (t.find()) {
                StringBuilder ein = new StringBuilder(" ");
                Matcher e = EINSETZUNG.matcher(t.group());
                while (e.find()) ein.append(e.group()).append(' ');
                t.appendReplacement(code, Matcher.quoteReplacement(ein.toString()));
            }
            t.appendTail(code);
            String rest = NUR_VORHANDEN.matcher(code).replaceAll(" ");
            if (KOORDINATE.matcher(rest).find() || LOCATION_OBJEKT.matcher(rest).find()) {
                aus.add(m.group() + argumente.replaceAll("\\s+", " "));
            }
        }
        return aus;
    }

    /** Stelle der schließenden Klammer; Klammern in Texten zählen nicht. */
    private static int ende(String s, int von) {
        int tiefe = 1;
        char text = 0;
        for (int i = von; i < s.length(); i++) {
            char c = s.charAt(i);
            if (text != 0) {
                if (c == '\\') i++;
                else if (c == text) text = 0;
            } else if (c == '"' || c == '\'') text = c;
            else if (c == '(') tiefe++;
            else if (c == ')' && --tiefe == 0) return i;
        }
        return s.length();
    }

    private static Path wurzel() {
        Path p = Path.of("").toAbsolutePath();
        while (p != null && !Files.isDirectory(p.resolve("panoptes-launcher/src/main/java"))) p = RepoWurzel.hoch(p);
        assertTrue("Repo-Wurzel nicht gefunden", p != null);
        return p;
    }

    @Test
    public void keineProtokollzeileMitKoordinaten() throws Exception {
        List<String> funde = new ArrayList<>();
        int dateien = 0;
        for (String modul : new String[] {"app", "panoptes-launcher"}) {
            Path quellen = wurzel().resolve(modul + "/src/main/java");
            List<Path> liste;
            try (Stream<Path> s = Files.walk(quellen)) {
                liste = s.filter(p -> p.toString().endsWith(".java") || p.toString().endsWith(".kt"))
                        .collect(Collectors.toList());
            }
            for (Path p : liste) {
                dateien++;
                for (String t : treffer(Quelltext.lies(p))) funde.add(p.getFileName() + ": " + t);
            }
        }
        assertTrue("Quellen nicht gefunden: " + dateien, dateien > 1000);
        assertEquals("Koordinaten im Protokoll:\n" + String.join("\n", funde), 0, funde.size());
    }

    @Test
    public void suchmusterErkenntDieAltenZeilen() {
        for (String s : new String[] {
                "CameraDaemon.log(TAG + \": x: \"\n + fix.latitude + \", \" + fix.longitude);",
                "logger.info(\"Trip (\" + t.startLat + \",\" + t.startLon + \")\");",
                "Log.i(TAG, \"around ($centerLat,$centerLng) z\")",
                "Log.i(TAG, \"@${pose.lat}\")",
                "Log.i(TAG, \"Last GPS: \" + lastGps + \", \" + lastNetwork);"}) {
            assertEquals(s, 1, treffer(s).size());
        }
    }

    @Test
    public void harmloseZeilenBleibenErlaubt() {
        for (String s : new String[] {
                "Log.i(TAG, \"Last GPS: \" + (lastGps != null));",
                "logger.info(\"ohne lat/lng \" + (Double.isNaN(lat) ? \"ohne GPS\" : \"\"));",
                "double z = Math.log(40 * Math.cos(Math.toRadians(lat)));"}) {
            assertEquals(s, 0, treffer(s).size());
        }
    }
}
