package at.greenchili.surfmate.ladeplan;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.byd.BydVehicleData;
import at.greenchili.surfmate.byd.routing.VehicleCommandRouter.CommandResult;
import at.greenchili.surfmate.byd.routing.VehicleCommandRouter.Path;

import org.json.JSONObject;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

/** 0.1.43.57 „Akku warm zur Abfahrt“: Ablauf mit nachgestelltem Auto; es geht kein Befehl hinaus. */
public class AbfahrtAkkuTest {

    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    static final ZoneId WIEN = ZoneId.of("Europe/Vienna");
    /** Mittwoch 28.10.2026, Abfahrt Werktag 07:30, Start 07:00. */
    static final long ABFAHRT = ZonedDateTime.of(2026, 10, 28, 7, 30, 0, 0, WIEN).toInstant().toEpochMilli();
    static final long START = ABFAHRT - 30 * 60_000L;
    static final long MIN = 60_000L;

    long jetzt = START - 5 * MIN;
    int power = 0, gun = 2;
    double temp = 3, soc = 60;
    boolean tempSteht;
    CommandResult einAntwort, ausAntwort;
    AbfahrtAkku.Rueck rueck;
    String kann = "ja";
    int fragen, meldungen;
    final List<String> gesendet = new ArrayList<>();
    JSONObject s;
    File datei;
    AbfahrtAkku a;

    @Before
    public void setUp() throws Exception {
        datei = new File(tmp.getRoot(), "abfahrt_akku.json");
        einAntwort = ausAntwort = CommandResult.success(Path.CLOUD, "", 1);
        s = LadeplanDienst.standard();
        s.getJSONObject("akkuwarm").put("an", true);
        s.getJSONObject("abfahrt").getJSONObject("werktag").put("an", true).put("zeit", "07:30").put("ziel", 80);
        a = neu();
    }

    AbfahrtAkku neu() {
        return new AbfahrtAkku(datei, new AbfahrtAkku.Umgebung() {
            @Override public long jetzt() { return jetzt; }
            @Override public BydVehicleData auto() {
                return new BydVehicleData.Builder().powerLevel(power, jetzt - 10_000).socPercent(soc).chargingGunState(gun)
                        .avgCellTempC(temp).cellTempAtMs(tempSteht ? 1000 : jetzt - 5_000).build();
            }
            @Override public CommandResult heizen(boolean an) {
                gesendet.add(an ? "ein" : "aus");
                return an ? einAntwort : ausAntwort;
            }
            @Override public AbfahrtAkku.Rueck rueck() { return rueck; }
            @Override public void nachfragen() { fragen++; }
            @Override public String kann() { return kann; }
            @Override public void meldeHeiztNoch() { meldungen++; }
        });
    }

    /** Takte im Minutenabstand bis einschließlich {@code ziel}. */
    void bis(long ziel) throws Exception {
        while (jetzt < ziel) {
            jetzt += MIN;
            a.takt(s, WIEN, "AT");
        }
    }

    JSONObject letztes() throws Exception {
        return a.vorschau(s, WIEN, "AT").optJSONObject("letztes");
    }

    String ergebnis() throws Exception {
        JSONObject l = letztes();
        return l == null ? null : l.getString("ergebnis");
    }

    String ende() throws Exception {
        JSONObject e = letztes().optJSONObject("ende");
        return e == null ? null : e.getString("grund") + " " + e.getString("ergebnis");
    }

    @Test
    public void abWerkAusSendetNie() throws Exception {
        s.put("akkuwarm", AkkuWarmRegel.standard());
        bis(ABFAHRT + 30 * MIN);
        assertTrue(gesendet.isEmpty());
        assertEquals(0, fragen);
        assertFalse("ohne Schalter entsteht keine Datei", datei.exists());
    }

