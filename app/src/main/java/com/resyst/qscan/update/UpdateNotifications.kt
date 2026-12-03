package com.resyst.qscan.update

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import com.resyst.qscan.R
import com.resyst.qscan.ui.MainActivity

/** Every notification of the updater. With notifications denied they are dropped; the in-app dialog still works. */
internal object UpdateNotifications {
    private const val CHANNEL_ALERTS = "app_updates"
    private const val CHANNEL_PROGRESS = "app_update_progress"
    const val ID_PROGRESS = 7101
    private const val ID_ALERT = 7102

    fun createChannels(c: Context) {
        val m = c.getSystemService(NotificationManager::class.java)
        m.createNotificationChannel(
            NotificationChannel(CHANNEL_ALERTS, "App updates", NotificationManager.IMPORTANCE_DEFAULT)
        )
        m.createNotificationChannel(
            NotificationChannel(CHANNEL_PROGRESS, "Update download", NotificationManager.IMPORTANCE_LOW)
        )
    }

    /** The ongoing notification of the download service; [percent] < 0 means indeterminate. */
    fun progress(c: Context, percent: Int): Notification {
        createChannels(c)
        val b = NotificationCompat.Builder(c, CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_stat_update)
            .setContentTitle("Downloading PaperTrail update")
            .setContentIntent(openApp(c))
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setProgress(100, percent.coerceAtLeast(0), percent < 0)
        if (percent >= 0) b.setContentText("$percent%")
        return b.build()
    }

    fun updateProgress(c: Context, percent: Int) = post(c, ID_PROGRESS, progress(c, percent))

    fun available(c: Context, m: UpdateManifest) {
        val body = m.notes.lineSequence().firstOrNull { it.isNotBlank() } ?: "Tap to update."
        alert(c, "PaperTrail ${m.versionName} is available", body, openApp(c))
    }

    fun confirmNeeded(c: Context, confirm: Intent) {
        val tap = PendingIntent.getActivity(
            c, 2, confirm, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        alert(c, "Finish updating PaperTrail", "Tap to confirm the installation.", tap)
    }

    fun failed(c: Context, message: String) = alert(c, "PaperTrail update failed", message, openApp(c))

    fun updated(c: Context, versionName: String) =
        alert(c, "Updated to $versionName", "PaperTrail is up to date. Your projects are untouched.", openApp(c))

    fun clearAlert(c: Context) = c.getSystemService(NotificationManager::class.java).cancel(ID_ALERT)

    private fun openApp(c: Context): PendingIntent {
        val i = Intent(c, MainActivity::class.java)
            .setAction(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(c, 0, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun alert(c: Context, title: String, body: String, tap: PendingIntent) {
        createChannels(c)
        post(
            c, ID_ALERT,
            NotificationCompat.Builder(c, CHANNEL_ALERTS)
                .setSmallIcon(R.drawable.ic_stat_update)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setContentIntent(tap)
                .setAutoCancel(true)
                .build()
        )
    }

    private fun post(c: Context, id: Int, n: Notification) {
        try {
            c.getSystemService(NotificationManager::class.java).notify(id, n)
        } catch (e: SecurityException) {
            Log.i(UpdateConfig.TAG, "notification not allowed")
        }
    }
}
