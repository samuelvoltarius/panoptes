package at.greenchili.surfmate.byd.cloud;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.byd.cloud.crypto.BydCryptoUtils;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

/**
 * 0.1.43.24: Fernbefehle über ein Gast-Konto (BYD-Cloud code=1001 seit 12.11.2026). Fake-Cloud nach dem Muster
 * von pyBYD {@code tests/test_guest_user_type.py} (MIT, nur Vorlage): Gast ohne {@code userType:"1"} → 1001,
 * Besitzer mit {@code "1"} → 8003. Geprüft: Gast sendet signiert "1" bei remoteControl und remoteControlResult,
 * Besitzer unverändert, Kontoart steht vor dem Befehl fest, ein Fernbefehl geht höchstens einmal raus.
 * Kein Netz, kein Auto, keine Dateien.
 */
public class BydCloudFernbefehlGastTest {

    private static final String VIN = "TESTVIN0000000001";
    private static final String BEFEHL = "/control/remoteControl";
    private static final String ERGEBNIS = "/control/remoteControlResult";
    private static final String LISTE = "/app/account/getAllListByUserId";

    /** Ein aufgezeichneter Aufruf an die Fake-Cloud. */
    private static final class Aufruf {
        final String endpoint;
        final JSONObject outer;
        final boolean einmal;
        Aufruf(String endpoint, JSONObject outer, boolean einmal) {
            this.endpoint = endpoint;
            this.outer = outer;
            this.einmal = einmal;
        }
        String userType() { return outer.has("userType") ? outer.optString("userType") : null; }
    }

    /** Fake-Cloud: prüft Kennung und Signatur wie die BYD-Cloud seit 12.11.2026. */
    private static final class FakeCloud implements BydCloudClient.TestPost {
        final BydCloudSession session;
        final boolean gast;
        final List<Aufruf> aufrufe = new ArrayList<>();
        /** Antwort-Code für remoteControl, wenn die Kontoart passt ("0" = angenommen). */
        String befehlCode = "0";
        /** remoteControl ohne Kontoart-Prüfung annehmen (um den Rückfall im Ergebnis-Poll zu prüfen). */
        boolean befehlOhnePruefung = false;
        /** Ergebnis-Poll wirft (z. B. abgelaufene Sitzung / Re-Login nötig). */
        boolean ergebnisWirft = false;
        /** Fahrzeugliste: empowerType/empowerId des einzigen Autos; null = Liste nicht abfragbar. */
        JSONObject fahrzeug;

        FakeCloud(BydCloudSession session, boolean gast) {
            this.session = session;
            this.gast = gast;
        }

        long anzahl(String endpoint) {
            long n = 0;
            for (Aufruf a : aufrufe) if (a.endpoint.equals(endpoint)) n++;
            return n;
        }

        List<Aufruf> nur(String endpoint) {
            List<Aufruf> r = new ArrayList<>();
            for (Aufruf a : aufrufe) if (a.endpoint.equals(endpoint)) r.add(a);
            return r;
        }

        @Override
        public JSONObject post(String endpoint, JSONObject outer, boolean einmal) throws IOException {
            aufrufe.add(new Aufruf(endpoint, outer, einmal));
            try {
                if (LISTE.equals(endpoint)) {
                    if (fahrzeug == null) throw new IOException("Liste nicht erreichbar");
                    return ok(new JSONArray().put(fahrzeug).toString());
                }
                if (ERGEBNIS.equals(endpoint) && ergebnisWirft) {
                    throw new IOException("session expired (1005), re-login required");
                }
                boolean erklaert = "1".equals(outer.optString("userType", null));
                if (!signaturStimmt(outer)) return code("1007");
                boolean pruefen = !(BEFEHL.equals(endpoint) && befehlOhnePruefung);
                if (pruefen && erklaert && !gast) return code("8003");
                if (pruefen && !erklaert && gast) return code("1001");
                if (BEFEHL.equals(endpoint)) {
                    if (!"0".equals(befehlCode)) return code(befehlCode);
                    return ok(new JSONObject().put("requestSerial", "S1").toString());
                }
                if (ERGEBNIS.equals(endpoint)) {
                    return ok(new JSONObject().put("controlState", 1).toString());
                }
                return code("1009");
            } catch (IOException e) {
                throw e;
            } catch (Exception e) {
                throw new IOException(e);
            }
        }

