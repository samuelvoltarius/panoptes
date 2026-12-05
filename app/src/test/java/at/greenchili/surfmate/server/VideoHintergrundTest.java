package at.greenchili.surfmate.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.overlay.HintergrundRegel;
import at.greenchili.surfmate.overlay.VideoHintergrundRegel;

import org.json.JSONObject;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/** 0.1.43.30: animierter Hintergrund über den eigenen Live-Hintergrund – nur im Stand, mit Grenzen, ehrlich. */
public class VideoHintergrundTest {

    private static final byte[] MP4 = {0, 0, 0, 0x18, 'f', 't', 'y', 'p', 'i', 's', 'o', 'm', 0, 0, 2, 0};

    @Test
    public void nurImStandUndMitGenugAkku() {
        assertTrue(VideoHintergrundRegel.abspielen(null, 80));
        assertTrue("Ladestand unbekannt, Auto steht", VideoHintergrundRegel.abspielen(null, Double.NaN));
        assertFalse(VideoHintergrundRegel.abspielen(null, 19.5));
        for (String g : new String[]{"not_park", "moving", "gear_unknown", "state_unknown", "speed_unknown"}) {
            assertFalse(g, VideoHintergrundRegel.abspielen(g, 90));
            assertEquals("fahrt", VideoHintergrundRegel.stillGrund(g, 90));
        }
        assertEquals("akku", VideoHintergrundRegel.stillGrund(null, 10));
        assertNull(VideoHintergrundRegel.stillGrund(null, 50));
    }

    @Test
    public void grenzen() {
        assertNull(VideoHintergrundRegel.grundVideo(15_000, 1920, 1080, 10L << 20));
        assertNull(VideoHintergrundRegel.grundVideo(30_000, 1080, 1920, 10L << 20));
        assertEquals("zu_lang", VideoHintergrundRegel.grundVideo(31_000, 1280, 720, 1L << 20));
        assertEquals("zu_gross", VideoHintergrundRegel.grundVideo(10_000, 3840, 2160, 1L << 20));
        assertEquals("zu_gross", VideoHintergrundRegel.grundVideo(10_000, 1280, 720, 51L << 20));
        assertEquals("art", VideoHintergrundRegel.grundVideo(-1, 1280, 720, 1L << 20));
        assertEquals("art", VideoHintergrundRegel.grundVideo(10_000, 0, 0, 1L << 20));
        assertTrue(VideoHintergrundRegel.istMp4(MP4));
        assertFalse(VideoHintergrundRegel.istMp4("<html><script>xx".getBytes(StandardCharsets.UTF_8)));
        assertEquals("mp4", HintergrundRegel.art(MP4));
        assertNull(HintergrundRegel.grundVorher("loop.MP4", 50L << 20));
        assertEquals("zu_gross", HintergrundRegel.grundVorher("loop.mp4", (50L << 20) + 1));
        assertEquals("zu_gross", HintergrundRegel.grundVorher("bild.jpg", (20L << 20) + 1));
        assertFalse("ehrlich: am Auto noch nicht gesehen", HintergrundRegel.VIDEO_AM_AUTO_GESEHEN);
    }

    @Test
    public void standSagtObDasVideoLaufenDarf() throws Exception {
        DisplayApiHandler.VideoStill vorher = DisplayApiHandler.videoStill;
        try {
            DisplayApiHandler.videoStill = () -> "fahrt";
            JSONObject hg = get().getJSONObject("hintergrund");
            assertFalse(hg.getBoolean("videoAbspielen"));
            assertEquals("fahrt", hg.getString("videoStill"));
            assertEquals(30, hg.getInt("videoMaxSekunden"));
            assertTrue(hg.getBoolean("video"));
            DisplayApiHandler.videoStill = () -> null;
            assertTrue(get().getJSONObject("hintergrund").getBoolean("videoAbspielen"));
        } finally {
            DisplayApiHandler.videoStill = vorher;
        }
    }

