package at.greenchili.surfmate.recording;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;

import java.io.File;
import java.nio.ByteBuffer;

/**
 * 0.1.43.28: Zeitbereich aus einem MP4 als neues MP4 umpacken (ohne Neukodierung), für Unfall-Teile an
 * Telegram ({@link UnfallTelegram}). Der Schnitt beginnt am Schlüsselbild vor {@code startUs}, damit das Teil
 * ohne Bildfehler abspielt; er endet nach dem letzten Bild vor {@code endeUs}. Ton wird mitgenommen, wenn
 * vorhanden. Zeitstempel beginnen im Teil bei 0.
 */
public final class ClipSchnitt {

    private static final int PUFFER = 4 * 1024 * 1024;

    private ClipSchnitt() {}

    /** Dauer des Clips in µs (0 = unbekannt). */
    public static long dauerUs(File clip) {
        MediaExtractor ex = new MediaExtractor();
        try {
            ex.setDataSource(clip.getAbsolutePath());
            long d = 0;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                if (f.containsKey(MediaFormat.KEY_DURATION)) d = Math.max(d, f.getLong(MediaFormat.KEY_DURATION));
            }
            return d;
        } catch (Throwable t) {
            return 0;
        } finally {
            try { ex.release(); } catch (Throwable ignored) {}
        }
    }

    /**
     * Schneidet [startUs, endeUs) aus {@code quelle} nach {@code ziel}. Schreibt erst in {@code ziel.tmp} und
     * benennt bei Erfolg um. @return true, wenn ein abspielbares Teil mit mindestens einem Bild entstand.
     */
    public static boolean schneide(File quelle, File ziel, long startUs, long endeUs) {
        File tmp = new File(ziel.getAbsolutePath() + ".tmp");
        MediaExtractor ex = new MediaExtractor();
        MediaMuxer mux = null;
        boolean gestartet = false;
        int bilder = 0;
        try {
            ex.setDataSource(quelle.getAbsolutePath());
            int videoQ = -1, audioQ = -1;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                String mime = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
                if (mime == null) continue;
                if (videoQ < 0 && mime.startsWith("video/")) videoQ = i;
                else if (audioQ < 0 && mime.startsWith("audio/")) audioQ = i;
            }
            if (videoQ < 0) return false;
            mux = new MediaMuxer(tmp.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int videoZ = mux.addTrack(ex.getTrackFormat(videoQ));
            int audioZ = audioQ >= 0 ? mux.addTrack(ex.getTrackFormat(audioQ)) : -1;
            mux.start();
            gestartet = true;

            ByteBuffer buf = ByteBuffer.allocate(PUFFER);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();

            // Video: ab dem Schlüsselbild vor dem Start.
            ex.selectTrack(videoQ);
            ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            long basis = -1;
            while (true) {
                int n = ex.readSampleData(buf, 0);
                if (n < 0) break;
                long t = ex.getSampleTime();
                if (t >= endeUs) break;
                if (basis < 0) basis = t;
                info.set(0, n, Math.max(0, t - basis),
                        (ex.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                                ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0);
                mux.writeSampleData(videoZ, buf, info);
                bilder++;
                if (!ex.advance()) break;
            }
            ex.unselectTrack(videoQ);

            // Ton: gleicher Bezugspunkt wie das Bild.
            if (audioZ >= 0 && basis >= 0) {
                ex.selectTrack(audioQ);
                ex.seekTo(basis, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                long letzte = -1;
                while (true) {
                    int n = ex.readSampleData(buf, 0);
                    if (n < 0) break;
                    long t = ex.getSampleTime();
                    if (t >= endeUs) break;
                    if (t >= basis && t - basis > letzte) {
                        letzte = t - basis;
                        info.set(0, n, letzte, 0);
                        mux.writeSampleData(audioZ, buf, info);
                    }
                    if (!ex.advance()) break;
                }
            }
        } catch (Throwable t) {
            bilder = 0;
        } finally {
            try { ex.release(); } catch (Throwable ignored) {}
            if (mux != null) {
                try { if (gestartet) mux.stop(); } catch (Throwable t) { bilder = 0; }
                try { mux.release(); } catch (Throwable ignored) {}
            }
        }
        if (bilder <= 0) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return false;
        }
        return tmp.renameTo(ziel);
    }
}
