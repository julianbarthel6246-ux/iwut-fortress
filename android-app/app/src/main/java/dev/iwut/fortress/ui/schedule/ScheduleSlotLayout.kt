package dev.iwut.fortress.ui.schedule

import androidx.compose.ui.graphics.Color
import dev.iwut.fortress.data.CourseEntity
import dev.iwut.fortress.data.PaletteEntity
import dev.iwut.fortress.notification.CampusTime
import dev.iwut.fortress.ui.parsePaletteColor
import dev.iwut.fortress.ui.parsePaletteColorsJson
import dev.iwut.fortress.ui.parsePaletteOverridesJson
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import kotlin.math.abs

data class CourseSlotCluster(
    val dayOfWeek: Int,
    val sectionStart: Int,
    val sectionEnd: Int,
    val courses: List<CourseEntity>,
)

data class DayColumnHeader(
    val dayOfWeek: Int,
    val shortLabel: String,
    val dateLabel: String,
    val isToday: Boolean,
)

private val CORE_SECTIONS: List<Int> = listOf(1, 2, 3, 4, 5, 8, 9, 10, 11, 12, 14, 15, 16)
private val COLLAPSIBLE_SECTIONS: Set<Int> = setOf(6, 7, 13)
private val DAY_LABELS: List<String> = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")

private val FALLBACK_CARD_COLORS: List<Color> = listOf(
    Color(0xFF5B9BD5),
    Color(0xFF70AD47),
    Color(0xFFED7D31),
    Color(0xFFA855F7),
    Color(0xFFEC4899),
    Color(0xFF14B8A6),
    Color(0xFFF59E0B),
    Color(0xFF6366F1),
)

/**
 * Groups all valid courses active in [week] into non-overlapping clusters per day of week.
 * Transitive overlaps (`a.sectionStart <= b.sectionEnd && b.sectionStart <= a.sectionEnd`)
 * merge into a single [CourseSlotCluster] so no course is ever hidden underneath another.
 */
fun groupOverlappingCourses(courses: List<CourseEntity>, week: Int): List<CourseSlotCluster> {
    val active = courses.filter {
        week in it.weekStart..it.weekEnd &&
            it.dayOfWeek in 1..7 &&
            it.sectionStart in 1..16 &&
            it.sectionEnd in it.sectionStart..16
    }
    if (active.isEmpty()) return emptyList()

    val result = mutableListOf<CourseSlotCluster>()
    val byDay = active.groupBy { it.dayOfWeek }
    for (day in 1..7) {
        val dayCourses = byDay[day] ?: continue
        val sorted = dayCourses.sortedWith(
            compareBy<CourseEntity> { it.sectionStart }
                .thenBy { it.sectionEnd }
                .thenBy { it.name }
                .thenBy { it.id },
        )
        var clusterStart = sorted.first().sectionStart
        var clusterEnd = sorted.first().sectionEnd
        val bucket = mutableListOf(sorted.first())

        for (index in 1 until sorted.size) {
            val next = sorted[index]
            if (next.sectionStart <= clusterEnd && clusterStart <= next.sectionEnd) {
                clusterEnd = maxOf(clusterEnd, next.sectionEnd)
                bucket += next
            } else {
                bucket.sortWith(compareBy<CourseEntity> { it.sectionStart }.thenBy { it.name }.thenBy { it.id })
                result += CourseSlotCluster(
                    dayOfWeek = day,
                    sectionStart = clusterStart,
                    sectionEnd = clusterEnd,
                    courses = bucket.toList(),
                )
                bucket.clear()
                clusterStart = next.sectionStart
                clusterEnd = next.sectionEnd
                bucket += next
            }
        }
        bucket.sortWith(compareBy<CourseEntity> { it.sectionStart }.thenBy { it.name }.thenBy { it.id })
        result += CourseSlotCluster(
            dayOfWeek = day,
            sectionStart = clusterStart,
            sectionEnd = clusterEnd,
            courses = bucket.toList(),
        )
    }
    return result
}

/**
 * Core sections `[1..5, 8..12, 14..16]` are always visible.
 * Collapsible midday/evening break sections `6`, `7`, `13` appear when [showMiddaySections]
 * is enabled OR any course in [coursesInWeek] touches that section.
 */
fun visibleSections(coursesInWeek: List<CourseEntity>, showMiddaySections: Boolean): List<Int> {
    if (showMiddaySections) {
        return (1..16).toList()
    }
    val touchedCollapsible = mutableSetOf<Int>()
    for (course in coursesInWeek) {
        for (sec in COLLAPSIBLE_SECTIONS) {
            if (sec in course.sectionStart..course.sectionEnd) {
                touchedCollapsible += sec
            }
        }
    }
    return (CORE_SECTIONS + touchedCollapsible).sorted()
}

