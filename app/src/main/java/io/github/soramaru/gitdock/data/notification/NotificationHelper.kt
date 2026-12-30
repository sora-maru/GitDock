package io.github.soramaru.gitdock.data.notification

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import io.github.soramaru.gitdock.MainActivity

object NotificationHelper {
    const val OPEN_FILTER = "extra_open_filter"
    const val OPEN_TAB = "extra_open_tab"
    private const val DOWNLOADS = "downloads"
    private const val UPDATES = "updates"

    private fun manager(context: Context) = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun createChannels(context: Context) {
        manager(context).createNotificationChannels(listOf(
            NotificationChannel(DOWNLOADS, "下载进度", NotificationManager.IMPORTANCE_LOW).apply {
                setSound(null, null)
                enableVibration(false)
            },
            NotificationChannel(UPDATES, "应用更新与下载完成", NotificationManager.IMPORTANCE_DEFAULT),
        ))
    }

    fun canPostNotifications(context: Context): Boolean = runCatching {
        (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED) && manager(context).areNotificationsEnabled()
    }.getOrDefault(false)

    private fun open(context: Context, downloads: Boolean): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (downloads) intent.putExtra(OPEN_TAB, DOWNLOADS) else intent.putExtra(OPEN_FILTER, "UPDATE")
        return PendingIntent.getActivity(context, if (downloads) 1 else 2, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    fun progress(context: Context): NotificationCompat.Builder {
        createChannels(context)
        return NotificationCompat.Builder(context, DOWNLOADS)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentIntent(open(context, true)).setOngoing(true).setOnlyAlertOnce(true).setSilent(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
    }

    @SuppressLint("MissingPermission")
    fun post(context: Context, id: Int, notification: Notification, tag: String? = null): Boolean = runCatching {
        if (!canPostNotifications(context)) return false
        val manager = manager(context)
        if (manager.getNotificationChannel(notification.channelId)?.importance == NotificationManager.IMPORTANCE_NONE) return false
        manager.notify(tag, id, notification)
        true
    }.getOrDefault(false)

    fun completed(context: Context, id: String, filename: String) = runCatching {
        createChannels(context)
        post(context, 2, NotificationCompat.Builder(context, UPDATES)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("下载完成，点击安装").setContentText(filename)
            .setContentIntent(open(context, true)).setAutoCancel(true).build(), id)
    }.getOrDefault(false)

    fun updates(context: Context, names: List<String>): Boolean = runCatching {
        createChannels(context)
        val summary = names.joinToString("、", limit = 8, truncated = "…")
        post(context, 3, NotificationCompat.Builder(context, UPDATES)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("发现 ${names.size} 个应用有新版本").setContentText(summary)
            .setStyle(NotificationCompat.BigTextStyle().bigText(summary))
            .setContentIntent(open(context, false)).setAutoCancel(true).build())
    }.getOrDefault(false)
}
