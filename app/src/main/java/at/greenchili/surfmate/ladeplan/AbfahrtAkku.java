package at.greenchili.surfmate.ladeplan;

import at.greenchili.surfmate.byd.BydDataCollector;
import at.greenchili.surfmate.byd.BydVehicleData;
import at.greenchili.surfmate.byd.cloud.BydCloudClient;
import at.greenchili.surfmate.byd.cloud.BydCloudConfig;
import at.greenchili.surfmate.byd.cloud.BydCloudDataProvider;
import at.greenchili.surfmate.byd.cloud.CloudCapabilities;
import at.greenchili.surfmate.byd.cloud.VehicleCloudSnapshot;
import at.greenchili.surfmate.byd.routing.VehicleCommandRouter;
import at.greenchili.surfmate.byd.routing.VehicleCommandRouter.CommandResult;
import at.greenchili.surfmate.byd.routing.VehicleCommandRouter.Outcome;
import at.greenchili.surfmate.logging.DaemonLogger;
import at.greenchili.surfmate.notifications.NotificationBus;
import at.greenchili.surfmate.notifications.NotificationEvent;
import at.greenchili.surfmate.server.Messages;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.ZoneId;

/**
 * 0.1.43.57 „Akku warm zur Abfahrt“: heizt den kalten Fahrakku vor der Abfahrt aus dem Ladeplan. Ab Werk aus.
 * Entscheidung in {@link AkkuWarmRegel}, Befehl nur über den vorhandenen Router ({@code BatteryHeatCommand}: Fähigkeit,
 * PIN und {@code CloudPowerGate} prüft er selbst).
 *
 * <p>Je Abfahrt höchstens ein Einschalten. Der Merker steht vor dem Senden in {@code abfahrt_akku.json}, damit nach
 * einem Neustart weder doppelt geheizt noch das Ausschalten vergessen wird. Ein unklares Ergebnis gilt als „heizt
 * vielleicht“ und wird trotzdem ausgeschaltet. Fährt das Auto schon, wartet das Ausschalten, bis es wieder aus ist
 * (bei laufendem Auto geht nie ein Cloud-Befehl hinaus).
 *
 * <p>Zurückgelesen wird aus dem Cloud-Stand, der ohnehin kommt. Nur wenn {@link #NACHFRAGE_MS} nach dem Befehl nichts
 * Neues da ist, folgen je Befehl höchstens {@link #MAX_FRAGEN} einzelne Abfragen über den vorhandenen Weg.
 */
public final class AbfahrtAkku {

    private static final DaemonLogger logger = DaemonLogger.getInstance("AbfahrtAkku");

    static final String KATEGORIE = "vehicle.battery.heat_on";
    static final int MAX_WARTEN = 6;
    static final int MAX_AUS = 5;
    static final int MAX_FRAGEN = 2;
    static final long MESSEN_VORHER_MS = 10 * 60_000L;
    static final long NACHFRAGE_MS = 6 * 60_000L;
    static final long NACHLESEN_MAX_MS = 10 * 60_000L;
    static final long AUS_ABSTAND_MS = 2 * 60_000L;
    static final long AUS_FRIST_MS = 12 * 60 * 60_000L;
    /** So lange nach dem Befehl zählt eine Lesung „heizt nicht“ noch nicht. */
    static final long ANLAUF_MS = 2 * 60_000L;

    static final String JA = "ja", NEIN = "nein", UNBEKANNT = "unbekannt", OHNE_KONTO = "ohne_konto";

    /** Letzte Lesung der Akkuheizung aus der BYD-Cloud. */
    static final class Rueck {
        final boolean heizt;
        final long um;

        Rueck(boolean heizt, long um) {
            this.heizt = heizt;
            this.um = um;
        }
    }

    interface Umgebung {
        long jetzt();

        BydVehicleData auto();

        CommandResult heizen(boolean an);

        /** null = nichts Verwertbares gelesen. */
        Rueck rueck();

        /** Eine einzelne Abfrage über den vorhandenen Weg. */
        void nachfragen();

        /** {@link #JA}, {@link #NEIN}, {@link #UNBEKANNT}, {@link #OHNE_KONTO}; ohne Abruf. */
        String kann();

