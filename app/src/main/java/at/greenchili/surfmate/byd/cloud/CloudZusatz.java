package at.greenchili.surfmate.byd.cloud;

import at.greenchili.surfmate.logging.DaemonLogger;

import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 0.1.43.25: Cloud-Felder aus dem BYD-Datenabgleich, die Panoptes bisher nicht genutzt hat. Rein und testbar bis auf
 * das gedrosselte Protokoll und den Speicher der letzten homePage-Werte.
 *
 * <p>Grundsatz: lieber kein Wert als ein falscher. {@code -1} und {@code 255} heißen immer „kein Wert“.
 *
 * <ul>
 *   <li>Türen, Kofferraum, Haube: pyBYD {@code DoorOpenState} (0 zu, 1 offen, −1 unbekannt) – belegt, wird als
 *       Rückfall genutzt, wenn das SDK keinen Wert hat.</li>
 *   <li>Ladegrenze {@code evSocLimit} (1–100 %) und Ladeende {@code chargeEndHour/Minute}: in pyBYD nicht geparst,
 *       Bedeutung aus dem Feldnamen; nur gültige Bereiche werden übernommen, immer mit Quelle „cloud“.</li>
 *   <li>Wachmodus, Update, Werkstattmodus, Entfrosten/Heizen: Bedeutung nicht am Surf beobachtet → nur roh in der API
 *       ({@code …_roh}) und im Protokoll, nie als Hinweis auf dem Bildschirm oder der Brille.</li>
 * </ul>
 */
public final class CloudZusatz {

    private static final DaemonLogger logger = DaemonLogger.getInstance("CloudZusatz");

    private CloudZusatz() {}

    /** Ladeende aus der Cloud gilt nur so lange (es ändert sich während des Ladens). */
    public static final long LADE_ENDE_MAX_ALTER_MS = VehicleCloudSnapshot.TELEMETRY_MAX_AGE_MS;
    /** Die Ladegrenze ändert sich selten; älter als eine Woche wird sie nicht mehr gezeigt. */
    public static final long LADEZIEL_MAX_ALTER_MS = 7L * 24L * 60L * 60L * 1000L;

    /** Namen der Roh-Felder in der API, in fester Reihenfolge. */
    public static final String[] ROH_NAMEN = {
            "wachmodus_roh", "update_roh", "werkstattmodus_roh",
            "entfrosten_vorne_roh", "entfrosten_hinten_roh", "wischerheizung_roh"};

    // ==================================================================== Türen, Haube, Kofferraum

    /** pyBYD DoorOpenState → 0 zu, 1 offen, sonst −1 (unbekannt, auch −1/255/Platzhalter). */
    public static int tuerOffen(int roh) {
        return roh == 0 || roh == 1 ? roh : -1;
    }

    /**
     * Ergänzt fehlende Türen/Klappen ({@code lf, rf, lr, rr, hood, trunk}) aus einem frischen Cloud-Stand. Werte vom
     * SDK bleiben unangetastet. Gibt die Schlüssel zurück, die aus der Cloud kamen (leer, wenn keiner).
     */
    public static java.util.List<String> tuerenErgaenzen(JSONObject doorOpen, VehicleCloudSnapshot s) {
        java.util.List<String> ausCloud = new java.util.ArrayList<>();
        if (doorOpen == null || s == null) return ausCloud;
        String[] keys = {"lf", "rf", "lr", "rr", "hood", "trunk"};
        int[] werte = {s.leftFrontDoor, s.rightFrontDoor, s.leftRearDoor, s.rightRearDoor, s.forehold, s.trunkLid};
        for (int i = 0; i < keys.length; i++) {
            if (doorOpen.has(keys[i])) continue;
            int w = tuerOffen(werte[i]);
            if (w < 0) continue;
            try {
                doorOpen.put(keys[i], w == 1);
                ausCloud.add(keys[i]);
            } catch (Exception ignored) { }
        }
        return ausCloud;
    }

    // ==================================================================== Ladegrenze, Ladeende

    /** Ladegrenze in Prozent (1–100), sonst −1 (−1, 0, 255 und alles außerhalb = kein Wert). */
    public static int ladeziel(int roh) {
        return roh >= 1 && roh <= 100 ? roh : -1;
    }

    /** Uhrzeit des Ladeendes „HH:MM“ oder null (−1 oder außerhalb 0–23 / 0–59 = kein Wert). */
    public static String ladeEnde(int stunde, int minute) {
        if (stunde < 0 || stunde > 23 || minute < 0 || minute > 59) return null;
        return String.format(Locale.ROOT, "%02d:%02d", stunde, minute);
    }

