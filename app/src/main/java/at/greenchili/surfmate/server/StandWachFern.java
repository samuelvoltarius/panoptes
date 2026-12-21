package at.greenchili.surfmate.server;

/**
 * 0.1.43.45 Wachhalten nur bei Bedarf: Zählt eine Anfrage als „Fernzugriff“, der das Gerät im Stand wach hält?
 * Ja für eine Person aus der Ferne: Web-Sitzung, Fern-Vollzugriff, über tailscaled weitergereicht oder von einer
 * fremden Adresse (LAN, Tunnel, Brücke). Nein für Kopplungen (HA, EV-Cockpit, Handy-App fragen regelmäßig ab und
 * würden das Gerät sonst nie schlafen lassen) und für Aufrufe am Gerät selbst (App, Launcher, Autobildschirm).
 */
final class StandWachFern {

    private StandWachFern() {}

    static boolean zaehlt(boolean kopplung, boolean webSitzung, boolean fernVoll, boolean tailscaledRelay,
                          boolean loopback) {
        if (kopplung) return false;
        if (webSitzung || fernVoll || tailscaledRelay) return true;
        return !loopback;
    }
}
