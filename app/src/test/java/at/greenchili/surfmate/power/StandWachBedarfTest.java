package at.greenchili.surfmate.power;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/** 0.1.43.45: Wachhalten nur bei Bedarf (Hebel 1), Wächter-Stopp = sparsam (Hebel 10), MCU/ISP-Wecken (Hebel 5). */
public class StandWachBedarfTest {

    static final long JETZT = 1_800_000_000_000L;

    /** Tabelle: waechterAn, gestoppt, telegram, camping, tier, aufnahme, update, fern, kamera → wachHalten. */
    private static final boolean[][] TABELLE = {
            // an     stopp  tg     camp   tier   aufn   upd    fern   kam    → wach
            {true,  false, false, false, false, false, false, false, true,  true},   // Wächter scharf: wie bisher
            {true,  false, false, false, false, false, false, false, false, true},   // Wächter an, Kamera (noch) aus
            {false, false, false, false, false, false, false, false, false, false},  // Wächter aus, nichts: schlafen
            {true,  true,  false, false, false, false, false, false, false, false},  // Wächter gestoppt: schlafen
            {true,  true,  true,  false, false, false, false, false, false, true},   // gestoppt, Telegram erreichbar
            {false, false, true,  false, false, false, false, false, false, true},   // aus, Telegram erreichbar
            {false, false, false, true,  false, false, false, false, false, true},   // Camping
            {false, false, false, false, true,  false, false, false, false, true},   // Tiermodus
            {false, false, false, false, false, true,  false, false, false, true},   // Aufnahme läuft
            {false, false, false, false, false, false, true,  false, false, true},   // Update läuft
            {false, false, false, false, false, false, false, true,  false, true},   // Fernzugriff
            {false, false, false, false, false, false, false, false, true,  true},   // Kamera läuft ohne Wächter
            {true,  true,  false, true,  false, false, false, false, false, true},   // gestoppt, aber Camping
    };

    private static StandWachBedarf.Lage lage(boolean[] z) {
        StandWachBedarf.Lage l = new StandWachBedarf.Lage();
        l.waechterAn = z[0];
        l.waechterGestoppt = z[1];
        l.telegramErreichbar = z[2];
        l.camping = z[3];
        l.tiermodus = z[4];
        l.aufnahme = z[5];
        l.update = z[6];
        l.fernzugriff = z[7];
        l.kameraLaeuft = z[8];
        l.zustandBekannt = true;
        return l;
    }

    @Test
    public void wachHaltenTabelle() {
        for (int i = 0; i < TABELLE.length; i++) {
            assertEquals("Zeile " + i, TABELLE[i][9], StandWachBedarf.wachHalten(lage(TABELLE[i])));
        }
    }

    @Test
    public void unbekannterZustandBleibtWachWieBisher() {
        StandWachBedarf.Lage l = lage(TABELLE[2]);   // Wächter aus, nichts
        l.zustandBekannt = false;
        assertTrue(StandWachBedarf.wachHalten(l));
        assertEquals("unbekannt", StandWachBedarf.grund(l));
        assertTrue(StandWachBedarf.wachHalten(null));
        assertTrue(StandWachBedarf.ispWecken(l));
        assertTrue(StandWachBedarf.mcuWecken(l));
    }

    @Test
    public void grundNenntErstenBedarf() {
        assertEquals("waechter", StandWachBedarf.grund(lage(TABELLE[0])));
        assertNull(StandWachBedarf.grund(lage(TABELLE[3])));
        assertEquals("telegram", StandWachBedarf.grund(lage(TABELLE[4])));
        assertEquals("fernzugriff", StandWachBedarf.grund(lage(TABELLE[10])));
    }

