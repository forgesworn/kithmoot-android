package dev.forgesworn.kithmoot.update

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import dev.forgesworn.kithmoot.R

/**
 * Android ends the process to replace the app and does not reopen it, and a
 * receiver may not start an activity from the background. When an update
 * installed on its own (nobody answered Android's confirmation), this posts one
 * quiet notification: "KithMoot updated. Tap to open." It never starts an
 * activity, and it posts only if notifications are allowed. An update the
 * person pressed Install for, or confirmed in Android's own dialog, leaves no
 * marker and gets nothing.
 */
class UpdatedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        UpdatedNotice.onReplaced(context)
    }
}

object UpdatedNotice {
    const val CHANNEL = "kithmoot.updated"
    private const val ID = 0x4B4D5550

    /**
     * Whether to post: the marker is the version code an automatic install was
     * committed for, and this must be the version now running (an install that
     * did not happen, or an older marker, never posts).
     */
    fun shouldPost(marker: Long?, runningVersionCode: Long, notificationsAllowed: Boolean): Boolean =
        marker != null && marker == runningVersionCode && notificationsAllowed

    internal fun onReplaced(context: Context) {
        val prefs = context.getSharedPreferences(AppUpdates.PREFS_NAME, Context.MODE_PRIVATE)
        val marker = if (prefs.contains(AppUpdates.KEY_AUTO_INSTALL)) prefs.getLong(AppUpdates.KEY_AUTO_INSTALL, -1L) else null
        // Whatever happens next, a marker is used once.
        if (marker != null) prefs.edit().remove(AppUpdates.KEY_AUTO_INSTALL).commit()
        val running = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode }.getOrNull() ?: return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val allowed = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED &&
            manager.areNotificationsEnabled()
        if (!shouldPost(marker, running, allowed)) return
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "App updates", NotificationManager.IMPORTANCE_LOW))
        // The person's tap starts the app; this receiver never does.
        val open = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
            PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val notice = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_chat_notice)
            .setContentTitle("KithMoot updated. Tap to open.")
            .setContentIntent(open)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setTimeoutAfter(24L * 60 * 60 * 1000)
            .build()
        runCatching { manager.notify(ID, notice) }
    }
}
