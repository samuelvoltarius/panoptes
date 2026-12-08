package at.greenchili.surfmate.navmap.nav

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** V-5 (0.1.43.39): Melder der Führung an den Kern – selten, nur Restzeit und Namen. */
class AnkunftMelderTest {

    @Test
    fun ersterStandUndNeuesZielSofort() {
        assertTrue(AnkunftMelder.faellig(600, "Wien", -1, null, 0L, 1_000L))
        assertTrue(AnkunftMelder.faellig(600, "Linz", 600, "Wien", 1_000L, 2_000L))
    }

    @Test
    fun sonstHoechstensJedeMinute() {
        // Restzeit läuft normal ab → nicht fällig vor einer Minute
        assertFalse(AnkunftMelder.faellig(590, "Wien", 600, "Wien", 0L, 10_000L))
        assertTrue(AnkunftMelder.faellig(540, "Wien", 600, "Wien", 0L, AnkunftMelder.NEU_NACH_MS))
    }

    @Test
    fun sprungSofort() {
        assertTrue(AnkunftMelder.faellig(600 + AnkunftMelder.SPRUNG_S + 20, "Wien", 600, "Wien", 0L, 10_000L))
    }

    @Test
    fun koerperOhnePosition() {
        val o = JSONObject(AnkunftMelder.koerper(900, "Wien", "Ladesäule Melk"))
        assertEquals(setOf("rest_s", "ziel", "stopp"), o.keySet())
        assertEquals(setOf("rest_s", "ziel"), JSONObject(AnkunftMelder.koerper(900, "Wien", " ")).keySet())
        assertTrue(JSONObject(AnkunftMelder.ende()).getBoolean("ende"))
    }

    private fun JSONObject.keySet(): Set<String> = keys().asSequence().toSet()
}
