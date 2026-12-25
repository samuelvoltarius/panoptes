package at.greenchili.surfmate.surveillance;

import at.greenchili.surfmate.ble.HandyBluetooth;
import at.greenchili.surfmate.byd.BydDataCollector;
import at.greenchili.surfmate.byd.BydVehicleData;
import at.greenchili.surfmate.config.UnifiedConfigManager;
import at.greenchili.surfmate.logging.DaemonLogger;
import at.greenchili.surfmate.monitor.GearMonitor;
import at.greenchili.surfmate.notifications.NotificationBus;
import at.greenchili.surfmate.notifications.NotificationEvent;
import at.greenchili.surfmate.server.Messages;
import at.greenchili.surfmate.telegram.TelegramNotifier;

import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 0.1.43.51 Warnungen rund ums geparkte Auto (Kamera-Daemon): aufgesperrt ({@link Aufgesperrt}), offen gelassen
 * ({@link OffenGelassen}), Fahrt ohne bekanntes Handy ({@link Fremdfahrt}). Hängt nur an vorhandenen Ereignissen
 * (Zündung, Schlosswert des Wächters), hält das Auto nicht wach und löst nie etwas am Auto aus. Meldungen tragen die
 * Uhrzeit, nie einen Ort. Schalter: {@link WarnungenKonfig}.
 */
public final class Warnungen {

    static final String KAT_AUFGESPERRT = "vehicle.security.unlocked";
    static final String KAT_OFFEN = "vehicle.security.left_open";
    static final String KAT_FREMDFAHRT = "vehicle.security.foreign_drive";

    private static final DaemonLogger logger = DaemonLogger.getInstance("Warnungen");
    private static final Object LOCK = new Object();
    private static final Aufgesperrt AUFGESPERRT = new Aufgesperrt();
    private static ScheduledExecutorService exec;
    /** Zählt jeden Zündungswechsel; ein geplanter Lauf mit alter Nummer tut nichts mehr. */
    private static volatile long halt;
    private static volatile boolean anGesehen;

    private Warnungen() {}

    public static boolean istWarnung(String kategorie) {
        return KAT_AUFGESPERRT.equals(kategorie) || KAT_OFFEN.equals(kategorie) || KAT_FREMDFAHRT.equals(kategorie);
    }

    static String uhrzeit(long ms) {
        return new SimpleDateFormat("HH:mm", Locale.ROOT).format(new Date(ms));
    }

    private static void planen(Runnable r, long ms) {
        synchronized (LOCK) {
            if (exec == null) {
                exec = Executors.newSingleThreadScheduledExecutor(x -> {
                    Thread t = new Thread(x, "Warnungen");
                    t.setDaemon(true);
                    return t;
                });
            }
            exec.schedule(() -> {
                try {
                    r.run();
                } catch (Throwable t) {
                    logger.warn("Fehler: " + t.getClass().getSimpleName());
                }
            }, ms, TimeUnit.MILLISECONDS);
        }
    }

    // ---------------- Zündung ----------------

    /** Zündung aus. Nach einem Daemon-Start (kein „an“ in diesem Prozess) wird nicht nach Offenem gesehen. */
    public static void beiAccAus(long jetzt) {
        final long nr = ++halt;
        AUFGESPERRT.neuerHalt();
        if (!anGesehen) return;
        planen(() -> offenPruefen(nr, jetzt, 0), OffenGelassen.WARTE_MS);
    }

    public static void beiAccAn(long jetzt) {
        final long nr = ++halt;
        anGesehen = true;
        AUFGESPERRT.neuerHalt();
        final Fremdfahrt f = new Fremdfahrt(android.os.SystemClock.elapsedRealtime());
        planen(() -> fremdfahrtTakt(nr, jetzt, f), Fremdfahrt.WARTE_MS);
    }

    // ---------------- aufgesperrt ----------------

    /** Eindeutiger Schlosswert, zählt nur bei Zündung aus; {@code quelle} „cloud…“ = BYD-Cloud, sonst das Auto selbst. */
    public static void schloss(boolean gesperrt, String quelle) {
        if (at.greenchili.surfmate.monitor.AccMonitor.isAccOn()) return;
        boolean vomAuto = quelle == null || !quelle.startsWith("cloud");
        if (!AUFGESPERRT.wert(gesperrt, vomAuto, android.os.SystemClock.elapsedRealtime())) return;
        final long jetzt = System.currentTimeMillis();
        planen(() -> {
            if (!WarnungenKonfig.an(WarnungenKonfig.AUFGESPERRT)) return;
            melden(KAT_AUFGESPERRT, Messages.get("notifications.aufgesperrt_titel"),
                    Messages.get("notifications.aufgesperrt_text", uhrzeit(jetzt)), "aufgesperrt");
        }, 0);
    }

    // ---------------- offen gelassen ----------------

