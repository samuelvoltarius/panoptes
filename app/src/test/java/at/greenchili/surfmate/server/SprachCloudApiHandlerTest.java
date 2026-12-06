package at.greenchili.surfmate.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.sprache.cloud.Echtzeit;
import at.greenchili.surfmate.sprache.cloud.Netz;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.function.UnaryOperator;

/**
 * Kern-Route der Cloud-Stufe: hinter derselben Tür wie die Sprachbefehle (nur App direkt am Auto), nur mit Schalter
 * und freigegebenem Anbieter, Grenzen für Ton und Text, Ratenbremse, Schlüssel nie in einer Antwort.
 */
public class SprachCloudApiHandlerTest {

    static final UnaryOperator<String> VER = s -> s == null || s.isEmpty() ? s : "enc:" + new StringBuilder(s).reverse();
    static final UnaryOperator<String> ENT = s -> s != null && s.startsWith("enc:") ? new StringBuilder(s.substring(4)).reverse().toString() : s;

    private boolean schalter = true;
    private JSONObject abschnitt = new JSONObject();
    private final List<String> netzUrls = new ArrayList<>();
    private Netz.Antwort netzAntwort = new Netz.Antwort(200, "{\"text\":\"klima an\"}".getBytes(StandardCharsets.UTF_8));
    private SprachCloudApiHandler.Kern vorher;
    private boolean weckwort = false;
    /** „Frag Panoptes“: {anbieter, basis, schluessel, modell, an}. */
    private String[] fragPanoptes = null;
    private String gesetztesModell = null;
    private final List<String> getUrls = new ArrayList<>();
    private final List<java.util.Map<String, String>> getKoepfe = new ArrayList<>();
    private Netz.Antwort getAntwort = new Netz.Antwort(200, "{\"data\":[]}".getBytes(StandardCharsets.UTF_8));
    private final List<String> echtzeitUrls = new ArrayList<>();
    /** Realtime-Ton als Base64 (1,2,3,4). */
    private Echtzeit echtzeit = (u, k, s, ende, ms) -> {
        echtzeitUrls.add(u);
        List<JSONObject> e = new ArrayList<>();
        try {
            e.add(new JSONObject().put("type", "response.output_audio.delta").put("delta", "AQIDBA=="));
            e.add(new JSONObject().put("type", "response.done"));
        } catch (Exception x) { throw new AssertionError(x); }
        return e;
    };

    @Before
    public void auf() {
        vorher = SprachCloudApiHandler.kern;
        SprachCloudApiHandler.bremsenVergessen();
        SprachCloudApiHandler.kern = new SprachCloudApiHandler.Kern() {
            @Override public boolean schalterAn() { return schalter; }
            @Override public JSONObject abschnitt() { return abschnitt; }
            @Override public boolean schreiben(JSONObject a) { abschnitt = a; return true; }
            @Override public UnaryOperator<String> verschluessler() { return VER; }
            @Override public UnaryOperator<String> entschluessler() { return ENT; }
            @Override public Netz netz() {
                return new Netz() {
                    @Override public Antwort post(String u, java.util.Map<String, String> k, byte[] r) { netzUrls.add(u); return netzAntwort; }
                    @Override public Antwort get(String u, java.util.Map<String, String> k) { getUrls.add(u); getKoepfe.add(k); return getAntwort; }
                };
            }
            @Override public String fragPanoptesMinimaxSchluessel() {
                return fragPanoptes != null && SprachCloudApiHandler.istMinimax(fragPanoptes[1]) ? fragPanoptes[2] : null;
            }
            @Override public String[] fragPanoptes() { return fragPanoptes; }
            @Override public boolean fragPanoptesModellSetzen(String m) { gesetztesModell = m; return true; }
            @Override public Echtzeit echtzeit() { return echtzeit; }
            @Override public void zaehlerSchreiben(JSONObject z) {
                try { abschnitt = new JSONObject(abschnitt.toString()).put("zaehler", z); } catch (Exception x) { throw new AssertionError(x); }
            }
            @Override public boolean weckwortAn() { return weckwort; }
            @Override public boolean weckwortSetzen(boolean an) { weckwort = an; return true; }
        };
    }

