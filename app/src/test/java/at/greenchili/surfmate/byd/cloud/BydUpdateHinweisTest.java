package at.greenchili.surfmate.byd.cloud;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import at.greenchili.surfmate.byd.cloud.crypto.BydCryptoUtils;
import at.greenchili.surfmate.testutil.Quelltext;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** 0.1.43.59: BYD-Update fürs Auto – nur lesen, einmal am Tag, fremder Text entschärft, Meldung nur mit Schalter. */
public class BydUpdateHinweisTest {

    @Rule public TemporaryFolder tmp = new TemporaryFolder();
    private static final long T0 = 1_800_000_000_000L;
    private static final String VIN = "TESTVIN0000000001";

    private static JSONObject antwort(String neu) throws Exception {
        return new JSONObject().put("currentVersion", "1.2.0").put("updateVersion", neu).put("upgradeStatus", 1)
                .put("estimateUpgradeTime", 7200).put("functionAddition", "Neue Karte").put("functionDescription", "");
    }

    @Test
    public void auswerten_mitUpdate() throws Exception {
        JSONObject h = BydUpdateHinweis.auswerten(antwort("1.3.0"), T0);
        assertTrue(h.getBoolean("da"));
        assertEquals("1.3.0", h.getString("neu"));
        assertEquals("1.2.0", h.getString("aktuell"));
        assertEquals("verfuegbar", h.getString("status"));
        assertEquals(120, h.getInt("dauerMin"));
        assertEquals(1, h.getJSONArray("neues").length());
    }

    @Test
    public void auswerten_ohneUpdateUndUnbrauchbar() throws Exception {
        assertFalse(BydUpdateHinweis.auswerten(antwort(""), T0).getBoolean("da"));
        assertFalse("gleiche Version", BydUpdateHinweis.auswerten(antwort("1.2.0"), T0).getBoolean("da"));
        assertNull(BydUpdateHinweis.auswerten(null, T0));
        assertNull(BydUpdateHinweis.auswerten(new JSONObject(), T0));
        assertNull(BydUpdateHinweis.auswerten(new JSONObject().put("updateVersion", JSONObject.NULL), T0));
    }

    @Test
    public void fremderTextWirdEntschaerft() throws Exception {
        assertEquals("", BydUpdateHinweis.version("<img src=x onerror=alert(1)>"));
        assertEquals("", BydUpdateHinweis.version("1.0\n2"));
        assertEquals("", BydUpdateHinweis.version(new String(new char[61]).replace('\0', '1')));
        assertEquals("a\nb alert(1)", BydUpdateHinweis.text("a<br/>b <script>alert(1)</script>\u0007\u202e"));
        String lang = BydUpdateHinweis.text(new String(new char[50_000]).replace('\0', 'x'));
        assertTrue(lang.length() <= BydUpdateHinweis.TEXT_MAX + 2);
        assertEquals("", BydUpdateHinweis.text(new JSONArray().put("x")));
        assertEquals("", BydUpdateHinweis.text(null));
    }

    @Test
    public void statusUndDauer() {
        assertEquals("unbekannt", BydUpdateHinweis.status(-1));
        assertEquals("unbekannt", BydUpdateHinweis.status(null));
        assertEquals("unbekannt", BydUpdateHinweis.status("x"));
        assertEquals("laeuft", BydUpdateHinweis.status("3"));
        assertEquals("geplant", BydUpdateHinweis.status(2));
        for (Object f : new Object[]{null, "", "x", 0, -5, 45, 599, 21_601, 1_800_000_000_000L}) {
            assertEquals(String.valueOf(f), 0, BydUpdateHinweis.dauerMin(f));
        }
        assertEquals(10, BydUpdateHinweis.dauerMin("600"));
    }

    @Test
    public void meldenNurMitSchalterUndJeVersionEinmal() throws Exception {
        JSONObject h = BydUpdateHinweis.auswerten(antwort("1.3.0"), T0);
        assertNull("ab Werk aus", BydUpdateHinweis.zuMelden(false, h, "", T0));
        assertEquals("1.3.0", BydUpdateHinweis.zuMelden(true, h, "", T0));
        assertNull(BydUpdateHinweis.zuMelden(true, h, "1.3.0", T0));
        assertNull("zu alt", BydUpdateHinweis.zuMelden(true, h, "", T0 + BydUpdateHinweis.MAX_ALTER_MS + 1));
        assertNull(BydUpdateHinweis.zuMelden(true, BydUpdateHinweis.auswerten(antwort(""), T0), "", T0));
        assertNull(BydUpdateHinweis.zuMelden(true, null, "", T0));
    }

    private static final class Netz implements CloudTagesAbruf.Netz {
        int n;
        String neu = "1.3.0";
        boolean wirft;
        @Override public JSONObject energie(String m) throws IOException { throw new IOException("aus"); }
        @Override public String[] fahrzeugMeta() { return null; }
        @Override public byte[] bild(String url) throws IOException { throw new IOException("aus"); }
        @Override public JSONObject update() throws IOException {
            n++;
            if (wirft) throw new IOException("1010");
            try {
                return antwort(neu);
            } catch (Exception e) {
                throw new IOException(e);
            }
        }
    }

