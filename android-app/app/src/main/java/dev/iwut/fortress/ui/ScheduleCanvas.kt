package dev.iwut.fortress.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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

private val TIME_AXIS_WIDTH = 44.dp
private val ROW_HEIGHT = 60.dp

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
    val resolvedPalette = remember(selectedPalette) {
        ResolvedPalette.from(selectedPalette)
    }
    val todayDayIndex = remember(headers) { headers.indexOfFirst { it.isToday } }
    val currentTimeRow = remember(sections, nowMs, todayDayIndex) {
        if (todayDayIndex >= 0) currentTimeRowPosition(sections, nowMs) else null
    }

    val gridLineColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    val todayTint = MaterialTheme.colorScheme.primary.copy(alpha = if (isDark) 0.07f else 0.04f)
    val indicatorColor = Color(0xFFEF4444)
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
                    .background(canvasBg.copy(alpha = 0.3f)),
            )
        }

        Column(modifier = Modifier.fillMaxSize()) {
            // Day + exact CST date header row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(canvasBg.copy(alpha = if (wallpaperBitmap != null) 0.86f else 1f))
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier.width(TIME_AXIS_WIDTH),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "${currentWeek}周",
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = FontWeight.Medium,
                    )
                }
                headers.forEach { header ->
                    Column(
                        modifier = Modifier
                            .weight(1f)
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
                        )
                        if (header.dateLabel.isNotEmpty()) {
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(
                                        if (header.isToday) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            Color.Transparent
                                        },
                                    )
                                    .padding(horizontal = 6.dp, vertical = 1.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = header.dateLabel,
                                    fontSize = 10.sp,
                                    fontWeight = if (header.isToday) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (header.isToday) {
                                        Color.White
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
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
                    // Left section & time axis
                    Column(
                        modifier = Modifier
                            .width(TIME_AXIS_WIDTH)
                            .fillMaxHeight()
                            .background(
                                canvasBg.copy(
                                    alpha = if (wallpaperBitmap != null) 0.72f else 0.95f,
                                ),
                            ),
                    ) {
                        sections.forEach { sec ->
                            val st = CampusTime.sectionTime(sec)
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(ROW_HEIGHT)
                                    .padding(horizontal = 2.dp),
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text(
                                    text = sec.toString(),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                if (st != null) {
                                    Text(
                                        text = st.start,
                                        fontSize = 9.sp,
                                        lineHeight = 10.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        text = st.end,
                                        fontSize = 9.sp,
                                        lineHeight = 10.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }

                    // 7-day grid canvas + placed course clusters
                    val renderedEntries = remember(clusters, sections) {
                        clusters.mapNotNull { cluster ->
                            val bounds = clusterRowBounds(cluster, sections) ?: return@mapNotNull null
                            cluster to bounds
                        }
                    }
                    val strokePx = with(density) { 0.8.dp.toPx() }
                    val hairlinePx = with(density) { 2.dp.toPx() }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    ) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val cols = 7
                            val colW = size.width / cols
                            val rowH = size.height / sections.size.coerceAtLeast(1)

                            if (todayDayIndex >= 0) {
                                drawRect(
                                    color = todayTint,
                                    topLeft = Offset(todayDayIndex * colW, 0f),
                                    size = androidx.compose.ui.geometry.Size(colW, size.height),
                                )
                            }
                            for (c in 1 until cols) {
                                drawLine(
                                    color = gridLineColor,
                                    start = Offset(c * colW, 0f),
                                    end = Offset(c * colW, size.height),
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
                            if (todayDayIndex >= 0 && currentTimeRow != null) {
                                val y = currentTimeRow * rowH
                                drawLine(
                                    color = indicatorColor,
                                    start = Offset(todayDayIndex * colW, y),
                                    end = Offset((todayDayIndex + 1) * colW, y),
                                    strokeWidth = hairlinePx,
                                )
                                drawCircle(
                                    color = indicatorColor,
                                    radius = hairlinePx * 2f,
                                    center = Offset(todayDayIndex * colW, y),
                                )
                            }
                        }

                        Layout(
                            content = {
                                renderedEntries.forEach { (cluster, _) ->
                                    CourseClusterCard(
                                        cluster = cluster,
                                        palette = resolvedPalette,
                                        opacity = settings.cardOpacity,
                                        cornerRadius = cornerRadius,
                                        onClick = { onClusterClick(cluster) },
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxSize(),
                        ) { measurables, constraints ->
                            val colW = constraints.maxWidth / 7f
                            val rowH = constraints.maxHeight / sections.size.coerceAtLeast(1).toFloat()
                            val placeables = measurables.mapIndexed { idx, measurable ->
                                val (_, bounds) = renderedEntries[idx]
                                val rowSpan = (bounds.second - bounds.first).coerceAtLeast(1)
                                measurable.measure(
                                    Constraints.fixed(
                                        width = colW.roundToInt().coerceAtLeast(1),
                                        height = (rowSpan * rowH).roundToInt().coerceAtLeast(1),
                                    ),
                                )
                            }
                            layout(constraints.maxWidth, constraints.maxHeight) {
                                placeables.forEachIndexed { idx, placeable ->
                                    val (cluster, bounds) = renderedEntries[idx]
                                    val x = ((cluster.dayOfWeek - 1) * colW)
                                        .roundToInt()
                                        .coerceIn(0, constraints.maxWidth)
                                    val y = (bounds.first * rowH)
                                        .roundToInt()
                                        .coerceIn(0, constraints.maxHeight)
                                    placeable.placeRelative(x, y)
                                }
                            }
                        }
                    }
                }

                // Bottom clearance so evening courses scroll cleanly above the floating capsule bar
                Spacer(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .height(FLOATING_NAV_BAR_CLEARANCE + 24.dp),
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
    cornerRadius: Dp,
    onClick: () -> Unit,
) {
    val primary = cluster.courses.first()
    val bg = resolveCourseColor(primary.name, palette, opacity)
    val textColor = if (bg.copy(alpha = 1f).luminance() > 0.58f) {
        Color(0xFF11181C)
    } else {
        Color.White
    }
    val extraCount = cluster.courses.size - 1
    val isLab = primary.source == CourseSource.LAB

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(2.dp)
            .bounceClickable(scaleDown = 0.96f, haptic = false, onClick = onClick)
            .clip(RoundedCornerShape(cornerRadius))
            .background(bg)
            .padding(horizontal = 4.dp, vertical = 5.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(
                    text = primary.name,
                    color = textColor,
                    fontSize = 10.5.sp,
                    lineHeight = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                if (primary.room.isNotBlank()) {
                    Text(
                        text = "@${primary.room}",
                        color = textColor.copy(alpha = 0.9f),
                        fontSize = 9.5.sp,
                        lineHeight = 11.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (isLab || extraCount > 0) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(2.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (isLab) {
                        Surface(
                            color = Color.Black.copy(alpha = 0.22f),
                            shape = RoundedCornerShape(4.dp),
                        ) {
                            Text(
                                text = "实验",
                                color = Color.White,
                                fontSize = 8.sp,
                                lineHeight = 9.sp,
                                modifier = Modifier.padding(horizontal = 3.dp, vertical = 1.dp),
                            )
                        }
                    }
                    if (extraCount > 0) {
                        Surface(
                            color = Color(0xFFEF4444),
                            shape = RoundedCornerShape(4.dp),
                        ) {
                            Text(
                                text = "+$extraCount",
                                color = Color.White,
                                fontSize = 8.sp,
                                lineHeight = 9.sp,
                                fontWeight = FontWeight.Bold,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(horizontal = 3.dp, vertical = 1.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
