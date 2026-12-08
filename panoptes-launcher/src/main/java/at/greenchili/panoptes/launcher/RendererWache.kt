package at.greenchili.panoptes.launcher

/**
 * Rundgang 08.12. (D-2): Der WebView-Renderer (3D-Fahrzeug, Bühne) darf sterben, ohne den Startbildschirm mitzunehmen
 * (`onRenderProcessGone` gibt true zurück). Stirbt er [GRENZE] Mal in einem Lauf, bleibt 3D bis zum nächsten Start aus
 * und das Standbild gilt – sonst lüde jeder neue Kern-Stand die Seite neu und der Renderer stürbe wieder.
 */
object RendererWache {
    const val GRENZE = 2
    fun aus(tote: Int): Boolean = tote >= GRENZE
}
