package at.greenchili.surfmate.navmap.nav

import android.util.Log
import at.greenchili.surfmate.navmap.NavSession
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 0.1.43.52: gibt die laufende Führung an den eigenen Kern weiter ([FahrtRoute], Launcher-Vorlage „Fahrt 3D“). Gesendet wird nur
 * bei einer Änderung in [NavSession] (Start, Umplanung, Ende) und nur an `127.0.0.1:8180/api/navi/fahrt`; eine bloße Vorschau zählt
 * nicht als Route. Kein Takt, nichts nach außen, keine Koordinate im Log.
 */
object FahrtRouteMelder {
    private const val TAG = "FahrtRouteMelder"
    internal const val URL = "http://127.0.0.1:8180/api/navi/fahrt"
    private val JSON = "application/json; charset=utf-8".toMediaType()

    private var angemeldet = false
    private var gemeldet: NavRoute? = null

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder().connectTimeout(2, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS).writeTimeout(5, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false).build()
    }
    private val pool by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "FahrtRouteMelder").apply { isDaemon = true } } }

    /** Rein: Route, die der Kern kennen soll (null = keine). */
    internal fun soll(s: NavSession.State): NavRoute? = if (s.navigating) s.route else null

    /** Einmal je Prozess an [NavSession] hängen (weitere Aufrufe tun nichts). Hauptthread. */
    @JvmStatic
    fun anmelden() {
        if (angemeldet) return
        angemeldet = true
        NavSession.addListener { s -> geaendert(s) }
    }

    private fun geaendert(s: NavSession.State) {
        val r = soll(s)
        if (r === gemeldet) return
        gemeldet = r
        val ziel = s.destLabel
        val angekommen = s.angekommen
        pool.execute {
            for (versuch in 0..1) {
                try {
                    val req = Request.Builder().url(URL).post(FahrtRouteCodec.schreibe(r, ziel, angekommen).toRequestBody(JSON)).build()
                    if (http.newCall(req).execute().use { it.isSuccessful }) return@execute
                } catch (t: Throwable) {
                    Log.w(TAG, "melden: ${t.javaClass.simpleName}")   // kein Inhalt im Log
                }
                try { Thread.sleep(1500) } catch (_: InterruptedException) { return@execute }
            }
        }
    }
}
