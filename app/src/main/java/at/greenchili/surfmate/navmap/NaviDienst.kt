package at.greenchili.surfmate.navmap

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import at.greenchili.surfmate.R
import at.greenchili.surfmate.navmap.nav.AnkunftMelder
import at.greenchili.surfmate.navmap.nav.FahrtRouteMelder
import at.greenchili.surfmate.navmap.nav.FuehrungsLauf
import at.greenchili.surfmate.navmap.nav.GeoPoint
import at.greenchili.surfmate.navmap.nav.ManoeverPfeil
import at.greenchili.surfmate.navmap.nav.MapNetworking
import at.greenchili.surfmate.navmap.nav.NavRoute
import at.greenchili.surfmate.navmap.nav.NavVoice
import at.greenchili.surfmate.navmap.nav.NaviAnsagen
import at.greenchili.surfmate.navmap.nav.SearchResult
import at.greenchili.surfmate.navmap.nav.TempolimitMelder
import at.greenchili.surfmate.navmap.nav.ValhallaRouteClient
import at.greenchili.surfmate.navmap.oem.OemNavigationClient
import at.greenchili.surfmate.tacho.TachoAnsichtManoever
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 0.1.43.64 Führung ohne offene Karte (28.12.: Navigieren im Launcher). Steht der Launcher oder eine andere App vorne,
 * führt dieser Dienst: Abbiegehinweise an Launcher und Tacho, Ansagen, Neuberechnung, Ankunft. Ist die große Karte vorne,
 * führt sie; [FuehrungsBesitz] sorgt dafür, dass immer nur einer führt.
 *
 * Er läuft nur mit Route und endet am Ziel. Die Position kommt vom eigenen Kern (`/api/gps`, der ohnehin mitliest), es gibt also
 * kein eigenes GPS-Abo und keinen Wachhalter. Steht das Auto lange, fragt er nur alle zehn Sekunden ([FuehrungsLauf.taktMs]).
 *
 * Starten können ihn nur der Kern über die Shell (DUMP-Recht im Manifest) und die App selbst. Der Kern nennt nur eine
 * Einmal-Kennung; Ziel und Stopps holt sich der Dienst damit über Loopback ab, damit keine Koordinate in einer Befehlszeile
 * oder einem Log steht.
 */
class NaviDienst : Service(), FuehrungsBesitz.Fuehrer {

    /** Was beim Wechsel zwischen Karte und Dienst mitgeht. */
    class Uebergabe(val route: NavRoute, val stopps: List<SearchResult>, val label: String, val gesprochen: String?)

    private val main = Handler(Looper.getMainLooper())
    private val gpsFaden = Executors.newSingleThreadExecutor()
    private val routenFaden = Executors.newSingleThreadExecutor()
    private val lauf = FuehrungsLauf()
    private var stimme: NavVoice? = null
    private var ziel = ""
    /** Zählt bei jedem Start, Ende und Wechsel weiter; späte Antworten mit alter Nummer zählen nicht. */
    private var nummer = 0
    private val fragtPosition = AtomicBoolean(false)
    private var seitMs = 0L
    private var bewegtMs = 0L
    /** Ein Stopp wurde ausgelassen, die Route führt noch darüber. */
    private var mussNeu = false
    private var hinweisText = ""
    private var hinweisMs = 0L

    private val takt = object : Runnable {
        override fun run() {
            main.removeCallbacks(this)
            if (!FuehrungsBesitz.hat(this@NaviDienst) || lauf.route == null) return
            val jetzt = SystemClock.elapsedRealtime()
            if (jetzt - seitMs > FuehrungsLauf.MAX_ALTER_MS) { ende(false); return }
            positionHolen()
            main.postDelayed(this, FuehrungsLauf.taktMs(jetzt - bewegtMs))
        }
    }
    private val schluss = Runnable { stopSelf() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        aktiv = this
        kanal()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Pflicht nach startForegroundService, auch wenn gleich wieder Schluss ist
        if (!vordergrund(getString(R.string.navi_dienst_rechnet))) { stopSelf(); return START_NOT_STICKY }
        main.removeCallbacks(schluss)
        when (intent?.action) {
            AKTION_START -> neuesZiel(intent.getStringExtra(EXTRA_KENNUNG))
            AKTION_UEBERNEHMEN -> uebernommen()
            AKTION_ENDE -> { FuehrungsBesitz.wer?.fuehrungBeenden(); Fuehrung.vergessen(applicationContext); if (!FuehrungsBesitz.hat(this)) feierabend(0) }
            AKTION_AUSLASSEN -> { FuehrungsBesitz.wer?.stoppAuslassen(); if (!FuehrungsBesitz.hat(this)) feierabend(0) }
            else -> wiederherstellen()
        }
        return if (FuehrungsBesitz.hat(this)) START_STICKY else START_NOT_STICKY
    }

