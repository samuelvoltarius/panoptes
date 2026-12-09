package at.greenchili.panoptes.launcher

import java.io.File

/**
 * Q-5 (0.1.43.41): Die MainActivity steht in mehreren Dateien (MainActivity.kt plus Abschnitts-Dateien mit
 * Erweiterungsfunktionen). Quelltext-Verträge, die früher nur MainActivity.kt gelesen haben, lesen hier alle
 * Teile in der Reihenfolge der alten Datei. [roh] wie `readText()`/`readAllBytes`, [text] mit `\n` statt `\r\n`.
 */
object MainQuelle {
    /** Reihenfolge = Reihenfolge der Abschnitte in der früheren MainActivity.kt. */
    val TEILE = listOf("MainActivity.kt", "MainActivityKacheln.kt", "MainActivityEinstellungen.kt", "MainActivityFelder.kt")

    private fun ordner(): File {
        val rel = "src/main/java/at/greenchili/panoptes/launcher"
        var d: File? = File(System.getProperty("user.dir")).absoluteFile
        while (d != null) {
            if (File(d, "$rel/MainActivity.kt").isFile) return File(d, rel)
            if (File(d, "panoptes-launcher/$rel/MainActivity.kt").isFile) return File(d, "panoptes-launcher/$rel")
            d = d.parentFile
        }
        error("MainActivity.kt nicht gefunden")
    }

    fun roh(): String = TEILE.joinToString("\n") { File(ordner(), it).readText() }

    fun text(): String = roh().replace("\r\n", "\n")
}