    @Test
    public void nurV12SocParkZaehlenAlsStopp() {
        assertTrue(StandWachBedarf.stoppZaehlt("v12"));
        assertTrue(StandWachBedarf.stoppZaehlt("soc"));
        assertTrue(StandWachBedarf.stoppZaehlt("park"));
        // window hebt sich zeitgesteuert auf → wach bleiben, sonst verpasst ein schlafendes Gerät das Wieder-Ein
        assertFalse(StandWachBedarf.stoppZaehlt("window"));
        assertFalse(StandWachBedarf.stoppZaehlt("quietzone"));
        assertFalse(StandWachBedarf.stoppZaehlt(null));
        assertFalse(StandWachBedarf.stoppZaehlt(""));
    }

    @Test
    public void ispNurBeiLaufenderKamera() {
        StandWachBedarf.Lage l = lage(TABELLE[1]);   // Wächter an, Kamera aus (Ruhezone, Zeitplan …)
        assertFalse(StandWachBedarf.ispWecken(l));
        l.kameraLaeuft = true;
        assertTrue(StandWachBedarf.ispWecken(l));
    }

    @Test
    public void mcuBeiKameraOderNetzbedarf() {
        StandWachBedarf.Lage l = lage(TABELLE[1]);
        assertFalse(StandWachBedarf.mcuWecken(l));
        l.kameraLaeuft = true;
        assertTrue(StandWachBedarf.mcuWecken(l));
        assertTrue(StandWachBedarf.mcuWecken(lage(TABELLE[4])));    // Telegram braucht das Netz
        assertTrue(StandWachBedarf.mcuWecken(lage(TABELLE[9])));    // Update
        assertTrue(StandWachBedarf.mcuWecken(lage(TABELLE[10])));   // Fernzugriff
        assertTrue(StandWachBedarf.mcuWecken(lage(TABELLE[6])));    // Camping: Meldungen brauchen das Netz (wie bisher)
        assertTrue(StandWachBedarf.mcuWecken(lage(TABELLE[7])));    // Tiermodus: Alarme brauchen das Netz
        assertFalse(StandWachBedarf.mcuWecken(lage(TABELLE[8])));   // nur Aufnahme-Flag, Kamera aus: kein 8-min-Wecken
    }

    @Test
    public void telegramErreichbarWieShouldStartOnAccOff() throws Exception {
        assertFalse(StandWachBedarf.telegramErreichbar(null));
        // gekoppelt, Schlüssel nicht gesetzt → Standard an
        assertTrue(StandWachBedarf.telegramErreichbar(new JSONObject().put("botToken", "x").put("ownerChatId", 42L)));
        // bewusst aus
        assertFalse(StandWachBedarf.telegramErreichbar(new JSONObject().put("botToken", "x").put("ownerChatId", 42L)
                .put("autoStartAccOff", false)));
        // dauerhaft eingeschaltet zählt auch
        assertTrue(StandWachBedarf.telegramErreichbar(new JSONObject().put("botToken", "x").put("ownerChatId", 42L)
                .put("autoStartAccOff", false).put("daemonEnabled", true)));
        // ohne Token kein Bot
        assertFalse(StandWachBedarf.telegramErreichbar(new JSONObject().put("ownerChatId", 42L)
                .put("autoStartAccOff", true)));
        // nicht gekoppelt, nichts gesetzt
        assertFalse(StandWachBedarf.telegramErreichbar(new JSONObject().put("botToken", "x")));
    }

    @Test
    public void lageAusConfigUndZustand() throws Exception {
        JSONObject root = new JSONObject().put("surveillance", new JSONObject().put("surveillanceEnabled", true));
        JSONObject z = StandWachBedarf.zustand(JETZT - 10_000L, false, false, "v12", false, false, false, true);
        StandWachBedarf.Lage l = StandWachBedarf.lage(root, z, false, JETZT);
        assertTrue(l.waechterAn);
        assertTrue(l.waechterGestoppt);
        assertTrue(l.zustandBekannt);
        assertTrue(l.accAus);
        assertFalse(StandWachBedarf.wachHalten(l));
        // Wächter-Stopp aufgehoben (reenable) → wieder wach wie vorher
        StandWachBedarf.Lage l2 = StandWachBedarf.lage(root,
                StandWachBedarf.zustand(JETZT - 10_000L, false, false, null, false, false, false, true), false, JETZT);
        assertTrue(StandWachBedarf.wachHalten(l2));
        assertEquals("waechter", StandWachBedarf.grund(l2));
    }

