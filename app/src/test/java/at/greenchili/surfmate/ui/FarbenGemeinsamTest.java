package at.greenchili.surfmate.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Rundgang 08.12. (EINBAU „Farben“, U-5): {@code web/shared/design-tokens.css} ist die Quelle von
 * {@code gemeinsam/farben.json}; die native Einrichtung ({@code colors_m3.xml}) nimmt dieselben Werte statt des alten
 * Teals #007A62. Kontrast der Paare aus {@code farben.json → kontrast_pruefung} bleibt lesbar.
 */
public class FarbenGemeinsamTest {

    /** farben.json-Rolle → CSS-Variable bzw. M3-Name (ohne Thema-Endung). */
    private static final Map<String, String[]> ROLLEN = new LinkedHashMap<>();
    static {
        ROLLEN.put("hintergrund", new String[] {"background", "md_sys_color_background"});
        ROLLEN.put("flaeche", new String[] {"surface", "md_sys_color_surface"});
        ROLLEN.put("flaeche_hoch", new String[] {"surface-container-high", "md_sys_color_surface_container_high"});
        ROLLEN.put("linie", new String[] {"outline-variant", "md_sys_color_outline_variant"});
        ROLLEN.put("text", new String[] {"on-surface", "md_sys_color_on_surface"});
        ROLLEN.put("text_leise", new String[] {"on-surface-variant", "md_sys_color_on_surface_variant"});
        ROLLEN.put("text_gedaempft", new String[] {"outline", "md_sys_color_outline"});
        ROLLEN.put("hauptaktion", new String[] {"primary", "md_sys_color_primary"});
        ROLLEN.put("auf_hauptaktion", new String[] {"on-primary", "md_sys_color_on_primary"});
        ROLLEN.put("info", new String[] {"tertiary", "md_sys_color_tertiary"});
        ROLLEN.put("auf_info", new String[] {"on-tertiary", "md_sys_color_on_tertiary"});
        ROLLEN.put("warnung", new String[] {"status-warning", "surfmate_status_warning"});
        ROLLEN.put("fehler", new String[] {"error", "md_sys_color_error"});
        ROLLEN.put("erfolg", new String[] {"status-success", "surfmate_status_success"});
        ROLLEN.put("akzent_tief", new String[] {"tertiary-container", "md_sys_color_tertiary_container"});
    }

    private static File wurzel() {
        File d = new File("").getAbsoluteFile();
        return new File(d, "app/src/main").isDirectory() ? d : d.getParentFile();
    }

    private static String lies(String rel) throws Exception {
        return new String(Files.readAllBytes(new File(wurzel(), rel).toPath()), StandardCharsets.UTF_8);
    }

    private static JSONObject farben() throws Exception {
        return new JSONObject(lies("app/src/main/assets/web/shared/gemeinsam/farben.json"));
    }

    private static Map<String, String> cssBlock(String css, String selektor) {
        css = css.replaceAll("(?s)/\\*.*?\\*/", "");
        int i = css.indexOf(selektor + " {");
        assertTrue(selektor, i >= 0);
        String body = css.substring(css.indexOf('{', i) + 1, css.indexOf('}', i));
        Map<String, String> m = new HashMap<>();
        Matcher x = Pattern.compile("--([a-z0-9-]+)\\s*:\\s*([^;]+);").matcher(body);
        while (x.find()) m.put(x.group(1), x.group(2).trim().toUpperCase());
        return m;
    }

    private static Map<String, String> xmlFarben(String xml) {
        Map<String, String> m = new HashMap<>();
        Matcher x = Pattern.compile("<color name=\"([a-z0-9_]+)\">(#[0-9A-Fa-f]{6,8})</color>").matcher(xml);
        while (x.find()) m.put(x.group(1), x.group(2).toUpperCase());
        return m;
    }

    @Test
    public void designTokensSindDieQuelleVonFarbenJson() throws Exception {
        String css = lies("app/src/main/assets/web/shared/design-tokens.css");
        JSONObject themen = farben().getJSONObject("themen");
        Map<String, Map<String, String>> bloecke = new HashMap<>();
        bloecke.put("dunkel", cssBlock(css, ":root"));
        bloecke.put("hell", cssBlock(css, ":root[data-theme=\"light\"]"));
        for (String thema : new String[] {"dunkel", "hell"}) {
            JSONObject t = themen.getJSONObject(thema);
            assertEquals(ROLLEN.size(), t.length());
            for (String r : ROLLEN.keySet()) assertTrue(thema + " " + r, t.has(r));
            for (Map.Entry<String, String[]> r : ROLLEN.entrySet()) {
                assertEquals(thema + " " + r.getKey(), t.getString(r.getKey()).toUpperCase(),
                        bloecke.get(thema).get(r.getValue()[0]));
            }
        }
    }

