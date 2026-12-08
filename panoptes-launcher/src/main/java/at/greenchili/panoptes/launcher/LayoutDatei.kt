package at.greenchili.panoptes.launcher

import java.io.InputStream

/**
 * Rundgang 08.12. (D-1): Layout-Datei sicher lesen. Vorher las der Import die gewählte Datei mit `readBytes()` ganz in den
 * Speicher und prüfte die Größe erst danach; eine große Datei warf den Startbildschirm mit einem Speicherfehler um. Jetzt:
 * höchstens [MAX_BYTES] + 1 Byte lesen und dann abbrechen, tief verschachteltes JSON vor dem Parsen ablehnen (der rekursive
 * JSON-Leser liefe sonst in einen Stapelüberlauf, einen `Error`, den kein `catch (Exception)` fängt).
 * Rein, ohne Android, testbar.
 */
object LayoutDatei {
    const val MAX_BYTES = 256 * 1024
    /** Ein echtes Layout ist höchstens 3 Ebenen tief (Wurzel → Seiten → Seite → Element → Apps); 16 ist reichlich. */
    const val MAX_TIEFE = 16

    enum class Fehler { ZU_GROSS, ZU_TIEF, FORMAT, LESEN }

    /** Ergebnis: entweder ein geprüftes Layout oder ein Fehler, nie eine Ausnahme. */
    data class Ergebnis(val layout: StartLayout?, val fehler: Fehler?)

    /** Liest höchstens [max] + 1 Byte; mehr als [max] = null (zu groß). Wirft nur Lesefehler des Streams. */
    fun begrenztLesen(s: InputStream, max: Int = MAX_BYTES): ByteArray? {
        val puffer = ByteArray(max + 1)
        var n = 0
        while (n < puffer.size) {
            val r = s.read(puffer, n, puffer.size - n)
            if (r < 0) break
            n += r
        }
        return if (n > max) null else puffer.copyOf(n)
    }

    /** Größte Verschachtelung von `{`/`[` außerhalb von Zeichenketten. */
    fun tiefe(text: String): Int {
        var t = 0; var max = 0; var inText = false; var flucht = false
        for (c in text) {
            if (inText) {
                if (flucht) flucht = false
                else if (c == '\\') flucht = true
                else if (c == '"') inText = false
                continue
            }
            when (c) {
                '"' -> inText = true
                '{', '[' -> { t++; if (t > max) max = t }
                '}', ']' -> if (t > 0) t--
            }
        }
        return max
    }

    /** Text prüfen und lesen; jeder Fehler (auch ein `Error` aus dem Leser) wird zu [Fehler.FORMAT]. */
    fun ausText(text: String?): Ergebnis {
        if (text == null) return Ergebnis(null, Fehler.LESEN)
        if (text.length > MAX_BYTES) return Ergebnis(null, Fehler.ZU_GROSS)
        if (tiefe(text) > MAX_TIEFE) return Ergebnis(null, Fehler.ZU_TIEF)
        val l = try { Raster.fromJson(text) } catch (_: Throwable) { null }
        return if (l == null) Ergebnis(null, Fehler.FORMAT) else Ergebnis(l, null)
    }

    /** Ganze Kette für den Import: begrenzt lesen, UTF-8, prüfen. Fehler des Streams = [Fehler.LESEN]. */
    fun lesen(s: InputStream?): Ergebnis {
        if (s == null) return Ergebnis(null, Fehler.LESEN)
        val bytes = try { s.use { begrenztLesen(it) } } catch (_: Throwable) { return Ergebnis(null, Fehler.LESEN) }
            ?: return Ergebnis(null, Fehler.ZU_GROSS)
        return ausText(String(bytes, Charsets.UTF_8))
    }

    /** Gespeichertes Layout beim Start: alles Kaputte (auch zu tief) = null, der Aufrufer nimmt dann das Standard-Layout. */
    fun gespeichert(text: String?): StartLayout? = if (text == null) null else ausText(text).layout
}