    @After
    public void ab() {
        SprachCloudApiHandler.kern = vorher;
        SprachCloudApiHandler.bremsenVergessen();
    }

    private static Object[] rufe(String pfad, String methode, String body, long jetzt) throws Exception {
        return SprachCloudApiHandler.ausfuehren(pfad, methode, body, jetzt);
    }

    private static JSONObject j(Object[] r) { return (JSONObject) r[1]; }

    private void einrichten() throws Exception {
        Object[] r = rufe(SprachCloudApiHandler.CLOUD_PFAD, "POST", "{\"stt\":\"openai\",\"tts\":\"openai\","
                + "\"freigabe\":[\"openai\"],\"schluessel\":{\"openai\":\"sk-geheim-9\"}}", 0);
        assertEquals(200, r[0]);
        assertFalse(j(r).toString().contains("sk-geheim-9"));
    }

    private static String pcm(int bytes) {
        return Base64.getEncoder().encodeToString(new byte[bytes]);
    }

    @Test
    public void abWerkGehtNichtsInsNetz() throws Exception {
        Object[] r = rufe(SprachCloudApiHandler.HOEREN_PFAD, "POST", "{\"rate\":16000,\"pcm\":\"" + pcm(320) + "\"}", 0);
        assertEquals(409, r[0]);
        assertEquals("cloud_aus", j(r).getString("grund"));
        r = rufe(SprachCloudApiHandler.SPRECHEN_PFAD, "POST", "{\"text\":\"Hallo\"}", 0);
        assertEquals(409, r[0]);
        assertTrue(netzUrls.isEmpty());
    }

    @Test
    public void ohneSchalterNichts() throws Exception {
        einrichten();
        schalter = false;
        Object[] r = rufe(SprachCloudApiHandler.HOEREN_PFAD, "POST", "{\"rate\":16000,\"pcm\":\"" + pcm(320) + "\"}", 0);
        assertEquals(409, r[0]);
        assertEquals("schalter_aus", j(r).getString("grund"));
        assertTrue(netzUrls.isEmpty());
    }

    @Test
    public void hoerenMitGrenzen() throws Exception {
        einrichten();
        assertEquals(400, rufe(SprachCloudApiHandler.HOEREN_PFAD, "POST", "{\"rate\":44100,\"pcm\":\"" + pcm(320) + "\"}", 0)[0]);
        assertEquals(400, rufe(SprachCloudApiHandler.HOEREN_PFAD, "POST", "{\"rate\":16000,\"pcm\":\"%%%\"}", 0)[0]);
        assertEquals(400, rufe(SprachCloudApiHandler.HOEREN_PFAD, "POST",
                "{\"rate\":16000,\"pcm\":\"" + pcm(SprachCloudApiHandler.MAX_PCM + 2) + "\"}", 0)[0]);
        assertTrue(netzUrls.isEmpty());
        Object[] r = rufe(SprachCloudApiHandler.HOEREN_PFAD, "POST", "{\"rate\":16000,\"sprache\":\"de\",\"pcm\":\"" + pcm(320) + "\"}", 0);
        assertEquals(200, r[0]);
        assertEquals("klima an", j(r).getString("text"));
        assertEquals(1, netzUrls.size());
    }

