package dev.iwut.fortress.widget

import android.content.Context
import dev.iwut.fortress.data.CourseEntity
import dev.iwut.fortress.data.EncryptedDatabase
import dev.iwut.fortress.notification.CampusTime
import dev.iwut.fortress.security.StrongBoxVault
import java.time.DayOfWeek
import java.time.Instant

data class WidgetCourseSlot(
    val name: String,
    val room: String,
    val startTime: String,
    val endTime: String,
    val isToday: Boolean,
)

data class WidgetSnapshot(
    val week: Int?,
    val dateLabel: String,
    val dayOfWeekLabel: String,
    val slots: List<WidgetCourseSlot>,
    val todayRemainingCount: Int,
    val tomorrowCount: Int,
    val privacyMasked: Boolean,
    val hasScheduleData: Boolean,
    val nextRefreshEpochMs: Long,
)

/**
 * Pure UTC+8 (`Asia/Shanghai`) widget snapshot selector and privacy-masking guard.
 */
object ScheduleWidgetData {
    fun selectWidgetSnapshot(
        courses: List<CourseEntity>,
        termStart: String,
        nowMs: Long,
        privacyMasked: Boolean,
    ): WidgetSnapshot {
        val nowZdt = Instant.ofEpochMilli(nowMs).atZone(CampusTime.SHANGHAI_ZONE)
        val todayDate = nowZdt.toLocalDate()
        val tomorrowDate = todayDate.plusDays(1)
        val dateLabel = "${todayDate.monthValue}月${todayDate.dayOfMonth}日"
        val dayOfWeekLabel = chineseDayOfWeek(todayDate.dayOfWeek)
        val startDate = CampusTime.parseLocalDateStrict(termStart)
        val fallbackRefresh = CampusTime.nextShanghaiMidnightMs(nowMs)

        if (startDate == null || courses.isEmpty()) {
            return WidgetSnapshot(
                week = null,
                dateLabel = dateLabel,
                dayOfWeekLabel = dayOfWeekLabel,
                slots = emptyList(),
                todayRemainingCount = 0,
                tomorrowCount = 0,
                privacyMasked = privacyMasked,
                hasScheduleData = false,
                nextRefreshEpochMs = fallbackRefresh,
            )
        }

        val todayWeek = CampusTime.weekForDate(startDate, todayDate)
        val todayDay = CampusTime.dayOfTermWeek(startDate, todayDate)
        val tomorrowWeek = CampusTime.weekForDate(startDate, tomorrowDate)
        val tomorrowDay = CampusTime.dayOfTermWeek(startDate, tomorrowDate)

        data class TimedCourse(val slot: WidgetCourseSlot, val startMs: Long, val endMs: Long, val sectionStart: Int)

        val upcomingToday = if (todayWeek in 1..CampusTime.MAX_WEEK) {
            courses.mapNotNull { course ->
                if (todayWeek !in course.weekStart..course.weekEnd || course.dayOfWeek != todayDay) {
                    return@mapNotNull null
                }
                val (startStr, endStr) = CampusTime.resolveCourseTimes(course) ?: return@mapNotNull null
                val startMs = CampusTime.termClassTimeMs(termStart, todayWeek, todayDay, startStr)
                    ?: return@mapNotNull null
                val endMs = CampusTime.termClassTimeMs(termStart, todayWeek, todayDay, endStr)
                    ?: return@mapNotNull null
                if (endMs <= nowMs) return@mapNotNull null
                TimedCourse(
                    slot = WidgetCourseSlot(
                        name = course.name,
                        room = course.room,
                        startTime = startStr,
                        endTime = endStr,
                        isToday = true,
                    ),
                    startMs = startMs,
                    endMs = endMs,
                    sectionStart = course.sectionStart,
                )
            }.sortedWith(compareBy<TimedCourse> { it.startMs }.thenBy { it.sectionStart })
        } else {
            emptyList()
        }

        val tomorrowCourses = if (tomorrowWeek in 1..CampusTime.MAX_WEEK) {
            courses.mapNotNull { course ->
                if (tomorrowWeek !in course.weekStart..course.weekEnd || course.dayOfWeek != tomorrowDay) {
                    return@mapNotNull null
                }
                val (startStr, endStr) = CampusTime.resolveCourseTimes(course) ?: return@mapNotNull null
                val startMs = CampusTime.termClassTimeMs(termStart, tomorrowWeek, tomorrowDay, startStr)
                    ?: return@mapNotNull null
                val endMs = CampusTime.termClassTimeMs(termStart, tomorrowWeek, tomorrowDay, endStr)
                    ?: return@mapNotNull null
                TimedCourse(
                    slot = WidgetCourseSlot(
                        name = course.name,
                        room = course.room,
                        startTime = startStr,
                        endTime = endStr,
                        isToday = false,
                    ),
                    startMs = startMs,
                    endMs = endMs,
                    sectionStart = course.sectionStart,
                )
            }.sortedWith(compareBy<TimedCourse> { it.startMs }.thenBy { it.sectionStart })
        } else {
            emptyList()
        }

        val nextRefreshEpochMs = upcomingToday.minOfOrNull { it.endMs } ?: fallbackRefresh
        val exposedSlots = if (privacyMasked) {
            emptyList()
        } else {
            (upcomingToday.map { it.slot } + tomorrowCourses.map { it.slot }).take(2)
        }

        return WidgetSnapshot(
            week = todayWeek.takeIf { it in 1..CampusTime.MAX_WEEK },
            dateLabel = dateLabel,
            dayOfWeekLabel = dayOfWeekLabel,
            slots = exposedSlots,
            todayRemainingCount = upcomingToday.size,
            tomorrowCount = tomorrowCourses.size,
            privacyMasked = privacyMasked,
            hasScheduleData = true,
            nextRefreshEpochMs = nextRefreshEpochMs,
        )
    }