    private static void offenPruefen(long nr, long ausMs, int vertagt) {
        if (nr != halt || !WarnungenKonfig.an(WarnungenKonfig.OFFEN_GELASSEN)) return;
        // Beim Campen oder mit Tier im Auto ist „offen“ gewollt.
        if (at.greenchili.surfmate.camping.Camping.aktiv() || at.greenchili.surfmate.camping.Tiermodus.aktiv()) return;
        BydDataCollector c = BydDataCollector.getInstance();
        if (c == null || !c.isInitialized()) return;
        if (OffenGelassen.vertagen(c.readDriverOccupancyNow(), vertagt)) {
            planen(() -> offenPruefen(nr, ausMs, vertagt + 1), OffenGelassen.WARTE_MS);
            return;
        }
        final List<String> erste = lesen(c);
        if (erste.isEmpty()) return;
        planen(() -> {
            if (nr != halt) return;
            List<String> offen = OffenGelassen.beide(erste, lesen(c));
            if (offen.isEmpty()) return;
            StringBuilder sb = new StringBuilder();
            for (String s : offen) {
                if (sb.length() > 0) sb.append(", ");
                sb.append(Messages.get("notifications." + s));
            }
            melden(KAT_OFFEN, Messages.get("notifications.offen_titel"),
                    Messages.get("notifications.offen_text", uhrzeit(ausMs), sb.toString()), "offen-gelassen");
        }, OffenGelassen.BESTAETIGEN_MS);
    }

    /** Frisch am Auto lesen; ohne Cloud-Abruf. Fehler = unbekannt = nicht offen. */
    private static List<String> lesen(BydDataCollector c) {
        Boolean schloss = null;
        int[] tueren = null;
        int[] fenster = new int[4];
        try {
            BydVehicleData v = c.getData();
            if (v != null) {
                int o = at.greenchili.surfmate.server.VehicleControlApiHandler.sperrStand(v, false).optInt("overall", -1);
                schloss = o == 1 ? Boolean.TRUE : o == 2 ? Boolean.FALSE : null;
            }
        } catch (Throwable t) {
            logger.debug("Schloss nicht lesbar");
        }
        try {
            tueren = c.readAllDoorOpenStates();
        } catch (Throwable t) {
            logger.debug("Türen nicht lesbar");
        }
        for (int i = 0; i < 4; i++) {
            try {
                fenster[i] = c.readWindowOpenState(i + 1);
            } catch (Throwable t) {
                fenster[i] = -1;
            }
        }
        return OffenGelassen.offen(schloss, tueren, fenster);
    }

    // ---------------- Fremdfahrt ----------------

    private static void fremdfahrtTakt(long nr, long anMs, Fremdfahrt f) {
        if (nr != halt || !WarnungenKonfig.an(WarnungenKonfig.FREMDFAHRT)) return;
        Set<String> bekannt = WarnungenKonfig.handys().keySet();
        if (bekannt.isEmpty()) return;
        int gang = GearMonitor.gangFrisch();
        boolean faehrt = gang != BydVehicleData.UNAVAILABLE && gang != GearMonitor.GEAR_P;
        long jetzt = android.os.SystemClock.elapsedRealtime();
        Fremdfahrt.Schritt s = f.takt(jetzt, faehrt);
        if (s == Fremdfahrt.Schritt.ENDE) return;
        if (s == Fremdfahrt.Schritt.FRAGEN) {
            // „kürzlich da“ ab zwei Minuten vor Zündung an: kabelloses CarPlay/Android Auto trennt Bluetooth wieder.
            long seitMs = System.currentTimeMillis() - anMs + 120_000L;
            Boolean da = HandyBluetooth.dabei(HandyBluetooth.fragen(seitMs, false), bekannt);
            Fremdfahrt.Handy h = da == null ? Fremdfahrt.Handy.UNKLAR : da ? Fremdfahrt.Handy.DA : Fremdfahrt.Handy.NICHT_DA;
            boolean melden = f.antwort(h);
            logger.info("Fremdfahrt: Handy " + h + (melden ? " -> melden" : ""));
            if (nr != halt) return;
            if (melden) {
                JSONObject root = UnifiedConfigManager.forceReload();   // „Das bin ich“ schreibt der Telegram-Dienst
                if (WarnungenKonfig.ruhe(root, System.currentTimeMillis(), Fremdfahrt.RUHE_MS)) {
                    logger.info("Fremdfahrt: vom Besitzer bestätigt, keine Meldung");
                    return;
                }
                melden(KAT_FREMDFAHRT, Messages.get("notifications.fremdfahrt_titel"),
                        Messages.get("notifications.fremdfahrt_text", uhrzeit(anMs)), "fremdfahrt");
                return;
            }
            if (f.fertig()) return;
        }
        planen(() -> fremdfahrtTakt(nr, anMs, f), Fremdfahrt.TAKT_MS);
    }

    // ---------------- melden ----------------

    private static void melden(String kategorie, String titel, String text, String tag) {
        NotificationBus.get().publish(new NotificationEvent(kategorie, NotificationEvent.Severity.WARN,
                titel, text, tag, null, null));
        if (KAT_FREMDFAHRT.equals(kategorie)) {
            TelegramNotifier.notifyFremdfahrt(titel, text);
        } else {
            TelegramNotifier.sendMessage((KAT_OFFEN.equals(kategorie) ? "🚪 *" : "🔓 *") + titel + "*\n" + text,
                    "SICHERHEIT");
        }
        logger.info("gemeldet: " + kategorie);
    }
}
