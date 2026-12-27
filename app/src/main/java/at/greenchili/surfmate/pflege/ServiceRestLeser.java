package at.greenchili.surfmate.pflege;

import at.greenchili.surfmate.logging.DaemonLogger;
import at.greenchili.surfmate.util.ShellFrist;

import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * 0.1.43.59: hält den {@link ServiceRest} vor. Gelesen wird nur, wenn das Auto ohnehin an ist, höchstens alle
 * {@value #TAKT_STD} Stunden (nach einem Fehlschlag nach einer Stunde). Der letzte Stand liegt in {@value #DATEI}, damit ihn
 * auch das geparkte Auto nach einem Neustart zeigt. Nur lesen, über das Werkzeug {@code content} wie
 * {@code PositionsApiHandler} (der eigene Resolver wird vom Anbieter abgelehnt).
 */
public final class ServiceRestLeser {

    private static final DaemonLogger logger = DaemonLogger.getInstance("ServiceRest");
    static final int TAKT_STD = 6;
    static final long TAKT_MS = TAKT_STD * 3_600_000L, FEHLER_MS = 3_600_000L;
    static final String DATEI = ".service-rest.json";

    /** Liefert die Ausgabe der Abfrage oder null (fehlgeschlagen). */
    interface Abfrage {
        String lies() throws Exception;
    }

    private static final ServiceRestLeser ECHT = new ServiceRestLeser(new File(at.greenchili.surfmate.util.DaemonStorage.rebase(
            "/data/user_de/0/com.android.shell/surfmate")), () -> {
        ShellFrist.Ergebnis e = ShellFrist.lauf("content", "query", "--uri", ServiceRest.URI);
        return e.fertig && e.exit == 0 ? e.text : null;
    });

    private final File basis;
    private final Abfrage abfrage;
    private ServiceRest stand;
    private boolean geladen;
    private long naechster;

    ServiceRestLeser(File basis, Abfrage abfrage) {
        this.basis = basis;
        this.abfrage = abfrage;
    }

    public static ServiceRestLeser echt() {
        return ECHT;
    }

    /** Aktueller Stand oder null (nie gelesen, zu alt). Liest nie vom Auto. */
    synchronized ServiceRest jetzt(long now) {
        if (!geladen) {
            geladen = true;
            try {
                File f = new File(basis, DATEI);
                if (f.isFile()) stand = ServiceRest.ausJson(new JSONObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8)));
            } catch (Exception e) {
                logger.debug("Stand nicht lesbar: " + e.getMessage());
            }
        }
        return stand != null && stand.gilt(now) ? stand : null;
    }

    /** Für {@code /api/vehicle/state}: Block oder null. */
    public static JSONObject alsJson() {
        try {
            ServiceRest s = ECHT.jetzt(System.currentTimeMillis());
            return s == null ? null : s.alsJson();
        } catch (Throwable t) {
            return null;
        }
    }

    /** Aus dem Takt; {@code autoAn} = Auto sicher an. true = es wurde gelesen (auch ohne Ergebnis). */
    public boolean takt(long now, boolean autoAn) {
        synchronized (this) {
            if (!autoAn || now < naechster && naechster - now <= TAKT_MS) return false;   // Uhr zurückgestellt: neu lesen
            naechster = now + FEHLER_MS;
        }
        String aus;
        try {
            aus = abfrage.lies();
        } catch (Exception e) {
            aus = null;
        }
        if (aus == null || aus.trim().isEmpty()) return true;   // Fehlschlag: alter Stand bleibt, bis er verfällt
        ServiceRest neu = ServiceRest.ausAusgabe(aus, now);
        jetzt(now);
        synchronized (this) {
            naechster = now + TAKT_MS;
            stand = neu;
        }
        speichern(neu);
        return true;
    }

    private void speichern(ServiceRest s) {
        File f = new File(basis, DATEI);
        try {
            if (s == null) {
                Files.deleteIfExists(f.toPath());
                return;
            }
            File tmp = new File(basis, DATEI + ".neu");
            Files.write(tmp.toPath(), s.alsJson().toString().getBytes(StandardCharsets.UTF_8));
            Files.move(tmp.toPath(), f.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            logger.debug("Stand nicht gespeichert: " + e.getMessage());
        }
    }
}
