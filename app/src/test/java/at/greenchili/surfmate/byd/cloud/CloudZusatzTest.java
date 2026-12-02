package at.greenchili.surfmate.byd.cloud;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;

import java.util.List;

/**
 * 0.1.43.25: Cloud-Zusatzfelder (Punkte 2–7 des Datenabgleichs). −1 und 255 heißen immer „kein Wert“; Felder mit
 * offener Bedeutung gibt es nur roh. Kein Netz, keine Dateien.
 */
public class CloudZusatzTest {

    @Before
    public void leeren() {
        CloudZusatz.vergiss();
    }

    private static VehicleCloudSnapshot snap(JSONObject vi) {
        return VehicleCloudSnapshot.fromVehicleInfo(vi).build();
    }

    // ---------------------------------------------------------------- Punkt 3: Türen, Haube, Kofferraum

    @Test
    public void tuerOffen_nurNullUndEins() {
        assertEquals(0, CloudZusatz.tuerOffen(0));
        assertEquals(1, CloudZusatz.tuerOffen(1));
        assertEquals(-1, CloudZusatz.tuerOffen(-1));
        assertEquals(-1, CloudZusatz.tuerOffen(255));
        assertEquals(-1, CloudZusatz.tuerOffen(2));
    }

    @Test
    public void parserLiestHaubeUndKofferraum() throws Exception {
        VehicleCloudSnapshot s = snap(new JSONObject().put("forehold", 1).put("trunkLid", 0));
        assertEquals(1, s.forehold);
        assertEquals(0, s.trunkLid);
        VehicleCloudSnapshot leer = snap(new JSONObject());
        assertEquals(-1, leer.forehold);
        assertEquals(-1, leer.trunkLid);
    }

    @Test
    public void tuerenErgaenzen_sdkBleibt_cloudFuelltLuecken() throws Exception {
        VehicleCloudSnapshot s = snap(new JSONObject()
                .put("leftFrontDoor", 1).put("rightFrontDoor", 0).put("leftRearDoor", -1)
                .put("rightRearDoor", 255).put("forehold", 1).put("trunkLid", 0));
        JSONObject door = new JSONObject().put("lf", false);   // SDK sagt zu – gewinnt gegen Cloud „offen“
        List<String> ausCloud = CloudZusatz.tuerenErgaenzen(door, s);

        assertFalse(door.getBoolean("lf"));
        assertFalse(door.getBoolean("rf"));
        assertFalse("−1 = kein Wert", door.has("lr"));
        assertFalse("255 = kein Wert", door.has("rr"));
        assertTrue(door.getBoolean("hood"));
        assertFalse(door.getBoolean("trunk"));
        assertEquals(java.util.Arrays.asList("rf", "hood", "trunk"), ausCloud);
    }

    @Test
    public void tuerenErgaenzen_ohneSnapshotNichts() throws Exception {
        JSONObject door = new JSONObject();
        assertTrue(CloudZusatz.tuerenErgaenzen(door, null).isEmpty());
        assertEquals(0, door.length());
    }

    // ---------------------------------------------------------------- Punkt 4: Ladegrenze, Ladeende

    @Test
    public void ladeziel_nurEinsBisHundert() {
        assertEquals(100, CloudZusatz.ladeziel(100));
        assertEquals(80, CloudZusatz.ladeziel(80));
        assertEquals(-1, CloudZusatz.ladeziel(-1));
        assertEquals(-1, CloudZusatz.ladeziel(0));
        assertEquals(-1, CloudZusatz.ladeziel(255));
        assertEquals(-1, CloudZusatz.ladeziel(101));
    }

    @Test
    public void ladeEnde_nurGueltigeUhrzeit() {
        assertEquals("06:20", CloudZusatz.ladeEnde(6, 20));
        assertEquals("00:00", CloudZusatz.ladeEnde(0, 0));
        assertNull(CloudZusatz.ladeEnde(-1, -1));
        assertNull(CloudZusatz.ladeEnde(-1, 30));
        assertNull(CloudZusatz.ladeEnde(24, 0));
        assertNull(CloudZusatz.ladeEnde(5, 60));
        assertNull(CloudZusatz.ladeEnde(255, 255));
    }

