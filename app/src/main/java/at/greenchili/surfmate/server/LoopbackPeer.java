package at.greenchili.surfmate.server;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;

/**
 * Tells a real same-device caller apart from a tailnet peer relayed by tailscaled.
 *
 * tailscaled runs with {@code --tun userspace-networking}. A tailnet connection
 * to a port that no Serve rule claims is dialed by tailscaled itself to the same
 * port on 127.0.0.1, so it arrives with a loopback source and no proxy headers —
 * exactly what AuthMiddleware's Tier-2 safety net trusts. The client end of such
 * a connection is a socket owned by the tailscaled process, which /proc exposes
 * to the daemon (both run as uid 2000).
 *
 * Fails closed: when the client socket cannot be found, the caller is treated as
 * relayed and has to present a JWT like any remote client.
 *
 * Several tailscaled may run at once (Notzugang and Panoptes Weg 1, or a user's
 * own); a socket owned by any of them counts as relayed.
 */
final class LoopbackPeer {

    private static final String TAILSCALED_COMM = "tailscaled";
    private static final Path PROC = Paths.get("/proc");

    /**
     * 0.1.43.27 (Speicher, SPEICHER_ANLAUF_014327): erste Android-App-UID (Process.FIRST_APPLICATION_UID). tailscaled
     * läuft nur als shell (2000) bzw. root – nie unter einer App-UID (IpcAufrufer prüft tailscaled ebenso nur bei
     * SHELL_UID). Gehört der Client-Socket einer App-UID (App-WebView, Launcher), ist er nicht von tailscaled.
     */
    static final int ERSTE_APP_UID = 10000;

    private LoopbackPeer() {}

    /**
     * @param clientPort source port of the accepted loopback connection
     * @param serverPort port the HTTP server accepted it on
     * @return true unless the client socket is positively owned by another process
     */
    static boolean isRelayedByTailscaled(int clientPort, int serverPort) {
        long[] zeile = null;
        for (String table : new String[] {"/proc/net/tcp", "/proc/net/tcp6"}) {
            zeile = findClientRow(readOrEmpty(Paths.get(table)), clientPort, serverPort);
            if (zeile != null) break;
        }
        return weitergereicht(zeile, ECHTES_PROC);
    }

    /**
     * Sicht auf die Prozesse, austauschbar für Tests (dort gibt es kein /proc und unter Windows keine fd-Symlinks).
     */
    interface Prozesse {
        /** PID-Verzeichnisnamen, null wenn /proc nicht lesbar ist. */
        String[] pids();
        boolean istTailscaled(String pid);
        boolean besitztSocket(String pid, long inode);
    }

    /**
     * 0.1.43.27 (Sicherheit, SICHERHEIT_TAILSCALED_014327): Entscheidung zu einer Zeile aus {@link #findClientRow}.
     * <ul>
     *   <li>keine Zeile: weitergereicht (fail-closed, JWT nötig);</li>
     *   <li>Client-UID ab {@link #ERSTE_APP_UID}: nicht weitergereicht, ohne /proc-Scan (Schnellweg aus dem Speicher-Fix);</li>
     *   <li>sonst weitergereicht, sobald IRGENDEIN tailscaled den Socket besitzt. Vorher prüfte diese Methode nur den
     *       ersten gefundenen tailscaled (zwischengespeicherte PID). Laufen Notzugang und Weg 1 gleichzeitig, galt ein
     *       Roh-Relay über den zweiten als lokal und kam ohne JWT durch.</li>
     * </ul>
     */
    static boolean weitergereicht(long[] zeile, Prozesse p) {
        if (zeile == null) {
            return true;
        }
        // 0.1.43.27: Schnellweg für App-UIDs. Vorher suchte jede Anfrage der App-WebView (zweimal: checkAuth und
        // BefehlsLog/isDirektAmAuto) ganz /proc nach tailscaled ab, wenn keiner lief (Fernzugang aus = Standard):
        // im Emulator 5,5 MB Allokation je Anfrage, egal welcher Endpunkt.
        if (zeile[1] >= ERSTE_APP_UID) {
            return false;
        }
        return irgendeinTailscaledBesitzt(zeile[0], p);
    }