        /** Signatur über inneres Paket + Kontext (+ userType, wenn gesendet), wie BydCloudClient sie bildet. */
        boolean signaturStimmt(JSONObject outer) throws Exception {
            JSONObject inner = new JSONObject(BydCryptoUtils.aesDecryptUtf8(
                    outer.getString("encryData"), session.contentKey()));
            JSONObject felder = BydCloudClient.tokenSignFelder(inner, outer.getString("countryCode"),
                    outer.getString("identifier"), outer.getString("imeiMD5"), outer.getString("language"),
                    outer.getString("reqTimestamp"), outer.has("userType") ? outer.getString("userType") : null);
            String erwartet = BydCryptoUtils.sha1Mixed(
                    BydCryptoUtils.buildSignString(felder, session.signKey()));
            return erwartet.equals(outer.getString("sign"));
        }

        private JSONObject ok(String daten) throws Exception {
            return new JSONObject().put("code", "0")
                    .put("respondData", BydCryptoUtils.aesEncryptHex(daten, session.contentKey()));
        }

        private static JSONObject code(String c) throws Exception {
            return new JSONObject().put("code", c).put("message", "abgelehnt");
        }
    }

    private static BydCloudSession sitzung() {
        return new BydCloudSession("u-test", "sign-token-test", "encry-token-test");
    }

    private static BydCloudClient client(FakeCloud cloud) {
        JSONObject abschnitt = new JSONObject();
        try {
            abschnitt.put("enabled", true).put("username", "test@example.invalid")
                    .put("commandPwd", "0123456789abcdef0123456789abcdef")
                    .put("vin", VIN).put("countryCode", "AT").put("language", "de").put("region", "eu");
        } catch (Exception e) {
            throw new AssertionError(e);
        }
        BydCloudConfig cfg = BydCloudConfig.ausAbschnitt(abschnitt, "", s -> s);
        BydCloudClient c = new BydCloudClient(cfg);
        c.testZugang(cloud, cloud.session, 1L);
        return c;
    }

    private static JSONObject klima() throws Exception {
        return new JSONObject().put("mainSettingTemp", 12).put("timeSpan", 1);
    }

    @Test
    public void gastSendetSigniertUserType1_beiBefehlUndErgebnis() throws Exception {
        FakeCloud cloud = new FakeCloud(sitzung(), true);
        BydCloudClient c = client(cloud);
        c.testKontoArt(VIN, Boolean.TRUE);

        BydCloudClient.CloudCommandResult r = c.executeRemoteCommandWithCode(VIN, "OPENAIR", klima(), true);

        assertTrue(r.success);
        assertNull(r.grund);
        assertEquals(1, cloud.anzahl(BEFEHL));
        Aufruf befehl = cloud.nur(BEFEHL).get(0);
        assertEquals("1", befehl.userType());
        assertTrue("Befehl muss als one-shot gesendet werden", befehl.einmal);
        assertTrue("userType muss in der Signatur stehen", cloud.signaturStimmt(befehl.outer));
        List<Aufruf> polls = cloud.nur(ERGEBNIS);
        assertEquals(1, polls.size());
        assertEquals("1", polls.get(0).userType());
        assertFalse(polls.get(0).einmal);
        assertEquals(0, cloud.anzahl(LISTE));   // Kontoart war schon gemerkt
    }

