package at.greenchili.surfmate.appupdate;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Baut synthetische Test-APKs: binäres Manifest (Format wie Android, selbst geschrieben) in einem ZIP, auf Wunsch
 * mit APK-Signaturblock (v2, ein Unterzeichner) vor dem Zentralverzeichnis. Nichts davon ist eine echte App.
 */
public final class FremdApkTestDaten {

    private FremdApkTestDaten() {}

    /** Ein Attribut: name (String), Ressourcen-ID (0 = ohne), Typ, Wert (String bei TYPE_STRING, sonst Integer). */
    public static final class Attr {
        final String name;
        final int resId, typ;
        final Object wert;

        public Attr(String name, int resId, int typ, Object wert) {
            this.name = name;
            this.resId = resId;
            this.typ = typ;
            this.wert = wert;
        }
    }

    public static final class Element {
        final String name;
        final List<Attr> attrs = new ArrayList<>();
        final List<Element> kinder = new ArrayList<>();

        public Element(String name) {
            this.name = name;
        }

        public Element attr(String n, int id, int typ, Object w) {
            attrs.add(new Attr(n, id, typ, w));
            return this;
        }

        public Element kind(Element e) {
            kinder.add(e);
            return this;
        }
    }

    /** Übliches Manifest. */
    public static Element manifest(String paket, long vc, String vn, int minSdk, String... rechte) {
        Element m = new Element("manifest")
                .attr("versionCode", FremdApk.ATTR_VERSION_CODE, FremdApk.TYPE_INT_DEC, (int) vc)
                .attr("versionName", FremdApk.ATTR_VERSION_NAME, FremdApk.TYPE_STRING, vn)
                .attr("package", 0, FremdApk.TYPE_STRING, paket);
        m.kind(new Element("uses-sdk").attr("minSdkVersion", FremdApk.ATTR_MIN_SDK, FremdApk.TYPE_INT_DEC, minSdk)
                .attr("targetSdkVersion", FremdApk.ATTR_TARGET_SDK, FremdApk.TYPE_INT_DEC, 29));
        for (String r : rechte) m.kind(new Element("uses-permission").attr("name", FremdApk.ATTR_NAME, FremdApk.TYPE_STRING, r));
        m.kind(new Element("application"));
        return m;
    }

    // ------------------------------------------------------------------ binäres XML schreiben

    public static byte[] axml(Element wurzel, boolean utf8) {
        // Strings: erst Attributnamen mit Ressourcen-ID (in Reihenfolge der Ressourcen-Map), dann der Rest
        List<String> mitId = new ArrayList<>();
        List<Integer> ids = new ArrayList<>();
        List<String> rest = new ArrayList<>();
        sammle(wurzel, mitId, ids, rest);
        List<String> pool = new ArrayList<>(mitId);
        for (String s : rest) if (!pool.contains(s)) pool.add(s);
        ByteArrayOutputStream chunks = new ByteArrayOutputStream();
        schreibe(chunks, stringPool(pool, utf8));
        ByteBuffer map = le(8 + 4 * ids.size());
        map.putShort((short) FremdApk.RES_XML_RESOURCE_MAP).putShort((short) 8).putInt(8 + 4 * ids.size());
        for (int id : ids) map.putInt(id);
        schreibe(chunks, map.array());
        elemente(chunks, wurzel, pool);
        byte[] rumpf = chunks.toByteArray();
        ByteBuffer kopf = le(8);
        kopf.putShort((short) FremdApk.RES_XML).putShort((short) 8).putInt(8 + rumpf.length);
        ByteArrayOutputStream alles = new ByteArrayOutputStream();
        schreibe(alles, kopf.array());
        schreibe(alles, rumpf);
        return alles.toByteArray();
    }

    private static void sammle(Element e, List<String> mitId, List<Integer> ids, List<String> rest) {
        rest.add(e.name);
        for (Attr a : e.attrs) {
            if (a.resId != 0 && !mitId.contains(a.name)) {
                mitId.add(a.name);
                ids.add(a.resId);
            } else if (a.resId == 0) {
                rest.add(a.name);
            }
            if (a.typ == FremdApk.TYPE_STRING) rest.add((String) a.wert);
        }
        for (Element k : e.kinder) sammle(k, mitId, ids, rest);
    }