        void meldeHeiztNoch();
    }

    private final Umgebung u;
    private final File datei;
    private final AkkuWarmRegel.TempReihe temp = new AkkuWarmRegel.TempReihe();
    private JSONObject z;
    private long wartenFuer;
    private int gewartet;
    /** Fertiger Text für die Seite: GET wartet so nie auf einen laufenden Cloud-Befehl. */
    private volatile String anzeige = "{}";

    AbfahrtAkku(File datei, Umgebung u) {
        this.datei = datei;
        this.u = u;
        this.z = lies();
        zeige();
    }

    /** Nur anzeigen, schaltet nie. */
    public JSONObject vorschau(JSONObject einstellungen, ZoneId zone, String land) throws JSONException {
        long jetzt = u.jetzt();
        JSONObject v = einstellungen.optJSONObject("akkuwarm");
        boolean an = v != null && v.optBoolean("an");
        JSONObject o = new JSONObject(anzeige).put("an", an);
        String kann = u.kann();
        if (!UNBEKANNT.equals(kann)) o.put("kann", kann);
        else if (!o.has("kann")) o.put("kann", UNBEKANNT);
        BydVehicleData d = u.auto();
        double t = AkkuWarmRegel.zellTemp(d);
        if (!Double.isNaN(t) && d.cellTempAtMs > 0 && Math.abs(jetzt - d.cellTempAtMs) <= AkkuWarmRegel.TEMP_MAX_ALTER_MS) {
            o.put("tempC", Math.round(t));
        }
        if (!an) return o;
        long[] ab = Planer.naechsteAbfahrt(einstellungen.optJSONObject("abfahrt"), jetzt, zone, land);
        return o.put("naechste", ab == null ? JSONObject.NULL : new JSONObject().put("abfahrt", ab[0])
                .put("start", ab[0] - v.optInt("vorlaufMin", 30) * 60_000L));
    }

    /** Läuft etwas, das noch ausgeschaltet werden muss? Dann braucht es den Takt auch bei Schalter aus. */
    synchronized boolean offen() {
        return z.has("laeuft");
    }

    /** Ein Takt (60 s). */
    public synchronized void takt(JSONObject einstellungen, ZoneId zone, String land) throws JSONException {
        long jetzt = u.jetzt();
        JSONObject v = einstellungen.optJSONObject("akkuwarm");
        boolean an = v != null && v.optBoolean("an");
        if (offen()) {
            messen();
            laufend(jetzt, an);
            return;
        }
        if (!an) return;
        long[] ab = Planer.naechsteAbfahrt(einstellungen.optJSONObject("abfahrt"), jetzt, zone, land);
        if (ab == null) return;
        long start = ab[0] - v.optInt("vorlaufMin", 30) * 60_000L;
        if (jetzt < start - MESSEN_VORHER_MS || z.optLong("fuer") == ab[0]) return;
        messen();
        if (jetzt < start) return;
        if (wartenFuer != ab[0]) {
            wartenFuer = ab[0];
            gewartet = 0;
        }
        if (ab[0] - jetzt < AbfahrtKlima.ZU_SPAET_MS) {
            merke(ab[0], jetzt, "zu_spaet", null);
            return;
        }
        AkkuWarmRegel.Lage l = AkkuWarmRegel.lage(u.auto(), temp.wert(jetzt), jetzt);
        int ohneKabelAb = v.optInt("ohneKabelAb");
        String grund = AkkuWarmRegel.start(l, v.optInt("unterC"), ohneKabelAb);
        if (AkkuWarmRegel.wartbar(grund) && ++gewartet < MAX_WARTEN) return;
        if (!AkkuWarmRegel.START.equals(grund)) {
            merke(ab[0], jetzt, grund, l);
            return;
        }
        starten(ab[0], ohneKabelAb, l, jetzt);
    }

    private void messen() {
        BydVehicleData d = u.auto();
        temp.melde(AkkuWarmRegel.zellTemp(d), d == null ? 0 : d.cellTempAtMs);
    }

