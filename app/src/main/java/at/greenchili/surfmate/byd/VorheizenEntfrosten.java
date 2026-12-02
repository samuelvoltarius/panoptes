package at.greenchili.surfmate.byd;

import at.greenchili.surfmate.byd.routing.VehicleCommandRouter;
import at.greenchili.surfmate.byd.routing.VehicleCommandRouter.CommandResult;
import at.greenchili.surfmate.byd.routing.VehicleCommandRouter.VehicleCommand;
import at.greenchili.surfmate.logging.DaemonLogger;

import org.json.JSONObject;

/**
 * 0.1.43.25 Knopf „Vorheizen + Entfrosten“ (02.12.).
 *
 * <p>Befund im Auto (02.12., 23:32–23:34): Während eine Cloud-Klima (OPENAIR) läuft, nimmt das Auto lokal
 * {@code setFrontDefrost(true)} an, obwohl ACC aus ist; ohne laufende Cloud-Klima wirken lokale Klimabefehle bei ACC aus
 * nicht. Ob die Scheibe wirklich heizt, ist nicht belegt (Cloud {@code frontDefrostStatus} steht immer auf 1).
 *
 * <p>Ablauf:
 * <ol>
 *   <li>genau ein OPENAIR über den Router ({@link VehicleCommandRouter.ClimateRemoteOnCommand}: Power-Gate, Gast mit
 *       signiertem userType, höchstens einmal gesendet);</li>
 *   <li>erst nach Erfolg und {@link #WARTE_MS} genau ein {@code FrontDefrostCommand(true)} (lokal per SDK);</li>
 *   <li>scheitert OPENAIR: kein Entfrosten, klarer Grund {@code openair_fehlgeschlagen};</li>
 *   <li>Aus: vor jedem CLOSEAIR (Knopf, Handy, Web) Entfrosten AUS ({@link #vorKlimaAus()}); am Ende der Laufzeit
 *       Entfrosten AUS, wenn es an ist, sonst nichts erzwingen.</li>
 * </ol>
 * Heckscheibe bewusst nicht: lokal bei ACC aus nicht beobachtet, zusätzlicher Strom, die Frontscheibe ist die für die
 * Sicht entscheidende. Kein neuer Cloud-Befehl (die Cloud bietet für den Surf kein Entfrosten, 1018/1019 fehlen).
 */
public final class VorheizenEntfrosten {

    private static final DaemonLogger logger = DaemonLogger.getInstance("VorheizenEntfrosten");

    /** Wartezeit nach bestätigtem OPENAIR, bevor das Entfrosten lokal gesendet wird. */
    public static final long WARTE_MS = 25_000L;

    public static final String GRUND_WERTE = "werte";
    public static final String GRUND_OPENAIR = "openair_fehlgeschlagen";

    /** Router und Zeitgeber (Laufzeit bzw. Test). */
    public interface Umgebung {
        CommandResult ausfuehren(VehicleCommand cmd);
        void spaeter(long ms, Runnable r);
        /** {@code climate.fern} (laut Befehl) für den Timer-Hinweis. */
        default JSONObject fern() {
            return KlimaZustand.fernJson();
        }
    }

    private final Umgebung u;
    /** Jede neue Sitzung bzw. jedes Aus erhöht die Nummer; geplante Schritte einer alten Sitzung verfallen. */
    private long sitzung;
    private boolean entfrostenAn;
    private String zustand = "aus";

    public VorheizenEntfrosten(Umgebung u) {
        this.u = u;
    }

    /**
     * Startet die Sitzung. {@code tempSdk} in der SDK-Skala (wie {@code klima_an}), {@code minuten} 10/15/20/25/30.
     * Antwort sofort nach dem OPENAIR-Ergebnis; das Entfrosten folgt nach {@link #WARTE_MS}.
     */
    public JSONObject starten(double tempSdk, int minuten) throws Exception {
        if (Double.isNaN(tempSdk) || minuten < 10 || minuten > 30 || minuten % 5 != 0) return fehler(GRUND_WERTE, null);
        VehicleCommandRouter.ClimateRemoteOnCommand open =
                new VehicleCommandRouter.ClimateRemoteOnCommand((int) Math.round(tempSdk), minuten);
        if (!open.hasCloudPath()) return fehler(GRUND_WERTE, null);
        final long id;
        synchronized (this) {
            id = ++sitzung;   // eine laufende alte Sitzung verfällt (ihr Entfrosten-Aus bleibt Sache von vorKlimaAus)
            zustand = "openair";
        }
        CommandResult r = u.ausfuehren(open);   // genau einmal
        if (r == null || r.outcome != VehicleCommandRouter.Outcome.SUCCESS) {
            synchronized (this) {
                if (sitzung == id) zustand = "aus";
            }
            logger.info("OPENAIR nicht erfolgreich – kein Entfrosten: " + (r == null ? "null" : r.outcome));
            return fehler(GRUND_OPENAIR, r);
        }
        synchronized (this) {
            if (sitzung != id) return fehler(GRUND_OPENAIR, r);   // inzwischen abgebrochen
            zustand = "warte_entfrosten";
        }
        u.spaeter(WARTE_MS, () -> entfrostenEin(id));
        u.spaeter(minuten * 60_000L, () -> laufzeitEnde(id));
        return new JSONObject().put("ok", true).put("klima", "laeuft")
                .put("entfrosten", "geplant").put("entfrostenInSekunden", WARTE_MS / 1000L)
                .put("minuten", minuten);
    }