    @Test
    public void sprechenGibtPcmZurueck() throws Exception {
        einrichten();
        // Standard ist das Realtime-Modell (gpt-realtime-2.1-mini): Ton kommt über die Echtzeit-Sitzung
        assertTrue(netzUrls.isEmpty());
        assertEquals(400, rufe(SprachCloudApiHandler.SPRECHEN_PFAD, "POST", "{\"text\":\"\"}", 0)[0]);
        StringBuilder lang = new StringBuilder();
        for (int i = 0; i <= SprachCloudApiHandler.MAX_TEXT; i++) lang.append('a');
        assertEquals(400, rufe(SprachCloudApiHandler.SPRECHEN_PFAD, "POST", new JSONObject().put("text", lang).toString(), 0)[0]);
        Object[] r = rufe(SprachCloudApiHandler.SPRECHEN_PFAD, "POST", "{\"text\":\"Klima ist an\"}", 0);
        assertEquals(200, r[0]);
        assertEquals(24_000, j(r).getInt("rate"));
        assertEquals("AQIDBA==", j(r).getString("pcm"));
        assertEquals(1, echtzeitUrls.size());
        assertTrue(echtzeitUrls.get(0).startsWith("wss://api.openai.com/v1/realtime?model=gpt-realtime-2.1-mini"));
        assertTrue(netzUrls.isEmpty());
    }

    @Test
    public void kostenzaehlerJeMonat() throws Exception {
        einrichten();
        long dez = 1_797_000_000_000L;   // 11.12.2026 (UTC)
        assertEquals("2026-12", SprachCloudApiHandler.monat(dez));
        rufe(SprachCloudApiHandler.SPRECHEN_PFAD, "POST", "{\"text\":\"Klima ist an\"}", dez);
        rufe(SprachCloudApiHandler.HOEREN_PFAD, "POST", "{\"rate\":16000,\"pcm\":\"" + pcm(16_000 * 2 * 3 + 2) + "\"}", dez + 1000);
        JSONObject z = j(rufe(SprachCloudApiHandler.CLOUD_PFAD, "GET", null, dez + 2000)).getJSONObject("zaehler");
        assertEquals("2026-12", z.getString("monat"));
        assertEquals(12, z.getLong("ttsZeichen"));
        assertEquals("angefangene Sekunden", 4, z.getLong("sttSekunden"));
        // Neuer Monat beginnt bei 0
        JSONObject jan = j(rufe(SprachCloudApiHandler.CLOUD_PFAD, "GET", null, dez + 40L * 24 * 3600_000)).getJSONObject("zaehler");
        assertEquals(0, jan.getLong("ttsZeichen"));
    }

    @Test
    public void weckwortNurMitSprachbefehlen() throws Exception {
        schalter = false;
        Object[] r = rufe(SprachCloudApiHandler.CLOUD_PFAD, "POST", "{\"weckwort\":true}", 0);
        assertEquals(409, r[0]);
        assertFalse(weckwort);
        schalter = true;
        r = rufe(SprachCloudApiHandler.CLOUD_PFAD, "POST", "{\"weckwort\":true}", 0);
        assertEquals(200, r[0]);
        assertTrue(weckwort);
        assertTrue(j(r).getBoolean("weckwort"));
        // Ausschalten geht immer
        schalter = false;
        assertEquals(200, rufe(SprachCloudApiHandler.CLOUD_PFAD, "POST", "{\"weckwort\":false}", 0)[0]);
        assertFalse(weckwort);
    }

    @Test
    public void anbieterFehlerOhneInhalt() throws Exception {
        einrichten();
        rufe(SprachCloudApiHandler.CLOUD_PFAD, "POST", "{\"openaiTtsModell\":\"gpt-4o-mini-tts\"}", 0);
        netzAntwort = new Netz.Antwort(401, "{\"error\":\"bad key sk-geheim-9\"}".getBytes(StandardCharsets.UTF_8));
        Object[] r = rufe(SprachCloudApiHandler.SPRECHEN_PFAD, "POST", "{\"text\":\"Hallo\"}", 0);
        assertEquals(502, r[0]);
        assertEquals("anbieter_schluessel", j(r).getString("grund"));
        assertFalse(j(r).toString().contains("sk-geheim"));
    }

