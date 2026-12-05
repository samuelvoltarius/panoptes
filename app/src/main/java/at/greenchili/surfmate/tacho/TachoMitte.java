package at.greenchili.surfmate.tacho;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.concurrent.TimeUnit;

/**
 * 0.1.43.28 (Tacho-Ausbau, Punkt 4): Panoptes-Tacho als feste Fahrer-Ansicht am MITTELBILDSCHIRM
 * ({@code TachoMitteActivity}). Fuer Autos, deren Fahrerdisplay Android nicht erreicht (z. B. Dolphin Surf, Single-OS),
 * ist das der einzige Weg, die Panoptes-Werte zu sehen; fuer alle anderen eine zusaetzliche Ansicht.
 *
 * <ul>
 *   <li>Einstellung {@link TachoOptionen#mitteAn}, Standard AUS. Aus = die Ansicht schliesst sich beim naechsten Takt.</li>
 *   <li>„Nach der Zuendung zeigen“ ({@link TachoOptionen#mitteNachZuendung}, Standard aus) oeffnet sie
 *       {@link #ZUENDUNG_WARTE_MS} nach der ACC-an-Flanke, NUR am Mittelbildschirm (Display 0). Der ACC-Autostart
 *       fuers Fahrerdisplay bleibt wie bisher geregelt ({@code TACHO_MEHRFACH_APPS_ANALYSE.md}).</li>
 *   <li>Kein Video, kein App-Fenster ({@link TachoAnsicht#daten} gibt sie fuer die Mitte nie heraus). Kamera seit
 *       0.1.43.30 nur mit eigenem Schalter (ab Werk aus) und nur ohne laufende Projektion
 *       ({@link TachoKameraAnsicht#schrittMitte}).</li>
 * </ul>
 * Start nur als {@code am start} auf Display 0 aus dem Kern (shell), nie ein Fahrzeugbefehl.
 */
public final class TachoMitte {

    public static final String KOMPONENTE = TachoAnsicht.PAKET + "/.tacho.TachoMitteActivity";
    public static final long ZUENDUNG_WARTE_MS = 6_000L;

    private TachoMitte() {}

    /** Befehl zum Oeffnen (fest, ohne Eingaben von aussen). */
    static String befehl() { return "am start --user 0 --display 0 -n " + KOMPONENTE; }

    /** Oeffnen, wenn die Einstellung an ist. Ergebnis: null = gestartet, sonst Grund. */
    public static String oeffnen() {
        if (!TachoOptionen.jetzt().mitteAn) return "aus";
        String aus = shell(befehl());
        if (aus == null || aus.contains("Error") || aus.contains("Exception")) return "start_fehlgeschlagen";
        return null;
    }

    /** ACC-an-Flanke (Kern): mit Einstellung nach kurzer Wartezeit oeffnen, wenn die Zuendung dann noch an ist. */
    public static void nachZuendung(String grund) {
        if (!TachoOptionen.jetzt().mitteNachZuendung) return;
        Thread t = new Thread(() -> {
            try {
                Thread.sleep(ZUENDUNG_WARTE_MS);
                if (!at.greenchili.surfmate.monitor.AccMonitor.isAccOn()) return;
                if (!TachoOptionen.jetzt().mitteNachZuendung) return;
                String r = oeffnen();
                at.greenchili.surfmate.daemon.CameraDaemon.log(grund + ": Panoptes-Tacho am Mittelbildschirm "
                        + (r == null ? "geoeffnet" : "nicht geoeffnet (" + r + ")"));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Throwable ignored) { }
        }, "TachoMitte-Zuendung");
        t.setDaemon(true);
        t.start();
    }

    /** Kurzer Shell-Befehl (hoechstens 5 s), Ausgabe oder null. */
    private static String shell(String cmd) {
        Process p = null;
        try {
            p = new ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).start();
            if (!p.waitFor(5, TimeUnit.SECONDS)) return null;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (InputStream in = p.getInputStream()) {
                byte[] b = new byte[4096];
                int n;
                while ((n = in.read(b)) > 0 && out.size() < 16384) out.write(b, 0, n);
            }
            return out.toString("UTF-8");
        } catch (Throwable t) {
            return null;
        } finally {
            if (p != null) p.destroy();
        }
    }
}