    // ---------- Anfangen ----------

    private fun neuesZiel(kennung: String?) {
        if (kennung == null || !KENNUNG.matches(kennung)) { if (!FuehrungsBesitz.hat(this)) feierabend(0); return }
        FuehrungsBesitz.wer?.takeIf { it !== this }?.fuehrungBeenden()
        verwerfen()
        FuehrungsBesitz.nimm(this)
        val n = nummer
        routenFaden.execute {
            val a = Fuehrung.auftragLesen(kern("/api/navi/auftrag", JSONObject().put("kennung", kennung)))
            main.post {
                if (n != nummer) return@post
                if (a == null) { gescheitert("auftrag"); return@post }
                Fuehrung.ablegen(applicationContext, a)
                NavTripStore.save(applicationContext, a.stopps, true)
                ersteRoute(a.stopps, 0)
            }
        }
    }

    /** Die Karte ging in den Hintergrund: Route und Reststopps liegen bereit. */
    private fun uebernommen() {
        val u = wartet
        wartet = null
        if (u == null) { if (!FuehrungsBesitz.hat(this)) feierabend(0); return }
        verwerfen()
        FuehrungsBesitz.nimm(this)
        fuehren(u.route, u.stopps, u.gesprochen)
    }

    /** Android hat die App mitten in der Fahrt beendet und startet den Dienst neu. */
    private fun wiederherstellen() {
        if (FuehrungsBesitz.wer != null) { if (!FuehrungsBesitz.hat(this)) feierabend(0); return }
        val t = NavTripStore.load(applicationContext)
        if (t == null || !t.navigating || !NavTripStore.frisch(applicationContext, FuehrungsLauf.MAX_ALTER_MS)) { feierabend(0); return }
        verwerfen()
        FuehrungsBesitz.nimm(this)
        ersteRoute(t.stops, WIEDER_VERSUCHE)
    }

    private fun ersteRoute(stopps: List<SearchResult>, versuche: Int) {
        val n = nummer
        routenFaden.execute {
            val fix = RoadSenseHazardApiClient.fetchCurrentLocation()
            val r = if (fix == null) null else
                ValhallaRouteClient.routeVia(listOf(GeoPoint(fix.lat, fix.lng)) + stopps.map { GeoPoint(it.lat, it.lng) },
                    fix.bearing?.takeIf { fix.bestSpeedMps > KURS_AB_MPS }).firstOrNull()
            val grund = if (fix == null) "keine_position" else grund(ValhallaRouteClient.lastError)
            main.post {
                if (n != nummer) return@post
                if (r != null) fuehren(r, stopps, null)
                else if (versuche > 0) main.postDelayed({ if (n == nummer) ersteRoute(stopps, versuche - 1) }, WIEDER_ABSTAND_MS)
                else gescheitert(grund)
            }
        }
    }

    private fun gescheitert(grund: String) {
        melde("fehler", grund)
        ende(false)
    }

    private fun fuehren(route: NavRoute, stopps: List<SearchResult>, gesprochen: String?) {
        lauf.start(route, stopps.map { FuehrungsLauf.Halt(it.label, it.lat, it.lng) }, gesprochen)
        ziel = stopps.last().label
        seitMs = SystemClock.elapsedRealtime()
        bewegtMs = seitMs
        merken()
        FahrtRouteMelder.anmelden()
        NavSession.publishRoute(route, ziel)
        melde("laeuft", null)
        // Regel A+ (G5): die Sprach-Engine entsteht nur, wenn Sprachansagen eingeschaltet sind
        if (stimme == null && NaviAnsagen.aktuell()) stimme = NavVoice(applicationContext)
        main.post(takt)
    }

    // ---------- Unterwegs ----------

    private fun positionHolen() {
        if (!fragtPosition.compareAndSet(false, true)) return
        val n = nummer
        gpsFaden.execute {
            val fix = try { RoadSenseHazardApiClient.fetchCurrentLocation() } finally { fragtPosition.set(false) } ?: return@execute
            main.post { if (n == nummer && FuehrungsBesitz.hat(this)) schritt(fix) }
        }
    }

