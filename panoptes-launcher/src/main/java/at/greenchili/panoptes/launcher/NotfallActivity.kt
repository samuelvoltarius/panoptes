package at.greenchili.panoptes.launcher

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Rundgang 08.12. (D-2): einfache Notansicht nach [Notfall.GRENZE] Abstürzen in kurzer Zeit. Nur Android-Bausteine,
 * kein Layout, kein Kern, kein WebView, keine eigene Schrift: nichts, was den Absturz wiederholen könnte.
 * Große Knöpfe (mind. 72 dp hoch), hoher Kontrast.
 */
class NotfallActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val d = resources.displayMetrics.density
        fun dp(v: Int) = Math.round(v * d)
        val spalte = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(48), dp(32), dp(48), dp(32))
        }
        spalte.addView(TextView(this).apply {
            text = getString(R.string.notfall_titel); setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
        })
        spalte.addView(TextView(this).apply {
            text = getString(R.string.notfall_text); setTextColor(Color.rgb(0xD8, 0xDE, 0xE6)); setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            setPadding(0, dp(12), 0, dp(20))
        })
        fun knopf(t: Int, hervor: Boolean = false, f: () -> Unit) = spalte.addView(TextView(this).apply {
            text = getString(t); gravity = Gravity.CENTER; setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f)
            setTextColor(if (hervor) Color.BLACK else Color.WHITE)
            background = GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(if (hervor) Color.rgb(0x5E, 0xE6, 0xD8) else Color.rgb(0x2A, 0x31, 0x3C)) }
            minHeight = dp(72); setPadding(dp(24), dp(12), dp(24), dp(12))
            isClickable = true; isFocusable = true; setOnClickListener { runCatching(f) }
        }, LinearLayout.LayoutParams(dp(560), LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })

        knopf(R.string.notfall_byd, hervor = true) { zumBydStart() }
        knopf(R.string.notfall_home_wahl) { HomeSchalter.androidWahlOeffnen(this) }
        knopf(R.string.notfall_einstellungen) { startActivity(Intent(android.provider.Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        knopf(R.string.notfall_layout_zurueck) { layoutZuruecksetzen(); normalStarten() }
        knopf(R.string.notfall_normal) { normalStarten() }

        setContentView(ScrollView(this).apply { setBackgroundColor(Color.rgb(0x10, 0x14, 0x1A)); addView(spalte) })
    }

    /** Eigenen Startbildschirm-Eintrag abschalten (Android nimmt dann den BYD-Startbildschirm) und dorthin wechseln. */
    private fun zumBydStart() {
        HomeSchalter.setze(this, false)
        HomeSchalter.lokalMerken(this, false)
        Notfall.vergessen(this)
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val kandidaten = packageManager.queryIntentActivities(home, 0)
            .map { HomeKandidat(it.activityInfo.packageName, it.activityInfo.name) }
        val ziel = HomeRueckweg.ziel(packageName, null, kandidaten)
        if (ziel != null) runCatching { startActivity(Intent(home).setClassName(ziel.packageName, ziel.className).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        finish()
    }

    /** Alle gespeicherten Layouts (Parken, Fahren, Laden) weg; das kaputte bleibt zur Fehlersuche liegen. */
    private fun layoutZuruecksetzen() {
        val p = getSharedPreferences(MainActivity.PREFS, MODE_PRIVATE)
        val e = p.edit()
        p.getString(MainActivity.KEY_LAYOUT, null)?.let { e.putString(MainActivity.KEY_LAYOUT_KAPUTT, it) }
        LayoutZustand.ALLE.forEach { z -> e.remove(LayoutZustand.schluessel(z, MainActivity.KEY_LAYOUT)) }
        e.remove(MainActivity.KEY_LAYOUT).commit()
    }

    private fun normalStarten() {
        Notfall.vergessen(this)
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }
}
