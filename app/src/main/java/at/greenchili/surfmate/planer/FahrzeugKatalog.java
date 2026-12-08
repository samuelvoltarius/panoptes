package at.greenchili.surfmate.planer;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Rundgang 08.12. (V-3): die gemeinsame Fahrzeugliste {@code web/shared/gemeinsam/fahrzeuge.json} (Kopie aus
 * panoptes-gemeinsam, sha256 in {@code QUELLE.txt}). Gespeichert und übertragen werden nur Kennungen ({@code seagull},
 * {@code seagull/comfort}), nie Anzeigenamen. Alte gespeicherte Namen („Dolphin Surf“, „sealu“) werden beim Lesen über
 * {@code aliase} auf die Kennung abgebildet – Vergleich klein, nur Buchstaben und Ziffern. Mehrdeutige Namen ergeben null
 * (nie raten). Rein bis auf {@link #standard()}; fehlt die Datei, bleibt alles wie bisher (Aufrufer haben ihren Rückfall).
 */
public final class FahrzeugKatalog {

    /** Ausgepackte Web-Dateien des Daemons (wie {@code models/manifest.json}). */
    static final String PFAD = at.greenchili.surfmate.util.DaemonStorage.rebase(
            "/data/user_de/0/com.android.shell/surfmate/web/shared/gemeinsam/fahrzeuge.json");
    static final String RESSOURCE = "assets/web/shared/gemeinsam/fahrzeuge.json";
    static final long NEU_VERSUCH_MS = 60_000L;

    private final Map<String, JSONObject> modelle = new LinkedHashMap<>();
    private final Map<String, JSONObject> varianten = new LinkedHashMap<>();
    private final Map<String, String> varianteZuModell = new HashMap<>();
    /** norm(Name) → Modell-Kennung; null-Wert = mehrdeutig. */
    private final Map<String, String> modellAlias = new HashMap<>();
    /** norm(Name) → Varianten-Kennung; null-Wert = mehrdeutig. */
    private final Map<String, String> variantenAlias = new HashMap<>();

    private FahrzeugKatalog() {}

    /** Wie {@code FahrzeugArt.norm} und {@code FahrzeugModelle.norm} im Launcher: klein, nur a–z und 0–9. */
    public static String norm(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder();
        for (char c : s.toLowerCase(Locale.ROOT).toCharArray()) {
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) b.append(c);
        }
        return b.toString();
    }

    private static void merke(Map<String, String> m, String name, String id) {
        String n = norm(name);
        if (n.isEmpty()) return;
        if (!m.containsKey(n)) m.put(n, id);
        else if (m.get(n) != null && !m.get(n).equals(id) && !norm(m.get(n)).equals(n)) m.put(n, null);   // Kennung gewinnt
    }

    /** Liest {@code fahrzeuge.json}; wirft bei kaputter Datei. */
    public static FahrzeugKatalog aus(String json) throws Exception {
        FahrzeugKatalog k = new FahrzeugKatalog();
        JSONArray liste = new JSONObject(json).getJSONArray("modelle");
        // Kennungen zuerst, damit ein Alias nie eine fremde Kennung überdeckt
        for (int i = 0; i < liste.length(); i++) {
            JSONObject m = liste.getJSONObject(i);
            String id = m.getString("id");
            k.modelle.put(id, m);
            merke(k.modellAlias, id, id);
            JSONArray v = m.optJSONArray("varianten");
            for (int j = 0; v != null && j < v.length(); j++) {
                JSONObject x = v.getJSONObject(j);
                String vid = x.getString("id");
                k.varianten.put(vid, x);
                k.varianteZuModell.put(vid, id);
                merke(k.variantenAlias, vid, vid);
            }
        }
        for (int i = 0; i < liste.length(); i++) {
            JSONObject m = liste.getJSONObject(i);
            String id = m.getString("id");
            merke(k.modellAlias, m.optString("name", ""), id);
            JSONArray al = m.optJSONArray("aliase");
            for (int j = 0; al != null && j < al.length(); j++) {
                JSONObject a = al.optJSONObject(j);
                merke(k.modellAlias, a == null ? al.optString(j) : a.optString("name"), id);
            }
            JSONArray v = m.optJSONArray("varianten");
            for (int j = 0; v != null && j < v.length(); j++) {
                JSONObject x = v.getJSONObject(j);
                String vid = x.getString("id");
                if (!x.isNull("planer_profil")) merke(k.variantenAlias, x.optString("planer_profil"), vid);
                JSONArray va = x.optJSONArray("aliase");
                for (int n = 0; va != null && n < va.length(); n++) {
                    JSONObject a = va.optJSONObject(n);
                    merke(k.variantenAlias, a == null ? va.optString(n) : a.optString("name"), vid);
                }
            }
        }
        return k;
    }

    /** Alle Modell-Kennungen in Dateireihenfolge. */
    public List<String> modellIds() {
        return Collections.unmodifiableList(new ArrayList<>(modelle.keySet()));
    }

    /** Modell-Kennung zu Kennung, Anzeigename oder Alias; sonst null (auch bei mehrdeutigem Namen). */
    public String modellId(String name) {
        String n = norm(name);
        if (n.isEmpty()) return null;
        String id = modellAlias.get(n);
        if (id != null) return id;
        String v = variantenAlias.get(n);
        return v == null ? null : varianteZuModell.get(v);
    }

    /** Varianten-Kennung zu Kennung, Planer-Profil oder Alias; sonst null (auch bei mehrdeutigem Namen). */
    public String varianteId(String name) {
        String n = norm(name);
        return n.isEmpty() ? null : variantenAlias.get(n);
    }

    public JSONObject modell(String id) {
        return id == null ? null : modelle.get(id);
    }

    public JSONObject variante(String id) {
        return id == null ? null : varianten.get(id);
    }

    public String modellVonVariante(String varianteId) {
        return varianteId == null ? null : varianteZuModell.get(varianteId);
    }

    /** Grundform laut Liste ({@code kompakt}, {@code suv}, {@code limousine}) oder null. */
    public String form(String name) {
        JSONObject m = modell(modellId(name));
        return m == null ? null : m.optString("form", null);
    }

    /** Planer-Profilnamen ({@code varianten[].planer_profil}) eines Modells, ohne Doppelte, in Dateireihenfolge. */
    public List<String> planerProfile(String modellName) {
        List<String> out = new ArrayList<>();
        JSONObject m = modell(modellId(modellName));
        JSONArray v = m == null ? null : m.optJSONArray("varianten");
        Set<String> schon = new HashSet<>();
        for (int i = 0; v != null && i < v.length(); i++) {
            JSONObject x = v.optJSONObject(i);
            if (x == null || x.isNull("planer_profil")) continue;
            String p = x.optString("planer_profil", "");
            if (!p.isEmpty() && schon.add(p)) out.add(p);
        }
        return out;
    }

    /**
     * 0.1.43.39 (V-3): Name des Modells für einen Teil ({@code community}, {@code planer} …): der erste Alias, dessen
     * {@code teile} den Teil nennen, sonst der Anzeigename ohne „BYD “. null bei unbekannter Kennung.
     */
    public String nameFuer(String modellId, String teil) {
        JSONObject m = modell(modellId);
        if (m == null) return null;
        JSONArray al = m.optJSONArray("aliase");
        for (int j = 0; al != null && teil != null && j < al.length(); j++) {
            JSONObject a = al.optJSONObject(j);
            JSONArray t = a == null ? null : a.optJSONArray("teile");
            for (int n = 0; t != null && n < t.length(); n++) {
                if (teil.equals(t.optString(n))) return a.optString("name");
            }
        }
        String name = m.optString("name", modellId);
        return name.startsWith("BYD ") ? name.substring(4) : name;
    }

    /** Brutto-Akku der Variante laut Hersteller (kWh) oder NaN. */
    public double akkuBruttoKwh(String varianteId) {
        JSONObject v = variante(varianteId);
        return v == null ? Double.NaN : v.optDouble("akku_brutto_kwh", Double.NaN);
    }

    // ---------------------------------------------------------------- Laufzeit

    private static volatile FahrzeugKatalog standard;
    private static volatile long letzterVersuchMs = Long.MIN_VALUE;
    private static volatile boolean fest;

    /** Die mitgelieferte Liste (ausgepackte Web-Dateien, sonst aus dem APK) oder null; Fehlversuch höchstens jede Minute. */
    public static FahrzeugKatalog standard() {
        FahrzeugKatalog k = standard;
        if (k != null || fest) return k;
        long jetzt = System.currentTimeMillis();
        if (letzterVersuchMs != Long.MIN_VALUE && jetzt - letzterVersuchMs < NEU_VERSUCH_MS) return null;
        synchronized (FahrzeugKatalog.class) {
            if (standard != null || fest) return standard;
            letzterVersuchMs = jetzt;
            try {
                String json = null;
                File f = new File(PFAD);
                if (f.isFile()) {
                    try (InputStream in = new FileInputStream(f)) { json = lies(in); }
                } else {
                    ClassLoader cl = FahrzeugKatalog.class.getClassLoader();
                    try (InputStream in = cl == null ? null : cl.getResourceAsStream(RESSOURCE)) {
                        if (in != null) json = lies(in);
                    }
                }
                if (json != null) standard = aus(json);
            } catch (Throwable ignored) { at.greenchili.surfmate.logging.DaemonLogger.getInstance("FahrzeugKatalog").warn("FahrzeugKatalog.standard: Ausnahme ignoriert (" + ignored.getClass().getSimpleName() + ")"); }
            return standard;
        }
    }

    /** Test: feste Liste (auch null = „keine Datei“) statt der Laufzeitsuche. */
    public static void setzeStandardFuerTest(FahrzeugKatalog k) {
        standard = k;
        fest = true;
        letzterVersuchMs = Long.MIN_VALUE;
    }

    /** Test: wieder die Laufzeitsuche. */
    public static void standardZuruecksetzen() {
        standard = null;
        fest = false;
        letzterVersuchMs = Long.MIN_VALUE;
    }

    private static String lies(InputStream in) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            b.write(buf, 0, n);
            if (b.size() > 2 * 1024 * 1024) throw new IllegalStateException("zu groß");
        }
        return new String(b.toByteArray(), StandardCharsets.UTF_8);
    }
}
