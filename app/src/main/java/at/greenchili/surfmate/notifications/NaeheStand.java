package at.greenchili.surfmate.notifications;

import at.greenchili.surfmate.ble.HandyBluetooth;
import at.greenchili.surfmate.logging.DaemonLogger;

import org.json.JSONObject;

import java.util.Collections;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 0.1.43.57 Ist ein bestimmtes Handy gerade am Auto? Nur aus Vorhandenem: Bluetooth-Verbindung mit dem Auto
 * ({@link HandyBluetooth}) und die geprüfte Bake vom Aufsperren beim Annähern. Kein Standort, kein Scan, kein Takt:
 * Gefragt wird nur, wenn gerade eine Meldung hinausgeht, nur bei Zündung an und höchstens alle {@link #GILT_MS}.
 */
public final class NaeheStand {

    interface Umgebung {
        long jetzt();
        /** Zündung sicher an? Im Stand wird Bluetooth nicht abgefragt. */
        boolean zuendungAn();
        JSONObject bluetooth();
    }

    static final long GILT_MS = 30_000L;
    /** So lange zählt eine geprüfte Annäherung als „am Auto“. */
    static final long ANNAEHERUNG_MS = 120_000L;

    private static final DaemonLogger logger = DaemonLogger.getInstance("NaeheStand");
    private static final NaeheStand INSTANZ = new NaeheStand(new Umgebung() {
        public long jetzt() { return android.os.SystemClock.elapsedRealtime(); }

        public boolean zuendungAn() {
            return at.greenchili.surfmate.monitor.AccMonitor.isAccStateAuthoritative()
                    && at.greenchili.surfmate.monitor.AccMonitor.isAccOn();
        }

        public JSONObject bluetooth() { return HandyBluetooth.fragen(0L, false); }
    });

    private final Umgebung u;
    private final Map<String, Long> angenaehert = new ConcurrentHashMap<>();
    private JSONObject antwort;
    private long gefragtMs = -1L;

    NaeheStand(Umgebung u) {
        this.u = u;
    }

    public static NaeheStand get() {
        return INSTANZ;
    }

    /** Die Bake dieses Handys wurde gerade am Auto empfangen (signierte Meldung geprüft). Stört das Aufsperren nie. */
    public void gesehen(String kopplung) {
        try {
            if (kopplung != null) angenaehert.put(kopplung, u.jetzt());
        } catch (Throwable t) {
            logger.debug("Annäherung nicht gemerkt: " + t.getClass().getSimpleName());
        }
    }

    /** Kann einige Sekunden dauern (Rückfrage an die App), nie auf dem Verteiler-Thread rufen. */
    public synchronized MeldeAbstand.Naehe naehe(String kopplung, String bt) {
        try {
            Long z = kopplung == null ? null : angenaehert.get(kopplung);
            if (z != null && frisch(z, u.jetzt(), ANNAEHERUNG_MS)) return MeldeAbstand.Naehe.NAH;
            if (bt == null || bt.isEmpty() || !u.zuendungAn()) return MeldeAbstand.Naehe.UNBEKANNT;
            if (gefragtMs < 0 || !frisch(gefragtMs, u.jetzt(), GILT_MS)) {
                antwort = null;
                antwort = u.bluetooth();
                gefragtMs = u.jetzt();
            }
            Boolean da = HandyBluetooth.dabei(antwort, Collections.singleton(bt));
            return da == null ? MeldeAbstand.Naehe.UNBEKANNT : da ? MeldeAbstand.Naehe.NAH : MeldeAbstand.Naehe.FERN;
        } catch (Throwable t) {
            logger.debug("Nähe nicht lesbar: " + t.getClass().getSimpleName());
            return MeldeAbstand.Naehe.UNBEKANNT;
        }
    }

    private static boolean frisch(long seit, long jetzt, long giltMs) {
        return jetzt >= seit && jetzt - seit < giltMs;
    }
}
