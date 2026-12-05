package at.greenchili.surfmate.navmap.oem

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import at.greenchili.surfmate.tacho.TachoFremdNavi

/**
 * Opt-in bridge from Google Maps/Waze notifications to the already gated OEM
 * navigation publisher. Package allow-list and parsing happen before any frame;
 * daemon-side platform capability checks remain authoritative.
 *
 * 0.1.43.30 (Navi im Tacho): the same parsed notification also feeds the Panoptes tacho view
 * ([TachoFremdNavi], same app process, own switch `tachoNavi.naviFremd`, default off). That path
 * never talks to the cluster, so it works on Single-OS cars too; the OEM path above is unchanged.
 */
class ExternalNavigationNotificationService : NotificationListenerService() {
    @Volatile private var activeKey: String? = null

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val notification = sbn?.notification ?: return
        val extras = notification.extras ?: return
        val details = ExternalNavigationNotificationParser.details(
            sbn.packageName,
            listOf(
                extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
                extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
                extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString(),
                extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()
            )
        ) ?: return
        activeKey = sbn.key
        val frame = details.frame
        OemNavigationClient.publishExternal(frame.maneuverType, frame.distanceMeters, frame.roundaboutExit)
        if (TachoFremdNavi.eingeschaltet()) TachoFremdNavi.setze(details) else TachoFremdNavi.loesche()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn?.key != null && sbn.key == activeKey) {
            activeKey = null
            OemNavigationClient.stop()
            TachoFremdNavi.loesche()
        }
    }

    override fun onListenerDisconnected() {
        activeKey = null
        OemNavigationClient.stop()
        TachoFremdNavi.loesche()
    }
}