    @Test
    public void einmalEinUndZurAbfahrtAusBestaetigt() throws Exception {
        bis(START - MIN);
        assertTrue(gesendet.isEmpty());
        bis(START);
        assertEquals("[ein]", gesendet.toString());
        assertEquals("ein", ergebnis());
        assertFalse("noch nicht bestätigt", letztes().has("bestaetigt"));
        rueck = new AbfahrtAkku.Rueck(true, START + 30_000);
        bis(ABFAHRT - MIN);
        assertTrue(letztes().getBoolean("bestaetigt"));
        assertEquals("[ein]", gesendet.toString());
        bis(ABFAHRT);
        assertEquals("[ein, aus]", gesendet.toString());
        assertTrue(a.offen());
        rueck = new AbfahrtAkku.Rueck(false, ABFAHRT + 30_000);
        bis(ABFAHRT + MIN);
        assertEquals("abfahrt aus_bestaetigt", ende());
        bis(ABFAHRT + 60 * MIN);
        assertEquals("[ein, aus]", gesendet.toString());
        assertEquals("mit Rückmeldung keine Abfrage", 0, fragen);
    }

    @Test
    public void ohneRueckmeldungHoechstensZweiFragenJeBefehlUndEhrlich() throws Exception {
        bis(ABFAHRT - MIN);
        assertEquals(2, fragen);
        assertFalse(letztes().has("bestaetigt"));
        bis(ABFAHRT + 30 * MIN);
        assertEquals(4, fragen);
        assertEquals("abfahrt aus_laut_befehl", ende());
        assertEquals("[ein, aus]", gesendet.toString());
    }

    @Test
    public void autoMeldetHeiztNicht() throws Exception {
        bis(START);
        rueck = new AbfahrtAkku.Rueck(false, START + MIN);
        bis(START + 2 * MIN);
        assertFalse("in der Anlaufzeit zählt „aus“ nicht", letztes().has("bestaetigt"));
        rueck = new AbfahrtAkku.Rueck(false, START + 3 * MIN);
        bis(START + 4 * MIN);
        assertFalse(letztes().getBoolean("bestaetigt"));
        rueck = new AbfahrtAkku.Rueck(true, START + 5 * MIN);
        bis(START + 6 * MIN);
        assertTrue("spätere Lesung korrigiert", letztes().getBoolean("bestaetigt"));
    }

    @Test
    public void neustartHeiztNichtDoppeltUndSchaltetAus() throws Exception {
        bis(START);
        a = neu();
        bis(ABFAHRT);
        assertEquals("[ein, aus]", gesendet.toString());
    }

    @Test
    public void unklaresErgebnisWirdTrotzdemAusgeschaltet() throws Exception {
        einAntwort = CommandResult.failed(Path.CLOUD, "", 1, null);
        bis(ABFAHRT);
        assertEquals("[ein, aus]", gesendet.toString());
        assertEquals("unbestaetigt", ergebnis());
    }

    @Test
    public void kannNichtUndNichtBekanntEhrlich() throws Exception {
        einAntwort = CommandResult.notSupported("");
        kann = "nein";
        bis(START);
        assertEquals("kann_nicht", ergebnis());
        assertFalse(a.offen());
        bis(ABFAHRT + 5 * MIN);
        assertEquals("nichts auszuschalten", "[ein]", gesendet.toString());
        assertEquals("kann_unbekannt", AbfahrtAkku.startErgebnis(CommandResult.notSupported(""), "unbekannt"));
        assertEquals("unbestaetigt", AbfahrtAkku.startErgebnis(null, "ja"));
    }

    @Test
    public void autoWirdGestartetAusErstNachDemAbstellen() throws Exception {
        bis(START + 10 * MIN);
        power = 2;
        bis(ABFAHRT + 40 * MIN);
        assertEquals("bei Auto an kein Befehl", "[ein]", gesendet.toString());
        assertTrue(a.offen());
        a = neu();
        power = 0;
        bis(ABFAHRT + 41 * MIN);
        assertEquals("[ein, aus]", gesendet.toString());
    }

