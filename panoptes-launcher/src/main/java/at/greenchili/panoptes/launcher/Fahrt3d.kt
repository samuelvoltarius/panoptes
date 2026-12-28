package at.greenchili.panoptes.launcher

import org.json.JSONObject
import java.util.Locale

/** Nächstes Manöver der Panoptes-Route ([typ] = Valhalla-Zählung wie im Kern, ManoeverPfeil). */
data class FahrtManoever(val typ: Int, val text: String, val distM: Double?, val ausfahrt: Int?)

data class FahrtRouteStand(val id: Long, val ziel: String?, val form: String?, val status: String,
                           val restM: Double?, val restS: Double?, val manoever: FahrtManoever?, val limit: Int?)

/** Antwort von `GET /api/launcher/v1/fahrt`; [empfangenMs] = wann sie hier ankam (für das wahre Alter der Position). */
data class FahrtStand(val lat: Double?, val lng: Double?, val alterMs: Long, val kurs: Double?, val karte: String,
                      val kmh: Double?, val route: FahrtRouteStand?, val empfangenMs: Long,
                      /** 0.1.43.64: Stand der Führung (startet, läuft, Fehler), null = keine. */
                      val fuehrung: NaviZiel.Fuehrung? = null)

/**
 * 0.1.43.52 Vorlage „Fahrt 3D“: reine Regeln (Unit-Test LauncherFahrt3dTest). Ansicht: [FahrtAnsicht].
 *
 * Was gezeigt wird, kommt nur aus echten Daten: Position (GPS vom Kern), Straßen/Namen/Gebäude (Kacheln der gewählten Karte,
 * gezeichnet von `launcher-fahrt.js`), Route und Manöver (eigene Navigation in Panoptes), Tempo und Akku (Auto). Ampeln
 * nur mit der Community-Karte (Ort, keine Farbe); Fahrspuren und Zebrastreifen nur, wo OpenStreetMap sie kennt. Eine Route in Apple CarPlay oder
 * Android Auto gibt das Auto nicht heraus; dann bleibt die Straße ohne Route.
 */
object Fahrt3d {
    const val VORLAGE = "fahrt3d"
    const val SEITE = "http://127.0.0.1:8180/local/launcher-fahrt.html"
    const val KEY_AUTO = "fahrt3d_auto"
    const val KEY_ANSICHT = "fahrt3d_ansicht"

    const val FAHREN = "fahren"
    const val PARKEN = "parken"

    /** Ältere Position gilt als weg (dann „Position wird gesucht“, kein Pfeil, keine Entfernung). */
    const val POSITION_MAX_MS = 30_000L
    /** Manöver und Tempo aus der Fahrt-Abfrage nur, solange die Antwort frisch ist. */
    const val ANTWORT_MAX_MS = 6_000L

    // ---------- Lesen ----------

    /** Antwort lesen; die Linie schickt der Kern nur einmal, danach gilt die von [alt] mit derselben Nummer. null = unlesbar. */
    fun lesen(text: String?, alt: FahrtStand?, jetztMs: Long): FahrtStand? = try {
        val o = JSONObject(text!!)
        if (!o.optBoolean("ok")) null else {
            val p = o.optJSONObject("pos")
            val lat = p?.zahl("lat")?.takeIf { it in -90.0..90.0 }
            val lng = p?.zahl("lng")?.takeIf { it in -180.0..180.0 }
            val da = lat != null && lng != null
            val karte = o.optString("karte").takeIf { it == "community" || it == "osm" } ?: "keine"
            FahrtStand(if (da) lat else null, if (da) lng else null, p?.optLong("alterMs", Long.MAX_VALUE) ?: Long.MAX_VALUE,
                p?.zahl("kurs")?.takeIf { it in 0.0..360.0 }, karte, o.zahl("kmh")?.takeIf { it in 0.0..300.0 },
                route(o.optJSONObject("route"), alt?.route), jetztMs, NaviZiel.fuehrung(o.optJSONObject("fuehrung")))
        }
    } catch (_: Exception) { null }

