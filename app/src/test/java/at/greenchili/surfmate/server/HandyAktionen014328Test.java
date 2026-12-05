package at.greenchili.surfmate.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.auth.Kopplungen;
import at.greenchili.surfmate.byd.BydDataCollector;
import at.greenchili.surfmate.byd.routing.CloudPowerGate;
import at.greenchili.surfmate.byd.routing.VehicleCommandRouter;
import at.greenchili.surfmate.handy.HandySignatur;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;

/**
 * 0.1.43.28 (03.12.): neue Handy-Aktionen komfort, fenster, kofferraum, ladegrenze – je erlaubt und verboten.
 * Nichts davon erreicht in diesem Test ein Auto: Router, Fenster- und Komfortweg sind nachgebaut.
 */
public class HandyAktionen014328Test {

    final List<VehicleCommandRouter.VehicleCommand> befehle = new ArrayList<>();
    final List<String> komfortBodies = new ArrayList<>();
    final List<String> fensterBodies = new ArrayList<>();
    final List<String> telegram = new ArrayList<>();
    boolean autoAus = true;
    boolean imStand = true;
    int[] bereich = {50, 100};
    long jetzt = 1_800_000_000_000L;
    Kopplungen kopplungen;
    final JSONArray[] gespeichert = {new JSONArray()};
    HandyApiHandler.Umgebung vorher;
    JSONObject aktionen;

    @Before
    public void auf() throws Exception {
        vorher = HandyApiHandler.umgebung;
        kopplungen = new Kopplungen(new Kopplungen.Speicher() {
            public JSONArray lade() { return gespeichert[0]; }
            public boolean speichere(JSONArray g) { gespeichert[0] = g; return true; }
        });
        HandyApiHandler.kopplungen = kopplungen;
        Kopplungen.bakeCipherFuerTest(s -> "ENC:" + s, s -> s.startsWith("ENC:") ? s.substring(4) : "");
        aktionen = new JSONObject().put("aufsperren", true);
        at.greenchili.surfmate.byd.routing.FahrzeugAktionen.fuerTest(
                new JSONObject().put("fahrzeugAktionen", aktionen), () -> jetzt);
        HandyApiHandler.umgebung = new HandyApiHandler.Umgebung() {
            public VehicleCommandRouter.CommandResult ausfuehren(VehicleCommandRouter.VehicleCommand cmd) {
                befehle.add(cmd);
                return VehicleCommandRouter.CommandResult.success(VehicleCommandRouter.Path.SDK, "ok", 5);
            }
            public CloudPowerGate.Decision gate(String befehl) {
                return CloudPowerGate.evaluate(befehl, autoAus ? 0 : 2, jetzt - 1_000, true, !autoAus, jetzt);
            }
            public int echo(String aktion) { return BydDataCollector.ECHO_UNBEKANNT; }
            public void telegram(String key, Object... args) { telegram.add(key + Arrays.toString(args)); }
            public String pushAnlegen(String e, byte[] p, byte[] a, String l) { return null; }
            public void pushEntfernen(String id) { }
            public long jetzt() { return jetzt; }
            public Object[] komfort(String body, long j) throws Exception {
                komfortBodies.add(body);
                return new Object[]{200, new JSONObject().put("ok", true).put("aktion", new JSONObject(body).getString("aktion"))
                        .put("ausgang", "success").put("weg", "sdk")};
            }
            public Object[] fenster(String body, long j) {
                fensterBodies.add(body);
                try {
                    JSONObject b = new JSONObject(body);
                    return new Object[]{200, new JSONObject().put("ok", true).put("fenster", b.getString("fenster"))
                            .put("ziel", b.getString("ziel")).put("ausgang", "success").put("weg", "sdk")};
                } catch (Exception e) {
                    return new Object[]{500, new JSONObject()};
                }
            }
            public boolean imStand() { return imStand; }
            public int[] ladegrenzeBereich() { return bereich; }
        };
    }

    @After
    public void ab() {
        HandyApiHandler.umgebung = vorher;
        HandyApiHandler.kopplungen = null;
        Kopplungen.bakeCipherFuerTest(null, null);
        at.greenchili.surfmate.byd.routing.FahrzeugAktionen.fuerTest(null);
    }

    String handy(String... rechte) {
        String k = kopplungen.anlegen("Pixel", Kopplungen.ART_HANDY, jetzt);
        kopplungen.rechteSetzen(k, Arrays.asList(rechte));
        return k;
    }