    @Test
    public void userTypeStehtInDerSignatur_ohneIhnWaereSieFalsch() throws Exception {
        FakeCloud cloud = new FakeCloud(sitzung(), true);
        BydCloudClient c = client(cloud);
        c.testKontoArt(VIN, Boolean.TRUE);
        c.executeRemoteCommandWithCode(VIN, "CLOSEAIR", null, true);

        JSONObject outer = new JSONObject(cloud.nur(BEFEHL).get(0).outer.toString());
        assertTrue(cloud.signaturStimmt(outer));
        outer.remove("userType");
        assertFalse("Signatur muss userType enthalten", cloud.signaturStimmt(outer));
    }

    @Test
    public void besitzerUnveraendert_ohneUserType() throws Exception {
        FakeCloud cloud = new FakeCloud(sitzung(), false);
        BydCloudClient c = client(cloud);
        c.testKontoArt(VIN, Boolean.FALSE);

        BydCloudClient.CloudCommandResult r = c.executeRemoteCommandWithCode(VIN, "OPENAIR", klima(), true);

        assertTrue(r.success);
        for (Aufruf a : cloud.aufrufe) {
            assertFalse(a.endpoint + " darf beim Besitzer kein userType tragen", a.outer.has("userType"));
        }
        assertEquals(1, cloud.anzahl(BEFEHL));
        assertEquals(1, cloud.anzahl(ERGEBNIS));
    }

    @Test
    public void kontoArtStehtVorDemErstenBefehlFest_ausDerFahrzeugliste() throws Exception {
        FakeCloud cloud = new FakeCloud(sitzung(), true);
        cloud.fahrzeug = new JSONObject().put("vin", VIN).put("empowerType", -1).put("empowerId", 4711);
        BydCloudClient c = client(cloud);

        BydCloudClient.CloudCommandResult r = c.executeRemoteCommandWithCode(VIN, "OPENAIR", klima(), true);

        assertTrue(r.success);
        assertEquals(LISTE, cloud.aufrufe.get(0).endpoint);
        assertEquals(BEFEHL, cloud.aufrufe.get(1).endpoint);
        assertEquals("1", cloud.aufrufe.get(1).userType());
        assertEquals(1, cloud.anzahl(BEFEHL));

        // Zweiter Befehl: Kontoart gemerkt, keine neue Listen-Abfrage
        c.executeRemoteCommandWithCode(VIN, "CLOSEAIR", null, true);
        assertEquals(1, cloud.anzahl(LISTE));
        assertEquals(2, cloud.anzahl(BEFEHL));
    }

    @Test
    public void besitzerAusDerFahrzeugliste_ohneUserType() throws Exception {
        FakeCloud cloud = new FakeCloud(sitzung(), false);
        cloud.fahrzeug = new JSONObject().put("vin", VIN).put("empowerType", 3);
        BydCloudClient c = client(cloud);

        assertTrue(c.executeRemoteCommandWithCode(VIN, "OPENAIR", klima(), true).success);
        assertNull(cloud.nur(BEFEHL).get(0).userType());
    }

    @Test
    public void nie2RemoteControl_bei1001_klarerGrund() throws Exception {
        // Falsch gemerkt (Besitzer), Cloud sieht Gast → 1001. Kein Rückfall beim Befehl selbst.
        FakeCloud cloud = new FakeCloud(sitzung(), true);
        BydCloudClient c = client(cloud);
        c.testKontoArt(VIN, Boolean.FALSE);

        BydCloudClient.CloudCommandResult r = c.executeRemoteCommandWithCode(VIN, "OPENAIR", klima(), true);

        assertFalse(r.success);
        assertEquals("1001", r.code);
        assertEquals(BydKontoArt.GRUND_GAST_ABGELEHNT, r.grund);
        assertEquals(1, cloud.anzahl(BEFEHL));
        assertEquals(0, cloud.anzahl(ERGEBNIS));
        assertEquals(1, cloud.aufrufe.size());
    }