    /**
     * Loads widget data safely off the main thread.
     * Never creates an empty SQLCipher DB if none exists (e.g., before onboarding or after panic wipe).
     */
    suspend fun loadSnapshot(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
    ): WidgetSnapshot {
        val appContext = context.applicationContext
        val dbFile = appContext.getDatabasePath(EncryptedDatabase.DATABASE_NAME)
        if (!dbFile.exists()) {
            return selectWidgetSnapshot(
                courses = emptyList(),
                termStart = "",
                nowMs = nowMs,
                privacyMasked = false,
            )
        }
        return runCatching {
            val vault = StrongBoxVault(appContext)
            val db = EncryptedDatabase.getInstance(appContext, vault)
            val dao = db.campusDao()
            val settings = dao.getSettings()
            val privacyMasked = (settings?.widgetPrivacyMask == true) || vault.isBiometricLockEnabled()
            val termStart = dao.getProfile()?.termStartDate.orEmpty()
            val courses = dao.getAllCourses()
            selectWidgetSnapshot(
                courses = courses,
                termStart = termStart,
                nowMs = nowMs,
                privacyMasked = privacyMasked,
            )
        }.getOrElse {
            selectWidgetSnapshot(
                courses = emptyList(),
                termStart = "",
                nowMs = nowMs,
                privacyMasked = true,
            )
        }
    }

    fun formatMaskedMessage(snapshot: WidgetSnapshot): String = when {
        snapshot.todayRemainingCount > 0 -> "今日余 ${snapshot.todayRemainingCount} 节课 · 解锁查看"
        snapshot.tomorrowCount > 0 -> "明日 ${snapshot.tomorrowCount} 节课 · 解锁查看"
        else -> "今日无课 · 解锁查看"
    }

    private fun chineseDayOfWeek(day: DayOfWeek): String = when (day) {
        DayOfWeek.MONDAY -> "周一"
        DayOfWeek.TUESDAY -> "周二"
        DayOfWeek.WEDNESDAY -> "周三"
        DayOfWeek.THURSDAY -> "周四"
        DayOfWeek.FRIDAY -> "周五"
        DayOfWeek.SATURDAY -> "周六"
        DayOfWeek.SUNDAY -> "周日"
    }
}