    private fun route(o: JSONObject?, alt: FahrtRouteStand?): FahrtRouteStand? {
        val id = o?.optLong("id", 0L)?.takeIf { it > 0 } ?: return null
        val m = o.optJSONObject("manoever")?.let {
            FahrtManoever(it.optInt("typ"), it.optString("text").trim(), it.zahl("distM")?.takeIf { d -> d >= 0 }, it.optInt("ausfahrt").takeIf { a -> a in 1..12 })
        }
        return FahrtRouteStand(id, o.optString("ziel").trim().ifEmpty { null },
            o.optString("form").ifEmpty { null } ?: alt?.takeIf { it.id == id }?.form,
            o.optString("status"), o.zahl("restM")?.takeIf { it >= 0 }, o.zahl("restS")?.takeIf { it >= 0 }, m, o.optInt("limit").takeIf { it in 5..200 })
    }

    private fun JSONObject.zahl(k: String): Double? = if (isNull(k)) null else optDouble(k).takeIf { !it.isNaN() && !it.isInfinite() }

    /** Route, deren Linie der Kern nicht noch einmal schicken muss (0 = schick sie). */
    fun bekannt(s: FahrtStand?): Long = s?.route?.takeIf { it.form != null }?.id ?: 0L

    // ---------- Gilt der Stand noch? ----------

    fun antwortFrisch(s: FahrtStand?, jetztMs: Long): Boolean = s != null && jetztMs - s.empfangenMs in 0..ANTWORT_MAX_MS

    fun positionDa(s: FahrtStand?, jetztMs: Long): Boolean =
        s?.lat != null && s.alterMs in 0..POSITION_MAX_MS && s.alterMs + (jetztMs - s.empfangenMs) in 0..POSITION_MAX_MS

    /** Was links oben steht. */
    enum class Hinweis { ANWEISUNG, ABSEITS, ANGEKOMMEN, OHNE_POSITION, OHNE_ROUTE }

    fun hinweis(s: FahrtStand?, jetztMs: Long): Hinweis {
        if (!antwortFrisch(s, jetztMs) || !positionDa(s, jetztMs)) return Hinweis.OHNE_POSITION
        val r = s!!.route ?: return Hinweis.OHNE_ROUTE
        return when (r.status) {
            "aktiv" -> if (r.manoever != null) Hinweis.ANWEISUNG else Hinweis.OHNE_ROUTE
            "abseits" -> Hinweis.ABSEITS
            "angekommen" -> Hinweis.ANGEKOMMEN
            else -> Hinweis.OHNE_POSITION
        }
    }

    /** Tempo: jede Sekunde aus der Fahrt-Abfrage; ohne sie der Wert der normalen Abfrage (dort wird Alter schon behandelt). */
    fun tempo(s: FahrtStand?, summary: Double?, jetztMs: Long): Double? = if (antwortFrisch(s, jetztMs)) s!!.kmh else summary

    fun limit(s: FahrtStand?, summary: Int?, jetztMs: Long): Int? =
        (if (antwortFrisch(s, jetztMs)) s!!.route?.takeIf { it.status == "aktiv" }?.limit else null) ?: summary

    // ---------- Fahren oder Parken ----------

    /** Losfahren sofort; Parken erst, wenn es [LayoutZustand.HALTEN_MS] anliegt (kein Hin und Her beim Rangieren). */
    class Wechsel(start: String = PARKEN) {
        var ansicht = start
            private set
        private var parkenSeit = 0L

        /** true = Ansicht hat gewechselt. [auto] aus: es gilt nur [wahl]. */
        fun melde(auto: Boolean, wahl: String?, gear: String?, acc: String?, laedt: Boolean?, kmh: Double?, jetztMs: Long): Boolean {
            val alt = ansicht
            if (!auto) { parkenSeit = 0L; ansicht = if (wahl == FAHREN) FAHREN else PARKEN; return ansicht != alt }
            when (LayoutZustand.ermitteln(gear, acc, laedt, kmh)) {
                LayoutZustand.FAHREN -> { parkenSeit = 0L; ansicht = FAHREN }
                null -> parkenSeit = 0L
                else -> if (alt == FAHREN) {
                    if (parkenSeit == 0L) parkenSeit = jetztMs
                    if (jetztMs - parkenSeit >= LayoutZustand.HALTEN_MS) { parkenSeit = 0L; ansicht = PARKEN }
                }
            }
            return ansicht != alt
        }
    }