    /**
     * Besitzt irgendein laufender tailscaled den Socket mit diesem Inode? Prüft ALLE tailscaled, nicht nur den ersten.
     * Fail-closed: ist /proc nicht lesbar, gilt der Socket als von tailscaled.
     */
    static boolean irgendeinTailscaledBesitzt(long inode, Prozesse p) {
        String[] pids = p.pids();
        if (pids == null) return true;
        for (String pid : pids) {
            if (pid.isEmpty() || !Character.isDigit(pid.charAt(0))) continue;
            if (p.istTailscaled(pid) && p.besitztSocket(pid, inode)) return true;
        }
        return false;
    }

    private static final Prozesse ECHTES_PROC = new Prozesse() {
        @Override public String[] pids() { return PROC.toFile().list(); }
        @Override public boolean istTailscaled(String pid) {
            return istName(KOMM_PUFFER.get(), "/proc/" + pid + "/comm", TAILSCALED_COMM);
        }
        @Override public boolean besitztSocket(String pid, long inode) {
            return ownsSocket(PROC.resolve(pid).resolve("fd"), inode);
        }
    };

    /**
     * 0.1.43.27: Inode und UID des Client-Endes in einem Durchgang ({@code {inode, uid}}), null ohne passende Zeile.
     * Gleiche Zeilenwahl wie {@link #findClientInode}; die UID ist -1, wenn die Spalte fehlt oder kaputt ist.
     */
    static long[] findClientRow(String table, int clientPort, int serverPort) {
        String[] lines = table.split("\n");
        for (int i = 1; i < lines.length; i++) {
            String[] f = lines[i].trim().split("\\s+");
            if (f.length < 10) continue;
            if (isLoopbackEndpoint(f[1], clientPort) && isLoopbackEndpoint(f[2], serverPort)) {
                long inode;
                try {
                    inode = Long.parseLong(f[9]);
                } catch (NumberFormatException ignored) {
                    continue;   // malformed row
                }
                if (inode <= 0) continue;
                long uid;
                try {
                    uid = Long.parseLong(f[7]);
                } catch (NumberFormatException ignored) {
                    uid = -1;
                }
                return new long[] {inode, uid};
            }
        }
        return null;
    }

    /**
     * Find the inode of the client end of a loopback connection in a
     * /proc/net/tcp{,6} table: local = loopback:clientPort, remote = loopback:serverPort.
     *
     * @return the inode, or -1 if there is no such row
     */
    static long findClientInode(String table, int clientPort, int serverPort) {
        String[] lines = table.split("\n");
        for (int i = 1; i < lines.length; i++) {
            String[] f = lines[i].trim().split("\\s+");
            if (f.length < 10) continue;
            if (isLoopbackEndpoint(f[1], clientPort) && isLoopbackEndpoint(f[2], serverPort)) {
                try {
                    long inode = Long.parseLong(f[9]);
                    if (inode > 0) return inode;
                } catch (NumberFormatException ignored) {
                    // malformed row
                }
            }
        }
        return -1;
    }

    /**
     * 0.1.37 Launcher: Linux-UID des Aufrufers einer Loopback-Verbindung (Spalte uid der Zeile
     * local = loopback:clientPort, remote = loopback:serverPort), sonst -1.
     */
    static int clientUid(int clientPort, int serverPort) {
        for (String table : new String[] {"/proc/net/tcp", "/proc/net/tcp6"}) {
            int uid = findClientUid(readOrEmpty(Paths.get(table)), clientPort, serverPort);
            if (uid >= 0) return uid;
        }
        return -1;
    }