    private fun schritt(fix: RoadSenseHazardApiClient.LatLngFix) {
        val jetzt = SystemClock.elapsedRealtime()
        if (fix.bestSpeedMps > FuehrungsLauf.STEHT_MPS) {
            // Aus der Ruhe gleich wieder im Sekundentakt, nicht erst nach zehn Sekunden
            if (jetzt - bewegtMs >= FuehrungsLauf.RUHE_NACH_MS) main.postDelayed(takt, FuehrungsLauf.TAKT_MS)
            bewegtMs = jetzt
        }
        val s = lauf.schritt(FuehrungsLauf.Fix(fix.lat, fix.lng, fix.bearing, fix.bestSpeedMps, fix.veraltetInFahrt), jetzt)
        TempolimitMelder.aktualisiere(s.limitKmh)
        if (s.stoppErreicht) { merken(); melde("laeuft", null) }
        if (s.angekommen) { sprich(getString(R.string.roadsense_map_arrived)); ende(true); return }
        AnkunftMelder.aktualisiere(s.stand.etaSeconds, ziel, if (lauf.stopps.size > 1) lauf.stopps.first().name else null)
        if (s.neuBerechnen || (mussNeu && !fix.veraltetInFahrt && lauf.darfNeu(jetzt))) neuBerechnen(fix)
        if (s.stand.offRoute && !fix.veraltetInFahrt) { hinweis(getString(R.string.roadsense_map_rerouting), 0); return }
        val m = s.stand.currentManeuver ?: return
        OemNavigationClient.publish(s.stand)
        TachoAnsichtManoever.setze(m.type, s.stand.distanceToManeuverM, s.stand.remainingDistanceM, s.stand.etaSeconds,
            fix.bearing?.takeIf { fix.bestSpeedMps > 1.0 }, lauf.engine.aheadLocal(s.stand.snappedLat, s.stand.snappedLng))
        s.ansage?.let { sprich(it) }
        hinweis(MapNetworking.formatTurnDistance(s.stand.distanceToManeuverM) + " • " + m.instruction, ManoeverPfeil.res(m.type))
    }

    private fun neuBerechnen(fix: RoadSenseHazardApiClient.LatLngFix) {
        lauf.neuBegonnen(SystemClock.elapsedRealtime())
        val n = nummer
        val punkte = lauf.punkteAb(fix.lat, fix.lng)
        val kurs = fix.bearing?.takeIf { fix.bestSpeedMps > KURS_AB_MPS }
        routenFaden.execute {
            val r = ValhallaRouteClient.routeVia(punkte, kurs).firstOrNull()
            val warteS = if (ValhallaRouteClient.lastHttpCode > 0) ValhallaRouteClient.lastRetryAfterS else 0
            val grund = grund(ValhallaRouteClient.lastError)
            main.post {
                if (n != nummer || !FuehrungsBesitz.hat(this)) return@post
                if (r == null) {
                    // Alte Route behalten, aber sagen, warum nichts kommt
                    lauf.neuFehlgeschlagen(SystemClock.elapsedRealtime(), warteS)
                    melde("fehler", grund)
                    return@post
                }
                mussNeu = false
                lauf.start(r, lauf.stopps)
                NavSession.publishRoute(r, ziel)
                melde("laeuft", null)
            }
        }
    }

    override fun stoppAuslassen() {
        if (!lauf.auslassen()) return
        merken()
        melde("laeuft", null)
        // Eine laufende Anfrage führte noch über den ausgelassenen Stopp: verwerfen und mit der nächsten Position neu fragen
        nummer++
        lauf.neuFehlgeschlagen(SystemClock.elapsedRealtime(), 0)
        mussNeu = true
        main.post(takt)
    }

    private fun merken() =
        NavTripStore.save(applicationContext, lauf.stopps.map { SearchResult(it.name, it.lat, it.lng) }, true)

    private fun sprich(text: String) {
        if (!NaviAnsagen.aktuell()) return
        if (stimme == null) stimme = NavVoice(applicationContext)
        try { stimme?.speak(text) } catch (_: Throwable) {}
    }

    // ---------- Aufhören ----------

    override fun fuehrungBeenden() = ende(false)