    @Test
    public void nie2RemoteControl_gastTrotzUserTypeAbgelehnt() throws Exception {
        // Gast korrekt gekennzeichnet, die Cloud lehnt die Steuerung trotzdem ab (Freigabe fehlt).
        FakeCloud cloud = new FakeCloud(sitzung(), true);
        cloud.befehlCode = "1001";
        BydCloudClient c = client(cloud);
        c.testKontoArt(VIN, Boolean.TRUE);

        BydCloudClient.CloudCommandResult r = c.executeRemoteCommandWithCode(VIN, "OPENAIR", klima(), true);

        assertFalse(r.success);
        assertEquals(BydKontoArt.GRUND_GAST_ABGELEHNT, r.grund);
        assertEquals(1, cloud.anzahl(BEFEHL));
        assertEquals(1, cloud.aufrufe.size());
    }

    @Test
    public void nie2RemoteControl_bei8003_klarerGrund() throws Exception {
        FakeCloud cloud = new FakeCloud(sitzung(), false);
        BydCloudClient c = client(cloud);
        c.testKontoArt(VIN, Boolean.TRUE);

        BydCloudClient.CloudCommandResult r = c.executeRemoteCommandWithCode(VIN, "OPENAIR", klima(), true);

        assertFalse(r.success);
        assertEquals("8003", r.code);
        assertEquals(BydKontoArt.GRUND_BERECHTIGUNG_UNGUELTIG, r.grund);
        assertEquals(1, cloud.anzahl(BEFEHL));
        assertEquals(1, cloud.aufrufe.size());
    }

    @Test
    public void nie2RemoteControl_nachReauthImErgebnisPoll() throws Exception {
        // Befehl angenommen, danach scheitert jeder Poll mit Sitzungsfehler (Re-Login nötig):
        // kein Login, kein zweiter remoteControl, Ergebnis ehrlich „nicht bestätigt“.
        FakeCloud cloud = new FakeCloud(sitzung(), true);
        cloud.ergebnisWirft = true;
        BydCloudClient c = client(cloud);
        c.testKontoArt(VIN, Boolean.TRUE);

        BydCloudClient.CloudCommandResult r = c.executeRemoteCommandWithCode(VIN, "OPENAIR", klima(), true);

        assertFalse(r.success);
        assertEquals(1, cloud.anzahl(BEFEHL));
        assertEquals(10, cloud.anzahl(ERGEBNIS));
        for (Aufruf a : cloud.aufrufe) {
            assertFalse(a.endpoint.contains("login"));
        }
    }

    @Test
    public void ergebnisPollDarfZurueckfallen_befehlBleibtEinmal() throws Exception {
        // remoteControl ohne Kontoart-Prüfung angenommen; der Poll ohne userType bekommt 1001 und fällt
        // einmal auf Gast zurück (lesend, erlaubt). remoteControl bleibt bei genau einem Versand.
        FakeCloud cloud = new FakeCloud(sitzung(), true);
        cloud.befehlOhnePruefung = true;
        BydCloudClient c = client(cloud);
        c.testKontoArt(VIN, Boolean.FALSE);

        BydCloudClient.CloudCommandResult r = c.executeRemoteCommandWithCode(VIN, "OPENAIR", klima(), true);

        assertTrue(r.success);
        assertEquals(1, cloud.anzahl(BEFEHL));
        List<Aufruf> polls = cloud.nur(ERGEBNIS);
        assertEquals(2, polls.size());
        assertNull(polls.get(0).userType());
        assertEquals("1", polls.get(1).userType());
    }

    @Test
    public void listeNichtLesbar_wieBisherOhneUserType_einmal() throws Exception {
        FakeCloud cloud = new FakeCloud(sitzung(), false);   // fahrzeug == null → Liste wirft
        BydCloudClient c = client(cloud);

        assertTrue(c.executeRemoteCommandWithCode(VIN, "OPENAIR", klima(), true).success);
        assertEquals(1, cloud.anzahl(LISTE));
        assertEquals(1, cloud.anzahl(BEFEHL));
        assertNull(cloud.nur(BEFEHL).get(0).userType());
    }

