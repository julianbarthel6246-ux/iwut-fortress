package dev.iwut.fortress.ui.campus

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.iwut.fortress.data.ExamEntity
import dev.iwut.fortress.notification.CampusTime
import dev.iwut.fortress.notification.ExamStatus
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExamsScreen(
    uiState: CampusUiState,
    onBack: () -> Unit,
    onSyncExams: () -> Unit,
    onSubmitSmsCode: (String) -> Unit,
    onCancelSmsChallenge: () -> Unit,
    onClearSyncState: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var showUnarranged by remember { mutableStateOf(false) }

    LaunchedEffect(uiState.exams) {
        while (true) {
            val current = System.currentTimeMillis()
            nowMs = current
            val hasImminent = uiState.exams.any { exam ->
                val startMs = CampusTime.parseExamTimestampMs(exam.startAt)
                startMs != null && startMs > current && startMs - current <= CampusTime.HOUR_MS
            }
            delay(if (hasImminent) 1_000L else 30_000L)
        }
    }

    val arrangedExams = remember(uiState.exams, nowMs) {
        uiState.exams
            .filter { it.arranged }
            .sortedWith(
                compareBy<ExamEntity> { exam ->
                    when (CampusTime.examStatus(exam.rawStatus, exam.startAt, exam.endAt, nowMs)) {
                        ExamStatus.ONGOING -> 0
                        ExamStatus.UPCOMING -> 1
                        ExamStatus.UNKNOWN -> 2
                        ExamStatus.FINISHED -> 3
                    }
                }.thenBy { CampusTime.parseExamTimestampMs(it.startAt) ?: Long.MAX_VALUE },
            )
    }
    val unarrangedExams = remember(uiState.exams) {
        uiState.exams.filter { !it.arranged }
    }
    val isSyncing = uiState.syncState is CampusSyncState.Loading

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        TopAppBar(
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
                }
            },
            title = { Text("考试安排与倒计时") },
            actions = {
                IconButton(onClick = onSyncExams, enabled = !isSyncing) {
                    if (isSyncing) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Rounded.Sync, contentDescription = "同步考试")
                    }
                }
            },
        )

        CampusSyncBanner(
            syncState = uiState.syncState,
            onDismiss = onClearSyncState,
            modifier = Modifier.padding(horizontal = 16.dp),
        )

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (arrangedExams.isEmpty() && unarrangedExams.isEmpty()) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text("暂无考试安排", style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = if (uiState.profile == null) {
                                    "请先绑定智慧理工大账号，再点击右上角同步。"
                                } else {
                                    "点击右上角同步按钮获取最新考试日程。"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            } else {
                items(arrangedExams, key = { it.id }) { exam ->
                    ExamCard(exam = exam, nowMs = nowMs)
                }

                if (unarrangedExams.isNotEmpty()) {
                    item(key = "unarranged-header") {
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showUnarranged = !showUnarranged },
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            ),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "尚未安排考试（${unarrangedExams.size}）",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Medium,
                                )
                                Icon(
                                    imageVector = if (showUnarranged) {
                                        Icons.Rounded.ExpandLess
                                    } else {
                                        Icons.Rounded.ExpandMore
                                    },
                                    contentDescription = if (showUnarranged) "收起" else "展开",
                                )
                            }
                        }
                    }
                    if (showUnarranged) {
                        items(unarrangedExams, key = { "u-${it.id}" }) { exam ->
                            UnarrangedExamCard(exam = exam)
                        }
                    }
                }
            }
        }
    }

    val challenge = uiState.syncState as? CampusSyncState.SmsChallenge
    if (challenge != null) {
        CampusSmsChallengeDialog(
            challenge = challenge,
            onSubmit = onSubmitSmsCode,
            onDismiss = onCancelSmsChallenge,
        )
    }
}