    /** Abstand bis zur nächsten Fahrt-Abfrage; null = keine (Parkansicht: nur einmal beim Öffnen). Im Stau ruhiger. */
    fun taktMs(ansicht: String, sichtbar: Boolean, kmh: Double?): Long? = when {
        !sichtbar || ansicht != FAHREN -> null
        kmh != null && kmh < 1.0 -> 3_000L
        else -> 1_000L
    }

    /** Seite, die ganz von „Fahrt 3D“ gefüllt wird: nur die Kachel allein und in voller Größe. */
    fun seiteGefuellt(elemente: List<Element>): Boolean =
        elemente.size == 1 && elemente[0].kachel == Kachel.FAHRT3D && elemente[0].b == Raster.SPALTEN && elemente[0].h == Raster.ZEILEN

    // ---------- Texte ----------

    /** „80 m“, „350 m“, „1,2 km“, „14 km“; auf der Straße lesbar gerundet. */
    fun strecke(m: Double?, l: Locale = Locale.getDefault()): String = when {
        m == null -> ZusatzKacheln.STRICH
        m < 100 -> "${Math.round(m / 10) * 10} m"
        m < 975 -> "${Math.round(m / 50) * 50} m"
        m < 9_950 -> String.format(l, "%.1f km", m / 1000)
        else -> "${Math.round(m / 1000)} km"
    }

    /** Restzeit als (Stunden, Minuten); null = unbekannt. Unter einer Minute zählt als 1. */
    fun restzeit(s: Double?): Pair<Int, Int>? {
        val min = maxOf(1, Math.round((s ?: return null) / 60).toInt())
        return min / 60 to min % 60
    }

    /** Symbol zu einem Manöver und ob es gespiegelt wird (links = gespiegeltes rechts); null = kein Pfeil, nie geraten. */
    fun pfeil(typ: Int): Pair<Int, Boolean>? = when (typ) {
        4, 5, 6 -> R.drawable.ic_weg_ziel to false
        9, 18, 20, 23 -> R.drawable.ic_weg_halbrechts to false
        16, 19, 21, 24 -> R.drawable.ic_weg_halbrechts to true
        10 -> R.drawable.ic_weg_rechts to false
        15 -> R.drawable.ic_weg_rechts to true
        11 -> R.drawable.ic_weg_scharfrechts to false
        14 -> R.drawable.ic_weg_scharfrechts to true
        13 -> R.drawable.ic_weg_wenden to false
        12 -> R.drawable.ic_weg_wenden to true
        17, 22 -> R.drawable.ic_weg_gerade to false
        25, 37 -> R.drawable.ic_weg_einfaedeln to false
        38 -> R.drawable.ic_weg_einfaedeln to true
        26, 27 -> R.drawable.ic_weg_kreisel to false
        else -> null
    }

    /** Pflichtangabe zur Karte; null = es ist keine Karte gewählt. */
    fun nennung(karte: String): String? = when (karte) {
        "osm" -> "© OpenStreetMap"
        "community" -> "© OpenStreetMap · Protomaps"
        else -> null
    }

    // ---------- Seite ----------

    /** Nur Modell und Lackfarbe in der Adresse; Position und Route gehen über [nachricht] (evaluateJavascript). */
    fun url(modell: String?, farbe: String?): String {
        val f = farbe?.takeIf { Regex("^#[0-9A-Fa-f]{6}$").matches(it) } ?: "#E8E8EC"
        return SEITE + "?modell=" + enc(modell.orEmpty()) + "&farbe=" + enc(f)
    }

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")

    /** Farben für die Seite aus der Palette; die Route auf Hell kräftiger als das Text-Grün, damit sie leuchtet. */
    fun farben(p: Palette): JSONObject = JSONObject().put("grund", hex(p.background)).put("schrift", hex(p.onSurface))
        .put("route", if (p.hell) "#4C9A0B" else hex(p.lime)).put("akzent", hex(p.aqua)).put("hell", p.hell)

    fun hex(c: Int): String = String.format(Locale.ROOT, "#%06X", c and 0xFFFFFF)

