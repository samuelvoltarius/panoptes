package at.greenchili.surfmate.server;

import at.greenchili.surfmate.byd.routing.CloudPowerGate;
import at.greenchili.surfmate.byd.routing.VehicleCommandRouter;
import at.greenchili.surfmate.byd.routing.VehicleCommandRouter.VehicleCommand;

import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * 0.1.43.63 (UI-Rundgang, 28.12.: „ja mach das alles davon“): „Zusperren“ und „Akku heizen“ im Launcher,
 * {@code POST /api/launcher/v1/auto {aktion}} mit {@code aktion} ∈ {@code zusperren, akku_an, akku_aus}. Bewusst eng:
 *
 * <ul>
 *   <li>dieselben Router-Befehle wie Handy-App und Web, nur über die BYD-Cloud. Davor entscheidet das
 *       {@link CloudPowerGate}: nur bei belegt ausgeschaltetem Auto. Bei laufendem Auto kommt {@code auto_laeuft}, sonst
 *       {@code zustand_unklar}; gesendet wird dann nichts (Vorfall 13.10.);</li>
 *   <li>nie Aufsperren, Hupe, Licht oder Alarm: {@link #befehl} kennt nur diese drei Namen;</li>
 *   <li>Ratenlimit: höchstens ein Befehl je {@value #MIN_ABSTAND_MS} ms und {@value #MAX_IM_FENSTER} je
 *       {@value #FENSTER_MS} ms. Jeder Befehl landet mit Ausgang und Weg im Befehls-Log;</li>
 *   <li>wer aufrufen darf, prüft {@link LauncherAufrufer} vorher (nur die Launcher-APK mit Panoptes-Signatur).</li>
 * </ul>
 */
final class LauncherAutoBefehl {

    static final long MIN_ABSTAND_MS = 3_000L;
    static final long FENSTER_MS = 60_000L;
    static final int MAX_IM_FENSTER = 6;

    /** Auto (im Test nachgebaut). */
    interface Auto {
        CloudPowerGate.Decision gate(String befehl);
        LauncherKlimaBefehl.Ergebnis ausfuehren(VehicleCommand c);
    }

    static volatile Auto auto = new Echt();

    private static final Deque<Long> ZEITEN = new ArrayDeque<>();

    private LauncherAutoBefehl() {}

    /** Router-Befehl zur Aktion; null = unbekannt. */
    static VehicleCommand befehl(String aktion) {
        switch (aktion == null ? "" : aktion) {
            case "zusperren": return new VehicleCommandRouter.LockCommand();
            case "akku_an": return new VehicleCommandRouter.BatteryHeatCommand(true);
            case "akku_aus": return new VehicleCommandRouter.BatteryHeatCommand(false);
            default: return null;
        }
    }

    static synchronized boolean ratenlimit(long jetzt) {
        while (!ZEITEN.isEmpty() && jetzt - ZEITEN.peekFirst() > FENSTER_MS) ZEITEN.pollFirst();
        Long letzte = ZEITEN.peekLast();
        if (letzte != null && jetzt - letzte < MIN_ABSTAND_MS) return false;
        if (ZEITEN.size() >= MAX_IM_FENSTER) return false;
        ZEITEN.addLast(jetzt);
        return true;
    }

    /** Für Tests. */
    static synchronized void ratenlimitLeeren() {
        ZEITEN.clear();
    }

    /** Antwort {@code {status, json}}: 200 mit {@code ok, ausgang, weg}, 400 unbekannt, 409 Auto an/unklar, 429 Ratenlimit. */
    static Object[] ausfuehren(String body, long jetzt) throws Exception {
        String aktion;
        try {
            aktion = new JSONObject(body == null || body.isEmpty() ? "{}" : body).optString("aktion", "");
        } catch (Exception e) {
            aktion = "";
        }
        JSONObject o = new JSONObject().put("ok", false);
        VehicleCommand c = befehl(aktion);
        if (c == null) {
            BefehlsLog.grund("aktion");
            return new Object[]{400, o.put("grund", "aktion")};
        }
        o.put("aktion", aktion);
        String name = "launcher.auto." + aktion;
        Auto a = auto;
        CloudPowerGate.Decision d = a.gate(c.name());
        if (d == null || !d.allowed) {
            String grund = d != null && CloudPowerGate.REASON_CAR_ON.equals(d.reasonKey) ? "auto_laeuft" : "zustand_unklar";
            BefehlsLog.grund(grund);
            BefehlsLog.ereignis(name, "abgelehnt", null, null);
            return new Object[]{409, o.put("grund", grund)};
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
    }

    private static final class Echt implements Auto {
        @Override
        public CloudPowerGate.Decision gate(String befehl) {
            return CloudPowerGate.evaluateLive(befehl);
        }

        @Override
        public LauncherKlimaBefehl.Ergebnis ausfuehren(VehicleCommand c) {
            return LauncherKlimaBefehl.auto.ausfuehren(c);
        }
    }
}
