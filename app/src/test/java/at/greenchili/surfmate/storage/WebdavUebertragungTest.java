package at.greenchili.surfmate.storage;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import okhttp3.OkHttpClient;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;

/** Übertragung gegen einen kleinen echten Speicher: vorläufiger Name, Umbenennen, Abbruch, Ablehnung. */
public class WebdavUebertragungTest {

    @Rule public TemporaryFolder ordner = new TemporaryFolder();
    private final Map<String, byte[]> drueben = new ConcurrentHashMap<>();
    private volatile int putStatus = 201, moveStatus = 201;
    private volatile String anmeldung = "";
    private ServerSocket server;
    private String basis;
    private File datei;
    private byte[] inhalt;

    @Before
    public void start() throws Exception {
        server = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
        basis = "http://127.0.0.1:" + server.getLocalPort() + "/dav/";
        Thread t = new Thread(() -> {
            while (!server.isClosed()) {
                try (Socket s = server.accept()) { eine(s); } catch (IOException ignored) { }
            }
        });
        t.setDaemon(true);
        t.start();
        inhalt = new byte[150_000];
        new Random(1).nextBytes(inhalt);
        datei = ordner.newFile("cam_1.mp4");
        Files.write(datei.toPath(), inhalt);
    }

    @After
    public void stopp() throws Exception { server.close(); }

    @SuppressWarnings("deprecation")
    private void eine(Socket s) throws IOException {
        DataInputStream in = new DataInputStream(s.getInputStream());
        String[] erste = in.readLine().split(" ");
        int laenge = 0;
        String ziel = null;
        for (String z; !(z = in.readLine()).isEmpty(); ) {
            String k = z.toLowerCase(Locale.ROOT);
            if (k.startsWith("content-length:")) laenge = Integer.parseInt(z.substring(15).trim());
            if (k.startsWith("destination:")) ziel = z.substring(12).trim();
            if (k.startsWith("authorization:")) anmeldung = z.substring(14).trim();
        }
        byte[] b = new byte[laenge];
        in.readFully(b);
        int status = 204;
        if ("PUT".equals(erste[0])) {
            status = putStatus;
            if (status < 300) drueben.put(erste[1], b);
        } else if ("MOVE".equals(erste[0])) {
            status = moveStatus;
            if (status < 300) drueben.put(java.net.URI.create(ziel).getPath(), drueben.remove(erste[1]));
        } else if ("DELETE".equals(erste[0])) {
            drueben.remove(erste[1]);
        }
        s.getOutputStream().write(("HTTP/1.1 " + status + " x\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                .getBytes(StandardCharsets.US_ASCII));
        s.getOutputStream().flush();
    }

    private String los(long[] gesendet, BooleanSupplier darf) throws IOException {
        return WebdavSicherung.uebertragen(new OkHttpClient.Builder().retryOnConnectionFailure(false).build(), basis, "Basic x",
                datei, new WebdavRegel.Clip("cam_1", datei.length(), 1), gesendet, darf);
    }

    @Test
    public void ganzeDateiUnterRichtigemNamen() throws Exception {
        long[] n = {0};
        assertEquals(WebdavRegel.OK, los(n, () -> true));
        assertEquals(1, drueben.size());
        assertArrayEquals(inhalt, drueben.get("/dav/cam_1.mp4"));
        assertEquals(inhalt.length, n[0]);
        assertEquals("Basic x", anmeldung);
        assertArrayEquals("Original unverändert", inhalt, Files.readAllBytes(datei.toPath()));
    }

    @Test
    public void autoAusBrichtAbUndZaehltNurGesendetes() throws Exception {
        long[] n = {0};
        int[] mal = {0};
        try {
            los(n, () -> ++mal[0] <= 2);
            fail("muss abbrechen");
        } catch (IOException erwartet) { }
        assertEquals(2 * 32 * 1024, n[0]);
        assertTrue(drueben.isEmpty());
        assertTrue(datei.isFile());
    }

    @Test
    public void abgelehntOderNichtUmbenanntLaesstNichtsLiegen() throws Exception {
        putStatus = 507;
        assertEquals(WebdavRegel.VOLL, los(new long[1], () -> true));
        putStatus = 201;
        moveStatus = 502;
        assertEquals(WebdavRegel.SERVER, los(new long[1], () -> true));
        assertTrue(drueben.isEmpty());
    }
}