    void entfrostenEin(long id) {
        synchronized (this) {
            if (sitzung != id || entfrostenAn) return;
        }
        CommandResult r = u.ausfuehren(new VehicleCommandRouter.FrontDefrostCommand(true));   // genau einmal
        synchronized (this) {
            boolean ok = r != null && r.outcome == VehicleCommandRouter.Outcome.SUCCESS;
            if (sitzung != id) {
                // Während des Sendens ausgeschaltet: angenommenes Entfrosten gleich wieder aus (einmal).
                if (ok) u.ausfuehren(new VehicleCommandRouter.FrontDefrostCommand(false));
                return;
            }
            entfrostenAn = ok;
            zustand = ok ? "laeuft" : "entfrosten_abgelehnt";
            logger.info("Entfrosten vorne lokal: " + (r == null ? "null" : r.outcome));
        }
    }

    void laufzeitEnde(long id) {
        synchronized (this) {
            if (sitzung != id) return;
            sitzung++;
            zustand = "aus";
            if (!entfrostenAn) return;
            entfrostenAn = false;
        }
        // Laufzeit vorbei: Entfrosten aus, wenn es lief; nichts erzwingen (die Cloud-Klima endet von selbst).
        CommandResult r = u.ausfuehren(new VehicleCommandRouter.FrontDefrostCommand(false));
        logger.info("Laufzeit-Ende, Entfrosten aus: " + (r == null ? "null" : r.outcome));
    }

    /**
     * Vor jedem CLOSEAIR aufrufen: bricht geplante Schritte ab und schaltet ein laufendes Entfrosten einmal aus.
     * Ohne Sitzung: nichts (null).
     */
    public CommandResult vorKlimaAus() {
        boolean aus;
        synchronized (this) {
            sitzung++;
            zustand = "aus";
            aus = entfrostenAn;
            entfrostenAn = false;
        }
        if (!aus) return null;
        return u.ausfuehren(new VehicleCommandRouter.FrontDefrostCommand(false));
    }

    /** Knopf „Aus“: erst Entfrosten aus, dann genau ein CLOSEAIR über den Router (Gate liest bei Bedarf frisch). */
    public JSONObject stoppen() throws Exception {
        CommandResult entfrosten = vorKlimaAus();
        CommandResult klima = u.ausfuehren(new VehicleCommandRouter.ClimateRemoteOffCommand());
        boolean ok = klima != null && klima.outcome == VehicleCommandRouter.Outcome.SUCCESS;
        JSONObject o = new JSONObject().put("ok", ok);
        if (!ok) {
            // 0.1.43.25: CLOSEAIR gesperrt/unklar → Hinweis auf den Cloud-Timer statt Fehler (Tor unverändert)
            JSONObject t = FernKlima.timer(u.fern(), System.currentTimeMillis(), null);
            if (t != null) {
                o.put("ok", true).put("gesendet", false).put("timer", t).put("text", t.optString("text"));
            }
        }
        o.put("entfrosten", entfrosten == null ? "war_aus" : entfrosten.outcome.name().toLowerCase(java.util.Locale.ROOT));
        o.put("klima", klima == null ? "fehler" : klima.outcome.name().toLowerCase(java.util.Locale.ROOT));
        if (!o.optBoolean("ok") && klima != null && klima.displayMessage != null) o.put("text", klima.displayMessage);
        return o;
    }

    public synchronized JSONObject stand() throws Exception {
        return new JSONObject().put("zustand", zustand).put("entfrostenAn", entfrostenAn);
    }

    private static JSONObject fehler(String grund, CommandResult r) throws Exception {
        JSONObject o = new JSONObject().put("ok", false).put("fehler", grund).put("entfrosten", "nicht_gesendet");
        String text = null;
        try {
            text = at.greenchili.surfmate.server.Messages.get("vorheizen_entfrosten." + grund);
        } catch (Throwable ignored) { }
        if (text != null) o.put("text", text);
        if (r != null) {
            o.put("ergebnis", r.outcome.name().toLowerCase(java.util.Locale.ROOT));
            if (r.grund != null) o.put("grund", r.grund);
            if (r.displayMessage != null) o.put("detail", r.displayMessage);
        }
        return o;
    }

    // ------------------------------------------------------------------ Laufzeit

    private static volatile VorheizenEntfrosten laufzeit;

    public static VorheizenEntfrosten laufzeit() {
        VorheizenEntfrosten v = laufzeit;
        if (v != null) return v;
        synchronized (VorheizenEntfrosten.class) {
            if (laufzeit == null) {
                final java.util.concurrent.ScheduledExecutorService ex =
                        java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                            Thread t = new Thread(r, "VorheizenEntfrosten");
                            t.setDaemon(true);
                            return t;
                        });
                laufzeit = new VorheizenEntfrosten(new Umgebung() {
                    @Override public CommandResult ausfuehren(VehicleCommand cmd) {
                        return VehicleCommandRouter.getInstance().execute(cmd);
                    }
                    @Override public void spaeter(long ms, Runnable r) {
                        ex.schedule(() -> {
                            try { r.run(); } catch (Throwable e) { logger.warn("Schritt: " + e.getMessage()); }
                        }, ms, java.util.concurrent.TimeUnit.MILLISECONDS);
                    }
                });
            }
            return laufzeit;
        }
    }

    /** Vor CLOSEAIR aus Handy/Web: nur wenn die Sitzung schon besteht (legt sonst nichts an). */
    public static void vorKlimaAusFallsAktiv() {
        VorheizenEntfrosten v = laufzeit;
        if (v == null) return;
        try { v.vorKlimaAus(); } catch (Throwable ignored) { }
    }
}
