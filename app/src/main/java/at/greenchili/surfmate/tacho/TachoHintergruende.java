package at.greenchili.surfmate.tacho;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 0.1.43.31 Hintergrund-Vorlagen (Designer-Kit, Satz 1): fertige Hintergründe, die über Link/QR nur als Name kommen
 * ({@code hintergrund.vorlage}). Die Bilder liegen byte-gleich in {@code assets/web/shared/hintergruende/<name>.jpg},
 * die Liste in {@code assets/web/shared/tacho-hintergruende.js} (übernommen mit {@code tools/tacho_hintergruende_uebernehmen.py}).
 *
 * <p>Namen werden nie umbenannt oder neu belegt; neue hängen hinten an. Ein Bild wird nur benutzt, wenn seine sha256
 * zur Liste passt; sonst gilt die Vorlage als unbekannt (fällt still weg).
 */
public final class TachoHintergruende {

    /** Form eines Namens; zusätzlich muss er in {@link #NAMEN} stehen. */
    public static final Pattern NAME = Pattern.compile("^[a-z0-9-]{2,30}$");
    public static final String ORDNER = "web/shared/hintergruende/";

    /** Name → sha256 der JPG-Datei (Reihenfolge = Liste des Designer-Kits). */
    static final Map<String, String> SHA256;
    static {
        String[][] l = {
            {"carbon", "d4e8ea8a8c8225b443611f112153f4e8ee33714bc3a3e4fca0fc7952aedd3b06"},
            {"metall", "8447866f394fedcb037ee23623849df50bb66a7cc568d65fa452cf16b0e22dc9"},
            {"leder", "c906c017d1e42ae43edb6df43fc552e135a853f60be5c77ea7f5c0db07db9dca"},
            {"riffelblech", "bd882cff2dc16abad3303ad46c9cc1b8fdf0be7b89a46828ed55092db587e10f"},
            {"granit", "d7a9d24eb58bb529b2ca4a2780653c94d5d2e1db8d3c0a6060c1951feb82f780"},
            {"holz", "dc5dba417686ab8ea59c6b4b006ba095a6bcdb156d595f38b36ba6ffbca6f8c4"},
            {"hoehenlinien", "e5999fc94a0dd30e4ca97de13742aa953409144c38731f7d2a69e6d321181983"},
            {"berge", "72ea6d13f5fbbe42a23a94f23ae8d165cabc8f58483087e276863121dfbf2d30"},
            {"sterne", "4a5b731f10bbd3d1f01af77bd186e3de764b19c5213f8e82d628feb356bf24de"},
            {"nachtstrasse", "f5fe42bd472d42f07f7f330dfd53b7c1fd46f28b756f4f63e80c3303f73cf7c1"},
            {"aurora", "8e7db2eb71d37774cb9d075cb0ba2e5cd5b1fa1bdcad162552f7e2004b649585"},
            {"nebel", "06b1b4036a4e467d7b3040273e85ba78da75dc60f0d78a31fe757438d9782124"},
            {"hexagon", "69195443f2ee269f75e282c41ec6d3f4552f2429c1fb0155d3135e38d4c8b8b8"},
            {"rennstreifen", "e00a3fe5493c40e004eccfe99ffd7e9ae7350548235322db554e47a973f494f0"},
            {"retro", "6a98ddc570048b997944af1e256b4cebaf4f3f1710657ea3afe720feb1ad3e12"},
            {"punktraster", "1dc9a32907007cbf505f44dbb91cda926307a8b2b90274d6b2b3bc0e7d6e1780"},
            {"wellen", "ddbaa1c64516698fe8c7ec5a7011afbd49f5f1913cb513915ba3a5afebae557d"},
            {"platine", "78ede6c870b37a77cdf54fb3211a733462c47599347e437adcc4ef920e9edc64"},
            {"facetten", "834ee3ff9a0f3952f47a88923ccd55c7ac646c91ecad4212564e10ef0da94852"},
            {"dunkelblau", "6e50278c57d9f34d60b43b13a7f1d14ec31bda50ec69597519bffb6ff349b8f2"},
        };
        Map<String, String> m = new LinkedHashMap<>();
        for (String[] e : l) m.put(e[0], e[1]);
        SHA256 = Collections.unmodifiableMap(m);
    }
    public static final List<String> NAMEN = Collections.unmodifiableList(Arrays.asList(SHA256.keySet().toArray(new String[0])));

    /** Liefert die Bytes einer Asset-Datei (Pfad ab {@code assets/}) oder null. Im Test ersetzt. */
    public interface Quelle {
        byte[] lies(String assetPfad);
    }

    static volatile Quelle quelle = TachoHintergruende::ausApk;
    private static final Map<String, String> CACHE = new HashMap<>();

    private TachoHintergruende() {}

    /** Für Tests: andere Quelle setzen (null = APK). Leert den Zwischenspeicher. */
    public static synchronized void setzeQuelle(Quelle q) {
        quelle = q == null ? TachoHintergruende::ausApk : q;
        CACHE.clear();
    }

    /** Gültiger, bekannter Name (Form und Liste), sonst null. Keine Zeichenkette = null. */
    public static String gueltig(Object v) {
        if (!(v instanceof String)) return null;
        String s = (String) v;
        return NAME.matcher(s).matches() && SHA256.containsKey(s) ? s : null;
    }

    /** Gebündeltes Bild als {@code data:image/jpeg;base64,…} oder null (unbekannt, fehlt, sha256 passt nicht). */
    public static synchronized String bild(String name) {
        if (gueltig(name) == null) return null;
        String c = CACHE.get(name);
        if (c != null) return c;
        byte[] b;
        try {
            b = quelle.lies(ORDNER + name + ".jpg");
        } catch (Throwable t) {
            b = null;
        }
        if (b == null || !SHA256.get(name).equals(sha256(b))) return null;
        String url = "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(b);
        CACHE.put(name, url);
        return url;
    }

    static String sha256(byte[] b) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(b);
            StringBuilder sb = new StringBuilder();
            for (byte x : d) sb.append(String.format("%02x", x & 0xff));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static byte[] ausApk(String pfad) {
        android.content.res.AssetManager a = at.greenchili.surfmate.daemon.DaemonBootstrap.apkAssets();
        if (a == null) return null;
        try (InputStream in = a.open(pfad)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] p = new byte[8192];
            int n;
            while ((n = in.read(p)) != -1) out.write(p, 0, n);
            return out.toByteArray();
        } catch (Exception e) {
            return null;
        }
    }
}
