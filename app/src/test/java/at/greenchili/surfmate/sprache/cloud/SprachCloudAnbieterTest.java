package at.greenchili.surfmate.sprache.cloud;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.json.JSONObject;
import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/** Anfrageform der Anbieter laut Doku (06.12.2026), ohne echtes Netz. */
public class SprachCloudAnbieterTest {

    private static final class Aufnahme implements Netz {
        String url;
        Map<String, String> kopf;
        byte[] rumpf;
        final int status;
        final byte[] antwort;

        Aufnahme(int status, String antwort) { this(status, antwort.getBytes(StandardCharsets.UTF_8)); }

        Aufnahme(int status, byte[] antwort) {
            this.status = status;
            this.antwort = antwort;
        }

        @Override
        public Antwort post(String url, Map<String, String> kopf, byte[] rumpf) {
            this.url = url;
            this.kopf = kopf;
            this.rumpf = rumpf;
            return new Antwort(status, antwort);
        }

        String rumpfText() { return new String(rumpf, StandardCharsets.ISO_8859_1); }
    }

    private static final byte[] PCM = {1, 0, 2, 0, 3, 0, 4, 0};

    @Test
    public void openAiErkennungMultipartMitWav() throws Exception {
        Aufnahme n = new Aufnahme(200, "{\"text\":\" Klima an \"}");
        OpenAiSprache o = new OpenAiSprache(n, "https://api.openai.com", "sk-x", "gpt-4o-mini-transcribe", "gpt-4o-mini-tts", "coral");
        assertEquals("Klima an", o.erkennen(PCM, "de"));
        assertEquals("https://api.openai.com/v1/audio/transcriptions", n.url);
        assertEquals("Bearer sk-x", n.kopf.get("Authorization"));
        assertTrue(n.kopf.get("Content-Type").startsWith("multipart/form-data; boundary="));
        String r = n.rumpfText();
        assertTrue(r.contains("name=\"model\"\r\n\r\ngpt-4o-mini-transcribe"));
        assertTrue(r.contains("name=\"language\"\r\n\r\nde"));
        assertTrue(r.contains("filename=\"sprache.wav\""));
        assertTrue(r.contains("RIFF") && r.contains("WAVE"));
    }

    @Test
    public void openAiStimmeAlsPcm24k() throws Exception {
        byte[] ton = {9, 9, 8, 8};
        Aufnahme n = new Aufnahme(200, ton);
        OpenAiSprache o = new OpenAiSprache(n, "https://eu.api.openai.com", "sk-x", "m", "gpt-4o-mini-tts", "coral");
        Ton t = o.sprechen("Klima ist an", "de");
        assertEquals("https://eu.api.openai.com/v1/audio/speech", n.url);
        JSONObject b = new JSONObject(new String(n.rumpf, StandardCharsets.UTF_8));
        assertEquals("pcm", b.getString("response_format"));
        assertEquals("Klima ist an", b.getString("input"));
        assertEquals(24_000, t.rate);
        assertArrayEquals(ton, t.pcm);
    }

    @Test
    public void openAiStimmeUeberRealtime() throws Exception {
        java.util.List<String> urls = new java.util.ArrayList<>();
        java.util.List<JSONObject> gesendet = new java.util.ArrayList<>();
        Echtzeit e = (u, k, s, ende, ms) -> {
            urls.add(u);
            assertEquals("Bearer sk-x", k.get("Authorization"));
            gesendet.addAll(s);
            java.util.List<JSONObject> r = new java.util.ArrayList<>();
            try {
                r.add(new JSONObject().put("type", "response.output_audio.delta").put("delta", "AQI="));
                r.add(new JSONObject().put("type", "response.output_audio.delta").put("delta", "AwQ="));
                JSONObject fertig = new JSONObject().put("type", "response.done");
                assertTrue(ende.test(fertig));
                r.add(fertig);
            } catch (Exception x) { throw new AssertionError(x); }
            return r;
        };
        OpenAiSprache o = new OpenAiSprache((u, k, r) -> { throw new AssertionError("kein /v1/audio/speech"); }, e,
                "https://eu.api.openai.com", "sk-x", "gpt-transcribe", "gpt-realtime-2.1-mini", "marin");
        Ton t = o.sprechen("Klima ist an", "de");
        assertArrayEquals(new byte[] {1, 2, 3, 4}, t.pcm);
        assertEquals("wss://eu.api.openai.com/v1/realtime?model=gpt-realtime-2.1-mini", urls.get(0));
        JSONObject sitzung = gesendet.get(0).getJSONObject("session");
        assertEquals("audio", sitzung.getJSONArray("output_modalities").getString(0));
        assertEquals("marin", sitzung.getJSONObject("audio").getJSONObject("output").getString("voice"));
        assertTrue(sitzung.getString("instructions").contains("genau so vor"));
        assertEquals("Klima ist an", gesendet.get(1).getJSONObject("item").getJSONArray("content").getJSONObject(0).getString("text"));
        assertEquals("response.create", gesendet.get(2).getString("type"));
        // Fehler aus der Sitzung
        OpenAiSprache f = new OpenAiSprache(null, (u, k, s, ende, ms) -> { throw new IOException("status 401"); },
                "https://api.openai.com", "k", "m", "gpt-realtime-2.1-mini", "marin");
        try {
            f.sprechen("x", "de");
            fail("Fehler erwartet");
        } catch (SprachCloudFehler x) {
            assertEquals(SprachCloudFehler.AUTH, x.grund);
        }
        assertTrue(OpenAiSprache.echtzeitModell(SprachCloudConfig.OPENAI_TTS_MODELL));
        assertEquals("gpt-transcribe", SprachCloudConfig.OPENAI_STT_MODELL);
    }

