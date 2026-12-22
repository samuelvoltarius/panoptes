package at.greenchili.surfmate.util;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/**
 * 0.1.43.49: Shell-Aufruf mit Frist, eine Stelle für alle kurzen Aufrufe (pm, am, dumpsys, service call, getprop).
 * Ohne Frist hängt der aufrufende Faden mit, wenn ein Systemdienst hängt (Vorbild: SentryDaemon.execShell).
 * Die Ausgabe wird nebenher gelesen, damit auch eine volle Pipe nicht blockiert. Läuft die Frist ab, wird der
 * Kindprozess beendet und {@link Ergebnis#fertig} ist false.
 */
public final class ShellFrist {
    public static final long FRIST_MS = 15_000L;

    private ShellFrist() {}

    public static final class Ergebnis {
        public final boolean fertig;
        public final int exit;
        /** Standardausgabe, unverändert; bei Fristablauf leer. */
        public final String text;

        Ergebnis(boolean fertig, int exit, String text) {
            this.fertig = fertig;
            this.exit = exit;
            this.text = text;
        }
    }

    /** {@code sh -c befehl}. */
    public static Ergebnis sh(String befehl) throws java.io.IOException, InterruptedException {
        return lauf("sh", "-c", befehl);
    }

    public static Ergebnis lauf(String... befehl) throws java.io.IOException, InterruptedException {
        return warte(new ProcessBuilder(befehl).start(), FRIST_MS);
    }

    public static Ergebnis warte(Process p, long fristMs) throws InterruptedException {
        try {
            try { p.getOutputStream().close(); } catch (Exception ignored) { }
            StringBuilder aus = new StringBuilder();
            Thread liest = lies(p.getInputStream(), aus);
            lies(p.getErrorStream(), null);
            if (!p.waitFor(fristMs, TimeUnit.MILLISECONDS)) return new Ergebnis(false, -1, "");
            // Ein Enkelprozess kann die Pipe offen halten: das Lesen bekommt nur noch eine kurze Nachfrist
            liest.join(1_000);
            synchronized (aus) { return new Ergebnis(true, p.exitValue(), aus.toString()); }
        } finally {
            p.destroyForcibly();
        }
    }

    private static Thread lies(InputStream strom, StringBuilder ziel) {
        Thread t = new Thread(() -> {
            if (strom == null) return;
            try (Reader r = new InputStreamReader(strom, StandardCharsets.UTF_8)) {
                char[] puffer = new char[4096];
                int n;
                while ((n = r.read(puffer)) >= 0) {
                    if (ziel != null) synchronized (ziel) { ziel.append(puffer, 0, n); }
                }
            } catch (Exception ignored) {
                // Prozess beendet
            }
        }, "ShellFrist");
        t.setDaemon(true);
        t.start();
        return t;
    }
}
