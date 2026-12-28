package dev.iwut.fortress.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.glance.appwidget.updateAll
import dev.iwut.fortress.data.CourseEntity
import dev.iwut.fortress.util.runCatchingCancellable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Refreshes both Glance widgets at class end boundaries and local UTC+8 midnight (00:00:01).
 */
class WidgetAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_REFRESH_WIDGETS) return
        val appContext = context.applicationContext
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                runCatchingCancellable { updateWidgetsAndSchedule(appContext) }
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_REFRESH_WIDGETS = "dev.iwut.fortress.widget.REFRESH_WIDGETS"
        private const val REQUEST_CODE = 2048

        fun refreshAllAndSchedule(context: Context) {
            val appContext = context.applicationContext
            CoroutineScope(Dispatchers.IO).launch {
                updateWidgetsAndSchedule(appContext)
            }
        }

        suspend fun resetAll(context: Context) {
            val appContext = context.applicationContext
            cancelAlarm(appContext)
            runCatchingCancellable { ScheduleSmallWidget().updateAll(appContext) }
            runCatchingCancellable { ScheduleMediumWidget().updateAll(appContext) }
        }

        suspend fun updateWidgetsAndSchedule(context: Context) {
            val appContext = context.applicationContext
            val snapshot = ScheduleWidgetData.loadSnapshot(appContext)
            runCatchingCancellable { ScheduleSmallWidget().updateAll(appContext) }
            runCatchingCancellable { ScheduleMediumWidget().updateAll(appContext) }
            scheduleAlarmAt(appContext, snapshot.nextRefreshEpochMs)
        }

        fun scheduleNextAlarm(
            context: Context,
            courses: List<CourseEntity>,
            termStart: String,
            nowMs: Long = System.currentTimeMillis(),
        ) {
            val snapshot = ScheduleWidgetData.selectWidgetSnapshot(
                courses = courses,
                termStart = termStart,
                nowMs = nowMs,
                privacyMasked = false,
            )
            scheduleAlarmAt(context.applicationContext, snapshot.nextRefreshEpochMs)
        }

        fun cancelAlarm(context: Context) {
            val appContext = context.applicationContext
            val am = appContext.getSystemService(AlarmManager::class.java) ?: return
            val pi = PendingIntent.getBroadcast(
                appContext,
                REQUEST_CODE,
                Intent(appContext, WidgetAlarmReceiver::class.java).setAction(ACTION_REFRESH_WIDGETS),
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
            )
            pi?.let {
                am.cancel(it)
                it.cancel()
            }
        }

        private fun scheduleAlarmAt(context: Context, triggerAtMs: Long) {
            val am = context.getSystemService(AlarmManager::class.java) ?: return
            val pi = PendingIntent.getBroadcast(
                context,
                REQUEST_CODE,
                Intent(context, WidgetAlarmReceiver::class.java).setAction(ACTION_REFRESH_WIDGETS),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            am.cancel(pi)
            try {
                am.setExact(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
            } catch (_: SecurityException) {
                am.set(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
            }
        }
    }
}
