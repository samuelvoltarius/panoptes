package at.greenchili.surfmate.navmap.nav

import org.json.JSONArray
import org.json.JSONObject

/**
 * 0.1.43.52 Launcher-Vorlage „Fahrt 3D“: die laufende Panoptes-Route im Speicher des Kerns.
 *
 * Die Führung läuft im App-Prozess: in der großen Karte (RoadSenseMapActivity) oder, wenn etwas anderes vorne ist, seit
 * 0.1.43.64 im Führungsdienst (NaviDienst). Sie schickt ihre Route EINMAL je Änderung an den eigenen Kern
 * ([FahrtRouteMelder], nur Loopback); hier läuft dieselbe [NavGuidanceEngine] mit, aber nur, wenn der Launcher fragt
 * (`GET /api/launcher/v1/fahrt`) – kein eigener Takt, kein Wachhalter.
 *
 * Nur im Speicher, nie auf der Platte, nie im Log, nie nach außen. Neu berechnet wird hier nichts: abseits der Route sagt
 * [antwort] „abseits“ und gibt keinen Pfeil mehr aus. Spuren, Ampeln und Zebrastreifen liefert der Planer nicht – sie kommen
 * hier nicht vor.
 */
class FahrtRoute {

    /** GPS-Fix, wie ihn der Kern kennt. [zeitMs] = Zeitpunkt des Fixes (gleiche Uhr wie `jetztMs`). */
    data class Fix(val lat: Double, val lng: Double, val kurs: Double, val mps: Double, val zeitMs: Long, val ausSpeicher: Boolean)

    private var route: NavRoute? = null
    private var ziel = ""
    private var nummer = 0L
    private var seitMs = 0L
    private var abseitsSeitMs = 0L
    private var angekommenMs = 0L
    private val engine = NavGuidanceEngine()

    /** Neue Route aus dem Meldekörper ([FahrtRouteCodec]); ohne Route wird geleert. false = Körper unbrauchbar (nichts geändert). */
    @Synchronized
    fun setze(koerper: String?, jetztMs: Long): Boolean {
        val j = try { JSONObject(koerper ?: return false) } catch (_: Exception) { return false }
        if (j.isNull("form")) {
            // 0.1.43.64: am Ziel bleibt „angekommen“ noch kurz stehen, abgebrochen ist sofort weg
            if (j.optBoolean("angekommen") && route != null) angekommenMs = jetztMs else leeren()
            return true
        }
        val (r, z) = FahrtRouteCodec.lesen(j) ?: return false
        engine.stop()
        engine.start(r)
        route = r; ziel = z
        nummer = maxOf(nummer + 1, jetztMs)   // auch nach einem Kern-Neustart nie dieselbe Nummer für eine andere Route
        seitMs = jetztMs; abseitsSeitMs = 0L; angekommenMs = 0L
        return true
    }

    @Synchronized
    fun leeren() {
        engine.stop()
        route = null; ziel = ""; abseitsSeitMs = 0L; angekommenMs = 0L
    }

    @Synchronized
    fun aktiv(): Boolean = route != null

    /** Route da und noch nicht am Ziel. */
    @Synchronized
    fun fuehrt(): Boolean = route != null && angekommenMs == 0L

    /**
     * Antwort für den Launcher: `{ok, pos, karte, route}`. [bekannt] = Nummer der Route, deren Form der Launcher schon hat;
     * die Form (`form`, Polyline 1e6) geht nur bei einer neuen Nummer mit. Ohne frischen Fix gibt es `pos: null` und weder
     * Pfeil noch Entfernung (nie ein alter Stand als aktuell).
     */
    @Synchronized
    fun antwort(fix: Fix?, quelle: String, bekannt: Long, jetztMs: Long): JSONObject {
        val pos = fix?.takeIf { brauchbar(it, jetztMs) }
        val o = JSONObject().put("ok", true)
        o.put("pos", if (pos == null) JSONObject.NULL else JSONObject().apply {
            put("lat", pos.lat); put("lng", pos.lng); put("alterMs", jetztMs - pos.zeitMs)
            // Der Kurs aus GPS taugt erst in Bewegung; steht das Auto, behält der Launcher den letzten
            if (pos.kurs in 0.0..360.0 && pos.mps >= KURS_AB_MPS) put("kurs", pos.kurs % 360.0)
        })
        o.put("karte", quelle)
        o.put("route", routeJson(pos, bekannt, jetztMs) ?: JSONObject.NULL)
        return o
    }

    private fun routeJson(pos: Fix?, bekannt: Long, jetztMs: Long): JSONObject? {
        val r = route ?: return null
        if (jetztMs - seitMs !in 0..MAX_ALTER_MS) { leeren(); return null }
        if (angekommenMs > 0 && jetztMs - angekommenMs > ANGEKOMMEN_MS) { leeren(); return null }
        val o = JSONObject().put("id", nummer).put("ziel", ziel)
        if (bekannt != nummer) o.put("form", FahrtRouteCodec.kodiere(r.points))
        if (angekommenMs > 0) return o.put("status", "angekommen")
        if (pos == null) return o.put("status", "ohne_position")
        val g = engine.update(pos.lat, pos.lng, pos.kurs.takeIf { it in 0.0..360.0 && pos.mps >= KURS_AB_MPS }, pos.mps, jetztMs)
        if (g.arrived) { angekommenMs = jetztMs; return o.put("status", "angekommen") }
        if (g.offRoute) {
            if (abseitsSeitMs == 0L) abseitsSeitMs = jetztMs
            if (jetztMs - abseitsSeitMs > ABSEITS_MS) { leeren(); return null }
            return o.put("status", "abseits")
        }
        abseitsSeitMs = 0L
        o.put("status", "aktiv").put("restM", Math.round(g.remainingDistanceM)).put("restS", Math.round(g.etaSeconds))
        g.currentManeuver?.let { m ->
            val mj = JSONObject().put("typ", m.type).put("text", m.instruction).put("distM", Math.round(g.distanceToManeuverM))
            if (m.roundaboutExitCount > 0) mj.put("ausfahrt", m.roundaboutExitCount)
            o.put("manoever", mj)
        }
        engine.tempolimitKmh()?.let { o.put("limit", it) }
        return o
    }

