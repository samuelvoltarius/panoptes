package at.greenchili.panoptes.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 0.1.43.47: Leisten und Umgebungs-Kachel ruhen bei Zündung aus. */
class LauncherRuheLeistenTest {
    private fun quelle(n: String) = File("src/main/java/at/greenchili/panoptes/launcher/$n").readText()

    @Test
    fun leisteFragtNurBeiAusdruecklichemAusLangsam() {
        assertEquals(10_000L, Ruhe.leisteMs("off"))
        assertEquals("unbekannt = wie bisher", 2_000L, Ruhe.leisteMs(null))
        assertEquals(2_000L, Ruhe.leisteMs("on"))
        assertTrue(Ruhe.zuendungAus("off"))
        assertFalse(Ruhe.zuendungAus(null))
    }

    /** Langsam fragen ist nur erlaubt, solange die Leiste dann auch weg ist (Rückfahrkamera). */
    @Test
    fun beiZuendungAusIstDieLeisteWeg() {
        assertTrue(quelle("Schnellleiste.kt").contains("if (Ruhe.zuendungAus(acc) || !zeigen("))
        assertTrue(quelle("StatusLeiste.kt").contains("if (!darf || Ruhe.zuendungAus(s?.acc)) { entfernen(); return }"))
    }

    @Test
    fun umgebungHatNurEinenAbfrageThread() {
        val u = quelle("Umgebung.kt")
        assertTrue(u.contains("while (laeuft && meine == runde)"))
        assertTrue(u.contains("if (Ruhe.bildAus)"))
        assertTrue(quelle("MainActivity.kt").contains("Ruhe.bildAus = !bildAn"))
    }
}
