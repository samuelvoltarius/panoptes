package at.greenchili.surfmate.appupdate;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * 0.1.43.30 App-Prozess: installiert eine fremde APK, die der Daemon geprüft und der Nutzer am Autobildschirm mit
 * „Installieren“ freigegeben hat – über eine {@link PackageInstaller}-Sitzung. Android zeigt dabei <b>immer</b> seinen
 * eigenen Bestätigungsdialog ({@code STATUS_PENDING_USER_ACTION}); erst dort tippt der Nutzer „Installieren“.
 * Kein {@code pm install}, keine Shell, kein stilles Installieren.
 *
 * <p>Ablauf: Brücken-Befehl {@code apk} (nur vom Daemon, HMAC) → APK mit Einmal-Marke abholen
 * ({@code POST /api/apk/abholen}) → mit Androids eigenem Parser ({@code getPackageArchiveInfo}, prüft auch die
 * Signatur) gegen das vergleichen, was der Nutzer gesehen hat (Paket, Version, Zertifikat) → Sitzung schreiben →
 * commit → {@link FremdApkErgebnis} öffnet den Android-Dialog und meldet das Ende an den Daemon.
 */
public final class FremdApkInstaller {

    static final String TAG = "PanoptesApk";
    static final String ORDNER = "fremd_apk";
    static final String ACTION = "at.greenchili.surfmate.FREMD_APK_ERGEBNIS";
    static final String X_AUFTRAG = "auftrag", X_MARKE = "ergebnis";

    private FremdApkInstaller() {}

    /** Brücken-Befehl: startet im Hintergrund und antwortet sofort ({@code success} = angenommen). */
    public static JSONObject befehl(Context ctx, JSONObject req) {
        JSONObject r = new JSONObject();
        try {
            String auftrag = req.optString("auftrag", ""), marke = req.optString("marke", "");
            String ergebnis = req.optString("ergebnis", ""), paket = req.optString("paket", "");
            String zert = req.optString("zertifikat", "");
            long vc = req.optLong("versionCode", -1), groesse = req.optLong("groesse", -1);
            if (!auftrag.matches("[0-9a-f]{16}") || marke.isEmpty() || ergebnis.isEmpty() || !FremdApk.gueltigerName(paket)
                    || !zert.matches("[0-9a-f]{64}") || vc <= 0 || groesse <= 0 || groesse > FremdApkRegel.MAX_BYTES) {
                return r.put("success", false).put("grund", "befehl");
            }
            final Context app = ctx.getApplicationContext();
            Thread t = new Thread(() -> ablauf(app, auftrag, marke, ergebnis, paket, vc, zert, groesse), "fremd-apk");
            t.setDaemon(true);
            t.start();
            return r.put("success", true);
        } catch (Throwable e) {
            Log.w(TAG, "befehl", e);
            try {
                return r.put("success", false).put("grund", "fehler");
            } catch (Exception x) {
                return r;
            }
        }
    }

    static void ablauf(Context ctx, String auftrag, String marke, String ergebnis, String paket, long vc, String zert,
                       long groesse) {
        File datei = null;
        try {
            datei = abholen(ctx, auftrag, marke, groesse);
            if (datei == null) {
                melden(auftrag, ergebnis, "fehler", "abholen");
                return;
            }
            String g = vergleichen(ctx, datei, paket, vc, zert);
            if (g != null) {
                melden(auftrag, ergebnis, "fehler", g);
                return;
            }
            installieren(ctx, datei, auftrag, ergebnis, paket);
        } catch (Throwable t) {
            Log.w(TAG, "ablauf", t);
            melden(auftrag, ergebnis, "fehler", "ausnahme");
        } finally {
            if (datei != null) datei.delete();
        }
    }

