package at.greenchili.panoptes.launcher

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.Executors

/**
 * 0.1.44 (P1 Lücken-Paket): Karte „Wohin?“ – ein Tipp auf „Zuhause“ oder „Arbeit“ startet die Navigation in der
 * gewählten Navi-App; ohne eigene Wahl zeigt der Launcher seit 0.1.43.64 die Vorschau von Panoptes (MainActivityNavi.kt). Die Ziele kommen aus den Panoptes-Orten (Kern `GET /api/launcher/v1/ziele`, nur für die
 * Launcher-APK am Auto; Zuhause = Ort mit Eigenschaft „Zuhause“, Arbeit = Ort „Arbeit“/„Büro“ …). Fehlt ein Ziel, öffnet
 * der Knopf die Orte in Panoptes zum Anlegen – nichts wird geraten. Koordinaten bleiben im Speicher des Launchers.
 */
object Wohin {
    data class Ziel(val name: String, val lat: Double, val lon: Double, val zusatz: String? = null)
    data class Ziele(val zuhause: Ziel?, val arbeit: Ziel?, val orte: List<Ziel> = emptyList())

    const val GOOGLE_MAPS = "com.google.android.apps.maps"
    /** Ziele höchstens so lange merken (Orte ändern sich selten). */
    const val MERKEN_MS = 5 * 60_000L

    internal fun ziel(o: JSONObject?): Ziel? {
        if (o == null) return null
        val lat = o.optDouble("lat", Double.NaN); val lon = o.optDouble("lon", Double.NaN)
        if (lat.isNaN() || lon.isNaN() || Math.abs(lat) > 90 || Math.abs(lon) > 180) return null
        return Ziel(o.optString("name", "").take(80), lat, lon, o.optString("zusatz", "").take(120).ifEmpty { null })
    }

    fun parse(json: String?): Ziele? = try {
        val o = JSONObject(json ?: "")
        Ziele(ziel(o.optJSONObject("zuhause")), ziel(o.optJSONObject("arbeit")),
            o.optJSONArray("orte")?.let { a -> (0 until minOf(a.length(), 12)).mapNotNull { ziel(a.optJSONObject(it)) } } ?: emptyList())
    } catch (_: Exception) { null }

    /**
     * Navigations-Absicht: Google Maps direkt mit Zielführung, jede andere Navi-App über `geo:` mit Ziel und Name
     * (Android-Konvention, von Waze, OsmAnd, Magic Earth … verstanden). Ohne gewählte App das System wählen lassen.
     */
    fun uri(z: Ziel, paket: String?): String {
        val ll = String.format(Locale.ROOT, "%.6f,%.6f", z.lat, z.lon)
        if (paket == GOOGLE_MAPS) return "google.navigation:q=$ll"
        val name = z.name.replace(Regex("[()\\n\\r]"), " ").replace(Regex("\\s+"), " ").trim()
        return "geo:0,0?q=" + ll + (if (name.isNotEmpty()) "(" + java.net.URLEncoder.encode(name, "UTF-8").replace("+", "%20") + ")" else "")
    }

    fun intent(z: Ziel, paket: String?): Intent = Intent(Intent.ACTION_VIEW, Uri.parse(uri(z, paket)))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).apply { if (paket != null && paket != Raster.PANOPTES) setPackage(paket) }

    @Volatile private var gemerkt: Ziele? = null
    @Volatile private var geholt = 0L
    private val io by lazy { Executors.newSingleThreadExecutor() }
    private val haupt by lazy { Handler(Looper.getMainLooper()) }

    /** Ziele holen (gemerkt), Antwort im Haupt-Thread; null = Kern nicht erreichbar. */
    fun holen(client: PanoptesClient, fertig: (Ziele?) -> Unit) {
        val jetzt = System.currentTimeMillis()
        gemerkt?.takeIf { jetzt - geholt < MERKEN_MS }?.let { fertig(it); return }
        io.execute {
            val z = runCatching { parse(client.ziele()) }.getOrNull()
            haupt.post { if (z != null) { gemerkt = z; geholt = System.currentTimeMillis() }; fertig(z ?: gemerkt) }
        }
    }
}

/** Ansicht: „Wohin?“ (Tipp = Navi-App öffnen) und zwei Schnellziele. */
class WohinKachel(
    ctx: Context, private val ui: Ui, client: PanoptesClient, schmal: Boolean,
    private val navi: () -> Unit, private val los: (Wohin.Ziel) -> Unit, private val anlegen: () -> Unit
) : LinearLayout(ctx) {
    private val zuhause: TextView
    private val arbeit: TextView
    private var ziele: Wohin.Ziele? = null

    init {
        orientation = if (schmal) VERTICAL else HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(ui.dp(16), ui.dp(10), ui.dp(12), ui.dp(10))
        val kopf = LinearLayout(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(ui.icon(R.drawable.ic_pn_search, ui.p.onSurface, 24), ui.lp(ui.dp(24), ui.dp(24), rechts = 10))
            addView(ui.text(ctx.getString(R.string.p1_wohin_titel), 18f, 600).apply { maxLines = 1 })
            isClickable = true; foreground = ui.welle(); setOnClickListener { navi() }
            minimumHeight = ui.bd(Mass.TIPPFLAECHE - 8)
        }
        addView(kopf, if (schmal) ui.lp(-1, -2) else ui.lp(0, -2, 1f))
        val knoepfe = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL or Gravity.END }
        zuhause = knopf(ctx, R.drawable.ic_pn_home, R.string.p1_wohin_zuhause) { ziele?.zuhause?.let(los) ?: anlegen() }
        arbeit = knopf(ctx, R.drawable.ic_pn_apps, R.string.p1_wohin_arbeit) { ziele?.arbeit?.let(los) ?: anlegen() }
        knoepfe.addView(zuhause.parent as android.view.View, ui.lp(-2, ui.bd(Mass.TIPPFLAECHE - 8), rechts = 8))
        knoepfe.addView(arbeit.parent as android.view.View, ui.lp(-2, ui.bd(Mass.TIPPFLAECHE - 8)))
        addView(knoepfe, ui.lp(-2, -2, oben = if (schmal) 6 else 0))
        contentDescription = ctx.getString(R.string.p1_wohin_titel)
        Wohin.holen(client) { z -> ziele = z; zeigen() }
        zeigen()
    }

    private fun knopf(ctx: Context, icon: Int, text: Int, f: () -> Unit): TextView {
        val t = ui.text(ctx.getString(text), 15f, 600).apply { maxLines = 1 }
        LinearLayout(ctx).apply {
            gravity = Gravity.CENTER; setPadding(ui.dp(12), 0, ui.dp(14), 0)
            addView(ui.icon(icon, ui.p.onSurface, 20), ui.lp(ui.dp(20), ui.dp(20), rechts = 6))
            addView(t)
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = ui.radius(Mass.RADIUS_RUND); setColor(Farbe.alpha(ui.p.onSurface, 22))
            }
            isClickable = true; foreground = ui.welle(); setOnClickListener { f() }
        }
        return t
    }

    /** Fehlt ein Ziel, wirkt der Knopf leiser (Tipp führt zum Anlegen in Panoptes). */
    private fun zeigen() {
        (zuhause.parent as android.view.View).alpha = if (ziele?.zuhause != null) 1f else 0.55f
        (arbeit.parent as android.view.View).alpha = if (ziele?.arbeit != null) 1f else 0.55f
    }
}
