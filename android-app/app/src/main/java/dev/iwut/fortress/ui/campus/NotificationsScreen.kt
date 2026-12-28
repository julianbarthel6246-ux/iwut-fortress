package dev.iwut.fortress.ui.campus

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.iwut.fortress.data.AcademicNotificationEntity
import dev.iwut.fortress.notification.CampusTime
import dev.iwut.fortress.ui.components.AppleConfirmSheet
import dev.iwut.fortress.ui.components.AppleSubScreenScaffold
import dev.iwut.fortress.ui.components.SquircleShape
import dev.iwut.fortress.ui.components.bounceClickable
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.format.DateTimeFormatter

private val NOTICE_TIME_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

@Composable
fun NotificationsScreen(
    notifications: List<AcademicNotificationEntity>,
    onBack: () -> Unit,
    onMarkRead: (String) -> Unit,
    onMarkAllRead: () -> Unit,
    onClearAll: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var confirmClear by remember { mutableStateOf(false) }
    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    AppleSubScreenScaffold(
        title = "课表异动通知",
        onBack = onBack,
        modifier = modifier,
        actions = {
            if (notifications.any { !it.isRead }) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(
                        0.5.dp,
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                    ),
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .bounceClickable(scaleDown = 0.88f, onClick = onMarkAllRead),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.DoneAll,
                            contentDescription = "全部已读",
                            modifier = Modifier.size(17.dp),
                        )
                    }
                }
            }
            if (notifications.isNotEmpty()) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(
                        0.5.dp,
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                    ),
                    modifier = Modifier
                        .padding(start = 6.dp)
                        .size(34.dp)
                        .clip(CircleShape)
                        .bounceClickable(scaleDown = 0.88f) { confirmClear = true },
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = "清空通知",
                            modifier = Modifier.size(17.dp),
                        )
                    }
                }
            }
        },
    ) {
        if (notifications.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "暂无课表变更通知",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 12.dp,
                    bottom = navBarBottom + 24.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(notifications, key = { it.id }) { notice ->
                    NotificationCard(
                        notice = notice,
                        modifier = Modifier.animateItem(),
                        onClick = {
                            if (!notice.isRead) {
                                onMarkRead(notice.id)
                            }
                        },
                    )
                }
            }
        }
    }

    if (confirmClear) {
        AppleConfirmSheet(
            title = "清空全部通知",
            description = "确定要删除所有本地课表异动通知记录吗？",
            confirmText = "清空",
            destructive = true,
            onDismiss = { confirmClear = false },
            onConfirm = {
                confirmClear = false
                onClearAll()
            },
        )
    }
}

@Composable
private fun NotificationCard(
    notice: AcademicNotificationEntity,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val timeText = remember(notice.createdAtMs) {
        Instant.ofEpochMilli(notice.createdAtMs)
            .atZone(CampusTime.SHANGHAI_ZONE)
            .format(NOTICE_TIME_FORMATTER)
    }
    val detailLines = remember(notice.detailJson) { parseDetailLines(notice.detailJson) }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .bounceClickable(scaleDown = 0.985f, onClick = onClick),
        shape = SquircleShape(16.dp),
        border = BorderStroke(
            0.5.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
        ),
        colors = CardDefaults.cardColors(
            containerColor = if (notice.isRead) {
                MaterialTheme.colorScheme.surface
            } else {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
            },
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 10.dp),
                ) {
                    AnimatedVisibility(
                        visible = !notice.isRead,
                        enter = expandVertically(spring(stiffness = 460f)) + fadeIn(tween(140)),
                        exit = shrinkVertically(spring(stiffness = 460f)) + fadeOut(tween(120)),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary),
                        )
                    }
                    Text(
                        text = notice.courseName.ifBlank { "课表变动" },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = if (notice.isRead) FontWeight.Medium else FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = timeText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false,
                )
            }
            Text(
                text = notice.summary,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            detailLines.forEach { line ->
                Text(
                    text = line,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

internal fun parseDetailLines(detailJson: String): List<String> = runCatching {
    if (detailJson.isBlank()) return emptyList()
    val items = JSONArray(detailJson)
    buildList {
        for (i in 0 until items.length()) {
            val obj = items.optJSONObject(i) ?: continue
            val prev = if (obj.isNull("previous")) null else obj.optJSONObject("previous")
            val curr = if (obj.isNull("current")) null else obj.optJSONObject("current")
            val prevWeeks = formatDetailWeeks(obj.optJSONArray("previousWeeks"))
            val currWeeks = formatDetailWeeks(obj.optJSONArray("currentWeeks"))
            when {
                prev != null && curr != null -> {
                    add("• 原：${joinDetailParts(prevWeeks, formatDetailMeeting(prev))}")
                    add("• 新：${joinDetailParts(currWeeks, formatDetailMeeting(curr))}")
                }
                prev != null -> add("• 取消：${joinDetailParts(prevWeeks, formatDetailMeeting(prev))}")
                curr != null -> add("• 新增：${joinDetailParts(currWeeks, formatDetailMeeting(curr))}")
            }
        }
    }.take(8)
}.getOrDefault(emptyList())

private fun formatDetailWeeks(weeksArray: JSONArray?): String {
    if (weeksArray == null || weeksArray.length() == 0) return ""
    val weeks = buildList {
        for (i in 0 until weeksArray.length()) {
            val w = weeksArray.optInt(i, -1)
            if (w > 0) add(w)
        }
    }.distinct().sorted()
    if (weeks.isEmpty()) return ""
    val ranges = mutableListOf<Pair<Int, Int>>()
    var start = weeks[0]
    var end = weeks[0]
    for (w in weeks.drop(1)) {
        if (w == end + 1) {
            end = w
        } else {
            ranges += start to end
            start = w
            end = w
        }
    }
    ranges += start to end
    val formatted = ranges.joinToString("、") { (s, e) -> if (s == e) "$s" else "$s-$e" }
    return "第${formatted}周"
}

private fun formatDetailMeeting(meeting: JSONObject): String {
    val day = meeting.optInt("day", 0)
    val dayLabel = CampusTime.dayLabel(day)
    val startTime = meeting.optNonBlankString("startTime")
    val endTime = meeting.optNonBlankString("endTime")
    val slotLabel = if (startTime != null && endTime != null) {
        "$dayLabel $startTime-$endTime"
    } else {
        val secStart = meeting.optInt("sectionStart", 0)
        val secEnd = meeting.optInt("sectionEnd", secStart)
        if (secStart == secEnd) "$dayLabel 第${secStart}节" else "$dayLabel 第${secStart}-${secEnd}节"
    }
    val room = meeting.optNonBlankString("room") ?: "教室待定"
    val teacher = meeting.optNonBlankString("teacher")
    return if (teacher != null) "$slotLabel $room（$teacher）" else "$slotLabel $room"
}

private fun JSONObject.optNonBlankString(key: String): String? =
    if (isNull(key)) null else optString(key).trim().takeIf { it.isNotEmpty() }

private fun joinDetailParts(weeks: String, meeting: String): String =
    if (weeks.isEmpty()) meeting else "$weeks $meeting"