    private void starten(long abfahrt, int ohneKabelAb, AkkuWarmRegel.Lage l, long jetzt) throws JSONException {
        Rueck vorher = u.rueck();
        if (vorher != null && vorher.heizt && jetzt - vorher.um <= NACHLESEN_MAX_MS) {
            merke(abfahrt, jetzt, "heizt_schon", l);   // von Hand eingeschaltet: nicht unseres, also auch nicht ausschalten
            return;
        }
        JSONObject altesLetztes = z.optJSONObject("letztes");
        z.put("laeuft", new JSONObject().put("abfahrt", abfahrt).put("seit", jetzt).put("ohneKabelAb", ohneKabelAb));
        // Stirbt der Prozess mitten im Senden, steht damit schon das Vorsichtige da: vielleicht angekommen
        z.put("fuer", abfahrt).put("letztes", new JSONObject().put("abfahrt", abfahrt).put("zeit", jetzt)
                .put("ergebnis", "unbestaetigt"));
        if (!schreibe()) {
            z.remove("laeuft");
            merke(abfahrt, jetzt, "fehler", l);
            return;
        }
        CommandResult r = u.heizen(true);
        String ergebnis = startErgebnis(r, u.kann());
        if ("ein".equals(ergebnis) || "unbestaetigt".equals(ergebnis)) {
            z.getJSONObject("laeuft").put("seit", u.jetzt());
        } else {
            z.remove("laeuft");   // sicher nicht beim Auto angekommen
            if (("besetzt".equals(ergebnis) || "zustand_unklar".equals(ergebnis)) && ++gewartet < MAX_WARTEN) {
                z.remove("fuer");
                z.remove("letztes");
                if (altesLetztes != null) z.put("letztes", altesLetztes);
                speichern();
                return;
            }
        }
        merke(abfahrt, jetzt, ergebnis, l);
    }

    /** Ergebnis-Code des Einschaltens. „unbestaetigt“ = der Befehl kann trotzdem angekommen sein. */
    static String startErgebnis(CommandResult r, String kann) {
        if (r == null) return "unbestaetigt";
        switch (r.outcome) {
            case SUCCESS: return "ein";
            case RATE_LIMITED: return "besetzt";
            case BLOCKED_DRIVING: return "zustand_unklar";
            case AUTH_REQUIRED: return OHNE_KONTO;
            case NOT_SUPPORTED: return NEIN.equals(kann) ? "kann_nicht" : "kann_unbekannt";
            default: return r.grund != null ? "abgelehnt" : "unbestaetigt";
        }
    }

    private void laufend(long jetzt, boolean an) throws JSONException {
        JSONObject lf = z.getJSONObject("laeuft");
        long ausUm = lf.optLong("ausUm");
        if (ausUm > 0) {
            nachlesenAus(lf, ausUm, jetzt);
            return;
        }
        AkkuWarmRegel.Lage l = AkkuWarmRegel.lage(u.auto(), temp.wert(jetzt), jetzt);
        if (!lf.has("grund")) {
            nachlesenAn(lf, jetzt);
            String grund = AkkuWarmRegel.ende(l, an, lf.optInt("ohneKabelAb"), lf.getLong("abfahrt"), jetzt);
            if (grund == null) return;
            lf.put("grund", grund).put("endeSeit", jetzt);
            speichern();
        }
        if (jetzt - lf.getLong("endeSeit") > AUS_FRIST_MS) {
            fertig("aus_offen", jetzt);
            return;
        }
        // Auto an: es heizt nach eigenem Ermessen, und die Cloud bleibt tabu. Sobald es aus ist, wird ausgeschaltet.
        if (Boolean.TRUE.equals(l.autoAn) || jetzt < lf.optLong("naechstes")) return;
        Rueck stand = u.rueck();
        if (stand != null && !stand.heizt && stand.um > lf.getLong("seit") + ANLAUF_MS && stand.um >= lf.getLong("endeSeit")) {
            fertig("aus_bestaetigt", jetzt);   // schon aus: nichts mehr zu senden
            return;
        }
        CommandResult r = u.heizen(false);
        jetzt = u.jetzt();
        if (r != null && r.outcome == Outcome.SUCCESS) {
            lf.put("ausUm", jetzt).put("fragen", 0);
        } else if (r != null && (r.outcome == Outcome.BLOCKED_DRIVING || r.outcome == Outcome.RATE_LIMITED)) {
            lf.put("naechstes", jetzt + AUS_ABSTAND_MS);   // nichts gesendet, zählt nicht als Versuch
        } else {
            fehlversuch(lf, jetzt);
            return;
        }
        speichern();
    }

