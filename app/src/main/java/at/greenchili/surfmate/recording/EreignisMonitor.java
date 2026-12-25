package at.greenchili.surfmate.recording;

import at.greenchili.surfmate.logging.DaemonLogger;

import org.json.JSONObject;

import java.io.File;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Laufzeit des Ereignis-Clips im Kamera-Daemon (Logik: {@link EreignisErkenner}, Ablage:
 * {@link EreignisClip}, {@link EreignisAblage}).
 *
 * <ul>
 *   <li>Takt {@link #TAKT_MS}: Tempo aus dem SDK + Fahrstufe → Erkenner. Kostet nichts, solange der
 *       Schalter aus ist (nur alle 5 s die Config lesen).</li>
 *   <li>Sensor: Liefert RoadSense nicht schon Daten, fordert der Monitor beim Fahren den sparsamen
 *       Sensor-Takt (PARK, 25 Hz) an – wie der Wächter geparkt.</li>
 *   <li>Auslösung → {@link ManualClipService#requestEreignisClip} (20 s davor, 20 s danach). Ist der
 *       Ring gerade belegt (Replay läuft), wird bis {@link #NACHHER_WARTEN_S} s nachgefasst, mit
 *       verschobenem Fenster, damit der Zeitpunkt gleich bleibt.</li>
 *   <li>Danach: kurze Meldung „Ereignis gesichert“ am Display (ohne Ton, ohne Licht, verschwindet von selbst).
 *       0.1.43.19: keine Frage „Behalten?“ mehr (nach einem Unfall kann niemand tippen); der Clip bleibt 30 Tage,
 *       länger nur mit „Behalten“ in der Clip-Liste.</li>
 *   <li>0.1.43.28 (03.12.): Unfall-Clips sofort an den eigenen Telegram-Chat ({@link UnfallVersand},
 *       Schalter {@code recording.unfallTelegram}, Standard an): beim Erkennen gleich eine Meldung mit Ort und
 *       Zeit, nach dem Sichern das Video (Kernstück um den Auslöser zuerst). Ist der Schalter aus, bleibt es beim
 *       optionalen Text ohne Ort ({@code recording.ereignisTelegram}).</li>
 * </ul>
 * „Nur Wächter“ (0.1.43.51, {@link NurWaechter}): kein Ring, also kein Clip; mit {@code recording.unfallTelegram}
 * bleibt die Erkennung an und schickt nur die Sofort-Nachricht.
 *
 * Am Auto wird nichts geschaltet; es entsteht nur eine Videodatei im eigenen Ordner.
 */
public final class EreignisMonitor {

    private static final DaemonLogger logger = DaemonLogger.getInstance("EreignisClip");
    static final long TAKT_MS = 250L;
    static final long CONFIG_MS = 5_000L;
    static final long SENSOR_NEUSTART_MS = 30_000L;
    static final int NACHHER_WARTEN_S = 15;
    public static final String ACTION_GESICHERT = "at.greenchili.surfmate.action.EREIGNIS_GESICHERT";
    public static final String AKTIVITAET = "at.greenchili.surfmate/.ui.EreignisFrageActivity";

    private static volatile EreignisMonitor instance;

    private final EreignisErkenner erkenner = new EreignisErkenner(ZweiSensoren.geraet());
    private ScheduledExecutorService exec;
    /** Clips werden gesichert (Schalter an und nicht „Nur Wächter“). */
    private volatile boolean aktiv;
    /** Erkennung läuft: {@link #aktiv} oder „Nur Wächter“ mit Sofort-Nachricht. */
    private volatile boolean erkennt;
    private boolean schalter;
    private long configGelesen = Long.MIN_VALUE / 2;
    private long sensorBefehl;
    private boolean sensorVonUns;
    private boolean warFahrend;
    private boolean warAccAn;
    private volatile boolean sichertGerade;
    private int abweisungenGeloggt;

    private EreignisMonitor() {}

    /** 0.1.31: gerade wird ein Ereignis gesichert (der Update-Hinweis wartet dann). */
    public static boolean sichertGerade() {
        EreignisMonitor m = instance;
        return m != null && m.sichertGerade;
    }

    public static synchronized void start() {
        if (instance != null) return;
        EreignisMonitor m = new EreignisMonitor();
        m.exec = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "EreignisMonitor");
            t.setDaemon(true);
            return t;
        });
        m.exec.scheduleWithFixedDelay(() -> {
            try {
                m.takt();
            } catch (Throwable t) {
                logger.warn("takt: " + t.getMessage());
            }
        }, 2_000L, TAKT_MS, TimeUnit.MILLISECONDS);
        instance = m;
    }

    /** Braucht der Ereignis-Clip gerade den Sensor? (für den Wächter, bevor er ihn abschaltet) */
    public static boolean brauchtSensor() {
        EreignisMonitor m = instance;
        return m != null && m.erkennt && m.warFahrend;
    }

    /** Für /status. */
    public static void putStatus(java.util.Map<String, Object> status) {
        EreignisMonitor m = instance;
        status.put("ereignisClipAktiv", m != null && m.aktiv);
    }

    private void takt() {
        long jetzt = System.currentTimeMillis();
        at.greenchili.surfmate.recording.RecordingModeManager rmm =
                at.greenchili.surfmate.daemon.CameraDaemon.getRecordingModeManager();
        if (jetzt - configGelesen >= CONFIG_MS) {
            configGelesen = jetzt;
            boolean neu = EreignisClip.aktiv();
            if (neu != schalter) {
                schalter = neu;
                logger.info("Ereignis-Clip " + (neu ? "an" : "aus"));
                schalterGeaendert();
            }
            if (rmm != null) rmm.nurWaechterAbgleichen();
            NurWaechter.Ereignis e = NurWaechter.ereignis(neu, rmm != null && rmm.isNurWaechter(), UnfallTelegram.an());
            aktiv = e == NurWaechter.Ereignis.CLIP;
            erkennt = e != NurWaechter.Ereignis.AUS;
        }

        boolean accAn = rmm != null && rmm.isAccOn();
        boolean fahrend = rmm != null && accAn
                && RecordingModeManager.isDrivingGear(rmm.getCurrentGear());

        // 0.1.43.20: kein Fenster „Behalten?“ mehr; offene Fragen älterer Versionen beim Aussteigen bzw. nächsten
        // Start still übernehmen (dauerhaft behalten).
        if ((warFahrend && !fahrend && accAn) || (!warAccAn && accAn && !fahrend)) offeneUebernehmen();
        warAccAn = accAn;

        if (!erkennt) {
            if (warFahrend) erkenner.tempo(jetzt, Double.NaN, false);
            warFahrend = false;
            sensorFreigeben();
            return;
        }
        warFahrend = fahrend;
        double kmh = Double.NaN;
        if (fahrend) {
            try {
                kmh = at.greenchili.surfmate.byd.BydDataCollector.getInstance().readSpeedNowKmh();
            } catch (Throwable ignored) {
            }
        }
        EreignisErkenner.Grund g = erkenner.tempo(jetzt, kmh, fahrend);
        if (g != null) ausloesen(g);

        if (fahrend) sensorAnfordern(jetzt);
        else sensorFreigeben();
    }

    /** Schalter umgelegt: Ringgröße und Nur-Ring-Betrieb neu bestimmen. */
    private void schalterGeaendert() {
        try {
            ManualClipService.getInstance().reapplyLiveRetention();
        } catch (Throwable ignored) {
        }
        try {
            RecordingModeManager rmm = at.greenchili.surfmate.daemon.CameraDaemon.getRecordingModeManager();
            if (rmm != null) rmm.ereignisSchalterGeaendert();
        } catch (Throwable t) {
            logger.warn("Nur-Ring-Betrieb nicht umgestellt: " + t.getMessage());
        }
    }

    // ---------------------------------------------------------------- Sensor

    private void sensorAnfordern(long jetzt) {
        if (roadSenseLaeuft()) return;   // RoadSense liefert schon (und setzt seine Rate selbst)
        if (jetzt - sensorBefehl < SENSOR_NEUSTART_MS) return;
        sensorBefehl = jetzt;
        sensorVonUns = true;
        try {
            at.greenchili.surfmate.roadsense.sidecar.RoadSenseImuSidecarService.Companion.start(
                    // 0.1.43.20: FAHRT = 25 Hz wie PARK, dazu beide Kreisel und der zweite Chip
                    at.greenchili.surfmate.roadsense.sidecar.RoadSenseImuSidecarService.ImuRate.FAHRT);
        } catch (Throwable ignored) {
        }
    }

    private void sensorFreigeben() {
        if (!sensorVonUns) return;
        sensorVonUns = false;
        sensorBefehl = 0;
        if (roadSenseLaeuft() || at.greenchili.surfmate.surveillance.ShockMonitor.istAktiv()) return;
        try {
            at.greenchili.surfmate.roadsense.sidecar.RoadSenseImuSidecarService.Companion.stop();
        } catch (Throwable ignored) {
        }
    }

    private static boolean roadSenseLaeuft() {
        try {
            at.greenchili.surfmate.roadsense.RoadSenseController rs =
                    at.greenchili.surfmate.daemon.CameraDaemon.getRoadSense();
            return rs != null && rs.isStarted();
        } catch (Throwable t) {
            return false;
        }
    }

    /** IMU_BATCH vom Sidecar (IPC-Lesethread). Kostet nichts, solange nicht aktiv. */
    public static void onImuBatch(JSONObject frame) {
        EreignisMonitor m = instance;
        if (m == null || !m.erkennt || !m.warFahrend || frame == null) return;
        at.greenchili.surfmate.roadsense.detect.ImuFrameCodec.Decoded d;
        try {
            d = at.greenchili.surfmate.roadsense.detect.ImuFrameCodec.INSTANCE.decode(frame);
        } catch (Throwable t) {
            return;
        }
        if (d == null) return;
        EreignisErkenner.Grund g = null;
        // 0.1.43.20: zweiter Chip zuerst (Plausibilität), dann Hauptkreisel, dann Hauptbeschleunigung.
        m.erkenner.gleicherChip(d.getGleicherChip());
        m.erkenner.messbereich(d.getBereich1());
        for (at.greenchili.surfmate.roadsense.detect.ImuAccelSample s : d.getAccel2()) {
            EreignisErkenner.Grund x = m.erkenner.imu2(s.getTMs(), s.getAx(), s.getAy(), s.getAz());
            if (x != null && g == null) g = x;
        }
        for (at.greenchili.surfmate.roadsense.detect.ImuGyroSample s : d.getGyro2()) {
            EreignisErkenner.Grund x = m.erkenner.gyro2(s.getTMs(), s.getGx(), s.getGy(), s.getGz());
            if (x != null && g == null) g = x;
        }
        for (at.greenchili.surfmate.roadsense.detect.ImuGyroSample s : d.getGyro()) {
            EreignisErkenner.Grund x = m.erkenner.gyro(s.getTMs(), s.getGx(), s.getGy(), s.getGz());
            if (x != null && g == null) g = x;
        }
        for (at.greenchili.surfmate.roadsense.detect.ImuAccelSample s : d.getAccel()) {
            EreignisErkenner.Grund x = m.erkenner.imu(s.getTMs(), s.getAx(), s.getAy(), s.getAz());
            if (x != null && g == null) g = x;
        }
        int abw = m.erkenner.abweisungen();
        if (abw != m.abweisungenGeloggt) {
            m.abweisungenGeloggt = abw;
            logger.info("Ereignis verworfen: " + m.erkenner.letzteAbweisung());   // mit Werten beider Chips
        }
        if (g != null) m.ausloesen(g);
    }

    // ---------------------------------------------------------------- Sichern

    private void ausloesen(EreignisErkenner.Grund g) {
        if (!erkennt) return;
        final boolean mitClip = aktiv;
        if (sichertGerade) {
            logger.info("Ereignis erkannt (" + g + "), Sicherung läuft schon");
            return;
        }
        sichertGerade = true;
        final long ereignisMs = System.currentTimeMillis();
        // 0.1.36: Auslöser jetzt festhalten (Werte, Schwellen, Gang, Tempo), geschrieben wird er neben den Clip.
        final org.json.JSONObject ausloeser = ausloeserInfo(g, erkenner.letzteDetails(), ereignisMs,
                erkenner.letzteKmh());
        logger.info(String.format(java.util.Locale.ROOT, "Ereignis erkannt: %s – %s (Tempo %.0f km/h%s)",
                g, mitClip ? "sichere Clip" : "Nur Wächter, kein Clip", erkenner.letzteKmh(),
                g == EreignisErkenner.Grund.STOSS
                        ? String.format(java.util.Locale.ROOT, ", Stoß %.1f m/s²", erkenner.letzteSpitze()) : ""));
        EreignisErkenner.Details det = erkenner.letzteDetails();
        if (det != null) logger.info("Auslöser: " + det.regel + " (" + det.quelle + ")");
        final double kmhJetzt = erkenner.letzteKmh();
        Thread t = new Thread(() -> {
            try {
                // 0.1.43.28: sofort, noch vor dem Sichern – kommt auch an, wenn die Einheit danach ausfällt.
                // Hier auf dem eigenen Thread, nicht auf dem Sensor-/IPC-Lesethread (Config lesen, GPS).
                UnfallVersand.vorab(g.name(), ereignisMs, kmhJetzt, mitClip);
                if (mitClip) sichern(g, ereignisMs, ausloeser);
            } finally {
                sichertGerade = false;
            }
        }, "EreignisSichern");
        t.setDaemon(true);
        t.start();
    }

    /** Fenster je Versuch: erst 20/20, bei zu kleinem Ring kürzer (erste Fahrt nach dem Einschalten). */
    static int[][] fenster(int verzugS) {
        int vorher = EreignisClip.VORHER_S + verzugS;
        int nachher = Math.max(0, EreignisClip.NACHHER_S - verzugS);
        return new int[][] {
                {Math.min(vorher, ManualClipWindow.MAX_SECONDS - nachher), nachher},
                {Math.min(10 + verzugS, 30), Math.max(0, 10 - verzugS)},
                {Math.min(3 + verzugS, 10), Math.max(0, 2 - verzugS)},
        };
    }

    /** Auslöser-Eintrag ohne Ort (Gang aus dem Aufnahme-Modus, Tempo aus dem Erkenner). */
    static org.json.JSONObject ausloeserInfo(EreignisErkenner.Grund g, EreignisErkenner.Details d, long ereignisMs,
                                             double kmh) {
        String gang = null;
        try {
            RecordingModeManager rmm = at.greenchili.surfmate.daemon.CameraDaemon.getRecordingModeManager();
            if (rmm != null) gang = RecordingModeManager.gearToString(rmm.getCurrentGear());
        } catch (Throwable ignored) {
        }
        return ausloeserInfo(g, d, ereignisMs, kmh, gang);
    }

    static org.json.JSONObject ausloeserInfo(EreignisErkenner.Grund g, EreignisErkenner.Details d, long ereignisMs,
                                             double kmh, String gang) {
        String art = g == EreignisErkenner.Grund.STOSS ? AusloeserInfo.STOSS
                : g == EreignisErkenner.Grund.SCHLEUDERN ? AusloeserInfo.SCHLEUDERN
                : g == EreignisErkenner.Grund.UEBERSCHLAG ? AusloeserInfo.UEBERSCHLAG : AusloeserInfo.BREMSEN;
        org.json.JSONObject o = AusloeserInfo.neu(ereignisMs, art,
                d != null ? d.quelle : AusloeserInfo.QUELLE_UNBEKANNT, d != null ? d.regel : null);
        if (d != null) {
            for (java.util.Map.Entry<String, Double> e : d.werte.entrySet()) AusloeserInfo.wert(o, e.getKey(), e.getValue());
            for (java.util.Map.Entry<String, Double> e : d.schwellen.entrySet()) {
                AusloeserInfo.schwelle(o, e.getKey(), e.getValue());
            }
        }
        return AusloeserInfo.fahrt(o, gang, kmh);
    }

    private void sichern(EreignisErkenner.Grund g, long ereignisMs, org.json.JSONObject ausloeser) {
        ManualClipService mcs = ManualClipService.getInstance();
        final Object warten = new Object();
        final File[] ergebnis = new File[1];
        final boolean[] fertig = new boolean[1];
        ManualClipService.EreignisFertig rueckmeldung = datei -> {
            synchronized (warten) {
                ergebnis[0] = datei;
                fertig[0] = true;
                warten.notifyAll();
            }
        };
        boolean angenommen = false;
        int nachherS = EreignisClip.NACHHER_S;
        while (!angenommen) {
            int verzug = (int) ((System.currentTimeMillis() - ereignisMs) / 1000L);
            if (verzug > NACHHER_WARTEN_S) break;
            ManualClipService.Status letzter = null;
            for (int[] f : fenster(verzug)) {
                if (f[0] + f[1] < 1) continue;
                ManualClipService.RequestResult r = mcs.requestEreignisClip(f[0], f[1], rueckmeldung);
                letzter = r.status;
                if (r.isAccepted()) {
                    angenommen = true;
                    nachherS = f[1];
                    logger.info("Ereignis-Clip angenommen: " + f[0] + " s davor, " + f[1] + " s danach");
                    break;
                }
                if (r.status != ManualClipService.Status.RESTART_REQUIRED) break;
            }
            if (angenommen) break;
            if (letzter == ManualClipService.Status.PIPELINE_NOT_READY
                    && System.currentTimeMillis() - ereignisMs > 3_000L) break;
            try {
                Thread.sleep(1_000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        if (!angenommen) {
            logger.warn("Ereignis-Clip nicht gesichert (Kamera nicht bereit oder belegt)");
            return;
        }
        File datei;
        synchronized (warten) {
            long bis = System.currentTimeMillis() + 120_000L;
            while (!fertig[0] && System.currentTimeMillis() < bis) {
                try {
                    warten.wait(1_000L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
            datei = ergebnis[0];
        }
        if (datei == null) return;
        gesichert(g, datei, ereignisMs, ausloeser, nachherS);
    }

    private void gesichert(EreignisErkenner.Grund g, File datei, long ereignisMs, org.json.JSONObject ausloeser,
                           int nachherS) {
        logger.info("Ereignis gesichert (" + g + "): " + datei.getName());
        if (!AusloeserInfo.schreibe(datei, ausloeser)) logger.warn("Auslöser-Datei nicht geschrieben: " + datei.getName());
        else logger.info("Auslöser: " + AusloeserInfo.lies(datei));
        // 0.1.43.19: gesichert ohne Rückfrage und ohne Tippen; bleibt 30 Tage, als neuester nie von der Obergrenze
        // getroffen. Behalten über 30 Tage nur von Hand in der Clip-Liste.
        logger.info("Ereignis-Clip gesichert (ohne Rückfrage, " + EreignisClip.LOESCHEN_TAGE + " Tage): " + datei.getName());
        EreignisAblage.pflege();
        meldungAmDisplay(ereignisMs);
        if (UnfallTelegram.an()) {
            // 0.1.43.28 (03.12.): das Video an den eigenen Telegram-Chat; die Meldung mit Ort ging schon
            // beim Erkennen raus, deshalb hier kein zweiter Text.
            UnfallVersand.video(g.name(), datei, ereignisMs, nachherS);
        } else {
            try {
                // 0.1.28 P1: eigene Kategorie „Ereignisse“ (vorher CRITICAL → mit „Alarme aus“ verschwunden).
                // Schalter prüft TelegramNotifier frisch; nur Text, ohne Video und ohne Ort (Rechtslage Nr. 8).
                at.greenchili.surfmate.telegram.TelegramNotifier.sendMessage(
                        EreignisMeldung.telegramText(ereignisMs), EreignisMeldung.TELEGRAM_KATEGORIE);
            } catch (Throwable t) {
                logger.debug("Telegram-Text nicht gesendet: " + t.getMessage());
            }
        }
        try {
            // Handy-Push (Kategorie ereignis.gesichert, je Gerät abschaltbar). TelegramSink lässt sie aus.
            at.greenchili.surfmate.notifications.NotificationBus.get().publish(
                    EreignisMeldung.pushEreignis(ereignisMs));
        } catch (Throwable t) {
            logger.debug("Push nicht gesendet: " + t.getMessage());
        }
    }

    /** Kurze Meldung über die App (Toast: ohne Ton, ohne Licht). */
    private static void meldungAmDisplay(long ereignisMs) {
        amAufruf(new String[] {"am", "broadcast", "-a", ACTION_GESICHERT, "-p", "at.greenchili.surfmate",
                "--el", "zeit", String.valueOf(ereignisMs)});
    }

    /** 0.1.43.19: offene „Behalten?“-Fragen älterer Versionen ohne Fenster übernehmen (Clip bleibt 30 Tage). */
    private static void offeneUebernehmen() {
        try {
            if (EreignisClip.offen(at.greenchili.surfmate.config.UnifiedConfigManager.loadConfig()).length() == 0) {
                return;
            }
        } catch (Throwable t) {
            return;
        }
        EreignisAblage.pflege();
    }

    private static void amAufruf(String[] cmd) {
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            final java.io.InputStream is = p.getInputStream();
            Thread drain = new Thread(() -> {
                byte[] buf = new byte[256];
                try { while (is.read(buf) != -1) { /* verwerfen */ } } catch (Throwable ignored) {}
            }, "ereignis-am");
            drain.setDaemon(true);
            drain.start();
        } catch (Throwable t) {
            logger.debug("am-Aufruf fehlgeschlagen: " + t.getMessage());
        }
    }
}
