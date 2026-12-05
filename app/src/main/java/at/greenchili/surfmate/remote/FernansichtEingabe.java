package at.greenchili.surfmate.remote;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.os.Bundle;
import android.view.accessibility.AccessibilityNodeInfo;

import at.greenchili.surfmate.services.KeepAliveAccessibilityService;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * App-Prozess: Eingaben der Fernansicht (05.12.) über den vorhandenen Bedienungsdienst
 * {@link KeepAliveAccessibilityService} ({@code canPerformGestures}): Tippen, Halten, Wischen als Geste auf dem
 * Zentraldisplay, Zurück/Start/Übersicht als globale Aktion, Text ins fokussierte Eingabefeld. Läuft der Dienst
 * nicht, meldet das „a11y_fehlt“ und der Daemon nimmt {@code input} (ohne Text).
 *
 * <p>Ob die Eingabe überhaupt erlaubt ist (Recht, Stand, Sitzung), hat der Daemon vorher geprüft; hier wird nur
 * ausgeführt, was die HMAC-Brücke bringt.
 */
public final class FernansichtEingabe {

    private FernansichtEingabe() {}

    /** null = ausgeführt, sonst Grund. */
    public static String ausfuehren(String art, int x, int y, int x2, int y2, long dauerMs, String taste, String text) {
        KeepAliveAccessibilityService dienst = KeepAliveAccessibilityService.getInstance();
        if (dienst == null) return "a11y_fehlt";
        try {
            switch (art) {
                case FernansichtRegel.E_TIPPEN:
                    return geste(dienst, x, y, x, y, 60L);
                case FernansichtRegel.E_HALTEN:
                    return geste(dienst, x, y, x, y, FernansichtRegel.HALTEN_MS);
                case FernansichtRegel.E_WISCHEN:
                    return geste(dienst, x, y, x2, y2, FernansichtRegel.wischDauer(dauerMs));
                case FernansichtRegel.E_TASTE: {
                    int aktion = FernansichtRegel.T_ZURUECK.equals(taste) ? AccessibilityService.GLOBAL_ACTION_BACK
                            : FernansichtRegel.T_START.equals(taste) ? AccessibilityService.GLOBAL_ACTION_HOME
                            : FernansichtRegel.T_UEBERSICHT.equals(taste) ? AccessibilityService.GLOBAL_ACTION_RECENTS : -1;
                    if (aktion < 0) return "eingabe_ungueltig";
                    return dienst.performGlobalAction(aktion) ? null : "fehlgeschlagen";
                }
                case FernansichtRegel.E_TEXT:
                    return text(dienst, text);
                default:
                    return "eingabe_ungueltig";
            }
        } catch (Throwable t) {
            return "fehlgeschlagen";
        }
    }

    private static String geste(AccessibilityService dienst, int x, int y, int x2, int y2, long dauerMs) {
        Path weg = new Path();
        weg.moveTo(Math.max(0, x), Math.max(0, y));
        if (x2 != x || y2 != y) weg.lineTo(Math.max(0, x2), Math.max(0, y2));
        GestureDescription g = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(weg, 0, Math.max(1, dauerMs)))
                .build();
        CountDownLatch fertig = new CountDownLatch(1);
        AtomicBoolean ok = new AtomicBoolean(false);
        boolean angenommen = dienst.dispatchGesture(g, new AccessibilityService.GestureResultCallback() {
            @Override
            public void onCompleted(GestureDescription d) {
                ok.set(true);
                fertig.countDown();
            }

            @Override
            public void onCancelled(GestureDescription d) {
                fertig.countDown();
            }
        }, null);
        if (!angenommen) return "fehlgeschlagen";
        try {
            if (!fertig.await(dauerMs + 3_000L, TimeUnit.MILLISECONDS)) return "fehlgeschlagen";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "fehlgeschlagen";
        }
        return ok.get() ? null : "fehlgeschlagen";
    }

    /** Text ans Ende des fokussierten Eingabefelds hängen (auch Umlaute, anders als {@code input text}). */
    private static String text(AccessibilityService dienst, String text) {
        AccessibilityNodeInfo feld = dienst.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (feld == null || !feld.isEditable()) return "kein_eingabefeld";
        try {
            CharSequence alt = feld.getText();
            // Platzhaltertext (Hint) nicht übernehmen
            boolean hint = alt != null && feld.getHintText() != null && alt.toString().equals(feld.getHintText().toString());
            String neu = (alt == null || hint ? "" : alt.toString()) + text;
            Bundle b = new Bundle();
            b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, neu);
            return feld.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b) ? null : "fehlgeschlagen";
        } finally {
            feld.recycle();
        }
    }
}
