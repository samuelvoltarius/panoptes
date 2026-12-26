package at.greenchili.surfmate.ui.util

import android.app.Activity
import at.greenchili.surfmate.util.DaemonHttpClient
import org.json.JSONObject

/**
 * 0.1.43.55 Werkstattmodus im App-Prozess: Die eigene Karte zeigt gespeicherte Orte, ohne den Server zu fragen. Ist der
 * Bildschirm gesperrt, schließt sie sich gleich wieder; die PIN gibt es im Band auf jeder Panoptes-Seite. Antwortet der
 * Dienst nicht, bleibt die Karte offen: Beim Fahren soll ein Aussetzer sie nicht wegnehmen.
 */
object WerkstattSperre {
    @JvmStatic
    fun schliesseWennGesperrt(activity: Activity) {
        Thread({
            val gesperrt = try {
                val c = DaemonHttpClient.open("/api/werkstatt", "GET", 1500, 1500)
                try {
                    c.responseCode == 200 && JSONObject(c.inputStream.bufferedReader().use { it.readText() })
                        .optBoolean("gesperrt", false)
                } finally {
                    c.disconnect()
                }
            } catch (e: Exception) {
                false
            }
            if (gesperrt) activity.runOnUiThread { if (!activity.isFinishing) activity.finish() }
        }, "WerkstattSperre").start()
    }
}
