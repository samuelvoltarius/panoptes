package at.greenchili.surfmate.server;

import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.junit.Test;

/** Pins category-local sorting and BEV filtering in the two schema-driven pickers. */
public class AutomationPickerGroupingAssetTest {

    @Test
    public void groupedOptionsAreSortedByLocalizedLabel() throws IOException {
        String automations = readRepositoryFile(
                "app/src/main/assets/web/shared/automations.js");
        String keyMapping = readRepositoryFile(
                "app/src/main/assets/web/shared/key-mapping.js");
        String automationsPage = readRepositoryFile(
                "app/src/main/assets/web/local/automations.html");
        String keyMappingPage = readRepositoryFile(
                "app/src/main/assets/web/local/key-mapping.html");

        assertTrue(automations.contains(
                "const items = buckets.get(cat).slice().sort"));
        assertTrue(automations.contains("this._collator().compare("));
        assertTrue(keyMapping.contains(
                "var items = buckets[cats[i]].slice().sort"));
        assertTrue(keyMapping.contains("String(tr(a.i18n)).localeCompare("));
        assertTrue(keyMapping.contains("BYD.i18n.onChange(refreshLocale)"));
        assertTrue(keyMapping.contains(
                "action.textContent = describeAction(b.action) || b.label || '';"));
        // Rundgang 08.12.2026: Zähler für den Regel-Satz (regel-satz.js)
        assertTrue(automationsPage.contains("automations.js?v=av79"));
        assertTrue(keyMappingPage.contains("key-mapping.js?v=40"));
    }

    @Test
    public void operatingModeUsesPersistentHelpGuideInsteadOfTooltip() throws IOException {
        String automations = readRepositoryFile(
                "app/src/main/assets/web/shared/automations.js");
        String english = readRepositoryFile(
                "app/src/main/assets/web/i18n/en.json");

        assertTrue(automations.contains(
                "if (selected.description && value !== 'operatingMode')"));
        assertTrue(automations.contains(
                "'automation.operating_mode_help_intro'"));
        assertTrue(automations.contains(
                "'automation.operating_mode_help_on_only'"));
        assertTrue(automations.contains(
                "'automation.operating_mode_help_on_and_off'"));
        assertTrue(english.contains("all of Panoptes's background services"));
        assertTrue(english.contains("every Panoptes service stops"));
        assertTrue(english.contains("It takes more power from the battery"));
    }

    @Test
    public void keyMappingFiltersHybridOnlyActionsOnConfirmedBev() throws IOException {
        String keyMapping = readRepositoryFile(
                "app/src/main/assets/web/shared/key-mapping.js");
        String api = readRepositoryFile(
                "app/src/main/java/at/greenchili/surfmate/server/KeymapApiHandler.java");

        assertTrue(keyMapping.contains("var HYBRID_ONLY_CURATED = {"));
        assertTrue(keyMapping.contains(
                "state.fuelCapableHybrid === false"));
        assertTrue(keyMapping.contains("HYBRID_ONLY_CURATED[CURATED[i].id]"));
        assertTrue(api.contains(
                "resp.put(\"fuelCapableHybrid\", collector.isFuelCapableHybridPublic());"));
    }

    private static String readRepositoryFile(String relativePath) throws IOException {
        Path current = Paths.get(System.getProperty("user.dir")).toAbsolutePath().normalize();
        while (current != null) {
            Path candidate = current.resolve(relativePath);
            if (Files.isRegularFile(candidate)) {
                return at.greenchili.surfmate.testutil.Quelltext.lies(candidate);
            }
            Path fromModule = current.resolve(relativePath.replaceFirst("^app/", ""));
            if (Files.isRegularFile(fromModule)) {
                return at.greenchili.surfmate.testutil.Quelltext.lies(fromModule);
            }
            current = at.greenchili.surfmate.testutil.RepoWurzel.hoch(current);
        }
        throw new AssertionError("Could not locate repository file: " + relativePath);
    }
}