    private fun ende(angekommen: Boolean) {
        val fuehrte = FuehrungsBesitz.gibAb(this)
        verwerfen()
        if (fuehrte) {
            OemNavigationClient.stop()
            TachoAnsichtManoever.loesche()
            TempolimitMelder.beenden()
            AnkunftMelder.beenden()
            Fuehrung.vergessen(applicationContext)
            NavSession.clear(angekommen)
        }
        feierabend(if (angekommen) AUSSPRECHEN_MS else 0)
    }

    /** Karte übernimmt: nur loslassen, Route und gemerkte Fahrt bleiben stehen. */
    private fun loslassen(): Uebergabe? {
        val r = lauf.route
        val u = if (r == null || !FuehrungsBesitz.hat(this)) null
            else Uebergabe(r, lauf.stopps.map { SearchResult(it.name, it.lat, it.lng) }, ziel, lauf.gesprochen)
        FuehrungsBesitz.gibAb(this)
        verwerfen()
        feierabend(AUSSPRECHEN_MS)
        return u
    }

    private fun verwerfen() {
        nummer++
        main.removeCallbacks(takt)
        lauf.stop()
        mussNeu = false
        hinweisText = ""
    }

    /** Benachrichtigung weg; der Dienst selbst endet, sobald eine letzte Ansage ausgesprochen ist. */
    private fun feierabend(nachMs: Long) {
        try { stopForeground(true) } catch (_: Throwable) {}
        main.removeCallbacks(schluss)
        if (nachMs <= 0) stopSelf() else main.postDelayed(schluss, nachMs)
    }

    override fun onDestroy() {
        nummer++
        main.removeCallbacksAndMessages(null)
        if (FuehrungsBesitz.gibAb(this)) NavSession.clear()
        if (aktiv === this) aktiv = null
        gpsFaden.shutdownNow()
        routenFaden.shutdownNow()
        try { stimme?.shutdown() } catch (_: Throwable) {}
        stimme = null
        super.onDestroy()
    }

    // ---------- Kern ----------

    /** Stand für den Launcher (nur Kennwort, kein Ort). */
    private fun melde(zustand: String, grund: String?) {
        val o = JSONObject().put("zustand", zustand).put("zwischen", (lauf.stopps.size - 1).coerceAtLeast(0))
        if (grund != null) o.put("grund", grund)
        // Eigener Faden: überlebt das Ende des Dienstes. Geht eine Meldung verloren, genau ein zweiter Versuch.
        meldeFaden.execute { if (kern("/api/navi/fahrt/stand", o) == null) { Thread.sleep(700); kern("/api/navi/fahrt/stand", o) } }
    }

    private fun kern(pfad: String, o: JSONObject): String? = try {
        val req = Request.Builder().url(KERN + pfad).post(o.toString().toRequestBody(JSON)).build()
        http.newCall(req).execute().use { if (it.isSuccessful) it.body?.string() else null }
    } catch (t: Throwable) {
        Log.w(TAG, "kern: ${t.javaClass.simpleName}")   // kein Inhalt im Log
        null
    }

    // ---------- Benachrichtigung ----------

