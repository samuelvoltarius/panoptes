package at.greenchili.surfmate.sprache.cloud;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.config.Geheimnisse;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.function.UnaryOperator;

/**
 * Cloud-Stufe der Sprache (BYOK): ab Werk aus, Anbieter nur nach Freigabe des Datenstandorts, Schlüssel nur
 * verschlüsselt und nie nach außen, feste Adressen, kein eingebauter Schlüssel.
 */
public class SprachCloudConfigTest {

    /** Attrappe für CredentialCipher: „enc:“ + umgedrehter Text. */
    static final UnaryOperator<String> VER = s -> s == null || s.isEmpty() ? s : "enc:" + new StringBuilder(s).reverse();
    static final UnaryOperator<String> ENT = s -> s != null && s.startsWith("enc:") ? new StringBuilder(s.substring(4)).reverse().toString() : s;

    private static JSONObject j(String s) throws Exception { return new JSONObject(s); }

    private static JSONObject speichern(JSONObject alt, String ein) throws Exception {
        SprachCloudConfig.Ergebnis e = SprachCloudConfig.speichern(alt, j(ein), VER, ENT);
        assertNull("Fehler: " + e.fehler, e.fehler);
        return e.abschnitt;
    }

    @Test
    public void abWerkAusUndOhneEingebautenSchluessel() {
        SprachCloudConfig c = SprachCloudConfig.aus(null, ENT);
        assertEquals(SprachCloudConfig.AUS, c.stt);
        assertEquals(SprachCloudConfig.AUS, c.tts);
        assertTrue(c.freigabe.isEmpty());
        assertFalse(c.sttBereit());
        assertFalse(c.ttsBereit());
        assertNull(c.sttAnbieter((u, k, r) -> { throw new AssertionError("kein Netz ab Werk"); }));
        assertNull(c.ttsAnbieter((u, k, r) -> { throw new AssertionError("kein Netz ab Werk"); }));
        for (String a : SprachCloudConfig.ANBIETER) assertTrue(c.schluessel.get(a).isEmpty());
    }

    @Test
    public void anbieterNurMitFreigabeDesDatenstandorts() throws Exception {
        SprachCloudConfig.Ergebnis e = SprachCloudConfig.speichern(null, j("{\"tts\":\"minimax\"}"), VER, ENT);
        assertEquals("freigabe_fehlt", e.fehler);
        JSONObject s = speichern(null, "{\"tts\":\"minimax\",\"freigabe\":[\"minimax\"],\"schluessel\":{\"minimax\":\"sk-test-1\"}}");
        SprachCloudConfig c = SprachCloudConfig.aus(s, ENT);
        assertTrue(c.ttsBereit());
        assertFalse(c.sttBereit());
        // Freigabe zurücknehmen schaltet den Anbieter ab, auch wenn der Schlüssel bleibt.
        JSONObject s2 = speichern(s, "{\"freigabe\":[]}");
        SprachCloudConfig c2 = SprachCloudConfig.aus(s2, ENT);
        assertEquals(SprachCloudConfig.AUS, c2.tts);
        assertFalse(c2.ttsBereit());
    }

    @Test
    public void ohneSchluesselNichtBereit() throws Exception {
        JSONObject s = speichern(null, "{\"stt\":\"openai\",\"freigabe\":[\"openai\"]}");
        assertFalse(SprachCloudConfig.aus(s, ENT).sttBereit());
    }