    private static void elemente(ByteArrayOutputStream out, Element e, List<String> pool) {
        int n = e.attrs.size();
        ByteBuffer b = le(16 + 20 + 20 * n);
        b.putShort((short) FremdApk.RES_XML_START_ELEMENT).putShort((short) 16).putInt(36 + 20 * n);
        b.putInt(1).putInt(-1);                       // Zeile, Kommentar
        b.putInt(-1).putInt(pool.indexOf(e.name));     // ns, name
        b.putShort((short) 20).putShort((short) 20).putShort((short) n);
        b.putShort((short) 0).putShort((short) 0).putShort((short) 0);
        for (Attr a : e.attrs) {
            b.putInt(-1).putInt(pool.indexOf(a.name));
            int roh = a.typ == FremdApk.TYPE_STRING ? pool.indexOf((String) a.wert) : -1;
            b.putInt(roh);
            b.putShort((short) 8).put((byte) 0).put((byte) a.typ);
            b.putInt(a.typ == FremdApk.TYPE_STRING ? pool.indexOf((String) a.wert) : (Integer) a.wert);
        }
        schreibe(out, b.array());
        for (Element k : e.kinder) elemente(out, k, pool);
        ByteBuffer ende = le(24);
        ende.putShort((short) FremdApk.RES_XML_END_ELEMENT).putShort((short) 16).putInt(24);
        ende.putInt(1).putInt(-1).putInt(-1).putInt(pool.indexOf(e.name));
        schreibe(out, ende.array());
    }

    private static byte[] stringPool(List<String> pool, boolean utf8) {
        ByteArrayOutputStream daten = new ByteArrayOutputStream();
        int[] off = new int[pool.size()];
        for (int i = 0; i < pool.size(); i++) {
            off[i] = daten.size();
            String s = pool.get(i);
            if (utf8) {
                byte[] u = s.getBytes(StandardCharsets.UTF_8);
                daten.write(s.length());
                daten.write(u.length);
                daten.write(u, 0, u.length);
                daten.write(0);
            } else {
                daten.write(s.length() & 0xff);
                daten.write(s.length() >> 8);
                for (char c : s.toCharArray()) {
                    daten.write(c & 0xff);
                    daten.write(c >> 8);
                }
                daten.write(0);
                daten.write(0);
            }
        }
        while (daten.size() % 4 != 0) daten.write(0);
        int start = 28 + 4 * pool.size();
        ByteBuffer b = le(start + daten.size());
        b.putShort((short) FremdApk.RES_STRING_POOL).putShort((short) 28).putInt(start + daten.size());
        b.putInt(pool.size()).putInt(0).putInt(utf8 ? FremdApk.UTF8_FLAG : 0).putInt(start).putInt(0);
        for (int o : off) b.putInt(o);
        b.put(daten.toByteArray());
        return b.array();
    }

    // ------------------------------------------------------------------ ZIP + Signaturblock

    public static byte[] zip(byte[] manifest, String... weitere) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(o)) {
            if (manifest != null) {
                z.putNextEntry(new ZipEntry("AndroidManifest.xml"));
                z.write(manifest);
                z.closeEntry();
            }
            for (String w : weitere) {
                z.putNextEntry(new ZipEntry(w));
                z.write(new byte[]{1, 2, 3});
                z.closeEntry();
            }
        }
        return o.toByteArray();
    }

    /** Setzt einen v2-Signaturblock mit genau diesem Zertifikat (DER-Bytes, hier nur Testbytes) vor das CD. */
    public static byte[] signiert(byte[] zip, byte[] cert) {
        ByteBuffer z = ByteBuffer.wrap(zip).order(ByteOrder.LITTLE_ENDIAN);
        int eocd = -1;
        for (int i = zip.length - 22; i >= 0; i--) if (z.getInt(i) == 0x06054b50) { eocd = i; break; }
        int cd = z.getInt(eocd + 16);
        byte[] signed = cat(lp(new byte[]{1, 2, 3}), lp(lp(cert)), lp(new byte[0]));
        byte[] signer = cat(lp(signed), lp(new byte[]{9}), lp(new byte[]{8}));
        byte[] schema = lp(lp(signer));
        byte[] paar = cat(le64(4 + schema.length), le32(ApkZertifikat.ID_V2), schema);
        long groesse = paar.length + 8 + 16;
        byte[] block = cat(le64(groesse), paar, le64(groesse), "APK Sig Block 42".getBytes(StandardCharsets.US_ASCII));
        byte[] out = cat(java.util.Arrays.copyOfRange(zip, 0, cd), block, java.util.Arrays.copyOfRange(zip, cd, zip.length));
        ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN).putInt(eocd + block.length + 16, cd + block.length);
        return out;
    }

    public static String sha256hex(byte[] d) {
        return ApkZertifikat.hex(ApkZertifikat.sha256(d));
    }

    public static File datei(byte[] b) throws Exception {
        File f = File.createTempFile("fremd", ".apk");
        f.deleteOnExit();
        Files.write(f.toPath(), b);
        return f;
    }

    static ByteBuffer le(int n) {
        return ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN);
    }

    static byte[] le32(int v) {
        return le(4).putInt(v).array();
    }

    static byte[] le64(long v) {
        return le(8).putLong(v).array();
    }

    static byte[] lp(byte[] b) {
        return cat(le32(b.length), b);
    }

    static byte[] cat(byte[]... t) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (byte[] b : t) o.write(b, 0, b.length);
        return o.toByteArray();
    }

    private static void schreibe(ByteArrayOutputStream o, byte[] b) {
        o.write(b, 0, b.length);
    }
}
