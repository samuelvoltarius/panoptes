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
}