    private void fehlversuch(JSONObject lf, long jetzt) throws JSONException {
        int n = lf.optInt("versuche") + 1;
        if (n >= MAX_AUS) {
            fertig("aus_fehler", jetzt);
            u.meldeHeiztNoch();
            return;
        }
        lf.put("versuche", n).put("naechstes", jetzt + n * AUS_ABSTAND_MS).remove("ausUm");
        speichern();
    }

    private void nachlesenAn(JSONObject lf, long jetzt) throws JSONException {
        JSONObject letztes = z.optJSONObject("letztes");
        if (letztes == null || letztes.optBoolean("bestaetigt")) return;
        long seit = lf.getLong("seit");
        Rueck r = u.rueck();
        if (r != null && r.um > seit && (r.heizt || r.um > seit + ANLAUF_MS)) {
            if (letztes.has("bestaetigt") && !r.heizt) return;
            letztes.put("bestaetigt", r.heizt);
            speichern();
        } else {
            frage(lf, seit, jetzt);
        }
    }

    private void nachlesenAus(JSONObject lf, long ausUm, long jetzt) throws JSONException {
        Rueck r = u.rueck();
        if (r != null && r.um > ausUm && (!r.heizt || r.um > ausUm + ANLAUF_MS)) {
            if (r.heizt) fehlversuch(lf, jetzt);
            else fertig("aus_bestaetigt", jetzt);
        } else if (jetzt - ausUm > NACHLESEN_MAX_MS) {
            fertig("aus_laut_befehl", jetzt);
        } else {
            frage(lf, ausUm, jetzt);
        }
    }

    private void frage(JSONObject lf, long seit, long jetzt) throws JSONException {
        int n = lf.optInt("fragen");
        if (n >= MAX_FRAGEN || jetzt - seit < NACHFRAGE_MS) return;
        lf.put("fragen", n + 1);
        speichern();
        u.nachfragen();
    }

    private void fertig(String ergebnis, long jetzt) throws JSONException {
        JSONObject lf = z.getJSONObject("laeuft");
        z.remove("laeuft");
        JSONObject letztes = z.optJSONObject("letztes");
        if (letztes != null) {
            letztes.put("ende", new JSONObject().put("zeit", jetzt).put("grund", lf.optString("grund")).put("ergebnis", ergebnis));
        }
        logger.info("Akku warm zur Abfahrt: Ende (" + lf.optString("grund") + "), " + ergebnis);
        speichern();
    }

    private void merke(long abfahrt, long jetzt, String ergebnis, AkkuWarmRegel.Lage l) throws JSONException {
        JSONObject e = new JSONObject().put("abfahrt", abfahrt).put("zeit", jetzt).put("ergebnis", ergebnis);
        if (l != null && !Double.isNaN(l.tempC)) e.put("tempC", Math.round(l.tempC));
        z.put("fuer", abfahrt).put("letztes", e);
        logger.info("Akku warm zur Abfahrt: " + ergebnis);
        speichern();
    }

    private void speichern() throws JSONException {
        String kann = u.kann();
        if (JA.equals(kann) || NEIN.equals(kann)) z.put("kann", kann);
        schreibe();
        zeige();
    }

    private void zeige() {
        try {
            JSONObject o = new JSONObject().put("laeuft", z.has("laeuft"));
            if (z.has("kann")) o.put("kann", z.get("kann"));
            if (z.has("letztes")) o.put("letztes", z.get("letztes"));
            anzeige = o.toString();
        } catch (JSONException e) {
            logger.warn("Anzeige: " + e.getMessage());
        }
    }

