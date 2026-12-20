package dev.noctan.chronix

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Forwards the phone's notifications to the watch.
 *
 * Android only binds this service after the user grants notification access in
 * system settings, and even then it forwards nothing unless the user has switched
 * forwarding on and picked the posting app (see [NotificationPrefs]). It reads the
 * notification's title and text and hands them to [ConnectionService], which sends
 * them over the watch's notification channel.
 */
class ChronixNotificationListener : NotificationListenerService() {

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val pkg = sbn.packageName ?: return
        if (pkg == packageName) return                                   // never forward our own
        if (!NotificationPrefs.shouldForward(this, pkg)) return
        // Skip ongoing/foreground notifications (music, downloads, our own service bar).
        if (sbn.notification.flags and Notification.FLAG_ONGOING_EVENT != 0) return

        val extras = sbn.notification.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty().take(200)
        if (title.isBlank() && text.isBlank()) return

        ConnectionService.forwardNotification(this, appLabel(pkg), title, text)
    }

    private fun appLabel(pkg: String): String = runCatching {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)
}