    @Test
    public void mp4GehtAnDenLiveHintergrundMitBestaetigung() throws Exception {
        Path tmp = Files.createTempDirectory("hgvideo");
        File vorherZiel = DisplayApiHandler.zielOrdner;
        DisplayApiHandler.AppBruecke vorher = DisplayApiHandler.bruecke;
        final String[] aktion = {null};
        try {
            DisplayApiHandler.setzeUpload(new at.greenchili.surfmate.storage.Dateiablage(tmp.resolve("up").toFile()));
            DisplayApiHandler.zielOrdner = tmp.resolve("ziel").toFile();
            DisplayApiHandler.bruecke = b -> {
                aktion[0] = b.optString("aktion");
                try {
                    return new JSONObject().put("success", true).put("bestaetigen", true);
                } catch (Exception e) {
                    return null;
                }
            };
            String a = post("/api/display/hintergrund/start", "{\"name\":\"loop.mp4\",\"groesse\":" + MP4.length + "}");
            String id = new JSONObject(a.substring(a.indexOf("\r\n\r\n") + 4)).getString("id");
            post("/api/display/hintergrund/teil", "{\"id\":\"" + id + "\",\"nr\":0,\"daten\":\""
                    + java.util.Base64.getEncoder().encodeToString(MP4) + "\"}");
            String antwort = post("/api/display/hintergrund/fertig", "{\"id\":\"" + id + "\"}");
            assertTrue(antwort, antwort.contains("\"ok\":true"));
            assertTrue(antwort, antwort.contains("\"bestaetigen\":true"));
            assertEquals("video", aktion[0]);
            // ein „Video“, das HTML ist, kommt nicht durch
            aktion[0] = null;
            byte[] html = "<html><script>xx".getBytes(StandardCharsets.UTF_8);
            a = post("/api/display/hintergrund/start", "{\"name\":\"loop.mp4\",\"groesse\":" + html.length + "}");
            id = new JSONObject(a.substring(a.indexOf("\r\n\r\n") + 4)).getString("id");
            post("/api/display/hintergrund/teil", "{\"id\":\"" + id + "\",\"nr\":0,\"daten\":\""
                    + java.util.Base64.getEncoder().encodeToString(html) + "\"}");
            antwort = post("/api/display/hintergrund/fertig", "{\"id\":\"" + id + "\"}");
            assertTrue(antwort, antwort.contains("\"grund\":\"art\""));
            assertNull(aktion[0]);
        } finally {
            DisplayApiHandler.setzeUpload(null);
            DisplayApiHandler.zielOrdner = vorherZiel;
            DisplayApiHandler.bruecke = vorher;
            try (java.util.stream.Stream<Path> s = Files.walk(tmp)) {
                s.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }

    @Test
    public void dienstNurVomSystemGebundenUndOhneTon() throws Exception {
        String m = new String(Files.readAllBytes(Paths.get("src/main/AndroidManifest.xml")), StandardCharsets.UTF_8);
        int i = m.indexOf("overlay.VideoHintergrundDienst");
        assertTrue(i > 0);
        String block = m.substring(i, m.indexOf("</service>", i));
        assertTrue(block.contains("android.permission.BIND_WALLPAPER"));
        String d = new String(Files.readAllBytes(Paths.get(
                "src/main/java/at/greenchili/surfmate/overlay/VideoHintergrundDienst.java")), StandardCharsets.UTF_8);
        assertTrue(d.contains("setVolume(0f, 0f)"));
        assertTrue(d.contains("videoAbspielen"));
        assertTrue(new File("src/main/res/xml/video_hintergrund.xml").isFile());
    }

    private static JSONObject get() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(DisplayApiHandler.handle("GET", "/api/display", "", out));
        String s = out.toString("UTF-8");
        return new JSONObject(s.substring(s.indexOf("\r\n\r\n") + 4));
    }

    private static String post(String pfad, String body) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(DisplayApiHandler.handle("POST", pfad, body, out));
        return out.toString("UTF-8");
    }
}