    companion object {
        /** Der eine Stand im Kern (Daemon). */
        @JvmField val LAUFZEIT = FahrtRoute()

        /** Älter → keine Position (wie TachoKachelKarte.POS_MAX_ALTER_MS). */
        const val POS_MAX_ALTER_MS = 30_000L
        const val KURS_AB_MPS = 1.4
        /** Notnagel, falls die App ohne Abmeldung starb. */
        const val MAX_ALTER_MS = 12 * 3_600_000L
        /** So lange abseits → die Route ist offensichtlich nicht mehr gewollt. */
        const val ABSEITS_MS = 10 * 60_000L
        const val ANGEKOMMEN_MS = 3 * 60_000L

        /** Rein: Fix zeigen? Nicht aus dem Speicher (letzte Fahrt), nicht 0/0, nicht zu alt. */
        @JvmStatic
        fun brauchbar(f: Fix, jetztMs: Long): Boolean {
            if (f.ausSpeicher || f.lat.isNaN() || f.lng.isNaN() || (f.lat == 0.0 && f.lng == 0.0)) return false
            if (Math.abs(f.lat) > 85 || Math.abs(f.lng) > 180 || f.zeitMs <= 0) return false
            return jetztMs - f.zeitMs in 0..POS_MAX_ALTER_MS
        }
    }
}

/** Route als kleiner JSON-Körper zwischen App und eigenem Kern (nur Loopback). */
object FahrtRouteCodec {
    /** Obergrenze des Meldekörpers (eine Europa-Route mit Führung bleibt deutlich darunter). */
    const val MAX_KOERPER = 4 * 1024 * 1024
    private const val MAX_PUNKTE = 400_000
    private const val MAX_MANOEVER = 5_000

    fun kodiere(punkte: List<GeoPoint>): String {
        val sb = StringBuilder(punkte.size * 6)
        var la = 0L; var ln = 0L
        for (p in punkte) {
            val a = Math.round(p.lat * 1e6); val b = Math.round(p.lng * 1e6)
            zahl(sb, a - la); zahl(sb, b - ln); la = a; ln = b
        }
        return sb.toString()
    }

    private fun zahl(sb: StringBuilder, d: Long) {
        var v = if (d < 0) (d shl 1).inv() else d shl 1
        while (v >= 0x20) { sb.append((((v and 0x1f) or 0x20) + 63).toInt().toChar()); v = v shr 5 }
        sb.append((v + 63).toInt().toChar())
    }

    fun schreibe(route: NavRoute?, ziel: String, angekommen: Boolean = false): String {
        if (route == null || route.points.size < 2) return if (angekommen) "{\"form\":null,\"angekommen\":true}" else "{\"form\":null}"
        val m = JSONArray()
        for (x in route.maneuvers) m.put(JSONArray().put(x.type).put(x.beginShapeIndex).put(x.lengthMeters).put(x.timeSeconds)
            .put(x.roundaboutExitCount).put(x.instruction))
        val t = JSONArray()
        for (x in route.tempolimits) t.put(JSONArray().put(x.von).put(x.bis).put(x.kmh))
        return JSONObject().put("form", kodiere(route.points)).put("ziel", ziel.take(120)).put("manoever", m).put("tempolimits", t)
            .put("m", route.totalDistanceMeters).put("s", route.totalDurationSeconds).toString()
    }

    /** null = unbrauchbar. Manöver mit Index außerhalb der Form werden übergangen, nie verschoben. */
    fun lesen(j: JSONObject): Pair<NavRoute, String>? {
        val punkte = PolylineCodec.decode(j.optString("form", ""))
        if (punkte.size !in 2..MAX_PUNKTE) return null
        if (punkte.any { Math.abs(it.lat) > 90 || Math.abs(it.lng) > 180 }) return null
        val roh = j.optJSONArray("manoever") ?: JSONArray()
        if (roh.length() > MAX_MANOEVER) return null
        val man = ArrayList<RouteManeuver>()
        for (i in 0 until roh.length()) {
            val a = roh.optJSONArray(i) ?: continue
            val idx = a.optInt(1, -1)
            if (idx !in punkte.indices) continue
            man.add(RouteManeuver(instruction = a.optString(5, ""), type = a.optInt(0, 0), beginShapeIndex = idx,
                lengthMeters = a.optDouble(2, 0.0), timeSeconds = a.optDouble(3, 0.0), lat = punkte[idx].lat, lng = punkte[idx].lng,
                roundaboutExitCount = a.optInt(4, 0)))
        }
        return NavRoute(punkte, man, j.optDouble("m", 0.0), j.optDouble("s", 0.0), Tempolimits.ausBein(j.optJSONArray("tempolimits"), 0)) to
            j.optString("ziel", "").take(120)
    }
}
