package dev.iwut.fortress.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.iwut.fortress.data.AppSettingsEntity
import dev.iwut.fortress.data.CourseEntity
import dev.iwut.fortress.data.CourseSource
import dev.iwut.fortress.data.PaletteEntity
import dev.iwut.fortress.notification.CampusTime
import dev.iwut.fortress.ui.components.FLOATING_NAV_BAR_CLEARANCE
import dev.iwut.fortress.ui.components.SquircleShape
import dev.iwut.fortress.ui.components.bounceClickable
import dev.iwut.fortress.ui.schedule.CourseSlotCluster
import dev.iwut.fortress.ui.schedule.ResolvedPalette
import dev.iwut.fortress.ui.schedule.buildWeekHeaders
import dev.iwut.fortress.ui.schedule.clusterRowBounds
import dev.iwut.fortress.ui.schedule.currentTimeRowPosition
import dev.iwut.fortress.ui.schedule.groupOverlappingCourses
import dev.iwut.fortress.ui.schedule.resolveCourseColor
import dev.iwut.fortress.ui.schedule.visibleSections
import kotlin.math.roundToInt

private val TIME_AXIS_WIDTH = 34.dp
private val ROW_HEIGHT = 66.dp

/**
 * Gives weekday columns full width (`1.0f`) and gently compresses empty weekend columns (`0.68f`)
 * so weekday courses gain noticeably more horizontal space on phones while remaining readable.
 */
internal fun computeDayColumnWeights(coursesInWeek: List<CourseEntity>): FloatArray {
    val hasSat = coursesInWeek.any { it.dayOfWeek == 6 }
    val hasSun = coursesInWeek.any { it.dayOfWeek == 7 }
    return floatArrayOf(1f, 1f, 1f, 1f, 1f, if (hasSat) 1f else 0.68f, if (hasSun) 1f else 0.68f)
}

/**
 * Extracts a compact day-of-month string (e.g. `"28"`) from a full header date label (`"12/28"` or `"28"`).
 */
internal fun compactDayNumber(dateLabel: String): String =
    dateLabel.substringAfterLast('/').trim()

internal fun weekHeaderMonthLabel(termStartDate: String, currentWeek: Int): String {
    val startDate = CampusTime.parseLocalDateStrict(termStartDate) ?: return "${currentWeek}周"
    val monday = startDate.plusDays(((currentWeek - 1) * 7).toLong())
    return "${monday.monthValue}月"
}

