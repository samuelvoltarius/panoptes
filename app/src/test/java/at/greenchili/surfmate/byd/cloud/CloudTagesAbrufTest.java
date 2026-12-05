package at.greenchili.surfmate.byd.cloud;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * 0.1.43.25 Punkte 1 und 8: höchstens einmal am Tag, Fehler zählen als Versuch, alter Stand bleibt, Bild nur einmal,
 * nur unter byd.auto. Ablage nur im Testordner (kein /storage, kein Datenordner des Autos), kein Netz.
 */
public class CloudTagesAbrufTest {

    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    private static final long T0 = 1_800_000_000_000L;
    private static final String BILD_URL = "https://yunservice-storage-eu-gcp.byd.auto/autoPic/prod/x_0.png";
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 0, 0, 0, 13, 1, 2, 3};

    /** Attrappe fürs Netz: zählt Aufrufe, kann scheitern. */
    static final class Netz implements CloudTagesAbruf.Netz {
        int energie, meta, bild;
        final List<String> modelle = new ArrayList<>();
        boolean energieWirft, bildWirft;
        byte[] bildDaten = PNG;
        String[] metaAntwort = {"BYD DOLPHIN SURF", BILD_URL};
        double ersterTag = 22.3;

        @Override public JSONObject energie(String modellName) throws IOException {
            energie++;
            modelle.add(modellName);
            if (energieWirft) throw new IOException("6024");
            try {
                return new JSONObject()
                        .put("selfGraph", new JSONObject().put("energyConsumptionUnit", "kW·h/100km")
                                .put("energyConsumption", new JSONArray(new double[] {ersterTag, 0, 18.5, 0, 0, 17.3, 19.4})))
                        .put("autoModelGraph", new JSONObject().put("energyConsumptionUnit", "kW·h/100km")
                                .put("energyConsumption", new JSONArray(new double[] {16, 16.1, 16.2, 16.2, 16.1, 16.1, 16.1})));
            } catch (Exception e) {
                throw new IOException(e);
            }
        }

        @Override public String[] fahrzeugMeta() {
            meta++;
            return metaAntwort;
        }

        @Override public byte[] bild(String url) throws IOException {
            bild++;
            if (bildWirft) throw new IOException("offline");
            return bildDaten;
        }
    }

    @Before
    public void vorher() {
        CloudTagesAbruf.vergissMeta();
    }

    @After
    public void nachher() {
        CloudTagesAbruf.vergissMeta();
    }

    @Test
    public void hoechstensEinmalAmTag() throws Exception {
        CloudTagesAbruf t = new CloudTagesAbruf(tmp.getRoot());
        Netz n = new Netz();
        assertTrue(t.faellig(T0));
        t.abrufen(n, T0);
        assertEquals(1, n.energie);
        assertEquals("Modellname aus der Fahrzeugliste", "BYD DOLPHIN SURF", n.modelle.get(0));
        t.abrufen(n, T0 + 60_000L);
        t.abrufen(n, T0 + CloudTagesAbruf.TAG_MS - 1);
        assertEquals(1, n.energie);
        assertFalse(t.faellig(T0 + 1000));
        t.abrufen(n, T0 + CloudTagesAbruf.TAG_MS);
        assertEquals(2, n.energie);
        assertEquals("Fahrzeugliste nur einmal", 1, n.meta);

        JSONObject w = t.kurve(T0 + CloudTagesAbruf.TAG_MS);
        assertEquals(4, w.getInt("tageMitFahrt"));
        assertEquals(16.1, w.getDouble("modellSchnitt"), 0.0);
    }

    @Test
    public void fehlerZaehltAlsVersuch_alterStandBleibt() throws Exception {
        CloudTagesAbruf t = new CloudTagesAbruf(tmp.getRoot());
        Netz n = new Netz();
        t.abrufen(n, T0);
        assertEquals(22.3, t.kurve(T0).getJSONArray("selbst").getDouble(0), 0.0);

        n.energieWirft = true;
        t.abrufen(n, T0 + CloudTagesAbruf.TAG_MS);
        assertEquals(2, n.energie);
        t.abrufen(n, T0 + CloudTagesAbruf.TAG_MS + 3_600_000L);
        assertEquals("kein zweiter Versuch am selben Tag", 2, n.energie);
        assertEquals("alter Stand bleibt", 22.3,
                t.kurve(T0 + CloudTagesAbruf.TAG_MS).getJSONArray("selbst").getDouble(0), 0.0);
    }

    @Test
    public void standUeberlebtNeustart_undKurveVerfaellt() throws Exception {
        CloudTagesAbruf t = new CloudTagesAbruf(tmp.getRoot());
        Netz n = new Netz();
        t.abrufen(n, T0);
        CloudTagesAbruf neu = new CloudTagesAbruf(tmp.getRoot());
        assertNotNull(neu.kurve(T0 + 1000));
        neu.abrufen(n, T0 + 1000);
        assertEquals("Versuch aus der Datei gilt", 1, n.energie);
        assertNull("älter als 8 Tage", neu.kurve(T0 + CloudTagesAbruf.KURVE_MAX_ALTER_MS + 1));
    }

    @Test
    public void bildEinmal_undBeiFehlerBleibtAltes() throws Exception {
        CloudTagesAbruf t = new CloudTagesAbruf(tmp.getRoot());
        Netz n = new Netz();
        t.abrufen(n, T0);
        assertEquals(1, n.bild);
        assertTrue(t.bildDa());
        Object[] b = t.bild();
        assertArrayEquals(PNG, (byte[]) b[0]);
        assertEquals("image/png", b[1]);

        t.abrufen(n, T0 + 2 * CloudTagesAbruf.TAG_MS);
        assertEquals("gleiche Adresse → nicht nochmal", 1, n.bild);

        // neue Adresse, aber Download scheitert: altes Bild bleibt
        CloudTagesAbruf.merkeMeta(null, BILD_URL.replace("x_0", "y_0"));
        n.bildWirft = true;
        t.abrufen(n, T0 + 3 * CloudTagesAbruf.TAG_MS);
        assertEquals(2, n.bild);
        assertArrayEquals(PNG, (byte[]) t.bild()[0]);
        t.abrufen(n, T0 + 3 * CloudTagesAbruf.TAG_MS + 1000);
        assertEquals("Fehler: erst am nächsten Tag wieder", 2, n.bild);
    }

    @Test
    public void keinBildOhneErlaubteAdresse_oderOhneBildinhalt() throws Exception {
        CloudTagesAbruf t = new CloudTagesAbruf(tmp.getRoot());
        Netz n = new Netz();
        n.metaAntwort = new String[] {"BYD DOLPHIN SURF", "https://example.com/x.png"};
        t.abrufen(n, T0);
        assertEquals(0, n.bild);
        assertFalse(t.bildDa());

        CloudTagesAbruf t2 = new CloudTagesAbruf(tmp.newFolder("zwei"));
        CloudTagesAbruf.merkeMeta(null, BILD_URL);
        Netz n2 = new Netz();
        n2.bildDaten = "<html>kein Bild</html>".getBytes();
        t2.abrufen(n2, T0);
        assertEquals(1, n2.bild);
        assertFalse(t2.bildDa());
        assertNull(t2.bild());
    }

    @Test
    public void ohneModellnamenTrotzdemKurve_modellbleibtNull() throws Exception {
        CloudTagesAbruf t = new CloudTagesAbruf(tmp.getRoot());
        Netz n = new Netz();
        n.metaAntwort = new String[] {null, null};
        t.abrufen(n, T0);
        assertNull(n.modelle.get(0));
        assertNotNull(t.kurve(T0));
    }

    @Test
    public void legtKeinenOrdnerAn() throws Exception {
        File fehlt = new File(tmp.getRoot(), "gibt-es-nicht");
        CloudTagesAbruf t = new CloudTagesAbruf(fehlt);
        t.abrufen(new Netz(), T0);
        assertFalse(fehlt.exists());
        assertFalse(t.bildDa());
    }

    @Test
    public void metaAusFahrzeuglisteUndConfig() throws Exception {
        String[] m = CloudTagesAbruf.metaAus(new JSONObject().put("outModelType", "").put("modelName", "Dolphin Surf")
                .put("cfPic", new JSONObject().put("picMainUrl", BILD_URL)));
        assertEquals("Dolphin Surf", m[0]);
        assertEquals(BILD_URL, m[1]);
        String[] leer = CloudTagesAbruf.metaAus(null);
        assertNull(leer[0]);
        assertNull(leer[1]);
    }

    // ------------------------------------------------------------------ 0.1.43.30: zweites Bild (picSetUrl)

    private static final String SATZ_URL = "https://yunservice-storage-eu-gcp.byd.auto/autoPic/prod/x_set.png";
    private static final byte[] JPG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 16, 'J', 'F', 'I', 'F', 0, 1, 1};

    @Test
    public void metaAusLiestPicSetUrl_direktUndAusCfPic() throws Exception {
        String[] direkt = CloudTagesAbruf.metaAus(new JSONObject().put("picMainUrl", BILD_URL).put("picSetUrl", SATZ_URL));
        assertEquals(3, direkt.length);
        assertEquals(SATZ_URL, direkt[2]);
        String[] cf = CloudTagesAbruf.metaAus(new JSONObject()
                .put("cfPic", new JSONObject().put("picMainUrl", BILD_URL).put("picSetUrl", SATZ_URL)));
        assertEquals(BILD_URL, cf[1]);
        assertEquals(SATZ_URL, cf[2]);
        assertNull(CloudTagesAbruf.metaAus(new JSONObject().put("picMainUrl", BILD_URL))[2]);
        assertNull(CloudTagesAbruf.metaAus(null)[2]);
    }

    @Test
    public void satzWirdGeladen_eigeneDatei_undNurEinmal() throws Exception {
        CloudTagesAbruf t = new CloudTagesAbruf(tmp.getRoot());
        Netz n = new Netz();
        n.metaAntwort = new String[] {"BYD DOLPHIN SURF", BILD_URL, SATZ_URL};
        t.abrufen(n, T0);
        assertEquals("Hauptbild und zweites Bild", 2, n.bild);
        assertTrue(t.bildDa());
        assertTrue(t.satzDa());
        assertTrue(new File(tmp.getRoot(), CloudTagesAbruf.SATZ_DATEI).isFile());
        assertArrayEquals(PNG, (byte[]) t.satz()[0]);
        assertEquals("image/png", t.satz()[1]);
        t.abrufen(n, T0 + 2 * CloudTagesAbruf.TAG_MS);
        assertEquals("gleiche Adressen → nichts nochmal", 2, n.bild);
        // Pfad eigener Weg, nicht extern freigegeben
        assertEquals("/api/vehicle/fahrzeugbild-satz", CloudTagesAbruf.SATZ_API_PFAD);
    }

    @Test
    public void satzNurMitErlaubterAdresseUndEchtemBild() throws Exception {
        CloudTagesAbruf t = new CloudTagesAbruf(tmp.getRoot());
        Netz n = new Netz();
        n.metaAntwort = new String[] {"BYD DOLPHIN SURF", BILD_URL, "http://x.byd.auto/set.png"};
        t.abrufen(n, T0);
        assertEquals("nur das Hauptbild", 1, n.bild);
        assertFalse(t.satzDa());
        assertFalse(t.satzFaellig(T0 + 3 * CloudTagesAbruf.TAG_MS));

        CloudTagesAbruf.vergissMeta();
        CloudTagesAbruf t2 = new CloudTagesAbruf(tmp.newFolder("zwei"));
        CloudTagesAbruf.merkeMeta(null, null, "https://evilbyd.auto/set.png");
        assertFalse(t2.satzFaellig(T0));
        CloudTagesAbruf.merkeMeta(null, null, SATZ_URL);
        assertTrue(t2.satzFaellig(T0));
        Netz n2 = new Netz();
        n2.metaAntwort = new String[] {null, null, SATZ_URL};
        n2.bildDaten = "<html>kein Bild</html>".getBytes();
        t2.abrufen(n2, T0);
        assertFalse(t2.satzDa());
        assertNull(t2.satz());
        t2.abrufen(n2, T0 + 1000);
        assertEquals("Fehler zählt als Versuch: erst am nächsten Tag wieder", 1, n2.bild);
    }

    @Test
    public void satzFehlerLaesstAltesBildStehen_undZuGrossWirdAbgelehnt() throws Exception {
        CloudTagesAbruf t = new CloudTagesAbruf(tmp.getRoot());
        Netz n = new Netz();
        n.bildDaten = JPG;
        n.metaAntwort = new String[] {"BYD DOLPHIN SURF", BILD_URL, SATZ_URL};
        t.abrufen(n, T0);
        assertEquals("image/jpeg", t.satz()[1]);
        CloudTagesAbruf.merkeMeta(null, null, SATZ_URL.replace("x_set", "y_set"));
        n.bildDaten = new byte[FahrzeugBild.MAX_BYTES + 1];
        n.bildDaten[0] = (byte) 0xFF; n.bildDaten[1] = (byte) 0xD8; n.bildDaten[2] = (byte) 0xFF;
        t.abrufen(n, T0 + 2 * CloudTagesAbruf.TAG_MS);
        assertArrayEquals("altes zweites Bild bleibt", JPG, (byte[]) t.satz()[0]);
    }

    @Test
    public void satzNichtInDerOberflaecheUndNichtExtern() throws Exception {
        // Erst nach Sichtung am Auto anzeigen: keine Seite, kein Cloud-Zusatz und keine Extern-Freigabe nennt den Pfad
        String zusatz = new String(java.nio.file.Files.readAllBytes(quelle("app/src/main/java/at/greenchili/surfmate/byd/cloud/CloudZusatz.java")), java.nio.charset.StandardCharsets.UTF_8);
        assertFalse(zusatz.contains("SATZ_API_PFAD") || zusatz.contains("fahrzeugbild-satz"));
        String extern = new String(java.nio.file.Files.readAllBytes(quelle("app/src/main/java/at/greenchili/surfmate/server/ExternGuard.java")), java.nio.charset.StandardCharsets.UTF_8);
        assertFalse(extern.contains("fahrzeugbild-satz"));
        java.nio.file.Path web = quelle("app/src/main/assets/web");
        try (java.util.stream.Stream<java.nio.file.Path> s = java.nio.file.Files.walk(web)) {
            s.filter(java.nio.file.Files::isRegularFile).filter(p -> p.toString().endsWith(".js") || p.toString().endsWith(".html"))
                    .forEach(p -> {
                        try {
                            assertFalse(p.toString(), new String(java.nio.file.Files.readAllBytes(p), java.nio.charset.StandardCharsets.UTF_8)
                                    .contains("fahrzeugbild-satz"));
                        } catch (IOException e) {
                            throw new RuntimeException(e);
                        }
                    });
        }
    }

    private static java.nio.file.Path quelle(String r) {
        java.nio.file.Path p = java.nio.file.Paths.get(r);
        if (!java.nio.file.Files.exists(p)) p = java.nio.file.Paths.get("..").resolve(r);
        return p;
    }
}
