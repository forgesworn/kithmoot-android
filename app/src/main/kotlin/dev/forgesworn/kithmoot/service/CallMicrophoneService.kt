package dev.forgesworn.kithmoot.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.forgesworn.kithmoot.MainActivity
import dev.forgesworn.kithmoot.R

/** Keeps an explicitly enabled call microphone available while another app is visible. */
internal class CallMicrophoneService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Call microphone", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE)
        val notice = NotificationCompat.Builder(this, CHANNEL)
            .setContentTitle("KithMoot call")
            .setContentText("Tap to return to your call.")
            .setSmallIcon(R.drawable.ic_screen_share)
            .setContentIntent(open)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .build()
        try {
            ServiceCompat.startForeground(this, NOTIFICATION, notice, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            running = true
        } catch (_: SecurityException) {
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "kithmoot.call-microphone"
        private const val NOTIFICATION = 4606

        @Volatile private var running = false

        fun start(context: Context): Boolean = running || runCatching {
            ContextCompat.startForegroundService(context, Intent(context, CallMicrophoneService::class.java))
        }.isSuccess

        fun stop(context: Context) {
            context.stopService(Intent(context, CallMicrophoneService::class.java))
        }
    }
}
