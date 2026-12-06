package at.greenchili.surfmate.sprache.cloud;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

/**
 * Konfig-Abschnitt {@value #ABSCHNITT}: Cloud-Spracherkennung und Cloud-Stimme mit eigenem Schlüssel (BYOK). Rein,
 * Verschlüsselung von außen gereicht ({@code CredentialCipher} im Kern, Attrappe im Test).
 *
 * <ul>
 *   <li>Ab Werk aus: {@code stt}/{@code tts} = {@value #AUS}, keine Freigabe, kein Schlüssel. Ohne all das geht kein
 *       Ton und kein Text ins Netz.</li>
 *   <li>Datenstandort-Freigabe je Anbieter ({@code freigabe}): Einen Anbieter wählen geht nur, wenn sein Standort
 *       ({@link #STANDORT}) im selben Schritt oder früher freigegeben wurde. Freigabe zurücknehmen schaltet ihn ab.</li>
 *   <li>Schlüssel je Anbieter, nur verschlüsselt gespeichert (Hin- und Rückweg geprüft, sonst wird nicht gespeichert).
 *       Sie verlassen den Kern nie; {@link #oeffentlich()} meldet nur „gesetzt“.</li>
 *   <li>Adressen fest: OpenAI nur {@code api.openai.com} oder die EU-Adresse {@code eu.api.openai.com}, MiniMax nur
 *       {@code api.minimax.io}. So kann kein Schlüssel an einen fremden Server gehen.</li>
 *   <li>Es gibt keinen eingebauten Schlüssel: jeder Nutzer trägt seinen eigenen ein.</li>
 * </ul>
 */
public final class SprachCloudConfig {

    public static final String ABSCHNITT = "spracheCloud";
    public static final String AUS = "aus";
    public static final String OPENAI = "openai";
    public static final String MINIMAX = "minimax";
    public static final List<String> ANBIETER = Collections.unmodifiableList(Arrays.asList(OPENAI, MINIMAX));

    /** Datenstandort je Anbieter (Kennwort für die Oberfläche; Text aus den Katalogen). */
    public static final Map<String, String> STANDORT;
    static {
        Map<String, String> m = new LinkedHashMap<>();
        m.put(OPENAI, "usa_oder_eu");
        m.put(MINIMAX, "ausserhalb_eu");
        STANDORT = Collections.unmodifiableMap(m);
    }

    public static final String OPENAI_BASIS = "https://api.openai.com";
    public static final String OPENAI_BASIS_EU = "https://eu.api.openai.com";
    public static final String MINIMAX_BASIS = "https://api.minimax.io";

    /**
     * Standardmodelle laut OpenAI-Doku (gelesen 06.12.2026, developers.openai.com/api/docs/deprecations,
     * …/guides/speech-to-text, …/guides/text-to-speech): {@code gpt-4o-mini-transcribe} endet am 26.02.2027, empfohlen ist
     * {@code gpt-transcribe}; {@code gpt-4o-mini-tts}/{@code tts-1} enden am 06.01.2027, Ersatz ist
     * {@code gpt-realtime-2.1-mini} (Realtime, siehe {@link OpenAiSprache}); Stimme laut Doku am besten {@code marin}.
     */
    static final String OPENAI_STT_MODELL = "gpt-transcribe";
    static final String OPENAI_TTS_MODELL = "gpt-realtime-2.1-mini";
    static final String OPENAI_STIMME = "marin";
    static final String MINIMAX_TTS_MODELL = "speech-2.8-hd";
    static final String MINIMAX_STIMME = "German_FriendlyMan";

