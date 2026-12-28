package at.greenchili.panoptes.launcher

import org.json.JSONObject

/**
 * 0.1.43.64 Navigieren im Launcher: reine Regeln und Lesen der Kern-Antworten (Unit-Test LauncherNaviZielTest). Ansicht:
 * MainActivityNavi.kt, Kern: `LauncherNavi`. Suchtext und Koordinaten gehen nur im Körper an den eigenen Kern, nie in eine
 * Adresse oder ins Protokoll.
 */
object NaviZiel {
    /** Wie in der Panoptes-Navigation: ab 1,5 m/s keine Texteingabe. */
    const val FAHRT_AB_KMH = 5.4
    const val SUCHE_AB_ZEICHEN = 3
    const val SUCHE_WARTEN_MS = 450L
    /** Nach „Los“ so lange nachfragen, auch wenn die Übersicht des Kerns noch nichts meldet. */
    const val START_WARTEN_MS = 95_000L

    /** Ohne Tempo entscheidet der Gang (P oder unbekannt). */
    fun tippenErlaubt(kmh: Double?, gear: String?): Boolean = if (kmh != null) kmh <= FAHRT_AB_KMH else gear == null || gear == "P"

    data class Suche(val orte: List<Wohin.Ziel>?, val grund: String?)
    data class Stopp(val name: String, val km: Double?, val kw: Double?, val akkuAn: Double?, val akkuAb: Double?, val min: Double?)
    data class Plan(val nr: String, val km: Double?, val min: Double?, val ladeMin: Double?, val akkuAn: Double?,
                    val stopps: List<Stopp>, val gefuehrt: Int, val verbunden: Boolean, val fahrbar: Boolean)
    data class Vorschau(val plan: Plan?, val grund: String?, val text: String?)
    /** Stand der Führung: startet, laeuft, fehler (mit Grund); [zwischen] = noch offene Zwischenstopps. */
    data class Fuehrung(val zustand: String, val grund: String?, val zwischen: Int)

    fun suche(text: String?): Suche = try {
        val o = JSONObject(text!!)
        if (!o.optBoolean("ok")) Suche(null, grund(o)) else {
            val a = o.optJSONArray("orte")
            Suche((0 until (a?.length() ?: 0)).mapNotNull { Wohin.ziel(a!!.optJSONObject(it)) }, null)
        }
    } catch (_: Exception) { Suche(null, "offline") }

    fun vorschau(text: String?): Vorschau = try {
        val o = JSONObject(text!!)
        val nr = o.optString("nr")
        if (!o.optBoolean("ok") || nr.isEmpty()) Vorschau(null, grund(o), o.optString("text").trim().take(200).ifEmpty { null }) else {
            val a = o.optJSONArray("stopps")
            Vorschau(Plan(nr, o.zahl("km"), o.zahl("min"), o.zahl("lade_min"), o.zahl("akku_an"),
                (0 until (a?.length() ?: 0)).mapNotNull { a!!.optJSONObject(it) }
                    .map { Stopp(it.optString("name").trim(), it.zahl("km"), it.zahl("kw"), it.zahl("akku_an"), it.zahl("akku_ab"), it.zahl("min")) },
                o.optInt("gefuehrt"), o.optBoolean("verbunden", true), o.optBoolean("fahrbar", true)), null, null)
        }
    } catch (_: Exception) { Vorschau(null, "offline", null) }

    /** null = hat geklappt, sonst der Grund. */
    fun befehl(text: String?): String? = try {
        JSONObject(text!!).let { if (it.optBoolean("ok")) null else grund(it) }
    } catch (_: Exception) { "offline" }

    fun fuehrung(o: JSONObject?): Fuehrung? {
        val z = o?.optString("zustand")?.takeIf { it == "startet" || it == "laeuft" || it == "fehler" } ?: return null
        return Fuehrung(z, if (o.isNull("grund")) null else o.optString("grund"), o.optInt("zwischen").coerceIn(0, 5))
    }

    private fun grund(o: JSONObject): String = when {
        o.optString("grund").isNotEmpty() -> o.optString("grund")
        o.optString("code") == "demo" || o.optBoolean("demo") -> "demo"
        else -> "fehler"
    }

    /** Text zu einem Grund des Kerns; Unbekanntes bekommt den allgemeinen Satz. */
    fun grundText(g: String?): Int = when (g) {
        "offline", "keine_antwort", "auftrag" -> R.string.navi_g_offline
        "fahrt" -> R.string.navi_g_fahrt
        "keine_position" -> R.string.navi_g_position
        "planer_verbinden" -> R.string.navi_g_verbinden
        "zu_oft" -> R.string.navi_g_oft
        "kein_netz" -> R.string.navi_g_netz
        "plan_alt" -> R.string.navi_g_alt
        "demo" -> R.string.navi_g_demo
        else -> R.string.navi_g_route
    }

    /** Minuten als (Stunden, Minuten). */
    fun dauer(min: Double?): Pair<Int, Int>? = min?.let { Fahrt3d.restzeit(it * 60) }

    /** Gibt es etwas zu zeigen? Eine laufende oder startende Führung, ein Fehler oder „angekommen“. */
    fun zeigen(s: FahrtStand?, jetztMs: Long): Boolean =
        Fahrt3d.antwortFrisch(s, jetztMs) && (s!!.route != null || s.fuehrung != null)

    /** Eine Zeile zum Stand, solange es kein Manöver gibt; null = es gibt eines. */
    fun meldung(s: FahrtStand?, jetztMs: Long): Int? {
        val f = s?.fuehrung
        if (s?.route == null) return if (f?.zustand == "fehler") grundText(f.grund) else R.string.navi_rechnet
        return when (Fahrt3d.hinweis(s, jetztMs)) {
            Fahrt3d.Hinweis.ANWEISUNG -> null
            Fahrt3d.Hinweis.ABSEITS -> if (f?.zustand == "fehler") grundText(f.grund) else R.string.fahrt3d_abseits_text
            Fahrt3d.Hinweis.ANGEKOMMEN -> R.string.fahrt3d_angekommen
            Fahrt3d.Hinweis.OHNE_POSITION -> R.string.fahrt3d_position
            Fahrt3d.Hinweis.OHNE_ROUTE -> R.string.navi_rechnet
        }
    }

    private fun JSONObject.zahl(k: String): Double? = if (isNull(k)) null else optDouble(k).takeIf { !it.isNaN() && !it.isInfinite() && it >= 0 }
}
