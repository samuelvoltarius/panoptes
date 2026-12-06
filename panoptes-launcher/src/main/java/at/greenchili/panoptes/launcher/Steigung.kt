package at.greenchili.panoptes.launcher

import android.content.Context
import android.graphics.Canvas
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.util.Locale

/** 0.1.44 (P1): Live-Steigung laut Neigungssensor (Kern `steigung`), nur frische Werte; null = kein Wert. */
data class LauncherSteigung(val pct: Double, val grad: Double)

/**
 * 0.1.44 (P1 Lücken-Paket): Kachel „Steigung“ – Neigung der Straße live, groß in Prozent mit einer gezeichneten
 * Rampe. Der Kern liest den Sensor nur, solange die Kachel sichtbar ist (`?steigung=1` an der Zusammenfassung).
 *
 * Ehrlich: Der Sensor misst die Neigung des Autos (Beschleunigen und Bremsen verfälschen kurz). Welches Vorzeichen
 * „bergauf“ ist, ist am Surf noch nicht am Auto belegt ([VORZEICHEN], Annahme: positiv = bergauf). Ohne frischen
 * Wert zeigt die Kachel „—“ und sagt warum, nie 0 %.
 */
object Steigung {
    /** +1: Sensor positiv = bergauf (Annahme, am Auto ungeprüft). */
    const val VORZEICHEN = 1
    /** Bis zu diesem Betrag (%) gilt die Straße als eben. */
    const val EBEN_BIS = 1.0
    /** Plausibel (Straßen, Parkhausrampen). */
    const val MAX_PCT = 60.0

    fun parse(o: JSONObject?): LauncherSteigung? {
        if (o == null) return null
        val p = o.optDouble("pct", Double.NaN); val g = o.optDouble("grad", Double.NaN)
        if (p.isNaN() || g.isNaN() || Math.abs(p) > MAX_PCT) return null
        return LauncherSteigung(p * VORZEICHEN, g * VORZEICHEN)
    }

    enum class Richtung { BERGAUF, BERGAB, EBEN }

    fun richtung(s: LauncherSteigung?): Richtung? = when {
        s == null -> null
        Math.abs(s.pct) < EBEN_BIS -> Richtung.EBEN
        s.pct > 0 -> Richtung.BERGAUF
        else -> Richtung.BERGAB
    }

    /** „6 %“ (Betrag, ganze Zahl; unter 10 % eine Stelle) oder „—“. */
    fun text(s: LauncherSteigung?, l: Locale = Locale.getDefault()): String {
        val p = s?.pct ?: return ZusatzKacheln.STRICH
        val b = Math.abs(p)
        if (b < EBEN_BIS) return "0 %"
        return (if (b < 10) String.format(l, "%.1f", b) else Math.round(b).toString()) + " %"
    }

    fun richtungText(r: Richtung?): Int = when (r) {
        Richtung.BERGAUF -> R.string.p1_steigung_bergauf
        Richtung.BERGAB -> R.string.p1_steigung_bergab
        Richtung.EBEN -> R.string.p1_steigung_eben
        null -> R.string.p1_steigung_kein_wert
    }

    /** Zeichnung: Rampe im echten Winkel (gedeckelt auf 30° zum Lesen), kleiner Punkt als Auto. */
    fun zeichne(l: Leinwand, s: LauncherSteigung?, p: Palette, w: Float, h: Float) {
        val grad = (s?.grad ?: 0.0).coerceIn(-30.0, 30.0)
        val rad = Math.toRadians(grad)
        val mx = w / 2f; val my = h * 0.62f; val halb = w * 0.42f
        val dx = (Math.cos(rad) * halb).toFloat(); val dy = (Math.sin(rad) * halb).toFloat()
        val farbe = if (s == null) Farbe.alpha(p.onSurfaceVariant, 90) else p.aqua
        // Boden waagrecht (Bezug), darüber die Rampe
        l.linie(mx - halb, my, mx + halb, my, h * 0.012f, Farbe.alpha(p.onSurfaceVariant, 70))
        l.linie(mx - dx, my + dy, mx + dx, my - dy, h * 0.03f, farbe)
        if (s != null) l.ellipse(mx, my - h * 0.05f, h * 0.05f, h * 0.05f, Voll(farbe))
    }
}

/** Ansicht der Kachel; [reg] hängt die Aktualisierung an den Takt der Startseite. */
class SteigungKachel(ctx: Context, private val ui: Ui, reg: (() -> Unit) -> Unit, summary: () -> LauncherSummary?, gross: Boolean) :
    LinearLayout(ctx) {
    private var stand: LauncherSteigung? = null
    private val bild = object : View(ctx) {
        override fun onDraw(c: Canvas) {
            if (width > 0 && height > 0) Steigung.zeichne(AndroidLeinwand(c), stand, ui.p, width.toFloat(), height.toFloat())
        }
    }
    private val zahl: TextView = ui.zahl(ZusatzKacheln.STRICH, if (gross) 44f else 30f)
    private val unter: TextView = ui.leise("", 14f)

    init {
        orientation = VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
        setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(12))
        addView(ui.leise(ctx.getString(R.string.p1_widget_steigung), 14f))
        addView(zahl, ui.lp(-2, -2, oben = 2))
        addView(unter)
        if (gross) addView(bild, ui.lp(-1, 0, 1f, oben = 4))
        contentDescription = ctx.getString(R.string.p1_widget_steigung)
        reg {
            val s = summary()?.steigung
            if (s != stand || zahl.text == ZusatzKacheln.STRICH) {
                stand = s
                zahl.text = Steigung.text(s)
                unter.text = ctx.getString(Steigung.richtungText(Steigung.richtung(s)))
                bild.invalidate()
            }
        }
    }
}