    @Test
    public void alterZustandGiltAlsUnbekannt() throws Exception {
        JSONObject z = StandWachBedarf.zustand(JETZT - StandWachBedarf.FRISCH_MS - 1, false, false, null,
                false, false, false, true);
        StandWachBedarf.Lage l = StandWachBedarf.lage(new JSONObject(), z, false, JETZT);
        assertFalse(l.zustandBekannt);
        assertTrue(StandWachBedarf.wachHalten(l));
        // aus der Zukunft (Uhr verstellt) ebenso
        StandWachBedarf.Lage l2 = StandWachBedarf.lage(new JSONObject(),
                StandWachBedarf.zustand(JETZT + 60_000L, false, false, null, false, false, false, true), false, JETZT);
        assertFalse(l2.zustandBekannt);
        // fehlende Datei
        assertFalse(StandWachBedarf.lage(new JSONObject(), null, false, JETZT).zustandBekannt);
    }

    @Test
    public void frischerZustandOhneBedarfDarfSchlafen() throws Exception {
        JSONObject z = StandWachBedarf.zustand(JETZT - 5_000L, false, false, null, false, false, false, true);
        StandWachBedarf.Lage l = StandWachBedarf.lage(new JSONObject(), z, false, JETZT);
        assertTrue(l.zustandBekannt);
        assertFalse(StandWachBedarf.wachHalten(l));
        // Update läuft → wach
        assertTrue(StandWachBedarf.wachHalten(StandWachBedarf.lage(new JSONObject(), z, true, JETZT)));
    }

    @Test
    public void fernzugriffHaeltZehnMinuten() throws Exception {
        StandWachBedarf.fernzugriff(JETZT);
        try {
            JSONObject z = StandWachBedarf.zustand(JETZT, false, false, null, false, false, false, true);
            assertEquals(JETZT + StandWachBedarf.FERN_HALTEN_MS, z.getLong("fernBis"));
            // Zeile frisch (ms neu), Fernzugriff 9 min alt → zählt noch
            StandWachBedarf.Lage frueh = new StandWachBedarf.Lage();
            StandWachBedarf.uebernehmen(frueh, new JSONObject(z.toString()).put("ms", JETZT + 9 * 60_000L),
                    JETZT + 9 * 60_000L);
            assertTrue(frueh.zustandBekannt);
            assertTrue(frueh.fernzugriff);
            StandWachBedarf.Lage spaet = new StandWachBedarf.Lage();
            JSONObject z2 = new JSONObject(z.toString()).put("ms", JETZT + 11 * 60_000L);
            StandWachBedarf.uebernehmen(spaet, z2, JETZT + 11 * 60_000L);
            assertFalse(spaet.fernzugriff);
            // laufende Fernansicht verlängert immer
            JSONObject z3 = StandWachBedarf.zustand(JETZT + 30 * 60_000L, false, false, null, false, false, true, true);
            assertEquals(JETZT + 40 * 60_000L, z3.getLong("fernBis"));
        } finally {
            StandWachBedarf.fernzugriff(0L);
        }
    }

    /** Smarthome-Tabelle: haGekoppelt, mqtt, zustandBekannt → grund (Wächter aus, sonst nichts). */
    @Test
    public void smarthomeTabelle() {
        Object[][] t = {
                // ha     mqtt   bekannt → grund
                {false, false, true,  null},
                {true,  false, true,  "smarthome"},
                {false, true,  true,  "smarthome"},
                {true,  true,  true,  "smarthome"},
                {true,  false, false, "smarthome"},   // HA aus der Config gilt auch ohne frischen Zustand
                {false, true,  false, "unbekannt"},   // MQTT nur aus frischem Zustand; unbekannt = ohnehin wach
        };
        for (Object[] z : t) {
            StandWachBedarf.Lage l = lage(TABELLE[2]);
            l.haGekoppelt = (Boolean) z[0];
            l.mqtt = (Boolean) z[1];
            l.zustandBekannt = (Boolean) z[2];
            assertEquals(java.util.Arrays.toString(z), z[3], StandWachBedarf.grund(l));
            assertEquals(z[3] != null, StandWachBedarf.wachHalten(l));
            // Smarthome braucht das Netz → MCU-Wecken
            assertEquals(java.util.Arrays.toString(z), z[3] != null, StandWachBedarf.mcuWecken(l));
        }
        // Wächter scharf bleibt erster Grund
        StandWachBedarf.Lage w = lage(TABELLE[0]);
        w.haGekoppelt = true;
        assertEquals("waechter", StandWachBedarf.grund(w));
    }

