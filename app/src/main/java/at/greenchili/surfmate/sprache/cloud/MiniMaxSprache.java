package at.greenchili.surfmate.sprache.cloud;

import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * MiniMax mit eigenem Schlüssel. Server außerhalb der EU; nur nach Freigabe des Datenstandorts.
 *
 * <ul>
 *   <li>Erkennung {@code POST /v1/speech_to_text} (multipart, Modell {@code asr-1.0}, Sprache als Kopf {@code language},
 *       WAV; rohes PCM nimmt MiniMax nicht). Antwort {@code {"text": …}}, Fehler {@code {"type":"error", …}}.</li>
 *   <li>Sprache {@code POST /v1/t2a_v2} mit {@code audio_setting.format = pcm}, 24 kHz mono; Ton kommt als Hex in
 *       {@code data.audio}, Erfolg nur bei {@code base_resp.status_code == 0} (1004 = Schlüssel, 1002 = Limit).</li>
 * </ul>
 */
public final class MiniMaxSprache implements SttAnbieter, TtsAnbieter {

    static final int TTS_RATE = 24_000;
    static final String STT_MODELL = "asr-1.0";
    /** App-Sprachen, die MiniMax laut Doku als Kopf {@code language} kennt; Niederländisch und Ungarisch erkennt es selbst. */
    static final java.util.Set<String> STT_SPRACHEN = java.util.Collections.unmodifiableSet(new java.util.HashSet<>(
            java.util.Arrays.asList("de", "en", "fr", "it", "es", "pt", "tr", "pl")));

    private final Netz netz;
    private final String basis, schluessel, ttsModell, stimme;

    public MiniMaxSprache(Netz netz, String basis, String schluessel, String ttsModell, String stimme) {
        this.netz = netz;
        this.basis = basis;
        this.schluessel = schluessel;
        this.ttsModell = ttsModell;
        this.stimme = stimme;
    }

    /** Sprachverstärkung im TTS ({@code language_boost}); Unbekanntes = {@code auto}. */
    static String boost(String sprache) {
        switch (sprache == null ? "" : sprache) {
            case "de": return "German";
            case "en": return "English";
            case "fr": return "French";
            case "it": return "Italian";
            case "nl": return "Dutch";
            case "es": return "Spanish";
            case "pt": return "Portuguese";
            case "tr": return "Turkish";
            case "pl": return "Polish";
            case "hu": return "Hungarian";
            default: return "auto";
        }
    }

    @Override
    public String erkennen(byte[] pcm16k, String sprache) throws SprachCloudFehler {
        Paket.Formular f = new Paket.Formular()
                .feld("model", STT_MODELL)
                .feld("response_format", "json")
                .datei("file", "sprache.wav", "audio/wav", Paket.wav(pcm16k, 16_000));
        Map<String, String> k = kopf(f.typ());
        if (sprache != null && STT_SPRACHEN.contains(sprache)) k.put("language", sprache);
        Netz.Antwort a = senden(basis + "/v1/speech_to_text", k, f.bytes());
        try {
            JSONObject o = new JSONObject(a.text());
            if ("error".equals(o.optString("type"))) throw new SprachCloudFehler(SprachCloudFehler.ANBIETER);
            return o.optString("text", "").trim();
        } catch (SprachCloudFehler e) {
            throw e;
        } catch (Exception e) {
            throw new SprachCloudFehler(SprachCloudFehler.ANTWORT);
        }
    }

    @Override
    public Ton sprechen(String text, String sprache) throws SprachCloudFehler {
        byte[] rumpf;
        try {
            rumpf = new JSONObject()
                    .put("model", ttsModell)
                    .put("text", text)
                    .put("stream", false)
                    .put("language_boost", boost(sprache))
                    .put("output_format", "hex")
                    .put("voice_setting", new JSONObject().put("voice_id", stimme).put("speed", 1).put("vol", 1).put("pitch", 0))
                    .put("audio_setting", new JSONObject().put("sample_rate", TTS_RATE).put("format", "pcm").put("channel", 1))
                    .toString().getBytes(StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new SprachCloudFehler(SprachCloudFehler.ANTWORT);
        }
        Netz.Antwort a = senden(basis + "/v1/t2a_v2", kopf("application/json"), rumpf);
        try {
            JSONObject o = new JSONObject(a.text());
            JSONObject br = o.optJSONObject("base_resp");
            int code = br == null ? -1 : br.optInt("status_code", -1);
            if (code == 1004) throw new SprachCloudFehler(SprachCloudFehler.AUTH);
            if (code == 1002) throw new SprachCloudFehler(SprachCloudFehler.LIMIT);
            if (code != 0) throw new SprachCloudFehler(SprachCloudFehler.ANBIETER);
            JSONObject d = o.optJSONObject("data");
            byte[] pcm = Paket.hex(d == null ? null : d.optString("audio", null));
            if (pcm == null || pcm.length < 2) throw new SprachCloudFehler(SprachCloudFehler.ANTWORT);
            return new Ton(pcm, TTS_RATE);
        } catch (SprachCloudFehler e) {
            throw e;
        } catch (Exception e) {
            throw new SprachCloudFehler(SprachCloudFehler.ANTWORT);
        }
    }

    private Map<String, String> kopf(String typ) {
        Map<String, String> k = new LinkedHashMap<>();
        k.put("Authorization", "Bearer " + schluessel);
        k.put("Content-Type", typ);
        return k;
    }

    private Netz.Antwort senden(String url, Map<String, String> kopf, byte[] rumpf) throws SprachCloudFehler {
        Netz.Antwort a;
        try {
            a = netz.post(url, kopf, rumpf);
        } catch (IOException e) {
            throw new SprachCloudFehler(SprachCloudFehler.NETZ);
        }
        if (a.status >= 400) throw new SprachCloudFehler(SprachCloudFehler.ausStatus(a.status));
        return a;
    }
}
