package at.greenchili.surfmate.notifications;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.notifications.MeldeAbstand.Naehe;
import at.greenchili.surfmate.notifications.MeldeAbstand.Urteil;
import at.greenchili.surfmate.notifications.MeldeAbstand.Wahl;
import at.greenchili.surfmate.notifications.NotificationEvent.Severity;
import at.greenchili.surfmate.testutil.Quelltext;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.nio.file.Paths;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;

/** 0.1.43.57 „Am Auto still“: nur Hinweise werden leiser, Sicherheitsmeldungen in keinem Zustand. */
public class MeldeAbstandTest {

    static final String BT = "0123456789abcdef";
    static final long MIN = 60_000L;
    static final long T = 1_000 * MIN;

    /** Alarm, Stoß, Abschleppen, Fremdfahrt, offen gelassen, aufgesperrt und alles übrige zur Sicherheit. */
    public static final String[] SICHERHEIT = {
            "surveillance.motion", "surveillance.motion.notice", "surveillance.motion.alert", "surveillance.motion.critical",
            "surveillance.shock", "surveillance.proximity", "surveillance.ai_off", "surveillance.guard_stop",
            "vehicle.security.door.opened", "vehicle.security.door.closed", "vehicle.security.unlocked",
            "vehicle.security.left_open", "vehicle.security.foreign_drive", "vehicle.security.towed",
            "tiermodus.alarm", "tiermodus.hinweis", "camping.warnung", "vehicle.charging.fault",
            "vehicle.health.tyre.pressure", "vehicle.health.tyre.leak", "vehicle.health.battery12v", "vehicle.battery.heat_on",
            "ereignis.gesichert", "system.waechter", "navi.reicht_nicht", "display.valet", "display.werkstatt", "apps.apk"};

    static Set<String> register() throws Exception {
        JSONArray a = new JSONObject(Quelltext.lies(Paths.get("src/main/assets/notifications-categories.json"))).getJSONArray("categories");
        Set<String> s = new TreeSet<>();
        for (int i = 0; i < a.length(); i++) s.add(a.getJSONObject(i).getString("id"));
        return s;
    }

    @Test
    public void sicherheitsmeldungenSindInJedemZustandNormal() {
        for (String k : SICHERHEIT) {
            for (Severity s : Severity.values()) {
                for (Naehe n : Naehe.values()) {
                    for (int min : MeldeAbstand.ABSTAENDE) {
                        for (long letzte : new long[]{0L, T, T - 1, T + MIN, Long.MIN_VALUE, Long.MAX_VALUE}) {
                            assertEquals(k + " " + s + " " + n + " " + min, Urteil.NORMAL,
                                    MeldeAbstand.urteil(new Wahl(true, min, BT), k, s, n, letzte, T));
                        }
                    }
                }
            }
        }
    }

    @Test
    public void jedeKategorieIstBewusstEingeordnet() throws Exception {
        Set<String> alle = new TreeSet<>(MeldeAbstand.DARF_STILL);
        for (String k : SICHERHEIT) assertTrue(k + " steht in beiden Listen", alle.add(k));
        assertEquals(register(), alle);
    }

    @Test
    public void unbekannteKategorienUndKritischesBleibenNormal() {
        Wahl w = new Wahl(true, 60, BT);
        for (String k : new String[]{"ganz.neu", "", null, "vehicle.charging", "system.updates.neu", "SYSTEM.UPDATES"}) {
            assertEquals(Urteil.NORMAL, MeldeAbstand.urteil(w, k, Severity.INFO, Naehe.NAH, 0, T));
        }
        for (String k : MeldeAbstand.DARF_STILL) {
            assertEquals(k, Urteil.NORMAL, MeldeAbstand.urteil(w, k, Severity.CRITICAL, Naehe.NAH, T, T));
            assertEquals(k, Urteil.NORMAL, MeldeAbstand.urteil(w, k, null, Naehe.NAH, T, T));
        }
    }

    @Test
    public void abWerkUndOhneBekannteNaeheWieBisher() {
        for (String k : MeldeAbstand.DARF_STILL) {
            assertEquals(Urteil.NORMAL, MeldeAbstand.urteil(Wahl.WERK, k, Severity.WARN, Naehe.NAH, T, T));
            assertEquals(Urteil.NORMAL, MeldeAbstand.urteil(null, k, Severity.WARN, Naehe.NAH, T, T));
            Wahl w = new Wahl(true, 60, BT);
            assertEquals(Urteil.NORMAL, MeldeAbstand.urteil(w, k, Severity.WARN, Naehe.UNBEKANNT, T, T));
            assertEquals(Urteil.NORMAL, MeldeAbstand.urteil(w, k, Severity.WARN, Naehe.FERN, T, T));
            assertEquals(Urteil.NORMAL, MeldeAbstand.urteil(w, k, Severity.WARN, null, T, T));
        }
    }

    @Test
    public void abstandHaeltNurHinweiseZurueck() {
        Wahl w = new Wahl(true, 15, BT);
        String k = "network.hotspot.limit";
        assertEquals("erste kommt leise", Urteil.LEISE, MeldeAbstand.urteil(w, k, Severity.WARN, Naehe.NAH, 0, T));
        assertEquals(Urteil.ZURUECK, MeldeAbstand.urteil(w, k, Severity.WARN, Naehe.NAH, T, T));
        assertEquals(Urteil.ZURUECK, MeldeAbstand.urteil(w, k, Severity.WARN, Naehe.NAH, T, T + 15 * MIN - 1));
        assertEquals(Urteil.LEISE, MeldeAbstand.urteil(w, k, Severity.WARN, Naehe.NAH, T, T + 15 * MIN));
        assertEquals("Uhr lief rückwärts", Urteil.LEISE, MeldeAbstand.urteil(w, k, Severity.WARN, Naehe.NAH, T + 1, T));
        assertEquals("kein Abstand", Urteil.LEISE, MeldeAbstand.urteil(new Wahl(true, 0, BT), k, Severity.WARN, Naehe.NAH, T, T));
        for (String nie : new String[]{"vehicle.charging.started", "vehicle.charging.stopped", "vehicle.charging.full", "automation.action"}) {
            assertEquals(nie, Urteil.LEISE, MeldeAbstand.urteil(w, nie, Severity.WARN, Naehe.NAH, T, T));
        }
    }

    @Test
    public void unsinnigeWerteFallenAufWerk() {
        Wahl w = new Wahl(true, 7, "AA:BB");
        assertEquals(0, w.abstandMin);
        assertEquals("", w.bt);
        assertEquals("", new Wahl(true, -5, null).bt);
        assertFalse(Wahl.WERK.nahStill);
        assertEquals(new HashSet<>(Arrays.asList(0, 5, 15, 30, 60)), new HashSet<>(MeldeAbstand.ABSTAENDE));
    }
}
