package at.greenchili.panoptes.launcher

import org.json.JSONObject
import java.util.Locale

/**
 * 0.1.44 (D1b, 12.11.: „warum nutzen wir nicht die modelle die wir schon haben aus Panoptes?“ und „es geht ja
 * nicht nur um meinen Surf sondern um alle“): welches Bild die Fahrzeug-Ansicht für ein Modell zeigt.
 *
 * - **Echtes Renderbild** aus Panoptes (`/api/models/art?id=…`, dieselben Bilder wie das Panoptes-Dashboard, Kern
 *   `VehicleArt`): nur für Modelle, für die es wirklich ein eigenes Bild gibt – sonst liefert der Kern eine neutrale
 *   Silhouette, die hier nie gezeigt wird.
 * - **Sonst** die gezeichnete Grundform (Kompakt/SUV/Limousine) in der echten Lackfarbe. Nie ein fremdes Modell:
 *   ein Seal bekommt nie das Dolphin-Bild.
 *
 * Die Renderbilder stammen aus CC-BY-4.0-Modellen von Nazh Design (Sketchfab), verändert für Panoptes; die
 * Namensnennung steht sichtbar unter dem Bild. Alles rein, im Unit-Test für jedes bekannte Modell belegt.
 */
object FahrzeugModelle {
    /** Faltet Schreibweisen: „seal-u“, „Seal U“, „seal_u“ → „sealu“. */
    fun norm(id: String?): String = id?.lowercase(Locale.ROOT)?.filter(Char::isLetterOrDigit) ?: ""

    /** Modelle mit eigenem Renderbild im Kern (wie `VehicleArt.drawableFor`, ohne den neutralen Rückfall). */
    val MIT_BILD = setOf("seal", "sealu", "sealudmi", "dolphin", "atto3", "seagull", "dolphinsurf")

    /** Rückfall ohne gemeinsame Fahrzeugliste: Modelle des Panoptes-Katalogs (manifest.json) und bekannte Namen mit Grundform. */
    val FORM: Map<String, FahrzeugStart.Form> = mapOf(
        // kompakt
        "dolphin" to FahrzeugStart.Form.KOMPAKT, "seagull" to FahrzeugStart.Form.KOMPAKT, "dolphinsurf" to FahrzeugStart.Form.KOMPAKT,
        "dolphinmini" to FahrzeugStart.Form.KOMPAKT,
        // SUV / hoch (Pickup und Van ohne eigene Form: SUV ist am nächsten)
        "atto2" to FahrzeugStart.Form.SUV, "atto3" to FahrzeugStart.Form.SUV, "atto3evo" to FahrzeugStart.Form.SUV,
        "yuanplus" to FahrzeugStart.Form.SUV, "yuanup" to FahrzeugStart.Form.SUV,
        "sealu" to FahrzeugStart.Form.SUV, "sealudmi" to FahrzeugStart.Form.SUV, "songplus" to FahrzeugStart.Form.SUV,
        "songplusdmi" to FahrzeugStart.Form.SUV, "sealion7" to FahrzeugStart.Form.SUV, "tang" to FahrzeugStart.Form.SUV,
        "m6" to FahrzeugStart.Form.SUV, "shark" to FahrzeugStart.Form.SUV,
        // Limousine / flach
        "seal" to FahrzeugStart.Form.LIMOUSINE, "han" to FahrzeugStart.Form.LIMOUSINE, "seal6gt" to FahrzeugStart.Form.LIMOUSINE,
        "seal6dmitouring" to FahrzeugStart.Form.LIMOUSINE, "seal6" to FahrzeugStart.Form.LIMOUSINE,
        "destroyer" to FahrzeugStart.Form.LIMOUSINE, "destroyer05" to FahrzeugStart.Form.LIMOUSINE, "qin" to FahrzeugStart.Form.LIMOUSINE,
        // 0.1.43.56: weitere Modelle der gemeinsamen Liste
        "atto2dmi" to FahrzeugStart.Form.SUV, "seal6dmi" to FahrzeugStart.Form.LIMOUSINE, "dolphingdmi" to FahrzeugStart.Form.KOMPAKT,
        "sealion5dmi" to FahrzeugStart.Form.SUV, "atto8ev" to FahrzeugStart.Form.SUV, "atto8dmp" to FahrzeugStart.Form.SUV,
        "songprodmi" to FahrzeugStart.Form.SUV, "m9" to FahrzeugStart.Form.SUV, "ti7" to FahrzeugStart.Form.SUV,
        "denzaz9gtev" to FahrzeugStart.Form.LIMOUSINE, "denzaz9gtdm" to FahrzeugStart.Form.LIMOUSINE, "denzad9dmi" to FahrzeugStart.Form.SUV,
        "denzab5" to FahrzeugStart.Form.SUV, "denzab8" to FahrzeugStart.Form.SUV, "denzabao3" to FahrzeugStart.Form.SUV
    )

    /** Katalog-Modelle (manifest.json, Stand 0.1.44), für Tests und Bericht. */
    val KATALOG = listOf("seal", "sealion7", "shark", "seal-u", "seal-u-dmi", "dolphin", "atto3", "atto3-evo", "atto2", "han",
        "tang", "m6", "seagull", "seal6-gt", "seal6-dmi-touring", "destroyer",
        "atto2-dmi", "seal6-dmi", "dolphin-g-dmi", "sealion5-dmi", "atto8-ev", "atto8-dmp",
        "song-pro-dmi", "m9", "ti7", "denza-z9gt-ev", "denza-z9gt-dm", "denza-d9-dmi",
        "denza-b5", "denza-b8", "denza-bao3")

