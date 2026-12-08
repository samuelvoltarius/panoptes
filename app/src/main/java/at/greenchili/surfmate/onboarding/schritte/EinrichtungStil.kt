package at.greenchili.surfmate.onboarding.schritte

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.util.Log

/**
 * 0.1.43.39 (Rundgang U-5): Die native Einrichtung sieht aus wie die Web-Oberfläche – ein Erscheinungsbild.
 *
 * Quelle der Werte: `web/shared/design-tokens.css` (Radien `--radius-lg` 20 px für Karten, Knöpfe 12 px wie `.btn` in
 * `styles.css`), Farben aus `gemeinsam/farben.json` über `colors_m3.xml` (Hintergrund, Fläche, Linie, Hauptaktion),
 * Schrift Sora für Überschriften und Zahlen, Manrope für Text (SIL OFL 1.1, `assets/fonts/`, wie im Startbildschirm).
 * `EinrichtungStilTest` hält die Zahlen gegen die Token-Dateien.
 */
object EinrichtungStil {
    /** Karten (`--radius-lg`). */
    const val RADIUS_KARTE_DP = 20f
    /** Knöpfe (`.btn, button.btn { border-radius: 12px }`). */
    const val RADIUS_KNOPF_DP = 12f
    /** Rand einer gewählten Karte (Web: Auswahlrahmen 2–3 px). */
    const val RAND_GEWAEHLT_DP = 3f
    const val RAND_DP = 1f

    /** Warnfarbe laut farben.json (`warnung`), je Thema; colors_m3 hat keine eigene Warn-Rolle. */
    const val WARNUNG_DUNKEL = "#FFC266"
    const val WARNUNG_HELL = "#9A5B00"

    const val SORA = "fonts/sora.ttf"
    const val MANROPE = "fonts/manrope.ttf"

    private val schriften = HashMap<String, Typeface>()

    fun dunkel(ctx: Context): Boolean =
        (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    fun warnung(ctx: Context): Int = Color.parseColor(if (dunkel(ctx)) WARNUNG_DUNKEL else WARNUNG_HELL)

    /** Gewicht 100–800 als Variationsachse; ohne Datei die Systemschrift (fett ab 600). */
    fun schrift(ctx: Context, datei: String, gewicht: Int): Typeface = synchronized(schriften) {
        schriften.getOrPut("$datei:$gewicht") {
            try {
                Typeface.Builder(ctx.assets, datei).setFontVariationSettings("'wght' $gewicht").build()
            } catch (t: Throwable) {
                Log.w("EinrichtungStil", "Schrift $datei nicht ladbar (${t.javaClass.simpleName}), Systemschrift")
                Typeface.create(Typeface.SANS_SERIF, if (gewicht >= 600) Typeface.BOLD else Typeface.NORMAL)
            }
        }
    }

    fun titel(ctx: Context): Typeface = schrift(ctx, SORA, 700)
    fun text(ctx: Context, fett: Boolean): Typeface = schrift(ctx, MANROPE, if (fett) 700 else 500)
    fun knopf(ctx: Context): Typeface = schrift(ctx, MANROPE, 600)
}
