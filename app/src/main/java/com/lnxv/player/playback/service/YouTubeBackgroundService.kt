package com.lnxv.player.playback.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.lnxv.player.MainActivity

/**
 * Keeps the process alive (and the CPU awake) while YouTube plays through the web page with the app in the
 * background. Media3's own service only knows about ExoPlayer, not about the page's `<video>`.
 */
class YouTubeBackgroundService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Every start request must be answered with startForeground(), even one that only asks us to stop; skipping
        // it (e.g. stopService() racing a just-issued start) makes Android kill the app with
        // ForegroundServiceDidNotStartInTimeException.
        goForeground()
        if (intent?.action == ACTION_STOP || !wanted) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        if (wakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LNXV:youtube-background").apply {
                setReferenceCounted(false)
                acquire(6 * 60 * 60 * 1000L)
            }
        }
        return START_NOT_STICKY
    }

    private fun goForeground() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "YouTube background playback", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("LNXV")
            .setContentText("Playing YouTube in the background")
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(ID, notification)
        }
    }

    override fun onDestroy() {
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        wakeLock = null
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "lnxv_youtube_background"
        private const val ID = 4417
        private const val ACTION_STOP = "com.lnxv.player.YOUTUBE_BG_STOP"

        @Volatile
        private var wanted = false

        @Volatile
        private var started = false

        fun start(ctx: Context) {
            wanted = true
            started = true
            runCatching { ContextCompat.startForegroundService(ctx, Intent(ctx, YouTubeBackgroundService::class.java)) }
        }

        /** Asks the service to stop itself (never stopService(): that can race a start and crash the app). */
        fun stop(ctx: Context) {
            wanted = false
            if (!started) return
            started = false
            runCatching {
                ContextCompat.startForegroundService(
                    ctx, Intent(ctx, YouTubeBackgroundService::class.java).setAction(ACTION_STOP)
                )
            }
        }
    }
}
