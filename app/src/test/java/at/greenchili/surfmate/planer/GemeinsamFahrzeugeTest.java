package at.greenchili.surfmate.planer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.ui.vehicle.VehicleArt;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Rundgang 08.12. (EINBAU „Auto – surfmate“, V-3): gemeinsame Dateien aus panoptes-gemeinsam 58ce447 unter
 * {@code web/shared/gemeinsam/}. Kopie unverändert (sha256 laut QUELLE.txt), Fahrzeugliste lesbar, alte gespeicherte
 * Namen landen auf derselben Kennung wie bisher, Planer-Profil über {@code varianten[].planer_profil}.
 */
public class GemeinsamFahrzeugeTest {

    static File wurzel() {
        File d = new File("").getAbsoluteFile();
        return new File(d, "app/src/main").isDirectory() ? d : d.getParentFile();
    }

    static File gemeinsam(String name) {
        return new File(wurzel(), "app/src/main/assets/web/shared/gemeinsam/" + name);
    }

    static String lies(File f) throws Exception {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    static FahrzeugKatalog katalog() throws Exception {
        return FahrzeugKatalog.aus(lies(gemeinsam("fahrzeuge.json")));
    }

    @After
    public void aufraeumen() {
        FahrzeugKatalog.standardZuruecksetzen();
    }

    private static String sha(byte[] b) throws Exception {
        StringBuilder s = new StringBuilder();
        for (byte x : MessageDigest.getInstance("SHA-256").digest(b)) s.append(String.format("%02x", x));
        return s.toString();
    }

    @Test
    public void kopieUnveraendertLautQuelle() throws Exception {
        String quelle = lies(gemeinsam("QUELLE.txt"));
        assertTrue(quelle.contains("d3dcfa8"));   // 0.1.43.44: meine-route mit saeule_id/plan_id
        assertTrue(quelle.contains("78ff87c"));   // 0.1.43.56: 13 neue Modelle
        Matcher m = Pattern.compile("(?m)^sha256 ([0-9a-f]{64})  (\\S+)$").matcher(quelle);
        Set<String> dateien = new HashSet<>();
        while (m.find()) {
            File f = gemeinsam(m.group(2));
            assertEquals(m.group(2) + ": sha256 wie QUELLE.txt (nie in der Kopie ändern)", m.group(1),
                    sha(Files.readAllBytes(f.toPath())));
            new JSONObject(lies(f));   // liest sich
            dateien.add(m.group(2));
        }
        assertTrue(dateien.containsAll(Arrays.asList("fahrzeuge.json", "glossar.json", "farben.json",
                "vertraege/auto-planer/auto-zustand.anfrage.json", "vertraege/auto-planer/meine-route.antwort.json",
                "vertraege/auto-planer/mein-faktor.anfrage.json")));
        // jede Datei im Ordner steht in QUELLE.txt
        try (java.util.stream.Stream<java.nio.file.Path> s = Files.walk(gemeinsam("").toPath())) {
            s.filter(Files::isRegularFile).forEach(p -> {
                String rel = gemeinsam("").toPath().relativize(p).toString().replace('\\', '/');
                assertTrue("nicht in QUELLE.txt: " + rel, rel.equals("QUELLE.txt") || dateien.contains(rel));
            });
        }
    }

    @Test
    public void katalogLiestAlleModelleUndAliase() throws Exception {
        FahrzeugKatalog k = katalog();
        JSONArray modelle = new JSONObject(lies(gemeinsam("fahrzeuge.json"))).getJSONArray("modelle");
        for (int i = 0; i < modelle.length(); i++) {
            JSONObject m = modelle.getJSONObject(i);
            String id = m.getString("id");
            assertEquals(id, k.modellId(id));
            assertEquals(id, k.modellId(m.getString("name")));
            JSONArray al = m.getJSONArray("aliase");
            for (int j = 0; j < al.length(); j++) {
                String a = al.getJSONObject(j).getString("name");
                assertEquals("Alias " + a, id, k.modellId(a));
            }
            JSONArray v = m.getJSONArray("varianten");
            for (int j = 0; j < v.length(); j++) {
                JSONObject x = v.getJSONObject(j);
                assertEquals(x.getString("id"), k.varianteId(x.getString("id")));
                assertEquals(id, k.modellVonVariante(x.getString("id")));
                if (!x.isNull("planer_profil")) {
                    String vid = k.varianteId(x.getString("planer_profil"));
                    // Dolphin Comfort/Design teilen ein Profil: dann mehrdeutig, nie geraten
                    assertTrue(x.getString("planer_profil"), vid == null || vid.equals(x.getString("id")));
                }
            }
        }
        assertEquals("seagull", k.modellId("Dolphin Surf"));
        assertEquals("seagull/comfort", k.varianteId("BYD Dolphin Surf Comfort"));
        assertNull("mehrdeutig", k.varianteId("BYD Dolphin 60,4 kWh (Comfort/Design)"));
        assertNull(k.modellId("xyz"));
        assertNull(k.modellId(null));
    }

    /** Heute gespeicherte Namen behalten ihr Bild; mit Liste kommen nur neue Treffer dazu. */
    @Test
    public void vehicleArtBleibtFuerGespeicherteNamenGleich() throws Exception {
        List<String> namen = Arrays.asList("Dolphin Surf", "dolphinsurf", "dolphin-surf", "seagull", "sealu", "seal-u",
                "Seal U", "seal-u-dmi", "sealudmi", "seal", "Seal", "dolphin",
                "atto3", "Atto 3", "atto3-evo", "sealion7", "shark", "han", "__unknown_vehicle__", "", null);
        Map<String, Integer> ohne = new HashMap<>();
        FahrzeugKatalog.setzeStandardFuerTest(null);
        for (String n : namen) ohne.put(n, VehicleArt.INSTANCE.drawableFor(n));
        FahrzeugKatalog.setzeStandardFuerTest(katalog());
        for (String n : namen) assertEquals("unverändert: " + n, ohne.get(n), (Integer) VehicleArt.INSTANCE.drawableFor(n));
        int fallback = VehicleArt.INSTANCE.drawableFor("__unknown_vehicle__");
        // neu erkannt über die gemeinsamen Aliase
        assertEquals(VehicleArt.INSTANCE.drawableFor("seagull"), VehicleArt.INSTANCE.drawableFor("BYD Dolphin Surf"));
        assertEquals(VehicleArt.INSTANCE.drawableFor("seagull"), VehicleArt.INSTANCE.drawableFor("Dolphin Mini"));
        assertEquals(VehicleArt.INSTANCE.drawableFor("seal-u"), VehicleArt.INSTANCE.drawableFor("Song Plus"));
        assertEquals(VehicleArt.INSTANCE.drawableFor("seal-u-dmi"), VehicleArt.INSTANCE.drawableFor("BYD Seal U DM-i"));
        assertEquals(VehicleArt.INSTANCE.drawableFor("seal-u-dmi"), VehicleArt.INSTANCE.drawableFor("Song Plus DM-i"));
        assertEquals("nie ein fremdes Bild", fallback, VehicleArt.INSTANCE.drawableFor("Sealion 7"));
        assertEquals(fallback, VehicleArt.INSTANCE.drawableFor("Atto 3 EVO"));
    }

    @Test
    public void planerProfilUeberVariantenStattNamensvergleich() throws Exception {
        FahrzeugKatalog k = katalog();
        // Profil ohne modell_id: früher nie Kandidat, jetzt über varianten[].planer_profil
        JSONArray profile = new JSONArray("[{\"name\":\"BYD Dolphin Surf Comfort\",\"akku_kwh\":43.2},"
                + "{\"name\":\"BYD Dolphin Surf Active 30 kWh\",\"modell_id\":\"seagull\",\"akku_kwh\":30.0},"
                + "{\"name\":\"BYD Seal 82,5 kWh Design RWD\",\"modell_id\":\"seal\",\"akku_kwh\":82.5}]");
        JSONObject root = new JSONObject().put("vehicle",
                new JSONObject().put("modelId", "Dolphin Surf").put("modelSource", "user"));
        assertEquals("seagull", FahrzeugWahl.erkanntesModell(root, k));
        JSONArray kand = FahrzeugWahl.kandidaten(root, profile, Double.NaN, k);
        assertEquals(2, kand.length());
        assertEquals("BYD Dolphin Surf Comfort", kand.getString(0));
        assertEquals("BYD Dolphin Surf Active 30 kWh", FahrzeugWahl.kandidaten(root, profile, 30.08, k).getString(0));
        // ohne Liste wie bisher: der alte Name passt auf kein Profil
        assertEquals(0, FahrzeugWahl.kandidaten(root, profile, Double.NaN, null).length());
        JSONObject id = new JSONObject().put("vehicle", new JSONObject().put("modelId", "seagull").put("modelSource", "auto"));
        assertEquals(1, FahrzeugWahl.kandidaten(id, profile, Double.NaN, null).length());
        assertEquals("seagull", FahrzeugWahl.erkanntesModell(id, k));
    }

    @Test
    public void fahrzeugDatenNurKennungen() throws Exception {
        FahrzeugKatalog k = katalog();
        AutoZustand.Fahrzeug f = AutoZustand.Fahrzeug.aus("Dolphin Surf", "BYD Dolphin Surf Comfort", Double.NaN, k);
        assertEquals("seagull", f.modellId);
        assertEquals("seagull/comfort", f.variante);
        assertEquals(43.2, f.akkuKwh, 1e-9);
        assertEquals("katalog", f.akkuQuelle);
        AutoZustand.Fahrzeug s = AutoZustand.Fahrzeug.aus("seagull", "BYD Dolphin Surf Comfort", 41.23, k);
        assertEquals("auto", s.akkuQuelle);
        assertEquals(41.2, s.akkuKwh, 1e-9);
        // fremdes Profil wird nicht gemischt
        AutoZustand.Fahrzeug x = AutoZustand.Fahrzeug.aus("seal", "BYD Dolphin Surf Comfort", Double.NaN, k);
        assertEquals("seal", x.modellId);
        assertNull(x.variante);
        assertNull(x.akkuQuelle);
        // nur Profil bekannt: Modell aus der Variante
        assertEquals("seagull", AutoZustand.Fahrzeug.aus(null, "BYD Dolphin Surf Comfort", Double.NaN, k).modellId);
        assertNull(AutoZustand.Fahrzeug.aus(null, null, Double.NaN, k));
        assertNotNull(AutoZustand.Fahrzeug.aus("seagull", null, Double.NaN, null));
    }

    /** Übergang (EINBAU V-3): manifest.json behält nominalKwh nur, solange es der Fahrzeugliste entspricht. */
    @Test
    public void manifestNennkapazitaetWieFahrzeugliste() throws Exception {
        FahrzeugKatalog k = katalog();
        JSONArray models = new JSONObject(lies(new File(wurzel(), "app/src/main/assets/web/shared/models/manifest.json")))
                .getJSONArray("models");
        for (int i = 0; i < models.length(); i++) {
            JSONObject m = models.getJSONObject(i);
            String id = m.getString("id");
            assertEquals(id, id, k.modellId(id));
            Set<Double> brutto = new HashSet<>();
            JSONArray v = k.modell(id).getJSONArray("varianten");
            for (int j = 0; j < v.length(); j++) brutto.add(v.getJSONObject(j).getDouble("akku_brutto_kwh"));
            if (m.has("nominalKwh")) {
                assertTrue(id + ": nominalKwh " + m.getDouble("nominalKwh") + " nicht in " + brutto,
                        brutto.contains(m.getDouble("nominalKwh")));
            }
            JSONArray mv = m.optJSONArray("varianten");
            for (int j = 0; mv != null && j < mv.length(); j++) {
                double n = mv.getJSONObject(j).getDouble("nominalKwh");
                assertTrue(id + " Variante " + n, brutto.contains(n));
            }
        }
    }
}
