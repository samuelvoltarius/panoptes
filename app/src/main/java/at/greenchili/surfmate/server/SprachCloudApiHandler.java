package at.greenchili.surfmate.server;

import at.greenchili.surfmate.sprache.SprachBefehle;
import at.greenchili.surfmate.sprache.cloud.Echtzeit;
import at.greenchili.surfmate.sprache.cloud.ModellListe;
import at.greenchili.surfmate.sprache.cloud.Netz;
import at.greenchili.surfmate.sprache.cloud.SprachCloudConfig;
import at.greenchili.surfmate.sprache.cloud.SprachCloudFehler;
import at.greenchili.surfmate.sprache.cloud.SttAnbieter;
import at.greenchili.surfmate.sprache.cloud.Ton;
import at.greenchili.surfmate.sprache.cloud.TtsAnbieter;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.Base64;
import java.util.Deque;
import java.util.function.UnaryOperator;

/**
 * 0.1.43.x Cloud-Stufe der Sprachbefehle (BYOK). Erreichbar nur über {@link SprachApiHandler#handle}, also nur für die
 * Panoptes-App direkt am Auto ({@link SprachAufrufer}); Kopplungen, Handy-Web, Telegram, HA, MQTT und Regeln kommen
 * nicht an diese Pfade.
 *
 * <ul>
 *   <li>{@code GET/POST /api/sprache/v1/cloud}: Einstellungen lesen bzw. ändern ({@link SprachCloudConfig}). Schlüssel
 *       werden nur verschlüsselt gespeichert und nie zurückgegeben.</li>
 *   <li>{@code POST /api/sprache/v1/hoeren {pcm, rate, sprache}}: Ton (Base64, 16 kHz, höchstens
 *       {@value #MAX_HOEREN_MS} ms) an den freigegebenen Erkennungs-Anbieter, Antwort {@code {ok, text}}.</li>
 *   <li>{@code POST /api/sprache/v1/sprechen {text, sprache}}: Text (höchstens {@value #MAX_TEXT} Zeichen) an den
 *       freigegebenen Sprach-Anbieter, Antwort {@code {ok, rate, pcm}}.</li>
 * </ul>
 * Beides nur mit Schalter {@value SprachBefehle#SCHALTER} und Freigabe des Datenstandorts; Ratenbremse gegen Kosten.
 * Ins Befehls-Log kommt nur Kennwort und Ergebnis, nie Ton, Text oder Schlüssel.
 */
public final class SprachCloudApiHandler {

    static final String CLOUD_PFAD = "/api/sprache/v1/cloud";
    static final String HOEREN_PFAD = "/api/sprache/v1/hoeren";
    static final String SPRECHEN_PFAD = "/api/sprache/v1/sprechen";
    /** Modell-/Stimmenliste beim Anbieter abfragen (POST {anbieter, zweck}); Schlüssel bleibt im Kern. */
    static final String MODELLE_PFAD = "/api/sprache/v1/modelle";
    static final long MODELLE_CACHE_MS = 10 * 60_000L;
    private static final java.util.Map<String, Object[]> MODELLE_CACHE = new java.util.HashMap<>();
    private static final java.util.regex.Pattern NAME = java.util.regex.Pattern.compile("[A-Za-z0-9._:-]{1,80}");

    static final int RATE = 16_000;
    static final int MAX_HOEREN_MS = 10_000;
    static final int MAX_PCM = RATE * 2 * MAX_HOEREN_MS / 1000;
    static final int MAX_TEXT = 500;
    /** Ratenbremse je Richtung: so viele Aufrufe je Stunde. */
    static final int MAX_JE_STUNDE = 120;