    @Test
    public void nachDerFahrtSchonAusSendetNichts() throws Exception {
        bis(START + 10 * MIN);
        power = 2;
        bis(ABFAHRT + 40 * MIN);
        power = 0;
        rueck = new AbfahrtAkku.Rueck(false, jetzt);
        bis(ABFAHRT + 41 * MIN);
        assertEquals("[ein]", gesendet.toString());
        assertEquals("abfahrt aus_bestaetigt", ende());
    }

    @Test
    public void ausschaltenBegrenztWiederholtDannMeldung() throws Exception {
        ausAntwort = CommandResult.failed(Path.CLOUD, "", 1, null);
        bis(ABFAHRT + 120 * MIN);
        assertEquals(1 + AbfahrtAkku.MAX_AUS, gesendet.size());
        assertEquals("abfahrt aus_fehler", ende());
        assertEquals(1, meldungen);
        assertFalse(a.offen());
    }

    @Test
    public void autoHeiztNachAusWeiterDannNochmal() throws Exception {
        bis(ABFAHRT);
        rueck = new AbfahrtAkku.Rueck(true, ABFAHRT + 3 * MIN);
        bis(ABFAHRT + 10 * MIN);
        assertTrue(gesendet.toString(), gesendet.size() >= 3);
    }

    @Test
    public void warmGenugUndSchalterAusBeendenFrueher() throws Exception {
        bis(START);
        temp = 7;
        bis(START + 5 * MIN);
        temp = 11.5;
        bis(START + 10 * MIN);
        temp = 16;
        bis(START + 15 * MIN);
        temp = 20.5;
        bis(START + 18 * MIN);
        assertEquals("[ein, aus]", gesendet.toString());
    }

    @Test
    public void schalterAusBeendet() throws Exception {
        bis(START);
        s.getJSONObject("akkuwarm").put("an", false);
        bis(START + MIN);
        assertEquals("[ein, aus]", gesendet.toString());
    }

    @Test
    public void vonHandEingeschaltetBleibt() throws Exception {
        rueck = new AbfahrtAkku.Rueck(true, START - MIN);
        bis(ABFAHRT + 5 * MIN);
        assertEquals("heizt_schon", ergebnis());
        assertTrue(gesendet.isEmpty());
    }

    @Test
    public void keineStartsOhneBelege() throws Exception {
        tempSteht = true;   // Temperatur steht seit Stunden
        bis(START + 4 * MIN);
        assertNull(ergebnis());
        bis(START + 5 * MIN);
        assertEquals("temperatur_unbekannt", ergebnis());
        tempSteht = false;
        bis(ABFAHRT + 5 * MIN);
        assertTrue(gesendet.isEmpty());
    }

    @Test
    public void autoAnBeimStart() throws Exception {
        power = 2;
        bis(START);
        assertEquals("auto_an", ergebnis());
        assertTrue(gesendet.isEmpty());
    }

    @Test
    public void besetztWirdWiederholtOhneFalschesErgebnis() throws Exception {
        einAntwort = CommandResult.rateLimited("", 1);
        bis(START + MIN);
        assertEquals("[ein, ein]", gesendet.toString());
        assertNull("noch kein Ergebnis", ergebnis());
        einAntwort = CommandResult.success(Path.CLOUD, "", 1);
        bis(START + 5 * MIN);
        assertEquals("[ein, ein, ein]", gesendet.toString());
        assertEquals("ein", ergebnis());
    }

    @Test
    public void nichtSpeicherbarStartetNicht() throws Exception {
        datei = new File(new File(tmp.getRoot(), "fehlt"), "x.json");
        a = neu();
        bis(ABFAHRT);
        assertTrue(gesendet.isEmpty());
        assertEquals("fehler", ergebnis());
    }

    @Test
    public void zuSpaet() throws Exception {
        jetzt = ABFAHRT - 3 * MIN;
        bis(ABFAHRT - 2 * MIN);
        assertEquals("zu_spaet", ergebnis());
        assertTrue(gesendet.isEmpty());
    }
}
