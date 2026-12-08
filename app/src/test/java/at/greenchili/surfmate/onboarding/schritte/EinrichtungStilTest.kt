package at.greenchili.surfmate.onboarding.schritte

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** U-5 (0.1.43.39): Die Einrichtung nutzt dieselben Werte wie die Web-Oberfläche (Design-Tokens, farben.json, Schriften). */
class EinrichtungStilTest {

    private fun wurzel(): File {
        val d = File("").absoluteFile
        return if (File(d, "app/src/main").isDirectory) d else d.parentFile
    }

    private fun lies(p: String) = File(wurzel(), p).readText(Charsets.UTF_8)

    @Test
    fun radienWieWeb() {
        val tokens = lies("app/src/main/assets/web/shared/design-tokens.css")
        val lg = Regex("--radius-lg:\\s*(\\d+)px").find(tokens)!!.groupValues[1].toFloat()
        assertEquals(lg, EinrichtungStil.RADIUS_KARTE_DP, 0f)
        val styles = lies("app/src/main/assets/web/shared/styles.css")
        val btn = Regex("\\.btn, button\\.btn \\{ border-radius: (\\d+)px").find(styles)!!.groupValues[1].toFloat()
        assertEquals(btn, EinrichtungStil.RADIUS_KNOPF_DP, 0f)
    }

    @Test
    fun warnfarbenWieFarbenJson() {
        val themen = JSONObject(lies("app/src/main/assets/web/shared/gemeinsam/farben.json")).getJSONObject("themen")
        assertEquals(themen.getJSONObject("dunkel").getString("warnung"), EinrichtungStil.WARNUNG_DUNKEL)
        assertEquals(themen.getJSONObject("hell").getString("warnung"), EinrichtungStil.WARNUNG_HELL)
    }

    @Test
    fun schriftenWieLauncher() {
        for (n in listOf("sora.ttf", "manrope.ttf", "sora-OFL.txt", "manrope-OFL.txt")) {
            val app = File(wurzel(), "app/src/main/assets/fonts/$n").readBytes()
            val launcher = File(wurzel(), "panoptes-launcher/src/main/assets/fonts/$n").readBytes()
            assertArrayEquals(n, launcher, app)
        }
        assertEquals("fonts/sora.ttf", EinrichtungStil.SORA)
        assertEquals("fonts/manrope.ttf", EinrichtungStil.MANROPE)
        assertTrue(lies("app/src/main/assets/fonts/sora-OFL.txt").contains("SIL OPEN FONT LICENSE"))
    }

    @Test
    fun keineFestenFlaechenfarbenMehr() {
        for (p in listOf("Assistent.kt", "AssistentAnbindung.kt")) {
            val s = lies("app/src/main/java/at/greenchili/surfmate/onboarding/schritte/$p")
            // Hintergrund/Fläche kommen aus colors_m3 (= farben.json), nicht als feste Zahl
            assertFalse(p, Regex("setBackgroundColor\\(\\s*(0x|Color\\.parseColor)").containsMatchIn(s))
        }
        assertTrue(lies("app/src/main/java/at/greenchili/surfmate/onboarding/schritte/Assistent.kt")
            .contains("md_sys_color_background"))
    }
}