    @Test
    public void schluesselNurVerschluesseltUndNieOeffentlich() throws Exception {
        JSONObject s = speichern(null, "{\"stt\":\"openai\",\"tts\":\"openai\",\"freigabe\":[\"openai\"],"
                + "\"schluessel\":{\"openai\":\"sk-geheim-123\"}}");
        String feld = SprachCloudConfig.feldSchluessel("openai");
        assertTrue(s.getString(feld).startsWith("enc:"));
        assertFalse(s.toString().contains("sk-geheim-123"));
        // Der Feldname wird beim Lesen der Gesamt-Konfiguration geschwärzt.
        assertTrue(Geheimnisse.istGeheim(feld));
        assertTrue(Geheimnisse.istGeheim(SprachCloudConfig.feldSchluessel("minimax")));
        JSONObject o = SprachCloudConfig.aus(s, ENT).oeffentlich();
        assertFalse(o.toString().contains("sk-geheim-123"));
        assertFalse(o.toString().contains("enc:"));
        assertTrue(o.getJSONObject("schluesselGesetzt").getBoolean("openai"));
        assertFalse(o.getJSONObject("schluesselGesetzt").getBoolean("minimax"));
        assertEquals("ausserhalb_eu", o.getJSONObject("standort").getString("minimax"));
    }

    @Test
    public void leererSchluesselLaesstAltenStehenLoeschenLeert() throws Exception {
        JSONObject s = speichern(null, "{\"freigabe\":[\"openai\"],\"schluessel\":{\"openai\":\"sk-a\"}}");
        JSONObject s2 = speichern(s, "{\"schluessel\":{\"openai\":\"\"}}");
        assertEquals(s.getString("openaiApiKey"), s2.getString("openaiApiKey"));
        JSONObject s3 = speichern(s2, "{\"schluesselLoeschen\":[\"openai\"]}");
        // Leer geschrieben (updateSection führt zusammen), nicht weggelassen.
        assertTrue(s3.has("openaiApiKey"));
        assertEquals("", s3.getString("openaiApiKey"));
    }

    @Test
    public void ohneSchutzKeinSpeichern() throws Exception {
        SprachCloudConfig.Ergebnis e = SprachCloudConfig.speichern(null,
                j("{\"freigabe\":[\"openai\"],\"schluessel\":{\"openai\":\"sk-a\"}}"), s -> s, ENT);
        assertEquals("schluessel_schutz", e.fehler);
        assertNull(e.abschnitt);
    }

    @Test
    public void festeAdressenUndSaubereNamen() throws Exception {
        SprachCloudConfig c = SprachCloudConfig.aus(speichern(null, "{\"openaiEu\":true}"), ENT);
        assertEquals("https://eu.api.openai.com", c.openaiBasis());
        assertEquals("https://api.openai.com", SprachCloudConfig.aus(null, ENT).openaiBasis());
        assertEquals("anbieter", SprachCloudConfig.speichern(null, j("{\"stt\":\"irgendwer\"}"), VER, ENT).fehler);
        assertEquals("anbieter", SprachCloudConfig.speichern(null, j("{\"freigabe\":[\"evil\"]}"), VER, ENT).fehler);
        assertEquals("name", SprachCloudConfig.speichern(null, j("{\"openaiTtsModell\":\"../x y\"}"), VER, ENT).fehler);
        assertEquals("schluessel", SprachCloudConfig.speichern(null, j("{\"schluessel\":{\"openai\":\"a\\nb\"}}"), VER, ENT).fehler);
        // Eine Basis-Adresse lässt sich nicht einschmuggeln: unbekannte Felder werden nicht übernommen.
        JSONObject s = speichern(null, "{\"basis\":\"https://boese.example\"}");
        assertFalse(s.has("basis"));
    }

    @Test
    public void anbieterWahlFolgtDerKonfig() throws Exception {
        JSONObject s = speichern(null, "{\"stt\":\"openai\",\"tts\":\"minimax\",\"freigabe\":[\"openai\",\"minimax\"],"
                + "\"schluessel\":{\"openai\":\"sk-o\",\"minimax\":\"sk-m\"}}");
        SprachCloudConfig c = SprachCloudConfig.aus(s, ENT);
        Netz n = (u, k, r) -> new Netz.Antwort(200, new byte[0]);
        assertTrue(c.sttAnbieter(n) instanceof OpenAiSprache);
        assertTrue(c.ttsAnbieter(n) instanceof MiniMaxSprache);
        assertNotNull(new JSONArray(c.freigabe));
    }
}