    /** Konfig, Schlüsselschutz und Netz (im Test nachgebaut). */
    interface Kern {
        boolean schalterAn();
        JSONObject abschnitt();
        boolean schreiben(JSONObject abschnitt);
        UnaryOperator<String> verschluessler();
        UnaryOperator<String> entschluessler();
        Netz netz();
        Echtzeit echtzeit();
        /** Monatszähler schreiben (Abschnitt {@code spracheCloud}, Feld {@code zaehler}). */
        void zaehlerSchreiben(JSONObject zaehler);
        /** Schalter {@code sprache.weckwort} lesen bzw. setzen (setzen nur, wenn Sprachbefehle an sind). */
        boolean weckwortAn();
        boolean weckwortSetzen(boolean an);
        /** MiniMax-Schlüssel von „Frag Panoptes“ (entschlüsselt, nur im Speicher) oder null. */
        String fragPanoptesMinimaxSchluessel();
        /** „Frag Panoptes“: {anbieter, basis, schluessel, modell, an}; der Schlüssel verlässt den Kern nie. */
        String[] fragPanoptes();
        /** Modell von „Frag Panoptes“ setzen. */
        boolean fragPanoptesModellSetzen(String modell);
    }

    static volatile Kern kern = new Echt();
    private static final Bremse HOEREN = new Bremse(), SPRECHEN = new Bremse();

    private SprachCloudApiHandler() {}

    static boolean istPfad(String p) {
        return CLOUD_PFAD.equals(p) || HOEREN_PFAD.equals(p) || SPRECHEN_PFAD.equals(p) || MODELLE_PFAD.equals(p);
    }

    static boolean methodeErlaubt(String p, String method) {
        if (MODELLE_PFAD.equals(p)) return "POST".equals(method);
        if (CLOUD_PFAD.equals(p)) return "GET".equals(method) || "POST".equals(method);
        return "POST".equals(method);
    }