    @Test
    public void haGekoppeltNurArtHomeassistantUndGueltig() throws Exception {
        long tag = 24L * 3600 * 1000;
        org.json.JSONArray g = new org.json.JSONArray()
                .put(new JSONObject().put("art", "cockpit").put("zuletzt", JETZT))
                .put(new JSONObject().put("art", "handy").put("zuletzt", JETZT));
        JSONObject root = new JSONObject().put("kopplungen", new JSONObject().put("geraete", g));
        assertFalse("Cockpit/Handy zählen nicht", StandWachBedarf.haGekoppelt(root, JETZT));
        g.put(new JSONObject().put("art", "homeassistant").put("zuletzt", JETZT - 31 * tag));
        assertFalse("31 Tage ungenutzt = abgelaufen", StandWachBedarf.haGekoppelt(root, JETZT));
        g.put(new JSONObject().put("art", "homeassistant").put("angelegt", JETZT - 2 * tag));
        assertTrue(StandWachBedarf.haGekoppelt(root, JETZT));
        assertFalse(StandWachBedarf.haGekoppelt(new JSONObject(), JETZT));
        assertFalse(StandWachBedarf.haGekoppelt(null, JETZT));
        // über lage(): Wächter aus + HA → smarthome
        assertEquals("smarthome", StandWachBedarf.grund(StandWachBedarf.lage(root,
                StandWachBedarf.zustand(JETZT, 1_000L, false, false, null, false, false, false, true, false),
                false, JETZT, 2_000L)));
    }

    @Test
    public void mqttAusDemZustand() throws Exception {
        JSONObject z = StandWachBedarf.zustand(JETZT, 1_000L, false, false, null, false, false, false, true, true);
        assertEquals("smarthome", StandWachBedarf.grund(StandWachBedarf.lage(new JSONObject(), z, false, JETZT, 2_000L)));
        JSONObject ohne = StandWachBedarf.zustand(JETZT, 1_000L, false, false, null, false, false, false, true, false);
        assertNull(StandWachBedarf.grund(StandWachBedarf.lage(new JSONObject(), ohne, false, JETZT, 2_000L)));
    }

    /**
     * Pendeln: Gerät schläft 5 min, Revival-Alarm weckt. Wanduhr-Alter 5 min, Wachzeit-Alter nur Sekunden → frisch,
     * also bleibt „kein Bedarf“ und das Gerät schläft gleich weiter (kein wach → 15 s → schlafen je Alarm).
     */
    @Test
    public void frischeInWachzeitVerhindertPendeln() throws Exception {
        long up = 500_000L;
        JSONObject z = StandWachBedarf.zustand(JETZT, up, false, false, null, false, false, false, true, false);
        long[][] t = {
                // wandAlter,            wachAlter, → frisch
                {5 * 60_000L,            3_000L,    1},   // Revival nach 5 min Schlaf
                {3 * 60 * 60_000L,       20_000L,   1},   // 3 h Schlaf, kurz wach
                {5_000L,                 59_000L,   1},
                {70_000L,                70_000L,   0},   // wach, aber Kamera-Daemon schreibt nicht mehr → unbekannt
                {StandWachBedarf.WAND_MAX_MS + 1, 1_000L, 0},  // Obergrenze Wanduhr
                {5_000L,                 -1_000L,   0},   // Neustart: Uptime kleiner als geschrieben
        };
        for (long[] r : t) {
            StandWachBedarf.Lage l = StandWachBedarf.lage(new JSONObject(), z, false, JETZT + r[0], up + r[1]);
            assertEquals(java.util.Arrays.toString(r), r[2] == 1, l.zustandBekannt);
            assertEquals(java.util.Arrays.toString(r), r[2] == 1 ? null : "unbekannt", StandWachBedarf.grund(l));
        }
        // ohne Feld up (alte Zeile) bleibt die Wanduhr-Regel
        JSONObject alt = StandWachBedarf.zustand(JETZT, false, false, null, false, false, false, true);
        assertFalse(StandWachBedarf.lage(new JSONObject(), alt, false, JETZT + 5 * 60_000L, up).zustandBekannt);
    }

