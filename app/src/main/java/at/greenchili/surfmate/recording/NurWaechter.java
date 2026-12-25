package at.greenchili.surfmate.recording;

import at.greenchili.surfmate.recording.RecordingModeManager.Mode;

import org.json.JSONObject;

/**
 * „Nur Wächter“ (0.1.43.51): beim Fahren keine Kamera-Arbeit für Aufnahme und Ring, beim Parken der Wächter wie gehabt.
 * Schalter {@code recording.nurWaechter}, ab Werk AUS.
 *
 * <p>Der Schalter liegt wie eine Folie über den Einstellungen: Er schreibt keine einzige davon um. Abschalten heißt
 * deshalb nur Folie weg, und es gilt wieder genau, was gespeichert ist (auch was in der Zwischenzeit geändert wurde,
 * auch nach Neustart, Absturz oder Update).
 *
 * <p>Der Wächter kennt diesen Schalter nicht (Test {@code NurWaechterTest}): Sein Weg beim Abstellen beginnt immer mit
 * „Kamera-Pipeline zu, dann Wächter starten“, egal welcher Aufnahmemodus gilt. „Aufnahme aus“ ist ein vorhandener,
 * erprobter Modus; mehr macht der Schalter beim Fahren nicht.
 *
 * <p>Reine Logik, hier wird nichts geschaltet. Umsetzung: {@link RecordingModeManager#nurWaechterAbgleichen()}.
 */
public final class NurWaechter {

    public static final String SCHALTER = "nurWaechter";
    public static final boolean STANDARD = false;

    private NurWaechter() {}

    /** Schalter aus der Config. Config nicht lesbar oder leer: es bleibt, wie es war (kein Flattern im Fahren). */
    public static boolean an(JSONObject root, boolean bisher) {
        if (root == null || root.length() == 0) return bisher;
        JSONObject r = root.optJSONObject(EreignisClip.ABSCHNITT);
        Object v = r == null ? null : r.opt(SCHALTER);
        return v instanceof Boolean ? (Boolean) v : STANDARD;
    }

    /** Laufzeit. */
    public static boolean an(boolean bisher) {
        try {
            return an(at.greenchili.surfmate.config.UnifiedConfigManager.loadConfig(), bisher);
        } catch (Throwable t) {
            return bisher;
        }
    }

    // ---------------------------------------------------------------- Aufnahmemodus

    /** Was der {@link RecordingModeManager} intern fahren soll. */
    public static final class Ziel {
        public final Mode modus;
        /** Nur-Ring-Betrieb für den Ereignis-Clip (intern DRIVE_MODE ohne Aufnahme). */
        public final boolean ring;

        Ziel(Mode modus, boolean ring) {
            this.modus = modus;
            this.ring = ring;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Ziel && ((Ziel) o).modus == modus && ((Ziel) o).ring == ring;
        }

        @Override
        public int hashCode() {
            return modus.hashCode() * 2 + (ring ? 1 : 0);
        }

        @Override
        public String toString() {
            return modus + (ring ? "+Ring" : "");
        }
    }

    public static Ziel ziel(Mode gespeichert, boolean ereignisClip, boolean nurWaechter) {
        if (nurWaechter || gespeichert == null) return new Ziel(Mode.NONE, false);
        if (gespeichert == Mode.NONE && ereignisClip) return new Ziel(Mode.DRIVE_MODE, true);
        return new Ziel(gespeichert, false);
    }

    /** Gespeicherter Modus; ungültig = NONE (wie beim Laden). */
    public static Mode modus(JSONObject recording) {
        try {
            return Mode.valueOf(recording.optString("mode", "NONE").toUpperCase(java.util.Locale.ROOT));
        } catch (RuntimeException e) {
            return Mode.NONE;
        }
    }

    /** Wie eine Änderung des Schalters umgesetzt wird. */
    public enum Schritt {
        NICHTS,
        /** Zündung aus: nur merken. Die Kamera gehört jetzt dem Wächter, sie wird nicht angefasst. */
        NUR_MERKEN,
        /** Zündung an: sofort umschalten, wie bei einer Moduswahl am Display. */
        UMSCHALTEN,
        /** Zündung an, aber der Wächter hat die Kamera noch: nicht anfassen, beim nächsten Takt wieder prüfen. */
        SPAETER
    }

    public static Schritt schritt(boolean angewendet, boolean gewuenscht, boolean accAn, boolean waechterHatKamera) {
        if (angewendet == gewuenscht) return Schritt.NICHTS;
        if (!accAn) return Schritt.NUR_MERKEN;
        return waechterHatKamera ? Schritt.SPAETER : Schritt.UMSCHALTEN;
    }

    // ---------------------------------------------------------------- Ereignis-Clip

    public enum Ereignis {
        AUS,
        /** Wie gehabt: Clip aus dem Ring sichern. */
        CLIP,
        /** Kein Ring, also kein Clip. Die Sofort-Nachricht an den eigenen Telegram-Chat geht trotzdem. */
        NUR_MELDUNG
    }

    public static Ereignis ereignis(boolean clipSchalter, boolean nurWaechter, boolean unfallTelegram) {
        if (!clipSchalter) return Ereignis.AUS;
        if (!nurWaechter) return Ereignis.CLIP;
        return unfallTelegram ? Ereignis.NUR_MELDUNG : Ereignis.AUS;
    }

    // ---------------------------------------------------------------- Dashcam des Autos

    /**
     * Wirksamer Modus der Auto-Dashcam beim Fahren. Nutzt der Wächter diese Kamera beim Parken mit, bleibt sie warm
     * („smart“ ohne laufende Aufnahme schreibt nichts), damit sie dort nicht später bereit ist als bisher.
     */
    public static String oemFahrt(String rec, String surv, boolean nurWaechter) {
        if (!nurWaechter || "off".equals(rec)) return rec;
        return surv == null || "off".equals(surv) ? "off" : "smart";
    }
}
