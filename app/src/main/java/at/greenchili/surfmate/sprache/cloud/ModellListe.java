package at.greenchili.surfmate.sprache.cloud;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Modell- und Stimmenlisten für die Einstellungsseite. Rein, ohne Netz (der Kern holt die Rohantworten).
 *
 * <ul>
 *   <li>OpenAI {@code GET /v1/models}: {@code data[].id}, optional {@code shutdown_date}. Ein Zweck-Feld gibt es laut
 *       Doku nicht, darum nach der ID gefiltert ({@link #openaiZweck}).</li>
 *   <li>MiniMax {@code GET /v1/models} listet laut Doku nur Textmodelle; Sprachmodelle stehen darum als gepflegte
 *       Liste aus der Doku ({@link #MINIMAX_TTS}, {@link #MINIMAX_STT}, Stand {@value #STAND}). Stimmen über
 *       {@code POST /v1/get_voice} ({@code system_voice[].voice_id/voice_name}).</li>
 *   <li>Bekannte Abschaltdaten aus der OpenAI-Doku ({@link #ABSCHALTUNG}), falls die Antwort keins nennt.</li>
 * </ul>
 */
public final class ModellListe {

    private ModellListe() {}

    public static final String STT = "stt", TTS = "tts", CHAT = "chat";
    /** Stand der gepflegten Listen (gelesen in der offiziellen Doku). */
    public static final String STAND = "2026-12-06";

    /** MiniMax T2A-Modelle laut Doku (Enum von /v1/t2a_v2, neueste zuerst; ältere 01/02 ausgelassen). */
    public static final List<String> MINIMAX_TTS = Collections.unmodifiableList(Arrays.asList(
            "speech-2.8-hd", "speech-2.8-turbo", "speech-2.6-hd", "speech-2.6-turbo"));
    /** MiniMax ASR laut Doku: „The current public model is asr-1.0“. */
    public static final List<String> MINIMAX_STT = Collections.singletonList("asr-1.0");
    /** OpenAI-Stimmen laut TTS-Doku (marin und cedar empfohlen). */
    public static final List<String> OPENAI_STIMMEN = Collections.unmodifiableList(Arrays.asList(
            "marin", "cedar", "alloy", "ash", "ballad", "coral", "echo", "fable", "nova", "onyx", "sage", "shimmer", "verse"));

    /** Abschaltdaten laut OpenAI-Doku (developers.openai.com/api/docs/deprecations, gelesen 06.12.2026). */
    public static final Map<String, String> ABSCHALTUNG;
    static {
        Map<String, String> m = new LinkedHashMap<>();
        for (String id : new String[] {"tts-1", "tts-1-hd", "gpt-4o-mini-tts"}) m.put(id, "2027-01-06");
        for (String id : new String[] {"gpt-4o-transcribe", "gpt-4o-mini-transcribe", "whisper-1", "gpt-4o-transcribe-diarize"}) {
            m.put(id, "2027-02-26");
        }
        ABSCHALTUNG = Collections.unmodifiableMap(m);
    }

    /** Zweck eines OpenAI-Modells nach seiner ID, oder null (nicht für Panoptes-Sprache/Chat). */
    public static String openaiZweck(String id) {
        String s = id == null ? "" : id.toLowerCase(Locale.ROOT);
        if (s.contains("transcribe") || s.startsWith("whisper")) return STT;
        if (s.contains("tts") || s.startsWith("gpt-realtime")) return TTS;
        for (String nein : new String[] {"embedding", "image", "dall-e", "moderation", "search", "audio", "realtime", "live",
                "sora", "codex", "computer-use", "instruct", "babbage", "davinci"}) {
            if (s.contains(nein)) return null;
        }
        if (s.startsWith("gpt-") || s.matches("o\\d.*")) return CHAT;
        return null;
    }

    /** Abschaltdatum aus der Antwort oder aus der bekannten Liste (Basis-ID ohne Datumsendung), sonst null. */
    static String abschaltung(String id, String ausAntwort) {
        if (ausAntwort != null && !ausAntwort.isEmpty() && !"null".equals(ausAntwort)) return ausAntwort;
        String d = ABSCHALTUNG.get(id);
        if (d != null) return d;
        String basis = id == null ? "" : id.replaceFirst("-\\d{4}-\\d{2}-\\d{2}$", "");
        return ABSCHALTUNG.get(basis);
    }

    /** OpenAI-Modelle eines Zwecks aus der Rohantwort, sortiert (ohne Abschaltung zuerst, dann nach ID). */
    public static JSONArray openai(JSONObject roh, String zweck) throws Exception {
        JSONArray d = roh == null ? null : roh.optJSONArray("data");
        java.util.List<JSONObject> l = new java.util.ArrayList<>();
        if (d != null) {
            for (int i = 0; i < d.length(); i++) {
                JSONObject m = d.optJSONObject(i);
                String id = m == null ? "" : m.optString("id", "");
                if (id.isEmpty() || !zweck.equals(openaiZweck(id))) continue;
                JSONObject e = new JSONObject().put("id", id);
                String ab = abschaltung(id, m.isNull("shutdown_date") ? null : m.optString("shutdown_date", null));
                if (ab != null) e.put("abschaltung", ab);
                l.add(e);
            }
        }
        l.sort((a, b) -> {
            int x = Boolean.compare(a.has("abschaltung"), b.has("abschaltung"));
            return x != 0 ? x : a.optString("id").compareTo(b.optString("id"));
        });
        return new JSONArray(l);
    }

    /** MiniMax-Textmodelle aus {@code GET /v1/models} ({@code data[].id}). */
    public static JSONArray minimaxChat(JSONObject roh) throws Exception {
        JSONArray d = roh == null ? null : roh.optJSONArray("data");
        JSONArray a = new JSONArray();
        if (d != null) {
            for (int i = 0; i < d.length(); i++) {
                String id = d.optJSONObject(i) == null ? "" : d.optJSONObject(i).optString("id", "");
                if (!id.isEmpty()) a.put(new JSONObject().put("id", id));
            }
        }
        return a;
    }

    /** Gepflegte Liste als Modell-Einträge. */
    public static JSONArray liste(List<String> ids) throws Exception {
        JSONArray a = new JSONArray();
        for (String id : ids) {
            JSONObject e = new JSONObject().put("id", id);
            String ab = abschaltung(id, null);
            if (ab != null) e.put("abschaltung", ab);
            a.put(e);
        }
        return a;
    }

    /** MiniMax-Stimmen aus {@code POST /v1/get_voice} ({@code system_voice[]}); Fehlercode ≠ 0 = null. */
    public static JSONArray minimaxStimmen(JSONObject roh) throws Exception {
        if (roh == null) return null;
        JSONObject br = roh.optJSONObject("base_resp");
        if (br != null && br.optInt("status_code", 0) != 0) return null;
        JSONArray s = roh.optJSONArray("system_voice");
        JSONArray a = new JSONArray();
        if (s == null) return a;
        java.util.List<JSONObject> l = new java.util.ArrayList<>();
        for (int i = 0; i < s.length(); i++) {
            JSONObject v = s.optJSONObject(i);
            String id = v == null ? "" : v.optString("voice_id", "");
            if (id.isEmpty()) continue;
            l.add(new JSONObject().put("id", id).put("name", v.optString("voice_name", id)));
        }
        // Deutsche Stimmen zuerst (Panoptes-Community: DACH), sonst nach ID
        l.sort((x, y) -> {
            int dx = x.optString("id").startsWith("German_") ? 0 : 1, dy = y.optString("id").startsWith("German_") ? 0 : 1;
            return dx != dy ? dx - dy : x.optString("id").compareTo(y.optString("id"));
        });
        return new JSONArray(l);
    }

    /** Gepflegte Liste als Stimmen-Einträge. */
    public static JSONArray stimmen(List<String> ids) throws Exception {
        JSONArray a = new JSONArray();
        for (String id : ids) a.put(new JSONObject().put("id", id).put("name", id));
        return a;
    }
}
