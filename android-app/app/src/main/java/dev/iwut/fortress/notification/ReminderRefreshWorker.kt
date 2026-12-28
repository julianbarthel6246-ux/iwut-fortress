package dev.iwut.fortress.notification

import android.content.Context
import androidx.glance.appwidget.updateAll
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.iwut.fortress.FortressApp
import dev.iwut.fortress.data.AppSettingsEntity
import dev.iwut.fortress.data.EncryptedDatabase
import dev.iwut.fortress.dnd.CourseDndScheduler
import dev.iwut.fortress.security.StrongBoxVault
import dev.iwut.fortress.util.runCatchingCancellable
import dev.iwut.fortress.widget.ScheduleMediumWidget
import dev.iwut.fortress.widget.ScheduleSmallWidget
import dev.iwut.fortress.widget.WidgetAlarmReceiver
import java.util.concurrent.TimeUnit

/**
 * Strictly LOCAL periodic refresh worker (every 6 hours).
 * Invariant: NEVER makes network calls and NEVER reads CAS/Lab credentials.
 */
class ReminderRefreshWorker(
    appContext: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val dbFile = applicationContext.getDatabasePath(EncryptedDatabase.DATABASE_NAME)
        if (!dbFile.exists()) {
            // Avoid creating an empty SQLCipher DB before onboarding or right after panic wipe.
            return Result.success()
        }

        return runCatchingCancellable {
            val vault = (applicationContext as? FortressApp)?.vault
                ?: StrongBoxVault(applicationContext)
            val db = EncryptedDatabase.getInstance(applicationContext, vault)
            val dao = db.campusDao()
            val courses = dao.getAllCourses()
            val exams = dao.getAllExams()
            val termStart = dao.getProfile()?.termStartDate.orEmpty()
            val settings = dao.getSettings() ?: AppSettingsEntity()
            val nowMs = System.currentTimeMillis()

            ReminderScheduler.rescheduleAll(
                context = applicationContext,
                courses = courses,
                exams = exams,
                settings = settings,
                termStart = termStart,
                nowMs = nowMs,
            )

            val dndIntervals = CampusTime.buildCourseDndIntervals(
                courses = courses,
                termStart = termStart,
                nowMs = nowMs,
                daysAhead = 14,
            )
            CourseDndScheduler.sync(
                context = applicationContext,
                enabled = settings.courseDndEnabled,
                intervals = dndIntervals,
            )

            ScheduleSmallWidget().updateAll(applicationContext)
            ScheduleMediumWidget().updateAll(applicationContext)
            WidgetAlarmReceiver.scheduleNextAlarm(applicationContext, courses, termStart, nowMs)
            Result.success()
        }.getOrElse {
            Result.retry()
        }
    }

    companion object {
        const val UNIQUE_PERIODIC_WORK = "fortress_reminder_refresh_periodic"
        const val UNIQUE_IMMEDIATE_WORK = "fortress_reminder_refresh_immediate"

        fun schedulePeriodic(context: Context) {
            val request = PeriodicWorkRequestBuilder<ReminderRefreshWorker>(6, TimeUnit.HOURS)
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                UNIQUE_PERIODIC_WORK,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }

        fun enqueueImmediate(context: Context) {
            val request = OneTimeWorkRequestBuilder<ReminderRefreshWorker>().build()
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                UNIQUE_IMMEDIATE_WORK,
                ExistingWorkPolicy.REPLACE,
                request,
            )
        }

        fun cancel(context: Context) {
            val wm = WorkManager.getInstance(context.applicationContext)
            wm.cancelUniqueWork(UNIQUE_PERIODIC_WORK)
            wm.cancelUniqueWork(UNIQUE_IMMEDIATE_WORK)
        }
    }
}