    @Test
    public void ladezielAusHomePage_quelleCloud_undVerfaellt() throws Exception {
        long t = 1_800_000_000_000L;
        CloudZusatz.merkeHomePage(new JSONObject().put("evSocLimit", 100).put("chargeEndHour", -1)
                .put("chargeEndMinute", -1), t);
        JSONObject z = CloudZusatz.ladezielJson(null, t + 1000);
        assertNotNull(z);
        assertEquals(100, z.getInt("wert"));
        assertEquals("cloud", z.getString("quelle"));
        assertNull("−1 heißt kein Ladeende", CloudZusatz.ladeEndeJson(null, t + 1000));
        assertNull("älter als eine Woche", CloudZusatz.ladezielJson(null,
                t + CloudZusatz.LADEZIEL_MAX_ALTER_MS + 1));
    }

    @Test
    public void ladeziel_minusEinsUnd255_ueberschreibenNicht() throws Exception {
        long t = 1_800_000_000_000L;
        CloudZusatz.merkeHomePage(new JSONObject().put("evSocLimit", 90), t);
        CloudZusatz.merkeHomePage(new JSONObject().put("evSocLimit", -1), t + 10);
        CloudZusatz.merkeHomePage(new JSONObject().put("evSocLimit", 255), t + 20);
        assertEquals(90, CloudZusatz.ladezielJson(null, t + 30).getInt("wert"));
    }

    @Test
    public void ladezielNieAusSocHalt_ohneCloudNull() throws Exception {
        // Das SDK hat nur den SoC-Halt (15–70) der Plug-in-Hybride – keine Ladegrenze. Ohne Cloud: null.
        assertNull(CloudZusatz.ladezielJson(null, System.currentTimeMillis()));
    }

    @Test
    public void ladeEndeAusEchtzeit_frischUndAlt() throws Exception {
        VehicleCloudSnapshot s = snap(new JSONObject().put("chargeEndHour", 6).put("chargeEndMinute", 5));
        JSONObject e = CloudZusatz.ladeEndeJson(s, s.receivedAt + 1000);
        assertEquals("06:05", e.getString("zeit"));
        assertEquals("cloud", e.getString("quelle"));
        assertNull("nach 10 min verfallen",
                CloudZusatz.ladeEndeJson(s, s.receivedAt + CloudZusatz.LADE_ENDE_MAX_ALTER_MS + 1));
    }

    @Test
    public void ladeEnde_neuereHomePageOhneWertLoeschtAltes() throws Exception {
        VehicleCloudSnapshot s = snap(new JSONObject().put("chargeEndHour", 6).put("chargeEndMinute", 5));
        CloudZusatz.merkeHomePage(new JSONObject().put("chargeEndHour", -1).put("chargeEndMinute", -1),
                s.receivedAt + 500);
        assertNull(CloudZusatz.ladeEndeJson(s, s.receivedAt + 1000));
    }

    // ---------------------------------------------------------------- Punkte 2, 5, 6, 7: nur roh

    @Test
    public void rohWert_minusEinsUnd255SindNull() {
        assertEquals(JSONObject.NULL, CloudZusatz.rohWert(-1));
        assertEquals(JSONObject.NULL, CloudZusatz.rohWert(255));
        assertEquals(2, CloudZusatz.rohWert(2));
        assertEquals(0, CloudZusatz.rohWert(0));
    }

    @Test
    public void rohJson_liestRealtimeUndHvac() throws Exception {
        JSONObject vi = new JSONObject().put("sentryStatus", 2).put("upgradeStatus", 0)
                .put("repairModeSwitch", "0");
        JSONObject hvac = new JSONObject().put("frontDefrostStatus", 1).put("electricDefrostStatus", 0)
                .put("wiperHeatStatus", 255);
        JSONObject r = CloudZusatz.rohJson(VehicleCloudSnapshot.fromVehicleInfo(vi, hvac).build());
        assertEquals(2, r.getInt("wachmodus_roh"));
        assertEquals(0, r.getInt("update_roh"));
        assertEquals("Text \"0\" wie bei pyBYD", 0, r.getInt("werkstattmodus_roh"));
        assertEquals(1, r.getInt("entfrosten_vorne_roh"));
        assertEquals(0, r.getInt("entfrosten_hinten_roh"));
        assertTrue("255 = kein Wert", r.isNull("wischerheizung_roh"));
    }

