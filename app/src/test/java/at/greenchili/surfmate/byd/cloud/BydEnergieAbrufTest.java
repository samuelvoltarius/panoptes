package at.greenchili.surfmate.byd.cloud;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import at.greenchili.surfmate.byd.cloud.crypto.BydCryptoUtils;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * 0.1.43.25 Punkt 1: neuer, nur lesender Energy-Aufruf. Gast sendet signiert {@code userType:"1"} wie
 * {@code postFahrzeugLesen} aus 0.1.43.24, Besitzer ohne; inneres Paket wie pyBYD 0.0.91. Fake-Cloud, kein Netz.
 */
public class BydEnergieAbrufTest {

    private static final String VIN = "TESTVIN0000000001";
    private static final String ENERGIE = "/vehicleInfo/vehicle/getEnergyConsumption";
    private static final String LISTE = "/app/account/getAllListByUserId";

    private static final class FakeCloud implements BydCloudClient.TestPost {
        final BydCloudSession session;
        final boolean gast;
        final List<JSONObject> energieAufrufe = new ArrayList<>();
        String code = "0";
        JSONObject fahrzeug;

        FakeCloud(BydCloudSession session, boolean gast) {
            this.session = session;
            this.gast = gast;
        }

        @Override
        public JSONObject post(String endpoint, JSONObject outer, boolean einmal) throws IOException {
            try {
                if (LISTE.equals(endpoint)) {
                    return ok(new JSONArray().put(fahrzeug).toString());
                }
                if (!ENERGIE.equals(endpoint)) return new JSONObject().put("code", "1009");
                energieAufrufe.add(outer);
                if (!signaturStimmt(outer)) return new JSONObject().put("code", "1007");
                boolean erklaert = "1".equals(outer.optString("userType", null));
                if (erklaert && !gast) return new JSONObject().put("code", "8003");
                if (!erklaert && gast) return new JSONObject().put("code", "1001");
                if (!"0".equals(code)) return new JSONObject().put("code", code);
                return ok(new JSONObject()
                        .put("selfGraph", new JSONObject().put("energyConsumptionUnit", "kW·h/100km")
                                .put("energyConsumption", new JSONArray().put(22.3).put(0).put(19.4)))
                        .toString());
            } catch (IOException e) {
                throw e;
            } catch (Exception e) {
                throw new IOException(e);
            }
        }

        JSONObject inner(JSONObject outer) throws Exception {
            return new JSONObject(BydCryptoUtils.aesDecryptUtf8(outer.getString("encryData"), session.contentKey()));
        }

        boolean signaturStimmt(JSONObject outer) throws Exception {
            JSONObject felder = BydCloudClient.tokenSignFelder(inner(outer), outer.getString("countryCode"),
                    outer.getString("identifier"), outer.getString("imeiMD5"), outer.getString("language"),
                    outer.getString("reqTimestamp"), outer.has("userType") ? outer.getString("userType") : null);
            String erwartet = BydCryptoUtils.sha1Mixed(BydCryptoUtils.buildSignString(felder, session.signKey()));
            return erwartet.equals(outer.getString("sign"));
        }

        private JSONObject ok(String daten) throws Exception {
            return new JSONObject().put("code", "0")
                    .put("respondData", BydCryptoUtils.aesEncryptHex(daten, session.contentKey()));
        }
    }

    private static BydCloudClient client(FakeCloud cloud) throws Exception {
        JSONObject abschnitt = new JSONObject().put("enabled", true).put("username", "test@example.invalid")
                .put("commandPwd", "0123456789abcdef0123456789abcdef")
                .put("vin", VIN).put("countryCode", "AT").put("language", "de").put("region", "eu");
        BydCloudClient c = new BydCloudClient(BydCloudConfig.ausAbschnitt(abschnitt, "", s -> s));
        c.testZugang(cloud, cloud.session, 1L);
        return c;
    }

