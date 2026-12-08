package at.greenchili.surfmate.navmap.nav

import android.util.Log
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 0.1.43.39 (V-5): meldet für „Ankunft teilen“ den Stand der Panoptes-Führung an den Kern
 * (`POST 127.0.0.1:8180/api/navi/ankunft/stand`, nur Loopback). Gesendet werden nur Restzeit in Sekunden,
 * Ziel-Name und der Name des nächsten Zwischenstopps, nie eine Position. Ob etwas an den Planer geht,
 * entscheidet allein der Kern (`planer/AnkunftTeilen`) nach dem Tipp auf „Ankunft teilen“.
 *
 * Gesendet wird höchstens alle [NEU_NACH_MS] oder sofort bei neuem Ziel bzw. Sprung der Restzeit;
 * Führung zu Ende → einmal `{ende:true}`.
 */
object AnkunftMelder {

    private const val TAG = "AnkunftMelder"
    internal const val URL = "http://127.0.0.1:8180/api/navi/ankunft/stand"
    private val JSON = "application/json; charset=utf-8".toMediaType()

    const val NEU_NACH_MS = 60_000L
    /** Restzeit springt um mehr als das (Stau, Umleitung) → sofort melden. */
    const val SPRUNG_S = 180

    /** Rein: jetzt melden? */
    internal fun faellig(restS: Int, ziel: String, zuletztRestS: Int, zuletztZiel: String?, zuletztMs: Long, jetztMs: Long): Boolean {
        if (zuletztZiel == null || zuletztZiel != ziel) return true
        val erwartet = zuletztRestS - ((jetztMs - zuletztMs) / 1000L).toInt()
        if (kotlin.math.abs(restS - erwartet) > SPRUNG_S) return true
        return jetztMs - zuletztMs >= NEU_NACH_MS
    }

    /** Rein: Anfragekörper. */
    internal fun koerper(restS: Int, ziel: String, stopp: String?): String {
        val o = JSONObject().put("rest_s", restS).put("ziel", ziel)
        if (!stopp.isNullOrBlank()) o.put("stopp", stopp)
        return o.toString()
    }

    internal fun ende(): String = JSONObject().put("ende", true).toString()

    private var zuletztRestS = -1
    private var zuletztZiel: String? = null
    private var zuletztMs = 0L

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(2, TimeUnit.SECONDS)
            .writeTimeout(2, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }

    private val pool by lazy {
        Executors.newSingleThreadExecutor { r -> Thread(r, "AnkunftMelder").apply { isDaemon = true } }
    }

    /** Stand der Führung. Billig, darf jede Sekunde gerufen werden. */
    @JvmStatic
    fun aktualisiere(restS: Double, ziel: String?, stopp: String?, jetztMs: Long = System.currentTimeMillis()) {
        if (!restS.isFinite() || restS < 0 || ziel.isNullOrBlank()) return
        val rest = restS.toInt()
        val text: String
        synchronized(this) {
            if (!faellig(rest, ziel, zuletztRestS, zuletztZiel, zuletztMs, jetztMs)) return
            zuletztRestS = rest
            zuletztZiel = ziel
            zuletztMs = jetztMs
            text = koerper(rest, ziel, stopp)
        }
        senden(text)
    }

    /** Führung zu Ende: einmal melden, falls etwas gemeldet war. */
    @JvmStatic
    fun beenden() {
        synchronized(this) {
            if (zuletztZiel == null) return
            zuletztZiel = null
            zuletztRestS = -1
        }
        senden(ende())
    }

    private fun senden(text: String) {
        pool.execute {
            try {
                val req = Request.Builder().url(URL).post(text.toRequestBody(JSON)).build()
                http.newCall(req).execute().use { }
            } catch (t: Throwable) {
                Log.w(TAG, "melden: ${t.javaClass.simpleName}")   // keine Namen im Log
            }
        }
    }
}