@Composable
fun ScheduleGrid(
    courses: List<CourseEntity>,
    currentWeek: Int,
    modifier: Modifier = Modifier,
    termStartDate: String = "",
    selectedPalette: PaletteEntity? = null,
    settings: AppSettingsEntity = AppSettingsEntity(),
    wallpaperBitmap: Bitmap? = null,
    nowMs: Long = System.currentTimeMillis(),
    onClusterClick: (CourseSlotCluster) -> Unit = {},
) {
    val density = LocalDensity.current
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val canvasBg = if (isDark) Color(0xFF151718) else Color.White
    val navBarBottomPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    val activeInWeek = remember(courses, currentWeek) {
        courses.filter {
            currentWeek in it.weekStart..it.weekEnd &&
                it.dayOfWeek in 1..7 &&
                it.sectionStart in 1..16 &&
                it.sectionEnd in it.sectionStart..16
        }
    }
    val sections = remember(activeInWeek, settings.showMiddaySections) {
        visibleSections(activeInWeek, settings.showMiddaySections)
    }
    val clusters = remember(activeInWeek, currentWeek) {
        groupOverlappingCourses(activeInWeek, currentWeek)
    }
    val headers = remember(termStartDate, currentWeek, nowMs) {
        buildWeekHeaders(termStartDate, currentWeek, nowMs)
    }
    val cornerLabel = remember(termStartDate, currentWeek) {
        weekHeaderMonthLabel(termStartDate, currentWeek)
    }
    val resolvedPalette = remember(selectedPalette) {
        ResolvedPalette.from(selectedPalette)
    }
    val todayDayIndex = remember(headers) { headers.indexOfFirst { it.isToday } }
    val colWeights = remember(activeInWeek) { computeDayColumnWeights(activeInWeek) }
    val totalWeight = remember(colWeights) { colWeights.sum() }
    val currentTimeRow = remember(sections, nowMs, todayDayIndex) {
        if (todayDayIndex >= 0) currentTimeRowPosition(sections, nowMs) else null
    }

    val gridLineColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    val todayTint = MaterialTheme.colorScheme.primary.copy(alpha = if (isDark) 0.07f else 0.04f)
    val indicatorColor = Color(0xFFFF3B30)
    val cornerRadius = settings.cardCornerRadiusDp.coerceIn(0f, 24f).dp
    val totalGridHeight = ROW_HEIGHT * sections.size
    val scrollState = rememberScrollState()

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(canvasBg),
    ) {
        wallpaperBitmap?.let { bmp ->
            val blurModifier = if (settings.wallpaperBlurDp > 0f) {
                Modifier.blur(settings.wallpaperBlurDp.coerceAtMost(28f).dp)
            } else {
                Modifier
            }
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .then(blurModifier),
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(canvasBg.copy(alpha = 0.28f)),
            )
        }

        Column(modifier = Modifier.fillMaxSize()) {
            // Crisp weekday + compact day-number header row (zero wrapping on 360dp phones)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(canvasBg.copy(alpha = if (wallpaperBitmap != null) 0.88f else 1f))
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier.width(TIME_AXIS_WIDTH),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = cornerLabel,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
                headers.forEachIndexed { idx, header ->
                    val dayNum = compactDayNumber(header.dateLabel)
                    Column(
                        modifier = Modifier
                            .weight(colWeights[idx])
                            .padding(vertical = 2.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = header.shortLabel,
                            fontSize = 11.sp,
                            fontWeight = if (header.isToday) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (header.isToday) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                            maxLines = 1,
                            softWrap = false,
                        )
                        if (dayNum.isNotEmpty()) {
                            Box(
                                modifier = Modifier
                                    .size(22.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (header.isToday) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            Color.Transparent
                                        },
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = dayNum,
                                    fontSize = 10.5.sp,
                                    fontWeight = if (header.isToday) FontWeight.Bold else FontWeight.Normal,
                                    color = if (header.isToday) {
                                        Color.White
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }
                }
            }

            HorizontalDivider(
                thickness = 0.5.dp,
                color = gridLineColor,
            )

            // Vertically scrollable time axis + 7-column course grid
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(scrollState),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(totalGridHeight),
                ) {
                    // Left section & time axis (maxLines=1 + softWrap=false prevents overflow)
                    Column(
                        modifier = Modifier
                            .width(TIME_AXIS_WIDTH)
                            .fillMaxHeight()
                            .background(
                                canvasBg.copy(
                                    alpha = if (wallpaperBitmap != null) 0.78f else 0.96f,
                                ),
                            ),
                    ) {
                        sections.forEach { sec ->
                            val st = CampusTime.sectionTime(sec)
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(ROW_HEIGHT)
                                    .padding(horizontal = 0.5.dp),
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text(
                                    text = sec.toString(),
                                    style = TextStyle(
                                        fontSize = 10.5.sp,
                                        lineHeight = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        fontFeatureSettings = "tnum",
                                        platformStyle = PlatformTextStyle(includeFontPadding = false),
                                    ),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                                if (st != null) {
                                    Text(
                                        text = st.start,
                                        style = TextStyle(
                                            fontSize = 8.sp,
                                            lineHeight = 9.5.sp,
                                            fontFeatureSettings = "tnum",
                                            platformStyle = PlatformTextStyle(includeFontPadding = false),
                                        ),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                    Text(
                                        text = st.end,
                                        style = TextStyle(
                                            fontSize = 8.sp,
                                            lineHeight = 9.5.sp,
                                            fontFeatureSettings = "tnum",
                                            platformStyle = PlatformTextStyle(includeFontPadding = false),
                                        ),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            }
                        }
                    }

                    // 7-day grid canvas + placed course clusters + top-layer time indicator
                    val renderedEntries = remember(clusters, sections) {
                        clusters.mapNotNull { cluster ->
                            val bounds = clusterRowBounds(cluster, sections) ?: return@mapNotNull null
                            cluster to bounds
                        }
                    }
                    val strokePx = with(density) { 0.8.dp.toPx() }
                    val hairlinePx = with(density) { 2.dp.toPx() }
                    val dotInsetPx = with(density) { 4.dp.toPx() }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    ) {
                        // Background grid lines + today highlight (weighted columns)
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val cols = 7
                            val colWidths = FloatArray(cols) { size.width * (colWeights[it] / totalWeight) }
                            val colLefts = FloatArray(cols + 1)
                            for (c in 0 until cols) {
                                colLefts[c + 1] = colLefts[c] + colWidths[c]
                            }
                            val rowH = size.height / sections.size.coerceAtLeast(1)

                            if (todayDayIndex in 0 until cols) {
                                drawRect(
                                    color = todayTint,
                                    topLeft = Offset(colLefts[todayDayIndex], 0f),
                                    size = androidx.compose.ui.geometry.Size(colWidths[todayDayIndex], size.height),
                                )
                            }
                            for (c in 1 until cols) {
                                drawLine(
                                    color = gridLineColor,
                                    start = Offset(colLefts[c], 0f),
                                    end = Offset(colLefts[c], size.height),
                                    strokeWidth = strokePx,
                                )
                            }
                            for (r in 1 until sections.size) {
                                drawLine(
                                    color = gridLineColor,
                                    start = Offset(0f, r * rowH),
                                    end = Offset(size.width, r * rowH),
                                    strokeWidth = strokePx,
                                )
                            }
                        }

                        // Course cards layer
                        Layout(
                            content = {
                                renderedEntries.forEach { (cluster, bounds) ->
                                    CourseClusterCard(
                                        cluster = cluster,
                                        palette = resolvedPalette,
                                        opacity = settings.cardOpacity,
                                        backdrop = canvasBg,
                                        isDark = isDark,
                                        cornerRadius = cornerRadius,
                                        rowSpan = (bounds.second - bounds.first).coerceAtLeast(1),
                                        onClick = { onClusterClick(cluster) },
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxSize(),
                        ) { measurables, constraints ->
                            val cols = 7
                            val colWidths = FloatArray(cols) { constraints.maxWidth * (colWeights[it] / totalWeight) }
                            val colLefts = FloatArray(cols + 1)
                            for (c in 0 until cols) {
                                colLefts[c + 1] = colLefts[c] + colWidths[c]
                            }
                            val rowH = constraints.maxHeight / sections.size.coerceAtLeast(1).toFloat()
                            val placeables = measurables.mapIndexed { idx, measurable ->
                                val (cluster, bounds) = renderedEntries[idx]
                                val dayIdx = (cluster.dayOfWeek - 1).coerceIn(0, cols - 1)
                                val rowSpan = (bounds.second - bounds.first).coerceAtLeast(1)
                                measurable.measure(
                                    Constraints.fixed(
                                        width = colWidths[dayIdx].roundToInt().coerceAtLeast(1),
                                        height = (rowSpan * rowH).roundToInt().coerceAtLeast(1),
                                    ),
                                )
                            }
                            layout(constraints.maxWidth, constraints.maxHeight) {
                                placeables.forEachIndexed { idx, placeable ->
                                    val (cluster, bounds) = renderedEntries[idx]
                                    val dayIdx = (cluster.dayOfWeek - 1).coerceIn(0, cols - 1)
                                    val x = colLefts[dayIdx]
                                        .roundToInt()
                                        .coerceIn(0, constraints.maxWidth)
                                    val y = (bounds.first * rowH)
                                        .roundToInt()
                                        .coerceIn(0, constraints.maxHeight)
                                    placeable.placeRelative(x, y)
                                }
                            }
                        }

                        // Overlay current-time indicator drawn ABOVE course cards (never hidden behind cards or clipped on Monday)
                        if (todayDayIndex in 0..6 && currentTimeRow != null) {
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                val cols = 7
                                val colWidths = FloatArray(cols) { size.width * (colWeights[it] / totalWeight) }
                                val colLefts = FloatArray(cols + 1)
                                for (c in 0 until cols) {
                                    colLefts[c + 1] = colLefts[c] + colWidths[c]
                                }
                                val rowH = size.height / sections.size.coerceAtLeast(1)
                                val y = currentTimeRow * rowH
                                val startX = colLefts[todayDayIndex]
                                val endX = colLefts[todayDayIndex + 1]
                                val dotX = if (todayDayIndex == 0) startX + dotInsetPx else startX
                                drawLine(
                                    color = indicatorColor,
                                    start = Offset(startX, y),
                                    end = Offset(endX, y),
                                    strokeWidth = hairlinePx,
                                )
                                drawCircle(
                                    color = indicatorColor,
                                    radius = dotInsetPx,
                                    center = Offset(dotX, y),
                                )
                            }
                        }
                    }
                }

                // Bottom clearance so evening courses scroll cleanly above the floating capsule bar
                Spacer(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(navBarBottomPadding + FLOATING_NAV_BAR_CLEARANCE + 24.dp),
                )
            }
        }
    }
}

@Composable
private fun CourseClusterCard(
    cluster: CourseSlotCluster,
    palette: ResolvedPalette,
    opacity: Float,
    backdrop: Color,
    isDark: Boolean,
    cornerRadius: Dp,
    rowSpan: Int,
    onClick: () -> Unit,
) {
    val primary = cluster.courses.first()
    val bg = resolveCourseColor(primary.name, palette, opacity)
    val textColor = resolveBlendedTextColor(background = bg, backdrop = backdrop)
    val extraCount = cluster.courses.size - 1
    val isLab = primary.source == CourseSource.LAB
    val isCompact = rowSpan <= 1
    val isTall = rowSpan >= 3
    val cardShape = SquircleShape(cornerRadius)
    val hasBottomBadges = isLab || extraCount > 0
    val showTeacher = primary.teacher.isNotBlank() && when {
        isTall -> true
        rowSpan == 2 -> !hasBottomBadges && primary.name.length <= 8
        else -> false
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(1.5.dp)
            .bounceClickable(scaleDown = 0.955f, haptic = true, onClick = onClick)
            .clip(cardShape)
            .background(bg)
            .border(
                width = 0.5.dp,
                color = Color.White.copy(alpha = if (isDark) 0.14f else 0.24f),
                shape = cardShape,
            )
            .padding(
                horizontal = if (isCompact) 3.dp else 3.5.dp,
                vertical = if (isCompact) 2.5.dp else 4.dp,
            ),
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(if (isCompact) 1.dp else 2.dp)) {
                Text(
                    text = primary.name,
                    color = textColor,
                    style = TextStyle(
                        fontSize = when {
                            isCompact -> 10.sp
                            isTall -> 11.5.sp
                            else -> 11.sp
                        },
                        lineHeight = when {
                            isCompact -> 11.5.sp
                            isTall -> 13.5.sp
                            else -> 13.sp
                        },
                        fontWeight = FontWeight.SemiBold,
                        platformStyle = PlatformTextStyle(includeFontPadding = false),
                    ),
                    maxLines = when {
                        isCompact -> 2
                        isTall -> 5
                        else -> 4
                    },
                    overflow = TextOverflow.Ellipsis,
                )
                if (primary.room.isNotBlank() && (!isCompact || !hasBottomBadges)) {
                    Text(
                        text = "@${primary.room}",
                        color = textColor.copy(alpha = 0.90f),
                        style = TextStyle(
                            fontSize = if (isCompact) 8.5.sp else 9.5.sp,
                            lineHeight = when {
                                isCompact -> 10.sp
                                isTall -> 12.sp
                                else -> 11.5.sp
                            },
                            fontWeight = FontWeight.Medium,
                            platformStyle = PlatformTextStyle(includeFontPadding = false),
                        ),
                        maxLines = if (isCompact) 1 else 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (showTeacher) {
                    Text(
                        text = primary.teacher,
                        color = textColor.copy(alpha = if (isTall) 0.84f else 0.80f),
                        style = TextStyle(
                            fontSize = if (isTall) 9.sp else 8.5.sp,
                            lineHeight = if (isTall) 11.sp else 10.sp,
                            platformStyle = PlatformTextStyle(includeFontPadding = false),
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (hasBottomBadges) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(2.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (isLab) {
                        Surface(
                            color = Color.Black.copy(alpha = 0.26f),
                            shape = SquircleShape(4.dp),
                        ) {
                            Text(
                                text = "实验",
                                color = Color.White,
                                style = TextStyle(
                                    fontSize = 8.sp,
                                    lineHeight = 9.sp,
                                    fontWeight = FontWeight.Medium,
                                    platformStyle = PlatformTextStyle(includeFontPadding = false),
                                ),
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 3.dp, vertical = 1.5.dp),
                            )
                        }
                    }
                    if (extraCount > 0) {
                        Surface(
                            color = Color(0xFFFF3B30),
                            shape = SquircleShape(4.dp),
                        ) {
                            Text(
                                text = "+$extraCount",
                                color = Color.White,
                                style = TextStyle(
                                    fontSize = 8.sp,
                                    lineHeight = 9.sp,
                                    fontWeight = FontWeight.Bold,
                                    platformStyle = PlatformTextStyle(includeFontPadding = false),
                                ),
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 3.dp, vertical = 1.5.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
