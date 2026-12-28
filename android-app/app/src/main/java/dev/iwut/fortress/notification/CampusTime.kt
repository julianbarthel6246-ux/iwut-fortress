package dev.iwut.fortress.notification

import dev.iwut.fortress.data.CourseEntity
import dev.iwut.fortress.data.ExamEntity
import org.json.JSONArray
import org.json.JSONObject
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

data class SectionTime(
    val section: Int,
    val start: String,
    val end: String,
    val startMin: Int,
    val endMin: Int,
)

data class TimeInterval(
    val start: Long,
    val end: Long,
)

data class ExamReminderItem(
    val key: String,
    val title: String,
    val body: String,
    val triggerAtMs: Long,
)

enum class ExamStatus {
    UPCOMING,
    ONGOING,
    FINISHED,
    UNKNOWN,
}

/**
 * Shared Wuhan University of Technology time engine.
 * Every calculation is pinned strictly to `Asia/Shanghai` (UTC+8) regardless of device timezone.
 */
object CampusTime {
    val SHANGHAI_ZONE: ZoneId = ZoneId.of("Asia/Shanghai")

    const val MAX_WEEK: Int = 25
    const val DAY_MS: Long = 86_400_000L
    const val HOUR_MS: Long = 3_600_000L

    val DAY_LABELS: List<String> = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")

    fun dayLabel(dayOfWeek: Int): String = DAY_LABELS.getOrElse(dayOfWeek - 1) { "周?" }

    /** Exact section schedule matching `rust-core/src/time.rs::SECTION_TIMES`. */
    val SECTION_TIMES: List<SectionTime> = listOf(
        SectionTime(1, "8:00", "8:45", 480, 525),
        SectionTime(2, "8:50", "9:35", 530, 575),
        SectionTime(3, "9:55", "10:40", 595, 640),
        SectionTime(4, "10:45", "11:30", 645, 690),
        SectionTime(5, "11:35", "12:20", 695, 740),
        SectionTime(6, "12:25", "13:10", 745, 790),
        SectionTime(7, "13:15", "13:50", 795, 830),
        SectionTime(8, "14:00", "14:45", 840, 885),
        SectionTime(9, "14:50", "15:35", 890, 935),
        SectionTime(10, "15:40", "16:25", 940, 985),
        SectionTime(11, "16:45", "17:30", 1005, 1050),
        SectionTime(12, "17:35", "18:20", 1055, 1100),
        SectionTime(13, "18:20", "19:00", 1100, 1140),
        SectionTime(14, "19:00", "19:45", 1140, 1185),
        SectionTime(15, "19:50", "20:35", 1190, 1235),
        SectionTime(16, "20:40", "21:25", 1240, 1285),
    )

    private val SECTION_MAP: Map<Int, SectionTime> = SECTION_TIMES.associateBy { it.section }
    private val YMD_REGEX = Regex("^(\\d{4})-(\\d{1,2})-(\\d{1,2})$")
    private val HHMM_REGEX = Regex("^(\\d{1,2}):(\\d{2})$")
    private val LOCAL_DT_FORMATTERS = listOf(
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss"),
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm"),
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"),
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"),
    )

    fun sectionTime(section: Int): SectionTime? = SECTION_MAP[section]

    fun parseLocalDateStrict(raw: String): LocalDate? {
        val dateOnly = raw.trim().split(' ', 'T').firstOrNull() ?: return null
        val match = YMD_REGEX.matchEntire(dateOnly) ?: return null
        val year = match.groupValues[1].toIntOrNull() ?: return null
        val month = match.groupValues[2].toIntOrNull() ?: return null
        val day = match.groupValues[3].toIntOrNull() ?: return null
        return try {
            LocalDate.of(year, month, day)
        } catch (_: DateTimeException) {
            null
        }
    }

    fun parseHhmm(raw: String): LocalTime? {
        val match = HHMM_REGEX.matchEntire(raw.trim()) ?: return null
        val hour = match.groupValues[1].toIntOrNull() ?: return null
        val minute = match.groupValues[2].toIntOrNull() ?: return null
        if (hour !in 0..23 || minute !in 0..59) return null
        return LocalTime.of(hour, minute)
    }

    fun currentWeek(termStart: String, nowMs: Long): Int {
        val startDate = parseLocalDateStrict(termStart) ?: return 0
        val today = Instant.ofEpochMilli(nowMs).atZone(SHANGHAI_ZONE).toLocalDate()
        return weekForDate(startDate, today)
    }