    JSONObject aktion(String kid, JSONObject body) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        HandyApiHandler.handle("POST", "/api/handy/v1/aktion", body.toString(), out, kid);
        String a = new String(out.toByteArray(), StandardCharsets.UTF_8);
        return new JSONObject(a.substring(a.indexOf("\r\n\r\n") + 4));
    }

    static KeyPair paar() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        return g.generateKeyPair();
    }

    static JSONObject signatur(KeyPair p, String zweck, String kid, long zeit, String nonce) throws Exception {
        Signature s = Signature.getInstance("SHA256withECDSA");
        s.initSign(p.getPrivate());
        s.update(HandySignatur.nachricht(zweck, kid, zeit, nonce).getBytes(StandardCharsets.UTF_8));
        return new JSONObject().put("zeit", zeit).put("nonce", nonce).put("sig", Base64.getEncoder().encodeToString(s.sign()));
    }

    // ------------------------------------------------------------------ Rechte-Tabelle

    @Test
    public void rechteTabelleEineQuelle() {
        assertEquals("klima", WebSitzungRechte.fuerHandyAktion("komfort"));
        assertEquals("fenster", WebSitzungRechte.fuerHandyAktion("fenster"));
        assertEquals("aufsperren", WebSitzungRechte.fuerHandyAktion("kofferraum"));
        assertEquals("laden", WebSitzungRechte.fuerHandyAktion("ladegrenze"));
        // Hupe und Alarm bekommen keinen neuen Weg
        assertEquals(null, WebSitzungRechte.fuerHandyAktion("hupe"));
        assertEquals(null, WebSitzungRechte.fuerHandyAktion("alarm"));
        // Fenster ist Fahrzeug-Aktion: nur das Display vergibt es, nie automatisch
        assertTrue(Kopplungen.RECHTE.contains(Kopplungen.RECHT_FENSTER));
        assertTrue(Kopplungen.NUR_DISPLAY_RECHTE.contains(Kopplungen.RECHT_FENSTER));
        assertFalse(Kopplungen.BESITZER_BUENDEL.contains(Kopplungen.RECHT_FENSTER));
        String neu = kopplungen.anlegen("Neu", Kopplungen.ART_HANDY, jetzt);
        assertFalse("neue Kopplung ohne Fenster", kopplungen.hatRecht(neu, "fenster"));
        // Die Web-Sitzung bleibt bei Fenster „nie“
        assertEquals(WebSitzungRechte.NIE, WebSitzungRechte.noetig("POST", "/api/vehicle/window"));
    }

    // ------------------------------------------------------------------ Komfort

    @Test
    public void komfortNurMitKlimaUndNurDieListe() throws Exception {
        String ohne = handy("push");
        assertEquals("nicht_erlaubt", aktion(ohne, new JSONObject().put("aktion", "komfort").put("was", "lenkrad")).getString("grund"));
        assertTrue(komfortBodies.isEmpty());
        String k = handy("klima");
        JSONObject r = aktion(k, new JSONObject().put("aktion", "komfort").put("was", "lenkrad"));
        assertTrue(r.toString(), r.getBoolean("ok"));
        assertEquals("lenkrad", r.getString("was"));
        assertEquals("lenkrad", new JSONObject(komfortBodies.get(0)).getString("aktion"));
        for (String was : new String[]{"entfrosten_vorn_an", "lueftung_fahrer", "umluft", "luft_hoch"}) {
            jetzt += 60_000;
            assertTrue(was, aktion(k, new JSONObject().put("aktion", "komfort").put("was", was)).getBoolean("ok"));
        }
        // Klima an/aus nie über komfort (die haben ihr eigenes Tor), unbekannte Namen nie
        for (String was : new String[]{"an", "aus", "hupe", "fenster", "", "lenkrad;aus"}) {
            jetzt += 60_000;
            assertEquals(was, "werte", aktion(k, new JSONObject().put("aktion", "komfort").put("was", was)).getString("grund"));
        }
        assertEquals(5, komfortBodies.size());
        assertTrue(befehle.isEmpty());
    }

    // ------------------------------------------------------------------ Fenster

    @Test
    public void fensterRechtStandUndRueckfrage() throws Exception {
        String ohne = handy("klima", "aufsperren");
        assertEquals("nicht_erlaubt", aktion(ohne, new JSONObject().put("aktion", "fenster").put("fenster", "vl").put("ziel", "zu")).getString("grund"));
        String k = handy("fenster");
        // Öffnen braucht die Rückfrage
        assertEquals("aktion_bestaetigen", aktion(k, new JSONObject().put("aktion", "fenster").put("fenster", "vl").put("ziel", "auf")).getString("grund"));
        assertTrue(fensterBodies.isEmpty());
        // Schließen ohne Rückfrage
        jetzt += 60_000;
        assertTrue(aktion(k, new JSONObject().put("aktion", "fenster").put("fenster", "vl").put("ziel", "zu")).getBoolean("ok"));
        jetzt += 60_000;
        JSONObject r = aktion(k, new JSONObject().put("aktion", "fenster").put("fenster", "dach").put("ziel", "auf").put("bestaetigt", true));
        assertTrue(r.getBoolean("ok"));
        assertEquals("dach", r.getString("fenster"));
        // nicht im Stand: nichts geht raus, auch Schließen nicht
        imStand = false;
        jetzt += 60_000;
        assertEquals("nicht_im_stand", aktion(k, new JSONObject().put("aktion", "fenster").put("fenster", "vr").put("ziel", "zu")).getString("grund"));
        assertEquals(2, fensterBodies.size());
        // nur bekannte Fenster und Ziele
        imStand = true;
        for (String[] f : new String[][]{{"kofferraum", "auf"}, {"vl", "halb"}, {"", ""}}) {
            jetzt += 60_000;
            assertEquals("werte", aktion(k, new JSONObject().put("aktion", "fenster").put("fenster", f[0]).put("ziel", f[1]).put("bestaetigt", true)).getString("grund"));
        }
        assertEquals(2, fensterBodies.size());
    }

    /** 0.1.43.30 Handy-App komplett: Sammelknopf „alle“ (auf, zu, spalt) wie am Launcher, Öffnen und Spalt mit Rückfrage. */
    @Test
    public void fensterAlleMitRueckfrage() throws Exception {
        String k = handy("fenster");
        for (String z : new String[]{"auf", "spalt"}) {
            jetzt += 60_000;
            assertEquals(z, "aktion_bestaetigen", aktion(k, new JSONObject().put("aktion", "fenster").put("fenster", "alle").put("ziel", z)).getString("grund"));
        }
        assertTrue(fensterBodies.isEmpty());
        jetzt += 60_000;
        assertTrue(aktion(k, new JSONObject().put("aktion", "fenster").put("fenster", "alle").put("ziel", "zu")).getBoolean("ok"));
        jetzt += 60_000;
        JSONObject r = aktion(k, new JSONObject().put("aktion", "fenster").put("fenster", "alle").put("ziel", "spalt").put("bestaetigt", true));
        assertTrue(r.getBoolean("ok"));
        assertEquals("alle", r.getString("fenster"));
        assertEquals(2, fensterBodies.size());
        // „spalt“ nur beim Sammelknopf, „halb“ nie
        for (String[] f : new String[][]{{"vl", "spalt"}, {"alle", "halb"}, {"dach", "spalt"}}) {
            jetzt += 60_000;
            assertEquals("werte", aktion(k, new JSONObject().put("aktion", "fenster").put("fenster", f[0]).put("ziel", f[1]).put("bestaetigt", true)).getString("grund"));
        }
        // ohne Recht nichts, nicht im Stand nichts
        String ohne = handy("klima");
        jetzt += 60_000;
        assertEquals("nicht_erlaubt", aktion(ohne, new JSONObject().put("aktion", "fenster").put("fenster", "alle").put("ziel", "zu")).getString("grund"));
        imStand = false;
        jetzt += 60_000;
        assertEquals("nicht_im_stand", aktion(k, new JSONObject().put("aktion", "fenster").put("fenster", "alle").put("ziel", "zu")).getString("grund"));
        assertEquals(2, fensterBodies.size());
    }

    // ------------------------------------------------------------------ Kofferraum

    @Test
    public void kofferraumNurSigniertMitEigenemZweck() throws Exception {
        KeyPair p = paar();
        String ohne = handy("klima", "fenster");
        kopplungen.schluesselMelden(ohne, Base64.getEncoder().encodeToString(p.getPublic().getEncoded()), "android", "Pixel");
        assertEquals("nicht_erlaubt", aktion(ohne, new JSONObject().put("aktion", "kofferraum").put("bestaetigt", true)
                .put("signatur", signatur(p, "kofferraum", ohne, jetzt, "n000000000000001"))).getString("grund"));

        String k = handy("aufsperren");
        kopplungen.schluesselMelden(k, Base64.getEncoder().encodeToString(p.getPublic().getEncoded()), "android", "Pixel");
        // ohne Rückfrage nichts
        assertEquals("aktion_bestaetigen", aktion(k, new JSONObject().put("aktion", "kofferraum")
                .put("signatur", signatur(p, "kofferraum", k, jetzt, "n000000000000002"))).getString("grund"));
        // eine Aufsperr-Signatur gilt nie für den Kofferraum
        jetzt += 11 * 60_000;   // strenges Ratenlimit wie Aufsperren (3 je 10 min)
        assertEquals("signatur", aktion(k, new JSONObject().put("aktion", "kofferraum").put("bestaetigt", true)
                .put("signatur", signatur(p, "aufsperren", k, jetzt, "n000000000000003"))).getString("grund"));
        assertTrue(befehle.isEmpty());
        // nicht im Stand: nichts
        imStand = false;
        jetzt += 11 * 60_000;   // strenges Ratenlimit wie Aufsperren (3 je 10 min)
        assertEquals("nicht_im_stand", aktion(k, new JSONObject().put("aktion", "kofferraum").put("bestaetigt", true)
                .put("signatur", signatur(p, "kofferraum", k, jetzt, "n000000000000004"))).getString("grund"));
        imStand = true;
        // Schalter Aufsperren aus: nichts
        aktionen.put("aufsperren", false);
        jetzt += 11 * 60_000;   // strenges Ratenlimit wie Aufsperren (3 je 10 min)
        assertEquals("aktion_aus", aktion(k, new JSONObject().put("aktion", "kofferraum").put("bestaetigt", true)
                .put("signatur", signatur(p, "kofferraum", k, jetzt, "n000000000000005"))).getString("grund"));
        aktionen.put("aufsperren", true);
        // richtig: genau ein TrunkOpen, Telegram
        jetzt += 11 * 60_000;   // strenges Ratenlimit wie Aufsperren (3 je 10 min)
        JSONObject r = aktion(k, new JSONObject().put("aktion", "kofferraum").put("bestaetigt", true)
                .put("signatur", signatur(p, "kofferraum", k, jetzt, "n000000000000006")));
        assertTrue(r.toString(), r.getBoolean("ok"));
        assertEquals(1, befehle.size());
        assertTrue(befehle.get(0) instanceof VehicleCommandRouter.TrunkOpenCommand);
        assertTrue(telegram.toString(), telegram.get(telegram.size() - 1).startsWith("handy.kofferraum_ok"));
        // dieselbe Nonce nie zweimal
        jetzt += 11 * 60_000;   // strenges Ratenlimit wie Aufsperren (3 je 10 min)
        assertEquals("signatur_nonce", aktion(k, new JSONObject().put("aktion", "kofferraum").put("bestaetigt", true)
                .put("signatur", signatur(p, "kofferraum", k, jetzt, "n000000000000006"))).getString("grund"));
        assertEquals(1, befehle.size());
    }

    // ------------------------------------------------------------------ Ladegrenze

    @Test
    public void ladegrenzeNurImBydBereich() throws Exception {
        String ohne = handy("klima", "wallbox");
        assertEquals("nicht_erlaubt", aktion(ohne, new JSONObject().put("aktion", "ladegrenze").put("prozent", 80)).getString("grund"));
        String k = handy("laden");
        bereich = new int[]{70, 100};
        for (Object p : new Object[]{60, 101, 49, "80", 80.5, -1}) {
            jetzt += 60_000;
            assertEquals(String.valueOf(p), "werte", aktion(k, new JSONObject().put("aktion", "ladegrenze").put("prozent", p)).getString("grund"));
        }
        assertTrue(befehle.isEmpty());
        jetzt += 60_000;
        JSONObject r = aktion(k, new JSONObject().put("aktion", "ladegrenze").put("prozent", 80));
        assertTrue(r.toString(), r.getBoolean("ok"));
        assertEquals(80, r.getInt("prozent"));
        assertEquals(1, befehle.size());
        assertEquals(80, ((VehicleCommandRouter.ChargeCapPercentCommand) befehle.get(0)).percent);
        // ein kaputter Bereich vom Auto öffnet nie mehr als 50–100
        bereich = new int[]{10, 120};
        jetzt += 60_000;
        assertEquals("werte", aktion(k, new JSONObject().put("aktion", "ladegrenze").put("prozent", 30)).getString("grund"));
    }

    // ------------------------------------------------------------------ Statistik lesen

    @Test
    public void statistikNurHandyUndOhneFahrtenbuch() {
        assertFalse(ExternGuard.blocks("GET", "/api/trips/verbrauch-temperatur?tage=365", "handy"));
        assertFalse(ExternGuard.blocks("GET", "/api/trips/standverlust?tage=90", "handy"));
        assertTrue("Cockpit nicht", ExternGuard.blocks("GET", "/api/trips/verbrauch-temperatur", "cockpit"));
        assertTrue("nie schreibend", ExternGuard.blocks("POST", "/api/trips/standverlust", "handy"));
        assertTrue("BYD-Fahrtenbuch bleibt im Auto", ExternGuard.blocks("GET", "/api/trips/byd-verbrauch", "handy"));
    }
}
