package at.greenchili.panoptes.launcher

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/**
 * Rundgang 08.12. (EINBAU „Auto – surfmate“): Der Launcher hat eine eigene Kopie der gemeinsamen Dateien
 * (`assets/gemeinsam/`, Quelle panoptes-gemeinsam 58ce447). Kopie unverändert (sha256 laut QUELLE.txt, gleiche Bytes wie
 * in der App), Fahrzeug-Aliase und Grundformen aus `fahrzeuge.json`, Signalfarben und Palette aus `farben.json`.
 */
class LauncherGemeinsamTest {
    private fun basis() = if (File("src/main").isDirectory) File(".") else File("panoptes-launcher")
    private fun gemeinsam(n: String) = File(basis(), "src/main/assets/gemeinsam/$n")
    private fun app(n: String) = File(basis().canonicalFile.parentFile, "app/src/main/assets/web/shared/gemeinsam/$n")
    private val fahrzeuge by lazy { JSONObject(gemeinsam("fahrzeuge.json").readText(Charsets.UTF_8)) }
    private val farben by lazy { JSONObject(gemeinsam("farben.json").readText(Charsets.UTF_8)).getJSONObject("themen") }

    @After
    fun aufraeumen() = FahrzeugModelle.setzeGemeinsam(null)

    private fun sha(f: File) = MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }

    @Test
    fun kopieUnveraendertUndGleichWieInDerApp() {
        val quelle = gemeinsam("QUELLE.txt").readText(Charsets.UTF_8)
        assertTrue(quelle.contains("c59e53c"))
        val zeilen = Regex("^sha256 ([0-9a-f]{64})  (\\S+)$", RegexOption.MULTILINE).findAll(quelle).toList()
        assertEquals(setOf("fahrzeuge.json", "glossar.json", "farben.json"), zeilen.map { it.groupValues[2] }.toSet())
        for (z in zeilen) {
            val f = gemeinsam(z.groupValues[2])
            assertEquals("${f.name}: sha256 wie QUELLE.txt (Zeilenenden nicht umwandeln)", z.groupValues[1], sha(f))
            assertArrayEquals("${f.name}: gleiche Bytes wie die App-Kopie", app(f.name).readBytes(), f.readBytes())
            JSONObject(f.readText(Charsets.UTF_8))
        }
    }

    @Test
    fun aliaseUndGrundformAusDerFahrzeugliste() {
        val g = FahrzeugModelle.gemeinsamLesen(gemeinsam("fahrzeuge.json").readText(Charsets.UTF_8))!!
        assertNull(FahrzeugModelle.gemeinsamLesen("kaputt"))
        // Heute ohne Liste (Unit-Test ohne APK): Tabelle; das Ergebnis je bekanntem Namen bleibt mit Liste gleich
        FahrzeugModelle.setzeGemeinsam(null)
        val ohne = FahrzeugModelle.FORM.keys.associateWith { FahrzeugModelle.form(it) }
        val bildOhne = listOf("Dolphin Surf", "dolphinsurf", "sealu", "seal-u-dmi", "Seal U", "seagull", "xyz").associateWith { FahrzeugModelle.hatBild(it) }
        FahrzeugModelle.setzeGemeinsam(g)
        for ((k, f) in ohne) assertEquals("unverändert: $k", f, FahrzeugModelle.form(k))
        for ((k, b) in bildOhne) assertEquals("unverändert: $k", b, FahrzeugModelle.hatBild(k))
        val modelle = fahrzeuge.getJSONArray("modelle")
        for (i in 0 until modelle.length()) {
            val m = modelle.getJSONObject(i); val id = m.getString("id")
            val soll = when (m.getString("form")) {
                "suv" -> FahrzeugStart.Form.SUV; "limousine" -> FahrzeugStart.Form.LIMOUSINE; else -> FahrzeugStart.Form.KOMPAKT
            }
            assertEquals(id, id, g.kennung(id))
            assertEquals("Grundform $id", soll, FahrzeugModelle.form(id))
            val al = m.getJSONArray("aliase")
            for (k in 0 until al.length()) {
                val name = al.getJSONObject(k).getString("name")
                assertEquals("Alias $name", id, FahrzeugModelle.kennung(name))
                assertEquals("Grundform über Alias $name", soll, FahrzeugModelle.form(name))
            }
            // Tabelle im Code widerspricht der Liste nie
            FahrzeugModelle.FORM[FahrzeugModelle.norm(id)]?.let { assertEquals("FORM $id", soll, it) }
        }
        // alte gespeicherte Namen
        assertEquals("seagull", FahrzeugModelle.kennung("Dolphin Surf"))
        assertEquals("seagull", FahrzeugModelle.kennung("dolphinsurf"))
        assertEquals("seal-u", FahrzeugModelle.kennung("sealu"))
        assertTrue(FahrzeugModelle.hatBild("BYD Dolphin Surf"))
        assertTrue(FahrzeugModelle.hatBild("Dolphin Mini"))
        assertTrue(FahrzeugModelle.hatBild("Sealion 7")); assertFalse("nie ein fremdes Bild", FahrzeugModelle.hatBild("Sealion 99"))
        assertNull(FahrzeugModelle.kennung("xyz"))
        // Katalog-Modelle (manifest.json) stehen alle in der Liste
        for (id in FahrzeugModelle.KATALOG) assertEquals(id, id, g.kennung(id))
    }

    @Test
    fun katalogJsonKenntDieGemeinsamenAliase() {
        val k = FahrzeugBild.katalogLesen(File(basis(), "src/main/assets/fahrzeug/katalog.json").readText(Charsets.UTF_8))
        val modelle = fahrzeuge.getJSONArray("modelle")
        for (i in 0 until modelle.length()) {
            val m = modelle.getJSONObject(i); val id = m.getString("id")
            val ziel = k.asset[FahrzeugModelle.norm(id)] ?: k.foto[FahrzeugModelle.norm(id)] ?: continue
            val al = m.getJSONArray("aliase")
            for (j in 0 until al.length()) {
                val n = FahrzeugModelle.norm(al.getJSONObject(j).getString("name"))
                assertEquals("katalog.json alias $n", ziel, k.asset[n] ?: k.foto[n])
            }
        }
        assertEquals("seagull", k.asset["dolphinsurf"])
        assertEquals("seal-u-dmi", k.foto["sealudmi"] ?: k.asset["sealudmi"])
    }

    private fun farbe(thema: String, rolle: String) =
        (farben.getJSONObject(thema).getString(rolle).removePrefix("#").toLong(16) or 0xFF000000L).toInt()

    @Test
    fun paletteUndSignalfarbenAusFarbenJson() {
        for ((thema, p) in listOf("dunkel" to PanoptesStil.DUNKEL, "hell" to PanoptesStil.HELL)) {
            assertEquals("$thema hintergrund", farbe(thema, "hintergrund"), p.background)
            assertEquals("$thema flaeche", farbe(thema, "flaeche"), p.surface)
            assertEquals("$thema text", farbe(thema, "text"), p.onSurface)
            assertEquals("$thema text_leise", farbe(thema, "text_leise"), p.onSurfaceVariant)
            assertEquals("$thema text_gedaempft", farbe(thema, "text_gedaempft"), p.outline)
            assertEquals("$thema info", farbe(thema, "info"), p.aqua)
            assertEquals("$thema hauptaktion", farbe(thema, "hauptaktion"), p.lime)
            assertEquals("$thema auf_hauptaktion", farbe(thema, "auf_hauptaktion"), p.onPrimary)
            assertEquals("$thema warnung", farbe(thema, "warnung"), p.warning)
            assertEquals("$thema fehler", farbe(thema, "fehler"), p.danger)
            assertEquals("$thema Signal warnung", farbe(thema, "warnung"), Signal.warnung(p))
            assertEquals("$thema Signal ok = erfolg", farbe(thema, "erfolg"), Signal.ok(p))
        }
        assertEquals(farbe("dunkel", "info"), Signal.AKZENT_L3)
    }
}
