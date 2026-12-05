package at.greenchili.surfmate.appupdate;

import at.greenchili.surfmate.launcher.AppSperre;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 0.1.43.30 Apps aufs Zentraldisplay: die eine Entscheidung, ob eine fremde APK zur Installation angeboten wird, und
 * welche Warnungen der Nutzer am Autobildschirm sieht. Rein (keine Geräte-Aufrufe), darum voll testbar.
 *
 * <p>Ablehnen (ein Grund, nie installieren):
 * <ul>
 *   <li>größer als {@link #MAX_BYTES}, kein lesbares Manifest, Split-APK, ungültiger Paketname;</li>
 *   <li>Panoptes, Launcher, BYD-, Android-, Google-System-Namen, Fernzugang (harte Sperrliste aus {@link AppSperre}),
 *       und jede App, die am Gerät als System-App installiert ist;</li>
 *   <li>Signatur nicht lesbar (nur Schema v2/v3 mit genau einem Unterzeichner), System-UID ({@code android.uid.*});</li>
 *   <li>Update über eine installierte App mit anderem Zertifikat, ältere Version als installiert;</li>
 *   <li>Stand am Gerät nicht lesbar (fail-closed), Android zu alt ({@code minSdk}).</li>
 * </ul>
 * Warnungen (installieren geht, Nutzer entscheidet): Herkunft unbekannt (immer, außer der Fingerabdruck steht im
 * Katalog), sensible Rechte, Google-Dienste nötig, sehr altes Ziel-Android.
 */
public final class FremdApkRegel {

    private FremdApkRegel() {}

    /** Größenlimit je APK (Karten-Apps mit Offline-Daten laden ihre Karten später selbst). */
    public static final long MAX_BYTES = 150L * 1024 * 1024;

    /** Rechte, die der Nutzer vor dem Installieren sehen soll (Kamera, Mikrofon, Standort, Bildschirm, Installieren …). */
    static final Set<String> SENSIBEL = Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList(
            "android.permission.CAMERA",
            "android.permission.RECORD_AUDIO",
            "android.permission.ACCESS_FINE_LOCATION",
            "android.permission.ACCESS_BACKGROUND_LOCATION",
            "android.permission.READ_CONTACTS",
            "android.permission.READ_SMS",
            "android.permission.SEND_SMS",
            "android.permission.READ_CALL_LOG",
            "android.permission.CALL_PHONE",
            "android.permission.SYSTEM_ALERT_WINDOW",
            "android.permission.REQUEST_INSTALL_PACKAGES",
            "android.permission.INSTALL_PACKAGES",
            "android.permission.DELETE_PACKAGES",
            "android.permission.QUERY_ALL_PACKAGES",
            "android.permission.WRITE_SECURE_SETTINGS",
            "android.permission.WRITE_SETTINGS",
            "android.permission.MANAGE_EXTERNAL_STORAGE",
            "android.permission.READ_LOGS",
            "android.permission.BIND_ACCESSIBILITY_SERVICE",
            "android.permission.BIND_DEVICE_ADMIN",
            "android.permission.BIND_NOTIFICATION_LISTENER_SERVICE",
            "android.permission.PACKAGE_USAGE_STATS")));

    /** Ergebnis: {@link #grund} null = darf angeboten werden. */
    public static final class Urteil {
        public final String grund;
        public final List<String> warnungen;
        public final List<String> sensibleRechte;
        public final boolean update;

        Urteil(String grund, List<String> warnungen, List<String> sensibleRechte, boolean update) {
            this.grund = grund;
            this.warnungen = Collections.unmodifiableList(warnungen);
            this.sensibleRechte = Collections.unmodifiableList(sensibleRechte);
            this.update = update;
        }

        public boolean ok() {
            return grund == null;
        }
    }

    static Urteil nein(String grund) {
        return new Urteil(grund, new ArrayList<>(), new ArrayList<>(), false);
    }

    /** Geschützt: nie installieren oder überschreiben, egal was das Gerät meldet. */
    public static boolean geschuetzt(String paket) {
        if (paket == null) return true;
        String p = paket.trim().toLowerCase(Locale.ROOT);
        return AppSperre.hartGesperrt(p) || p.equals(LauncherPaket.PAKET) || p.equals(AppSperre.EIGENES_PAKET)
                || p.startsWith("com.bydauto") || p.startsWith("com.byd");
    }

    /**
     * @param groesse       Bytes der APK
     * @param m             Manifest (null = nicht lesbar)
     * @param zertifikat    SHA-256 des Signaturzertifikats (null = nicht lesbar)
     * @param stand         Stand am Gerät (null = unbekannt)
     * @param zertInstalliert SHA-256 der installierten App (null = nicht lesbar)
     * @param geraetSdk     Android-API des Autos
     * @param katalogZert   bekannte Fingerabdrücke aus dem Katalog für dieses Paket (leer = keine)
     */
    public static Urteil pruefe(long groesse, FremdApk.Manifest m, String zertifikat, FremdApk.Stand stand,
                                String zertInstalliert, int geraetSdk, Set<String> katalogZert) {
        if (groesse <= 0) return nein("leer");
        if (groesse > MAX_BYTES) return nein("zu_gross");
        if (m == null) return nein("kein_apk");
        if (m.split) return nein("split_apk");
        if (!FremdApk.gueltigerName(m.paket)) return nein("name_ungueltig");
        if (geschuetzt(m.paket)) return nein("geschuetzt");
        if (m.sharedUserId != null && m.sharedUserId.startsWith("android.uid")) return nein("system_uid");
        if (zertifikat == null || !zertifikat.matches("[0-9a-f]{64}")) return nein("signatur_unlesbar");
        if (m.versionCode <= 0) return nein("version_fehlt");
        if (geraetSdk > 0 && m.minSdk > geraetSdk) return nein("android_zu_alt");
        if (stand == null || !stand.bekannt) return nein("stand_unbekannt");
        boolean update = stand.installiert;
        if (update) {
            if (stand.system) return nein("system_app");
            if (zertInstalliert == null) return nein("signatur_installiert_unlesbar");
            if (!zertInstalliert.equals(zertifikat)) return nein("fremde_signatur");
            if (m.versionCode < stand.versionCode) return nein("aelter");
        }
        List<String> w = new ArrayList<>();
        if (katalogZert == null || !katalogZert.contains(zertifikat)) w.add("herkunft_unbekannt");
        List<String> sensibel = new ArrayList<>();
        for (String r : m.rechte) if (SENSIBEL.contains(r)) sensibel.add(r);
        if (!sensibel.isEmpty()) w.add("rechte");
        if (m.googleDienste) w.add("google_dienste");
        if (m.targetSdk > 0 && m.targetSdk < 23) w.add("altes_android");
        if (update && m.versionCode == stand.versionCode) w.add("gleiche_version");
        return new Urteil(null, w, sensibel, update);
    }
}