    @Test
    public void einmalAmTag_fehlerZaehlt_alterStandBleibt() throws Exception {
        CloudTagesAbruf t = new CloudTagesAbruf(tmp.getRoot());
        Netz n = new Netz();
        assertNull(t.update(T0));
        t.abrufen(n, T0);
        t.abrufen(n, T0 + CloudTagesAbruf.TAG_MS - 1);
        assertEquals(1, n.n);
        assertEquals("1.3.0", t.update(T0).getString("neu"));
        n.wirft = true;
        t.abrufen(n, T0 + CloudTagesAbruf.TAG_MS);
        t.abrufen(n, T0 + CloudTagesAbruf.TAG_MS + 3_600_000L);
        assertEquals("Fehler: kein zweiter Versuch am selben Tag", 2, n.n);
        assertEquals("1.3.0", t.update(T0 + CloudTagesAbruf.TAG_MS).getString("neu"));
        assertNull(t.update(T0 + BydUpdateHinweis.MAX_ALTER_MS + 1));
        assertEquals(1, new CloudTagesAbruf(tmp.getRoot()).update(T0).getJSONArray("neues").length());
    }

    @Test
    public void gemeldeteVersionUeberlebtNeustart() throws Exception {
        CloudTagesAbruf t = new CloudTagesAbruf(tmp.getRoot());
        Netz n = new Netz();
        t.abrufen(n, T0);
        assertNull(t.updateMeldenJetzt(false, T0));
        assertEquals("1.3.0", t.updateMeldenJetzt(true, T0));
        assertNull(t.updateMeldenJetzt(true, T0));
        assertNull(new CloudTagesAbruf(tmp.getRoot()).updateMeldenJetzt(true, T0));
        n.neu = "1.4.0";
        t.abrufen(n, T0 + CloudTagesAbruf.TAG_MS);
        assertEquals("1.4.0", t.updateMeldenJetzt(true, T0 + CloudTagesAbruf.TAG_MS));
    }

    @Test
    public void clientLiestNur_mitSprache() throws Exception {
        final BydCloudSession session = new BydCloudSession("u-test", "sign-token-test", "encry-token-test");
        final String[] endpunkt = new String[1];
        final JSONObject[] innen = new JSONObject[1];
        final String[] code = {"0"};
        BydCloudClient c = new BydCloudClient(BydCloudConfig.ausAbschnitt(new JSONObject().put("enabled", true)
                .put("username", "test@example.invalid").put("commandPwd", "0123456789abcdef0123456789abcdef")
                .put("vin", VIN).put("countryCode", "AT").put("language", "de").put("region", "eu"), "", s -> s));
        c.testZugang((e, outer, einmal) -> {
            try {
                endpunkt[0] = e;
                assertFalse("kein Fernbefehl", einmal);
                innen[0] = new JSONObject(BydCryptoUtils.aesDecryptUtf8(outer.getString("encryData"), session.contentKey()));
                if (!"0".equals(code[0])) return new JSONObject().put("code", code[0]);
                return new JSONObject().put("code", "0").put("respondData",
                        BydCryptoUtils.aesEncryptHex(antwort("1.3.0").toString(), session.contentKey()));
            } catch (Exception x) {
                throw new IOException(x);
            }
        }, session, 1L);
        c.testKontoArt(VIN, Boolean.FALSE);

        assertEquals("1.3.0", c.fetchOtaVersion(VIN).getString("updateVersion"));
        assertEquals("/control/otaUpgrade/getOtaVersion", endpunkt[0]);
        assertEquals("de", innen[0].getString("language"));
        assertEquals(VIN, innen[0].getString("vin"));
        assertFalse("keine PIN im Lese-Abruf", innen[0].has("commandPwd"));

        code[0] = "1010";
        try {
            c.fetchOtaVersion(VIN);
            fail();
        } catch (IOException e) {
            assertTrue(e.getMessage().contains("1010"));
            assertFalse(e.getMessage().contains(VIN));
        }
        assertEquals("en", BydCloudClient.otaInner(new JSONObject(), VIN, " ").getString("language"));
    }

    @Test
    public void startseiteBekommtNurDieVersion() throws Exception {
        assertNull(CloudZusatz.updateKurz(null));
        assertNull(CloudZusatz.updateKurz(BydUpdateHinweis.auswerten(antwort(""), T0)));
        assertEquals("{\"neu\":\"1.3.0\"}",
                CloudZusatz.updateKurz(BydUpdateHinweis.auswerten(antwort("1.3.0"), T0)).toString());
    }

    /** Kein Weg im Code, der ein BYD-Update startet, plant oder umstellt; die Seite nutzt nie innerHTML. */
    @Test
    public void nurLesen_undNurText() throws Exception {
        try (Stream<Path> s = Files.walk(Paths.get("src/main/java"))) {
            for (Path p : s.filter(x -> x.toString().endsWith(".java") || x.toString().endsWith(".kt")).collect(Collectors.toList())) {
                String q = Quelltext.lies(p);
                assertFalse(p.toString(), q.contains("otaUpgrade/syncAutoUpgrade"));
                int i = -1;
                while ((i = q.indexOf("/control/otaUpgrade/", i + 1)) >= 0) {
                    assertTrue(p.toString(), q.startsWith("/control/otaUpgrade/getOtaVersion", i));
                }
            }
        }
        String js = Quelltext.lies(Paths.get("src/main/assets/web/shared/byd-update.js"));
        assertFalse(js.replace("nie innerHTML", "").contains("innerHTML"));
        assertNotNull(js);
        String reg = Quelltext.lies(Paths.get("src/main/assets/notifications-categories.json"));
        assertTrue(reg.contains("\"" + BydUpdateMeldung.KATEGORIE + "\""));
        assertTrue(Quelltext.lies(Paths.get("src/main/java/at/greenchili/surfmate/byd/cloud/BydCloudDataProvider.java"))
                .contains("optBoolean(\"updateMeldung\", false)"));
    }
}
