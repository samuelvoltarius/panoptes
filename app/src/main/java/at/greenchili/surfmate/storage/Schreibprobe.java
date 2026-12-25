package at.greenchili.surfmate.storage;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Nimmt der Datenträger wirklich etwas an? Eine Karte kann nach einer Nacht im Stand eingehängt sein, freien Platz
 * melden und trotzdem jedes Schreiben verweigern. Ohne Probe wartet die Aufnahme dann die ganze Fahrt auf sie.
 *
 * <p>Drei Antworten: Nur {@link Ergebnis#VERWEIGERT} führt zum internen Speicher. Eine Karte, die bloß langsam
 * antwortet, oder eine volle Karte gilt nicht als defekt.
 */
final class Schreibprobe {

    enum Ergebnis { GEHT, VERWEIGERT, KEINE_ANTWORT }

    static final long FRIST_MS = 3_000L;
    private static final Set<String> LAUFEN = ConcurrentHashMap.newKeySet();

    private Schreibprobe() {}

    /** Schreibt ein Byte und löscht es wieder, höchstens {@link #FRIST_MS}. Je Ordner nur eine Probe zugleich. */
    static Ergebnis pruefen(File ordner) {
        if (ordner == null) return Ergebnis.KEINE_ANTWORT;
        String key = ordner.getPath();
        if (!LAUFEN.add(key)) return Ergebnis.KEINE_ANTWORT;   // die vorige hängt noch
        CountDownLatch fertig = new CountDownLatch(1);
        boolean[] ging = {false};
        try {
            Thread t = new Thread(() -> {
                try {
                    ging[0] = schreiben(ordner);
                } finally {
                    LAUFEN.remove(key);
                    fertig.countDown();
                }
            }, "Schreibprobe");
            t.setDaemon(true);
            t.start();
        } catch (Throwable keinFaden) {
            LAUFEN.remove(key);
            return Ergebnis.KEINE_ANTWORT;
        }
        try {
            if (!fertig.await(FRIST_MS, TimeUnit.MILLISECONDS)) return Ergebnis.KEINE_ANTWORT;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Ergebnis.KEINE_ANTWORT;
        }
        return ging[0] ? Ergebnis.GEHT : Ergebnis.VERWEIGERT;
    }

    private static boolean schreiben(File ordner) {
        File f = new File(ordner, ".wrprobe_" + Long.toHexString(System.nanoTime()));
        try {
            if (!ordner.isDirectory() && !ordner.mkdirs() && !ordner.isDirectory()) return false;
            try (FileOutputStream o = new FileOutputStream(f)) {
                o.write(0);
                o.getFD().sync();
            }
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            try { f.delete(); } catch (Throwable ignored) { }
        }
    }

    /**
     * Rein: neuer Stand „verweigert“ aus zwei Proben mit Abstand. Eine volle Karte scheitert auch, wird aber vom
     * Platz-Rückfall behandelt.
     */
    static boolean verweigert(boolean bisher, Ergebnis erste, Ergebnis zweite, long frei) {
        if (erste == Ergebnis.GEHT || zweite == Ergebnis.GEHT) return false;
        if (erste == Ergebnis.VERWEIGERT && zweite == Ergebnis.VERWEIGERT) return frei > 1024 * 1024 || bisher;
        return bisher;
    }

    private static final Pattern WECHSELKARTE = Pattern.compile(
            "(?i)[0-9a-f]{4}-[0-9a-f]{4}|[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}|[0-9a-f]{16}");

    /**
     * Rein: Medienverzeichnis für diese Datei. Android 10 führt jede Wechselkarte unter ihrer eigenen Nummer
     * (klein geschrieben); {@code external} meint dort nur den eingebauten Speicher.
     */
    static String medienVerzeichnis(String pfad, int sdk) {
        String volume = "external";
        if (sdk >= 29 && pfad != null && pfad.startsWith("/storage/")) {
            int ende = pfad.indexOf('/', 9);
            if (ende > 0 && WECHSELKARTE.matcher(pfad.substring(9, ende)).matches()) {
                volume = pfad.substring(9, ende).toLowerCase(Locale.ROOT);
            }
        }
        return "content://media/" + volume + "/video/media";
    }
}