    /**
     * Batterieschutz: Wächter-Stopp v12/soc → nur Aufnahme, Update, Fernzugriff, Tiermodus halten wach.
     * Spalten: guardStop, telegram, smarthome(HA), gekoppelt, camping, tier, aufnahme, update, fern → grund
     */
    @Test
    public void batterieschutzTabelle() {
        Object[][] t = {
                {"v12",  true,  false, false, false, false, false, false, false, null},
                {"soc",  true,  false, false, false, false, false, false, false, null},
                {"v12",  false, true,  false, false, false, false, false, false, null},
                {"v12",  false, false, true,  false, false, false, false, false, null},
                {"soc",  false, false, false, true,  false, false, false, false, null},
                {"v12",  true,  true,  true,  true,  false, false, false, false, null},
                {"v12",  false, false, false, false, true,  false, false, false, "tiermodus"},  // Tierschutz
                {"soc",  true,  false, false, false, false, true,  false, false, "aufnahme"},
                {"v12",  false, false, false, false, false, false, true,  false, "update"},
                {"soc",  false, false, false, false, false, false, false, true,  "fernzugriff"},
                // park (maxParkHours): alle anderen Gründe gelten weiter
                {"park", true,  false, false, false, false, false, false, false, "telegram"},
                {"park", false, true,  false, false, false, false, false, false, "smarthome"},
                {"park", false, false, true,  false, false, false, false, false, "gekoppelt"},
                {"park", false, false, false, true,  false, false, false, false, "camping"},
                {"park", false, false, false, false, false, false, false, false, null},
                // window: zählt nicht als Stopp → Wächter-Grund
                {"window", false, false, false, false, false, false, false, false, "waechter"},
                // kein Stopp: gekoppelt hält wach wie smarthome
                {null,   false, false, true,  false, false, false, false, false, "gekoppelt"},
        };
        for (Object[] z : t) {
            StandWachBedarf.Lage l = new StandWachBedarf.Lage();
            String gs = (String) z[0];
            l.waechterAn = gs != null;                         // Zeilen mit Stopp: Wächter eingeschaltet
            l.waechterGestoppt = StandWachBedarf.stoppZaehlt(gs);
            l.batterieStopp = "v12".equals(gs) || "soc".equals(gs);
            l.telegramErreichbar = (Boolean) z[1];
            l.haGekoppelt = (Boolean) z[2];
            l.gekoppelt = (Boolean) z[3];
            l.camping = (Boolean) z[4];
            l.tiermodus = (Boolean) z[5];
            l.aufnahme = (Boolean) z[6];
            l.update = (Boolean) z[7];
            l.fernzugriff = (Boolean) z[8];
            l.zustandBekannt = true;
            assertEquals(java.util.Arrays.toString(z), z[9], StandWachBedarf.grund(l));
            if (l.batterieStopp) {
                // Netz-Wecken nur für Fernzugriff, Update, Tiermodus (Kamera aus)
                assertEquals(java.util.Arrays.toString(z), l.fernzugriff || l.update || l.tiermodus,
                        StandWachBedarf.mcuWecken(l));
            }
        }
    }

