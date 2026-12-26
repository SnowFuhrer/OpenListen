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

    fun ongoing(context: Context, names: List<String>): Notification {
        val stopAll = PendingIntent.getService(
            context, 0, RecordingService.stopAllIntent(context), PendingIntent.FLAG_IMMUTABLE,
        )
        return builder(context)
            .setContentTitle(
                if (names.size == 1) "Recording 1 stream" else "Recording ${names.size} streams",
            )
            .setContentText(names.joinToString(", "))
            .setOngoing(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, if (names.size == 1) "Stop" else "Stop all", stopAll)
            .build()
    }

    /** Says why a recording ended by itself, since the app may not be on screen. */
    @SuppressLint("MissingPermission") // areAllowed checks it
    fun finished(context: Context, alias: String, message: String) {
        if (!areAllowed(context)) return
        val notification = builder(context)
            .setContentTitle("Recording finished")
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
