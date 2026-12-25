package at.greenchili.surfmate.storage;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Kopie auf den eigenen Speicher: aus, geprüftes Ziel, harte Datengrenzen, nie Dauerversuche. */
public class WebdavRegelTest {

    private static final long JETZT = 1_700_000_000_000L;
    private static final String[] G = {""};

    private static JSONObject an() throws Exception {
        return new JSONObject().put("aktiv", true).put("adresse", "https://cloud.beispiel.org/dav/")
                .put("benutzer", "anna").put("passwort", "ENC:x");
    }

    private static WebdavRegel.Clip clip(String s, long mb, long seit) {
        return new WebdavRegel.Clip(s, mb * WebdavRegel.MB, seit);
    }

    @Test
    public void abWerkAusUndNurVollstaendigAn() throws Exception {
        assertFalse(WebdavRegel.aktiv(null));
        assertFalse(WebdavRegel.aktiv(new JSONObject()));
        assertFalse(WebdavRegel.aktiv(new JSONObject().put("aktiv", true)));
        assertTrue(WebdavRegel.aktiv(an()));
        assertNull(WebdavRegel.aendern(new JSONObject(), new JSONObject().put("aktiv", true), k -> "ENC:" + k, G));
        assertEquals("unvollstaendig", G[0]);
    }

    @Test
    public void zielNurHttpsMitNamenAusserhalbDesEigenenNetzes() {
        assertEquals("https://cloud.beispiel.org/dav/", WebdavRegel.adresse(" https://cloud.beispiel.org/dav ", G));
        for (String u : new String[] {null, "", "http://cloud.beispiel.org/", "https://192.0.2.1/", "https://[::1]/",
                "https://localhost/", "https://speicher.local/", "https://speicher.lan/", "https://pc.netz.ts.net/",
                "https://speicher/", "https://a:b@cloud.beispiel.org/", "https://cloud.beispiel.org/?x=1",
                "https://cloud.beispiel.org/#a", "https://cloud.beispiel.org/a/../b",
                "https://cloud.beispiel.org/%2e%2e/b", "https://cloud.beispiel.org//b"}) {
            assertNull(String.valueOf(u), WebdavRegel.adresse(u, G));
        }
    }

    @Test
    public void passwortWirdNurVerschluesseltAbgelegt() throws Exception {
        JSONObject r = WebdavRegel.aendern(null, new JSONObject().put("adresse", "https://cloud.beispiel.org/dav")
                .put("benutzer", "anna").put("passwort", "klar").put("aktiv", true), k -> "ENC:9", G);
        assertNotNull(G[0], r);
        assertEquals("ENC:9", r.getString("passwort"));
        assertFalse(r.toString().contains("klar"));
        assertNull(WebdavRegel.aendern(null, new JSONObject().put("passwort", "klar"), k -> null, G));
        assertEquals("nicht_verschluesselt", G[0]);
        // Leeres Feld: das gespeicherte bleibt.
        assertEquals("ENC:x", WebdavRegel.aendern(an(), new JSONObject().put("passwort", ""), k -> "ENC:9", G)
                .getString("passwort"));
    }

    @Test
    public void altesPasswortGehtNieAnEinenNeuenRechner() throws Exception {
        JSONObject r = WebdavRegel.aendern(an(), new JSONObject().put("adresse", "https://fremd.beispiel.net/"), k -> k, G);
        assertFalse(r.has("passwort"));
        assertFalse(r.getBoolean("aktiv"));
        r = WebdavRegel.aendern(an(), new JSONObject().put("adresse", "https://cloud.beispiel.org/anders"), k -> k, G);
        assertTrue(r.has("passwort"));
        assertTrue(r.getBoolean("aktiv"));
    }

    @Test
    public void grenzenBleibenImRahmen() throws Exception {
        assertEquals(500, WebdavRegel.monatMb(new JSONObject()));
        assertEquals(100, WebdavRegel.dateiMb(new JSONObject()));
        JSONObject r = WebdavRegel.aendern(an(), new JSONObject().put("monatMb", 9_999_999).put("dateiMb", -5), k -> k, G);
        assertEquals(WebdavRegel.MONAT_MAX, WebdavRegel.monatMb(r));
        assertEquals(WebdavRegel.DATEI_MIN, WebdavRegel.dateiMb(r));
        assertNull(WebdavRegel.aendern(an(), new JSONObject().put("benutzer", "a:b"), k -> k, G));
        assertNull(WebdavRegel.aendern(an(), new JSONObject().put("benutzer", "a\nb"), k -> k, G));
        assertNull(WebdavRegel.aendern(an(), new JSONObject().put("aktiv", "ja"), k -> k, G));
    }

