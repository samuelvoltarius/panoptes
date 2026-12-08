package at.greenchili.surfmate.server;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Rundgang 08.12. C-3: Wer darf ohne Login über Loopback an den Webserver (Port 8180)?
 *
 * <p>Bis 0.1.43.36 galt jede Loopback-Verbindung ohne Tunnel-Kopfzeilen als „am Auto“ (Stufe 2 in
 * {@link AuthMiddleware}). Damit hatte jede andere App im Auto die Rechte des Autobildschirms. Jetzt nur noch:
 * <ul>
 *   <li>uid 1000 (Wächter-Daemons) und uid 2000 (Kamera-/Telegram-Daemon, adb shell, Deploy) – tailscaled schließt
 *       {@link AuthMiddleware} getrennt aus,</li>
 *   <li>die uid der Panoptes-App (WebView und native Aufrufe),</li>
 *   <li>die uid des Panoptes-Launchers, wenn er dieselbe Signatur trägt ({@link LauncherAufrufer#istLauncherUid}).</li>
 * </ul>
 * Alle anderen (fremde Apps, unbekannte uid, uid 0, unlesbare Tabelle) müssen sich anmelden wie ein Gerät im Netz.
 * Notschalter: dieselbe Datei wie bei der IPC ({@value IpcAufrufer#NOTSCHALTER} im Daemon-Verzeichnis).
 */
final class LokalerAufrufer {

    /** Abgelehnte uids nur einmal protokollieren (Launcher-Abfragen kämen sonst im Sekundentakt). */
    private static final Set<Integer> GEMELDET = Collections.synchronizedSet(new HashSet<>());

    /** Fremde uid kurz merken, damit eine fremde App im Sekundentakt keine Paket-Abfragen auslöst. */
    private static final java.util.concurrent.ConcurrentHashMap<Integer, Long> FREMD_BIS =
            new java.util.concurrent.ConcurrentHashMap<>();
    static final long FREMD_MERKEN_MS = 60_000L;

    private LokalerAufrufer() {}

    static boolean vertraut(int clientPort, int serverPort) {
        return vertraut(clientPort, serverPort, IpcAufrufer.quelle);
    }

    static boolean vertraut(int clientPort, int serverPort, IpcAufrufer.Quelle q) {
        int uid = -1;
        try {
            if (q.notschalter()) return true;
            uid = q.uid(clientPort, serverPort);
            if (erlaubt(uid, q)) return true;
        } catch (Throwable ignored) {
            // fail-closed
        }
        if (GEMELDET.size() < 64 && GEMELDET.add(uid)) {
            at.greenchili.surfmate.daemon.CameraDaemon.log(
                    "AUTH: Loopback-Anfrage ohne Login von fremder uid " + uid + " – Login nötig");
        }
        return false;
    }

    /** Rein bis auf die Nachschlage-Aufrufe: ist diese uid ein eigener Aufrufer? */
    static boolean erlaubt(int uid, IpcAufrufer.Quelle q) {
        if (uid == IpcAufrufer.SYSTEM_UID || uid == IpcAufrufer.SHELL_UID) return true;
        if (uid < 10_000) return false;   // uid 0 (TIME_WAIT), -1 (nicht gefunden), andere Systemkonten
        if (uid == q.appUid(false)) return true;
        long jetzt = System.currentTimeMillis();
        Long bis = FREMD_BIS.get(uid);
        if (bis != null && jetzt < bis) return false;
        if (LauncherAufrufer.istLauncherUid(uid)) return true;
        if (uid == q.appUid(true)) return true;       // App neu installiert → neue uid
        if (FREMD_BIS.size() > 256) FREMD_BIS.clear();
        FREMD_BIS.put(uid, jetzt + FREMD_MERKEN_MS);
        return false;
    }

    /** Für Tests. */
    static void vergessen() {
        GEMELDET.clear();
        FREMD_BIS.clear();
    }
}