    /** Antwort {@code {status, json}}; Aufrufer-Prüfung macht {@link SprachApiHandler#handle}. */
    static Object[] ausfuehren(String p, String method, String body, long jetzt) throws Exception {
        Kern k = kern;
        JSONObject in = lesen(body);
        if (CLOUD_PFAD.equals(p)) {
            if ("GET".equals(method)) return ok(stand(k, cfg(k).oeffentlich(), jetzt));
            if (in.has("weckwort")) {
                // Weckwort-Schalter (wie in den Einstellungen): nur mit eingeschalteten Sprachbefehlen
                boolean an = in.optBoolean("weckwort", false);
                if (an && !k.schalterAn()) return new Object[]{409, fehler("schalter_aus")};
                if (!k.weckwortSetzen(an)) return new Object[]{500, fehler("speichern")};
                BefehlsLog.ereignis("sprache.weckwort", an ? "an" : "aus", null, null);
                in.remove("weckwort");
                if (in.length() == 0) return ok(stand(k, cfg(k).oeffentlich(), jetzt));
            }
            if (in.has("fragPanoptesModell")) {
                // Modell für „Verstehen“ (Frag Panoptes) aus der Liste angetippt
                String m = in.optString("fragPanoptesModell", "");
                if (!NAME.matcher(m).matches()) return new Object[]{400, fehler("name")};
                if (!k.fragPanoptesModellSetzen(m)) return new Object[]{500, fehler("speichern")};
                BefehlsLog.ereignis("sprache.cloud.modell", "ok", null, null);
                in.remove("fragPanoptesModell");
                if (in.length() == 0) return ok(stand(k, cfg(k).oeffentlich(), jetzt));
            }
            SprachCloudConfig.Ergebnis e = SprachCloudConfig.speichern(k.abschnitt(), in, k.verschluessler(), k.entschluessler());
            if (e.fehler != null) {
                BefehlsLog.ereignis("sprache.cloud.einstellen", "abgelehnt", null, null);
                return new Object[]{400, new JSONObject().put("ok", false).put("grund", e.fehler)};
            }
            if (!k.schreiben(e.abschnitt)) return new Object[]{500, new JSONObject().put("ok", false).put("grund", "speichern")};
            BefehlsLog.ereignis("sprache.cloud.einstellen", "ok", null, null);
            return ok(stand(k, SprachCloudConfig.aus(e.abschnitt, k.entschluessler(), k.fragPanoptesMinimaxSchluessel()).oeffentlich(), jetzt));
        }
        if (MODELLE_PFAD.equals(p)) return modelle(k, in, jetzt);
        if (!k.schalterAn()) return new Object[]{409, fehler("schalter_aus")};
        SprachCloudConfig c = cfg(k);
        String sprache = SprachBefehle.sprache(in.optString("sprache", "de"));
        if (HOEREN_PFAD.equals(p)) {
            SttAnbieter stt = c.sttAnbieter(k.netz(), k.echtzeit());
            if (stt == null) return new Object[]{409, fehler("cloud_aus")};
            if (in.optInt("rate", 0) != RATE) return new Object[]{400, fehler("rate")};
            byte[] pcm;
            try {
                pcm = Base64.getDecoder().decode(in.optString("pcm", ""));
            } catch (IllegalArgumentException e) {
                return new Object[]{400, fehler("pcm")};
            }
            if (pcm.length < 2 || pcm.length > MAX_PCM) return new Object[]{400, fehler("pcm")};
            if (!HOEREN.darf(jetzt)) return new Object[]{429, fehler("bremse")};
            try {
                String text = stt.erkennen(pcm, sprache);
                BefehlsLog.ereignis("sprache.cloud.hoeren", "ok", null, null);
                // Kostenzähler: angefangene Sekunden Ton
                k.zaehlerSchreiben(SprachCloudConfig.zaehlen(k.abschnitt(), monat(jetzt), (pcm.length / 2 + RATE - 1) / RATE, 0));
                return ok(new JSONObject().put("text", text));
            } catch (SprachCloudFehler f) {
                BefehlsLog.ereignis("sprache.cloud.hoeren", f.grund, null, null);
                return new Object[]{502, fehler(f.grund)};
            } finally {
                java.util.Arrays.fill(pcm, (byte) 0);
            }
        }
        // SPRECHEN
        TtsAnbieter tts = c.ttsAnbieter(k.netz(), k.echtzeit());
        if (tts == null) return new Object[]{409, fehler("cloud_aus")};
        String text = in.optString("text", "").trim();
        if (text.isEmpty() || text.length() > MAX_TEXT) return new Object[]{400, fehler("text")};
        if (!SPRECHEN.darf(jetzt)) return new Object[]{429, fehler("bremse")};
        try {
            Ton t = tts.sprechen(text, sprache);
            BefehlsLog.ereignis("sprache.cloud.sprechen", "ok", null, null);
            k.zaehlerSchreiben(SprachCloudConfig.zaehlen(k.abschnitt(), monat(jetzt), 0, text.length()));
            return ok(new JSONObject().put("rate", t.rate).put("pcm", Base64.getEncoder().encodeToString(t.pcm)));
        } catch (SprachCloudFehler f) {
            BefehlsLog.ereignis("sprache.cloud.sprechen", f.grund, null, null);
            return new Object[]{502, fehler(f.grund)};
        }
    }

    /** Kalendermonat (UTC) für den Zähler, z. B. „2026-12“. */
    static String monat(long jetzt) {
        java.util.Calendar c = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"));
        c.setTimeInMillis(jetzt);
        return String.format(java.util.Locale.ROOT, "%04d-%02d", c.get(java.util.Calendar.YEAR), c.get(java.util.Calendar.MONTH) + 1);
    }

    /** Öffentlicher Stand plus Sprachbefehle-/Weckwort-Schalter, Monatszähler und „Verstehen“ (ohne Schlüssel). */
    private static JSONObject stand(Kern k, JSONObject o, long jetzt) throws Exception {
        String[] fp = k.fragPanoptes();
        JSONObject v = new JSONObject();
        if (fp != null) {
            v.put("anbieter", fp[0]).put("modell", fp[3]).put("an", "1".equals(fp[4]))
                    .put("minimax", istMinimax(fp[1]));
        }
        return o.put("befehle", k.schalterAn()).put("weckwort", k.weckwortAn())
                .put("zaehler", SprachCloudConfig.zaehler(k.abschnitt(), monat(jetzt))).put("verstehen", v);
    }