    /**
     * Rundgang 08.12. (V-3): die gemeinsame Fahrzeugliste (`assets/gemeinsam/fahrzeuge.json`, gleiche sha256 wie in der
     * App): Modell-Kennung je Name/Alias (klein, nur Buchstaben/Ziffern) und Grundform je Kennung. Mehrdeutige Namen
     * fallen weg (nie raten).
     */
    class Gemeinsam(val alias: Map<String, String>, val form: Map<String, FahrzeugStart.Form>) {
        fun kennung(name: String?): String? = norm(name).takeIf { it.isNotEmpty() }?.let { alias[it] }
    }

    /** `fahrzeuge.json` lesen (rein, im Test belegt); Kaputtes → null (dann gelten Tabelle und Stichworte wie bisher). */
    fun gemeinsamLesen(json: String): Gemeinsam? = try {
        val modelle = JSONObject(json).getJSONArray("modelle")
        val alias = HashMap<String, String?>(); val form = HashMap<String, FahrzeugStart.Form>()
        fun merke(name: String, id: String, kennung: Boolean = false) {
            val n = norm(name); if (n.isEmpty()) return
            if (!alias.containsKey(n) || kennung) alias[n] = id
            else if (alias[n] != null && alias[n] != id && norm(alias[n]) != n) alias[n] = null
        }
        for (i in 0 until modelle.length()) { val id = modelle.getJSONObject(i).getString("id"); merke(id, id, true) }
        for (i in 0 until modelle.length()) {
            val m = modelle.getJSONObject(i); val id = m.getString("id")
            when (m.optString("form")) {
                "kompakt" -> form[id] = FahrzeugStart.Form.KOMPAKT
                "suv" -> form[id] = FahrzeugStart.Form.SUV
                "limousine" -> form[id] = FahrzeugStart.Form.LIMOUSINE
            }
            merke(m.optString("name"), id)
            val al = m.optJSONArray("aliase")
            for (k in 0 until (al?.length() ?: 0)) merke(al!!.optJSONObject(k)?.optString("name") ?: al.optString(k), id)
        }
        @Suppress("UNCHECKED_CAST")
        Gemeinsam(alias.filterValues { it != null } as Map<String, String>, form)
    } catch (_: Throwable) { null }

    @Volatile private var gemeinsam: Gemeinsam? = null
    @Volatile private var gemeinsamGelesen = false

    /** Mitgelieferte Liste aus dem APK (Java-Ressource `assets/gemeinsam/fahrzeuge.json`); im Unit-Test ohne APK null. */
    fun gemeinsam(): Gemeinsam? {
        if (gemeinsamGelesen) return gemeinsam
        gemeinsam = try {
            FahrzeugModelle::class.java.classLoader?.getResourceAsStream("assets/gemeinsam/fahrzeuge.json")
                ?.bufferedReader(Charsets.UTF_8)?.use { gemeinsamLesen(it.readText()) }
        } catch (_: Throwable) { null }
        gemeinsamGelesen = true
        return gemeinsam
    }

    /** Test: feste Liste (null = keine Datei). */
    internal fun setzeGemeinsam(g: Gemeinsam?) { gemeinsam = g; gemeinsamGelesen = true }

    /** Modell-Kennung zu Kennung oder altem Namen („Dolphin Surf“ → seagull), ohne Liste bzw. ohne Treffer null. */
    fun kennung(name: String?): String? = gemeinsam()?.kennung(name)

    /** Zeigt die Ansicht für dieses Modell das echte Renderbild? (alte Namen über die gemeinsamen Aliase) */
    fun hatBild(id: String?): Boolean = norm(id) in MIT_BILD || norm(kennung(id)) in MIT_BILD

    /**
     * Grundform: 0.1.43.39 (V-3) zuerst laut gemeinsamer Fahrzeugliste (`form` über Kennung und `aliase`), nur ohne
     * Liste oder für Namen, die sie nicht kennt (z. B. „Qin“), aus der Tabelle [FORM], sonst nach Stichworten, sonst
     * Kompakt (neutral, kein fremdes Modell).
     */
    fun form(id: String?): FahrzeugStart.Form {
        val n = norm(id)
        gemeinsam()?.let { g -> g.kennung(id)?.let { k -> g.form[k]?.let { return it } } }
        FORM[n]?.let { return it }
        return when {
            listOf("sealu", "sealion", "atto", "tang", "song", "yuan", "suv", "shark").any { n.contains(it) } -> FahrzeugStart.Form.SUV
            listOf("seal", "han", "qin", "destroyer").any { n.contains(it) } -> FahrzeugStart.Form.LIMOUSINE
            else -> FahrzeugStart.Form.KOMPAKT
        }
    }

    /** Namensnennung für das Renderbild (CC BY 4.0), null ohne Bild. */
    fun namensnennung(id: String?): String? = if (hatBild(id)) "3D: Nazh Design · CC BY 4.0 · verändert" else null
}
