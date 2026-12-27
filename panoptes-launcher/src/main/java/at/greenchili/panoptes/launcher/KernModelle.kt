package at.greenchili.panoptes.launcher

import org.json.JSONObject

/**
 * Namensnennung der 3D-Modelle, die der laufende Kern wirklich liefert (`/api/models/manifest`, nur lesen). Gebraucht für
 * Autos, deren Launcher-Bild aus einem eigenen Modell kommt: Panoptes kann für dasselbe Auto noch das Modell eines anderen
 * Urhebers zeigen oder später getauscht bekommen, und unter dem 3D-Auto muss der richtige Name stehen.
 * Höchstens alle 10 Minuten eine Abfrage, nach einem Fehler frühestens nach einer Minute.
 */
object KernModelle {
    const val NEU_MS = 10 * 60_000L
    const val FEHLER_MS = 60_000L
    const val EIGEN = "3D: eigenes Modell"

    @Volatile private var nennungen: Map<String, String> = emptyMap()
    private var naechsteMs = 0L

    fun nennung(id: String): String? = nennungen[id]

    /** Modellliste → Nennung je Modell; CC BY wie in tools/launcher_fahrzeugbilder.py. Unlesbar → null, CC0 → leer (keine Nennung nötig). */
    fun lesen(json: String?): Map<String, String>? = try {
        val liste = JSONObject(json!!).getJSONArray("models")
        val aus = HashMap<String, String>()
        for (i in 0 until liste.length()) {
            val m = liste.optJSONObject(i) ?: continue
            val id = m.optString("id"); val lizenz = m.optString("license"); val autor = m.optString("author").trim().take(60)
            if (id.isEmpty()) continue
            if (lizenz.startsWith("CC-BY-") && autor.isNotEmpty())
                aus[id] = "3D: " + autor + " · CC " + lizenz.removePrefix("CC-").replace(Regex("-(?=[0-9])"), " ") + Namensnennung.VERAENDERT
            else if (lizenz == "eigenes Modell") aus[id] = EIGEN
            else if (lizenz.startsWith("CC0")) aus[id] = ""
        }
        aus
    } catch (_: Exception) { null }

    /** Im Hintergrund aufrufen. */
    @Synchronized
    fun holen(jetzt: Long, laden: () -> String?) {
        if (jetzt < naechsteMs) return
        val neu = lesen(try { laden() } catch (_: Exception) { null })
        if (neu != null) nennungen = neu
        naechsteMs = jetzt + if (neu != null) NEU_MS else FEHLER_MS
    }

    /** Nur für Tests. */
    @Synchronized
    fun leeren() { nennungen = emptyMap(); naechsteMs = 0L }
}
