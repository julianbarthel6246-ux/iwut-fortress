package dev.iwut.fortress.notification

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.core.app.NotificationCompat
import dev.iwut.fortress.R

internal fun notificationLaunchIntent(context: Context): PendingIntent? {
    val intent = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return null
    return PendingIntent.getActivity(
        context,
        0,
        intent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
}

class CountdownReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_SHOW_COUNTDOWN -> handleShow(context, intent)
            ACTION_DISMISS -> handleDismiss(context, intent)
        }
    }

    private fun handleShow(context: Context, intent: Intent) {
        val id = intent.getIntExtra(EXTRA_ID, 0)
        val channelId = intent.getStringExtra(EXTRA_CHANNEL_ID) ?: return
        val title = intent.getStringExtra(EXTRA_TITLE) ?: return
        val body = intent.getStringExtra(EXTRA_BODY).orEmpty()
        val plain = intent.getBooleanExtra(EXTRA_PLAIN, false)

        if (plain) {
            postPlainNotification(context, id, channelId, title, body)
            ReminderScheduler.removeTrackedId(context, id)
        } else {
            val targetTimeMs = intent.getLongExtra(EXTRA_TARGET_MS, 0L)
            val triggerAtMs = intent.getLongExtra(EXTRA_TRIGGER_MS, 0L)
            val now = System.currentTimeMillis()
            if (triggerAtMs > 0L && now - triggerAtMs >= 60_000L) {
                Log.w(TAG, "Countdown alarm delayed by ${now - triggerAtMs} ms, expired=${now >= targetTimeMs}")
            }
            val ongoing = intent.getBooleanExtra(EXTRA_ONGOING, true)
            val autoDismiss = intent.getBooleanExtra(EXTRA_AUTO_DISMISS, true)
            val dismissScheduled = postCountdown(
                context,
                id,
                channelId,
                title,
                body,
                targetTimeMs,
                ongoing,
                autoDismiss,
            )
            if (!dismissScheduled) {
                ReminderScheduler.removeTrackedId(context, id)
            }
        }
    }

    private fun handleDismiss(context: Context, intent: Intent) {
        val id = intent.getIntExtra(EXTRA_ID, 0)
        val target = intent.getLongExtra(EXTRA_TARGET_MS, 0L)
        ReminderScheduler.removeTrackedId(context, id)
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val active = manager.activeNotifications.firstOrNull { it.id == id && it.tag == null }
        if (active?.notification?.`when` != target) return
        manager.cancel(id)
    }

    companion object {
        const val ACTION_SHOW_COUNTDOWN = "dev.iwut.fortress.notification.SHOW_COUNTDOWN"
        const val ACTION_DISMISS = "dev.iwut.fortress.notification.DISMISS"

        const val EXTRA_ID = "id"
        const val EXTRA_CHANNEL_ID = "channelId"
        const val EXTRA_TITLE = "title"
        const val EXTRA_BODY = "body"
        const val EXTRA_PLAIN = "plain"
        const val EXTRA_TARGET_MS = "targetTimeMs"
        const val EXTRA_TRIGGER_MS = "triggerAtMs"
        const val EXTRA_ONGOING = "ongoing"
        const val EXTRA_AUTO_DISMISS = "autoDismiss"
        /** Mirrors Android 16 / NotificationCompat `EXTRA_REQUEST_PROMOTED_ONGOING`. */
        internal const val EXTRA_REQUEST_PROMOTED_ONGOING = "android.requestPromotedOngoing"

        private const val TAG = "FortressCountdown"
    }
}

internal fun postPlainNotification(
    context: Context,
    id: Int,
    channelId: String,
    title: String,
    body: String,
) {
    val notification = NotificationCompat.Builder(context, channelId)
        .setContentTitle(title)
        .setContentText(body)
        .setStyle(NotificationCompat.BigTextStyle().bigText(body))
        .setSmallIcon(R.drawable.ic_notification)
        .setCategory(NotificationCompat.CATEGORY_REMINDER)
        .setPriority(NotificationCompat.PRIORITY_HIGH)
        .setContentIntent(notificationLaunchIntent(context))
        .setAutoCancel(true)
        .build()

    val manager = context.getSystemService(NotificationManager::class.java) ?: return
    manager.notify(id, notification)
}

internal fun postCountdown(
    context: Context,
    id: Int,
    channelId: String,
    title: String,
    body: String,
    targetTimeMs: Long,
    ongoing: Boolean,
    autoDismiss: Boolean,
): Boolean {
    val now = System.currentTimeMillis()
    val remaining = targetTimeMs - now
    if (remaining <= 0L) return false

    val notification = if (Build.VERSION.SDK_INT >= 36) {
        Notification.Builder(context, channelId)
            .setContentTitle(title)
            .setContentText(body)
            .setSmallIcon(R.drawable.ic_notification)
            .setWhen(targetTimeMs)
            .setShowWhen(true)
            .setUsesChronometer(true)
            .setChronometerCountDown(true)
            .setOngoing(ongoing)
            .setCategory(Notification.CATEGORY_EVENT)
            .setContentIntent(notificationLaunchIntent(context))
            .setAutoCancel(!ongoing)
            .setOnlyAlertOnce(true)
            .addExtras(Bundle().apply { putBoolean(CountdownReceiver.EXTRA_REQUEST_PROMOTED_ONGOING, true) })
            .setShortCriticalText(body)
            .apply { if (autoDismiss) setTimeoutAfter(remaining) }
            .build()
    } else {
        NotificationCompat.Builder(context, channelId)
            .setContentTitle(title)
            .setContentText(body)
            .setSmallIcon(R.drawable.ic_notification)
            .setWhen(targetTimeMs)
            .setUsesChronometer(true)
            .setChronometerCountDown(true)
            .setOngoing(ongoing)
            .setCategory(NotificationCompat.CATEGORY_EVENT)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(notificationLaunchIntent(context))
            .setAutoCancel(!ongoing)
            .setOnlyAlertOnce(true)
            .apply { if (autoDismiss) setTimeoutAfter(remaining) }
            .build()
    }

    val manager = context.getSystemService(NotificationManager::class.java) ?: return false
    manager.notify(id, notification)
    if (!autoDismiss) return false

    val alarms = context.getSystemService(AlarmManager::class.java) ?: return false
    val dismiss = Intent(context, CountdownReceiver::class.java).apply {
        action = CountdownReceiver.ACTION_DISMISS
        putExtra(CountdownReceiver.EXTRA_ID, id)
        putExtra(CountdownReceiver.EXTRA_TARGET_MS, targetTimeMs)
    }
    val operation = PendingIntent.getBroadcast(
        context,
        id,
        dismiss,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
    try {
        alarms.setExact(AlarmManager.RTC, targetTimeMs, operation)
    } catch (_: SecurityException) {
        alarms.set(AlarmManager.RTC, targetTimeMs, operation)
    }
    return true
}
