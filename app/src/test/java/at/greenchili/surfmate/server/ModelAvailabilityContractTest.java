package at.greenchili.surfmate.server;

import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import org.junit.Test;

public class ModelAvailabilityContractTest {
    private static String read(String path) throws Exception {
        java.nio.file.Path current = Paths.get(System.getProperty("user.dir")).toAbsolutePath().normalize();
        while (current != null) {
            java.nio.file.Path candidate = current.resolve(path);
            if (Files.isRegularFile(candidate)) {
                return new String(Files.readAllBytes(candidate), StandardCharsets.UTF_8);
            }
            java.nio.file.Path fromModule = current.resolve(path.replaceFirst("^app/", ""));
            if (Files.isRegularFile(fromModule)) {
                return new String(Files.readAllBytes(fromModule), StandardCharsets.UTF_8);
            }
            current = at.greenchili.surfmate.testutil.RepoWurzel.hoch(current);
        }
        throw new java.nio.file.NoSuchFileException(path);
    }

    @Test
    public void unavailableModelsAreNotDownloadedOrRendered() throws Exception {
        String api = read("app/src/main/java/at/greenchili/surfmate/server/ModelsApiHandler.java");
        String card = read("app/src/main/assets/web/shared/ev-card-3d.js");
        String controls = read("app/src/main/assets/web/shared/vehicle-control.js");

        assertTrue(api.contains("!entry.optBoolean(\"verfuegbar\", true)"));
        assertTrue(card.contains("entry.verfuegbar === false"));
        assertTrue(controls.contains("entry.verfuegbar === false"));
        assertTrue(controls.contains("return m.verfuegbar !== false || m.waehlbar === true;"));
        assertTrue(controls.contains("if (!this.modellWaehlbar(m)) continue;"));
    }

    /** 0.1.43.56: jedes Modell der gemeinsamen Liste ist wählbar; ohne 3D gibt es Foto oder Silhouette, nie ein fremdes Auto. */
    @Test
    public void jedesModellDerListeIstWaehlbar() throws Exception {
        org.json.JSONArray liste = new org.json.JSONObject(read("app/src/main/assets/web/shared/gemeinsam/fahrzeuge.json")).getJSONArray("modelle");
        org.json.JSONObject manifest = new org.json.JSONObject(read("app/src/main/assets/web/shared/models/manifest.json"));
        org.json.JSONArray models = manifest.getJSONArray("models");
        java.util.Map<String, org.json.JSONObject> da = new java.util.HashMap<>();
        for (int i = 0; i < models.length(); i++) {
            org.json.JSONObject m = models.getJSONObject(i);
            org.junit.Assert.assertNull("doppelt: " + m.getString("id"), da.put(m.getString("id"), m));
            assertTrue(m.getString("id"), m.optBoolean("verfuegbar", true) || m.getBoolean("waehlbar"));
            if (!m.has("file")) {
                org.junit.Assert.assertFalse(m.optBoolean("verfuegbar", true));
                org.junit.Assert.assertNull("kein fremdes Bild: " + m.getString("id"), FahrzeugArt.waehle(manifest, m.getString("id")));
            }
        }
        for (int i = 0; i < liste.length(); i++) {
            org.json.JSONObject g = liste.getJSONObject(i);
            String id = g.getString("id");
            if ("unbekannt".equals(id)) continue;
            assertTrue("fehlt in der Auswahl: " + id, da.containsKey(id));
            org.junit.Assert.assertEquals(id, "phev".equals(g.getString("antrieb")), da.get(id).optBoolean("phev", false));
        }
        String foto = read("app/src/main/assets/web/shared/fahrzeug-foto.js");
        assertTrue(foto.contains("e.verfuegbar === false && e.waehlbar === true") && foto.contains("'/api/models/art?id='"));
    }
}
