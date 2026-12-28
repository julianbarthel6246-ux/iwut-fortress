package dev.iwut.fortress.ui.home

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.EventNote
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.CalendarToday
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.iwut.fortress.data.CourseEntity
import dev.iwut.fortress.data.CourseSource
import dev.iwut.fortress.data.ExamEntity
import dev.iwut.fortress.notification.CampusTime
import dev.iwut.fortress.notification.ExamStatus
import dev.iwut.fortress.ui.campus.CampusUiState
import dev.iwut.fortress.ui.components.FLOATING_NAV_BAR_CLEARANCE
import dev.iwut.fortress.ui.components.RollingCounterText
import dev.iwut.fortress.ui.components.SquircleShape
import dev.iwut.fortress.ui.components.bounceClickable
import dev.iwut.fortress.ui.components.staggeredEntrance
import dev.iwut.fortress.ui.schedule.ResolvedPalette
import dev.iwut.fortress.ui.schedule.ScheduleUiState
import dev.iwut.fortress.ui.schedule.resolveCourseColor
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.ceil

private data class DailyCourseItem(
    val course: CourseEntity,
    val startStr: String,
    val endStr: String,
    val startMs: Long,
    val endMs: Long,
)

private data class GreetingInfo(
    val title: String,
    val subtitle: String,
)

