package at.greenchili.surfmate.ladeplan;

import at.greenchili.surfmate.byd.BydVehicleData;
import at.greenchili.surfmate.byd.routing.CloudPowerGate;

import org.json.JSONObject;

/**
 * 0.1.43.57 „Akku warm zur Abfahrt“: die Entscheidung, rein und ohne Uhr, Auto oder Netz. {@link AbfahrtAkku} führt aus.
 *
 * <p>Gestartet wird nur, wenn alles belegt ist: Auto aus (frisch), Akkutemperatur zweimal nacheinander gelesen, frisch,
 * plausibel, ohne Sprung und unter der Grenze, dazu entweder am Kabel oder genug Akku. Unbekannt heißt nie „ja“.
 */
final class AkkuWarmRegel {

    static final int[] VORLAUF = {20, 30, 45, 60};
    static final int[] UNTER_C = {0, 5, 10, 15};
    /** Ohne Kabel erst ab so viel Akku; 0 = ohne Kabel nie. */
    static final int[] OHNE_KABEL_AB = {0, 30, 40, 50, 60, 80};

    /** Darunter auch am Kabel nicht (wie {@link AbfahrtKlima#MIN_SOC}). */
    static final int MIN_SOC = AbfahrtKlima.MIN_SOC;
    /** Ab hier ist der Akku warm genug, dann endet das Heizen vor der Abfahrt. Annahme, nicht am Auto gemessen. */
    static final double WARM_C = 20;
    /** Der Sammler liest im Stand alle 90 bis 180 s. */
    static final long TEMP_MAX_ALTER_MS = 5 * 60_000L;
    static final long TEMP_PAAR_MS = 15 * 60_000L;
    static final double SPRUNG_K = 5;

    static final String START = "start";

    private AkkuWarmRegel() {}

    static JSONObject standard() throws org.json.JSONException {
        return new JSONObject().put("an", false).put("vorlaufMin", 30).put("unterC", 10).put("ohneKabelAb", 50);
    }

    /** null = gültig, sonst Fehlergrund. */
    static String pruefe(JSONObject v) {
        boolean ok = v != null && v.opt("an") instanceof Boolean && erlaubt(v.opt("vorlaufMin"), VORLAUF)
                && erlaubt(v.opt("unterC"), UNTER_C) && erlaubt(v.opt("ohneKabelAb"), OHNE_KABEL_AB);
        return ok ? null : "akkuwarm_ungueltig";
    }

    private static boolean erlaubt(Object w, int[] werte) {
        if (!(w instanceof Number)) return false;
        for (int e : werte) if (((Number) w).doubleValue() == e) return true;
        return false;
    }

    /** Was über das Auto bekannt ist; NaN bzw. null = unbekannt. */
    static final class Lage {
        /** TRUE = frisch belegt an, FALSE = frisch belegt aus, null = unklar. */
        Boolean autoAn;
        /** Akkutemperatur, nur wenn {@link TempReihe} sie für verlässlich hält. */
        double tempC = Double.NaN;
        double soc = Double.NaN;
        Boolean kabel;
    }

    static Lage lage(BydVehicleData d, double tempC, long jetzt) {
        Lage l = new Lage();
        l.tempC = tempC;
        if (d == null) return l;
        long alter = d.powerLevelAtMs > 0 ? jetzt - d.powerLevelAtMs : -1;
        if (d.powerLevel != BydVehicleData.UNAVAILABLE && alter >= 0 && alter <= CloudPowerGate.MAX_AGE_MS) {
            if (d.powerLevel == 0) l.autoAn = false;
            else if (d.powerLevel > 0) l.autoAn = true;
        }
        if (d.socPercent > 0 && d.socPercent <= 100) l.soc = d.socPercent;
        // 1 = kein Stecker, 2 bis 4 = Ladestecker, 5 = das Auto gibt Strom ab (kein Netzstrom)
        if (d.chargingGunState >= 2 && d.chargingGunState <= 4) l.kabel = true;
        else if (d.chargingGunState == 1 || d.chargingGunState == 5) l.kabel = false;
        return l;
    }

    /** Mittel der Zellen, sonst Mitte aus kältester und wärmster; NaN bei Lücken und Widersprüchen. */
    static double zellTemp(BydVehicleData d) {
        if (d == null) return Double.NaN;
        double hoch = d.highCellTempC, tief = d.lowCellTempC;
        boolean paar = !Double.isNaN(hoch) && !Double.isNaN(tief);
        if (paar && tief > hoch) return Double.NaN;
        double t = !Double.isNaN(d.avgCellTempC) ? d.avgCellTempC : paar ? (hoch + tief) / 2 : Double.NaN;
        if (paar && (t < tief - 1 || t > hoch + 1)) return Double.NaN;
        return t >= -35 && t <= 60 ? t : Double.NaN;
    }

    /** Glaubt einer Temperatur erst, wenn zwei verschiedene Lesungen nacheinander zusammenpassen. */
    static final class TempReihe {
        private double letzte = Double.NaN;
        private long letzteUm;
        private boolean stabil;

        void melde(double t, long um) {
            if (um > 0 && um == letzteUm) return;   // dieselbe Lesung
            if (Double.isNaN(t) || um <= 0 || um < letzteUm) {
                letzte = Double.NaN;
                letzteUm = 0;
                stabil = false;
                return;
            }
            stabil = !Double.isNaN(letzte) && um - letzteUm <= TEMP_PAAR_MS && Math.abs(t - letzte) <= SPRUNG_K;
            letzte = t;
            letzteUm = um;
        }

        /** Verlässliche, frische Temperatur oder NaN. */
        double wert(long jetzt) {
            long alter = jetzt - letzteUm;
            return stabil && alter >= 0 && alter <= TEMP_MAX_ALTER_MS ? letzte : Double.NaN;
        }
    }

    /** {@link #START} oder der Grund, warum nicht. {@link #wartbar} sagt, ob ein späterer Takt noch helfen kann. */
    static String start(Lage l, int unterC, int ohneKabelAb) {
        if (l.autoAn == null) return "zustand_unklar";
        if (l.autoAn) return "auto_an";
        if (l.soc < MIN_SOC) return "akku_niedrig";
        if (!Boolean.TRUE.equals(l.kabel)) {
            if (ohneKabelAb <= 0) return "kein_kabel";
            if (Double.isNaN(l.soc)) return "akku_unbekannt";
            if (l.soc < ohneKabelAb) return "akku_niedrig";
        }
        if (Double.isNaN(l.tempC)) return "temperatur_unbekannt";
        return l.tempC < unterC ? START : "warm_genug";
    }

    static boolean wartbar(String grund) {
        return "zustand_unklar".equals(grund) || "akku_unbekannt".equals(grund) || "temperatur_unbekannt".equals(grund);
    }

    /** Grund, das Heizen zu beenden, oder null = weiter. */
    static String ende(Lage l, boolean gewollt, int ohneKabelAb, long abfahrt, long jetzt) {
        if (!gewollt) return "abgeschaltet";
        if (jetzt >= abfahrt) return "abfahrt";
        if (l.tempC >= WARM_C) return "warm";
        if (l.soc < MIN_SOC) return "akku_grenze";
        if (Boolean.FALSE.equals(l.kabel) && (ohneKabelAb <= 0 || l.soc < ohneKabelAb)) return "akku_grenze";
        return null;
    }
}