    private fun kanal() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val ch = NotificationChannel(KANAL, getString(R.string.navi_dienst_titel), NotificationManager.IMPORTANCE_LOW)
        ch.setShowBadge(false)
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(ch)
    }

    private fun bau(text: String, symbol: Int): Notification {
        @Suppress("DEPRECATION")
        val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, KANAL) else Notification.Builder(this)
        val fl = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val karte = PendingIntent.getActivity(this, 1, Intent(this, RoadSenseMapActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), fl)
        val aus = PendingIntent.getService(this, 2, Intent(this, NaviDienst::class.java).setAction(AKTION_ENDE), fl)
        return b.setContentTitle(getString(R.string.navi_dienst_titel)).setContentText(text)
            .setSmallIcon(if (symbol != 0) symbol else R.drawable.ic_stat_panoptes)
            .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false).setContentIntent(karte)
            .addAction(Notification.Action.Builder(null as android.graphics.drawable.Icon?, getString(R.string.navi_dienst_beenden), aus).build())
            .build()
    }

    private fun vordergrund(text: String): Boolean {
        if (lauf.route != null && hinweisText.isNotEmpty()) return true   // führt schon, Anzeige bleibt
        val n = bau(text, 0)
        return try {
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> startForeground(NUMMER, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> startForeground(NUMMER, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                else -> startForeground(NUMMER, n)
            }
            true
        } catch (t: Throwable) {
            Log.w(TAG, "startForeground: ${t.javaClass.simpleName}")
            try { startForeground(NUMMER, n); true } catch (_: Throwable) { false }
        }
    }

    /** Text höchstens alle fünf Sekunden neu; er steht nur in der Benachrichtigung. */
    private fun hinweis(text: String, symbol: Int) {
        val jetzt = SystemClock.elapsedRealtime()
        if (text == hinweisText || (hinweisText.isNotEmpty() && jetzt - hinweisMs < HINWEIS_ABSTAND_MS)) return
        hinweisText = text
        hinweisMs = jetzt
        try { getSystemService(NotificationManager::class.java)?.notify(NUMMER, bau(text, symbol)) } catch (_: Throwable) {}
    }

    companion object {
        private const val TAG = "NaviDienst"
        private const val KANAL = "panoptes_navi"
        private const val NUMMER = 9988
        private const val KERN = "http://127.0.0.1:8180"
        private val JSON = "application/json; charset=utf-8".toMediaType()

        /** Vom Kern über die Shell; dieselben Namen stehen in `LauncherNavi`. */
        const val AKTION_START = "at.greenchili.surfmate.navi.START"
        const val AKTION_ENDE = "at.greenchili.surfmate.navi.ENDE"
        const val AKTION_AUSLASSEN = "at.greenchili.surfmate.navi.AUSLASSEN"
        const val EXTRA_KENNUNG = "kennung"
        private const val AKTION_UEBERNEHMEN = "at.greenchili.surfmate.navi.UEBERNEHMEN"
        private val KENNUNG = Regex("[0-9a-f]{32}")

        private const val KURS_AB_MPS = 2.0
        private const val AUSSPRECHEN_MS = 6_000L
        private const val HINWEIS_ABSTAND_MS = 5_000L
        private const val WIEDER_VERSUCHE = 20
        private const val WIEDER_ABSTAND_MS = 30_000L

        private var aktiv: NaviDienst? = null
        private val meldeFaden by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "NaviDienstMelder").apply { isDaemon = true } } }
        private var wartet: Uebergabe? = null

        private val http: OkHttpClient by lazy {
            OkHttpClient.Builder().connectTimeout(2, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS).writeTimeout(5, TimeUnit.SECONDS)
                .retryOnConnectionFailure(false).build()
        }

        /** Kennwort für den Launcher (Text dazu dort in zehn Sprachen). */
        internal fun grund(e: ValhallaRouteClient.RouteError): String = when (e) {
            ValhallaRouteClient.RouteError.AUTH -> "planer_verbinden"
            ValhallaRouteClient.RouteError.LIMIT -> "zu_oft"
            ValhallaRouteClient.RouteError.TIMEOUT, ValhallaRouteClient.RouteError.NETWORK -> "kein_netz"
            else -> "keine_route"
        }

        /** Führt der Dienst gerade (oder übernimmt er in diesem Augenblick)? Hauptthread. */
        fun fuehrt(): Boolean = wartet != null || FuehrungsBesitz.wer is NaviDienst

        /** Die Karte geht in den Hintergrund: ab hier führt der Dienst. false = Android hat den Start verweigert. */
        fun uebernehmen(ctx: Context, von: FuehrungsBesitz.Fuehrer, u: Uebergabe): Boolean {
            wartet = u
            return try {
                val i = Intent(ctx, NaviDienst::class.java).setAction(AKTION_UEBERNEHMEN)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i) else ctx.startService(i)
                FuehrungsBesitz.gibAb(von)
                true
            } catch (t: Throwable) {
                Log.w(TAG, "uebernehmen: ${t.javaClass.simpleName}")
                wartet = null
                false
            }
        }

        /** Die Karte ist wieder vorne und übernimmt; null, wenn der Dienst keine Route führt. */
        fun abgeben(): Uebergabe? {
            wartet?.let { wartet = null; return it }
            return aktiv?.takeIf { it.lauf.route != null && FuehrungsBesitz.hat(it) }?.loslassen()
        }

        /** Dienst still beenden (die Karte führt selbst oder die Führung ist aus); gemeinsamer Stand bleibt unberührt. */
        fun still() {
            wartet = null
            aktiv?.takeIf { FuehrungsBesitz.hat(it) }?.loslassen()
        }
    }
}
