package at.greenchili.surfmate.gesundheit

import android.app.Application
import android.os.Debug
import android.util.Log

/**
 * 0.1.43.27 (SPEICHER_ANLAUF_014327): Speicherzeile des App-Prozesses, analog zur MEM-Zeile des Kamera-Daemons.
 *
 * Am Auto stand nach dem Start VmHWM 320 MB bei RSS 151 MB, ohne Aufschlüsselung. Im Emulator (ohne echte GPU,
 * ohne zram) war die Spitze nicht nachzustellen: HWM lag dort nur ~10 MB über RSS. Die Zeile zeigt deshalb genau
 * das, was im Emulator fehlt: Grafik (GPU-Speicher der WebView im App-Prozess), Swap (das Auto hat 4 GB zram) und
 * die Aufteilung Java/nativ/Code. Zeitpunkte: 5 s, 30 s, 2 min, 10 min nach dem Start, danach alle 30 min, dazu bei
 * jedem onTrimMemory. Liest nur /proc/self/status und Debug.MemoryInfo, schreibt nur ins App-Log.
 */
object AppSpeicherProtokoll {

    const val TAG = "AppSpeicher"
    private val ANLAUF_MS = longArrayOf(5_000L, 30_000L, 120_000L, 600_000L)
    private const val TAKT_MS = 30L * 60_000L

    @Volatile private var gestartet = false

    /** Einmal je Prozess aus Application.onCreate (nur Hauptprozess). */
    @JvmStatic
    fun starten(app: Application) {
        if (gestartet) return
        gestartet = true
        val t0 = android.os.SystemClock.elapsedRealtime()
        val faden = Thread({
            try {
                for (ziel in ANLAUF_MS) {
                    schlafenBis(t0 + ziel)
                    schreiben(app, "${ziel / 1000}s")
                }
                while (true) {
                    Thread.sleep(TAKT_MS)
                    schreiben(app, "takt")
                }
            } catch (_: InterruptedException) {
                // Prozessende
            }
        }, "AppSpeicher")
        faden.isDaemon = true
        faden.priority = Thread.MIN_PRIORITY
        faden.start()
    }

    /** Aus Application.onTrimMemory: zeigt, ob und wann das System die App zurückgedrängt hat. */
    @JvmStatic
    fun beiTrim(app: Application, stufe: Int) {
        Thread({ schreiben(app, "trim$stufe") }, "AppSpeicherTrim").apply { isDaemon = true }.start()
    }

    private fun schlafenBis(zeit: Long) {
        val rest = zeit - android.os.SystemClock.elapsedRealtime()
        if (rest > 0) Thread.sleep(rest)
    }

    private fun schreiben(app: Application, anlass: String) {
        val zeile = try {
            val status = try { java.io.File("/proc/self/status").readText() } catch (_: Exception) { "" }
            val info = Debug.MemoryInfo()
            Debug.getMemoryInfo(info)
            zeile(anlass, status, info.memoryStats ?: emptyMap(), Runtime.getRuntime().let {
                (it.totalMemory() - it.freeMemory()) / MB
            })
        } catch (e: Throwable) {
            "MEM-APP $anlass fehler=${e.javaClass.simpleName}"
        }
        // LogManager schreibt ins App-Log und spiegelt nach logcat; nur wenn er (noch) nicht bereit ist, direkt logcat.
        try {
            at.greenchili.surfmate.logging.LogManager.getInstance().info(TAG, zeile)
        } catch (_: Throwable) {
            Log.i(TAG, zeile)
        }
    }

    private const val MB = 1024L * 1024L

    /**
     * Rein, testbar. [status] = Inhalt von /proc/self/status, [stats] = Debug.MemoryInfo.getMemoryStats() (Werte in KB).
     * Ausgabe in MB, fehlende Werte als „?“.
     */
    @JvmStatic
    fun zeile(anlass: String, status: String, stats: Map<String, String>, javaBelegtMb: Long): String {
        fun proc(feld: String): String {
            val z = status.lineSequence().firstOrNull { it.startsWith("$feld:") } ?: return "?"
            val kb = z.substringAfter(':').trim().substringBefore(' ').toLongOrNull() ?: return "?"
            return (kb / 1024).toString()
        }
        fun stat(name: String): String = stats["summary.$name"]?.trim()?.toLongOrNull()?.let { (it / 1024).toString() } ?: "?"
        return "MEM-APP $anlass rss=${proc("VmRSS")} hwm=${proc("VmHWM")} swap=${proc("VmSwap")}" +
            " pss=${stat("total-pss")} java=${stat("java-heap")} (belegt $javaBelegtMb) native=${stat("native-heap")}" +
            " code=${stat("code")} grafik=${stat("graphics")} stack=${stat("stack")} sonst=${stat("private-other")}" +
            " system=${stat("system")} MB"
    }
}