@Composable
fun HomeScreen(
    scheduleState: ScheduleUiState,
    campusState: CampusUiState,
    onOpenNotifications: () -> Unit,
    onOpenExams: () -> Unit,
    onOpenSync: () -> Unit,
    onOpenScanner: () -> Unit,
    onSelectCourse: (CourseEntity) -> Unit,
    onOpenSchedule: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val scope = rememberCoroutineScope()
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000L)
            nowMs = System.currentTimeMillis()
        }
    }

    val nowZdt = remember(nowMs) {
        Instant.ofEpochMilli(nowMs).atZone(CampusTime.SHANGHAI_ZONE)
    }
    val todayDate = nowZdt.toLocalDate()
    val tomorrowDate = todayDate.plusDays(1)
    val greeting = remember(nowZdt.hour) { greetingForHour(nowZdt.hour) }

    val termStart = scheduleState.profile?.termStartDate.orEmpty()
    val dateContextLabel = remember(termStart, todayDate) {
        val startDate = CampusTime.parseLocalDateStrict(termStart)
        val dateText = "${todayDate.monthValue}月${todayDate.dayOfMonth}日"
        val dayText = CampusTime.dayLabel(todayDate.dayOfWeek.value)
        if (startDate != null) {
            val week = CampusTime.weekForDate(startDate, todayDate)
            if (week in 1..CampusTime.MAX_WEEK) {
                "第 $week 周 · $dayText · $dateText"
            } else {
                "假期中 · $dateText"
            }
        } else {
            "$dayText · $dateText"
        }
    }

    val resolvedPalette = remember(scheduleState.selectedPalette) {
        ResolvedPalette.from(scheduleState.selectedPalette)
    }

    val todayCourses = remember(scheduleState.courses, termStart, todayDate) {
        coursesForDate(scheduleState.courses, termStart, todayDate)
    }
    val tomorrowCourses = remember(scheduleState.courses, termStart, tomorrowDate) {
        coursesForDate(scheduleState.courses, termStart, tomorrowDate)
    }

    val nextUpcomingExam = remember(campusState.exams, nowMs) {
        findUpcomingExamWithinDays(campusState.exams, nowMs, daysWindow = 14)
    }

    val pagerState = rememberPagerState(initialPage = 0, pageCount = { 2 })

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding(),
    ) {
        // Greeting & action bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = greeting.title,
                    fontSize = 30.sp,
                    lineHeight = 36.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Text(
                    text = greeting.subtitle,
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CalendarToday,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(13.dp),
                    )
                    Text(
                        text = dateContextLabel,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                NotificationBellAction(
                    unreadCount = campusState.unreadNotificationCount,
                    isDark = isDark,
                    onClick = onOpenNotifications,
                )
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(
                        width = 0.6.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
                    ),
                    modifier = Modifier
                        .size(40.dp)
                        .bounceClickable(scaleDown = 0.9f, onClick = onOpenScanner),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.QrCodeScanner,
                            contentDescription = "扫一扫",
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }

        // Upcoming Exam Card (within 14 days)
        if (nextUpcomingExam != null) {
            UpcomingExamBanner(
                exam = nextUpcomingExam,
                nowMs = nowMs,
                isDark = isDark,
                onClick = onOpenExams,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
            )
        }

        // Today / Tomorrow animated underline tab header (measured widths, zero wrapping)
        val density = LocalDensity.current
        val navBarBottomPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(top = 8.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            val tabLabels = listOf(
                "今日 ${todayCourses.size}",
                "明日 ${tomorrowCourses.size}",
            )
            val progress = (pagerState.currentPage + pagerState.currentPageOffsetFraction)
                .coerceIn(0f, 1f)
            var tab0WidthPx by remember { mutableIntStateOf(0) }
            var tab1WidthPx by remember { mutableIntStateOf(0) }
            val gapPx = with(density) { 20.dp.toPx() }
            val indicatorPx = with(density) { 30.dp.toPx() }

            Column {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    tabLabels.forEachIndexed { index, title ->
                        val isSelected = pagerState.currentPage == index
                        val textColor by animateColorAsState(
                            targetValue = if (isSelected) {
                                MaterialTheme.colorScheme.onBackground
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            animationSpec = tween(durationMillis = 180),
                            label = "homeTabTextColor",
                        )
                        Box(
                            modifier = Modifier
                                .onSizeChanged { size ->
                                    if (index == 0) tab0WidthPx = size.width else tab1WidthPx = size.width
                                }
                                .bounceClickable(scaleDown = 0.94f) {
                                    scope.launch { pagerState.animateScrollToPage(index) }
                                }
                                .padding(vertical = 7.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            val labelPrefix = if (index == 0) "今日 " else "明日 "
                            val countVal = if (index == 0) todayCourses.size else tomorrowCourses.size
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = labelPrefix,
                                    fontSize = 15.5.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    color = textColor,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                                RollingCounterText(
                                    text = countVal.toString(),
                                    increasing = true,
                                    fontSize = 15.5.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    color = textColor,
                                )
                            }
                        }
                    }
                }
                val startOffset = (tab0WidthPx - indicatorPx) / 2f
                val endOffset = tab0WidthPx + gapPx + (tab1WidthPx - indicatorPx) / 2f
                val interpolatedX = startOffset + (endOffset - startOffset) * progress
                if (tab0WidthPx > 0) {
                    Box(
                        modifier = Modifier
                            .offset { IntOffset(x = interpolatedX.toInt().coerceAtLeast(0), y = 0) }
                            .width(30.dp)
                            .height(3.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                    )
                }
            }

            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .bounceClickable(scaleDown = 0.94f, onClick = onOpenSchedule)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "完整课表",
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    softWrap = false,
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp),
                )
            }
        }

        // Swipeable Today / Tomorrow course list with subtle 120Hz page-depth parallax
        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) { page ->
            val items = if (page == 0) todayCourses else tomorrowCourses
            val isToday = page == 0
            val activeIndex = remember(items, nowMs, isToday) {
                if (!isToday) -1 else items.indexOfFirst { it.endMs > nowMs }
            }
            val seenCourseKeys = remember(page) { mutableSetOf<String>() }

            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val pageOffset = abs(
                            (pagerState.currentPage - page) + pagerState.currentPageOffsetFraction,
                        ).coerceIn(0f, 1f)
                        val s = 1f - 0.03f * pageOffset
                        scaleX = s
                        scaleY = s
                        alpha = 1f - 0.25f * pageOffset
                    },
                contentPadding = PaddingValues(
                    start = 20.dp,
                    end = 20.dp,
                    top = 10.dp,
                    bottom = navBarBottomPadding + FLOATING_NAV_BAR_CLEARANCE + 24.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                when {
                    scheduleState.courses.isEmpty() -> {
                        item(key = "no-courses-yet") {
                            EmptyNoCoursesCard(onOpenSync = onOpenSync)
                        }
                    }

                    items.isEmpty() -> {
                        item(key = "free-day-$page") {
                            EmptyDayCard(isToday = isToday)
                        }
                    }

                    else -> {
                        itemsIndexed(
                            items = items,
                            key = { idx, item -> "${page}-${item.course.id}-${item.startMs}-$idx" },
                        ) { index, item ->
                            val isFinished = isToday && item.endMs <= nowMs
                            val liveBadge = if (isToday && index == activeIndex) {
                                buildLiveCountdownBadge(item, nowMs)
                            } else {
                                null
                            }
                            val itemKey = "${page}-${item.course.id}"
                            val alreadySeen = !seenCourseKeys.add(itemKey)
                            HomeCourseCard(
                                item = item,
                                accentColor = resolveCourseColor(item.course.name, resolvedPalette, 1f),
                                isFinished = isFinished,
                                liveBadge = liveBadge,
                                isDark = isDark,
                                onClick = { onSelectCourse(item.course) },
                                modifier = Modifier.staggeredEntrance(
                                    index = index,
                                    key = itemKey,
                                    skip = alreadySeen,
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NotificationBellAction(
    unreadCount: Int,
    isDark: Boolean,
    onClick: () -> Unit,
) {
    val badgeScale by animateFloatAsState(
        targetValue = if (unreadCount > 0) 1f else 0.96f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "bellPopScale",
    )

    if (unreadCount > 0) {
        val pillBg = if (isDark) Color(0xFF1E3A5F) else Color(0xFFDBEAFE)
        val pillFg = if (isDark) Color(0xFF93C5FD) else Color(0xFF007AFF)
        val countLabel = if (unreadCount > 9) "9+" else unreadCount.toString()

        Surface(
            shape = CircleShape,
            color = pillBg,
            modifier = Modifier
                .height(40.dp)
                .graphicsLayer {
                    scaleX = badgeScale
                    scaleY = badgeScale
                }
                .bounceClickable(scaleDown = 0.9f, onClick = onClick),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Notifications,
                    contentDescription = "校园通知",
                    tint = pillFg,
                    modifier = Modifier.size(18.dp),
                )
                RollingCounterText(
                    text = countLabel,
                    increasing = true,
                    color = pillFg,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    } else {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(
                width = 0.6.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
            ),
            modifier = Modifier
                .size(40.dp)
                .bounceClickable(scaleDown = 0.9f, onClick = onClick),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Outlined.Notifications,
                    contentDescription = "校园通知",
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun UpcomingExamBanner(
    exam: ExamEntity,
    nowMs: Long,
    isDark: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bgColor = if (isDark) Color(0xFF2B2416) else Color(0xFFFFF7E6)
    val borderColor = if (isDark) Color(0xFF5C4720) else Color(0xFFFDE68A)
    val accent = if (isDark) Color(0xFFFBBF24) else Color(0xFFD97706)
    val countdownLabel = remember(exam, nowMs) { formatExamShortCountdown(exam, nowMs) }

    val timeAndPlace = remember(exam) {
        buildList {
            val timePart = buildString {
                if (exam.date.isNotBlank()) append(exam.date)
                val range = listOf(exam.startTime, exam.endTime)
                    .filter { it.isNotBlank() }
                    .joinToString("-")
                if (range.isNotEmpty()) {
                    if (isNotEmpty()) append(" ")
                    append(range)
                }
            }
            if (timePart.isNotEmpty()) add(timePart)
            if (exam.location.isNotBlank()) add(exam.location)
            if (exam.seat.isNotBlank()) add("${exam.seat}座")
        }.joinToString(" · ")
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .bounceClickable(scaleDown = 0.97f, onClick = onClick),
        shape = SquircleShape(16.dp),
        color = bgColor,
        border = BorderStroke(0.8.dp, borderColor),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(SquircleShape(11.dp))
                    .background(accent.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.EventNote,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(20.dp),
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = exam.courseName.ifBlank { "近期考试" },
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Surface(
                        shape = CircleShape,
                        color = accent.copy(alpha = 0.18f),
                    ) {
                        Text(
                            text = countdownLabel,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = accent,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                }
                if (timeAndPlace.isNotEmpty()) {
                    Text(
                        text = timeAndPlace,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = accent.copy(alpha = 0.75f),
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

private data class LiveCourseBadge(
    val text: String,
    val isOngoing: Boolean,
)

@Composable
private fun HomeCourseCard(
    item: DailyCourseItem,
    accentColor: Color,
    isFinished: Boolean,
    liveBadge: LiveCourseBadge?,
    isDark: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shadowColor = Color.Black.copy(alpha = if (isDark) 0.25f else 0.06f)

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer { alpha = if (isFinished) 0.55f else 1f }
            .bounceClickable(scaleDown = 0.97f, onClick = onClick)
            .shadow(
                elevation = if (isFinished) 0.dp else 4.dp,
                shape = RoundedCornerShape(16.dp),
                ambientColor = shadowColor,
                spotColor = shadowColor,
            ),
        shape = SquircleShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            width = 0.6.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
                .padding(horizontal = 14.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .background(accentColor),
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = item.course.name,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (item.course.source == CourseSource.LAB) {
                            Surface(
                                shape = SquircleShape(6.dp),
                                color = Color(0xFFAF52DE).copy(alpha = 0.14f),
                            ) {
                                Text(
                                    text = "实验",
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color(0xFFAF52DE),
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                )
                            }
                        }
                    }

                    if (liveBadge != null) {
                        val badgeColor = if (liveBadge.isOngoing) {
                            MaterialTheme.colorScheme.secondary
                        } else {
                            MaterialTheme.colorScheme.primary
                        }
                        if (liveBadge.isOngoing) {
                            val pulseTransition = rememberInfiniteTransition(label = "liveBadgePulse")
                            val pulseAlpha by pulseTransition.animateFloat(
                                initialValue = 0.55f,
                                targetValue = 1.0f,
                                animationSpec = infiniteRepeatable(
                                    animation = tween(durationMillis = 1200),
                                    repeatMode = RepeatMode.Reverse,
                                ),
                                label = "liveBadgeAlpha",
                            )
                            Box(
                                modifier = Modifier.clip(CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .matchParentSize()
                                        .graphicsLayer { alpha = pulseAlpha }
                                        .background(badgeColor.copy(alpha = if (isDark) 0.32f else 0.20f)),
                                )
                                Text(
                                    text = liveBadge.text,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = badgeColor,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                                )
                            }
                        } else {
                            Surface(
                                shape = CircleShape,
                                color = badgeColor.copy(alpha = if (isDark) 0.22f else 0.12f),
                            ) {
                                Text(
                                    text = liveBadge.text,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = badgeColor,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                                )
                            }
                        }
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Schedule,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = "${item.startStr} - ${item.endStr} · 第${item.course.sectionStart}-${item.course.sectionEnd}节",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                val roomAndTeacher = buildList {
                    add(item.course.room.ifBlank { "地点待定" })
                    if (item.course.teacher.isNotBlank()) add(item.course.teacher)
                }.joinToString(" · ")

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.LocationOn,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = roomAndTeacher,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun EmptyDayCard(isToday: Boolean) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp),
        shape = SquircleShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            width = 0.6.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f),
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.1f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.WbSunny,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(26.dp),
                )
            }
            Text(
                text = if (isToday) "今天没有课程" else "明天没有课程",
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = "好好休息，享受自由时光",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun EmptyNoCoursesCard(onOpenSync: () -> Unit) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp),
        shape = SquircleShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            width = 0.6.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f),
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 36.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(54.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.CalendarMonth,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(28.dp),
                )
            }
            Text(
                text = "暂无课程",
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = "同步课表后，这里会自动展示今日与明日日程",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Button(
                onClick = onOpenSync,
                shape = CircleShape,
                contentPadding = PaddingValues(horizontal = 22.dp, vertical = 10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = Color.White,
                ),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Sync,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("同步课表", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

private fun greetingForHour(hour: Int): GreetingInfo = when (hour) {
    in 5..7 -> GreetingInfo("早上好", "新的一天，开启好心情")
    in 8..10 -> GreetingInfo("上午好", "保持专注，高效学习")
    in 11..12 -> GreetingInfo("中午好", "记得按时吃午饭和午休")
    in 13..16 -> GreetingInfo("下午好", "下午时光，继续加油")
    in 17..18 -> GreetingInfo("傍晚好", "放慢脚步，放松一下")
    in 19..22 -> GreetingInfo("晚上好", "回顾今日，充实收尾")
    else -> GreetingInfo("夜深了", "早点休息，明天见")
}

private fun coursesForDate(
    courses: List<CourseEntity>,
    termStart: String,
    date: LocalDate,
): List<DailyCourseItem> {
    if (courses.isEmpty()) return emptyList()
    val startDate = CampusTime.parseLocalDateStrict(termStart) ?: return emptyList()
    val week = CampusTime.weekForDate(startDate, date)
    if (week !in 1..CampusTime.MAX_WEEK) return emptyList()
    val dayOfWeek = CampusTime.dayOfTermWeek(startDate, date)

    return courses.mapNotNull { course ->
        if (week !in course.weekStart..course.weekEnd || course.dayOfWeek != dayOfWeek) {
            return@mapNotNull null
        }
        val (startStr, endStr) = CampusTime.resolveCourseTimes(course) ?: return@mapNotNull null
        val startMs = CampusTime.termClassTimeMs(termStart, week, dayOfWeek, startStr)
            ?: return@mapNotNull null
        val endMs = CampusTime.termClassTimeMs(termStart, week, dayOfWeek, endStr)
            ?: return@mapNotNull null
        DailyCourseItem(
            course = course,
            startStr = startStr,
            endStr = endStr,
            startMs = startMs,
            endMs = endMs,
        )
    }.sortedWith(compareBy<DailyCourseItem> { it.startMs }.thenBy { it.course.sectionStart })
}

private fun buildLiveCountdownBadge(item: DailyCourseItem, nowMs: Long): LiveCourseBadge? {
    return when {
        nowMs in item.startMs until item.endMs -> {
            val mins = ceil((item.endMs - nowMs) / 60_000.0).toLong().coerceAtLeast(1L)
            LiveCourseBadge(text = "距下课 $mins 分钟", isOngoing = true)
        }

        item.startMs > nowMs -> {
            val totalMins = ceil((item.startMs - nowMs) / 60_000.0).toLong().coerceAtLeast(1L)
            val label = if (totalMins >= 60L) {
                val hours = totalMins / 60L
                val rem = totalMins % 60L
                if (rem == 0L) "距上课 ${hours} 小时" else "距上课 ${hours}h${rem}m"
            } else {
                "距上课 $totalMins 分钟"
            }
            LiveCourseBadge(text = label, isOngoing = false)
        }

        else -> null
    }
}

private fun findUpcomingExamWithinDays(
    exams: List<ExamEntity>,
    nowMs: Long,
    daysWindow: Int,
): ExamEntity? {
    val windowEnd = nowMs + daysWindow * CampusTime.DAY_MS
    return exams
        .filter { exam ->
            if (!exam.arranged) return@filter false
            val status = CampusTime.examStatus(exam.rawStatus, exam.startAt, exam.endAt, nowMs)
            if (status == ExamStatus.FINISHED) return@filter false
            val startMs = CampusTime.parseExamTimestampMs(exam.startAt) ?: return@filter false
            val endMs = CampusTime.parseExamTimestampMs(exam.endAt) ?: startMs
            endMs > nowMs && startMs <= windowEnd
        }
        .minByOrNull { CampusTime.parseExamTimestampMs(it.startAt) ?: Long.MAX_VALUE }
}

private fun formatExamShortCountdown(exam: ExamEntity, nowMs: Long): String {
    val status = CampusTime.examStatus(exam.rawStatus, exam.startAt, exam.endAt, nowMs)
    if (status == ExamStatus.ONGOING) return "进行中"
    val startMs = CampusTime.parseExamTimestampMs(exam.startAt) ?: return "即将开考"
    val diffMs = (startMs - nowMs).coerceAtLeast(0L)
    val hours = diffMs / CampusTime.HOUR_MS
    val days = diffMs / CampusTime.DAY_MS
    return when {
        days >= 1L -> "${days}天后"
        hours >= 1L -> "${hours}小时后"
        else -> "${ceil(diffMs / 60_000.0).toLong().coerceAtLeast(1L)}分钟后"
    }
}