    @Test
    public void einrichtungNimmtDieWebfarben() throws Exception {
        JSONObject themen = farben().getJSONObject("themen");
        Map<String, String> hell = xmlFarben(lies("app/src/main/res/values/colors_m3.xml"));
        Map<String, String> dunkel = xmlFarben(lies("app/src/main/res/values-night/colors_m3.xml"));
        for (Map.Entry<String, String[]> r : ROLLEN.entrySet()) {
            // 0.1.43.39: keine Ausnahme mehr – farben.json hat hell.hauptaktion #3F7A00 (vorher #4E7F00, 4,4:1).
            String rolleHell = r.getKey();
            assertEquals("hell " + r.getKey(), themen.getJSONObject("hell").getString(rolleHell).toUpperCase(),
                    hell.get(r.getValue()[1] + "_light"));
            assertEquals("dunkel " + r.getKey(), themen.getJSONObject("dunkel").getString(r.getKey()).toUpperCase(),
                    dunkel.get(r.getValue()[1] + "_dark"));
        }
        assertTrue("altes Teal weg", !hell.containsValue("#007A62") && !dunkel.containsValue("#5DDBB6"));
        // Kontrast der Paare aus farben.json, nativ nachgerechnet
        for (Object[] paar : new Object[][] {
                {"md_sys_color_on_primary", "md_sys_color_primary", 4.5},
                {"md_sys_color_on_tertiary", "md_sys_color_tertiary", 4.5},
                {"md_sys_color_on_surface", "md_sys_color_surface", 4.5},
                {"md_sys_color_on_surface_variant", "md_sys_color_surface", 4.5},
                {"md_sys_color_on_primary_container", "md_sys_color_primary_container", 4.5},
                {"md_sys_color_on_error", "md_sys_color_error", 4.5},
                {"surfmate_status_warning", "md_sys_color_surface", 4.5},
                {"surfmate_status_success", "md_sys_color_surface", 4.5}}) {
            for (String t : new String[] {"light", "dark"}) {
                Map<String, String> m = t.equals("light") ? hell : dunkel;
                String a = m.get(paar[0] + "_" + t), b = m.get(paar[1] + "_" + t);
                assertNotNull(paar[0] + "_" + t, a);
                assertTrue(paar[0] + " auf " + paar[1] + " " + t + ": " + kontrast(a, b),
                        kontrast(a, b) >= (Double) paar[2]);
            }
        }
        // Weiß auf der hellen Hauptaktion (Knöpfe der Einrichtung)
        assertEquals("#FFFFFF", hell.get("md_sys_color_on_primary_light"));
    }

    /**
     * 0.1.43.49: Die alten Töne (Teal der Einrichtung, Handy-Türkis und -Signalfarben) kommen nirgends zurück. Ausgenommen
     * sind die Tacho-Vorlagen: dort sind es wählbare Entwurfsfarben, die in gespeicherten Tachos stehen.
     */
    @Test
    public void alteToeneKommenNichtZurueck() throws Exception {
        Pattern alt = Pattern.compile("(?i)007A62|5DDBB6|35D0E6|FFB454|5EE3A1|FF6B6B|53, ?208, ?230");
        for (String ordner : new String[] {"app/src/main/assets/web/local", "app/src/main/assets/web/shared",
                "app/src/main/res/values", "app/src/main/res/values-night"}) {
            File[] dateien = new File(wurzel(), ordner).listFiles();
            assertNotNull(ordner, dateien);
            for (File f : dateien) {
                String n = f.getName();
                if (!f.isFile() || n.startsWith("tacho-") || !n.matches(".*\\.(html|css|js|xml)")) continue;
                String text = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).replaceAll("(?s)/\\*.*?\\*/", "");
                Matcher m = alt.matcher(text);
                assertTrue(ordner + "/" + n + ": " + (text.length() > 0 && m.find() ? m.group() : ""), !alt.matcher(text).find());
            }
        }
    }

    private static double kanal(int c) {
        double s = c / 255.0;
        return s <= 0.03928 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
    }

    private static double luminanz(String hex) {
        String h = hex.length() == 9 ? hex.substring(3) : hex.substring(1);
        int v = Integer.parseInt(h, 16);
        return 0.2126 * kanal(v >> 16 & 255) + 0.7152 * kanal(v >> 8 & 255) + 0.0722 * kanal(v & 255);
    }

    static double kontrast(String a, String b) {
        double x = luminanz(a), y = luminanz(b);
        return (Math.max(x, y) + 0.05) / (Math.min(x, y) + 0.05);
    }
}
