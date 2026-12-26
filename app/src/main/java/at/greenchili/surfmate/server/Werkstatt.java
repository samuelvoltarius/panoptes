package at.greenchili.surfmate.server;

import at.greenchili.surfmate.logging.DaemonLogger;
import at.greenchili.surfmate.notifications.NotificationBus;
import at.greenchili.surfmate.notifications.NotificationEvent;
import at.greenchili.surfmate.overlay.ValetRegel;
import at.greenchili.surfmate.overlay.WerkstattRegel;
import at.greenchili.surfmate.telegram.TelegramNotifier;

import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Map;

/**
 * 0.1.43.55 Werkstattmodus im Kamera-Daemon (Regel: {@link WerkstattRegel}, Freigabe je Anfrage: {@link WerkstattGuard}).
 * Der Stand liegt in {@value #DATEI} neben den übrigen Daemon-Dateien und übersteht Neustart und Update. Das Ende prüft
 * jede Abfrage und der vorhandene 5-s-Takt des Wächters ({@link #takt}); schläft das Auto, kommt die Zusammenfassung beim
 * nächsten Aufwachen. Schaltet nichts am Auto und ändert keine Einstellung.
 */
public final class Werkstatt {

    static final String DATEI = "werkstatt.json";
    static final String KATEGORIE = "display.werkstatt";
    /** So oft wird die verbrauchte Zeit gesichert, solange der Modus läuft. */
    static final long SICHERN_MS = 10 * 60_000L;

    private static final DaemonLogger logger = DaemonLogger.getInstance("Werkstatt");

    /** Uhr, Meldung und Folgen (Tests ersetzen sie). */
    interface Umgebung {
        long uhr();
        long mono();
        void melden(String titel, String text);
        void zuEnde();
    }

    private static final Umgebung ECHT = new Umgebung() {
        @Override public long uhr() { return System.currentTimeMillis(); }
        @Override public long mono() { return android.os.SystemClock.elapsedRealtime(); }

        @Override public void melden(String titel, String text) {
            NotificationBus.get().publish(new NotificationEvent(KATEGORIE, NotificationEvent.Severity.INFO,
                    titel, text, "werkstatt", "/local/display.html#werkstatt", null));
            TelegramNotifier.sendMessage("🔧 *" + titel + "*\n" + text, "SICHERHEIT");
        }

        @Override public void zuEnde() {
            at.greenchili.surfmate.surveillance.Warnungen.abschleppNeu();
        }
    };

    private static volatile Werkstatt instanz;

    public static Werkstatt get() {
        Werkstatt w = instanz;
        if (w != null) return w;
        synchronized (Werkstatt.class) {
            if (instanz == null) {
                instanz = new Werkstatt(new File(at.greenchili.surfmate.util.DaemonStorage.path(DATEI)), ECHT);
            }
            return instanz;
        }
    }

    static void setzeFuerTest(Werkstatt w) {
        instanz = w;
    }

    private final File datei;
    private final Umgebung u;
    private WerkstattRegel regel;
    private long gesichert;
    /** Schneller Weg für die vielen Anfragen ohne Werkstattmodus. */
    private volatile boolean eingeschaltet;

    Werkstatt(File datei, Umgebung u) {
        this.datei = datei;
        this.u = u;
        JSONObject j = null;
        try {
            if (datei.isFile() && datei.length() < 65_536) {
                j = new JSONObject(new String(Files.readAllBytes(datei.toPath()), StandardCharsets.UTF_8));
            }
        } catch (Throwable t) {
            logger.warn("Stand nicht lesbar, Modus aus: " + t.getClass().getSimpleName());
        }
        regel = WerkstattRegel.ausJson(j, u.mono());
        eingeschaltet = regel.eingeschaltet();
        gesichert = u.mono();
        if (eingeschaltet) logger.info("Werkstattmodus läuft weiter");
    }