    @Test
    public void befehlsGrundJeCode() {
        assertEquals(BydKontoArt.GRUND_GAST_ABGELEHNT, BydKontoArt.befehlsGrund("1001"));
        assertEquals(BydKontoArt.GRUND_BERECHTIGUNG_UNGUELTIG, BydKontoArt.befehlsGrund("8003"));
        assertEquals(BydKontoArt.GRUND_KENNUNG_ABGELEHNT, BydKontoArt.befehlsGrund("1007"));
        assertNull(BydKontoArt.befehlsGrund("6024"));
        assertNull(BydKontoArt.befehlsGrund("0"));
        assertTrue(BydKontoArt.istBefehlsGrund(BydKontoArt.GRUND_GAST_ABGELEHNT));
        assertFalse(BydKontoArt.istBefehlsGrund("fehlgeschlagen"));
    }

    @Test
    public void routerReichtKontoGrundDurch() throws Exception {
        String router = at.greenchili.surfmate.testutil.Quelltext.lies(quelle(
                "app/src/main/java/at/greenchili/surfmate/byd/routing/VehicleCommandRouter.java"))
                .replace("\r\n", "\n");
        assertTrue(router.contains("failed.grund = r.grund;"));
        assertTrue(router.contains("return new CloudCallResult(CloudOutcomeKind.FAILED, null, null, out.grund);"));
        assertTrue(router.contains("default:           return cloudFehler(Path.CLOUD, \"cloud_failed\", elapsed, cr.error, cr);"));
        assertTrue(router.contains("return CommandResult.cloudKontoAbgelehnt(path, cr.kontoGrund, elapsed);"));
        String handy = at.greenchili.surfmate.testutil.Quelltext.lies(quelle(
                "app/src/main/java/at/greenchili/surfmate/server/HandyApiHandler.java"));
        assertTrue(handy.contains("BydKontoArt.istBefehlsGrund(r.grund)"));
        // Text in allen Sprachen vorhanden
        for (String sprache : new String[]{"de", "en", "fr", "it", "nl", "es", "pt", "tr", "pl", "hu"}) {
            JSONObject i18n = new JSONObject(at.greenchili.surfmate.testutil.Quelltext.lies(quelle(
                    "app/src/main/assets/server-i18n/" + sprache + ".json")));
            JSONObject vc = i18n.getJSONObject("vehicle_control");
            for (String g : new String[]{BydKontoArt.GRUND_GAST_ABGELEHNT,
                    BydKontoArt.GRUND_BERECHTIGUNG_UNGUELTIG, BydKontoArt.GRUND_KENNUNG_ABGELEHNT}) {
                assertFalse(sprache + "/" + g, vc.optString(g, "").isEmpty());
            }
        }
    }

    private static java.nio.file.Path quelle(String relativ) {
        java.nio.file.Path cur = java.nio.file.Paths.get(System.getProperty("user.dir")).toAbsolutePath().normalize();
        while (cur != null) {
            java.nio.file.Path direkt = cur.resolve(relativ);
            if (java.nio.file.Files.isRegularFile(direkt)) return direkt;
            java.nio.file.Path modul = cur.resolve(relativ.replaceFirst("^app/", ""));
            if (java.nio.file.Files.isRegularFile(modul)) return modul;
            cur = at.greenchili.surfmate.testutil.RepoWurzel.hoch(cur);
        }
        throw new AssertionError("nicht gefunden: " + relativ);
    }

    @Test
    public void transportBefehlsRumpfIstOneShot() {
        assertTrue(BydCloudTransport.einmalRumpf("{\"request\":\"x\"}").isOneShot());
        assertFalse(okhttp3.RequestBody.create("{}",
                okhttp3.MediaType.parse("application/json")).isOneShot());
    }
}
