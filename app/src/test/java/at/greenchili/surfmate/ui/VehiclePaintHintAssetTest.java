package at.greenchili.surfmate.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/** Guards model-specific body-paint targeting in both Three.js renderers. */
public class VehiclePaintHintAssetTest {

    @Test
    public void bothThreeJsRenderersHonorManifestPaintHints() throws Exception {
        String vehicleControl = read(
                "app/src/main/assets/web/shared/vehicle-control.js");
        String evCard = read(
                "app/src/main/assets/web/shared/ev-card-3d.js");
        String serviceWorker = read(
                "app/src/main/assets/web/local/sw.js");

        assertTrue(vehicleControl.contains("modelEntry.paintMeshHint"));
        assertTrue(vehicleControl.contains(
                "paintName.indexOf(paintMeshHint) >= 0"));

        assertTrue(evCard.contains("self._loadGlb(url, gen, modelEntry)"));
        assertTrue(evCard.contains("modelEntry.paintMeshHint"));
        assertTrue(evCard.contains(
                "paintName.indexOf(paintMeshHint) < 0"));

        assertTrue(serviceWorker.contains(
                "const CACHE_VERSION = 'surfmate-3d-v10';"));
    }

    /** 0.1.43.60: die eigenen Modelle haben genau ein Lack-Material „bodypaint“. */
    @Test
    public void jedesModellNenntSeinenLack() throws Exception {
        JSONArray models = new JSONObject(read("app/src/main/assets/web/shared/models/manifest.json")).getJSONArray("models");
        for (int i = 0; i < models.length(); i++) {
            assertEquals(models.getJSONObject(i).getString("id"), "bodypaint", models.getJSONObject(i).getString("paintMeshHint"));
        }
    }

    private static JSONObject model(String id) throws Exception {
        JSONObject manifest = new JSONObject(read(
                "app/src/main/assets/web/shared/models/manifest.json"));
        JSONArray models = manifest.getJSONArray("models");
        for (int i = 0; i < models.length(); i++) {
            JSONObject model = models.getJSONObject(i);
            if (id.equals(model.getString("id"))) return model;
        }
        throw new AssertionError("Missing model: " + id);
    }

    private static String read(String relativePath) throws Exception {
        return at.greenchili.surfmate.testutil.Quelltext.lies(repositoryPath(relativePath));
    }

    private static Path repositoryPath(String relativePath) {
        Path current = Paths.get(System.getProperty("user.dir"))
                .toAbsolutePath()
                .normalize();
        while (current != null) {
            Path candidate = current.resolve(relativePath);
            if (Files.isRegularFile(candidate)) return candidate;

            Path fromModule = current.resolve(relativePath.replaceFirst("^app/", ""));
            if (Files.isRegularFile(fromModule)) return fromModule;
            current = at.greenchili.surfmate.testutil.RepoWurzel.hoch(current);
        }
        throw new AssertionError("Could not locate repository file: " + relativePath);
    }
}