@Composable
private fun ExamCard(exam: ExamEntity, nowMs: Long) {
    val status = CampusTime.examStatus(exam.rawStatus, exam.startAt, exam.endAt, nowMs)
    val (statusLabel, badgeBg, badgeFg) = when (status) {
        ExamStatus.UPCOMING -> Triple(
            "未开始",
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer,
        )
        ExamStatus.ONGOING -> Triple(
            "进行中",
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer,
        )
        ExamStatus.FINISHED -> Triple(
            "已结束",
            MaterialTheme.colorScheme.surfaceVariant,
            MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ExamStatus.UNKNOWN -> Triple(
            "待确认",
            MaterialTheme.colorScheme.surfaceVariant,
            MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    val countdownText = formatExamCountdown(exam, status, nowMs)

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = exam.courseName.ifBlank { "未命名考试" },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp),
                )
                Surface(
                    color = badgeBg,
                    shape = RoundedCornerShape(8.dp),
                ) {
                    Text(
                        text = statusLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = badgeFg,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }

            if (countdownText != null) {
                Text(
                    text = countdownText,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = when (status) {
                        ExamStatus.ONGOING -> MaterialTheme.colorScheme.secondary
                        ExamStatus.UPCOMING -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }

            val timeLine = buildString {
                if (exam.date.isNotBlank()) append(exam.date)
                val range = listOf(exam.startTime, exam.endTime)
                    .filter { it.isNotBlank() }
                    .joinToString("-")
                if (range.isNotEmpty()) {
                    if (isNotEmpty()) append(" · ")
                    append(range)
                }
            }
            if (timeLine.isNotEmpty()) {
                Text(
                    text = "时间：$timeLine",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            if (exam.location.isNotBlank() || exam.seat.isNotBlank()) {
                val placeText = buildList {
                    if (exam.location.isNotBlank()) add(exam.location)
                    if (exam.seat.isNotBlank()) add("座位 ${exam.seat}")
                }.joinToString(" · ")
                Text(
                    text = "地点：$placeText",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (exam.teacher.isNotBlank()) {
                Text(
                    text = "教师：${exam.teacher}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (exam.description.isNotBlank()) {
                Text(
                    text = exam.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun UnarrangedExamCard(exam: ExamEntity) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = exam.courseName.ifBlank { "未命名科目" },
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
            )
            val meta = buildList {
                if (exam.courseCode.isNotBlank()) add(exam.courseCode)
                if (exam.teacher.isNotBlank()) add(exam.teacher)
                if (exam.description.isNotBlank()) add(exam.description)
            }.joinToString(" · ")
            if (meta.isNotEmpty()) {
                Text(
                    text = meta,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun formatExamCountdown(exam: ExamEntity, status: ExamStatus, nowMs: Long): String? {
    return when (status) {
        ExamStatus.UPCOMING -> {
            val startMs = CampusTime.parseExamTimestampMs(exam.startAt) ?: return null
            val diffMs = startMs - nowMs
            if (diffMs <= 0L) "即将开考" else "距开考 ${formatDurationZh(diffMs)}"
        }
        ExamStatus.ONGOING -> {
            val endMs = CampusTime.parseExamTimestampMs(exam.endAt) ?: return "考试进行中"
            val diffMs = endMs - nowMs
            if (diffMs <= 0L) "即将结束" else "距结束 ${formatDurationZh(diffMs)}"
        }
        ExamStatus.FINISHED -> "已结束"
        ExamStatus.UNKNOWN -> null
    }
}

private fun formatDurationZh(durationMs: Long): String {
    val totalMinutes = (durationMs / 60_000L).coerceAtLeast(0L)
    val days = totalMinutes / (24L * 60L)
    val hours = (totalMinutes % (24L * 60L)) / 60L
    val minutes = totalMinutes % 60L
    return when {
        days > 0L -> "${days}天 ${hours}小时 ${minutes}分"
        hours > 0L -> "${hours}小时 ${minutes}分"
        durationMs < 60_000L -> "${(durationMs / 1_000L).coerceAtLeast(1L)}秒"
        else -> "${minutes}分钟"
    }
}