    fun weekForDate(termStartDate: LocalDate, date: LocalDate): Int {
        val days = ChronoUnit.DAYS.between(termStartDate, date)
        return Math.floorDiv(days, 7L).toInt() + 1
    }

    /** Matches Rust `time.rs`: day 1 of week 1 equals `termStart`. */
    fun dayOfTermWeek(termStartDate: LocalDate, date: LocalDate): Int {
        val days = ChronoUnit.DAYS.between(termStartDate, date)
        return Math.floorMod(days, 7L).toInt() + 1
    }

    fun termClassTimeMs(termStart: String, week: Int, dayOfWeek: Int, hhmm: String): Long? {
        if (week !in 1..MAX_WEEK || dayOfWeek !in 1..7) return null
        val startDate = parseLocalDateStrict(termStart) ?: return null
        val localTime = parseHhmm(hhmm) ?: return null
        val targetDate = startDate.plusDays((week - 1) * 7L + (dayOfWeek - 1))
        return ZonedDateTime.of(targetDate, localTime, SHANGHAI_ZONE).toInstant().toEpochMilli()
    }

    fun resolveCourseTimes(course: CourseEntity): Pair<String, String>? {
        val startStr = course.startTime?.takeIf { parseHhmm(it) != null }
            ?: sectionTime(course.sectionStart)?.start
            ?: return null
        val endStr = course.endTime?.takeIf { parseHhmm(it) != null }
            ?: sectionTime(course.sectionEnd)?.end
            ?: return null
        return startStr to endStr
    }

    fun normalizeRawExamStatus(value: String?): ExamStatus {
        val text = cleanText(value)
        if (text == "0" || text.contains("未开始")) return ExamStatus.UPCOMING
        if (text == "1" || text.contains("进行")) return ExamStatus.ONGOING
        if (text == "2" || text.contains("完成") || text.contains("已结束")) return ExamStatus.FINISHED
        return ExamStatus.UNKNOWN
    }

    fun examStatus(rawStatus: String, startAt: String, endAt: String, nowMs: Long): ExamStatus {
        val cleaned = cleanText(rawStatus)
        val normalized = normalizeRawExamStatus(cleaned)
        if (cleaned.isNotEmpty() && normalized == ExamStatus.UNKNOWN) return ExamStatus.UNKNOWN
        if (normalized == ExamStatus.FINISHED) return ExamStatus.FINISHED

        val startMs = parseExamTimestampMs(startAt)
        val endMs = parseExamTimestampMs(endAt)
        if (endMs != null && endMs <= nowMs) return ExamStatus.FINISHED
        if (startMs != null && endMs != null && startMs <= nowMs && nowMs < endMs) {
            return ExamStatus.ONGOING
        }
        if (startMs != null && startMs > nowMs) return ExamStatus.UPCOMING
        return normalized
    }

    fun parseExamTimestampMs(raw: String?): Long? {
        val text = cleanText(raw)
        if (text.isEmpty()) return null
        runCatching { return Instant.parse(text).toEpochMilli() }
        runCatching { return OffsetDateTime.parse(text).toInstant().toEpochMilli() }
        for (formatter in LOCAL_DT_FORMATTERS) {
            runCatching {
                val ldt = LocalDateTime.parse(text, formatter)
                return ldt.atZone(SHANGHAI_ZONE).toInstant().toEpochMilli()
            }
        }
        return null
    }

    /**
     * Generates up to two UTC+8 reminders per unfinished exam:
     * 1. Previous day at 22:00 CST (`exam|<id>|evening`)
     * 2. One hour before exam start (`exam|<id>|hour`)
     */
    fun buildExamReminders(exams: List<ExamEntity>, nowMs: Long): List<ExamReminderItem> {
        val items = mutableListOf<ExamReminderItem>()
        for (exam in exams) {
            if (examStatus(exam.rawStatus, exam.startAt, exam.endAt, nowMs) == ExamStatus.FINISHED) {
                continue
            }
            val startMs = parseExamTimestampMs(exam.startAt) ?: continue
            val title = exam.courseName.ifBlank { "考试提醒" }
            val body = formatExamBody(exam)

            val examDate = parseLocalDateStrict(exam.date)
            if (examDate != null) {
                val eveningMs = ZonedDateTime.of(examDate.minusDays(1), LocalTime.of(22, 0), SHANGHAI_ZONE)
                    .toInstant()
                    .toEpochMilli()
                if (eveningMs > nowMs) {
                    items += ExamReminderItem(
                        key = "exam|${exam.id}|evening",
                        title = title,
                        body = body,
                        triggerAtMs = eveningMs,
                    )
                }
            }

            val hourBeforeMs = startMs - HOUR_MS
            if (hourBeforeMs > nowMs) {
                items += ExamReminderItem(
                    key = "exam|${exam.id}|hour",
                    title = title,
                    body = body,
                    triggerAtMs = hourBeforeMs,
                )
            }
        }
        return items
    }