    @Test
    public void batterieStoppAusDemZustand() throws Exception {
        JSONObject root = new JSONObject().put("surveillance", new JSONObject().put("surveillanceEnabled", true))
                .put("telegram", new JSONObject().put("botToken", "x").put("ownerChatId", 42L))
                .put("kopplungen", new JSONObject().put("geraete", new org.json.JSONArray()
                        .put(new JSONObject().put("art", "homeassistant").put("zuletzt", JETZT))));
        StandWachBedarf.Lage v12 = StandWachBedarf.lage(root,
                StandWachBedarf.zustand(JETZT, 1_000L, false, false, "v12", true, false, false, true, true),
                false, JETZT, 2_000L);
        assertTrue(v12.batterieStopp);
        assertNull("Telegram, HA, MQTT, Camping halten bei v12 nicht", StandWachBedarf.grund(v12));
        StandWachBedarf.Lage park = StandWachBedarf.lage(root,
                StandWachBedarf.zustand(JETZT, 1_000L, false, false, "park", false, false, false, true, false),
                false, JETZT, 2_000L);
        assertFalse(park.batterieStopp);
        assertEquals("telegram", StandWachBedarf.grund(park));
        // unbekannter Zustand: Stopp unbekannt → wach wie bisher
        assertTrue(StandWachBedarf.wachHalten(StandWachBedarf.lage(root, null, false, JETZT, 2_000L)));
    }

    @Test
    public void gekoppeltNurCockpitUndBesitzerHandy() throws Exception {
        long tag = 24L * 3600 * 1000;
        org.json.JSONArray g = new org.json.JSONArray()
                .put(new JSONObject().put("art", "handy").put("zuletzt", JETZT)
                        .put("rechte", new org.json.JSONArray().put("klima")))          // kein Besitzer
                .put(new JSONObject().put("art", "dienst").put("zuletzt", JETZT))
                .put(new JSONObject().put("art", "web").put("zuletzt", JETZT))
                .put(new JSONObject().put("art", "cockpit").put("zuletzt", JETZT - 31 * tag));  // abgelaufen
        JSONObject root = new JSONObject().put("kopplungen", new JSONObject().put("geraete", g));
        assertFalse(StandWachBedarf.gekoppelt(root, JETZT));
        g.put(new JSONObject().put("art", "handy").put("zuletzt", JETZT - tag)
                .put("rechte", new org.json.JSONArray().put("besitzer")));
        assertTrue(StandWachBedarf.gekoppelt(root, JETZT));
        org.json.JSONArray c = new org.json.JSONArray().put(new JSONObject().put("art", "cockpit").put("angelegt", JETZT));
        assertTrue(StandWachBedarf.gekoppelt(new JSONObject().put("kopplungen", new JSONObject().put("geraete", c)), JETZT));
        assertFalse(StandWachBedarf.gekoppelt(null, JETZT));
        assertEquals("besitzer", at.greenchili.surfmate.auth.Kopplungen.RECHT_BESITZER);
    }

