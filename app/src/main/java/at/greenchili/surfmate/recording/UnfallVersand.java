package at.greenchili.surfmate.recording;

import at.greenchili.surfmate.logging.DaemonLogger;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * 0.1.43.28 (03.12.2026): Laufzeit für „Unfall-Clips sofort an Telegram“ im Kamera-Daemon.
 * Planung und Texte: {@link UnfallTelegram} (rein, getestet). Schnitt: {@link ClipSchnitt}. Versand:
 * {@code TelegramNotifier.sendUnfallText / sendUnfallVideo} (Critical-Lane, Spool, Nachholen im Dienst).
 */
public final class UnfallVersand {

    private static final DaemonLogger logger = DaemonLogger.getInstance("EreignisClip");

    private UnfallVersand() {}

    /** Gleich beim Erkennen: kurze Meldung mit Art, Zeit, Ort und Tempo, „Video folgt“ (bzw. ohne Video bei „Nur Wächter“). */
    public static void vorab(String grund, long ereignisMs, double kmh, boolean videoFolgt) {
        try {
            if (!UnfallTelegram.an()) return;
            at.greenchili.surfmate.geo.GeoSnapshot geo = at.greenchili.surfmate.geo.GeoSnapshot.capture(0L);
            double lat = geo != null && geo.hasFix() ? geo.lat : Double.NaN;
            double lng = geo != null && geo.hasFix() ? geo.lng : Double.NaN;
            String text = UnfallTelegram.vorabText(grund, ereignisMs, lat, lng, kmh, videoFolgt);
            at.greenchili.surfmate.telegram.TelegramNotifier.sendUnfallText(text, ereignisMs);
            logger.info("Unfall-Meldung an Telegram übergeben (" + grund + (Double.isNaN(lat) ? ", ohne GPS" : "") + ")");
        } catch (Throwable t) {
            logger.warn("Unfall-Meldung nicht übergeben: " + t.getMessage());
        }
    }

    /**
     * Nach dem Sichern: Video planen (bei Bedarf in Teile schneiden, Kernstück zuerst) und als ein Befehl an den
     * Telegram-Dienst. Läuft auf einem eigenen Thread; das Schneiden blockiert nichts anderes.
     */
    public static void video(final String grund, final File clip, final long ereignisMs, final int nachherS) {
        if (clip == null) return;
        Thread t = new Thread(() -> {
            try {
                if (!UnfallTelegram.an()) return;
                senden(grund, clip, ereignisMs, nachherS);
            } catch (Throwable e) {
                logger.warn("Unfall-Video nicht übergeben: " + e.getMessage());
            }
        }, "UnfallVideo");
        t.setDaemon(true);
        t.start();
    }

    private static void senden(String grund, File clip, long ereignisMs, int nachherS) throws Exception {
        long groesse = clip.length();
        long dauer = ClipSchnitt.dauerUs(clip);
        long ausloeser = UnfallTelegram.ausloeserImClipUs(dauer, nachherS);
        List<UnfallTelegram.Stueck> plan = UnfallTelegram.plane(dauer, ausloeser, groesse, UnfallTelegram.ZIEL_BYTES);
        List<String[]> teile = new ArrayList<>();
        if (!(plan.size() == 1 && plan.get(0).ganz)) {
            File ordner = new File(clip.getParentFile(), UnfallTelegram.TEIL_ORDNER);
            if (!ordner.isDirectory() && !ordner.mkdirs() && !ordner.isDirectory()) {
                logger.warn("Unfall-Video: Teil-Ordner nicht anlegbar, sende den ganzen Clip");
            } else {
                aufraeumen(ordner);
                String stamm = EreignisClip.stamm(clip.getName());
                for (UnfallTelegram.Stueck s : plan) {
                    File ziel = new File(ordner, stamm + "_teil" + s.nummer + ".mp4");
                    if (ClipSchnitt.schneide(clip, ziel, s.startUs, s.endeUs)) {
                        teile.add(new String[] {ziel.getAbsolutePath(),
                                UnfallTelegram.videoText(grund, ereignisMs, s, plan.size()), "1"});
                    } else {
                        logger.warn("Unfall-Video: Teil " + s + " nicht geschnitten");
                    }
                }
            }
        }
        if (teile.isEmpty()) {
            // Passt in ein Video, Dauer unbekannt oder Schnitt gescheitert: der ganze Clip (über 50 MB schickt
            // der Dienst dann einen Hinweis statt des Videos).
            teile.add(new String[] {clip.getAbsolutePath(),
                    UnfallTelegram.videoText(grund, ereignisMs, plan.get(0), 1), "0"});
        }
        logger.info("Unfall-Video an Telegram übergeben: " + clip.getName() + ", " + teile.size() + " Teil(e), "
                + (groesse / 1_000_000L) + " MB, Plan " + plan);
        at.greenchili.surfmate.telegram.TelegramNotifier.sendUnfallVideo(UnfallTelegram.videoBefehl(teile, ereignisMs));
    }

    /** Liegengebliebene Teile (älter als die Nachholfrist + 1 Tag) entfernen. */
    private static void aufraeumen(File ordner) {
        File[] alt = ordner.listFiles();
        if (alt == null) return;
        long grenze = System.currentTimeMillis() - UnfallTelegram.NACHHOLEN_MS - 86_400_000L;
        for (File f : alt) {
            if (f.isFile() && f.lastModified() > 0 && f.lastModified() < grenze) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        }
    }
}
