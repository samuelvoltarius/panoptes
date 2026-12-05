package at.greenchili.surfmate.appupdate;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 0.1.43.30 Apps aufs Zentraldisplay (05.12., „Bauen als Opt-in“): liest aus einer fremden APK, was der Nutzer
 * vor dem Installieren sehen muss – Paketname, Version, Mindest-Android, angefragte Rechte – und den Stand derselben
 * App am Gerät. Läuft im Daemon ({@code shell}, ohne PackageManager), darum liest es das binäre
 * {@code AndroidManifest.xml} selbst. Eigenbau nach dem öffentlichen Android-Format (Chunk-Typen aus
 * {@code ResourceTypes.h}), nichts kopiert.
 *
 * <p>Das ist eine <b>Vorprüfung</b> zur Anzeige. Maßgeblich bleiben die App-Seite ({@link FremdApkInstaller}: Android
 * selbst liest die APK mit {@code getPackageArchiveInfo} und prüft die Signatur) und der Android-Installer, der vor
 * dem Installieren noch einmal am Autobildschirm fragt.
 */
public final class FremdApk {

    private FremdApk() {}

    /** Höchstens so groß darf das Manifest in der APK sein (echte liegen weit darunter). */
    static final int MAX_MANIFEST = 4 * 1024 * 1024;
    /** Höchstens so viele Einträge darf die APK haben (Schutz vor ZIP-Bomben beim Durchzählen). */
    static final int MAX_EINTRAEGE = 200_000;

    // Chunk-Typen (Android ResourceTypes.h)
    static final int RES_STRING_POOL = 0x0001, RES_XML = 0x0003, RES_XML_START_ELEMENT = 0x0102,
            RES_XML_END_ELEMENT = 0x0103, RES_XML_RESOURCE_MAP = 0x0180;
    static final int UTF8_FLAG = 1 << 8;
    // Typen eines Attributwerts
    static final int TYPE_REFERENCE = 0x01, TYPE_STRING = 0x03, TYPE_INT_DEC = 0x10, TYPE_INT_HEX = 0x11,
            TYPE_INT_BOOLEAN = 0x12;
    // Ressourcen-IDs der Android-Attribute (stabil seit API 1 bzw. der genannten Version)
    static final int ATTR_NAME = 0x01010003, ATTR_SHARED_USER_ID = 0x0101000b, ATTR_VERSION_CODE = 0x0101021b,
            ATTR_VERSION_NAME = 0x0101021c, ATTR_MIN_SDK = 0x0101020c, ATTR_TARGET_SDK = 0x01010270;

    /** Was das Manifest sagt. Felder ohne Wert: null bzw. 0. */
    public static final class Manifest {
        public final String paket;
        public final long versionCode;
        public final String versionName;
        public final int minSdk, targetSdk;
        public final String sharedUserId;
        public final boolean split;
        public final List<String> rechte;
        /** Manifest nennt Google-Dienste (gms-Meta-Daten, Maps-Bibliothek, Google-Rechte). */
        public final boolean googleDienste;

        Manifest(String paket, long versionCode, String versionName, int minSdk, int targetSdk, String sharedUserId,
                 boolean split, List<String> rechte, boolean googleDienste) {
            this.paket = paket;
            this.versionCode = versionCode;
            this.versionName = versionName;
            this.minSdk = minSdk;
            this.targetSdk = targetSdk;
            this.sharedUserId = sharedUserId;
            this.split = split;
            this.rechte = Collections.unmodifiableList(rechte);
            this.googleDienste = googleDienste;
        }
    }

    /** Fehler beim Lesen mit Kennwort ({@code kein_apk}, {@code zip_doppelt}, {@code manifest}). */
    public static final class Fehler extends Exception {
        public final String grund;

        Fehler(String grund) {
            super(grund);
            this.grund = grund;
        }
    }

    // ------------------------------------------------------------------ APK lesen