    @Test
    public void verdrahtung() throws Exception {
        String acc = lies("src/main/java/at/greenchili/surfmate/daemon/AccSentryDaemon.java");
        // Schleife: Entscheidung je Takt, ohne Bedarf WakeLock frei und keine künstliche Aktivität
        assertTrue(acc.contains("StandWachBedarf.jetzt()"));
        assertTrue(acc.contains("releaseWakeLock();"));
        assertTrue(acc.contains("&& swWach"));
        assertTrue(acc.contains("&& swIsp"));
        assertTrue(acc.contains("&& swMcu"));
        // Unterspannungs-Wecken (HAL LOW) unverändert: weiter nur am Schalter, nicht am Bedarf
        int lowWake = acc.indexOf("private static boolean applyLowBatteryWake(long generation)");
        int lowWakeEnde = acc.indexOf("private static void requestLatestSurveillanceIntentReconciliation", lowWake);
        assertTrue(lowWake > 0 && lowWakeEnde > lowWake);
        assertFalse(acc.substring(lowWake, lowWakeEnde).contains("StandWachBedarf"));
        String bvm = lies("src/main/java/at/greenchili/surfmate/power/BatteryVoltageMonitorV2.java");
        assertTrue(bvm.contains("StandWachBedarf.wachHaltenJetzt()"));
        int fw = bvm.indexOf("private static boolean forceWake()");
        assertTrue(fw > 0);
        assertFalse(bvm.substring(fw).contains("isKeepUsbPowerOnAccOff()"));
        String cam = lies("src/main/java/at/greenchili/surfmate/daemon/CameraDaemon.java");
        assertTrue(cam.contains("startStandWachZustand();"));
        assertTrue(cam.contains("GuardStopMonitor.aktuellerGrund()"));
        String app = lies("src/main/java/at/greenchili/surfmate/services/DaemonKeepaliveService.kt");
        assertTrue(app.contains("startStandWachTakt()"));
        assertTrue(app.contains("!standWachBedarf()"));
        String http = lies("src/main/java/at/greenchili/surfmate/server/HttpServer.java");
        assertTrue(http.contains("StandWachBedarf.fernzugriff("));
        // Smarthome: Kamera-Daemon schreibt MQTT-Schalter und Wachzeit; Grund wird je Wechsel geloggt
        assertTrue(cam.contains("m.hatEingeschaltete()"));
        assertTrue(cam.contains("android.os.SystemClock.uptimeMillis()"));
        assertTrue(lies("src/main/java/at/greenchili/surfmate/mqtt/MqttConnectionManager.java")
                .contains("return !store.getEnabled().isEmpty();"));
        assertTrue(acc.contains("\"Stand: Wach-Grund=\""));
        assertTrue(acc.contains("if (jetzt.equals(standWachZuletzt)) return;"));
        assertTrue(app.contains("if (grund != standWachGrund)"));
    }

