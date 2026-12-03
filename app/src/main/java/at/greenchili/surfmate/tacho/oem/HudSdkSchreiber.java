/*
 * Teile nach BYD DashCast (https://github.com/Kiroha/byd-dashcast), MIT-Lizenz,
 * Copyright (c) 2026 Cedric Carre. Volltext: LICENSES/DashCast-MIT.txt, Hinweis in THIRD_PARTY_NOTICES.md.
 * Uebernommen: Feature-IDs der Navi-Register und des HUD-Schalters, Reflection-Weg zu
 * BYDAutoInstrumentDevice/BYDAutoSettingDevice.set(int[], BYDAutoEventValue) und der Rechte-Wrapper.
 * Fuer Panoptes eingeengt: nur die Navi-Register (Erlaubnisliste), der Wrapper ist privat und nur hier.
 */
package at.greenchili.surfmate.tacho.oem;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.pm.PackageManager;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * 0.1.43.28 (DashCast Nr. 6, Alfreds Entscheidung 03.12.): Schreibweg fuer die HUD-/Kombi-Abbiegepfeile ueber das
 * BYD-Fahrzeug-SDK, wie DashCast. <b>Inoffiziell:</b> Das SDK lehnt diese Register fuer fremde Apps ab; der Weg geht nur
 * mit einem Kontext, dessen Rechtepruefungen immer „erlaubt“ melden. Deshalb streng begrenzt:
 * <ul>
 *   <li>Der Rechte-Wrapper ist eine PRIVATE Klasse dieser Datei und wird nirgends sonst in Panoptes benutzt
 *       (Test {@code HudPfeileTest} prueft das ueber den ganzen Quellbaum).</li>
 *   <li>Geschrieben werden nur die Navi-Register aus {@link #NAVI_REGISTER} (dieselben wie die Werks-Navi ueber
 *       AmapService) und der HUD-Schalter {@link #SET_HUD_SWITCH}. Jede andere ID wird abgewiesen.</li>
 *   <li>Kein Roh-CAN, kein {@code cluster.spi}, kein UDS/TestDevice, kein Fission-{@code service call}.</li>
 *   <li>Wer wann schreiben darf, entscheidet nur {@link HudPfeile} (Gate, Standard aus, Fehler = sofort aus).</li>
 * </ul>
 */
final class HudSdkSchreiber implements HudPfeile.Schreiber {

    // ---- Navi-Register (BYDAutoInstrumentDevice), Werte aus DashCast CanWriteVerbs ----
    static final int NAVI_STATUS = 1138753594;          // 0x43E0003A INSTRUMENT_SEND_NAVI_STATUS
    static final int GUIDE_SIMPLE = 1139806224;         // 0x43F01010 Pfeil-Symbol
    static final int FRONT_CROSSING_DIST = 1139806232;  // 0x43F01018 Entfernung zum Manoever (m)
    static final int NEXT_PATHNAME = 1140461576;        // 0x43FA1008 Strassenname (Panoptes schickt nur leer)
    static final int NAVI_MILEAGE = 1139810344;         // 0x43F02028 Restweg (m)
    static final int NAVI_HOUR = 1139810320;            // 0x43F02010 Restzeit Stunden
    static final int NAVI_MINUTE = 1139810328;          // 0x43F02018 Restzeit Minuten
    static final int NAVI_REMAINING_SEC = 1139810334;   // 0x43F0201E
    static final int ARRIVE_DAY = 1139838992;           // 0x43F09010
    static final int ARRIVE_HOUR = 1139839000;          // 0x43F09018
    static final int ARRIVE_MINUTE = 1139839008;        // 0x43F09020
    static final int ARRIVE_SECOND = 1139839016;        // 0x43F09028
    static final int LEAD_MSG = 1139834896;             // 0x43F08010
    static final int DISTANCE_TARGET_AHEAD = 1139834904;// 0x43F08018
    static final int NAVI_STATUS_AKTIV = 2, NAVI_STATUS_AUS = 4;

    // ---- HUD-Schalter (BYDAutoSettingDevice): 1 = an, 2 = aus; Rueckmeldung zum Lesen ----
    static final int SET_HUD_SWITCH = 1276174371;                 // 0x4C10E023
    static final int SET_HUD_SWITCH_STATUS_FEEDBACK = 951058460;  // 0x38B0001C
    static final int HUD_AN = 1, HUD_AUS = 2;

    /** Die einzigen Instrument-Register, die Panoptes schreibt. */
    static final Set<Integer> NAVI_REGISTER = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            NAVI_STATUS, GUIDE_SIMPLE, FRONT_CROSSING_DIST, NEXT_PATHNAME, NAVI_MILEAGE, NAVI_HOUR, NAVI_MINUTE,
            NAVI_REMAINING_SEC, ARRIVE_DAY, ARRIVE_HOUR, ARRIVE_MINUTE, ARRIVE_SECOND, LEAD_MSG, DISTANCE_TARGET_AHEAD)));

    private final Context basis;
    private Object instrument, setting;
    private Class<?> wertKlasse;
    private Method instrumentSet, settingSet, settingGet;

    HudSdkSchreiber(Context basis) { this.basis = basis; }

    /**
     * Rechte-Wrapper, NUR fuer diesen Schreibweg (Auflage der Koordination): meldet jede Rechtepruefung als erlaubt.
     * Privat, nicht ausserhalb dieser Datei erreichbar; keine allgemeine Hilfsfunktion.
     */
    private static final class NurHudKontext extends ContextWrapper {
        NurHudKontext(Context base) { super(base); }
        @Override public int checkSelfPermission(String p) { return PackageManager.PERMISSION_GRANTED; }
        @Override public int checkPermission(String p, int pid, int uid) { return PackageManager.PERMISSION_GRANTED; }
        @Override public int checkCallingPermission(String p) { return PackageManager.PERMISSION_GRANTED; }
        @Override public int checkCallingOrSelfPermission(String p) { return PackageManager.PERMISSION_GRANTED; }
        @Override public void enforcePermission(String p, int pid, int uid, String m) { }
        @Override public void enforceCallingPermission(String p, String m) { }
        @Override public void enforceCallingOrSelfPermission(String p, String m) { }
    }

    private synchronized void bereit() throws Exception {
        if (instrumentSet != null) return;
        Context k = new NurHudKontext(basis);
        wertKlasse = Class.forName("android.hardware.bydauto.BYDAutoEventValue");
        instrument = Class.forName("android.hardware.bydauto.instrument.BYDAutoInstrumentDevice")
                .getMethod("getInstance", Context.class).invoke(null, k);
        setting = Class.forName("android.hardware.bydauto.setting.BYDAutoSettingDevice")
                .getMethod("getInstance", Context.class).invoke(null, k);
        if (instrument == null || setting == null) throw new IllegalStateException("kein BYD-Geraet");
        instrumentSet = setMethode(instrument);
        settingSet = setMethode(setting);
        for (Method m : setting.getClass().getMethods()) {
            Class<?>[] pt = m.getParameterTypes();
            if ("get".equals(m.getName()) && pt.length == 1 && pt[0] == int[].class) { settingGet = m; break; }
        }
    }

    private Method setMethode(Object geraet) throws NoSuchMethodException {
        for (Method m : geraet.getClass().getMethods()) {
            Class<?>[] pt = m.getParameterTypes();
            if ("set".equals(m.getName()) && pt.length == 2 && pt[0] == int[].class && pt[1] == wertKlasse) return m;
        }
        throw new NoSuchMethodException("set(int[], BYDAutoEventValue)");
    }

    private Object wert(String feld, Object v) throws Exception {
        Object w = wertKlasse.newInstance();
        Field f = wertKlasse.getField(feld);
        f.set(w, v);
        return w;
    }

    /** Ein Navi-Register (Zahl). Ergebnis = SDK-Code, 0 = angenommen. Unbekannte ID = Ausnahme, nichts gesendet. */
    @Override
    public int zahl(int register, int wert) throws Exception {
        if (!NAVI_REGISTER.contains(register)) throw new IllegalArgumentException("Register nicht erlaubt");
        bereit();
        return (Integer) instrumentSet.invoke(instrument, new int[] {register}, wert("intValue", wert));
    }

    /** Ein Navi-Register (Bytes, nur {@link #NEXT_PATHNAME}). */
    @Override
    public int bytes(int register, byte[] wert) throws Exception {
        if (register != NEXT_PATHNAME) throw new IllegalArgumentException("Register nicht erlaubt");
        bereit();
        return (Integer) instrumentSet.invoke(instrument, new int[] {register}, wert("bufferDataValue", wert));
    }

    /** HUD-Schalter setzen (nur {@link #HUD_AN} oder {@link #HUD_AUS}). */
    @Override
    public int hudSchalter(int wert) throws Exception {
        if (wert != HUD_AN && wert != HUD_AUS) throw new IllegalArgumentException("Wert nicht erlaubt");
        bereit();
        return (Integer) settingSet.invoke(setting, new int[] {SET_HUD_SWITCH}, wert("intValue", wert));
    }

    /** HUD-Schalter lesen: {@link #HUD_AN}, {@link #HUD_AUS} oder -1 (unbekannt). */
    @Override
    public int hudSchalterLesen() {
        try {
            bereit();
            if (settingGet == null) return -1;
            Object r = settingGet.invoke(setting, (Object) new int[] {SET_HUD_SWITCH_STATUS_FEEDBACK});
            if (r != null && r.getClass().isArray()) r = java.lang.reflect.Array.getLength(r) > 0 ? java.lang.reflect.Array.get(r, 0) : null;
            if (r == null) return -1;
            int v = wertKlasse.getField("intValue").getInt(r);
            return v == HUD_AN || v == HUD_AUS ? v : -1;
        } catch (Throwable t) {
            return -1;
        }
    }
}
