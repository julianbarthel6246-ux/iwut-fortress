package dev.iwut.fortress.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.iwut.fortress.data.CourseEntity
import kotlin.math.roundToInt

private val CARD_PALETTE = listOf(
    Color(0xFF1E3A5F),
    Color(0xFF1F4E46),
    Color(0xFF4A305D),
    Color(0xFF5C3A21),
    Color(0xFF2C3E50),
)

@Composable
fun ScheduleGrid(
    courses: List<CourseEntity>,
    currentWeek: Int,
    modifier: Modifier = Modifier,
) {
    val active = courses.filter {
        currentWeek in it.weekStart..it.weekEnd &&
            it.dayOfWeek in 1..7 &&
            it.sectionStart in 1..16 &&
            it.sectionEnd in it.sectionStart..16
    }
    val totalRows = maxOf(13, active.maxOfOrNull { it.sectionEnd } ?: 13)
    val gridLineColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)

    Box(modifier = modifier.fillMaxSize()) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cols = 7
            val colW = size.width / cols
            val rowH = size.height / totalRows
            for (c in 1 until cols) {
                drawLine(gridLineColor, Offset(c * colW, 0f), Offset(c * colW, size.height), 1f)
            }
            for (r in 1 until totalRows) {
                drawLine(gridLineColor, Offset(0f, r * rowH), Offset(size.width, r * rowH), 1f)
            }
        }

        Layout(
            content = {
                active.forEach { course ->
                    val bg = CARD_PALETTE[course.name.hashCode().and(0x7fffffff) % CARD_PALETTE.size]
                    Box(
                        modifier = Modifier
                            .padding(2.dp)
                            .background(bg, RoundedCornerShape(8.dp))
                            .padding(4.dp),
                    ) {
                        Text(
                            text = "${course.name}\n${course.room}",
                            color = Color.White,
                            fontSize = 11.sp,
                            lineHeight = 13.sp,
                            fontWeight = FontWeight.Medium,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            },
            modifier = Modifier.fillMaxSize(),
        ) { measurables, constraints ->
            val colW = constraints.maxWidth / 7f
            val rowH = constraints.maxHeight / totalRows.toFloat()
            val placeables = measurables.mapIndexed { idx, measurable ->
                val c = active[idx]
                val span = (c.sectionEnd - c.sectionStart + 1).coerceAtLeast(1)
                measurable.measure(
                    Constraints.fixed(
                        width = colW.roundToInt().coerceAtLeast(1),
                        height = (span * rowH).roundToInt().coerceAtLeast(1),
                    ),
                )
            }
            layout(constraints.maxWidth, constraints.maxHeight) {
                placeables.forEachIndexed { idx, placeable ->
                    val c = active[idx]
                    val x = ((c.dayOfWeek - 1) * colW).roundToInt().coerceIn(0, constraints.maxWidth)
                    val y = ((c.sectionStart - 1) * rowH).roundToInt().coerceIn(0, constraints.maxHeight)
                    placeable.placeRelative(x, y)
                }
            }
        }
    }
}