    private JSONObject lies() {
        try {
            if (datei.isFile()) return new JSONObject(new String(Files.readAllBytes(datei.toPath()), StandardCharsets.UTF_8));
        } catch (Exception e) {
            logger.warn("Zustand unlesbar: " + e.getClass().getSimpleName());
        }
        return new JSONObject();
    }

    private boolean schreibe() {
        try {
            File tmp = new File(datei.getPath() + ".tmp");
            Files.write(tmp.toPath(), z.toString().getBytes(StandardCharsets.UTF_8));
            Files.move(tmp.toPath(), datei.toPath(), StandardCopyOption.REPLACE_EXISTING);
            return true;
        } catch (Exception e) {
            logger.warn("Zustand nicht gespeichert: " + e.getClass().getSimpleName());
            return false;
        }
    }

    // ------------------------------------------------------------------ Laufzeit

    private static volatile long faehigkeitGefragt;

    /**
     * Beim Einschalten am Auto einmal bei BYD nachsehen, ob das Auto das kann (nur die Funktionsliste des Kontos, das
     * Auto wird nicht geweckt). Höchstens alle 10 min, im Hintergrund.
     */
    public static void faehigkeitHolen() {
        long jetzt = System.currentTimeMillis();
        if (!UNBEKANNT.equals(ECHT.kann()) || jetzt - faehigkeitGefragt < 10 * 60_000L) return;
        faehigkeitGefragt = jetzt;
        Thread t = new Thread(() -> {
            try {
                BydCloudClient c = BydCloudDataProvider.getInstance().getSharedClient();
                if (c != null) c.fetchCloudCapabilities(BydCloudConfig.fromUnifiedConfig().vin);
            } catch (Throwable e) {
                logger.warn("Fähigkeit nicht lesbar: " + e.getClass().getSimpleName());
            }
        }, "AkkuWarmFaehigkeit");
        t.setDaemon(true);
        t.start();
    }

    static final Umgebung ECHT = new Umgebung() {
        @Override public long jetzt() { return System.currentTimeMillis(); }

        @Override public BydVehicleData auto() {
            try {
                return BydDataCollector.getInstance().getData();
            } catch (Throwable t) {
                return null;
            }
        }

        @Override public CommandResult heizen(boolean an) {
            return VehicleCommandRouter.getInstance().execute(new VehicleCommandRouter.BatteryHeatCommand(an));
        }

        @Override public Rueck rueck() {
            VehicleCloudSnapshot s = BydCloudDataProvider.getInstance().getSnapshot();
            // Schläft das Auto, liefert BYD Nullen als Platzhalter: „heizt nicht“ gilt nur bei erreichbarem Auto
            if (s == null || !s.hasBatteryHeatState() || (s.batteryHeatState == 0 && !s.isOnline())) return null;
            long um = s.vehicleInfoTimestamp > 0 ? Math.min(s.vehicleInfoTimestamp, s.receivedAt) : s.receivedAt;
            return new Rueck(s.batteryHeatState > 0, um);
        }

        @Override public void nachfragen() {
            BydCloudDataProvider.getInstance().refreshLockStateIfStale();
        }

        @Override public String kann() {
            try {
                BydCloudConfig cfg = BydCloudConfig.fromUnifiedConfig();
                if (!cfg.isVerified()) return OHNE_KONTO;
                BydCloudClient c = BydCloudDataProvider.getInstance().getSharedClient();
                CloudCapabilities f = c == null ? null : c.getCachedCloudCapabilities(cfg.vin);
                return f == null ? UNBEKANNT : f.supports(CloudCapabilities.Feature.BATTERY_HEAT) ? JA : NEIN;
            } catch (Throwable t) {
                return UNBEKANNT;
            }
        }

        @Override public void meldeHeiztNoch() {
            try {
                NotificationBus.get().publish(new NotificationEvent(KATEGORIE, NotificationEvent.Severity.WARN,
                        Messages.get("notifications.akku_heizt_titel"), Messages.get("notifications.akku_heizt_text"),
                        "akku-heizt", "/local/vehicle-control.html", null));
            } catch (Throwable t) {
                logger.warn("Meldung: " + t.getClass().getSimpleName());
            }
        }
    };
}
