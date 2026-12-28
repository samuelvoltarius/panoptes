package at.greenchili.panoptes.launcher

import org.json.JSONObject

/**
 * 0.1.43.63: „Zusperren“ und „Akku heizen“ über den engen Kern-Weg `POST /api/launcher/v1/auto`. Nur diese drei Namen; der
 * Kern sendet nur bei belegt ausgeschaltetem Auto. Nie Aufsperren, Hupe, Licht oder Alarm.
 */
object AutoBefehl {
    const val ZUSPERREN = "zusperren"
    const val AKKU_AN = "akku_an"
    const val AKKU_AUS = "akku_aus"
    val AKTIONEN = setOf(ZUSPERREN, AKKU_AN, AKKU_AUS)

    data class Antwort(val ok: Boolean, val grund: String?)

    /** Zündung an laut Kern; „charging“ und unbekannt entscheidet der Kern. */
    fun autoAn(acc: String?): Boolean = acc == "on"

    fun body(aktion: String): String {
        require(aktion in AKTIONEN) { "aktion" }
        return JSONObject().put("aktion", aktion).toString()
    }

    fun parse(json: String?): Antwort = try {
        val o = JSONObject(json ?: "")
        Antwort(o.optBoolean("ok", false), o.optString("grund").takeIf { it.isNotEmpty() })
    } catch (_: Exception) { Antwort(false, "fehler") }

    /** Hinweis zur Antwort; Erfolg heißt „gesendet“, nicht „erledigt“ (die Cloud meldet nichts zurück). */
    fun text(a: Antwort): Int = when {
        a.ok -> R.string.auto_gesendet
        a.grund == "auto_laeuft" || a.grund == "blocked_driving" -> R.string.auto_nur_aus
        a.grund == "zustand_unklar" -> R.string.auto_unklar
        a.grund == "offline" -> R.string.offline
        a.grund == "nicht_launcher" || a.grund == "signatur" || a.grund == "nicht_lokal" -> R.string.klima_nicht_erlaubt
        else -> R.string.auto_fehler
    }
}