    /** Globaler MiniMax-Host? (Nur dort gilt derselbe Schlüssel für Text- und Sprach-Endpunkte.) */
    static boolean istMinimax(String basis) {
        try {
            String h = java.net.URI.create(basis == null ? "" : basis.trim()).getHost();
            return h != null && h.equalsIgnoreCase("api.minimax.io");
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Modelle (und bei Sprachausgabe Stimmen) eines Anbieters. Abruf nur mit Freigabe des Anbieters (Sprache) bzw. mit
     * eingerichtetem „Frag Panoptes“ (Verstehen); Antwort 10 min zwischengespeichert; Fehler ändern nichts an der Wahl.
     */
    static Object[] modelle(Kern k, JSONObject in, long jetzt) throws Exception {
        String anbieter = in.optString("anbieter", ""), zweck = in.optString("zweck", "");
        if (!java.util.Arrays.asList(ModellListe.STT, ModellListe.TTS, ModellListe.CHAT).contains(zweck)) {
            return new Object[]{400, fehler("zweck")};
        }
        String cacheKey = anbieter + "|" + zweck;
        synchronized (MODELLE_CACHE) {
            Object[] c = MODELLE_CACHE.get(cacheKey);
            if (c != null && jetzt - (Long) c[0] < MODELLE_CACHE_MS) return new Object[]{200, new JSONObject(c[1].toString())};
        }
        Netz n = k.netz();
        JSONObject o = new JSONObject().put("ok", true).put("anbieter", anbieter).put("zweck", zweck);
        try {
            if (ModellListe.CHAT.equals(zweck)) {
                String[] fp = k.fragPanoptes();
                if (fp == null || fp[2] == null || fp[2].isEmpty()) return new Object[]{409, fehler("kein_schluessel")};
                o.put("anbieter", istMinimax(fp[1]) ? SprachCloudConfig.MINIMAX : fp[0]);
                java.util.Map<String, String> kopf = new java.util.LinkedHashMap<>();
                String url;
                if (istMinimax(fp[1])) {
                    url = SprachCloudConfig.MINIMAX_BASIS + "/v1/models";
                    kopf.put("Authorization", "Bearer " + fp[2]);
                } else if ("anthropic".equals(fp[0])) {
                    url = "https://api.anthropic.com/v1/models?limit=100";
                    kopf.put("x-api-key", fp[2]);
                    kopf.put("anthropic-version", "2023-06-01");
                } else if ("openai".equals(fp[0])) {
                    url = SprachCloudConfig.OPENAI_BASIS + "/v1/models";
                    kopf.put("Authorization", "Bearer " + fp[2]);
                } else {
                    return new Object[]{409, fehler("nicht_unterstuetzt")};
                }
                JSONObject roh = holen(n, url, kopf);
                o.put("modelle", "openai".equals(fp[0]) && !istMinimax(fp[1]) ? ModellListe.openai(roh, ModellListe.CHAT)
                        : ModellListe.minimaxChat(roh)).put("quelle", "anbieter");
            } else {
                SprachCloudConfig c = cfg(k);
                if (!SprachCloudConfig.ANBIETER.contains(anbieter)) return new Object[]{400, fehler("anbieter")};
                if (!c.freigabe.contains(anbieter)) return new Object[]{409, fehler("freigabe_fehlt")};
                String schl = c.schluessel(anbieter);
                if (SprachCloudConfig.OPENAI.equals(anbieter)) {
                    if (schl.isEmpty()) return new Object[]{409, fehler("kein_schluessel")};
                    java.util.Map<String, String> kopf = new java.util.LinkedHashMap<>();
                    kopf.put("Authorization", "Bearer " + schl);
                    o.put("modelle", ModellListe.openai(holen(n, c.openaiBasis() + "/v1/models", kopf), zweck)).put("quelle", "anbieter");
                    if (ModellListe.TTS.equals(zweck)) o.put("stimmen", ModellListe.stimmen(ModellListe.OPENAI_STIMMEN));
                } else {
                    // MiniMax nennt Sprachmodelle nicht in /v1/models: gepflegte Liste aus der Doku mit Datum
                    o.put("modelle", ModellListe.liste(ModellListe.TTS.equals(zweck) ? ModellListe.MINIMAX_TTS : ModellListe.MINIMAX_STT))
                            .put("quelle", "liste").put("stand", ModellListe.STAND);
                    if (ModellListe.TTS.equals(zweck) && !schl.isEmpty()) {
                        java.util.Map<String, String> kopf = new java.util.LinkedHashMap<>();
                        kopf.put("Authorization", "Bearer " + schl);
                        kopf.put("Content-Type", "application/json");
                        Netz.Antwort a = n.post(SprachCloudConfig.MINIMAX_BASIS + "/v1/get_voice", kopf,
                                "{\"voice_type\":\"system\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                        if (a.status >= 400) throw new SprachCloudFehler(SprachCloudFehler.ausStatus(a.status));
                        JSONArray st = ModellListe.minimaxStimmen(new JSONObject(a.text()));
                        if (st == null) throw new SprachCloudFehler(SprachCloudFehler.ANBIETER);
                        o.put("stimmen", st);
                    }
                }
            }
        } catch (SprachCloudFehler f) {
            BefehlsLog.ereignis("sprache.cloud.modelle", f.grund, null, null);
            return new Object[]{502, fehler(f.grund)};
        } catch (java.io.IOException e) {
            BefehlsLog.ereignis("sprache.cloud.modelle", "netz", null, null);
            return new Object[]{502, fehler(SprachCloudFehler.NETZ)};
        } catch (org.json.JSONException e) {
            return new Object[]{502, fehler(SprachCloudFehler.ANTWORT)};
        }
        synchronized (MODELLE_CACHE) { MODELLE_CACHE.put(cacheKey, new Object[]{jetzt, o.toString()}); }
        return new Object[]{200, o};
    }

    private static JSONObject holen(Netz n, String url, java.util.Map<String, String> kopf) throws Exception {
        Netz.Antwort a = n.get(url, kopf);
        if (a.status >= 400) throw new SprachCloudFehler(SprachCloudFehler.ausStatus(a.status));
        return new JSONObject(a.text());
    }

    private static SprachCloudConfig cfg(Kern k) {
        return SprachCloudConfig.aus(k.abschnitt(), k.entschluessler(), k.fragPanoptesMinimaxSchluessel());
    }

    private static Object[] ok(JSONObject j) throws Exception {
        return new Object[]{200, j.put("ok", true)};
    }

    private static JSONObject fehler(String grund) throws Exception {
        return new JSONObject().put("ok", false).put("grund", grund);
    }

    private static JSONObject lesen(String body) {
        try {
            return new JSONObject(body == null || body.isEmpty() ? "{}" : body);
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    /** Gleitendes Stundenfenster und mindestens 500 ms Abstand. */
    static final class Bremse {
        private final Deque<Long> zeiten = new ArrayDeque<>();

        synchronized boolean darf(long jetzt) {
            while (!zeiten.isEmpty() && jetzt - zeiten.peekFirst() > 3_600_000L) zeiten.pollFirst();
            if (!zeiten.isEmpty() && jetzt - zeiten.peekLast() < 500L) return false;
            if (zeiten.size() >= MAX_JE_STUNDE) return false;
            zeiten.addLast(jetzt);
            return true;
        }

        synchronized void vergessen() { zeiten.clear(); }
    }

    /** {Erkennung, Stimme}: freigegeben, gewählt und mit Schlüssel? */
    static boolean[] bereit() {
        try {
            SprachCloudConfig c = cfg(kern);
            return new boolean[]{c.sttBereit(), c.ttsBereit()};
        } catch (Throwable t) {
            return new boolean[]{false, false};
        }
    }

    /** Nur für Tests. */
    static void bremsenVergessen() {
        HOEREN.vergessen();
        SPRECHEN.vergessen();
        synchronized (MODELLE_CACHE) { MODELLE_CACHE.clear(); }
    }

    private static final class Echt implements Kern {
        @Override
        public boolean schalterAn() {
            try {
                JSONObject s = at.greenchili.surfmate.config.UnifiedConfigManager.loadConfig().optJSONObject(SprachBefehle.ABSCHNITT);
                return s != null && s.optBoolean("befehle", false);
            } catch (Throwable t) {
                return false;
            }
        }

        @Override
        public JSONObject abschnitt() {
            try {
                JSONObject s = at.greenchili.surfmate.config.UnifiedConfigManager.loadConfig().optJSONObject(SprachCloudConfig.ABSCHNITT);
                return s == null ? new JSONObject() : s;
            } catch (Throwable t) {
                return new JSONObject();
            }
        }

        @Override
        public boolean schreiben(JSONObject abschnitt) {
            return at.greenchili.surfmate.config.UnifiedConfigManager.updateSection(SprachCloudConfig.ABSCHNITT, abschnitt);
        }

        @Override
        public UnaryOperator<String> verschluessler() {
            return at.greenchili.surfmate.byd.cloud.crypto.CredentialCipher::encrypt;
        }

        @Override
        public UnaryOperator<String> entschluessler() {
            return at.greenchili.surfmate.byd.cloud.crypto.CredentialCipher::decrypt;
        }

        @Override
        public Netz netz() {
            return new Netz.Echt();
        }

        @Override
        public Echtzeit echtzeit() {
            return new Echtzeit.Echt();
        }

        @Override
        public void zaehlerSchreiben(JSONObject zaehler) {
            try {
                at.greenchili.surfmate.config.UnifiedConfigManager.updateSection(SprachCloudConfig.ABSCHNITT,
                        new JSONObject().put("zaehler", zaehler));
            } catch (Throwable ignored) {
                // Zähler ist nur Anzeige
            }
        }

        @Override
        public String fragPanoptesMinimaxSchluessel() {
            String[] fp = fragPanoptes();
            return fp != null && istMinimax(fp[1]) && fp[2] != null && !fp[2].isEmpty() ? fp[2] : null;
        }

        @Override
        public String[] fragPanoptes() {
            try {
                at.greenchili.surfmate.genai.GenAiConfig g = at.greenchili.surfmate.genai.GenAiConfig.fromUnifiedConfig();
                // Schlüssel ist hier entschlüsselt (CredentialCipher) und bleibt im Kern: keine Kopie, kein Klartext auf Platte
                return new String[]{g.provider, g.baseUrl, g.apiKey, g.model, g.enabled && g.isConfigured() ? "1" : "0"};
            } catch (Throwable t) {
                return null;
            }
        }

        @Override
        public boolean fragPanoptesModellSetzen(String modell) {
            try {
                return at.greenchili.surfmate.genai.GenAiConfig.save(new JSONObject().put("model", modell)).success;
            } catch (Throwable t) {
                return false;
            }
        }

        @Override
        public boolean weckwortAn() {
            try {
                JSONObject s = at.greenchili.surfmate.config.UnifiedConfigManager.loadConfig().optJSONObject(SprachBefehle.ABSCHNITT);
                return s != null && s.optBoolean("weckwort", false);
            } catch (Throwable t) {
                return false;
            }
        }

        @Override
        public boolean weckwortSetzen(boolean an) {
            try {
                return at.greenchili.surfmate.config.UnifiedConfigManager.updateSection(SprachBefehle.ABSCHNITT,
                        new JSONObject().put("weckwort", an));
            } catch (Throwable t) {
                return false;
            }
        }
    }
}
