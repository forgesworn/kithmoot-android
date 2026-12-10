package dev.forgesworn.kithmoot.notifications

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import dev.forgesworn.kithmoot.R
import dev.forgesworn.kithmoot.telecom.CallTelecom
import dev.forgesworn.kithmoot.telecom.EndReason
import dev.forgesworn.kithmoot.ui.incoming.IncomingCallActivity
import dev.forgesworn.kithmoot.ui.room.callerLabel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Posts, and stops, the incoming-call notification: `CallStyle` on the
 * channel this declares, a full-screen intent to [IncomingCallActivity]
 * where Android 14's `canUseFullScreenIntent()` allows it, and Answer /
 * Decline actions routed through [IncomingCallActionReceiver].
 *
 * The one thing this never does on its own is decide *whether* to ring -
 * that is [IncomingCallTracker] plus [CallRingSettings], both upstream of
 * every call here. [CallTelecom] sits in between: with a self-managed
 * Telecom call it posts this notification from `onShowIncomingCallUi`,
 * without one it posts it straight away.
 */
object IncomingCallRinger {
    const val CHANNEL_ID = "incoming_call_v1"
    private const val NOTIFICATION_ID = 4603
    private const val RING_TIMEOUT_MS = 45_000L

    const val EXTRA_ROOM_ID = "kithmoot.call_room_id"
    const val EXTRA_ROOM_NAME = "kithmoot.call_room_name"
    const val EXTRA_CALL_ID = "kithmoot.call_id"
    const val EXTRA_CALLER = "kithmoot.call_caller"

    data class ActiveCall(val roomId: String, val roomName: String, val callId: String, val caller: String)

    private val mutableActive = MutableStateFlow<ActiveCall?>(null)
    /** The call currently ringing or shown on [IncomingCallActivity], if any.
     *  The activity finishes itself once this no longer names its call. */
    val active: StateFlow<ActiveCall?> = mutableActive.asStateFlow()

    private val handler = Handler(Looper.getMainLooper())
    private val timeouts = mutableMapOf<String, Runnable>()

    private data class DeclineAction(val callId: String, val until: Long, val send: () -> Unit)
    private val declines = java.util.concurrent.ConcurrentHashMap<String, DeclineAction>()

    internal fun onDecline(roomId: String, callId: String, until: Long, send: () -> Unit) {
        declines[roomId] = DeclineAction(callId, until, send)
    }

    internal fun decline(roomId: String, callId: String) {
        val action = declines[roomId]?.takeIf { it.callId == callId } ?: return
        if (declines.remove(roomId, action) && System.currentTimeMillis() < action.until) action.send()
    }

