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
        val n = sbn.notification
        // Only forward real, new alerts. Skip the kinds that update constantly or
        // aren't a message, so the watch isn't spammed:
        //  - ongoing/foreground (music, a download in progress, our own service bar)
        //  - anything with a progress bar (downloads, uploads, syncs)
        //  - group-summary rows (the "3 new messages" umbrella over real ones)
        if (n.flags and Notification.FLAG_ONGOING_EVENT != 0) return
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val extras = n.extras
        if (extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0) != 0 ||
            extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false)) return

        // Remember who posts, so the picker can list recent apps first.
        NotificationPrefs.noteRecent(this, pkg)

        if (!NotificationPrefs.shouldForward(this, pkg)) return

        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty().take(200)
        if (title.isBlank() && text.isBlank()) return

        // Heading = app, plus the title when it adds something (e.g. "WhatsApp · Mom").
        val app = appLabel(pkg)
        val heading = listOfNotNull(
            app.takeIf { it.isNotBlank() },
            title.takeIf { it.isNotBlank() && it != app },
        ).joinToString(" · ").ifBlank { app }

        // The watch shows a built-in icon per app-type; pick the closest known
        // one (falls back to "Other APP" for an app the watch doesn't have).
        val type = WatchAppTypes.typeFor(pkg)
        ConnectionService.forwardNotification(this, heading, text, type)
    }

    private fun appLabel(pkg: String): String = runCatching {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)
}
