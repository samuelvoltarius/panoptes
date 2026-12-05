package at.greenchili.surfmate.overlay;

import android.graphics.Canvas;
import android.graphics.Color;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.service.wallpaper.WallpaperService;
import android.util.Log;
import android.view.SurfaceHolder;

import org.json.JSONObject;

import java.io.File;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Eigener Live-Hintergrund mit kurzer Videoschleife (0.1.43.30, Regeln in {@link VideoHintergrundRegel}).
 *
 * <ul>
 *   <li>Spielt {@code files/hintergrund.video} ohne Ton in Schleife, nur solange der Hintergrund sichtbar ist.</li>
 *   <li>Fragt alle {@link VideoHintergrundRegel#FRAGE_MS} beim Daemon ({@code GET /api/display}), ob er laufen darf
 *       (Stand, Akku). Ohne Antwort oder bei Fahrt hält er an und zeigt das Standbild.</li>
 *   <li>Fehlt das Video, bleibt die Fläche schwarz; nie ein Absturz des Launchers.</li>
 * </ul>
 */
public final class VideoHintergrundDienst extends WallpaperService {

    private static final String TAG = "PanoptesVideoHg";
    private static final Set<Flaeche> AKTIV = Collections.synchronizedSet(
            Collections.newSetFromMap(new WeakHashMap<Flaeche, Boolean>()));

    /** Neues Video oder gelöscht: alle laufenden Flächen laden neu. */
    public static void neuLaden() {
        Flaeche[] alle;
        synchronized (AKTIV) {
            alle = AKTIV.toArray(new Flaeche[0]);
        }
        for (Flaeche f : alle) f.neuLadenSpaeter();
    }

    @Override
    public Engine onCreateEngine() {
        return new Flaeche();
    }

    final class Flaeche extends Engine {
        private final Handler haupt = new Handler(Looper.getMainLooper());
        private HandlerThread frageFaden;
        private Handler frage;
        private MediaPlayer spieler;
        private SurfaceHolder halter;
        private boolean sichtbar, erlaubt, vorbereitet;

        private final Runnable fragen = new Runnable() {
            @Override
            public void run() {
                boolean darf = darfLaufen();
                haupt.post(() -> {
                    erlaubt = darf;
                    abgleichen();
                });
                if (frage != null && sichtbar) frage.postDelayed(this, VideoHintergrundRegel.FRAGE_MS);
            }
        };

        @Override
        public void onCreate(SurfaceHolder h) {
            super.onCreate(h);
            setTouchEventsEnabled(false);
            AKTIV.add(this);
        }

        @Override
        public void onSurfaceCreated(SurfaceHolder h) {
            super.onSurfaceCreated(h);
            halter = h;
            laden();
        }

        @Override
        public void onSurfaceDestroyed(SurfaceHolder h) {
            freigeben();
            halter = null;
            super.onSurfaceDestroyed(h);
        }

        @Override
        public void onVisibilityChanged(boolean v) {
            sichtbar = v;
            if (v) {
                if (frageFaden == null) {
                    frageFaden = new HandlerThread("PanoptesVideoHgFrage");
                    frageFaden.start();
                    frage = new Handler(frageFaden.getLooper());
                }
                frage.removeCallbacks(fragen);
                frage.post(fragen);
            } else {
                if (frage != null) frage.removeCallbacks(fragen);
            }
            abgleichen();
        }

        @Override
        public void onDestroy() {
            AKTIV.remove(this);
            freigeben();
            if (frageFaden != null) frageFaden.quitSafely();
            frageFaden = null;
            frage = null;
            super.onDestroy();
        }

        void neuLadenSpaeter() {
            haupt.post(() -> {
                freigeben();
                laden();
            });
        }

        private void laden() {
            if (halter == null) return;
            File f = new File(getFilesDir(), VideoHintergrundRegel.DATEI);
            if (!f.isFile() || f.length() > VideoHintergrundRegel.MAX_BYTES) {
                schwarz();
                return;
            }
            try {
                MediaPlayer m = new MediaPlayer();
                m.setDataSource(f.getPath());
                m.setSurface(halter.getSurface());
                m.setLooping(true);
                m.setVolume(0f, 0f);
                m.setVideoScalingMode(MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING);
                m.setOnErrorListener((mp, a, b) -> {
                    Log.w(TAG, "Video-Fehler " + a + "/" + b);
                    freigeben();
                    schwarz();
                    return true;
                });
                m.setOnPreparedListener(mp -> {
                    vorbereitet = true;
                    mp.seekTo(0);   // erstes Bild als Standbild
                    abgleichen();
                });
                spieler = m;
                vorbereitet = false;
                m.prepareAsync();
            } catch (Throwable t) {
                Log.w(TAG, "Video laden fehlgeschlagen", t);
                freigeben();
                schwarz();
            }
        }

        /** Nur abspielen, wenn sichtbar UND der Daemon es erlaubt; sonst anhalten (Standbild). */
        private void abgleichen() {
            MediaPlayer m = spieler;
            if (m == null || !vorbereitet) return;
            try {
                boolean soll = sichtbar && erlaubt;
                if (soll && !m.isPlaying()) m.start();
                else if (!soll && m.isPlaying()) m.pause();
            } catch (Throwable t) {
                Log.w(TAG, "abgleichen", t);
            }
        }

        private void freigeben() {
            MediaPlayer m = spieler;
            spieler = null;
            vorbereitet = false;
            if (m != null) {
                try {
                    m.release();
                } catch (Throwable ignored) {
                }
            }
        }

        private void schwarz() {
            SurfaceHolder h = halter;
            if (h == null) return;
            Canvas c = null;
            try {
                c = h.lockCanvas();
                if (c != null) c.drawColor(Color.BLACK);
            } catch (Throwable ignored) {
            } finally {
                if (c != null) {
                    try {
                        h.unlockCanvasAndPost(c);
                    } catch (Throwable ignored) {
                    }
                }
            }
        }

        /** Fragt den Daemon (Faden {@code frage}); ohne Antwort = nicht laufen. */
        private boolean darfLaufen() {
            HttpURLConnection c = null;
            try {
                c = at.greenchili.surfmate.util.DaemonHttpClient.open("/api/display", "GET", 1500, 2500);
                if (c.getResponseCode() != 200) return false;
                java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
                try (InputStream in = c.getInputStream()) {
                    byte[] p = new byte[4096];
                    int n;
                    while ((n = in.read(p)) > 0 && b.size() < 65536) b.write(p, 0, n);
                }
                JSONObject hg = new JSONObject(b.toString("UTF-8")).optJSONObject("hintergrund");
                return hg != null && hg.optBoolean("videoAbspielen", false);
            } catch (Throwable t) {
                return false;
            } finally {
                if (c != null) c.disconnect();
            }
        }
    }
}