    static String lies(String p) throws Exception {
        return new String(Files.readAllBytes(Paths.get(p)), StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------ 0.1.43.51 Schlafen in Ruhezonen

    /** Zu Hause abgestellt, Wächter pausiert, alles gekoppelt, Option an. */
    private static StandWachBedarf.Lage zuhause() {
        StandWachBedarf.Lage l = new StandWachBedarf.Lage();
        l.waechterAn = l.telegramErreichbar = l.haGekoppelt = l.mqtt = l.gekoppelt = true;
        l.zustandBekannt = l.accAus = l.ruhezone = l.schlafOption = true;
        return l;
    }

    @Test
    public void ruhezoneSchlaeftNurMitOption() {
        StandWachBedarf.Lage l = zuhause();
        assertNull(StandWachBedarf.grund(l));
        assertFalse(StandWachBedarf.mcuWecken(l));
        l.schlafOption = false;
        assertEquals("waechter", StandWachBedarf.grund(l));
        assertTrue(StandWachBedarf.mcuWecken(l));
    }

    @Test
    public void ruhezoneNurSicherAbgestelltUndOhneKamera() {
        StandWachBedarf.Lage l = zuhause();
        l.ruhezone = false;
        assertEquals("woanders bleibt der Wächter wach", "waechter", StandWachBedarf.grund(l));
        l = zuhause();
        l.kameraLaeuft = true;
        assertEquals("Wächter doch scharf", "waechter", StandWachBedarf.grund(l));
        l = zuhause();
        l.accAus = false;
        assertEquals("Auto an oder Zustand noch von der Fahrt", "waechter", StandWachBedarf.grund(l));
        l = zuhause();
        l.zustandBekannt = false;
        assertEquals("waechter", StandWachBedarf.grund(l));
        assertTrue(StandWachBedarf.mcuWecken(l));
    }

    @Test
    public void ruhezoneLaufendesHaeltWach() {
        StandWachBedarf.Lage l = zuhause(); l.camping = true;
        assertEquals("camping", StandWachBedarf.grund(l));
        assertTrue(StandWachBedarf.mcuWecken(l));
        l.batterieStopp = true;
        assertNull("Batterieschutz geht auch hier vor", StandWachBedarf.grund(l));
        l = zuhause(); l.tiermodus = true;
        assertEquals("tiermodus", StandWachBedarf.grund(l));
        l.batterieStopp = true;
        assertEquals("tiermodus", StandWachBedarf.grund(l));
        l = zuhause(); l.aufnahme = true;
        assertEquals("aufnahme", StandWachBedarf.grund(l));
        l = zuhause(); l.update = true;
        assertEquals("update", StandWachBedarf.grund(l));
        l = zuhause(); l.fernzugriff = true;
        assertEquals("fernzugriff", StandWachBedarf.grund(l));
    }

    /** Ganzer Weg über Config und Zustandsdatei: schlafen zu Hause, losfahren, woanders abstellen. */
    @Test
    public void ruhezoneUeberDieZustandsdatei() throws Exception {
        JSONObject root = new JSONObject().put("surveillance", new JSONObject().put("surveillanceEnabled", true))
                .put("energie", new JSONObject().put(StandWachBedarf.SCHLAF_SCHALTER, true));
        JSONObject daheim = StandWachBedarf.zustand(JETZT, 1_000L, false, false, null, false, false, false, true,
                true, true);
        assertNull(StandWachBedarf.grund(StandWachBedarf.lage(root, daheim, false, JETZT + 10_000L, 11_000L)));
        // nach acht Stunden Schlaf (Wachzeit kaum weiter): schläft wieder ein statt zu pendeln
        assertNull(StandWachBedarf.grund(StandWachBedarf.lage(root, daheim, false, JETZT + 8 * 3_600_000L, 20_000L)));
        JSONObject faehrt = StandWachBedarf.zustand(JETZT, 1_000L, false, false, null, false, false, false, false,
                true, true);
        assertEquals("waechter", StandWachBedarf.grund(StandWachBedarf.lage(root, faehrt, false, JETZT, 1_000L)));
        JSONObject woanders = StandWachBedarf.zustand(JETZT, 1_000L, false, false, null, false, false, false, true,
                true, false);
        assertEquals("waechter", StandWachBedarf.grund(StandWachBedarf.lage(root, woanders, false, JETZT, 1_000L)));
        // Zustand einer älteren Version (Feld fehlt) und Option nicht gesetzt: wie bisher
        daheim.remove("ruhezone");
        assertEquals("waechter", StandWachBedarf.grund(StandWachBedarf.lage(root, daheim, false, JETZT, 1_000L)));
        root.remove("energie");
        daheim.put("ruhezone", true);
        assertEquals("waechter", StandWachBedarf.grund(StandWachBedarf.lage(root, daheim, false, JETZT, 1_000L)));
    }

    @Test
    public void ruhezoneNurMitFrischemOrt() {
        long f = StandWachBedarf.ORT_FRISCH_MS;
        assertTrue("frischer Ort beim Abstellen", StandWachBedarf.ruhezoneBelegt(false, true, true, 5_000));
        assertTrue("Garage: danach kein GPS mehr", StandWachBedarf.ruhezoneBelegt(true, true, true, 8 * 3_600_000L));
        assertFalse("Fahrt ohne GPS, alter Ort", StandWachBedarf.ruhezoneBelegt(false, true, true, f + 1));
        assertFalse("Neustart im Stand, nur gemerkter Ort", StandWachBedarf.ruhezoneBelegt(false, true, true, -1));
        assertFalse("losgefahren", StandWachBedarf.ruhezoneBelegt(true, false, true, 0));
        assertFalse("Zone verlassen oder abgeschaltet", StandWachBedarf.ruhezoneBelegt(true, true, false, 0));
    }

    @Test
    public void ruhezoneSchalterAbWerkAus() {
        at.greenchili.surfmate.einstellungen.Feld f = at.greenchili.surfmate.einstellungen.Katalog.finde(
                at.greenchili.surfmate.einstellungen.Katalog.felder(
                        new at.greenchili.surfmate.einstellungen.Katalog.Kontext()), "energie.schlafenInRuhezonen");
        assertEquals(Boolean.FALSE, f.standard);
        assertTrue(f.nurLesendExtern);
    }
}