    @Test
    public void openAiFehlerGruende() {
        assertGrund(new OpenAiSprache(new Aufnahme(401, "{}"), "https://api.openai.com", "k", "m", "m", "v"), SprachCloudFehler.AUTH);
        assertGrund(new OpenAiSprache(new Aufnahme(429, "{}"), "https://api.openai.com", "k", "m", "m", "v"), SprachCloudFehler.LIMIT);
        assertGrund(new OpenAiSprache((u, k, r) -> { throw new IOException("weg"); }, "https://api.openai.com", "k", "m", "m", "v"),
                SprachCloudFehler.NETZ);
    }

    private static void assertGrund(SttAnbieter a, String grund) {
        try {
            a.erkennen(PCM, "de");
            fail("Fehler erwartet");
        } catch (SprachCloudFehler e) {
            assertEquals(grund, e.grund);
        }
    }

    @Test
    public void miniMaxErkennungMitSprachkopf() throws Exception {
        Aufnahme n = new Aufnahme(200, "{\"text\":\"klima an\",\"duration\":1.2}");
        MiniMaxSprache m = new MiniMaxSprache(n, "https://api.minimax.io", "sk-m", "speech-2.8-hd", "German_FriendlyMan");
        assertEquals("klima an", m.erkennen(PCM, "de"));
        assertEquals("https://api.minimax.io/v1/speech_to_text", n.url);
        assertEquals("de", n.kopf.get("language"));
        // Niederländisch und Ungarisch stehen nicht in der Liste von MiniMax: Kopf weglassen statt 400 riskieren
        for (String sp : new String[] {"nl", "hu", "xx", ""}) {
            m.erkennen(PCM, sp);
            assertFalse(sp, n.kopf.containsKey("language"));
        }
        assertTrue(n.rumpfText().contains("name=\"model\"\r\n\r\nasr-1.0"));
        assertGrund(new MiniMaxSprache(new Aufnahme(200, "{\"type\":\"error\",\"error\":{}}"), "https://api.minimax.io", "k", "m", "v"),
                SprachCloudFehler.ANBIETER);
    }

    @Test
    public void miniMaxStimmeHexPcm() throws Exception {
        Aufnahme n = new Aufnahme(200, "{\"data\":{\"audio\":\"0a0b0c0d\",\"status\":2},\"base_resp\":{\"status_code\":0,\"status_msg\":\"success\"}}");
        MiniMaxSprache m = new MiniMaxSprache(n, "https://api.minimax.io", "sk-m", "speech-2.8-hd", "German_FriendlyMan");
        Ton t = m.sprechen("Hallo", "de");
        assertArrayEquals(new byte[] {10, 11, 12, 13}, t.pcm);
        assertEquals(24_000, t.rate);
        assertEquals("https://api.minimax.io/v1/t2a_v2", n.url);
        JSONObject b = new JSONObject(new String(n.rumpf, StandardCharsets.UTF_8));
        assertEquals("speech-2.8-hd", b.getString("model"));
        assertEquals("German", b.getString("language_boost"));
        assertEquals("pcm", b.getJSONObject("audio_setting").getString("format"));
        assertEquals("German_FriendlyMan", b.getJSONObject("voice_setting").getString("voice_id"));
    }

    @Test
    public void miniMaxStatuscodes() {
        String[][] faelle = {{"1004", SprachCloudFehler.AUTH}, {"1002", SprachCloudFehler.LIMIT}, {"2013", SprachCloudFehler.ANBIETER}};
        for (String[] f : faelle) {
            MiniMaxSprache m = new MiniMaxSprache(new Aufnahme(200, "{\"base_resp\":{\"status_code\":" + f[0] + "}}"),
                    "https://api.minimax.io", "k", "m", "v");
            try {
                m.sprechen("x", "de");
                fail("Fehler erwartet für " + f[0]);
            } catch (SprachCloudFehler e) {
                assertEquals(f[1], e.grund);
            }
        }
    }

    @Test
    public void wavKopfUndHex() {
        byte[] w = Paket.wav(PCM, 16_000);
        assertEquals(44 + PCM.length, w.length);
        assertEquals("RIFF", new String(w, 0, 4, StandardCharsets.US_ASCII));
        assertEquals(16_000, (w[24] & 0xff) | (w[25] & 0xff) << 8 | (w[26] & 0xff) << 16);
        assertEquals(PCM.length, w[40]);
        assertArrayEquals(new byte[] {(byte) 0xff, 0}, Paket.hex("ff00"));
        assertEquals(null, Paket.hex("abc"));
        assertEquals(null, Paket.hex("zz"));
        assertEquals("German", MiniMaxSprache.boost("de"));
        assertEquals("auto", MiniMaxSprache.boost("xx"));
    }
}