    static File abholen(Context ctx, String auftrag, String marke, long groesse) throws Exception {
        File ordner = new File(ctx.getCacheDir(), ORDNER);
        if (!ordner.isDirectory() && !ordner.mkdirs()) return null;
        File[] alt = ordner.listFiles();
        if (alt != null) for (File f : alt) f.delete();
        File ziel = new File(ordner, auftrag + ".apk");
        HttpURLConnection c = null;
        try {
            c = at.greenchili.surfmate.util.DaemonHttpClient.open("/api/apk/abholen", "POST", 3000, 60000);
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            try (OutputStream o = c.getOutputStream()) {
                o.write(new JSONObject().put("id", auftrag).put("marke", marke).toString()
                        .getBytes(StandardCharsets.UTF_8));
            }
            if (c.getResponseCode() != 200) return null;
            long summe = 0;
            try (InputStream in = c.getInputStream(); java.io.FileOutputStream w = new java.io.FileOutputStream(ziel)) {
                byte[] b = new byte[64 * 1024];
                int n;
                while ((n = in.read(b)) > 0) {
                    summe += n;
                    if (summe > groesse || summe > FremdApkRegel.MAX_BYTES) {
                        ziel.delete();
                        return null;
                    }
                    w.write(b, 0, n);
                }
            }
            if (summe != groesse) {
                ziel.delete();
                return null;
            }
            return ziel;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** Androids eigener Parser: Paket, Version und Zertifikat müssen genau dem entsprechen, was am Display stand. */
    @SuppressWarnings("deprecation")
    static String vergleichen(Context ctx, File apk, String paket, long vc, String zert) {
        PackageManager pm = ctx.getPackageManager();
        int flags = Build.VERSION.SDK_INT >= 28 ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
        PackageInfo pi = pm.getPackageArchiveInfo(apk.getPath(), flags);
        if (pi == null) return "android_liest_nicht";
        if (!paket.equals(pi.packageName)) return "paket_anders";
        long v = Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
        if (v != vc) return "version_anders";
        Signature[] sig;
        if (Build.VERSION.SDK_INT >= 28) {
            if (pi.signingInfo == null || pi.signingInfo.hasMultipleSigners()) return "signatur";
            sig = pi.signingInfo.getApkContentsSigners();
        } else {
            sig = pi.signatures;
        }
        if (sig == null || sig.length != 1) return "signatur";
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(sig[0].toByteArray());
            StringBuilder sb = new StringBuilder();
            for (byte x : d) sb.append(String.format("%02x", x & 0xff));
            return zert.equals(sb.toString()) ? null : "signatur_anders";
        } catch (Exception e) {
            return "signatur";
        }
    }

    static void installieren(Context ctx, File apk, String auftrag, String ergebnis, String paket) throws Exception {
        PackageInstaller pi = ctx.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams p = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        p.setAppPackageName(paket);
        p.setSize(apk.length());
        int id = pi.createSession(p);
        PackageInstaller.Session s = pi.openSession(id);
        try {
            try (InputStream in = new FileInputStream(apk); OutputStream o = s.openWrite("base.apk", 0, apk.length())) {
                byte[] b = new byte[64 * 1024];
                int n;
                while ((n = in.read(b)) > 0) o.write(b, 0, n);
                s.fsync(o);
            }
            Intent i = new Intent(ACTION).setClass(ctx, FremdApkErgebnis.class)
                    .putExtra(X_AUFTRAG, auftrag).putExtra(X_MARKE, ergebnis);
            int pf = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            PendingIntent pend = PendingIntent.getBroadcast(ctx, id, i, pf);
            s.commit(pend.getIntentSender());
        } catch (Exception e) {
            s.abandon();
            throw e;
        } finally {
            s.close();
        }
    }

    /** Ende an den Daemon melden ({@code POST /api/apk/ergebnis}); der liest „installiert“ selbst zurück. */
    static void melden(String auftrag, String marke, String status, String detail) {
        HttpURLConnection c = null;
        try {
            c = at.greenchili.surfmate.util.DaemonHttpClient.open("/api/apk/ergebnis", "POST", 3000, 15000);
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            try (OutputStream o = c.getOutputStream()) {
                o.write(new JSONObject().put("id", auftrag).put("marke", marke).put("status", status)
                        .put("detail", detail == null ? "" : detail).toString().getBytes(StandardCharsets.UTF_8));
            }
            c.getResponseCode();
        } catch (Throwable t) {
            Log.w(TAG, "melden", t);
        } finally {
            if (c != null) c.disconnect();
        }
    }
}