    private void sichern() {
        gesichert = u.mono();
        File neu = new File(datei.getPath() + ".neu");
        try {
            Files.write(neu.toPath(), regel.alsJson(gesichert).toString().getBytes(StandardCharsets.UTF_8));
            neu.setReadable(false, false);
            neu.setReadable(true, true);
            Files.move(neu.toPath(), datei.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (Throwable t) {
            logger.warn("Stand nicht gesichert: " + t.getClass().getSimpleName());
        }
    }

    /** Läuft der Modus? Räumt ihn nach dem Ende gleich weg. */
    public boolean aktiv() {
        if (!eingeschaltet) return false;
        synchronized (this) {
            if (regel.laeuft(u.uhr(), u.mono())) return true;
        }
        beenden("zeit");
        return false;
    }

    /** Aus dem vorhandenen Takt des Wächters: Ende prüfen, verbrauchte Zeit sichern. */
    public void takt() {
        if (!aktiv()) return;
        synchronized (this) {
            if (u.mono() - gesichert >= SICHERN_MS) sichern();
        }
    }

    /** @return Grund oder null = eingeschaltet */
    public String an(String pin, long dauerMs) {
        aktiv();   // einen abgelaufenen Modus erst sauber beenden
        String g;
        long bis;
        synchronized (this) {
            g = regel.an(pin, dauerMs, u.uhr(), u.mono());
            if (g != null) return g;
            eingeschaltet = true;
            sichern();
            bis = regel.bis(u.uhr(), u.mono());
        }
        BefehlsLog.ereignis("werkstatt", "an", null, null);
        u.melden(Messages.get("notifications.werkstatt_an_titel"),
                Messages.get("notifications.werkstatt_an_text", tagZeit(bis)));
        return null;
    }

    public ValetRegel.Versuch entsperren(String pin) {
        ValetRegel.Versuch v;
        synchronized (this) {
            v = regel.entsperren(pin, u.mono());
            if ("falsch".equals(v.grund) || v.entsperrt) sichern();
        }
        BefehlsLog.ereignis("werkstatt", v.entsperrt ? "entsperrt" : v.grund, null, null);
        if (v.melden) {
            u.melden(Messages.get("notifications.werkstatt_pin_titel"),
                    Messages.get("notifications.werkstatt_pin_text", String.valueOf(v.fehlversuche)));
        }
        return v;
    }

    public synchronized void sperren() {
        regel.sperren();
    }

    public boolean frei() {
        synchronized (this) {
            return regel.frei(u.mono());
        }
    }

    long freiNochMs() {
        synchronized (this) {
            return regel.freiNochMs(u.mono());
        }
    }

    public long bis() {
        synchronized (this) {
            return regel.bis(u.uhr(), u.mono());
        }
    }

    /** Beenden und zusammenfassen. {@code grund}: zeit, pin, fern. */
    public void beenden(String grund) {
        WerkstattRegel.Bilanz b;
        synchronized (this) {
            b = regel.beenden();
            eingeschaltet = false;
            if (b == null) return;
            sichern();
        }
        BefehlsLog.ereignis("werkstatt", "aus_" + grund, null, null);
        u.zuEnde();
        u.melden(Messages.get("notifications.werkstatt_aus_titel"), zusammenfassung(b));
    }

    /**
     * Warnung am geparkten Auto: Im Werkstattmodus nur zählen.
     *
     * @return true = nicht melden
     */
    public boolean schluckt(String kategorie) {
        if (!aktiv()) return false;
        synchronized (this) {
            regel.zaehle(kategorie, u.uhr());
            sichern();
        }
        logger.info("Werkstattmodus: nur gezählt: " + kategorie);
        return true;
    }

    // ---------------- Text ----------------

    private static String zeit(String muster, long ms) {
        return new SimpleDateFormat(muster, Locale.ROOT).format(new Date(ms));
    }

    static String tagZeit(long ms) {
        return zeit("dd.MM. HH:mm", ms);
    }

    /** Kurz und ohne Ort: je Art Anzahl und letzte Uhrzeit. */
    static String zusammenfassung(WerkstattRegel.Bilanz b) {
        if (b.anzahl.isEmpty()) return Messages.get("notifications.werkstatt_aus_nichts");
        StringBuilder sb = new StringBuilder(Messages.get("notifications.werkstatt_aus_text", tagZeit(b.startUhr)));
        for (Map.Entry<String, Integer> e : b.anzahl.entrySet()) {
            String name = Messages.text("notifications.registry." + e.getKey().replace('.', '_') + ".label", e.getKey());
            sb.append("\n").append(Messages.get("notifications.werkstatt_aus_zeile", name, String.valueOf(e.getValue()),
                    tagZeit(b.zuletzt.get(e.getKey()))));
        }
        return sb.toString();
    }
}
