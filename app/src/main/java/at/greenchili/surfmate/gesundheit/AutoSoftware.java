package at.greenchili.surfmate.gesundheit;

import at.greenchili.surfmate.logging.DaemonLogger;
import at.greenchili.surfmate.monitor.AccMonitor;
import at.greenchili.surfmate.pflege.ServiceRestLeser;
import at.greenchili.surfmate.server.Messages;
import at.greenchili.surfmate.util.SystemWert;

import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 0.1.43.59: Hat BYD die Auto-Software geändert? Die Version ({@value #EIGENSCHAFT}) wird gelesen und gemerkt; beim
 * allerersten Mal nur gemerkt. Bei einem Wechsel genau eine Meldung über den Weg der Update-Meldungen (Telegram UPDATE, Push
 * {@code system.updates}, beide mit Schalter), dazu laufen die vorhandene Rechte-Selbstheilung und der vorhandene
 * Gesundheitswächter (Kamerabilder) sofort einmal. Unlesbar = nichts tun. Am Auto wird nichts verstellt.
 *
 * <p>Die Version kann sich nur mit einem Neustart ändern, darum reicht eine gelungene Lesung je Kern-Start. Derselbe Takt
 * liest selten den Service-Rest ({@link ServiceRestLeser}).
 */
public final class AutoSoftware {

    private static final DaemonLogger logger = DaemonLogger.getInstance("AutoSoftware");
    public static final String EIGENSCHAFT = "apps.setting.product.outswver";
    static final String DATEI = ".auto-software";
    private static final long ERSTER_S = 6 * 60, TAKT_S = 5 * 60;   // nach der ersten Rechte-Prüfung (5 min)

    /** Wege nach außen; im Test ersetzt. */
    interface Wege {
        String version();
        void melden(String alt, String neu);
        void pruefen();
    }

    static final Wege ANDROID = new Wege() {
        @Override public String version() {
            return SystemWert.lies(EIGENSCHAFT);
        }

        @Override public void melden(String alt, String neu) {
            String titel = Messages.text("update_klein.auto_software_titel", "Car software changed");
            // „_“ wäre in Telegram ein Formatzeichen
            String text = Messages.text("update_klein.auto_software_text",
                    "BYD has changed the car software: {0} → {1}. Panoptes is now checking its permissions and the cameras.",
                    alt.replace('_', '-'), neu.replace('_', '-'));
            at.greenchili.surfmate.telegram.TelegramNotifier.sendMessage(text, "UPDATE");
            try {
                at.greenchili.surfmate.notifications.NotificationBus.get().publish(
                        new at.greenchili.surfmate.notifications.NotificationEvent("system.updates",
                                at.greenchili.surfmate.notifications.NotificationEvent.Severity.INFO, titel, text,
                                "auto-software", "/local/system.html",
                                new JSONObject().put("art", "auto_software").put("version", neu)));
            } catch (Throwable t) {
                logger.warn("Push: " + t.getMessage());
            }
        }

        @Override public void pruefen() {
            RechteHeilungsDienst.anstossen();
            GesundheitsDienst.anstossen();
        }
    };

    private static volatile AutoSoftware instance;

    private final File basis;
    private final Wege wege;
    private boolean erledigt;

    AutoSoftware(File basis, Wege wege) {
        this.basis = basis;
        this.wege = wege;
    }

    public static synchronized void start() {
        if (instance != null) return;
        AutoSoftware d = new AutoSoftware(new File(at.greenchili.surfmate.util.DaemonStorage.rebase(
                "/data/user_de/0/com.android.shell/surfmate")), ANDROID);
        ScheduledExecutorService exec = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "AutoSoftware");
            t.setDaemon(true);
            return t;
        });
        exec.scheduleWithFixedDelay(() -> {
            try {
                d.takt();
            } catch (Throwable t) {
                logger.warn("Auto-Software: " + t.getMessage());
            }
            try {
                ServiceRestLeser.echt().takt(System.currentTimeMillis(),
                        AccMonitor.isAccStateAuthoritative() && AccMonitor.isAccOn());
            } catch (Throwable t) {
                logger.warn("Service-Rest: " + t.getMessage());
            }
        }, ERSTER_S, TAKT_S, TimeUnit.SECONDS);
        instance = d;
    }

    /** Brauchbare Versionsangabe (Ziffern dabei, nur harmlose Zeichen) oder null. */
    static String gueltig(String roh) {
        String s = roh == null ? "" : roh.trim();
        return s.matches("[0-9A-Za-z._-]{3,64}") && s.matches(".*\\d.*") ? s : null;
    }

    void takt() {
        if (erledigt) return;
        String neu = gueltig(wege.version());
        if (neu == null) return;   // nicht lesbar: nichts tun, später wieder versuchen
        String alt = gemerkt();
        if (neu.equals(alt)) {
            erledigt = true;
            return;
        }
        // erst merken, dann melden: lieber eine Meldung zu wenig als nach jedem Neustart dieselbe
        if (!merken(neu)) return;
        erledigt = true;
        if (alt == null) {
            logger.info("Auto-Software gemerkt: " + neu);
            return;
        }
        logger.warn("Auto-Software geändert: " + alt + " → " + neu);
        try {
            wege.melden(alt, neu);
        } catch (Throwable t) {
            logger.warn("Meldung: " + t.getMessage());
        }
        wege.pruefen();
    }

    private String gemerkt() {
        try {
            File f = new File(basis, DATEI);
            return f.isFile() ? gueltig(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8)) : null;
        } catch (Exception e) {
            return null;
        }
    }

    private boolean merken(String version) {
        try {
            File tmp = new File(basis, DATEI + ".neu");
            Files.write(tmp.toPath(), version.getBytes(StandardCharsets.UTF_8));
            Files.move(tmp.toPath(), new File(basis, DATEI).toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            return true;
        } catch (Exception e) {
            logger.warn("nicht gemerkt: " + e.getMessage());
            return false;
        }
    }
}