    @Test
    public void rohJson_ohneSnapshotAllesNull_undKeineDeutung() throws Exception {
        JSONObject r = CloudZusatz.rohJson(null);
        for (String n : CloudZusatz.ROH_NAMEN) {
            assertTrue(n, r.isNull(n));
            assertTrue("Roh-Felder enden auf _roh", n.endsWith("_roh"));
        }
        // keine gedeuteten Felder („an“, „aktiv“, „hinweis“) neben den Rohwerten
        JSONObject voll = CloudZusatz.rohJson(snap(new JSONObject().put("sentryStatus", 2)));
        for (java.util.Iterator<String> it = voll.keys(); it.hasNext(); ) {
            String k = it.next();
            assertTrue(k, k.endsWith("_roh") || k.equals("stand"));
        }
    }

    @Test
    public void protokoll_nurBeiAenderung() throws Exception {
        VehicleCloudSnapshot a = snap(new JSONObject().put("sentryStatus", 2).put("upgradeStatus", 0));
        String erste = CloudZusatz.protokolliereRoh(a);
        assertNotNull(erste);
        assertTrue(erste.contains("wachmodus_roh=2"));
        assertTrue(erste.contains("Bedeutung offen"));
        assertNull("gleiche Werte → keine neue Zeile", CloudZusatz.protokolliereRoh(
                snap(new JSONObject().put("sentryStatus", 2).put("upgradeStatus", 0))));
        String dritte = CloudZusatz.protokolliereRoh(
                snap(new JSONObject().put("sentryStatus", 4).put("upgradeStatus", 0)));
        assertNotNull(dritte);
        assertTrue(dritte.contains("wachmodus_roh=4"));
        assertNull(CloudZusatz.protokolliereRoh(null));
    }

    @Test
    public void launcherBlock_nurBelegteWerte_keineRohfelder() throws Exception {
        VehicleCloudSnapshot s = snap(new JSONObject().put("evSocLimit", 90).put("sentryStatus", 2)
                .put("upgradeStatus", 1).put("repairModeSwitch", 1).put("chargeEndHour", -1).put("chargeEndMinute", -1));
        JSONObject l = CloudZusatz.launcherBlock(s, new JSONObject().put("selbstSchnitt", 18.2).put("modellSchnitt", 16.1),
                true, s.receivedAt + 5);
        assertEquals(90, l.getInt("ladeziel"));
        assertTrue("−1 = kein Ladeende", l.isNull("ladeEnde"));
        assertEquals(18.2, l.getDouble("verbrauchWoche"), 0.0);
        assertEquals(16.1, l.getDouble("verbrauchModell"), 0.0);
        assertEquals(FahrzeugBild.API_PFAD, l.getString("fahrzeugBild"));
        String text = l.toString();
        assertFalse("keine Roh-Felder im Launcher", text.contains("_roh"));
        assertFalse(text.contains("wachmodus") || text.contains("werkstatt") || text.contains("update")
                || text.contains("entfrost") || text.contains("hinweis"));
        JSONObject leer = CloudZusatz.launcherBlock(null, null, false, System.currentTimeMillis());
        assertTrue(leer.isNull("ladeziel") && leer.isNull("verbrauchWoche") && leer.isNull("fahrzeugBild"));
    }

    @Test
    public void apiBlock_enthaeltAlleTeile() throws Exception {
        VehicleCloudSnapshot s = snap(new JSONObject().put("evSocLimit", 100).put("sentryStatus", 2));
        JSONObject woche = new JSONObject().put("selbstSchnitt", 18.5);
        JSONObject b = CloudZusatz.apiBlock(s, woche, true, s.receivedAt + 10);
        assertEquals(100, b.getJSONObject("ladeziel").getInt("wert"));
        assertTrue(b.isNull("ladeEnde"));
        assertEquals(2, b.getJSONObject("roh").getInt("wachmodus_roh"));
        assertEquals(18.5, b.getJSONObject("energieWoche").getDouble("selbstSchnitt"), 0.0);
        assertEquals(FahrzeugBild.API_PFAD, b.getString("fahrzeugBild"));

        JSONObject leer = CloudZusatz.apiBlock(null, null, false, System.currentTimeMillis());
        assertTrue(leer.isNull("ladeziel"));
        assertTrue(leer.isNull("energieWoche"));
        assertTrue(leer.isNull("fahrzeugBild"));
    }
}