    private static BydCloudSession sitzung() {
        return new BydCloudSession("u-test", "sign-token-test", "encry-token-test");
    }

    @After
    public void nachher() {
        CloudTagesAbruf.vergissMeta();
    }

    @Test
    public void gast_signiertUserType1_innerWiePyByd() throws Exception {
        FakeCloud cloud = new FakeCloud(sitzung(), true);
        BydCloudClient c = client(cloud);
        c.testKontoArt(VIN, Boolean.TRUE);

        JSONObject a = c.fetchEnergyConsumption(VIN, "BYD DOLPHIN SURF");

        assertEquals(1, cloud.energieAufrufe.size());
        JSONObject outer = cloud.energieAufrufe.get(0);
        assertEquals("1", outer.getString("userType"));
        assertTrue(cloud.signaturStimmt(outer));
        JSONObject inner = cloud.inner(outer);
        assertEquals("0", inner.getString("powerType"));
        assertEquals(0, inner.getInt("requestType"));
        assertEquals("BYD DOLPHIN SURF", inner.getString("autoModelNameOut"));
        assertEquals(VIN, inner.getString("vin"));
        assertNotNull(EnergieWoche.auswerten(a, 1L));
    }

    @Test
    public void besitzer_ohneUserType_ohneModellOhneFeld() throws Exception {
        FakeCloud cloud = new FakeCloud(sitzung(), false);
        BydCloudClient c = client(cloud);
        c.testKontoArt(VIN, Boolean.FALSE);

        c.fetchEnergyConsumption(VIN, null);

        assertEquals(1, cloud.energieAufrufe.size());
        assertFalse(cloud.energieAufrufe.get(0).has("userType"));
        assertFalse(cloud.inner(cloud.energieAufrufe.get(0)).has("autoModelNameOut"));
    }

    @Test
    public void gastFalschAngenommen_einRueckfall() throws Exception {
        FakeCloud cloud = new FakeCloud(sitzung(), true);
        BydCloudClient c = client(cloud);
        c.testKontoArt(VIN, Boolean.FALSE);   // Annahme Besitzer, Cloud sagt 1001 → einmal als Gast

        c.fetchEnergyConsumption(VIN, "BYD DOLPHIN SURF");

        assertEquals(2, cloud.energieAufrufe.size());
        assertFalse(cloud.energieAufrufe.get(0).has("userType"));
        assertEquals("1", cloud.energieAufrufe.get(1).getString("userType"));
    }

    @Test
    public void fehlercode_wirft() throws Exception {
        FakeCloud cloud = new FakeCloud(sitzung(), false);
        cloud.code = "6024";
        BydCloudClient c = client(cloud);
        c.testKontoArt(VIN, Boolean.FALSE);
        try {
            c.fetchEnergyConsumption(VIN, null);
            fail("6024 muss als Fehler kommen");
        } catch (IOException e) {
            assertTrue(e.getMessage().contains("6024"));
            assertFalse("keine VIN in der Meldung", e.getMessage().contains(VIN));
        }
    }

    @Test
    public void fahrzeuglisteLiefertModellUndBild() throws Exception {
        FakeCloud cloud = new FakeCloud(sitzung(), false);
        cloud.fahrzeug = new JSONObject().put("vin", VIN).put("outModelType", "BYD DOLPHIN SURF")
                .put("cfPic", new JSONObject().put("picMainUrl",
                        "https://yunservice-storage-eu-gcp.byd.auto/autoPic/prod/x_0.png"));
        BydCloudClient c = client(cloud);
        String[] m = c.fetchFahrzeugMeta(VIN);
        assertEquals("BYD DOLPHIN SURF", m[0]);
        assertTrue(m[1].endsWith("x_0.png"));
    }

    @Test
    public void energieInner_leererModellname() throws Exception {
        JSONObject i = BydCloudClient.energieInner(new JSONObject(), VIN, "  ");
        assertNull(i.opt("autoModelNameOut"));
        assertEquals("0", i.getString("powerType"));
    }
}
