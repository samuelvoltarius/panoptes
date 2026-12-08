package at.greenchili.surfmate.ui.dialog

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Rundgang 08.12. C-4: Ein großes Rückfrage-Blatt für alle Seiten der Web-Oberfläche.
 *
 * Die Seiten fragen mit `confirm()` bzw. melden mit `alert()` (25 Dateien). Ohne eigene Behandlung zeigt die WebView
 * ein kleines Standardfenster mit Textknöpfen – im Auto aus Armlänge schwer zu treffen. Hier: Text 22 sp, zwei
 * gleich große Knöpfe mit 64 dp Höhe, „Abbrechen“ links. Wegtippen oder Zurück = Abbrechen. Das Ergebnis geht genau
 * einmal an die Seite zurück. Knopftexte kommen aus Android selbst (OK/Abbrechen in der Systemsprache).
 */
object GrosseRueckfrage {

    /** Antwort genau einmal: true = OK, false = Abbrechen. */
    fun zeigen(activity: Activity, text: String?, nurOk: Boolean, antwort: (Boolean) -> Unit): Boolean {
        if (activity.isFinishing) return false
        val d = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        var beantwortet = false
        fun fertig(ok: Boolean) {
            if (beantwortet) return
            beantwortet = true
            antwort(ok)
        }

        val inhalt = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(28), dp(28), dp(28), dp(20))
        }
        val scroll = ScrollView(activity)
        val meldung = TextView(activity).apply {
            this.text = (text ?: "").trim()
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            setLineSpacing(0f, 1.2f)
        }
        scroll.addView(meldung)
        inhalt.addView(scroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(24) })

        val reihe = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        val dialog = AlertDialog.Builder(activity).setView(inhalt).setCancelable(true).create()

        fun knopf(beschriftung: String, ok: Boolean, betont: Boolean): Button = Button(activity).apply {
            this.text = beschriftung
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            if (betont) setTypeface(typeface, Typeface.BOLD)
            minHeight = dp(64)
            minimumHeight = dp(64)
            setOnClickListener { fertig(ok); dialog.dismiss() }
        }
        if (!nurOk) {
            reihe.addView(knopf(activity.getString(android.R.string.cancel), false, false),
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(16) })
        }
        reihe.addView(knopf(activity.getString(android.R.string.ok), true, true),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        inhalt.addView(reihe)

        // Wegtippen/Zurück: bei Rückfragen „Abbrechen“, bei Meldungen gilt sie als gelesen.
        dialog.setOnCancelListener { fertig(nurOk) }
        dialog.setOnDismissListener { fertig(nurOk) }
        return try {
            dialog.show()
            dialog.window?.setLayout(
                (activity.resources.displayMetrics.widthPixels * 0.6f).toInt().coerceAtLeast(dp(420))
                    .coerceAtMost(activity.resources.displayMetrics.widthPixels - dp(32)),
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
            true
        } catch (_: Exception) {
            beantwortet = true   // Seite bekommt das Standardfenster
            false
        }
    }
}