    @Test
    public void auswahlNeuestesZuerstUndInnerhalbBeiderGrenzen() throws Exception {
        List<WebdavRegel.Clip> l = Arrays.asList(clip("alt", 20, 1), clip("neu", 90, 3), clip("riesig", 101, 9), clip("leer", 0, 9));
        assertEquals("neu", WebdavRegel.naechster(l, an(), new JSONObject(), JETZT).stamm);
        // 420 von 500 MB weg: nur noch der kleine passt.
        assertEquals("alt", WebdavRegel.naechster(l, an(), new JSONObject().put("bytes", 420 * WebdavRegel.MB), JETZT).stamm);
        assertNull(WebdavRegel.naechster(l, an(), new JSONObject().put("bytes", 490 * WebdavRegel.MB), JETZT));
        JSONObject s = new JSONObject().put("fertig", new JSONObject().put("neu", 1)).put("versuche", new JSONObject().put("alt", 3));
        assertNull(WebdavRegel.naechster(l, an(), s, JETZT));
    }

    @Test
    public void monatswechselUndZurueckgestellteUhr() throws Exception {
        JSONObject s = new JSONObject().put("monat", "2026-11").put("bytes", 77L);
        WebdavRegel.monatStellen(s, "2026-11");
        assertEquals(77, s.getLong("bytes"));
        WebdavRegel.monatStellen(s, "2026-10");
        assertEquals("Uhr zurück schenkt kein Guthaben", 77, s.getLong("bytes"));
        WebdavRegel.monatStellen(s, "2026-11");
        assertEquals("Uhr zurück und wieder vor auch nicht", 77, s.getLong("bytes"));
        WebdavRegel.monatStellen(s, "2027-01");
        assertEquals(0, s.getLong("bytes"));
        // Vermerkter Monat stammt aus einer falschen Uhr: nicht auf Jahre blockieren.
        s = new JSONObject().put("monat", "2035-01").put("bytes", 77L);
        WebdavRegel.monatStellen(s, "2026-12");
        WebdavRegel.monatStellen(s, "2027-01");
        assertEquals(0, s.getLong("bytes"));
    }

    @Test
    public void nachFehlernPauseUndNachDreiVersuchenSchluss() throws Exception {
        WebdavRegel.Clip c = clip("a", 5, 1);
        List<WebdavRegel.Clip> l = Collections.singletonList(c);
        JSONObject s = new JSONObject();
        WebdavRegel.eintragen(s, c, WebdavRegel.VERBINDUNG, JETZT);
        assertNull(WebdavRegel.naechster(l, an(), s, JETZT + WebdavRegel.STUNDE - 1));
        assertNotNull(WebdavRegel.naechster(l, an(), s, JETZT + WebdavRegel.STUNDE));
        WebdavRegel.eintragen(s, c, WebdavRegel.ANMELDUNG, JETZT);
        assertNull(WebdavRegel.naechster(l, an(), s, JETZT + 23 * WebdavRegel.STUNDE));
        assertNotNull("Pause aus falscher Uhr zählt nicht", WebdavRegel.naechster(l, an(), s, JETZT - 90 * WebdavRegel.STUNDE));
        WebdavRegel.eintragen(s, c, WebdavRegel.ABGEBROCHEN, JETZT);
        assertEquals("", s.getString("grund"));
        assertNull(WebdavRegel.naechster(l, an(), s, JETZT + 99 * WebdavRegel.STUNDE));
    }

    @Test
    public void erfolgWirdGemerktUndVergessenWennNichtMehrBehalten() throws Exception {
        WebdavRegel.Clip c = clip("a", 5, 1);
        JSONObject s = new JSONObject();
        WebdavRegel.eintragen(s, c, WebdavRegel.SERVER, JETZT);
        WebdavRegel.eintragen(s, c, WebdavRegel.OK, JETZT);
        assertTrue(s.getJSONObject("fertig").has("a"));
        assertFalse(s.getJSONObject("versuche").has("a"));
        assertEquals(0, s.getLong("pauseBis"));
        WebdavRegel.ausduennen(s, Collections.singletonList("b"));
        assertEquals(0, s.getJSONObject("fertig").length());
    }

    @Test
    public void antwortenDesSpeichers() {
        assertEquals(WebdavRegel.OK, WebdavRegel.ergebnis(207));
        assertEquals(WebdavRegel.ANMELDUNG, WebdavRegel.ergebnis(401));
        assertEquals(WebdavRegel.ORDNER, WebdavRegel.ergebnis(409));
        assertEquals(WebdavRegel.VOLL, WebdavRegel.ergebnis(507));
        assertEquals(WebdavRegel.UMLEITUNG, WebdavRegel.ergebnis(302));
        assertEquals(WebdavRegel.SERVER, WebdavRegel.ergebnis(503));
    }
}