    /** Zustand für `window.fahrt.zustand`; die Linie nur, wenn die Seite sie noch nicht hat ([mitForm]). */
    fun nachricht(ansicht: String, s: FahrtStand?, farben: JSONObject, untenDp: Int, mitForm: Boolean, jetztMs: Long): String {
        val o = JSONObject().put("ansicht", ansicht).put("farben", farben).put("unten", untenDp)
        if (s == null || ansicht != FAHREN) return o.toString()
        o.put("karte", s.karte)
        s.kmh?.let { o.put("kmh", it) }
        if (positionDa(s, jetztMs)) o.put("pos", JSONObject().put("lat", s.lat).put("lng", s.lng).also { p -> s.kurs?.let { p.put("kurs", it) } })
        val r = s.route?.takeIf { it.status != "angekommen" }
        o.put("route", if (r == null) JSONObject.NULL else JSONObject().put("id", r.id).put("status", r.status)
            .also { if (mitForm && r.form != null) it.put("form", r.form) })
        return o.toString()
    }

    /** Nummer der Route, deren Linie die Seite nach einer gesendeten Fahr-Nachricht hat; ohne Route hat sie ihre Linie vergessen. */
    fun linieBeiSeite(s: FahrtStand?, bisher: Long, jetztMs: Long): Long {
        if (s == null) return bisher
        val r = s.route?.takeIf { it.status != "angekommen" } ?: return 0L
        return if (r.form != null && positionDa(s, jetztMs)) r.id else bisher
    }

    /** Zeile unter dem Pfeil. Vor dem Ziel steht dessen Name: der Satz der Navigation („Ziel erreicht“) stimmt erst am Ziel. */
    fun anweisung(r: FahrtRouteStand?): String {
        val m = r?.manoever ?: return ""
        return if (m.typ in 4..6) r.ziel.orEmpty() else m.text.orEmpty()
    }

    /** Antwort von `window.fahrt.lese()` (evaluateJavascript liefert einen JSON-Text in Anführungszeichen). */
    data class Seitenstand(val strasse: String?, val karte: String, val auto: String)

    fun seitenstand(roh: String?): Seitenstand? = try {
        val innen = org.json.JSONTokener(roh!!).nextValue() as String
        val o = JSONObject(innen)
        Seitenstand(o.optString("strasse").trim().take(80).ifEmpty { null }, o.optString("karte"), o.optString("auto"))
    } catch (_: Exception) { null }

    // ---------- Einfache Skizze (ohne 3D) ----------

    /** Linie (Polyline mit 6 Nachkommastellen) als lat/lng-Paare; kaputte Enden werden abgeschnitten. */
    fun linie(form: String?): DoubleArray {
        val s = form ?: return DoubleArray(0)
        val aus = ArrayList<Double>(); var i = 0; var lat = 0L; var lng = 0L
        fun wert(): Long? {
            var r = 0L; var shift = 0
            while (true) {
                if (i >= s.length || shift > 45) return null
                val b = s[i++].code - 63
                if (b < 0) return null
                r = r or ((b and 31).toLong() shl shift); shift += 5
                if (b < 32) return if (r and 1L != 0L) (r shr 1).inv() else r shr 1
            }
        }
        while (i < s.length) { lat += wert() ?: break; lng += wert() ?: break; aus += lat / 1e6; aus += lng / 1e6 }
        return aus.toDoubleArray()
    }

    /** Punkte der Linie in Metern um die Position (x = Ost, y = Nord), nur im Umkreis; Lücken als NaN. */
    fun umkreis(linie: DoubleArray, lat: Double, lng: Double, radiusM: Double): FloatArray {
        val mLat = 111_320.0; val mLng = mLat * Math.cos(Math.toRadians(lat))
        val aus = ArrayList<Float>(); var offen = false
        for (i in 0 until linie.size / 2) {
            val x = (linie[2 * i + 1] - lng) * mLng; val y = (linie[2 * i] - lat) * mLat
            if (Math.abs(x) <= radiusM && Math.abs(y) <= radiusM) { aus += x.toFloat(); aus += y.toFloat(); offen = true }
            else if (offen) { aus += Float.NaN; aus += Float.NaN; offen = false }
        }
        return aus.toFloatArray()
    }
}
