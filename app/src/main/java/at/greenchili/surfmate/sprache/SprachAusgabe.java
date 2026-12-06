package at.greenchili.surfmate.sprache;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;

import at.greenchili.surfmate.sprache.cloud.Ton;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Cloud-Stimme abspielen, im App-Prozess (im Daemon spielt die Firmware nichts ab, siehe {@code AudioPlaybackController}).
 *
 * <ul>
 *   <li>Eigener {@link AudioTrack} mit {@code USAGE_ASSISTANT} / {@code CONTENT_TYPE_SPEECH}; das Auto hat keine
 *       Android-TTS-Engine.</li>
 *   <li>Audio-Fokus {@code GAIN_TRANSIENT_MAY_DUCK}: Musik wird leiser, wo die Firmware das umsetzt (sie erzwingt
 *       Fokus nicht, darum nur „anfragen und hoffen“), danach Fokus zurück.</li>
 *   <li>Solange {@link #laeuft()}, bleibt das Mikrofon zu ({@code SprachErkenner.hoeren} hört dann nicht), damit
 *       Panoptes sich nicht selbst hört.</li>
 * </ul>
 * Blockiert, bis der Ton zu Ende ist (höchstens 30 s) oder {@code abbruch} gesetzt wird.
 */
public final class SprachAusgabe {

    static final long MAX_MS = 30_000L;
    private static final AtomicBoolean LAEUFT = new AtomicBoolean(false);

    private SprachAusgabe() {}

    /** Spricht Panoptes gerade? */
    public static boolean laeuft() { return LAEUFT.get(); }

    /** @return true, wenn abgespielt wurde */
    static boolean spielen(Context ctx, Ton ton, AtomicBoolean abbruch) {
        if (ton == null || ton.pcm.length < 2 || ton.rate <= 0) return false;
        if (!LAEUFT.compareAndSet(false, true)) return false;
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        AudioAttributes attr = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build();
        AudioFocusRequest fokus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attr)
                .build();
        AudioTrack spur = null;
        try {
            if (am != null) am.requestAudioFocus(fokus);
            spur = new AudioTrack.Builder()
                    .setAudioAttributes(attr)
                    .setAudioFormat(new AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(ton.rate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build())
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .setBufferSizeInBytes(ton.pcm.length)
                    .build();
            spur.write(ton.pcm, 0, ton.pcm.length);
            spur.play();
            long ende = System.currentTimeMillis() + Math.min(MAX_MS, ton.dauerMs() + 300);
            while (System.currentTimeMillis() < ende && (abbruch == null || !abbruch.get())) {
                try { Thread.sleep(50); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
            }
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            if (spur != null) {
                try { spur.stop(); } catch (Throwable ignored) { }
                try { spur.release(); } catch (Throwable ignored) { }
            }
            if (am != null) { try { am.abandonAudioFocusRequest(fokus); } catch (Throwable ignored) { } }
            LAEUFT.set(false);
        }
    }
}
