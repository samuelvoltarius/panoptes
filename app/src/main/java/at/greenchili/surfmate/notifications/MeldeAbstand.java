package at.greenchili.surfmate.notifications;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 0.1.43.57 Meldeabstand je Handy: „am Auto still“ mit Mindestabstand. Reine Entscheidung ohne Android.
 *
 * <p>Es gilt eine Erlaubnisliste: Nur {@link #DARF_STILL} darf leiser werden. Alles andere (Alarm, Stoß, Abschleppen,
 * Fremdfahrt, offen gelassen, aufgesperrt, jede neue oder unbekannte Kategorie und alles Kritische) kommt immer wie
 * bisher. Unbekannte Nähe heißt melden.
 */
public final class MeldeAbstand {

    public enum Naehe { NAH, FERN, UNBEKANNT }

    /** NORMAL = wie bisher, LEISE = zustellen ohne Ton, ZURUECK = nicht aufs Handy (steht in Panoptes unter „Meldungen“). */
    public enum Urteil { NORMAL, LEISE, ZURUECK }

    /** Wählbare Mindestabstände in Minuten, 0 = keiner. */
    public static final List<Integer> ABSTAENDE = Collections.unmodifiableList(Arrays.asList(0, 5, 15, 30, 60));

    static final Set<String> DARF_STILL = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "camping.hinweis",
            "gewohnheit.probe",
            "genai.insight",
            "automation.action",
            "parking.session.started", "parking.session.ended",
            "vehicle.charging.started", "vehicle.charging.stopped", "vehicle.charging.full",
            "vehicle.health.soh.frame_mismatch",
            "network.hotspot.limit",
            "system.updates", "vehicle.byd_update",
            "pflege.faellig")));

    /** Wahl einer Kopplung. {@code bt} = Kurzwert des Bluetooth-Geräts ({@code HandyBluetooth.kurzwert}) oder leer. */
    public static final class Wahl {
        public static final Wahl WERK = new Wahl(false, 0, "");
        public final boolean nahStill;
        public final int abstandMin;
        public final String bt;

        public Wahl(boolean nahStill, int abstandMin, String bt) {
            this.nahStill = nahStill;
            this.abstandMin = ABSTAENDE.contains(abstandMin) ? abstandMin : 0;
            this.bt = bt != null && bt.matches("[0-9a-f]{16}") ? bt : "";
        }
    }

    private MeldeAbstand() {}

    public static boolean darfStill(String kategorie, NotificationEvent.Severity stufe) {
        return kategorie != null && stufe != null && stufe != NotificationEvent.Severity.CRITICAL
                && DARF_STILL.contains(kategorie);
    }

    /**
     * Leise ja, zurückhalten nie: Die Lademeldungen führen am Handy auch die Ladeanzeige, und eigene Regeln hat der
     * Nutzer ausdrücklich bestellt.
     */
    static boolean nieZurueck(String kategorie) {
        return kategorie.startsWith("vehicle.charging.") || "automation.action".equals(kategorie);
    }

    /**
     * @param letzteMs Zeit der letzten Meldung, die dieses Handy am Auto leise bekam, 0 = keine
     * @param jetztMs  dieselbe Uhr; läuft sie rückwärts, zählt der alte Wert nicht
     */
    public static Urteil urteil(Wahl w, String kategorie, NotificationEvent.Severity stufe, Naehe naehe,
                                long letzteMs, long jetztMs) {
        if (w == null || !w.nahStill || naehe != Naehe.NAH || !darfStill(kategorie, stufe)) return Urteil.NORMAL;
        if (w.abstandMin > 0 && !nieZurueck(kategorie) && letzteMs > 0) {
            long her = jetztMs - letzteMs;
            if (her >= 0 && her < w.abstandMin * 60_000L) return Urteil.ZURUECK;
        }
        return Urteil.LEISE;
    }
}
