package dev.iwut.fortress.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.iwut.fortress.data.AppSettingsEntity
import dev.iwut.fortress.data.CourseEntity
import dev.iwut.fortress.data.CourseSource
import dev.iwut.fortress.data.PaletteEntity
import dev.iwut.fortress.notification.CampusTime
import dev.iwut.fortress.ui.schedule.CourseSlotCluster
import dev.iwut.fortress.ui.schedule.buildWeekHeaders
import dev.iwut.fortress.ui.schedule.clusterRowBounds
import dev.iwut.fortress.ui.schedule.currentTimeRowPosition
import dev.iwut.fortress.ui.schedule.groupOverlappingCourses
import dev.iwut.fortress.ui.schedule.resolveCourseColor
import dev.iwut.fortress.ui.schedule.visibleSections
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
    nowMs: Long = System.currentTimeMillis(),
    onClusterClick: (CourseSlotCluster) -> Unit = {},
) {
    val context = LocalContext.current
    val density = LocalDensity.current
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
    val todayDayIndex = remember(headers) { headers.indexOfFirst { it.isToday } }
    val currentTimeRow = remember(sections, nowMs, todayDayIndex) {
        if (todayDayIndex >= 0) currentTimeRowPosition(sections, nowMs) else null
    }

    var wallpaperBitmap by remember(settings.wallpaperUri) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(settings.wallpaperUri) {
        val uriString = settings.wallpaperUri
        wallpaperBitmap = if (uriString.isNullOrBlank()) {
            null
        } else {
            withContext(Dispatchers.IO) { decodeWallpaperBitmap(context, uriString) }
        }
    }

    val gridLineColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
    val todayTint = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.24f)
    val indicatorColor = Color(0xFFD93025)
    val cornerRadius = settings.cardCornerRadiusDp.coerceIn(0f, 24f).dp
    val totalGridHeight = ROW_HEIGHT * sections.size
    val scrollState = rememberScrollState()

    Box(modifier = modifier.fillMaxSize()) {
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
                    .background(MaterialTheme.colorScheme.background.copy(alpha = 0.35f)),
            )
        }

        Column(modifier = Modifier.fillMaxSize()) {
            // Day + exact CST date header row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = if (wallpaperBitmap != null) 0.85f else 1f))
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
                            .clip(RoundedCornerShape(8.dp))
                            .background(
                                if (header.isToday) {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.8f)
                                } else {
                                    Color.Transparent
                                },
                            )
                            .padding(vertical = 3.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = header.shortLabel,
                            fontSize = 11.sp,
                            fontWeight = if (header.isToday) FontWeight.Bold else FontWeight.Medium,
                            color = if (header.isToday) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                        )
                        if (header.dateLabel.isNotEmpty()) {
                            Text(
                                text = header.dateLabel,
                                fontSize = 10.sp,
                                color = if (header.isToday) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                    }
                }
            }

            // Vertically scrollable time axis + 7-column course grid
            Box(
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
                                MaterialTheme.colorScheme.surface.copy(
                                    alpha = if (wallpaperBitmap != null) 0.72f else 0.9f,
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
                    val strokePx = with(density) { 1.dp.toPx() }
                    val hairlinePx = with(density) { 2.dp.toPx() }

                    Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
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
                                        palette = selectedPalette,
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
            }
        }
    }
}

@Composable
private fun CourseClusterCard(
    cluster: CourseSlotCluster,
    palette: PaletteEntity?,
    opacity: Float,
    cornerRadius: androidx.compose.ui.unit.Dp,
    onClick: () -> Unit,
) {
    val primary = cluster.courses.first()
    val bg = resolveCourseColor(primary.name, palette, opacity)
    val textColor = if (bg.copy(alpha = 1f).luminance() > 0.58f) {
        Color(0xFF141B24)
    } else {
        Color.White
    }
    val extraCount = cluster.courses.size - 1
    val isLab = primary.source == CourseSource.LAB

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(2.dp)
            .clip(RoundedCornerShape(cornerRadius))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(4.dp),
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
                            color = Color.Black.copy(alpha = 0.25f),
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
                            color = Color(0xFFB3261E),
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

private fun decodeWallpaperBitmap(context: android.content.Context, uriString: String): Bitmap? =
    runCatching {
        val uri = Uri.parse(uriString)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        } ?: return null
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sampleSize = 1
        while (bounds.outWidth / sampleSize > MAX_WALLPAPER_DIM ||
            bounds.outHeight / sampleSize > MAX_WALLPAPER_DIM
        ) {
            sampleSize *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, opts)
        }
    }.getOrNull()

private const val MAX_WALLPAPER_DIM = 1440
