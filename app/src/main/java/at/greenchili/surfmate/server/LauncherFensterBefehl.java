package at.greenchili.surfmate.server;

import at.greenchili.surfmate.byd.routing.VehicleCommandRouter;
import at.greenchili.surfmate.byd.routing.VehicleCommandRouter.VehicleCommand;

import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * 0.1.44 (D1 „Fahrzeug-Startseite“, 12.11.: „das wollen die user“): Fenster-Schnellknöpfe des Launchers,
 * {@code POST /api/launcher/v1/fenster {fenster, ziel}}. Bewusst eng, wie der Klimaweg ({@link LauncherKlimaBefehl}):
 *
 * <ul>
 *   <li>nur {@code fenster} ∈ {@code vl, vr, hl, hr, dach} und {@code ziel} ∈ {@code auf, zu}; keine Zahlen von außen.
 *       Seitenfenster über denselben Router-Befehl wie vehicle-control „panelWindows“
 *       ({@link VehicleCommandRouter.WindowMoveCommand}, area 1–4 = LF/RF/LR/RR, 1 = auf, 2 = zu, mit Echo); das Dach
 *       (area 5) über die Zielstellung 100 / 0 %.</li>
 *   <li>Seitenfenster auf dem Launcher-Weg auch während der Fahrt (26.12.: Knopf am Auto-Bildschirm, immer nach
 *       Tipp im Dialog; {@link #darf}). Handy-App, Web, Telegram, Home Assistant und Regeln bleiben bei der Stand-Sperre.</li>
 *   <li>Stand-Sperre (fail-closed) für das Dach und alle anderen Wege: nur bei Tempo ≤ 0,5 km/h (oder unbekannt) UND Gang P, oder Gang unbekannt bei
 *       Zündung aus – wie das Bedienen im Launcher ({@code Fahrsicherheit.bearbeitenErlaubt}). Sonst {@code fahrt}.</li>
 *   <li>Ratenlimit: höchstens ein Befehl je {@value #MIN_ABSTAND_MS} ms und {@value #MAX_IM_FENSTER} je
 *       {@value #FENSTER_MS} ms. Jeder Befehl landet mit Ausgang und Weg im Befehls-Log.</li>
 *   <li>Nie Hupe, Licht, Blinker, Alarm, Auf-/Zusperren (Regel A+): {@link #FENSTER} ist die ganze Liste. Den Kofferraum
 *       gibt es nur für den Assistenten am Auto ({@link #kofferraum}), nicht über diesen Weg.</li>
 *   <li>wer aufrufen darf, prüft {@link LauncherAufrufer} vorher (nur die Launcher-APK mit Panoptes-Signatur).</li>
 *   <li>0.1.43.29 (Launcher-Knopf „Fenster“, 04.12.): nur auf dem Launcher-Weg zusätzlich {@code fenster:"alle"}
 *       mit {@code ziel} ∈ {@code auf, zu, spalt}. „auf“/„zu“ über denselben Router-Fensterbefehl mit area 0 (alle
 *       Seitenfenster, SDK_ONLY, mit Echo), „spalt“ über den vorhandenen {@link VehicleCommandRouter.VentAllWindowsCommand}
 *       (lokal 15 %, bei wachem Auto nie Cloud). Gleiches Ratenlimit, gleicher Befehls-Log.
 *       0.1.43.30: auch die Handy-App (Recht „fenster“, Öffnen und Spalt mit Rückfrage).</li>
 * </ul>
 */
final class LauncherFensterBefehl {

    static final Set<String> FENSTER = Collections.unmodifiableSet(new HashSet<>(Arrays.asList("vl", "vr", "hl", "hr", "dach")));
    static final Set<String> ZIELE = Collections.unmodifiableSet(new HashSet<>(Arrays.asList("auf", "zu")));
    /** 0.1.43.29: Sammelknopf des Launchers; nicht Teil von {@link #FENSTER} (die Handy-App prüft gegen FENSTER). */
    static final String ALLE = "alle";
    static final Set<String> ALLE_ZIELE = Collections.unmodifiableSet(new HashSet<>(Arrays.asList("auf", "zu", "spalt")));
    /** Fenster → area der Fenster-API (wie vehicle-control: 1 = LF, 2 = RF, 3 = LR, 4 = RR, 5 = Dach). */
    static final Map<String, Integer> AREA;
    static {
        Map<String, Integer> m = new HashMap<>();
        m.put("vl", 1); m.put("vr", 2); m.put("hl", 3); m.put("hr", 4); m.put("dach", 5);
        AREA = Collections.unmodifiableMap(m);
    }

    static final long MIN_ABSTAND_MS = 1_000L;
    static final long FENSTER_MS = 30_000L;
    static final int MAX_IM_FENSTER = 10;
    static final double STAND_KMH = 0.5;

    /** Auto (im Test nachgebaut). */
    interface Auto {
        /** Gang „P/R/N/D“ nur frisch mit Zündung, sonst null (wie das Launcher-Summary). */
        String gang();
        boolean zuendungAn();
        /** Tempo in km/h oder null, wenn kein Messwert. */
        Double tempo();
        LauncherKlimaBefehl.Ergebnis ausfuehren(VehicleCommand c);
    }

    static volatile Auto auto = new Echt();

    private static final Deque<Long> ZEITEN = new ArrayDeque<>();

    private LauncherFensterBefehl() {}

    /** Stand wie {@code Fahrsicherheit.bearbeitenErlaubt} im Launcher: Tempo > 0,5 sperrt immer. */
    static boolean imStand(String gang, boolean zuendungAn, Double tempo) {
        if (tempo != null && tempo > STAND_KMH) return false;
        return "P".equals(gang) || (gang == null && !zuendungAn);
    }

    /**
     * Darf dieses Fenster jetzt? {@code amAutobildschirm} (Launcher-Knopf, Assistent am Auto): Seitenfenster immer, das
     * Dach nur im Stand. Jeder andere Weg: alles nur im Stand ({@link #imStand}).
     */
    static boolean darf(boolean amAutobildschirm, String fenster, String gang, boolean zuendungAn, Double tempo) {
        return amAutobildschirm && !"dach".equals(fenster) || imStand(gang, zuendungAn, tempo);
    }

    /** Router-Befehl; null bei unbekanntem Fenster oder Ziel. Ohne „alle“ (Handy-Weg). */
    static VehicleCommand befehl(String fenster, String ziel) {
        return befehl(fenster, ziel, false);
    }

    /** Router-Befehl; {@code mitAlle} erlaubt den Sammelknopf „alle“ (nur der Launcher-Weg). */
    static VehicleCommand befehl(String fenster, String ziel, boolean mitAlle) {
        if (ALLE.equals(fenster)) {
            if (!mitAlle || ziel == null || !ALLE_ZIELE.contains(ziel)) return null;
            if ("spalt".equals(ziel)) return new VehicleCommandRouter.VentAllWindowsCommand();
            return new VehicleCommandRouter.WindowMoveCommand(0, "auf".equals(ziel) ? 1 : 2, null);
        }
        Integer area = fenster == null ? null : AREA.get(fenster);
        if (area == null || ziel == null || !ZIELE.contains(ziel)) return null;
        boolean auf = "auf".equals(ziel);
        if (area == 5) return new VehicleCommandRouter.WindowMoveCommand(5, 0, auf ? 100 : 0);
        return new VehicleCommandRouter.WindowMoveCommand(area, auf ? 1 : 2, null);
    }

    static synchronized boolean ratenlimit(long jetzt) {
        while (!ZEITEN.isEmpty() && jetzt - ZEITEN.peekFirst() > FENSTER_MS) ZEITEN.pollFirst();
        Long letzte = ZEITEN.peekLast();
        if (letzte != null && jetzt - letzte < MIN_ABSTAND_MS) return false;
        if (ZEITEN.size() >= MAX_IM_FENSTER) return false;
        ZEITEN.addLast(jetzt);
        return true;
    }

    static synchronized void ratenlimitLeeren() {
        ZEITEN.clear();
    }

    /**
     * Antwort {@code {status, json}}: 200 mit {@code ok, fenster, ziel, ausgang, weg}, 400 bei unbekanntem Fenster/Ziel,
     * 409 {@code fahrt}, wenn {@link #darf} nein sagt, 429 beim Ratenlimit.
     */
    static Object[] ausfuehren(String body, long jetzt) {
        return ausfuehren(body, jetzt, "launcher.fenster.", true, true);
    }

    /** 0.1.43.28: dieselben Regeln für die Handy-App ({@code aktion:"fenster"}), eigenes Kennwort im Befehls-Log. */
    static Object[] ausfuehren(String body, long jetzt, String log) {
        return ausfuehren(body, jetzt, log, false);
    }

    /**
     * 0.1.43.30 (Handy-App komplett, 05.12.: „alle Fahrzeugfunktionen dürfen angeboten werden“): auch die Handy-App
     * darf den Sammelknopf {@code fenster:"alle"} mit {@code auf, zu, spalt} senden – Recht „fenster“, Rückfrage beim
     * Öffnen und Spalt, Stand-Sperre und Ratenlimit wie oben prüft {@code HandyApiHandler} bzw. diese Klasse.
     */
    static Object[] ausfuehren(String body, long jetzt, String log, boolean mitAlle) {
        return ausfuehren(body, jetzt, log, mitAlle, false);
    }

    /** {@code amAutobildschirm}: siehe {@link #darf}; nur der Launcher-Weg und der Assistent am Auto. */
    static Object[] ausfuehren(String body, long jetzt, String log, boolean mitAlle, boolean amAutobildschirm) {
        String fenster = "", ziel = "";
        try {
            JSONObject b = new JSONObject(body == null || body.isEmpty() ? "{}" : body);
            fenster = b.optString("fenster", "");
            ziel = b.optString("ziel", "");
        } catch (Exception ignored) { }
        JSONObject o = new JSONObject();
        try {
            o.put("ok", false);
            VehicleCommand c = befehl(fenster, ziel, mitAlle);
            if (c == null) {
                BefehlsLog.grund("aktion");
                return new Object[]{400, o.put("grund", "aktion")};
            }
            o.put("fenster", fenster).put("ziel", ziel);
            String name = log + fenster + "." + ziel;
            Auto a = auto;
            if (!darf(amAutobildschirm, fenster, a.gang(), a.zuendungAn(), a.tempo())) {
                BefehlsLog.grund("fahrt");
                BefehlsLog.ereignis(name, "abgelehnt", null, null);
                return new Object[]{409, o.put("grund", "fahrt")};
            }
            if (!ratenlimit(jetzt)) {
                BefehlsLog.grund("ratenlimit");
                BefehlsLog.ereignis(name, "abgelehnt", null, null);
                return new Object[]{429, o.put("grund", "ratenlimit")};
            }
            BefehlsLog.ereignis(name, "ok", null, null);
            LauncherKlimaBefehl.Ergebnis e = a.ausfuehren(c);
            boolean ok = "success".equals(e.ausgang);
            o.put("ok", ok).put("ausgang", e.ausgang).put("weg", e.weg);
            if (!ok) o.put("grund", e.ausgang);
            return new Object[]{200, o};
        } catch (Exception e) {
            return new Object[]{500, o};
        }
    }

    /**
     * Kofferraum für den Assistenten am Auto (26.12.: nur im Stand, nur nach angetipptem „Ja“). Die Lage hat
     * {@code SprachAgentApiHandler} gerade geprüft; der Router sperrt zusätzlich während der Fahrt und bleibt bei wachem Auto
     * lokal. Teilt sich das Ratenlimit mit den Fenstern.
     */
    static Object[] kofferraum(boolean auf, long jetzt, String log) throws Exception {
        String name = log + (auf ? "auf" : "zu");
        JSONObject o = new JSONObject().put("ok", false);
        // Unmittelbar vor dem Befehl noch einmal selbst: Gang P und Tempo 0 bekannt, sonst nein
        Double tempo = auto.tempo();
        String grund = !"P".equals(auto.gang()) || tempo == null || tempo != 0.0 ? "nur_im_stand" : ratenlimit(jetzt) ? null : "ratenlimit";
        if (grund != null) {
            BefehlsLog.grund(grund);
            BefehlsLog.ereignis(name, "abgelehnt", null, null);
            return new Object[]{"ratenlimit".equals(grund) ? 429 : 409, o.put("grund", grund)};
        }
        BefehlsLog.ereignis(name, "ok", null, null);
        LauncherKlimaBefehl.Ergebnis e = auto.ausfuehren(auf ? new VehicleCommandRouter.TrunkOpenCommand()
                : new VehicleCommandRouter.TrunkCloseCommand());
        boolean ok = "success".equals(e.ausgang);
        o.put("ok", ok).put("ausgang", e.ausgang).put("weg", e.weg);
        if (!ok) o.put("grund", e.ausgang);
        return new Object[]{200, o};
    }

    private static final class Echt implements Auto {
        @Override
        public String gang() {
            try {
                if (!at.greenchili.surfmate.monitor.AccMonitor.isAccOn()) return null;
                at.greenchili.surfmate.monitor.GearMonitor gm = at.greenchili.surfmate.monitor.GearMonitor.getInstance();
                if (gm == null || !gm.isRunning()) return null;
                int g = at.greenchili.surfmate.monitor.GearMonitor.gangFrisch();
                return g == at.greenchili.surfmate.byd.BydVehicleData.UNAVAILABLE ? null
                        : at.greenchili.surfmate.monitor.GearMonitor.gearToString(g);
            } catch (Throwable t) {
                return null;
            }
        }

        @Override
        public boolean zuendungAn() {
            try {
                return at.greenchili.surfmate.monitor.AccMonitor.isAccOn();
            } catch (Throwable t) {
                return true;   // unbekannt = wie an (fail-closed: ohne Gang dann gesperrt)
            }
        }

        @Override
        public Double tempo() {
            try {
                at.greenchili.surfmate.byd.BydVehicleData vd =
                        at.greenchili.surfmate.byd.BydDataCollector.getInstance().getData();
                if (vd == null || Double.isNaN(vd.speedKmh) || vd.speedKmh < 0) return null;
                return vd.speedKmh;
            } catch (Throwable t) {
                return null;
            }
        }

        @Override
        public LauncherKlimaBefehl.Ergebnis ausfuehren(VehicleCommand c) {
            VehicleCommandRouter.CommandResult r = VehicleCommandRouter.getInstance().execute(c);
            return new LauncherKlimaBefehl.Ergebnis(r.outcome.name().toLowerCase(java.util.Locale.ROOT),
                    r.path == null ? "none" : r.path.name().toLowerCase(java.util.Locale.ROOT));
        }
    }
}