    fun channel(context: Context) {
        val channel = NotificationChannel(CHANNEL_ID, "Incoming calls", NotificationManager.IMPORTANCE_HIGH)
        channel.description = "A call starting in a room you have open on this device."
        channel.enableVibration(true)
        channel.setSound(
            Settings.System.DEFAULT_RINGTONE_URI,
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
        )
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    /** Posts the incoming-call notification. `quiet` skips the ringtone,
     *  vibration and full-screen intent but still shows Answer / Decline.
     *  `until` (epoch milliseconds) is when the call's minute to ring runs
     *  out; null rings for [RING_TIMEOUT_MS]. */
    fun ring(context: Context, roomId: String, roomName: String, callId: String, caller: String, quiet: Boolean, until: Long? = null) {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return
        channel(context)
        mutableActive.value = ActiveCall(roomId, roomName, callId, caller)

        val fullScreen = Intent(context, IncomingCallActivity::class.java)
            .putExtra(EXTRA_ROOM_ID, roomId).putExtra(EXTRA_ROOM_NAME, roomName)
            .putExtra(EXTRA_CALL_ID, callId).putExtra(EXTRA_CALLER, caller)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val fullScreenPending = PendingIntent.getActivity(
            context, roomId.hashCode(), fullScreen,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val answerPending = PendingIntent.getActivity(
            context, roomId.hashCode() xor 1,
            IncomingCallActionReceiver.answerIntent(context, roomId, roomName, callId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val declinePending = PendingIntent.getBroadcast(
            context, roomId.hashCode() xor 2,
            actionIntent(context, IncomingCallActionReceiver.ACTION_DECLINE, roomId, roomName, callId, caller),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val callerName = callerLabel(caller)
        val style = NotificationCompat.CallStyle.forIncomingCall(
            Person.Builder().setName(callerName).build(), declinePending, answerPending,
        )
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_chat_notice)
            .setContentTitle(callerName)
            .setContentText("Calling in ${roomName.ifBlank { "KithMoot" }.take(120)}")
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOngoing(true)
            .setAutoCancel(false)
            .setContentIntent(fullScreenPending)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setSilent(quiet)

        // Android 14 requires the check before a full-screen intent will
        // actually launch over the lock screen. When it is not permitted the
        // notification still posts, heads-up, with its Answer and Decline
        // actions - just without taking the screen. The person is asked once
        // (KithMootApp) and can grant it from Notifications & sound.
        //
        // `CallStyle` is only accepted with a full-screen intent (or from a
        // foreground service's own notification): posted without one, Android
        // throws, and that crashed KithMoot on every ring for a person who had
        // not allowed full-screen calls. Without it, the same Answer and
        // Decline go on a plain call notification instead.
        val takesScreen = canRingFullScreen(context) && !quiet
        if (takesScreen) builder.setStyle(style).setFullScreenIntent(fullScreenPending, true)
        else builder.addAction(0, "Decline", declinePending).addAction(0, "Answer", answerPending)
        // A loud ring that could not take the screen is what makes asking
        // again worth it (at most weekly; see BackgroundRingSettings).
        if (!quiet && !takesScreen) runCatching { dev.forgesworn.kithmoot.service.BackgroundRingSettings(context).noteRangWithoutScreen() }

        val notification = builder.build()
        // Ring until answered, declined or timed out, like a phone call: a
        // channel sound otherwise plays the ringtone once and stops.
        if (!quiet) notification.flags = notification.flags or Notification.FLAG_INSISTENT

        // A ring is never worth crashing over: anything Android refuses here
        // leaves the call unrung, and the room still shows it.
        try {
            NotificationManagerCompat.from(context).notify(roomId, NOTIFICATION_ID, notification)
        } catch (_: Exception) {
            mutableActive.value = null
            return
        }
        scheduleTimeout(context, roomId, callId, until)
    }

    /** Stops ringing for whatever call this room is currently showing, if any,
     *  and ends a Telecom call still ringing for it as missed. */
    fun stop(context: Context, roomId: String) = stop(context, roomId, EndReason.MISSED)

    /** [stop], telling Telecom why: [EndReason.ANSWERED_ELSEWHERE] when one
     *  of this person's other devices picked the call up. */
    internal fun stop(context: Context, roomId: String, reason: EndReason) {
        // On the main thread, where CallTelecom posts every ring: a stop from
        // a background thread must not overtake the ring it is stopping.
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { stop(context, roomId, reason) }
            return
        }
        declines.remove(roomId)
        CallTelecom.ringStopped(roomId, reason)
        cancelTimeout(roomId)
        NotificationManagerCompat.from(context).cancel(roomId, NOTIFICATION_ID)
        if (mutableActive.value?.roomId == roomId) mutableActive.value = null
    }

    private fun scheduleTimeout(context: Context, roomId: String, callId: String, until: Long?) {
        cancelTimeout(roomId)
        val runnable = Runnable {
            if (mutableActive.value?.roomId == roomId && mutableActive.value?.callId == callId) stop(context, roomId)
        }
        timeouts[roomId] = runnable
        handler.postDelayed(runnable, until?.let { maxOf(0L, it - System.currentTimeMillis()) } ?: RING_TIMEOUT_MS)
    }

    private fun cancelTimeout(roomId: String) {
        timeouts.remove(roomId)?.let { handler.removeCallbacks(it) }
    }

    private fun actionIntent(context: Context, action: String, roomId: String, roomName: String, callId: String, caller: String) =
        Intent(context, IncomingCallActionReceiver::class.java).setAction(action)
            .putExtra(EXTRA_ROOM_ID, roomId).putExtra(EXTRA_ROOM_NAME, roomName)
            .putExtra(EXTRA_CALL_ID, callId).putExtra(EXTRA_CALLER, caller)
}