    /**
     * Computes sorted, non-overlapping UTC+8 course Do-Not-Disturb intervals for the next [daysAhead]
     * calendar days, merging overlapping or contiguous intervals (`next.start <= current.end`).
     */
    fun buildCourseDndIntervals(
        courses: List<CourseEntity>,
        termStart: String,
        nowMs: Long,
        daysAhead: Int = 14,
    ): List<TimeInterval> {
        if (courses.isEmpty() || daysAhead <= 0) return emptyList()
        val startDate = parseLocalDateStrict(termStart) ?: return emptyList()
        val today = Instant.ofEpochMilli(nowMs).atZone(SHANGHAI_ZONE).toLocalDate()
        val windowEndMs = nowMs + daysAhead * DAY_MS

        val rawIntervals = mutableListOf<TimeInterval>()
        for (dayOffset in 0 until daysAhead) {
            val date = today.plusDays(dayOffset.toLong())
            val week = weekForDate(startDate, date)
            if (week !in 1..MAX_WEEK) continue
            val dayOfWeek = dayOfTermWeek(startDate, date)

            for (course in courses) {
                if (week !in course.weekStart..course.weekEnd || course.dayOfWeek != dayOfWeek) {
                    continue
                }
                val (startStr, endStr) = resolveCourseTimes(course) ?: continue
                val startMs = termClassTimeMs(termStart, week, dayOfWeek, startStr) ?: continue
                val endMs = termClassTimeMs(termStart, week, dayOfWeek, endStr) ?: continue
                if (endMs <= startMs || endMs <= nowMs || startMs >= windowEndMs) continue
                rawIntervals += TimeInterval(start = startMs, end = endMs)
            }
        }

        if (rawIntervals.isEmpty()) return emptyList()
        rawIntervals.sortWith(compareBy<TimeInterval> { it.start }.thenBy { it.end })

        val merged = mutableListOf<TimeInterval>()
        var current = rawIntervals[0]
        for (i in 1 until rawIntervals.size) {
            val next = rawIntervals[i]
            current = if (next.start <= current.end) {
                TimeInterval(start = current.start, end = maxOf(current.end, next.end))
            } else {
                merged += current
                next
            }
        }
        merged += current
        return merged
    }

    fun encodeIntervalsJson(intervals: List<TimeInterval>): String {
        val array = JSONArray()
        for (interval in intervals) {
            array.put(
                JSONObject()
                    .put("start", interval.start)
                    .put("end", interval.end),
            )
        }
        return array.toString()
    }

    fun nextShanghaiMidnightMs(nowMs: Long): Long {
        val tomorrow = Instant.ofEpochMilli(nowMs).atZone(SHANGHAI_ZONE).toLocalDate().plusDays(1)
        return ZonedDateTime.of(tomorrow, LocalTime.of(0, 0, 1), SHANGHAI_ZONE)
            .toInstant()
            .toEpochMilli()
    }

    private fun formatExamBody(exam: ExamEntity): String {
        val examDate = parseLocalDateStrict(exam.date)
        val dateText = if (examDate != null) {
            "${examDate.monthValue}月${examDate.dayOfMonth}日"
        } else {
            exam.date
        }
        val timeText = if (exam.endTime.isNotBlank()) {
            "${exam.startTime}-${exam.endTime}"
        } else {
            exam.startTime
        }
        return buildList {
            add("$dateText $timeText".trim())
            if (exam.location.isNotBlank()) add(exam.location)
            if (exam.seat.isNotBlank()) add("座位 ${exam.seat}")
        }.joinToString(" · ")
    }

    private fun cleanText(value: String?): String {
        val trimmed = value?.trim().orEmpty()
        return if (trimmed == "null" || trimmed == "-") "" else trimmed
    }
}
