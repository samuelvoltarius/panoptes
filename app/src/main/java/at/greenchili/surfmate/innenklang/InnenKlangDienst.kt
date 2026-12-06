package at.greenchili.surfmate.innenklang

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * P3 (06.12.2026): spielt den Innenraum-Motorsound im App-Prozess über die Medienlautstärke ([InnenKlang]).
 *
 * Fragt den eigenen Kern (`GET 127.0.0.1:8180/api/innenklang`, nur Loopback) – solange der Schalter aus ist nur alle
 * 15 s, an und in Fahrt alle 200 ms. Der Audio-Ausgang wird nur geöffnet, solange etwas zu hören ist, und nach
 * dem Ausblenden wieder freigegeben. Nichts verlässt das Gerät, nichts geht nach außen (Außen-AVAS bleibt unberührt).
 */
object InnenKlangDienst {

    private const val TAG = "InnenKlang"
    internal const val URL = "http://127.0.0.1:8180/api/innenklang"
    private const val RUHE_MS = 15_000L
    private const val FAHRT_MS = 200L

    @Volatile private var laeuft = false

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(1, TimeUnit.SECONDS)
            .readTimeout(1, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }

    /** Stand vom Kern: aktiv, klang, lautstaerke, gang, kmh, kw. Null bei Fehler. */
    private fun stand(): JSONObject? = try {
        http.newCall(Request.Builder().url(URL).get().build()).execute().use { r ->
            if (!r.isSuccessful) null else JSONObject(r.body?.string() ?: "{}")
        }
    } catch (t: Throwable) {
        null
    }

    @JvmStatic
    fun starten(@Suppress("UNUSED_PARAMETER") context: Context) {
        if (laeuft) return
        laeuft = true
        Thread({ schleife() }, "InnenKlang").apply { isDaemon = true; priority = Thread.NORM_PRIORITY + 1 }.start()
    }

    private fun schleife() {
        var spur: AudioTrack? = null
        var erzeuger: InnenKlang.Erzeuger? = null
        var klangName: String? = null
        var ziel = InnenKlang.Ziel(0.0, 0.0, 0.0)
        var naechsteAbfrage = 0L
        val block = ShortArray(InnenKlang.RATE / 20)   // 50 ms
        while (laeuft) {
            try {
                val jetzt = System.currentTimeMillis()
                if (jetzt >= naechsteAbfrage) {
                    val s = stand()
                    val aktiv = s?.optBoolean("aktiv", false) ?: false
                    val klang = s?.optString("klang", InnenKlang.SANFT) ?: InnenKlang.SANFT
                    val gang = s?.optString("gang", "")?.takeIf { it.isNotEmpty() }
                    val kmh = if (s != null && s.has("kmh") && !s.isNull("kmh")) s.optDouble("kmh") else Double.NaN
                    val kw = if (s != null && s.has("kw") && !s.isNull("kw")) s.optDouble("kw") else Double.NaN
                    ziel = InnenKlang.ziel(aktiv, klang, InnenKlang.lautstaerke(s), gang, kmh, kw)
                    if (klang != klangName) {
                        klangName = klang
                        erzeuger = InnenKlang.Erzeuger(klang)
                    }
                    naechsteAbfrage = jetzt + if (aktiv && InnenKlang.faehrt(gang)) FAHRT_MS else RUHE_MS
                }
                val e = erzeuger
                val hoerbar = ziel.pegel > 0.0 || (e != null && e.pegel() > 0.002)
                if (!hoerbar || e == null) {
                    spur?.let { freigeben(it) }
                    spur = null
                    Thread.sleep(minOf(500L, maxOf(50L, naechsteAbfrage - System.currentTimeMillis())))
                    continue
                }
                if (spur == null) spur = oeffnen() ?: run { Thread.sleep(2000); null }
                val sp = spur ?: continue
                e.fuelle(block, ziel)
                sp.write(block, 0, block.size)   // blockiert ~50 ms, gibt den Takt vor
            } catch (ie: InterruptedException) {
                break
            } catch (t: Throwable) {
                Log.w(TAG, "Schleife: ${t.javaClass.simpleName}")
                spur?.let { freigeben(it) }
                spur = null
                try { Thread.sleep(2000) } catch (_: InterruptedException) { break }
            }
        }
        spur?.let { freigeben(it) }
    }

    private fun oeffnen(): AudioTrack? = try {
        val min = AudioTrack.getMinBufferSize(InnenKlang.RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(InnenKlang.RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(min, InnenKlang.RATE / 5 * 2))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
            .also { it.play() }
    } catch (t: Throwable) {
        Log.w(TAG, "öffnen: ${t.javaClass.simpleName}")
        null
    }

    private fun freigeben(t: AudioTrack) {
        try { t.stop() } catch (_: Throwable) { }
        try { t.release() } catch (_: Throwable) { }
    }
}