/**
 * Maps an exact `HH:mm` interval onto the closest overlapping section range `[1..16]`.
 */
fun deriveSectionRangeForTime(startHhmm: String, endHhmm: String): Pair<Int, Int>? {
    val startTime = CampusTime.parseHhmm(startHhmm) ?: return null
    val endTime = CampusTime.parseHhmm(endHhmm) ?: return null
    val startMin = startTime.hour * 60 + startTime.minute
    val endMin = endTime.hour * 60 + endTime.minute
    if (endMin <= startMin) return null

    val overlapping = CampusTime.SECTION_TIMES.filter { st ->
        st.startMin < endMin && startMin < st.endMin
    }
    if (overlapping.isNotEmpty()) {
        return overlapping.first().section to overlapping.last().section
    }
    val nearest = CampusTime.SECTION_TIMES.minBy { st ->
        abs(((st.startMin + st.endMin) / 2) - ((startMin + endMin) / 2))
    }
    return nearest.section to nearest.section
}

fun buildWeekHeaders(
    termStartDate: String,
    week: Int,
    nowMs: Long,
): List<DayColumnHeader> {
    val today = Instant.ofEpochMilli(nowMs).atZone(CampusTime.SHANGHAI_ZONE).toLocalDate()
    val startDate = CampusTime.parseLocalDateStrict(termStartDate)
    return (1..7).map { day ->
        val date: LocalDate? = startDate?.plusDays((week - 1) * 7L + (day - 1))
        DayColumnHeader(
            dayOfWeek = day,
            shortLabel = DAY_LABELS[day - 1],
            dateLabel = date?.let { "${it.monthValue}/${it.dayOfMonth}" }.orEmpty(),
            isToday = date == today,
        )
    }
}

/**
 * Returns the vertical row position (0f..visibleSections.size) for the current CST clock time,
 * or `null` if outside class hours `[firstSection.startMin, lastSection.endMin]`.
 */
fun currentTimeRowPosition(
    visibleSections: List<Int>,
    nowMs: Long,
): Float? {
    if (visibleSections.isEmpty()) return null
    val nowTime: LocalTime = Instant.ofEpochMilli(nowMs).atZone(CampusTime.SHANGHAI_ZONE).toLocalTime()
    val nowMin = nowTime.hour * 60 + nowTime.minute
    val times = visibleSections.mapNotNull { CampusTime.sectionTime(it) }
    if (times.isEmpty()) return null
    val firstStart = times.first().startMin
    val lastEnd = times.last().endMin
    if (nowMin < firstStart || nowMin > lastEnd) return null

    times.forEachIndexed { idx, st ->
        if (nowMin in st.startMin..st.endMin) {
            val span = (st.endMin - st.startMin).coerceAtLeast(1)
            return idx + (nowMin - st.startMin).toFloat() / span.toFloat()
        }
        if (idx < times.lastIndex) {
            val next = times[idx + 1]
            if (nowMin in st.endMin until next.startMin) {
                return idx + 1f
            }
        }
    }
    return null
}

fun resolveCourseColor(
    courseName: String,
    palette: PaletteEntity?,
    cardOpacity: Float,
): Color {
    val opacity = cardOpacity.coerceIn(0.2f, 1f)
    if (palette != null) {
        val overrides = parsePaletteOverridesJson(palette.overridesJson)
        overrides[courseName]?.let { raw ->
            parsePaletteColor(raw, opacityOverride = opacity)?.let { return it }
        }
        val colors = parsePaletteColorsJson(palette.colorsJson)
        if (colors.isNotEmpty()) {
            val idx = (courseName.hashCode() and 0x7fffffff) % colors.size
            parsePaletteColor(colors[idx], opacityOverride = opacity)?.let { return it }
        }
    }
    val idx = (courseName.hashCode() and 0x7fffffff) % FALLBACK_CARD_COLORS.size
    return FALLBACK_CARD_COLORS[idx].copy(alpha = opacity)
}

/**
 * Returns the vertical pixel row span (`topRowInclusive`, `bottomRowExclusive`) inside
 * [visibleSections], returning `null` if none of the cluster's sections are visible.
 */
fun clusterRowBounds(cluster: CourseSlotCluster, visibleSections: List<Int>): Pair<Int, Int>? {
    val matchingIndices = visibleSections.mapIndexedNotNull { idx, sec ->
        if (sec in cluster.sectionStart..cluster.sectionEnd) idx else null
    }
    if (matchingIndices.isEmpty()) return null
    return matchingIndices.first() to (matchingIndices.last() + 1)
}
