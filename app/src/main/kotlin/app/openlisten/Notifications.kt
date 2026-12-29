package app.openlisten

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

object Notifications {
    private const val CHANNEL = "recording"
    private const val FINISHED_ID = 2

    fun areAllowed(context: Context) = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED

    fun ongoing(context: Context, active: List<ActiveRecording>): Notification {
        val stopAll = PendingIntent.getService(
            context, 0, RecordingService.stopAllIntent(context), PendingIntent.FLAG_IMMUTABLE,
        )
        val (waiting, recording) = active.partition { it.isWaiting }
        val title = listOfNotNull(
            recording.size.takeIf { it > 0 || waiting.isEmpty() }?.let { "Recording ${streams(it)}" },
            waiting.size.takeIf { it > 0 }?.let { "Waiting for ${streams(it)} to start" },
        ).joinToString(" · ")
        return builder(context)
            .setContentTitle(title)
            .setContentText((recording + waiting).joinToString(", ") { it.name })
            .setOngoing(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, if (active.size == 1) "Stop" else "Stop all", stopAll)
            .build()
    }

    private fun streams(count: Int) = if (count == 1) "1 stream" else "$count streams"

    /** Says what happened to a recording by itself, since the app may not be on screen. */
    @SuppressLint("MissingPermission") // areAllowed checks it
    fun finished(context: Context, alias: String, title: String, message: String) {
        if (!areAllowed(context)) return
        val notification = builder(context)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(context).notify(alias, FINISHED_ID, notification)
    }

    private fun builder(context: Context): NotificationCompat.Builder {
        NotificationManagerCompat.from(context).createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName("Recording")
                .build(),
        )
        val openApp = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_recording)
            .setContentIntent(openApp)
    }
}
