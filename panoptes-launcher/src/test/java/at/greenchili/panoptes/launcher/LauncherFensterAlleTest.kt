package at.greenchili.panoptes.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 0.1.43.29 (Launcher-Knopf „Fenster“, 04.12.): Freigabe-Logik des Sammelknopfs „Alle“ (auf / zu / Spalt).
 * Nur im Stand, sonst grau mit Grund; Rückfrage vor jedem Senden; nur der enge Kern-Weg `/api/launcher/v1/fenster`.
 */
class LauncherFensterAlleTest {

    private fun basis(): File = listOf(File("."), File("panoptes-launcher")).first { File(it, "src/main/java").isDirectory }
    private fun lies(rel: String) = File(basis(), rel).readText().replace("\r\n", "\n")
    private fun quelle(n: String) = lies("src/main/java/at/greenchili/panoptes/launcher/$n")

    private fun koerper(vararg f: Pair<String, Int>) = LauncherKoerper(emptyMap(), mapOf(*f), false)

    @Test
    fun sperreMitGrund() {
        assertNull("P, steht", FahrzeugStart.fensterSperre("dach", "P", "on", 0.0))
        assertNull("P, Tempo unbekannt", FahrzeugStart.fensterSperre("dach", "P", "on", null))
        assertNull("Zündung aus, Gang unbekannt", FahrzeugStart.fensterSperre("dach", null, "off", null))
        assertNull("bis 0,5 km/h gilt als Stand", FahrzeugStart.fensterSperre("dach", "P", "on", 0.5))
        assertEquals(FahrzeugStart.FensterSperre.FAHRT, FahrzeugStart.fensterSperre("dach", "D", "on", 30.0))
        assertEquals("Tempo sperrt auch in P", FahrzeugStart.FensterSperre.FAHRT, FahrzeugStart.fensterSperre("dach", "P", "on", 3.0))
        assertEquals(FahrzeugStart.FensterSperre.GANG, FahrzeugStart.fensterSperre("dach", "D", "on", 0.0))
        assertEquals(FahrzeugStart.FensterSperre.GANG, FahrzeugStart.fensterSperre("dach", "R", "on", null))
        assertEquals(FahrzeugStart.FensterSperre.GANG, FahrzeugStart.fensterSperre("dach", "N", "on", 0.0))
        assertEquals("Gang unbekannt bei Zündung an", FahrzeugStart.FensterSperre.GANG, FahrzeugStart.fensterSperre("dach", null, "on", 0.0))
        for (f in listOf("vl", "vr", "hl", "hr", "alle")) assertNull("Seitenfenster frei: $f", FahrzeugStart.fensterSperre(f, "D", "on", 90.0))
        // dieselbe Regel wie darfFenster: frei genau dann, wenn darfFenster
        for (g in listOf("P", "R", "N", "D", null)) for (a in listOf("on", "off", null)) for (t in listOf(null, 0.0, 0.4, 1.0, 50.0))
            assertEquals("$g/$a/$t", FahrzeugStart.darfFenster("dach", g, a, t), FahrzeugStart.fensterSperre("dach", g, a, t) == null)
    }

    @Test
    fun alleKnopfNurMitMindestensZweiBekanntenSeitenfenstern() {
        assertFalse(FahrzeugStart.alleKnopf(null))
        assertFalse(FahrzeugStart.alleKnopf(koerper()))
        assertFalse(FahrzeugStart.alleKnopf(koerper("vl" to 0)))
        assertFalse("Dach zählt nicht", FahrzeugStart.alleKnopf(koerper("vl" to 0, "dach" to 0)))
        assertTrue(FahrzeugStart.alleKnopf(koerper("vl" to 0, "vr" to 40)))
        assertTrue(FahrzeugStart.alleKnopf(koerper("vl" to 0, "vr" to 0, "hl" to 0, "hr" to 0)))
    }

    @Test
    fun vorschlag() {
        assertEquals("auf", FahrzeugStart.alleVorschlag(null))
        assertEquals("auf", FahrzeugStart.alleVorschlag(koerper("vl" to 0, "vr" to 2)))
        assertEquals("zu", FahrzeugStart.alleVorschlag(koerper("vl" to 0, "hr" to 15)))
        assertEquals("Dach offen zählt nicht für Seitenfenster", "auf", FahrzeugStart.alleVorschlag(koerper("vl" to 0, "vr" to 0, "dach" to 80)))
    }

    @Test
    fun vertragMitDemKern() {
        assertEquals("""{"fenster":"alle","ziel":"auf"}""", LauncherContract.fensterBody("alle", "auf"))
        assertEquals("""{"fenster":"alle","ziel":"zu"}""", LauncherContract.fensterBody("alle", "zu"))
        assertEquals("""{"fenster":"alle","ziel":"spalt"}""", LauncherContract.fensterBody("alle", "spalt"))
        for ((f, z) in listOf("alle" to "50", "alle" to "stop", "vl" to "spalt", "dach" to "spalt", "ALLE" to "auf", "alle" to ""))
            assertTrue("$f/$z", runCatching { LauncherContract.fensterBody(f, z) }.isFailure)
        assertFalse("FENSTER bleibt die Liste der Einzelfenster", "alle" in LauncherContract.FENSTER)
    }

    @Test
    fun rueckfrageVorDemSendenUndStandPruefung() {
        val k = quelle("FahrzeugKacheln.kt")
        val tipp = k.substringAfter("fun alleTipp()").substringBefore("private fun senden(")
        assertFalse("nie das Dach über Alle", tipp.contains("FahrzeugStart.DACH"))
        assertFalse("Tipp sendet nie selbst", tipp.contains("fensterSenden("))
        assertTrue("erst nach dem Tipp im Dialog", tipp.contains("setOnClickListener { d.dismiss(); senden(LauncherContract.ALLE, z) }"))
        assertTrue("Abbrechen", tipp.contains("setNegativeButton(R.string.abbrechen, null)"))
        val senden = k.substringAfter("private fun senden(").substringBefore("/** Tempo als")
        assertTrue("Stand noch einmal vor dem Senden", senden.indexOf("darfFenster") in 0 until senden.indexOf("fensterSenden("))
        assertTrue("Pille Alle öffnet den Dialog", k.contains("if (f == LauncherContract.ALLE) alleTipp() else fensterTipp(f)"))
        assertTrue("grau mit Grund", k.contains("sperre.visibility = if (grund != null && liste.isNotEmpty()) View.VISIBLE else View.GONE"))
        val c = quelle("PanoptesClient.kt")
        assertTrue(c.contains("if (fenster == LauncherContract.ALLE) FENSTER_ALLE_LESEN_MS else FENSTER_LESEN_MS"))
    }

    @Test
    fun texteInAllenSprachen() {
        for (o in listOf("values", "values-de", "values-es", "values-fr", "values-it", "values-nl", "values-pt", "values-tr", "values-pl", "values-hu")) {
            val s = lies("src/main/res/$o/strings.xml")
            for (key in listOf("fenster_alle", "fenster_alle_titel", "fenster_alle_auf", "fenster_alle_zu", "fenster_spalt",
                    "fenster_alle_stand", "fenster_alle_achtung", "fenster_sperre_fahrt"))
                assertTrue("$o: $key", s.contains("name=\"$key\""))
        }
    }
}