    /**
     * 0.1.38.8: Gehört der Client-Socket irgendeinem tailscaled (Weg 1 und Notzugang laufen beide als shell)?
     * Fail-closed: ohne auffindbaren Socket gilt die Verbindung als weitergereicht (true).
     */
    static boolean gehoertTailscaled(int clientPort, int serverPort) {
        long inode = -1;
        for (String table : new String[] {"/proc/net/tcp", "/proc/net/tcp6"}) {
            inode = findClientInode(readOrEmpty(Paths.get(table)), clientPort, serverPort);
            if (inode > 0) break;
        }
        if (inode <= 0) return true;
        return irgendeinTailscaledBesitzt(inode, ECHTES_PROC);
    }

    /** Wie {@link #findClientInode}, liefert aber die uid-Spalte; -1 ohne passende Zeile. */
    static int findClientUid(String table, int clientPort, int serverPort) {
        String[] lines = table.split("\n");
        for (int i = 1; i < lines.length; i++) {
            String[] f = lines[i].trim().split("\\s+");
            if (f.length < 10) continue;
            if (isLoopbackEndpoint(f[1], clientPort) && isLoopbackEndpoint(f[2], serverPort)) {
                try {
                    int uid = Integer.parseInt(f[7]);
                    if (uid >= 0) return uid;
                } catch (NumberFormatException ignored) {
                    // malformed row
                }
            }
        }
        return -1;
    }

    /** "0100007F:1FF4", IPv4-mapped "...FFFF00000100007F:1FF4" or ::1 "...01000000:1FF4". */
    static boolean isLoopbackEndpoint(String endpoint, int port) {
        int colon = endpoint.indexOf(':');
        if (colon <= 0) return false;
        String addr = endpoint.substring(0, colon).toUpperCase(Locale.ROOT);
        int p;
        try {
            p = Integer.parseInt(endpoint.substring(colon + 1), 16);
        } catch (NumberFormatException e) {
            return false;
        }
        if (p != port) return false;
        if (addr.length() == 8) {
            // Little-endian IPv4; any 127.0.0.0/8 address ends in "7F".
            return addr.endsWith("7F");
        }
        return addr.length() == 32
                && (addr.startsWith("0000000000000000FFFF0000") && addr.endsWith("7F")
                    || addr.equals("00000000000000000000000001000000"));
    }

    static boolean ownsSocket(Path fdDir, long inode) {
        String target = "socket:[" + inode + "]";
        File[] fds = fdDir.toFile().listFiles();
        if (fds == null) return false;
        for (File fd : fds) {
            try {
                if (target.equals(Files.readSymbolicLink(fd.toPath()).toString())) {
                    return true;
                }
            } catch (Exception ignored) {
                // fd closed while scanning
            }
        }
        return false;
    }

    // 0.1.43.27: comm ist höchstens 16 Bytes. Vorher Files.readAllBytes je PID (Pfad-Objekte + 8-KB-Puffer).
    private static final ThreadLocal<byte[]> KOMM_PUFFER = new ThreadLocal<byte[]>() {
        @Override protected byte[] initialValue() { return new byte[64]; }
    };

    /** Datei beginnt mit genau {@code name} (danach Zeilenende oder Ende). Liest höchstens {@code puffer.length} Bytes. */
    static boolean istName(byte[] puffer, String pfad, String name) {
        int n = 0;
        try (java.io.FileInputStream in = new java.io.FileInputStream(pfad)) {
            int r;
            while (n < puffer.length && (r = in.read(puffer, n, puffer.length - n)) > 0) n += r;
        } catch (Exception e) {
            return false;
        }
        return stimmt(puffer, n, name);
    }

    /** Rein: Inhalt {@code puffer[0..n)} ist {@code name}, höchstens mit Leerraum dahinter. */
    static boolean stimmt(byte[] puffer, int n, String name) {
        int ende = n;
        while (ende > 0 && puffer[ende - 1] <= ' ') ende--;
        if (ende != name.length()) return false;
        for (int i = 0; i < ende; i++) {
            if (puffer[i] != (byte) name.charAt(i)) return false;
        }
        return true;
    }

    private static String readOrEmpty(Path path) {
        try {
            return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }
}