    @Test
    public void bremseGegenKosten() throws Exception {
        einrichten();
        long t = 1_000_000L;
        assertEquals(200, rufe(SprachCloudApiHandler.SPRECHEN_PFAD, "POST", "{\"text\":\"a\"}", t)[0]);
        assertEquals(429, rufe(SprachCloudApiHandler.SPRECHEN_PFAD, "POST", "{\"text\":\"a\"}", t + 100)[0]);
        int ok = 1;
        for (int i = 1; i < SprachCloudApiHandler.MAX_JE_STUNDE + 10; i++) {
            if ((Integer) rufe(SprachCloudApiHandler.SPRECHEN_PFAD, "POST", "{\"text\":\"a\"}", t + i * 1000L)[0] == 200) ok++;
        }
        assertEquals(SprachCloudApiHandler.MAX_JE_STUNDE, ok);
    }

    @Test
    public void lesenZeigtNieDenSchluessel() throws Exception {
        einrichten();
        Object[] r = rufe(SprachCloudApiHandler.CLOUD_PFAD, "GET", null, 0);
        assertEquals(200, r[0]);
        String s = j(r).toString();
        assertFalse(s.contains("sk-geheim-9"));
        assertFalse(s.contains("enc:"));
        assertTrue(j(r).getBoolean("sttBereit"));
        assertTrue(abschnitt.getString("openaiApiKey").startsWith("enc:"));
    }

    @Test
    public void minimaxSchluesselVonFragPanoptesMitbenutzen() throws Exception {
        fragPanoptes = new String[]{"anthropic", "https://api.minimax.io/anthropic", "sk-fp-geheim", "MiniMax-M3", "1"};
        // Ohne eigenen Schlüssel, nur mit Freigabe: bereit
        Object[] r = rufe(SprachCloudApiHandler.CLOUD_PFAD, "POST", "{\"tts\":\"minimax\",\"stt\":\"minimax\",\"freigabe\":[\"minimax\"]}", 0);
        assertEquals(200, r[0]);
        assertTrue(j(r).getBoolean("ttsBereit"));
        assertTrue(j(r).getBoolean("fragPanoptesMinimax"));
        assertFalse("kein eigener", j(r).getBoolean("minimaxEigenerSchluessel"));
        assertFalse("nie in der Antwort", j(r).toString().contains("sk-fp-geheim"));
        assertFalse("keine Kopie in der Konfig", abschnitt.toString().contains("sk-fp-geheim"));
        assertEquals("", abschnitt.optString("minimaxApiKey", ""));
        // Ohne Freigabe nichts, auch mit Schlüssel
        r = rufe(SprachCloudApiHandler.CLOUD_PFAD, "POST", "{\"freigabe\":[]}", 0);
        assertFalse(j(r).getBoolean("ttsBereit"));
        // Mitbenutzung aus und kein eigener Schlüssel: nicht bereit
        rufe(SprachCloudApiHandler.CLOUD_PFAD, "POST", "{\"tts\":\"minimax\",\"freigabe\":[\"minimax\"],\"minimaxVonFragPanoptes\":false}", 0);
        assertFalse(j(rufe(SprachCloudApiHandler.CLOUD_PFAD, "GET", null, 0)).getBoolean("ttsBereit"));
        // Anderer Host (nicht api.minimax.io): nie mitbenutzen
        assertFalse(SprachCloudApiHandler.istMinimax("https://api.anthropic.com"));
        assertFalse(SprachCloudApiHandler.istMinimax("https://api.minimax.io.boese.example"));
        assertTrue(SprachCloudApiHandler.istMinimax("https://api.minimax.io/anthropic"));
    }

    @Test
    public void verstehenZeigtAnbieterOhneSchluessel() throws Exception {
        fragPanoptes = new String[]{"anthropic", "https://api.minimax.io/anthropic", "sk-fp-geheim", "MiniMax-M3", "1"};
        JSONObject v = j(rufe(SprachCloudApiHandler.CLOUD_PFAD, "GET", null, 0)).getJSONObject("verstehen");
        assertEquals("MiniMax-M3", v.getString("modell"));
        assertTrue(v.getBoolean("minimax"));
        assertFalse(v.toString().contains("sk-fp"));
        assertEquals(200, rufe(SprachCloudApiHandler.CLOUD_PFAD, "POST", "{\"fragPanoptesModell\":\"MiniMax-M3.1-Flash\"}", 0)[0]);
        assertEquals("MiniMax-M3.1-Flash", gesetztesModell);
        assertEquals(400, rufe(SprachCloudApiHandler.CLOUD_PFAD, "POST", "{\"fragPanoptesModell\":\"x y/../z\"}", 0)[0]);
    }

