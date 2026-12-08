package at.greenchili.surfmate.ui.fragment

import at.greenchili.surfmate.daemon.CameraDaemon

/**
 * Rundgang 08.12. C-3: Die JavaScript-Brücke der Web-Oberfläche (`AndroidBridge.httpRequest*`) hängt den
 * Sitzungs-Cookie an. Sie darf deshalb nur an den eigenen Webserver im Auto schicken (http, 127.0.0.1/localhost,
 * Port 8180), nie an eine Adresse, die eine Seite frei wählt.
 */
object WebBrueckeZiel {

    /** true = http://127.0.0.1:8180/… bzw. http://localhost:8180/… (ohne Port wie bisher bei der Async-Brücke). */
    @JvmStatic
    fun lokal(urlStr: String?): Boolean {
        if (urlStr.isNullOrEmpty()) return false
        return try {
            val url = java.net.URL(urlStr)
            url.protocol == "http" &&
                (url.host == "127.0.0.1" || url.host == "localhost") &&
                (url.port == -1 || url.port == CameraDaemon.HTTP_PORT) &&
                url.userInfo == null
        } catch (_: Exception) {
            false
        }
    }
}
