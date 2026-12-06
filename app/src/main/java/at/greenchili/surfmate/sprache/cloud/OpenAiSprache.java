package at.greenchili.surfmate.sprache.cloud;

import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * OpenAI mit eigenem Schlüssel: Erkennung {@code POST /v1/audio/transcriptions} (multipart, WAV, Antwort {@code text}),
 * Sprache je nach Modell:
 * <ul>
 *   <li>{@code gpt-realtime…} (Standard {@code gpt-realtime-2.1-mini}): Realtime-Sitzung, Text rein, Ton raus (PCM 24 kHz),
 *       mit der Anweisung, den Text wörtlich vorzulesen. Laut OpenAI-Doku (developers.openai.com/api/docs/deprecations und
 *       …/guides/text-to-speech, gelesen 06.12.2026) ist das der Ersatz für {@code tts-1}, {@code tts-1-hd} und
 *       {@code gpt-4o-mini-tts} (Abschaltung 06.01.2027) und läuft nicht über {@code /v1/audio/speech}.</li>
 *   <li>sonst {@code POST /v1/audio/speech} mit {@code response_format: pcm} (alte Modelle bis zu ihrer Abschaltung).</li>
 * </ul>
 */
public final class OpenAiSprache implements SttAnbieter, TtsAnbieter {

    static final int TTS_RATE = 24_000;

    static final long ECHTZEIT_MS = 20_000L;
    static final String VORLESEN = "Lies den Text der Nutzernachricht genau so vor, wie er dasteht, in seiner Sprache. "
            + "Füge nichts hinzu, lass nichts weg, beantworte ihn nicht und stelle keine Fragen.";

    private final Netz netz;
    private final Echtzeit echtzeit;
    private final String basis, schluessel, sttModell, ttsModell, stimme;

    public OpenAiSprache(Netz netz, String basis, String schluessel, String sttModell, String ttsModell, String stimme) {
        this(netz, new Echtzeit.Echt(), basis, schluessel, sttModell, ttsModell, stimme);
    }

    public OpenAiSprache(Netz netz, Echtzeit echtzeit, String basis, String schluessel, String sttModell, String ttsModell,
                         String stimme) {
        this.echtzeit = echtzeit;
        this.netz = netz;
        this.basis = basis;
        this.schluessel = schluessel;
        this.sttModell = sttModell;
        this.ttsModell = ttsModell;
        this.stimme = stimme;
    }

    private Map<String, String> kopf(String typ) {
        Map<String, String> k = new LinkedHashMap<>();
        k.put("Authorization", "Bearer " + schluessel);
        k.put("Content-Type", typ);
        return k;
    }

    @Override
    public String erkennen(byte[] pcm16k, String sprache) throws SprachCloudFehler {
        Paket.Formular f = new Paket.Formular()
                .feld("model", sttModell)
                .feld("language", sprache)
                .feld("response_format", "json")
                .datei("file", "sprache.wav", "audio/wav", Paket.wav(pcm16k, 16_000));
        Netz.Antwort a = senden(basis + "/v1/audio/transcriptions", kopf(f.typ()), f.bytes());
        try {
            return new JSONObject(a.text()).optString("text", "").trim();
        } catch (Exception e) {
            throw new SprachCloudFehler(SprachCloudFehler.ANTWORT);
        }
    }

    /** Geht dieses Modell über die Realtime-Schnittstelle? */
    static boolean echtzeitModell(String modell) {
        return modell != null && modell.startsWith("gpt-realtime");
    }

    @Override
    public Ton sprechen(String text, String sprache) throws SprachCloudFehler {
        if (echtzeitModell(ttsModell)) return sprechenEchtzeit(text);
        byte[] rumpf;
        try {
            rumpf = new JSONObject().put("model", ttsModell).put("voice", stimme).put("input", text)
                    .put("response_format", "pcm").toString().getBytes(StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new SprachCloudFehler(SprachCloudFehler.ANTWORT);
        }
        Netz.Antwort a = senden(basis + "/v1/audio/speech", kopf("application/json"), rumpf);
        if (a.daten.length < 2) throw new SprachCloudFehler(SprachCloudFehler.ANTWORT);
        return new Ton(a.daten, TTS_RATE);
    }

    /** Realtime: Sitzung nur mit Ton-Ausgabe, eine Nutzernachricht, eine Antwort; Ton aus {@code response.output_audio.delta}. */
    private Ton sprechenEchtzeit(String text) throws SprachCloudFehler {
        java.util.List<JSONObject> senden = new java.util.ArrayList<>();
        try {
            senden.add(new JSONObject().put("type", "session.update").put("session", new JSONObject()
                    .put("type", "realtime")
                    .put("model", ttsModell)
                    .put("output_modalities", new org.json.JSONArray().put("audio"))
                    .put("instructions", VORLESEN)
                    .put("audio", new JSONObject().put("output", new JSONObject()
                            .put("format", new JSONObject().put("type", "audio/pcm").put("rate", TTS_RATE))
                            .put("voice", stimme)))));
            senden.add(new JSONObject().put("type", "conversation.item.create").put("item", new JSONObject()
                    .put("type", "message").put("role", "user")
                    .put("content", new org.json.JSONArray().put(new JSONObject().put("type", "input_text").put("text", text)))));
            senden.add(new JSONObject().put("type", "response.create"));
        } catch (Exception e) {
            throw new SprachCloudFehler(SprachCloudFehler.ANTWORT);
        }
        Map<String, String> k = new LinkedHashMap<>();
        k.put("Authorization", "Bearer " + schluessel);
        String url = basis.replaceFirst("^https://", "wss://") + "/v1/realtime?model=" + ttsModell;
        java.util.List<JSONObject> ereignisse;
        try {
            ereignisse = echtzeit.sitzung(url, k, senden,
                    e -> "response.done".equals(e.optString("type")) || "error".equals(e.optString("type")), ECHTZEIT_MS);
        } catch (IOException e) {
            String m = String.valueOf(e.getMessage());
            if (m.startsWith("status ")) {
                int st;
                try { st = Integer.parseInt(m.substring(7).trim()); } catch (NumberFormatException x) { st = 0; }
                throw new SprachCloudFehler(SprachCloudFehler.ausStatus(st));
            }
            throw new SprachCloudFehler(SprachCloudFehler.NETZ);
        }
        java.io.ByteArrayOutputStream ton = new java.io.ByteArrayOutputStream();
        for (JSONObject e : ereignisse) {
            String typ = e.optString("type");
            if ("error".equals(typ)) {
                JSONObject f = e.optJSONObject("error");
                String code = f == null ? "" : f.optString("code", "") + f.optString("type", "");
                throw new SprachCloudFehler(code.contains("auth") || code.contains("api_key") ? SprachCloudFehler.AUTH
                        : code.contains("rate") ? SprachCloudFehler.LIMIT : SprachCloudFehler.ANBIETER);
            }
            if ("response.output_audio.delta".equals(typ)) {
                try {
                    byte[] b = java.util.Base64.getDecoder().decode(e.optString("delta", ""));
                    ton.write(b, 0, b.length);
                } catch (IllegalArgumentException x) {
                    throw new SprachCloudFehler(SprachCloudFehler.ANTWORT);
                }
            }
        }
        if (ton.size() < 2) throw new SprachCloudFehler(SprachCloudFehler.ANTWORT);
        return new Ton(ton.toByteArray(), TTS_RATE);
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
