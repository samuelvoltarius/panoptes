package at.greenchili.surfmate.appupdate;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.util.Log;

/**
 * 0.1.43.30 Rückmeldung der PackageInstaller-Sitzung ({@link FremdApkInstaller}). Nicht exportiert, nur über den
 * eigenen PendingIntent erreichbar.
 *
 * <ul>
 *   <li>{@code STATUS_PENDING_USER_ACTION}: Android will bestätigt haben → seinen eigenen Dialog öffnen. Panoptes
 *       tippt dort nie selbst.</li>
 *   <li>Erfolg, Abbruch, Fehler → an den Daemon melden ({@code installiert}/{@code abgebrochen}/{@code fehler}).</li>
 * </ul>
 */
public final class FremdApkErgebnis extends BroadcastReceiver {

    /** Rein: Status der Sitzung → Kennwort für den Daemon (null = Dialog öffnen, noch nicht fertig). */
    static String status(int s) {
        if (s == PackageInstaller.STATUS_PENDING_USER_ACTION) return null;
        if (s == PackageInstaller.STATUS_SUCCESS) return "installiert";
        if (s == PackageInstaller.STATUS_FAILURE_ABORTED) return "abgebrochen";
        return "fehler";
    }

    @Override
    public void onReceive(Context ctx, Intent intent) {
        if (intent == null || !FremdApkInstaller.ACTION.equals(intent.getAction())) return;
        final String auftrag = intent.getStringExtra(FremdApkInstaller.X_AUFTRAG);
        final String marke = intent.getStringExtra(FremdApkInstaller.X_MARKE);
        if (auftrag == null || marke == null) return;
        int s = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        String st = status(s);
        if (st == null) {
            Intent bestaetigen = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (bestaetigen == null) {
                melden(auftrag, marke, "fehler", "kein_dialog");
                return;
            }
            try {
                bestaetigen.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(bestaetigen);
            } catch (Throwable t) {
                Log.w(FremdApkInstaller.TAG, "Android-Dialog", t);
                melden(auftrag, marke, "fehler", "dialog");
            }
            return;
        }
        String msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        String sauber = msg == null ? "" : msg.replaceAll("[^A-Za-z0-9_ .:-]", "");
        String detail = "s" + s + (sauber.isEmpty() ? "" : ":" + sauber.substring(0, Math.min(80, sauber.length())));
        melden(auftrag, marke, st, detail);
    }

    private void melden(String auftrag, String marke, String status, String detail) {
        final PendingResult pr = goAsync();
        Thread t = new Thread(() -> {
            try {
                FremdApkInstaller.melden(auftrag, marke, status, detail);
            } finally {
                pr.finish();
            }
        }, "fremd-apk-ergebnis");
        t.setDaemon(true);
        t.start();
    }
}