    @Test
    public void modelleOpenAiMitAbschaltungUndZwischenspeicher() throws Exception {
        einrichten();
        getAntwort = new Netz.Antwort(200, ("{\"object\":\"list\",\"data\":[{\"id\":\"gpt-4o-mini-tts\",\"shutdown_date\":null},"
                + "{\"id\":\"gpt-realtime-2.1-mini\"},{\"id\":\"tts-1\"},{\"id\":\"gpt-transcribe\"},{\"id\":\"gpt-4.1\"},"
                + "{\"id\":\"text-embedding-3-small\"}]}").getBytes(StandardCharsets.UTF_8));
        Object[] r = rufe(SprachCloudApiHandler.MODELLE_PFAD, "POST", "{\"anbieter\":\"openai\",\"zweck\":\"tts\"}", 0);
        assertEquals(200, r[0]);
        org.json.JSONArray m = j(r).getJSONArray("modelle");
        assertEquals(3, m.length());
        assertEquals("ohne Abschaltung zuerst", "gpt-realtime-2.1-mini", m.getJSONObject(0).getString("id"));
        assertEquals("2027-01-06", m.getJSONObject(1).getString("abschaltung"));
        assertTrue(j(r).getJSONArray("stimmen").toString().contains("marin"));
        assertEquals("https://api.openai.com/v1/models", getUrls.get(0));
        assertEquals("Bearer sk-geheim-9", getKoepfe.get(0).get("Authorization"));
        assertFalse("Schlüssel nie an die Seite", j(r).toString().contains("sk-geheim"));
        // zweiter Abruf aus dem Zwischenspeicher
        rufe(SprachCloudApiHandler.MODELLE_PFAD, "POST", "{\"anbieter\":\"openai\",\"zweck\":\"tts\"}", 60_000);
        assertEquals(1, getUrls.size());
        // Fehler: Meldung, nichts geändert
        SprachCloudApiHandler.bremsenVergessen();
        getAntwort = new Netz.Antwort(401, "{}".getBytes(StandardCharsets.UTF_8));
        r = rufe(SprachCloudApiHandler.MODELLE_PFAD, "POST", "{\"anbieter\":\"openai\",\"zweck\":\"stt\"}", 0);
        assertEquals(502, r[0]);
        assertEquals("anbieter_schluessel", j(r).getString("grund"));
        assertEquals("gpt-transcribe", j(rufe(SprachCloudApiHandler.CLOUD_PFAD, "GET", null, 0)).getString("openaiSttModell"));
    }

