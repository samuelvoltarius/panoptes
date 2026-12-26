package at.greenchili.surfmate.surveillance;

import at.greenchili.surfmate.logging.DaemonLogger;
import at.greenchili.surfmate.notifications.NotificationBus;
import at.greenchili.surfmate.notifications.NotificationEvent;
import at.greenchili.surfmate.recording.AusloeserInfo;
import at.greenchili.surfmate.server.Messages;
import at.greenchili.surfmate.telegram.TelegramNotifier;

import java.io.File;
import java.util.ArrayDeque;

/**
 * 0.1.43.51 Parkstoß melden: Ein Stoß am geparkten, bewachten Auto wird gemeldet, auch wenn die Kamera nichts erkennt.
 * Vorher startete {@code triggerShockEvent} nur die Aufnahme; ohne erkannte Person blieb die Meldung still.
 *
 * <p>Schalter {@code warnungen.stoss}, ab Werk an. Schutz gegen eine Flut ({@link Drossel}): höchstens alle
 * {@link #ABSTAND_MS} und {@link #MAX_IM_FENSTER} je {@link #FENSTER_MS}; ausgelassene Stöße zählt die nächste Meldung
 * mit. Die Aufnahme läuft immer. Eine zugeschlagene oder offene Tür ist kein Parkstoß ({@link #vonTuer}).
 */
public final class StossMeldung {

    public static final String KATEGORIE = "surveillance.shock";
    static final long ABSTAND_MS = 5 * 60_000L;
    static final long FENSTER_MS = 6 * 3_600_000L;
    static final int MAX_IM_FENSTER = 6;
    static final long TUER_VORHER_MS = 10_000L;
    static final long TUER_NACHHER_MS = 5_000L;

    private static final DaemonLogger logger = DaemonLogger.getInstance("StossMeldung");
    private static final Drossel DROSSEL = new Drossel();

    /** Zeitpunkt des Stoßes und Anzahl der seit der letzten Meldung ausgelassenen Stöße. */
    public final long zeitMs;
    public final int ausgelassen;

    StossMeldung(long zeitMs, int ausgelassen) {
        this.zeitMs = zeitMs;
        this.ausgelassen = ausgelassen;
    }

    /** Reine Bremse gegen Meldungsflut (monotone Zeit). */
    static final class Drossel {
        private final ArrayDeque<Long> gemeldet = new ArrayDeque<>();
        private int ausgelassen;

        /** @return -1 = nicht melden, sonst Anzahl der vorher ausgelassenen Stöße. */
        synchronized int pruefe(long jetzt) {
            while (!gemeldet.isEmpty() && jetzt - gemeldet.peekFirst() >= FENSTER_MS) gemeldet.pollFirst();
            boolean zuFrueh = !gemeldet.isEmpty() && jetzt - gemeldet.peekLast() < ABSTAND_MS;
            if (zuFrueh || gemeldet.size() >= MAX_IM_FENSTER) {
                ausgelassen++;
                return -1;
            }
            gemeldet.addLast(jetzt);
            int n = ausgelassen;
            ausgelassen = 0;
            return n;
        }
    }

    /**
     * Kam die Erschütterung von einer eigenen Tür? Ja, wenn eine Tür dabei offen stand oder kurz davor bzw. gleich
     * danach zuging (die Türmeldung kommt etwas später als der Sensor). 0 = noch keine Tür zugegangen.
     */
    static boolean vonTuer(long stossMs, long letztesZuMs, boolean tuerOffen) {
        if (tuerOffen) return true;
        return letztesZuMs > 0 && letztesZuMs >= stossMs - TUER_VORHER_MS && letztesZuMs <= stossMs + TUER_NACHHER_MS;
    }

    /** Darf dieser Stoß gemeldet werden? null = nein (dann läuft das Ereignis wie eine normale Bewegung weiter). */
    public static StossMeldung pruefe(long stossMs, boolean tuerOffen) {
        if (stossMs <= 0) return null;
        if (!WarnungenKonfig.an(WarnungenKonfig.STOSS)) return null;
        if (vonTuer(stossMs, TuerMerker.letztesZu(), tuerOffen)) {
            logger.info("Stoß nicht gemeldet: eigene Tür");
            return null;
        }
        int vorher = DROSSEL.pruefe(System.nanoTime() / 1_000_000L);
        if (vorher < 0) {
            logger.info("Stoß nicht einzeln gemeldet: Bremse gegen Meldungsflut");
            return null;
        }
        return new StossMeldung(stossMs, vorher);
    }

    /**
     * 0.1.43.55 Werkstattmodus: Stoß nur zählen (eigene Türen nicht) und dazu gar nichts melden. Die Aufnahme bleibt.
     *
     * @return true = es war ein Stoß und der Modus läuft
     */
    static boolean still(long stossMs, boolean tuerOffen) {
        if (stossMs <= 0 || !at.greenchili.surfmate.server.Werkstatt.get().aktiv()) return false;
        if (WarnungenKonfig.an(WarnungenKonfig.STOSS) && !vonTuer(stossMs, TuerMerker.letztesZu(), tuerOffen)) {
            at.greenchili.surfmate.server.Werkstatt.get().schluckt(KATEGORIE);
        }
        return true;
    }

    /**
     * 0.1.43.57: „Stoß“ neben dem Clip festhalten ({@code <clip>.ausloeser.json}), damit man danach suchen kann. Unabhängig
     * von Schalter, Bremse und Werkstattmodus, denn hier wird nichts gemeldet. Eigene Türen zählen nicht.
     */
    static boolean vermerke(File clip, long stossMs, boolean tuerOffen, double spitzeMs2) {
        if (clip == null || stossMs <= 0 || !clip.isFile() || vonTuer(stossMs, TuerMerker.letztesZu(), tuerOffen)) return false;
        return AusloeserInfo.schreibe(clip, AusloeserInfo.wert(AusloeserInfo.neu(stossMs, AusloeserInfo.STOSS,
                AusloeserInfo.QUELLE_SENSOR, "parkstoss"), "spitzeMs2", spitzeMs2));
    }

    public String uhrzeit() {
        return Warnungen.uhrzeit(zeitMs);
    }

    public String titel() {
        return Messages.get("notifications.stoss_titel", uhrzeit());
    }

    public String text(boolean mitVideo, boolean person) {
        StringBuilder sb = new StringBuilder(Messages.get(mitVideo
                ? "notifications.stoss_text" : "notifications.stoss_ohne_video"));
        if (person) sb.append(' ').append(Messages.get("notifications.stoss_person"));
        if (ausgelassen > 0) sb.append(' ').append(Messages.get("notifications.stoss_mehr", String.valueOf(ausgelassen)));
        return sb.toString();
    }

    /** Wächter scharf, aber es ließ sich keine eigene Aufnahme starten: sofort ohne Video melden. */
    static void ohneAufnahme(long stossMs) {
        if (still(stossMs, TuerMerker.offen())) return;
        StossMeldung m = pruefe(stossMs, TuerMerker.offen());
        if (m == null) return;
        try {
            NotificationBus.get().publish(new NotificationEvent(KATEGORIE, NotificationEvent.Severity.WARN,
                    m.titel(), m.text(false, false), "stoss", "/events.html?filter=sentry", null));
            TelegramNotifier.sendMessage("💥 *" + m.titel() + "*\n" + m.text(false, false), "STOSS");
        } catch (Throwable t) {
            logger.warn("Stoß melden: " + t.getMessage());
        }
    }
}
