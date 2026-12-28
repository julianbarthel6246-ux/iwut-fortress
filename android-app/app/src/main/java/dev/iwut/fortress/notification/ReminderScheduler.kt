package dev.iwut.fortress.notification

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import dev.iwut.fortress.data.AcademicNotificationEntity
import dev.iwut.fortress.data.AppSettingsEntity
import dev.iwut.fortress.data.CourseEntity
import dev.iwut.fortress.data.ExamEntity
import java.time.Instant

object ReminderScheduler {
    const val CHANNEL_COURSE = "course_reminder"
    const val CHANNEL_EXAM = "exam_reminder"
    const val CHANNEL_ACADEMIC_CHANGES = "academic_changes"

    private const val PREFS_NAME = "iwut_fortress_reminders"
    private const val KEY_IDS = "scheduled_ids"
    private const val SCHEDULE_DAYS_AHEAD = 14

    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val channels = listOf(
            NotificationChannel(CHANNEL_COURSE, "课程提醒", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "课前倒计时通知"
            },
            NotificationChannel(CHANNEL_EXAM, "考试提醒", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "考前一天晚 22:00 与考前 1 小时提醒"
            },
            NotificationChannel(
                CHANNEL_ACADEMIC_CHANGES,
                "教务变动",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = "课表变更与调课通知"
            },
        )
        manager.createNotificationChannels(channels)
    }

    @Synchronized
    fun rescheduleAll(
        context: Context,
        courses: List<CourseEntity>,
        exams: List<ExamEntity>,
        settings: AppSettingsEntity,
        termStart: String,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val appContext = context.applicationContext
        ensureChannels(appContext)
        cancelScheduledAlarms(appContext)

        val scheduledIds = mutableSetOf<Int>()
        if (settings.courseReminderEnabled && termStart.isNotBlank() && courses.isNotEmpty()) {
            scheduleCourseReminders(
                context = appContext,
                courses = courses,
                termStart = termStart,
                reminderMinutes = settings.reminderMinutes.coerceAtLeast(1),
                nowMs = nowMs,
                scheduledIds = scheduledIds,
            )
        }
        if (settings.examReminderEnabled && exams.isNotEmpty()) {
            scheduleExamReminders(
                context = appContext,
                exams = exams,
                nowMs = nowMs,
                scheduledIds = scheduledIds,
            )
        }
    }

    fun showAcademicChanges(context: Context, notices: List<AcademicNotificationEntity>) {
        if (notices.isEmpty()) return
        val appContext = context.applicationContext
        ensureChannels(appContext)
        for (notice in notices) {
            val id = stableId("academic|${notice.id}")
            postPlainNotification(
                context = appContext,
                id = id,
                channelId = CHANNEL_ACADEMIC_CHANGES,
                title = notice.courseName.ifBlank { "课表变动" },
                body = notice.summary,
            )
        }
    }

    @Synchronized
    fun cancelAll(context: Context) {
        val appContext = context.applicationContext
        val manager = appContext.getSystemService(NotificationManager::class.java)
        manager?.cancelAll()
        cancelScheduledAlarms(appContext)
    }

    @Synchronized
    internal fun removeTrackedId(context: Context, id: Int) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val updated = (prefs.getStringSet(KEY_IDS, emptySet()) ?: emptySet()).toMutableSet()
        if (updated.remove(id.toString())) {
            prefs.edit().putStringSet(KEY_IDS, updated).commit()
        }
    }

    private fun scheduleCourseReminders(
        context: Context,
        courses: List<CourseEntity>,
        termStart: String,
        reminderMinutes: Int,
        nowMs: Long,
        scheduledIds: MutableSet<Int>,
    ) {
        val startDate = CampusTime.parseLocalDateStrict(termStart) ?: return
        val today = Instant.ofEpochMilli(nowMs).atZone(CampusTime.SHANGHAI_ZONE).toLocalDate()
        val windowEndMs = nowMs + SCHEDULE_DAYS_AHEAD * CampusTime.DAY_MS
        val leadMs = reminderMinutes * 60_000L

        for (dayOffset in 0 until SCHEDULE_DAYS_AHEAD) {
            val date = today.plusDays(dayOffset.toLong())
            val week = CampusTime.weekForDate(startDate, date)
            if (week !in 1..CampusTime.MAX_WEEK) continue
            val dayOfWeek = CampusTime.dayOfTermWeek(startDate, date)

            for (course in courses) {
                if (week !in course.weekStart..course.weekEnd || course.dayOfWeek != dayOfWeek) continue
                val (startStr, _) = CampusTime.resolveCourseTimes(course) ?: continue
                val classStartMs = CampusTime.termClassTimeMs(termStart, week, dayOfWeek, startStr)
                    ?: continue
                if (classStartMs <= nowMs || classStartMs > windowEndMs) continue

                val triggerAtMs = classStartMs - leadMs
                val id = reserveId(
                    stableId(
                        listOf(
                            termStart,
                            week,
                            course.dayOfWeek,
                            course.sectionStart,
                            course.sectionEnd,
                            classStartMs,
                            course.name,
                            course.room,
                            course.teacher,
                        ).joinToString("|"),
                    ),
                    scheduledIds,
                )
                val body = listOfNotNull(
                    course.room.takeIf { it.isNotBlank() },
                    startStr,
                ).joinToString(" · ")

                if (triggerAtMs <= nowMs) {
                    postCountdown(
                        context = context,
                        id = id,
                        channelId = CHANNEL_COURSE,
                        title = course.name,
                        body = body,
                        targetTimeMs = classStartMs,
                        ongoing = true,
                        autoDismiss = true,
                    )
                } else {
                    scheduleCountdownAlarm(
                        context = context,
                        id = id,
                        channelId = CHANNEL_COURSE,
                        title = course.name,
                        body = body,
                        triggerAtMs = triggerAtMs,
                        targetTimeMs = classStartMs,
                    )
                }
            }
        }
    }

    private fun scheduleExamReminders(
        context: Context,
        exams: List<ExamEntity>,
        nowMs: Long,
        scheduledIds: MutableSet<Int>,
    ) {
        for (item in CampusTime.buildExamReminders(exams, nowMs)) {
            val id = reserveId(stableId(item.key), scheduledIds)
            val intent = Intent(context, CountdownReceiver::class.java).apply {
                action = CountdownReceiver.ACTION_SHOW_COUNTDOWN
                putExtra(CountdownReceiver.EXTRA_ID, id)
                putExtra(CountdownReceiver.EXTRA_CHANNEL_ID, CHANNEL_EXAM)
                putExtra(CountdownReceiver.EXTRA_TITLE, item.title)
                putExtra(CountdownReceiver.EXTRA_BODY, item.body)
                putExtra(CountdownReceiver.EXTRA_PLAIN, true)
            }
            scheduleBroadcastAlarm(context, id, item.triggerAtMs, intent)
        }
    }

    private fun scheduleCountdownAlarm(
        context: Context,
        id: Int,
        channelId: String,
        title: String,
        body: String,
        triggerAtMs: Long,
        targetTimeMs: Long,
    ) {
        val intent = Intent(context, CountdownReceiver::class.java).apply {
            action = CountdownReceiver.ACTION_SHOW_COUNTDOWN
            putExtra(CountdownReceiver.EXTRA_ID, id)
            putExtra(CountdownReceiver.EXTRA_CHANNEL_ID, channelId)
            putExtra(CountdownReceiver.EXTRA_TITLE, title)
            putExtra(CountdownReceiver.EXTRA_BODY, body)
            putExtra(CountdownReceiver.EXTRA_TRIGGER_MS, triggerAtMs)
            putExtra(CountdownReceiver.EXTRA_TARGET_MS, targetTimeMs)
            putExtra(CountdownReceiver.EXTRA_ONGOING, true)
            putExtra(CountdownReceiver.EXTRA_AUTO_DISMISS, true)
        }
        scheduleBroadcastAlarm(context, id, triggerAtMs, intent)
    }

    private fun scheduleBroadcastAlarm(context: Context, id: Int, triggerAtMs: Long, intent: Intent) {
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return
        val pending = PendingIntent.getBroadcast(
            context,
            id,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        try {
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pending)
        } catch (_: SecurityException) {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pending)
        }
        trackId(context, id)
    }

    private fun cancelScheduledAlarms(context: Context) {
        val alarms = context.getSystemService(AlarmManager::class.java)
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val ids = (prefs.getStringSet(KEY_IDS, emptySet()) ?: emptySet())
            .mapNotNull { it.toIntOrNull() }
        for (id in ids) {
            val showIntent = Intent(context, CountdownReceiver::class.java).apply {
                action = CountdownReceiver.ACTION_SHOW_COUNTDOWN
            }
            PendingIntent.getBroadcast(
                context,
                id,
                showIntent,
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
            )?.let { pi ->
                alarms?.cancel(pi)
                pi.cancel()
            }
            val dismissIntent = Intent(context, CountdownReceiver::class.java).apply {
                action = CountdownReceiver.ACTION_DISMISS
            }
            PendingIntent.getBroadcast(
                context,
                id,
                dismissIntent,
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
            )?.let { pi ->
                alarms?.cancel(pi)
                pi.cancel()
            }
        }
        prefs.edit().remove(KEY_IDS).commit()
    }

    private fun trackId(context: Context, id: Int) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val updated = (prefs.getStringSet(KEY_IDS, emptySet()) ?: emptySet()).toMutableSet()
        updated.add(id.toString())
        prefs.edit().putStringSet(KEY_IDS, updated).commit()
    }

    private fun stableId(input: String): Int {
        var hash = 0x811c9dc5.toInt()
        for (ch in input) {
            hash = hash xor ch.code
            hash *= 0x01000193
        }
        val positive = hash and 0x7fffffff
        return if (positive == 0) 1 else positive
    }

    private fun reserveId(baseId: Int, used: MutableSet<Int>): Int {
        var candidate = baseId
        while (!used.add(candidate)) {
            candidate = (candidate + 1) and 0x7fffffff
            if (candidate == 0) candidate = 1
        }
        return candidate
    }
}
