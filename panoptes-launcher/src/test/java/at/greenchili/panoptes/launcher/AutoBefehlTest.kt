package at.greenchili.panoptes.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.1.43.63: „Zusperren“ und „Akku heizen“ im Launcher – drei feste Namen, nie bei laufendem Auto, Rückfrage vor dem Senden. */
class AutoBefehlTest {
    @Test
    fun nurDreiNamen() {
        assertEquals(setOf("zusperren", "akku_an", "akku_aus"), AutoBefehl.AKTIONEN)
        assertEquals("{\"aktion\":\"akku_an\"}", AutoBefehl.body("akku_an"))
        for (n in listOf("aufsperren", "hupe", "licht", "")) assertTrue(n, runCatching { AutoBefehl.body(n) }.isFailure)
    }

    @Test
    fun antwortWirdKlartext() {
        assertEquals(R.string.auto_gesendet, AutoBefehl.text(AutoBefehl.parse("{\"ok\":true}")))
        assertEquals(R.string.auto_nur_aus, AutoBefehl.text(AutoBefehl.parse("{\"ok\":false,\"grund\":\"auto_laeuft\"}")))
        assertEquals(R.string.auto_unklar, AutoBefehl.text(AutoBefehl.parse("{\"ok\":false,\"grund\":\"zustand_unklar\"}")))
        assertEquals(R.string.auto_fehler, AutoBefehl.text(AutoBefehl.parse("kaputt")))
    }

    @Test
    fun beiLaufendemAutoNurDerHinweis() {
        assertTrue(AutoBefehl.autoAn("on"))
        for (a in listOf("off", "charging", null)) assertFalse(AutoBefehl.autoAn(a))
        val m = MainQuelle.text()
        for (f in listOf("zusperrenFragen", "akkuHeizenFragen")) {
            val k = m.substringAfter("internal fun MainActivity.$f()").substringBefore("\n    }\n")
            assertTrue(f, k.indexOf("auto_nur_aus") in 0 until k.indexOf("autoSenden(") && k.contains("frage("))
        }
    }
}
