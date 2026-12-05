package at.greenchili.surfmate.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.webcam.WebcamPuffer;

import org.json.JSONObject;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Base64;

/** 0.1.43.30 USB-Webcam: Kern-Schnittstelle, Rechte, Sparsamkeit. */
public class WebcamApiHandlerTest {

    private static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, 1, 2, 3, (byte) 0xFF, (byte) 0xD9};

    private final WebcamPuffer p = neuerPuffer();
    private long jetzt = 1_000_000L;

    private static WebcamPuffer neuerPuffer() {
        try {
            java.lang.reflect.Constructor<WebcamPuffer> k = WebcamPuffer.class.getDeclaredConstructor();
            k.setAccessible(true);
            return k.newInstance();
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private static final class Antwort {
        int code;
        String kopf;
        byte[] rumpf;

        JSONObject json() throws Exception { return new JSONObject(new String(rumpf, StandardCharsets.UTF_8)); }
    }

    private Antwort rufe(String m, String pfad, String body, boolean aktiv, boolean direkt, boolean handyWeb,
                         boolean extern) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(WebcamApiHandler.handle(m, pfad, body, out, aktiv, "mittel", direkt, handyWeb, extern, p, jetzt,
                () -> true));
        byte[] alles = out.toByteArray();
        String s = new String(alles, StandardCharsets.ISO_8859_1);
        int t = s.indexOf("\r\n\r\n");
        Antwort a = new Antwort();
        a.kopf = s.substring(0, t);
        a.code = Integer.parseInt(a.kopf.split(" ")[1]);
        a.rumpf = java.util.Arrays.copyOfRange(alles, t + 4, alles.length);
        return a;
    }

    private Antwort einspeisen(JSONObject req, boolean aktiv) throws Exception {
        return rufe("POST", "/api/webcam/einspeisen", req.toString(), aktiv, true, false, false);
    }

    private static JSONObject stand(String zustand) throws Exception {
        return new JSONObject().put("stand", new JSONObject().put("zustand", zustand).put("weg", "usb_host")
                .put("breite", 640).put("hoehe", 480).put("fps", 10).put("name", "Cam\u0007X"));
    }

    @Test
    public void abWerkAus() throws Exception {
        Antwort s = rufe("GET", "/api/webcam/status", null, false, true, false, false);
        assertEquals(200, s.code);
        assertFalse(s.json().getBoolean("aktiv"));
        assertEquals("aus", s.json().getString("zustand"));
        assertFalse(s.json().getBoolean("angeschlossen"));
        Antwort b = rufe("GET", "/api/webcam/bild", null, false, true, false, false);
        assertEquals(404, b.code);
        assertEquals("aus", b.json().getString("grund"));
        assertFalse("Bild-Abruf mit Schalter aus fragt die Webcam nicht an", p.gefragt(jetzt));
    }

    @Test
    public void schalterAusLeertAlles() throws Exception {
        einspeisen(stand("laeuft").put("bild", Base64.getEncoder().encodeToString(JPEG)), true);
        Antwort a = einspeisen(stand("laeuft"), false);
        assertFalse(a.json().getBoolean("aktiv"));
        assertFalse(a.json().getBoolean("gefragt"));
        assertEquals(-1, p.status(true, jetzt).getLong("bildAlterMs"));
    }

    @Test
    public void bildNurAufNachfrage() throws Exception {
        Antwort a = einspeisen(stand("bereit"), true);
        assertFalse("niemand schaut zu: App liefert keine Bilder", a.json().getBoolean("gefragt"));
        assertTrue(a.json().getBoolean("sichererStand"));
        assertEquals("mittel", a.json().getString("aufloesung"));

        Antwort b = rufe("GET", "/api/webcam/bild", null, true, true, false, false);
        assertEquals(404, b.code);
        assertEquals("kein_bild", b.json().getString("grund"));
        assertTrue("Abruf hält die Nachfrage offen", p.gefragt(jetzt));

        a = einspeisen(stand("laeuft").put("bild", Base64.getEncoder().encodeToString(JPEG)), true);
        assertTrue(a.json().getBoolean("angenommen"));
        assertTrue(a.json().getBoolean("gefragt"));
        assertFalse("beim Bild kein Stand-Check (teuer, 10/s)", a.json().getBoolean("sichererStand"));

        b = rufe("GET", "/api/webcam/bild", null, true, true, false, false);
        assertEquals(200, b.code);
        assertTrue(b.kopf.contains("Content-Type: image/jpeg"));
        assertTrue(b.kopf.contains("no-store"));
        assertEquals(JPEG.length, b.rumpf.length);

        jetzt += WebcamPuffer.BILD_FRISCH_MS + 1;
        assertEquals("altes Bild ist kein Live-Bild", 404, rufe("GET", "/api/webcam/bild", null, true, true, false,
                false).code);
        jetzt += WebcamPuffer.NACHFRAGE_MS + 1;
        assertFalse("15 s ohne Abruf: Webcam darf zu", p.gefragt(jetzt));
    }

    @Test
    public void keinJpegWirdNichtAngenommen() throws Exception {
        Antwort a = einspeisen(stand("laeuft").put("bild", Base64.getEncoder().encodeToString(new byte[]{1, 2, 3, 4})),
                true);
        assertFalse(a.json().getBoolean("angenommen"));
        a = einspeisen(stand("laeuft").put("bild", "%%%kein-base64"), true);
        assertFalse(a.json().getBoolean("angenommen"));
        assertEquals(400, rufe("POST", "/api/webcam/einspeisen", "{kaputt", true, true, false, false).code);
    }

    @Test
    public void einspeisenNurDirektAmAuto() throws Exception {
        String body = stand("laeuft").put("bild", Base64.getEncoder().encodeToString(JPEG)).toString();
        assertEquals(403, rufe("POST", "/api/webcam/einspeisen", body, true, false, false, false).code);
        assertEquals(403, rufe("POST", "/api/webcam/einspeisen", body, true, true, true, false).code);
        assertEquals(403, rufe("POST", "/api/webcam/einspeisen", body, true, true, false, true).code);
        assertEquals(-1, p.status(true, jetzt).getLong("bildAlterMs"));
    }

    @Test
    public void kopplungenGarNicht() throws Exception {
        Antwort a = rufe("GET", "/api/webcam/bild", null, true, false, false, true);
        assertEquals(403, a.code);
        assertEquals(403, rufe("GET", "/api/webcam/status", null, true, false, false, true).code);
    }

    @Test
    public void standWirdBereinigtUndAltertAus() throws Exception {
        einspeisen(stand("laeuft"), true);
        JSONObject s = rufe("GET", "/api/webcam/status", null, true, true, false, false).json();
        assertEquals("laeuft", s.getString("zustand"));
        assertTrue(s.getBoolean("angeschlossen"));
        assertEquals("Steuerzeichen raus", "Cam X", s.getString("name"));
        assertEquals(640, s.getInt("breite"));
        assertEquals("mittel", s.getString("aufloesung"));
        jetzt += WebcamPuffer.MELDUNG_FRISCH_MS + 1;
        s = rufe("GET", "/api/webcam/status", null, true, true, false, false).json();
        assertEquals("app_meldet_nicht", s.getString("zustand"));
        assertFalse(s.getBoolean("angeschlossen"));
        assertFalse(s.has("name"));
    }

    @Test
    public void unbekannterPfad404() throws Exception {
        assertEquals(404, rufe("GET", "/api/webcam/sonstwas", null, true, true, false, false).code);
        assertEquals(404, rufe("POST", "/api/webcam/bild", null, true, true, false, false).code);
    }

    @Test
    public void handyWebNurLesenMitKameraRecht() {
        assertTrue(WebHandyGuard.webcamErlaubt("GET", "/api/webcam/bild?t=1", true));
        assertTrue(WebHandyGuard.webcamErlaubt("GET", "/api/webcam/status", true));
        assertFalse(WebHandyGuard.webcamErlaubt("GET", "/api/webcam/bild", false));
        assertFalse(WebHandyGuard.webcamErlaubt("POST", "/api/webcam/einspeisen", true));
        assertFalse(WebHandyGuard.webcamErlaubt("GET", "/api/webcam/einspeisen", true));
        assertTrue("ohne Ausnahme gesperrt", WebHandyGuard.blocks("GET", "/api/webcam/bild"));
    }

    @Test
    public void einspeisenFluteNichtDasSchreibProtokoll() {
        assertNull(SchreibProtokoll.zeile("POST", "/api/webcam/einspeisen", "lokal"));
        assertTrue(SchreibProtokoll.zeile("POST", "/api/webcam/andere", "lokal") != null);
    }

    @Test
    public void verdrahtung() throws Exception {
        String http = lies("app/src/main/java/at/greenchili/surfmate/server/HttpServer.java");
        assertTrue(http.contains("path.startsWith(WebcamApiHandler.PFAD)"));
        assertTrue(http.contains("WebHandyGuard.webcamErlaubt(method, pathOnly"));
        assertFalse("nie über Regeln (Automation)", http.contains("\"/api/webcam"));
        String demo = lies("app/src/main/java/at/greenchili/surfmate/server/DemoProfil.java");
        assertTrue(demo.contains("\"/api/webcam/\""));
        String live = lies("app/src/main/assets/web/local/live-view.html");
        assertTrue(live.contains("webcam-live.js"));
    }

    @Test
    public void abWerkKeinUsbFilterImManifest() throws Exception {
        String m = lies("app/src/main/AndroidManifest.xml");
        assertFalse("ein Manifest-Filter fragte bei jedem Anstecken, auch mit Schalter aus",
                m.contains("USB_DEVICE_ATTACHED"));
        String d = lies("app/src/main/java/at/greenchili/surfmate/webcam/WebcamDienst.java");
        assertTrue(d.contains("registerReceiver(empfaenger"));
        assertFalse("Camera2 wird nur erkannt, nie geöffnet", d.contains("openCamera"));
    }

    @Test
    public void katalogAbWerkAus() {
        boolean gefunden = false;
        for (at.greenchili.surfmate.einstellungen.Feld f : at.greenchili.surfmate.einstellungen.Katalog.felder(
                new at.greenchili.surfmate.einstellungen.Katalog.Kontext())) {
            if (f.key.equals("webcam.aktiv")) {
                gefunden = true;
                assertEquals(Boolean.FALSE, f.standard);
            }
            if (f.key.equals("webcam.aufloesung")) assertEquals("niedrig", f.standard);
        }
        assertTrue(gefunden);
    }

    static String lies(String rel) throws Exception {
        java.nio.file.Path p = Paths.get(rel);
        if (!Files.exists(p)) p = Paths.get("..").resolve(rel);
        return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
    }
}
