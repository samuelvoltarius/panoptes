package at.greenchili.surfmate.byd.cloud;

import at.greenchili.surfmate.logging.DaemonLogger;
import at.greenchili.surfmate.notifications.NotificationBus;
import at.greenchili.surfmate.notifications.NotificationEvent;
import at.greenchili.surfmate.server.Messages;

/**
 * 0.1.43.59: „BYD hat ein Update für dein Auto“ als Meldung aufs Handy und an Telegram. Nur mit dem eigenen Schalter
 * {@code bydCloud.updateMeldung} (ab Werk aus), je Version einmal. Startet und bestätigt nie ein Update.
 */
public final class BydUpdateMeldung {

    public static final String KATEGORIE = "vehicle.byd_update";
    private static final DaemonLogger logger = DaemonLogger.getInstance("BydUpdateMeldung");

    private BydUpdateMeldung() {}

    static void pruefen(CloudTagesAbruf t, boolean schalter, long jetzt) {
        String version = t.updateMeldenJetzt(schalter, jetzt);
        if (version == null) return;
        logger.info("BYD-Update gemeldet");
        NotificationBus.get().publish(new NotificationEvent(KATEGORIE, NotificationEvent.Severity.INFO,
                Messages.text("notifications.byd_update_titel", "BYD has an update for your car"),
                Messages.text("notifications.byd_update_text", "Version {0}. After the update, check that Panoptes still runs.", version),
                "byd-update", "/local/byd-cloud.html#status", null));
    }
}