    /** Letzte Werte aus {@code /control/smartCharge/homePage} (die Panoptes ohnehin abfragt). */
    private static volatile int homeLadeziel = -1;
    private static volatile long homeLadezielStand;
    private static volatile String homeLadeEnde;
    private static volatile long homeLadeEndeStand;

    /** Aus einer homePage-Antwort übernehmen; nur gültige Werte, sonst bleibt der letzte (Ladegrenze) bzw. verfällt. */
    public static void merkeHomePage(JSONObject homePage, long jetzt) {
        if (homePage == null) return;
        int ziel = ladeziel(intWert(homePage, "evSocLimit"));
        if (ziel > 0) {
            homeLadeziel = ziel;
            homeLadezielStand = jetzt;
        }
        String ende = ladeEnde(intWert(homePage, "chargeEndHour"), intWert(homePage, "chargeEndMinute"));
        homeLadeEnde = ende;
        homeLadeEndeStand = jetzt;
    }

    /** Nur für Tests: Speicher leeren. */
    static void vergiss() {
        homeLadeziel = -1;
        homeLadezielStand = 0L;
        homeLadeEnde = null;
        homeLadeEndeStand = 0L;
        synchronized (PROTOKOLL) { PROTOKOLL.clear(); }
    }

    static int intWert(JSONObject o, String key) {
        if (o == null || !o.has(key) || o.isNull(key)) return -1;
        Object v = o.opt(key);
        if (v instanceof Number) return ((Number) v).intValue();
        try {
            return Integer.parseInt(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /**
     * Ladegrenze für die API, nur aus der Cloud (Echtzeit oder homePage, höchstens eine Woche alt):
     * {@code {wert, quelle:"cloud", stand}} oder null. Das SDK hat keine lesbare Ladegrenze: {@code socTargetPercent}
     * (15–70) ist der SoC-Halt der Plug-in-Hybride und wird bewusst nicht damit vermischt.
     */
    public static JSONObject ladezielJson(VehicleCloudSnapshot s, long jetzt) throws Exception {
        int wert = -1;
        long stand = 0L;
        if (s != null && ladeziel(s.evSocLimit) > 0) {
            wert = s.evSocLimit;
            stand = s.receivedAt;
        }
        if (homeLadeziel > 0 && homeLadezielStand > stand) {
            wert = homeLadeziel;
            stand = homeLadezielStand;
        }
        if (wert < 0 || stand <= 0L || jetzt - stand > LADEZIEL_MAX_ALTER_MS || stand > jetzt) return null;
        return new JSONObject().put("wert", wert).put("quelle", "cloud").put("stand", stand);
    }

    /** Ladeende für die API: nur aus der Cloud, höchstens 10 min alt. {@code {zeit, quelle, stand}} oder null. */
    public static JSONObject ladeEndeJson(VehicleCloudSnapshot s, long jetzt) throws Exception {
        String zeit = null;
        long stand = 0L;
        if (s != null) {
            String z = ladeEnde(s.chargeEndHour, s.chargeEndMinute);
            if (z != null) {
                zeit = z;
                stand = s.receivedAt;
            }
        }
        if (homeLadeEndeStand > stand) {
            zeit = homeLadeEnde;
            stand = homeLadeEndeStand;
        }
        if (zeit == null || stand <= 0L || jetzt - stand > LADE_ENDE_MAX_ALTER_MS || stand > jetzt) return null;
        return new JSONObject().put("zeit", zeit).put("quelle", "cloud").put("stand", stand);
    }

    // ==================================================================== Roh-Felder

    /** Roh-Wert für die API: null bei „kein Wert“ (−1, 255, negativ), sonst die Zahl wie geliefert. */
    public static Object rohWert(int roh) {
        return roh < 0 || roh == 255 ? JSONObject.NULL : (Object) roh;
    }

    static int[] rohWerte(VehicleCloudSnapshot s) {
        return new int[] {s.sentryStatus, s.upgradeStatus, s.repairModeSwitch,
                s.frontDefrostStatus, s.electricDefrostStatus, s.wiperHeatStatus};
    }

    /** Die sechs Felder mit offener Bedeutung, nur roh; ohne Cloud-Stand alle null. */
    public static JSONObject rohJson(VehicleCloudSnapshot s) throws Exception {
        JSONObject o = new JSONObject();
        int[] w = s == null ? null : rohWerte(s);
        for (int i = 0; i < ROH_NAMEN.length; i++) {
            o.put(ROH_NAMEN[i], w == null ? JSONObject.NULL : rohWert(w[i]));
        }
        o.put("stand", s == null ? JSONObject.NULL : (Object) s.receivedAt);
        return o;
    }

    private static final Map<String, Object> PROTOKOLL = new LinkedHashMap<>();

    /**
     * Schreibt die Roh-Felder ins Protokoll, aber nur, wenn sich einer geändert hat (Beobachtung für die offene
     * Bedeutung). Gibt die Protokollzeile zurück oder null. Nur Feldnamen und kleine Zahlen, nie VIN oder Orte.
     */
    public static String protokolliereRoh(VehicleCloudSnapshot s) {
        if (s == null) return null;
        int[] w = rohWerte(s);
        StringBuilder zeile = new StringBuilder();
        boolean geaendert = false;
        synchronized (PROTOKOLL) {
            for (int i = 0; i < ROH_NAMEN.length; i++) {
                Object neu = rohWert(w[i]);
                Object alt = PROTOKOLL.get(ROH_NAMEN[i]);
                if (!PROTOKOLL.containsKey(ROH_NAMEN[i]) || !String.valueOf(alt).equals(String.valueOf(neu))) {
                    geaendert = true;
                    PROTOKOLL.put(ROH_NAMEN[i], neu);
                }
                if (zeile.length() > 0) zeile.append(' ');
                zeile.append(ROH_NAMEN[i]).append('=').append(neu);
            }
        }
        if (!geaendert) return null;
        String text = "Cloud-Zusatzfelder (Bedeutung offen, nur Beobachtung): " + zeile;
        try { logger.info(text); } catch (Throwable ignored) { }
        return text;
    }

    // ==================================================================== Launcher

    /**
     * Kompakter Block für {@code /api/launcher/v1/summary}: nur Werte mit belegter Bedeutung (Ladegrenze, Ladeende,
     * Wochenschnitt eigen/Modell, Fahrzeugbild). Keine Roh-Felder und keine Hinweise (Wachmodus, Update, Werkstatt,
     * Entfrosten sind am Surf nicht belegt). Fehlt etwas: null.
     */
    public static JSONObject launcherBlock(VehicleCloudSnapshot s, JSONObject woche, boolean bildDa, long jetzt)
            throws Exception {
        JSONObject o = new JSONObject();
        JSONObject ziel = ladezielJson(s, jetzt);
        o.put("ladeziel", ziel == null ? JSONObject.NULL : (Object) ziel.getInt("wert"));
        JSONObject ende = ladeEndeJson(s, jetzt);
        o.put("ladeEnde", ende == null ? JSONObject.NULL : ende.getString("zeit"));
        Object selbst = woche == null ? JSONObject.NULL : woche.opt("selbstSchnitt");
        Object modell = woche == null ? JSONObject.NULL : woche.opt("modellSchnitt");
        o.put("verbrauchWoche", selbst == null ? JSONObject.NULL : selbst);
        o.put("verbrauchModell", modell == null ? JSONObject.NULL : modell);
        o.put("fahrzeugBild", bildDa ? FahrzeugBild.API_PFAD : JSONObject.NULL);
        o.put("quelle", "cloud");
        return o;
    }

    // ==================================================================== API-Block

    /**
     * Block {@code bydCloud} für {@code /api/vehicle/state} (Handy-App, Cockpit) und HA: Ladegrenze, Ladeende, die
     * Roh-Felder, die Wochenkurve aus dem Cache und ob ein Fahrzeugbild da ist. Holt selbst nichts aus dem Netz.
     */
    public static JSONObject apiBlock(VehicleCloudSnapshot s, JSONObject energieWoche,
                                      boolean bildDa, long jetzt) throws Exception {
        JSONObject o = new JSONObject();
        JSONObject ziel = ladezielJson(s, jetzt);
        o.put("ladeziel", ziel == null ? JSONObject.NULL : ziel);
        JSONObject ende = ladeEndeJson(s, jetzt);
        o.put("ladeEnde", ende == null ? JSONObject.NULL : ende);
        o.put("roh", rohJson(s));
        o.put("energieWoche", energieWoche == null ? JSONObject.NULL : energieWoche);
        o.put("fahrzeugBild", bildDa ? FahrzeugBild.API_PFAD : JSONObject.NULL);
        return o;
    }

    /** 0.1.43.59 für die Startseite: {@code {neu}} bei einem BYD-Update, sonst null. Keine fremden Texte. */
    public static JSONObject updateKurz(JSONObject hinweis) throws Exception {
        return hinweis == null || !hinweis.optBoolean("da", false) ? null
                : new JSONObject().put("neu", BydUpdateHinweis.version(hinweis.opt("neu")));
    }
}