    @Test
    public void modelleNurMitFreigabeUndMinimaxAusListe() throws Exception {
        assertEquals("freigabe_fehlt", j(rufe(SprachCloudApiHandler.MODELLE_PFAD, "POST", "{\"anbieter\":\"minimax\",\"zweck\":\"tts\"}", 0)).getString("grund"));
        assertTrue(getUrls.isEmpty() && netzUrls.isEmpty());
        fragPanoptes = new String[]{"anthropic", "https://api.minimax.io/anthropic", "sk-fp-geheim", "MiniMax-M3", "1"};
        rufe(SprachCloudApiHandler.CLOUD_PFAD, "POST", "{\"freigabe\":[\"minimax\"]}", 0);
        netzAntwort = new Netz.Antwort(200, ("{\"system_voice\":[{\"voice_id\":\"English_Graceful\",\"voice_name\":\"Graceful\"},"
                + "{\"voice_id\":\"German_FriendlyMan\",\"voice_name\":\"Friendly Man\"}],\"base_resp\":{\"status_code\":0}}")
                .getBytes(StandardCharsets.UTF_8));
        JSONObject o = j(rufe(SprachCloudApiHandler.MODELLE_PFAD, "POST", "{\"anbieter\":\"minimax\",\"zweck\":\"tts\"}", 0));
        assertEquals("liste", o.getString("quelle"));
        assertEquals("2026-12-06", o.getString("stand"));
        assertEquals("speech-2.8-hd", o.getJSONArray("modelle").getJSONObject(0).getString("id"));
        assertEquals("deutsch zuerst", "German_FriendlyMan", o.getJSONArray("stimmen").getJSONObject(0).getString("id"));
        assertEquals("https://api.minimax.io/v1/get_voice", netzUrls.get(0));
        assertEquals("asr-1.0", j(rufe(SprachCloudApiHandler.MODELLE_PFAD, "POST", "{\"anbieter\":\"minimax\",\"zweck\":\"stt\"}", 0))
                .getJSONArray("modelle").getJSONObject(0).getString("id"));
        // Verstehen: MiniMax-Textmodelle mit dem Frag-Panoptes-Schlüssel (Bearer an api.minimax.io)
        getAntwort = new Netz.Antwort(200, "{\"data\":[{\"id\":\"MiniMax-M3\"},{\"id\":\"MiniMax-M3.1-Flash\"}]}".getBytes(StandardCharsets.UTF_8));
        o = j(rufe(SprachCloudApiHandler.MODELLE_PFAD, "POST", "{\"zweck\":\"chat\"}", 0));
        assertEquals("minimax", o.getString("anbieter"));
        assertEquals(2, o.getJSONArray("modelle").length());
        assertEquals("https://api.minimax.io/v1/models", getUrls.get(0));
        assertEquals("Bearer sk-fp-geheim", getKoepfe.get(0).get("Authorization"));
        assertFalse(o.toString().contains("sk-fp"));
        assertEquals(400, rufe(SprachCloudApiHandler.MODELLE_PFAD, "POST", "{\"zweck\":\"alles\"}", 0)[0]);
    }

    @Test
    public void einstellungsKarteZeigtSchluesselNie() throws Exception {
        String js = new String(Files.readAllBytes(Paths.get("src/main/assets/web/shared/sprache-cloud.js")), StandardCharsets.UTF_8);
        String html = new String(Files.readAllBytes(Paths.get("src/main/assets/web/local/system.html")), StandardCharsets.UTF_8);
        assertTrue(html.contains("id=\"spracheCloud\""));
        assertTrue(html.contains("../shared/sprache-cloud.js"));
        assertTrue("Schlüsselfeld verdeckt", js.contains("'password'"));
        assertTrue("Feld leer, ohne den gespeicherten Schlüssel", js.contains("textFeld('', t('spracheCloud.schluessel_platz'"));
        assertTrue("Klartext nach dem Senden weg", js.contains("teile[ANBIETER[i]].schl.value = '';"));
        assertTrue("MiniMax-Hinweis", js.contains("Server außerhalb der EU."));
        assertFalse("nie localStorage für Schlüssel", js.contains("localStorage"));
    }

    @Test
    public void nurHinterDerAufruferPruefung() throws Exception {
        String h = new String(Files.readAllBytes(Paths.get("src/main/java/at/greenchili/surfmate/server/SprachApiHandler.java")),
                StandardCharsets.UTF_8);
        int pruefung = h.indexOf("String wer = AuthMiddleware.isDirektAmAuto() ? SprachAufrufer.pruefe() : SprachAufrufer.NICHT_LOKAL;");
        int cloud = h.indexOf("SprachCloudApiHandler.ausfuehren(");
        assertTrue(pruefung > 0);
        assertTrue("Cloud-Pfade erst nach der Aufrufer-Prüfung", cloud > pruefung);
        assertTrue(SprachCloudApiHandler.istPfad("/api/sprache/v1/cloud"));
        assertFalse(SprachCloudApiHandler.methodeErlaubt("/api/sprache/v1/hoeren", "GET"));
    }
}
