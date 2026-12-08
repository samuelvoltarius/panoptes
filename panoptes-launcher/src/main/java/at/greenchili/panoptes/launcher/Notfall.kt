package at.greenchili.panoptes.launcher

import android.content.Context

/**
 * Rundgang 08.12. (D-2): Sicherheitsnetz, wenn der Launcher als Startbildschirm immer wieder abstürzt.
 *
 * Geprüft (Verdacht aus dem Bericht): MIT Panoptes holt der [HomeWaechter] im Daemon (2 Neustarts in 60 s) den
 * BYD-Startbildschirm zurück, und Android selbst löscht nach einem Absturz des Start-Prozesses die Standard-Wahl
 * (AOSP AppErrors: Home-Prozess, nicht System-App). OHNE Panoptes (Launcher selbst eingerichtet, `home_lokal_gewaehlt`)
 * gab es keinen eigenen Rückfall, und ein Fehler beim Zeichnen kam nach jedem Start wieder. Außerdem fehlte
 * `onRenderProcessGone`: stirbt der WebView-Renderer (3D-Fahrzeug, Bühne), nahm er ohne Behandlung die ganze App mit.
 *
 * Darum: jeder Absturz wird vor dem Ende notiert ([anmelden]); [GRENZE] Abstürze binnen [FENSTER_MS] → beim nächsten
 * Start die einfache Notansicht (nur Android-Bausteine, kein Layout, kein Kern, kein WebView) mit „Einstellungen“,
 * „Standard-Startbildschirm wählen“, „Layout zurücksetzen“ und „Normal starten“. Läuft der Launcher [SAUBER_MS] ohne
 * Absturz, ist die Liste wieder leer. Die Entscheidung ([notansicht]) ist rein und testbar.
 */
object Notfall {
    const val GRENZE = 3
    const val FENSTER_MS = 60_000L
    const val SAUBER_MS = 30_000L
    private const val PREFS = "launcher_notfall"
    private const val KEY = "abstuerze"
    private const val MAX = 8

    /** Notansicht zeigen? [abstuerze] = Zeitpunkte (ms), [jetzt] = Uhr. Zukunftswerte (verstellte Uhr) zählen nicht. */
    fun notansicht(abstuerze: List<Long>, jetzt: Long): Boolean =
        abstuerze.count { it <= jetzt && jetzt - it <= FENSTER_MS } >= GRENZE

    /** Liste lesen: „t1,t2,…“; Unlesbares fällt weg. */
    fun lesen(roh: String?): List<Long> = roh.orEmpty().split(',').mapNotNull { it.trim().toLongOrNull() }

    /** Neuen Absturz anhängen, nur die letzten [MAX] behalten. */
    fun anhaengen(roh: String?, jetzt: Long): String = (lesen(roh) + jetzt).takeLast(MAX).joinToString(",")

    @Volatile private var angemeldet = false

    /** Einmal je Prozess: Absturz notieren (synchron, der Prozess endet gleich), dann wie gewohnt weiter an Android. */
    fun anmelden(ctx: Context) {
        if (angemeldet) return
        angemeldet = true
        val app = ctx.applicationContext
        val vorher = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { merken(app, System.currentTimeMillis()) }
            if (vorher != null) vorher.uncaughtException(t, e) else { android.os.Process.killProcess(android.os.Process.myPid()); System.exit(10) }
        }
    }

    fun merken(ctx: Context, jetzt: Long) {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        p.edit().putString(KEY, anhaengen(p.getString(KEY, null), jetzt)).commit()
    }

    fun istNotfall(ctx: Context, jetzt: Long): Boolean =
        notansicht(lesen(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)), jetzt)

    /** Lief sauber (oder der Nutzer wählt „Normal starten“): Liste leeren. */
    fun vergessen(ctx: Context) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY).apply()
    }
}
