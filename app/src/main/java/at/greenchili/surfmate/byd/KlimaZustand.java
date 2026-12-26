package at.greenchili.surfmate.byd;

import at.greenchili.surfmate.byd.cloud.BydCloudDataProvider;
import at.greenchili.surfmate.byd.cloud.VehicleCloudSnapshot;
import at.greenchili.surfmate.byd.routing.VehicleCommandRouter;

/**
 * 0.1.38.7: <b>eine</b> Stelle, an der Panoptes den Klima-Zustand bewertet (Web, Handy-API, Launcher, Telegram, HA-Zustand lesen
 * alle das Ergebnis; 04.11.: „Klima aus“ bei laufendem Fernklima). Reihenfolge der Belege, wenn das Auto selbst schläft
 * (Zündung aus, SDK meldet 0 ohne Aussagekraft):
 * <ol>
 *   <li>frischer Cloud-Rücklese-Wert {@code airRunState} ({@link KlimaLaeuft}, 1 = läuft, gemessen am 04.11.2026 beim Fernklima);</li>
 *   <li>der eigene erfolgreiche Fern-Start „läuft laut Befehl bis HH:MM“ ({@link FernKlima}, nur Befehlsprotokoll);</li>
 *   <li>sonst „unbekannt“, nie „aus“ nur wegen lokal 0.</li>
 * </ol>
 * Läuft das Auto, gilt der lokale Zustand ({@code acStartState} 0/1) zuerst.
 */
public final class KlimaZustand {

    private KlimaZustand() {}

    /** {@code climate.fern} (laut Befehl) oder null: der letzte erfolgreiche Fern-Start, läuft noch bzw. vor kurzem beendet. */
    public static org.json.JSONObject fernJson() {
        try {
            return FernKlima.json(VehicleCommandRouter.getInstance().fernKlimaSitzung(), System.currentTimeMillis());
        } catch (Throwable t) {
            return null;
        }
    }

    /** Läuft im Stand eine Fern-Klima: aus der Cloud belegt oder laut eigenem Befehl. Liest nur Gemerktes, fragt nichts ab. */
    public static boolean fernLaeuft() {
        KlimaLaeuft.Ergebnis e = aktuell(false, -1);
        return KlimaLaeuft.LAEUFT.equals(e.zustand) || (e.befohlen && !KlimaLaeuft.AUS.equals(e.zustand));
    }

    /** Rein: Cloud-Beobachtung liegt vor dem Start der Fern-Sitzung (dann kein Beleg für sie). */
    static boolean vorDemStart(long beobachtetMs, long startMs) {
        return startMs > 0L && beobachtetMs < startMs;
    }

    /**
     * @param autoAn       Auto nachweislich an (lokale Klima-Werte gelten) bzw. DiLink 5
     * @param acStartState lokal 1 = an, 0 = aus, sonst −1
     */
    public static KlimaLaeuft.Ergebnis aktuell(boolean autoAn, int acStartState) {
        int air = -1;
        long airAlter = -1;
        try {
            VehicleCloudSnapshot cs = BydCloudDataProvider.getInstance().getSnapshot();
            if (cs != null && cs.airRunState >= 0) {
                air = cs.airRunState;
                long t = cs.vehicleInfoTimestamp > 0 ? Math.min(cs.vehicleInfoTimestamp, cs.receivedAt) : cs.receivedAt;
                airAlter = System.currentTimeMillis() - t;
            }
        } catch (Throwable ignored) {
            // ohne Cloud-Rücklesen bleibt es bei Befehl bzw. unbekannt
        }
        boolean befohlen = false;
        try {
            befohlen = VehicleCommandRouter.getInstance().isRemoteClimateActive();
            // 0.1.43.25: ein Cloud-Wert von VOR dem eigenen Fern-Start belegt nichts über diese Sitzung
            FernKlima.Sitzung s = VehicleCommandRouter.getInstance().fernKlimaSitzung();
            if (s != null && air >= 0 && airAlter >= 0
                    && vorDemStart(System.currentTimeMillis() - airAlter, s.startMs)) {
                air = -1;
                airAlter = -1;
            }
        } catch (Throwable ignored) {
            // wie oben
        }
        return KlimaLaeuft.bewerte(autoAn, acStartState < 0 ? -1 : acStartState, air, airAlter, befohlen);
    }
}
