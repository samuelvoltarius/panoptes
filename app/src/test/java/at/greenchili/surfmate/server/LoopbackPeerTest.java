package at.greenchili.surfmate.server;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class LoopbackPeerTest {

    // Shape of /proc/net/tcp on the head unit: the client end of a loopback
    // connection to 8180 (0x1FF4) from port 0xADBA, plus the server end.
    private static final String TCP =
            "  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode\n"
            + "   0: 0100007F:21B8 00000000:0000 0A 00000000:00000000 00:00000000 00000000  2000        0 2009535 1 0000000000000000 100 0 0 10 0\n"
            + "   8: 0100007F:ADBA 0100007F:1FF4 01 00000000:00000000 00:00000000 00000000  2000        0 4431740 2 0000000000000000 21 0 0 10 1400\n"
            + "   9: 0100007F:1FF4 0100007F:ADBA 01 00000000:00000000 00:00000000 00000000  2000        0 4431741 2 0000000000000000 21 0 0 10 1400\n";

    private static final String TCP6 =
            "  sl  local_address                         remote_address                        st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode\n"
            + "  12: 00000000000000000000000000000000:1FF4 00000000000000000000000000000000:0000 0A 00000000:00000000 00:00000000 00000000  2000        0 4414633 1 0000000000000000 100 0 0 10 0\n"
            + "  13: 0000000000000000FFFF00000100007F:C001 0000000000000000FFFF00000100007F:1FF4 01 00000000:00000000 00:00000000 00000000 10099        0 4400001 1 0000000000000000 100 0 0 10 0\n"
            + "  14: 00000000000000000000000001000000:C002 00000000000000000000000001000000:1FF4 01 00000000:00000000 00:00000000 00000000 10099        0 4400002 1 0000000000000000 100 0 0 10 0\n";

    @Test
    public void findsClientEndOfLoopbackConnection() {
        assertEquals(4431740L, LoopbackPeer.findClientInode(TCP, 0xADBA, 8180));
        assertEquals(4400001L, LoopbackPeer.findClientInode(TCP6, 0xC001, 8180));
        assertEquals(4400002L, LoopbackPeer.findClientInode(TCP6, 0xC002, 8180));
    }

    @Test
    public void ignoresServerEndListenersAndOtherPorts() {
        // The server end has local=8180, remote=client — must not match.
        assertEquals(-1L, LoopbackPeer.findClientInode(TCP, 8180, 0xADBA + 1));
        assertEquals(-1L, LoopbackPeer.findClientInode(TCP, 0xADBB, 8180));
        assertEquals(-1L, LoopbackPeer.findClientInode(TCP6, 0, 8180));
        assertEquals(-1L, LoopbackPeer.findClientInode("", 0xADBA, 8180));
    }

    @Test
    public void recognisesLoopbackEndpointsOnly() {
        assertTrue(LoopbackPeer.isLoopbackEndpoint("0100007F:1FF4", 8180));
        assertTrue(LoopbackPeer.isLoopbackEndpoint(
                "0000000000000000FFFF00000100007F:1FF4", 8180));
        assertTrue(LoopbackPeer.isLoopbackEndpoint(
                "00000000000000000000000001000000:1FF4", 8180));
        assertFalse(LoopbackPeer.isLoopbackEndpoint("0100007F:1FF4", 8181));
        // 100.64.0.10 and 192.168.1.30 are not loopback.
        assertFalse(LoopbackPeer.isLoopbackEndpoint("396E4764:1FF4", 8180));
        assertFalse(LoopbackPeer.isLoopbackEndpoint("1E00A8C0:1FF4", 8180));
        assertFalse(LoopbackPeer.isLoopbackEndpoint("garbage", 8180));
    }

    /** 0.1.43.27: Inode und UID in einem Durchgang, gleiche Zeilenwahl wie findClientInode. */
    @Test
    public void zeileMitInodeUndUid() {
        assertArrayEquals(new long[] {4431740L, 2000L}, LoopbackPeer.findClientRow(TCP, 0xADBA, 8180));
        assertArrayEquals(new long[] {4400001L, 10099L}, LoopbackPeer.findClientRow(TCP6, 0xC001, 8180));
        assertNull(LoopbackPeer.findClientRow(TCP, 0xADBB, 8180));
        assertNull(LoopbackPeer.findClientRow(TCP, 8180, 0xADBA + 1));
        assertNull(LoopbackPeer.findClientRow("", 0xADBA, 8180));
        for (String t : new String[] {TCP, TCP6}) {
            for (int port : new int[] {0xADBA, 0xC001, 0xC002, 0xADBB}) {
                long[] z = LoopbackPeer.findClientRow(t, port, 8180);
                assertEquals(LoopbackPeer.findClientInode(t, port, 8180), z == null ? -1L : z[0]);
                assertEquals(LoopbackPeer.findClientUid(t, port, 8180), z == null ? -1L : z[1]);
            }
        }
    }

    /** 0.1.43.27: comm-Vergleich ohne Riesenpuffer; nur genau „tailscaled“ (mit Zeilenende) zählt. */
    @Test
    public void commVergleich() {
        assertTrue(stimmt("tailscaled\n"));
        assertTrue(stimmt("tailscaled"));
        assertFalse(stimmt("tailscale\n"));
        assertFalse(stimmt("tailscaled2\n"));
        assertFalse(stimmt("xtailscaled\n"));
        assertFalse(stimmt(""));
        assertFalse(LoopbackPeer.istName(new byte[64], "/gibt/es/nicht/comm", "tailscaled"));
    }

    /** 0.1.43.27: App-UIDs (ab 10000) entscheidet die Zeile allein; shell/root gehen weiter über den tailscaled-Abgleich. */
    @Test
    public void schnellwegNurFuerAppUidsUndVorDemProcScan() throws Exception {
        assertEquals(10000, LoopbackPeer.ERSTE_APP_UID);
        String s = new String(java.nio.file.Files.readAllBytes(quelle()), "UTF-8").replace("\r\n", "\n");
        int m = s.indexOf("static boolean weitergereicht(");
        String f = s.substring(m, s.indexOf("\n    }", m));
        int ohneZeile = f.indexOf("if (zeile == null) {");
        int schnell = f.indexOf("if (zeile[1] >= ERSTE_APP_UID) {");
        int scan = f.indexOf("irgendeinTailscaledBesitzt(");
        assertTrue("fail-closed ohne Zeile zuerst", ohneZeile > 0 && ohneZeile < schnell);
        assertTrue("Schnellweg vor dem /proc-Scan", schnell > 0 && schnell < scan);
        assertTrue(f.contains("return true;"));
    }

    // 0.1.43.27 Sicherheit (SICHERHEIT_TAILSCALED_014327): alle tailscaled zählen, nicht nur der erste.

    private static final long INODE = 4431740L;
    private static final long[] SHELL_ZEILE = {INODE, 2000L};
    private static final long[] APP_ZEILE = {INODE, 10099L};

    /** Attrappe für /proc: PID → comm, und welche PID den Socket hält. Zählt die Abfragen. */
    private static final class Proc implements LoopbackPeer.Prozesse {
        final java.util.Map<String, String> comm = new java.util.LinkedHashMap<>();
        final java.util.Map<String, Long> socket = new java.util.HashMap<>();
        boolean unlesbar;
        int scans;

        Proc prozess(int pid, String name, long inode) {
            comm.put(Integer.toString(pid), name);
            if (inode > 0) socket.put(Integer.toString(pid), inode);
            return this;
        }

        @Override public String[] pids() {
            scans++;
            if (unlesbar) return null;
            java.util.List<String> l = new java.util.ArrayList<>(comm.keySet());
            l.add("self");
            l.add("net");
            return l.toArray(new String[0]);
        }
        @Override public boolean istTailscaled(String pid) { return "tailscaled".equals(comm.get(pid)); }
        @Override public boolean besitztSocket(String pid, long inode) {
            Long i = socket.get(pid);
            return i != null && i == inode;
        }
    }

    @Test
    public void zweiTailscaled_relayUeberDenZweitenGiltAlsWeitergereicht() {
        // Notzugang zuerst gefunden (hält den Socket nicht), Weg 1 dahinter hält ihn: früher „lokal“, ohne JWT.
        Proc p = new Proc().prozess(812, "tailscaled", 0).prozess(1500, "sh", 0).prozess(2304, "tailscaled", INODE);
        assertTrue(LoopbackPeer.weitergereicht(SHELL_ZEILE, p));
        // umgekehrte Reihenfolge ebenso
        Proc q = new Proc().prozess(812, "tailscaled", INODE).prozess(2304, "tailscaled", 0);
        assertTrue(LoopbackPeer.weitergereicht(SHELL_ZEILE, q));
        // zwei tailscaled, Socket gehört einem curl aus adb shell: lokal
        Proc r = new Proc().prozess(812, "tailscaled", 0).prozess(2304, "tailscaled", 0).prozess(3000, "curl", INODE);
        assertFalse(LoopbackPeer.weitergereicht(SHELL_ZEILE, r));
    }

    @Test
    public void einTailscaled() {
        assertTrue(LoopbackPeer.weitergereicht(SHELL_ZEILE, new Proc().prozess(812, "tailscaled", INODE)));
        assertFalse(LoopbackPeer.weitergereicht(SHELL_ZEILE,
                new Proc().prozess(812, "tailscaled", 0).prozess(3000, "curl", INODE)));
        // gleicher Name nur als Präfix zählt nicht
        assertFalse(LoopbackPeer.weitergereicht(SHELL_ZEILE, new Proc().prozess(812, "tailscaled2", INODE)));
    }

    @Test
    public void keinTailscaled() {
        Proc p = new Proc().prozess(1500, "sh", 0).prozess(3000, "curl", INODE);
        assertFalse(LoopbackPeer.weitergereicht(SHELL_ZEILE, p));
        assertFalse(LoopbackPeer.weitergereicht(new long[] {INODE, 0L}, p));       // root
        assertFalse(LoopbackPeer.weitergereicht(new long[] {INODE, -1L}, p));      // UID-Spalte kaputt: über /proc
        assertEquals(3, p.scans);
    }

    @Test
    public void appUid_schnellwegOhneProcScan() {
        // selbst wenn (hypothetisch) ein tailscaled den Socket hielte: App-UID entscheidet die Zeile allein
        Proc p = new Proc().prozess(812, "tailscaled", INODE).prozess(2304, "tailscaled", INODE);
        assertFalse(LoopbackPeer.weitergereicht(APP_ZEILE, p));
        assertFalse(LoopbackPeer.weitergereicht(new long[] {INODE, 10000L}, p));
        assertEquals("kein /proc-Scan für App-UIDs", 0, p.scans);
        // 9999 ist keine App-UID: über /proc
        assertTrue(LoopbackPeer.weitergereicht(new long[] {INODE, 9999L}, p));
        assertEquals(1, p.scans);
    }

    @Test
    public void failClosed() {
        Proc p = new Proc().prozess(3000, "curl", INODE);
        assertTrue("keine Zeile", LoopbackPeer.weitergereicht(null, p));
        assertEquals(0, p.scans);
        p.unlesbar = true;
        assertTrue("/proc unlesbar", LoopbackPeer.weitergereicht(SHELL_ZEILE, p));
        assertTrue(LoopbackPeer.irgendeinTailscaledBesitzt(INODE, p));
        // ohne /proc/net/tcp (Testrechner): beide Einstiege fail-closed
        assertTrue(LoopbackPeer.isRelayedByTailscaled(0xADBA, 8180));
        assertTrue(LoopbackPeer.gehoertTailscaled(0xADBA, 8180));
    }

    /** Beide Einstiege teilen sich die Prüfung aller tailscaled; kein PID-Zwischenspeicher mehr. */
    @Test
    public void keinZwischengespeicherterTailscaled() throws Exception {
        String s = new String(java.nio.file.Files.readAllBytes(quelle()), "UTF-8").replace("\r\n", "\n");
        assertFalse(s.contains("cachedTailscaledPid"));
        assertFalse(s.contains("tailscaledPid()"));
        for (String m : new String[] {"static boolean isRelayedByTailscaled(", "static boolean gehoertTailscaled("}) {
            int a = s.indexOf(m);
            String f = s.substring(a, s.indexOf("\n    }", a));
            assertTrue(m, f.contains("ECHTES_PROC"));
        }
    }

    private static boolean stimmt(String inhalt) {
        byte[] b = inhalt.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        byte[] puffer = java.util.Arrays.copyOf(b, 64);
        return LoopbackPeer.stimmt(puffer, b.length, "tailscaled");
    }

    private static java.nio.file.Path quelle() throws Exception {
        String rel = "app/src/main/java/at/greenchili/surfmate/server/LoopbackPeer.java";
        java.nio.file.Path p = java.nio.file.Paths.get(System.getProperty("user.dir")).toAbsolutePath().normalize();
        while (p != null) {
            for (java.nio.file.Path c : new java.nio.file.Path[] {p.resolve(rel), p.resolve(rel.replaceFirst("^app/", ""))}) {
                if (java.nio.file.Files.isRegularFile(c)) return c;
            }
            p = at.greenchili.surfmate.testutil.RepoWurzel.hoch(p);
        }
        throw new java.io.FileNotFoundException(rel);
    }
}