    static final int MAX_SCHLUESSEL = 4096;
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9._-]{1,64}");

    public final String stt, tts;
    public final Set<String> freigabe;
    final Map<String, String> schluessel;   // Klartext, nur im Speicher des Kerns
    public final boolean openaiEu;
    public final String openaiSttModell, openaiTtsModell, openaiStimme, minimaxTtsModell, minimaxStimme;

    /** Eigenen MiniMax-Schlüssel nicht nötig: den von „Frag Panoptes“ mitbenutzen (Standard an). */
    public final boolean minimaxVonFragPanoptes;
    /** Ist ein MiniMax-Schlüssel bei „Frag Panoptes“ hinterlegt (globaler Host api.minimax.io)? */
    public final boolean fragPanoptesMinimax;
    /** Eigener MiniMax-Schlüssel (Ausweich) gespeichert? */
    public final boolean minimaxEigenerSchluessel;

    private SprachCloudConfig(JSONObject a, UnaryOperator<String> entschluessler, String fragPanoptesMinimaxSchluessel) {
        JSONObject s = a == null ? new JSONObject() : a;
        minimaxVonFragPanoptes = s.optBoolean("minimaxVonFragPanoptes", true);
        String fp = fragPanoptesMinimaxSchluessel == null ? "" : fragPanoptesMinimaxSchluessel;
        fragPanoptesMinimax = !fp.isEmpty();
        stt = anbieterOderAus(s.optString("stt", AUS));
        tts = anbieterOderAus(s.optString("tts", AUS));
        Set<String> f = new LinkedHashSet<>();
        JSONArray fa = s.optJSONArray("freigabe");
        if (fa != null) for (int i = 0; i < fa.length(); i++) if (ANBIETER.contains(fa.optString(i))) f.add(fa.optString(i));
        freigabe = Collections.unmodifiableSet(f);
        Map<String, String> k = new LinkedHashMap<>();
        for (String an : ANBIETER) {
            String gespeichert = s.optString(feldSchluessel(an), "");
            String klar = gespeichert.isEmpty() ? "" : entschluessler.apply(gespeichert);
            k.put(an, klar == null ? "" : klar);
        }
        minimaxEigenerSchluessel = !k.get(MINIMAX).isEmpty();
        // Ein Schlüssel für alles (06.12.2026): MiniMax-Schlüssel aus „Frag Panoptes“ nur im Speicher mitbenutzen,
        // nie als Kopie ablegen. Eigener Schlüssel bleibt der Ausweich, wenn die Mitbenutzung aus ist oder keiner da ist.
        if (minimaxVonFragPanoptes && !fp.isEmpty()) k.put(MINIMAX, fp);
        schluessel = Collections.unmodifiableMap(k);
        openaiEu = s.optBoolean("openaiEu", false);
        openaiSttModell = name(s.optString("openaiSttModell"), OPENAI_STT_MODELL);
        openaiTtsModell = name(s.optString("openaiTtsModell"), OPENAI_TTS_MODELL);
        openaiStimme = name(s.optString("openaiStimme"), OPENAI_STIMME);
        minimaxTtsModell = name(s.optString("minimaxTtsModell"), MINIMAX_TTS_MODELL);
        minimaxStimme = name(s.optString("minimaxStimme"), MINIMAX_STIMME);
    }

    /** Aus dem gespeicherten Abschnitt lesen (Schlüssel werden entschlüsselt). */
    public static SprachCloudConfig aus(JSONObject abschnitt, UnaryOperator<String> entschluessler) {
        return new SprachCloudConfig(abschnitt, entschluessler, null);
    }

    /** Wie oben, mit dem (entschlüsselten, nur im Speicher gehaltenen) MiniMax-Schlüssel von „Frag Panoptes“ oder null. */
    public static SprachCloudConfig aus(JSONObject abschnitt, UnaryOperator<String> entschluessler,
                                        String fragPanoptesMinimaxSchluessel) {
        return new SprachCloudConfig(abschnitt, entschluessler, fragPanoptesMinimaxSchluessel);
    }

    /** Schlüssel eines Anbieters (nur im Kern, z. B. für die Modell-Liste); leer = keiner. */
    public String schluessel(String anbieter) {
        String k = schluessel.get(anbieter);
        return k == null ? "" : k;
    }

    /**
     * Feldname des gespeicherten Schlüssels ({@code openaiApiKey}, {@code minimaxApiKey}). Der Name endet auf
     * „ApiKey“, damit {@code Geheimnisse} ihn beim Lesen der Gesamt-Konfiguration schwärzt.
     */
    static String feldSchluessel(String anbieter) {
        return anbieter + "ApiKey";
    }

    private static String anbieterOderAus(String a) {
        return ANBIETER.contains(a) ? a : AUS;
    }

    private static String name(String wert, String standard) {
        return wert != null && NAME.matcher(wert).matches() ? wert : standard;
    }

    private boolean bereit(String anbieter) {
        return ANBIETER.contains(anbieter) && freigabe.contains(anbieter) && !schluessel.get(anbieter).isEmpty();
    }

    /** Darf Ton an den gewählten Erkennungs-Anbieter gehen? */
    public boolean sttBereit() { return bereit(stt); }

    /** Darf Text an den gewählten Sprach-Anbieter gehen? */
    public boolean ttsBereit() { return bereit(tts); }

    public String openaiBasis() { return openaiEu ? OPENAI_BASIS_EU : OPENAI_BASIS; }

    /** Erkennung des gewählten Anbieters oder null (nicht bereit). */
    public SttAnbieter sttAnbieter(Netz netz) { return sttAnbieter(netz, new Echtzeit.Echt()); }

    public SttAnbieter sttAnbieter(Netz netz, Echtzeit echtzeit) {
        if (!sttBereit()) return null;
        return OPENAI.equals(stt) ? openai(netz, echtzeit) : minimax(netz);
    }

    /** Stimme des gewählten Anbieters oder null (nicht bereit). */
    public TtsAnbieter ttsAnbieter(Netz netz) { return ttsAnbieter(netz, new Echtzeit.Echt()); }

    public TtsAnbieter ttsAnbieter(Netz netz, Echtzeit echtzeit) {
        if (!ttsBereit()) return null;
        return OPENAI.equals(tts) ? openai(netz, echtzeit) : minimax(netz);
    }

    private OpenAiSprache openai(Netz netz, Echtzeit echtzeit) {
        return new OpenAiSprache(netz, echtzeit, openaiBasis(), schluessel.get(OPENAI), openaiSttModell, openaiTtsModell,
                openaiStimme);
    }

    /** Monatszähler {@code {monat:"JJJJ-MM", sttSekunden, ttsZeichen}}; aus einem anderen Monat = 0. */
    public static JSONObject zaehler(JSONObject abschnitt, String monat) {
        JSONObject z = abschnitt == null ? null : abschnitt.optJSONObject("zaehler");
        try {
            if (z == null || !monat.equals(z.optString("monat"))) {
                return new JSONObject().put("monat", monat).put("sttSekunden", 0).put("ttsZeichen", 0);
            }
            return new JSONObject().put("monat", monat).put("sttSekunden", Math.max(0, z.optLong("sttSekunden", 0)))
                    .put("ttsZeichen", Math.max(0, z.optLong("ttsZeichen", 0)));
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    /** Zähler um Sekunden Ton bzw. Zeichen Text erhöhen (neuer Monat beginnt bei 0). */
    public static JSONObject zaehlen(JSONObject abschnitt, String monat, long sttSekunden, long ttsZeichen) {
        JSONObject z = zaehler(abschnitt, monat);
        try {
            z.put("sttSekunden", z.optLong("sttSekunden") + Math.max(0, sttSekunden))
                    .put("ttsZeichen", z.optLong("ttsZeichen") + Math.max(0, ttsZeichen));
        } catch (Exception ignored) {
            // nur Zahlen
        }
        return z;
    }

    private MiniMaxSprache minimax(Netz netz) {
        return new MiniMaxSprache(netz, MINIMAX_BASIS, schluessel.get(MINIMAX), minimaxTtsModell, minimaxStimme);
    }

    /** Für die Oberfläche: nie ein Schlüssel, nur ob einer gesetzt ist. */
    public JSONObject oeffentlich() {
        try {
            JSONObject gesetzt = new JSONObject();
            for (String an : ANBIETER) gesetzt.put(an, !schluessel.get(an).isEmpty());
            JSONObject standort = new JSONObject();
            for (Map.Entry<String, String> e : STANDORT.entrySet()) standort.put(e.getKey(), e.getValue());
            return new JSONObject()
                    .put("stt", stt).put("tts", tts)
                    .put("freigabe", new JSONArray(freigabe))
                    .put("schluesselGesetzt", gesetzt)
                    .put("standort", standort)
                    .put("openaiEu", openaiEu)
                    .put("openaiSttModell", openaiSttModell).put("openaiTtsModell", openaiTtsModell)
                    .put("openaiStimme", openaiStimme)
                    .put("minimaxTtsModell", minimaxTtsModell).put("minimaxStimme", minimaxStimme)
                    .put("sttBereit", sttBereit()).put("ttsBereit", ttsBereit())
                    .put("minimaxVonFragPanoptes", minimaxVonFragPanoptes).put("fragPanoptesMinimax", fragPanoptesMinimax)
                    .put("minimaxEigenerSchluessel", minimaxEigenerSchluessel);
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    /** Ergebnis von {@link #speichern}: neuer Abschnitt oder Fehlergrund. */
    public static final class Ergebnis {
        public final JSONObject abschnitt;
        public final String fehler;

        private Ergebnis(JSONObject abschnitt, String fehler) {
            this.abschnitt = abschnitt;
            this.fehler = fehler;
        }
    }

    /**
     * Änderung anwenden. Eingabe (alles optional): {@code stt}, {@code tts}, {@code freigabe} (Liste, ersetzt),
     * {@code schluessel} ({anbieter: klartext}, leer = unverändert; gespeichert verschlüsselt unter {@link #feldSchluessel}), {@code schluesselLoeschen} (Liste),
     * {@code openaiEu}, Modelle und Stimmen.
     */
    public static Ergebnis speichern(JSONObject alt, JSONObject ein,
                                     UnaryOperator<String> verschluessler, UnaryOperator<String> entschluessler) {
        try {
            JSONObject a = alt == null ? new JSONObject() : new JSONObject(alt.toString());
            JSONObject in = ein == null ? new JSONObject() : ein;

            Set<String> freigabe = new LinkedHashSet<>();
            JSONArray fAlt = a.optJSONArray("freigabe");
            if (fAlt != null) for (int i = 0; i < fAlt.length(); i++) freigabe.add(fAlt.optString(i));
            if (in.has("freigabe")) {
                JSONArray f = in.optJSONArray("freigabe");
                if (f == null) return new Ergebnis(null, "freigabe");
                freigabe.clear();
                for (int i = 0; i < f.length(); i++) {
                    if (!ANBIETER.contains(f.optString(i))) return new Ergebnis(null, "anbieter");
                    freigabe.add(f.optString(i));
                }
            }
            freigabe.retainAll(ANBIETER);

            String stt = in.has("stt") ? in.optString("stt") : a.optString("stt", AUS);
            String tts = in.has("tts") ? in.optString("tts") : a.optString("tts", AUS);
            if (!AUS.equals(stt) && !ANBIETER.contains(stt)) return new Ergebnis(null, "anbieter");
            if (!AUS.equals(tts) && !ANBIETER.contains(tts)) return new Ergebnis(null, "anbieter");
            // Ohne Freigabe des Datenstandorts kein Anbieter; zurückgenommene Freigabe schaltet ab.
            if (in.has("stt") && !AUS.equals(stt) && !freigabe.contains(stt)) return new Ergebnis(null, "freigabe_fehlt");
            if (in.has("tts") && !AUS.equals(tts) && !freigabe.contains(tts)) return new Ergebnis(null, "freigabe_fehlt");
            if (!freigabe.contains(stt)) stt = AUS;
            if (!freigabe.contains(tts)) tts = AUS;

            Map<String, String> ks = new LinkedHashMap<>();
            for (String an : ANBIETER) ks.put(an, a.optString(feldSchluessel(an), ""));
            JSONArray loeschen = in.optJSONArray("schluesselLoeschen");
            if (loeschen != null) for (int i = 0; i < loeschen.length(); i++) if (ks.containsKey(loeschen.optString(i))) ks.put(loeschen.optString(i), "");
            JSONObject neu = in.optJSONObject("schluessel");
            if (neu != null) {
                for (String an : ANBIETER) {
                    String klar = neu.optString(an, "").trim();
                    if (klar.isEmpty()) continue;
                    if (klar.length() > MAX_SCHLUESSEL || klar.contains("\n") || klar.contains("\r")) {
                        return new Ergebnis(null, "schluessel");
                    }
                    String enc = verschluessler.apply(klar);
                    // Nur speichern, wenn wirklich verschlüsselt und wieder lesbar (wie GenAiConfig).
                    if (enc == null || enc.equals(klar) || !klar.equals(entschluessler.apply(enc))) {
                        return new Ergebnis(null, "schluessel_schutz");
                    }
                    ks.put(an, enc);
                }
            }

            JSONObject s = new JSONObject();
            s.put("stt", stt).put("tts", tts).put("freigabe", new JSONArray(freigabe));
            // Immer schreiben, auch leer: updateSection führt zusammen und würde ein weggelassenes Feld behalten.
            for (Map.Entry<String, String> e : ks.entrySet()) s.put(feldSchluessel(e.getKey()), e.getValue());
            s.put("openaiEu", in.has("openaiEu") ? in.optBoolean("openaiEu") : a.optBoolean("openaiEu", false));
            s.put("minimaxVonFragPanoptes", in.has("minimaxVonFragPanoptes") ? in.optBoolean("minimaxVonFragPanoptes")
                    : a.optBoolean("minimaxVonFragPanoptes", true));
            for (String feld : new String[] {"openaiSttModell", "openaiTtsModell", "openaiStimme", "minimaxTtsModell", "minimaxStimme"}) {
                String w = in.has(feld) ? in.optString(feld) : a.optString(feld, "");
                if (w.isEmpty()) continue;
                if (!NAME.matcher(w).matches()) return new Ergebnis(null, "name");
                s.put(feld, w);
            }
            return new Ergebnis(s, null);
        } catch (Exception e) {
            return new Ergebnis(null, "eingabe");
        }
    }
}
