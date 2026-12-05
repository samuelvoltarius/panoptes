package at.greenchili.surfmate.remote;

import android.content.Context;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.net.HttpURLConnection;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * App-Prozess: Band oben am Auto-Display, solange jemand die Fernansicht des ganzen Displays nutzt (05.12.). Text
 * „… sieht diesen Bildschirm“ und ein Knopf [Beenden], der sofort {@code POST /api/fernansicht/ende} am Daemon ruft
 * (Loopback vom Gerät selbst). Nur der Knopf nimmt Berührungen an, der Rest des Displays bleibt bedienbar.
 *
 * <p>Der Daemon frischt das Band regelmäßig auf; bleibt das aus ({@link FernansichtRegel#bandSichtbar}, Daemon weg),
 * verschwindet es von selbst. {@link #setzen} meldet zurück, ob es wirklich am Display steht – ohne Band gibt der
 * Daemon kein Bild heraus.
 */
public final class FernansichtBand {

    private static final String TAG = "FernansichtBand";
    private static final long TAKT_MS = 5_000L;
    private static final Handler HAUPT = new Handler(Looper.getMainLooper());

    private static View band;
    private static TextView textFeld;
    private static Button knopfFeld;
    private static Context app;
    private static volatile long aufgefrischt;
    private static boolean taktLaeuft;

    private FernansichtBand() {}

    /** Band zeigen/auffrischen ({@code an}) oder entfernen. Wartet kurz auf das Display; true = Band steht. */
    public static boolean setzen(Context ctx, boolean an, String text, String knopf) {
        app = ctx.getApplicationContext();
        aufgefrischt = an ? System.currentTimeMillis() : 0L;
        final CountDownLatch fertig = new CountDownLatch(1);
        final AtomicBoolean sichtbar = new AtomicBoolean(false);
        HAUPT.post(() -> {
            try {
                if (an) {
                    if (band == null) zeigen();
                    if (band != null) {
                        if (text != null && !text.trim().isEmpty()) textFeld.setText(text.trim());
                        if (knopf != null && !knopf.trim().isEmpty()) knopfFeld.setText(knopf.trim());
                        band.setContentDescription(textFeld.getText());
                    }
                    sichtbar.set(band != null && band.isAttachedToWindow());
                    if (!taktLaeuft) {
                        taktLaeuft = true;
                        HAUPT.postDelayed(FernansichtBand::takt, TAKT_MS);
                    }
                } else {
                    entfernen();
                }
            } finally {
                fertig.countDown();
            }
        });
        try {
            fertig.await(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return an && sichtbar.get();
    }

    private static void takt() {
        taktLaeuft = false;
        if (band == null) return;
        if (!FernansichtRegel.bandSichtbar(aufgefrischt, System.currentTimeMillis())) {
            entfernen();
            return;
        }
        taktLaeuft = true;
        HAUPT.postDelayed(FernansichtBand::takt, TAKT_MS);
    }

    private static void zeigen() {
        if (app == null) return;
        try {
            if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(app)) {
                Log.w(TAG, "Kein Overlay-Recht, Band nicht sichtbar");
                return;
            }
            float dichte = app.getResources().getDisplayMetrics().density;
            int pad = (int) (8 * dichte);
            LinearLayout reihe = new LinearLayout(app);
            reihe.setOrientation(LinearLayout.HORIZONTAL);
            reihe.setGravity(Gravity.CENTER_VERTICAL);
            reihe.setPadding(pad * 2, pad, pad, pad);
            GradientDrawable grund = new GradientDrawable();
            grund.setColor(0xF0C62828);
            grund.setCornerRadius(12 * dichte);
            reihe.setBackground(grund);

            TextView tv = new TextView(app);
            tv.setTextColor(0xFFFFFFFF);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
            tv.setText("Fernansicht");
            reihe.addView(tv);

            Button b = new Button(app);
            b.setAllCaps(false);
            b.setText("Beenden");
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
            b.setTextColor(0xFFC62828);
            GradientDrawable kg = new GradientDrawable();
            kg.setColor(0xFFFFFFFF);
            kg.setCornerRadius(10 * dichte);
            b.setBackground(kg);
            b.setMinHeight((int) (52 * dichte));   // groß genug für einen Tipp im Auto
            b.setPadding(pad * 3, pad, pad * 3, pad);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            blp.leftMargin = pad * 3;
            b.setOnClickListener(v -> beendenGetippt());
            reihe.addView(b, blp);

            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                            : WindowManager.LayoutParams.TYPE_SYSTEM_ALERT,
                    // nimmt keinen Fokus, Berührungen außerhalb gehen an die App darunter
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            lp.y = pad;
            ((WindowManager) app.getSystemService(Context.WINDOW_SERVICE)).addView(reihe, lp);
            band = reihe;
            textFeld = tv;
            knopfFeld = b;
        } catch (Throwable t) {
            Log.w(TAG, "Band zeigen fehlgeschlagen", t);
            band = null;
        }
    }

    private static void beendenGetippt() {
        entfernen();   // sofort weg; der Daemon beendet die Sitzung und gibt kein Bild mehr heraus
        new Thread(() -> {
            HttpURLConnection c = null;
            try {
                c = at.greenchili.surfmate.util.DaemonHttpClient.open("/api/fernansicht/ende", "POST", 3000, 5000);
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                try (java.io.OutputStream o = c.getOutputStream()) {
                    o.write("{}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                }
                c.getResponseCode();
            } catch (Throwable t) {
                Log.w(TAG, "Beenden fehlgeschlagen: " + t.getMessage());
            } finally {
                if (c != null) c.disconnect();
            }
        }, "FernansichtEnde").start();
    }

    private static void entfernen() {
        aufgefrischt = 0L;
        if (band == null) return;
        try {
            ((WindowManager) app.getSystemService(Context.WINDOW_SERVICE)).removeView(band);
        } catch (Throwable ignored) {
        }
        band = null;
        textFeld = null;
        knopfFeld = null;
    }
}
