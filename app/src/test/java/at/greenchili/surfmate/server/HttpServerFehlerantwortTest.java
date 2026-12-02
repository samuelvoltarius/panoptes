package at.greenchili.surfmate.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.testutil.Quelltext;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;

import org.junit.Test;

/**
 * 0.1.43.23: #688 (begrenzter Anfragekopf, eindeutige Content-Length) und #1493 (JSON-Fehler statt abgebrochener
 * Verbindung, ohne Ausnahmetext) im {@code HttpServer}. Die #412-Zeilen prüft weiter {@link HttpBodySpeicherTest}.
 */
public class HttpServerFehlerantwortTest {

    private static String quelle() throws Exception {
        return Quelltext.lies(new File("src/main/java/at/greenchili/surfmate/server/HttpServer.java").toPath());
    }

    private static String handleClient(String s) {
        int a = s.indexOf("private void handleClient(Socket client)");
        int b = s.indexOf("BefehlsLog.abschliessen();", a);
        assertTrue(a > 0 && b > a);
        return s.substring(a, b);
    }

    @Test
    public void kopfLaeuftUeberHttpRequestHeadUndFraming() throws Exception {
        String h = handleClient(quelle());
        assertTrue(h.contains("new HttpRequestHead(input)"));
        assertTrue(h.contains("String requestLine = head.readRequestLine();"));
        assertTrue(h.contains("requestLine = head.readRequestLine();"));
        assertTrue(h.contains("while (!(line = head.readHeaderLine()).isEmpty()) {"));
        assertTrue(h.contains("framing.accept(line);"));
        assertTrue(h.contains("final int contentLength = framing.contentLength();"));
        assertFalse("kein unbegrenztes readLine mehr", h.contains("reader.readLine()"));
        assertFalse("kein eigenes Content-Length-Parsen", h.contains("Integer.parseInt(line.substring(15)"));
        // Body nie über Content-Length hinaus, abgeschnittener Body → 400
        assertTrue(h.contains("HttpRequestHead.utf8BodyReader(input, contentLength)"));
        assertTrue(h.contains("reader.requireComplete();"));
        assertTrue(h.contains("HttpRequestHead.readChunkedUtf8Body(input, maxBodyBytes)"));
        // 413-Grenze steht weiter vor dem Lesen
        assertTrue(h.indexOf("if (contentLength > maxBodyBytes)") < h.indexOf("utf8BodyReader("));
    }

    @Test
    public void unbehandelteAusnahmeGibtFestenJsonFehler() throws Exception {
        String s = quelle();
        String h = handleClient(s);
        int head = h.indexOf("catch (HttpRequestHead.HeadException e)");
        int allg = h.indexOf("} catch (Exception e) {", head);
        assertTrue(head > 0 && allg > head);
        String kopfZweig = h.substring(head, allg);
        assertTrue(kopfZweig.contains("mitschnitt.status() == 0"));
        assertTrue(kopfZweig.contains("HttpResponse.sendError(out, e.status, e.getMessage())"));
        String rest = h.substring(allg);
        assertTrue(rest.contains("routed && mitschnitt != null && mitschnitt.status() == 0"));
        assertTrue(rest.contains("HttpResponse.sendJsonError(out, \"Internal server error\")"));
        assertFalse("kein Ausnahmetext an den Client", rest.contains("sendJsonError(out, e.getMessage()")
                || rest.contains("sendJsonError(out, String.valueOf(e"));
        // routed erst nach dem Body, und WebSockets nehmen sich wieder heraus
        int body = h.indexOf("routed = true;");
        assertTrue(body > h.indexOf("utf8BodyReader("));
        assertTrue(h.indexOf("routed = false;", body) > body);
        assertTrue(h.indexOf("routed = false;", body) < h.indexOf("RemoteCommunicationWebSocket.handle"));
    }

    @Test
    public void mitschnittMeldetNullSolangeNichtsGesendetIst() throws Exception {
        BefehlsLog.Mitschnitt m = new BefehlsLog.Mitschnitt(new ByteArrayOutputStream());
        assertEquals(0, m.status());
        m.write("HTTP/1.1 200 OK\r\n".getBytes(StandardCharsets.US_ASCII));
        assertEquals(200, m.status());
    }

    @Test
    public void festeFehlertexteEnthaltenKeineClientDaten() {
        // HeadException-Texte sind Konstanten aus HttpRequestHead, nie Teile der Anfrage
        try {
            new HttpRequestHead.Framing().accept("Content-Length: abc<script>");
        } catch (HttpRequestHead.HeadException e) {
            assertEquals(400, e.status);
            assertFalse(e.getMessage().contains("abc"));
            assertFalse(e.getMessage().contains("<script>"));
            return;
        }
        throw new AssertionError("ungültige Content-Length muss abgelehnt werden");
    }
}