    /**
     * Manifest aus der APK. Lehnt ab, wenn die Datei kein ZIP ist, kein Manifest hat oder einen Namen im
     * Zentralverzeichnis doppelt führt (zwei Leser könnten sonst Verschiedenes sehen).
     */
    public static Manifest lies(File apk) throws Fehler {
        try (ZipFile z = new ZipFile(apk)) {
            Set<String> namen = new HashSet<>();
            int n = 0;
            for (Enumeration<? extends ZipEntry> en = z.entries(); en.hasMoreElements(); ) {
                ZipEntry e = en.nextElement();
                if (++n > MAX_EINTRAEGE) throw new Fehler("kein_apk");
                if (!namen.add(e.getName())) throw new Fehler("zip_doppelt");
            }
            ZipEntry m = z.getEntry("AndroidManifest.xml");
            if (m == null || m.isDirectory()) throw new Fehler("kein_apk");
            byte[] daten;
            try (InputStream in = z.getInputStream(m)) {
                daten = begrenzt(in, MAX_MANIFEST);
            }
            if (daten == null) throw new Fehler("manifest");
            return manifest(daten);
        } catch (Fehler f) {
            throw f;
        } catch (IOException | RuntimeException e) {
            throw new Fehler("kein_apk");
        }
    }

    private static byte[] begrenzt(InputStream in, int max) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[16 * 1024];
        int r;
        while ((r = in.read(buf)) > 0) {
            if (b.size() + r > max) return null;
            b.write(buf, 0, r);
        }
        return b.toByteArray();
    }

    // ------------------------------------------------------------------ binäres XML

    /** Liest das binäre Manifest. Nie eine Ausnahme außer {@link Fehler} mit Grund {@code manifest}. */
    static Manifest manifest(byte[] axml) throws Fehler {
        try {
            return manifestRoh(axml);
        } catch (Fehler f) {
            throw f;
        } catch (RuntimeException e) {
            throw new Fehler("manifest");
        }
    }

    private static Manifest manifestRoh(byte[] axml) throws Fehler {
        ByteBuffer b = ByteBuffer.wrap(axml).order(ByteOrder.LITTLE_ENDIAN);
        if (axml.length < 8 || (b.getShort(0) & 0xffff) != RES_XML) throw new Fehler("manifest");
        int kopf = b.getShort(2) & 0xffff;
        long gesamt = b.getInt(4) & 0xffffffffL;
        if (kopf < 8 || gesamt > axml.length) throw new Fehler("manifest");
        String[] strings = new String[0];
        int[] resIds = new int[0];
        String paket = null, versionName = null, sharedUser = null;
        long versionCode = 0;
        int minSdk = 0, targetSdk = 0, tiefe = 0;
        boolean split = false, google = false, gesehen = false;
        List<String> rechte = new ArrayList<>();
        int pos = kopf;
        while (pos + 8 <= gesamt) {
            int typ = b.getShort(pos) & 0xffff;
            int hKopf = b.getShort(pos + 2) & 0xffff;
            long groesse = b.getInt(pos + 4) & 0xffffffffL;
            if (groesse < 8 || pos + groesse > gesamt || hKopf > groesse) throw new Fehler("manifest");
            if (typ == RES_STRING_POOL) {
                strings = stringPool(b, pos, (int) groesse);
            } else if (typ == RES_XML_RESOURCE_MAP) {
                int anzahl = (int) ((groesse - hKopf) / 4);
                resIds = new int[anzahl];
                for (int i = 0; i < anzahl; i++) resIds[i] = b.getInt(pos + hKopf + 4 * i);
            } else if (typ == RES_XML_END_ELEMENT) {
                tiefe = Math.max(0, tiefe - 1);
            } else if (typ == RES_XML_START_ELEMENT) {
                tiefe++;
                int ext = pos + hKopf;
                String name = str(strings, b.getInt(ext + 4));
                int attrStart = b.getShort(ext + 8) & 0xffff;
                int attrGroesse = b.getShort(ext + 10) & 0xffff;
                int attrAnzahl = b.getShort(ext + 12) & 0xffff;
                if (attrGroesse < 20) throw new Fehler("manifest");
                for (int i = 0; i < attrAnzahl; i++) {
                    int a = ext + attrStart + i * attrGroesse;
                    if (a + 20 > pos + groesse) throw new Fehler("manifest");
                    int nameIdx = b.getInt(a + 4);
                    int roh = b.getInt(a + 8);
                    int datenTyp = b.get(a + 15) & 0xff;
                    int daten = b.getInt(a + 16);
                    int id = nameIdx >= 0 && nameIdx < resIds.length ? resIds[nameIdx] : 0;
                    String aName = str(strings, nameIdx);
                    String sWert = datenTyp == TYPE_STRING ? str(strings, daten) : str(strings, roh);
                    if ("manifest".equals(name) && tiefe == 1) {
                        gesehen = true;
                        if ("package".equals(aName) && id == 0) paket = sWert;
                        else if ("split".equals(aName) && id == 0 && sWert != null && !sWert.isEmpty()) split = true;
                        else if (id == ATTR_VERSION_CODE || (id == 0 && "versionCode".equals(aName))) {
                            if (datenTyp == TYPE_INT_DEC || datenTyp == TYPE_INT_HEX) versionCode = daten & 0xffffffffL;
                            else if (sWert != null) versionCode = zahl(sWert);
                        } else if (id == ATTR_VERSION_NAME || (id == 0 && "versionName".equals(aName))) {
                            versionName = datenTyp == TYPE_REFERENCE ? null : sWert;
                        } else if (id == ATTR_SHARED_USER_ID || (id == 0 && "sharedUserId".equals(aName))) {
                            sharedUser = sWert;
                        }
                    } else if ("uses-sdk".equals(name)) {
                        int wert = (datenTyp == TYPE_INT_DEC || datenTyp == TYPE_INT_HEX) ? daten : 0;
                        if (id == ATTR_MIN_SDK || (id == 0 && "minSdkVersion".equals(aName))) minSdk = wert;
                        else if (id == ATTR_TARGET_SDK || (id == 0 && "targetSdkVersion".equals(aName))) targetSdk = wert;
                    } else if (("uses-permission".equals(name) || "uses-permission-sdk-23".equals(name))
                            && (id == ATTR_NAME || (id == 0 && "name".equals(aName))) && sWert != null) {
                        if (rechte.size() < 300 && !rechte.contains(sWert)) rechte.add(sWert);
                        if (sWert.startsWith("com.google.android.c2dm") || sWert.startsWith("com.google.android.gms")) {
                            google = true;
                        }
                    } else if (("meta-data".equals(name) || "uses-library".equals(name))
                            && (id == ATTR_NAME || (id == 0 && "name".equals(aName))) && sWert != null
                            && (sWert.startsWith("com.google.android.gms") || sWert.equals("com.google.android.maps"))) {
                        google = true;
                    }
                }
            }
            pos += (int) groesse;
        }
        if (!gesehen) throw new Fehler("manifest");
        return new Manifest(paket, versionCode, versionName, minSdk, targetSdk, sharedUser, split, rechte, google);
    }

    private static long zahl(String s) {
        try {
            return Long.parseLong(s.trim());
        } catch (Exception e) {
            return 0;
        }
    }

    private static String str(String[] pool, int idx) {
        return idx >= 0 && idx < pool.length ? pool[idx] : null;
    }

    static String[] stringPool(ByteBuffer b, int pos, int groesse) throws Fehler {
        int hKopf = b.getShort(pos + 2) & 0xffff;
        int anzahl = b.getInt(pos + 8);
        int flags = b.getInt(pos + 16);
        int start = b.getInt(pos + 20);
        if (anzahl < 0 || anzahl > 200_000 || hKopf < 28 || start < 0 || start > groesse) throw new Fehler("manifest");
        boolean utf8 = (flags & UTF8_FLAG) != 0;
        String[] out = new String[anzahl];
        for (int i = 0; i < anzahl; i++) {
            int off = b.getInt(pos + hKopf + 4 * i);
            int p = pos + start + off;
            if (off < 0 || p >= pos + groesse) throw new Fehler("manifest");
            out[i] = utf8 ? utf8(b, p, pos + groesse) : utf16(b, p, pos + groesse);
        }
        return out;
    }

    private static String utf8(ByteBuffer b, int p, int ende) throws Fehler {
        int z = b.get(p) & 0xff;            // Länge in UTF-16-Einheiten (nur übersprungen)
        p += (z & 0x80) != 0 ? 2 : 1;
        int len = b.get(p) & 0xff;
        if ((len & 0x80) != 0) {
            len = ((len & 0x7f) << 8) | (b.get(p + 1) & 0xff);
            p += 2;
        } else {
            p += 1;
        }
        if (p + len > ende) throw new Fehler("manifest");
        byte[] d = new byte[len];
        for (int i = 0; i < len; i++) d[i] = b.get(p + i);
        return new String(d, StandardCharsets.UTF_8);
    }

    private static String utf16(ByteBuffer b, int p, int ende) throws Fehler {
        int len = b.getShort(p) & 0xffff;
        if ((len & 0x8000) != 0) {
            len = ((len & 0x7fff) << 16) | (b.getShort(p + 2) & 0xffff);
            p += 4;
        } else {
            p += 2;
        }
        if (p + 2L * len > ende) throw new Fehler("manifest");
        char[] c = new char[len];
        for (int i = 0; i < len; i++) c[i] = (char) b.getShort(p + 2 * i);
        return new String(c);
    }

    // ------------------------------------------------------------------ Stand am Gerät

    /**
     * Stand einer App am Gerät. {@link #bekannt} = false, wenn das Lesen leer blieb oder abbrach – ein unbekannter
     * Stand ist nie „nicht installiert“ (wer entscheidet, lehnt dann ab).
     */
    public static final class Stand {
        public final boolean bekannt, installiert, system;
        public final long versionCode;
        public final String apkPfad;

        Stand(boolean bekannt, boolean installiert, boolean system, long versionCode, String apkPfad) {
            this.bekannt = bekannt;
            this.installiert = installiert;
            this.system = system;
            this.versionCode = versionCode;
            this.apkPfad = apkPfad;
        }

        static Stand unbekannt() {
            return new Stand(false, false, false, 0, null);
        }
    }

    static final String ENDE = "__PANOPTES_ENDE__";
    private static final Pattern PAKET = Pattern.compile("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+");
    private static final Pattern VC = Pattern.compile("versionCode:(\\d{1,19})");

    /** Gültiger Paketname (Buchstaben, Ziffern, Unterstrich, Punkte; mindestens zwei Teile; höchstens 200 Zeichen). */
    public static boolean gueltigerName(String p) {
        return p != null && p.length() <= 200 && PAKET.matcher(p).matches();
    }

    /** Liest den Stand über {@code cmd package}/{@code pm} (nur lesend). Paketname muss gültig sein. */
    public static Stand stand(LauncherPaket.Geraet g, String paket) {
        if (!gueltigerName(paket)) return Stand.unbekannt();
        try {
            String alle = g.shell("cmd package list packages --show-versioncode " + paket + "; echo " + ENDE, 10);
            if (alle == null || !alle.contains(ENDE)) return Stand.unbekannt();
            long vc = versionAusListe(alle, paket);
            if (vc < 0) return new Stand(true, false, false, 0, null);
            String sys = g.shell("cmd package list packages -s " + paket + "; echo " + ENDE, 10);
            if (sys == null || !sys.contains(ENDE)) return Stand.unbekannt();
            boolean system = versionAusListe(sys, paket) >= 0;
            String pfad = LauncherPaket.ausPfad(g.shell("pm path " + paket, 10));
            return new Stand(true, true, system, vc, pfad);
        } catch (Throwable t) {
            return Stand.unbekannt();
        }
    }

    /** versionCode genau dieses Pakets aus einer Paketliste (1, wenn ohne Zahl), −1 wenn nicht drin. */
    static long versionAusListe(String ausgabe, String paket) {
        if (ausgabe == null) return -1;
        for (String zeile : ausgabe.split("\\r?\\n")) {
            String t = zeile.trim();
            if (!t.startsWith("package:")) continue;
            String rest = t.substring("package:".length());
            int leer = rest.indexOf(' ');
            String name = leer < 0 ? rest : rest.substring(0, leer);
            if (!name.equals(paket)) continue;
            Matcher m = VC.matcher(rest);
            if (!m.find()) return 1;
            try {
                return Long.parseLong(m.group(1));
            } catch (NumberFormatException e) {
                return 1;
            }
        }
        return -1;
    }
}
