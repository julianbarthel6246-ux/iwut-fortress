package dev.iwut.fortress.ui.campus

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.iwut.fortress.data.GradeEntity
import dev.iwut.fortress.ui.components.AnimatedSyncIcon
import dev.iwut.fortress.ui.components.AppleSubScreenScaffold
import dev.iwut.fortress.ui.components.FortressBottomSheet
import dev.iwut.fortress.ui.components.RollingCounterText
import dev.iwut.fortress.ui.components.SquircleShape
import dev.iwut.fortress.ui.components.StatusBanner
import dev.iwut.fortress.ui.components.bounceClickable
import dev.iwut.fortress.ui.components.staggeredEntrance
import uniffi.iwut_core.GradeSummary
import java.util.Locale

@Composable
fun GradesScreen(
    uiState: CampusUiState,
    onBack: () -> Unit,
    onSyncGrades: () -> Unit,
    onSubmitSmsCode: (String) -> Unit,
    onCancelSmsChallenge: () -> Unit,
    onClearSyncState: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var searchQuery by remember { mutableStateOf("") }
    var selectedTerm by remember { mutableStateOf<String?>(null) }
    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    val terms = remember(uiState.grades) {
        uiState.grades.map { it.term }.filter { it.isNotBlank() }.distinct().sortedDescending()
    }
    val filtered = remember(uiState.grades, searchQuery, selectedTerm) {
        val q = searchQuery.trim().lowercase(Locale.ROOT)
        uiState.grades.filter { g ->
            val termMatch = selectedTerm == null || g.term == selectedTerm
            val queryMatch = q.isEmpty() ||
                g.courseName.lowercase(Locale.ROOT).contains(q) ||
                g.courseCode.lowercase(Locale.ROOT).contains(q) ||
                g.courseNature.lowercase(Locale.ROOT).contains(q)
            termMatch && queryMatch
        }
    }
    val grouped = remember(filtered) {
        filtered.groupBy { it.term.ifBlank { "未分类学期" } }
            .toSortedMap(compareByDescending { it })
    }
    val termSummaryMap = remember(uiState.gradeSummary) {
        uiState.gradeSummary?.terms?.associateBy { it.term }.orEmpty()
    }

    val isSyncing = uiState.syncState is CampusSyncState.Loading

    AppleSubScreenScaffold(
        title = "成绩与绩点",
        onBack = onBack,
        modifier = modifier,
        actions = {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(
                    0.5.dp,
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                ),
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .bounceClickable(enabled = !isSyncing, scaleDown = 0.88f, onClick = onSyncGrades),
            ) {
                androidx.compose.foundation.layout.Box(contentAlignment = Alignment.Center) {
                    AnimatedSyncIcon(
                        isSyncing = isSyncing,
                        contentDescription = "同步成绩",
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(19.dp),
                    )
                }
            }
        },
    ) {
        CampusSyncBanner(
            syncState = uiState.syncState,
            onDismiss = onClearSyncState,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        )

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .imePadding(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 12.dp,
                bottom = navBarBottom + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "grades-summary") {
                GradeSummaryCard(
                    summary = uiState.gradeSummary,
                    hasProfile = uiState.profile != null,
                    isSyncing = isSyncing,
                    onSync = onSyncGrades,
                    modifier = Modifier.staggeredEntrance(0, key = "grades-summary"),
                )
            }

            if (uiState.grades.isNotEmpty()) {
                item {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("搜索课程名、代码或性质") },
                        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = { searchQuery = "" }) {
                                    Icon(Icons.Rounded.Close, contentDescription = "清空搜索")
                                }
                            }
                        },
                        singleLine = true,
                        shape = SquircleShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                if (terms.size > 1) {
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilterChip(
                                selected = selectedTerm == null,
                                onClick = { selectedTerm = null },
                                label = { Text("全部学期", maxLines = 1, softWrap = false) },
                            )
                            terms.forEach { term ->
                                FilterChip(
                                    selected = selectedTerm == term,
                                    onClick = { selectedTerm = term },
                                    label = { Text(term, maxLines = 1, softWrap = false) },
                                )
                            }
                        }
                    }
                }
            }

            if (grouped.isEmpty()) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = SquircleShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = if (uiState.grades.isEmpty()) "暂无本地成绩记录" else "没有匹配的课程成绩",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                text = if (uiState.profile == null) {
                                    "请先绑定本科智慧理工大账号，再点击右上角同步。"
                                } else if (uiState.grades.isEmpty()) {
                                    "点击同步按钮获取最新成绩。"
                                } else {
                                    "请尝试调整搜索关键词或学期筛选。"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            } else {
                grouped.forEach { (term, itemsInTerm) ->
                    val termStats = termSummaryMap[term]
                    item(key = "header-$term") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 6.dp, bottom = 2.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = term,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 8.dp),
                            )
                            if (termStats != null) {
                                Text(
                                    text = "GPA ${String.format(Locale.ROOT, "%.3f", termStats.gpa)} · ${String.format(Locale.ROOT, "%.1f", termStats.totalCredits)} 学分",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }

                    items(itemsInTerm, key = { it.id }) { grade ->
                        GradeCourseCard(
                            grade = grade,
                            modifier = Modifier.animateItem(),
                        )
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
private fun GradeSummaryCard(
    summary: GradeSummary?,
    hasProfile: Boolean,
    isSyncing: Boolean,
    onSync: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize(spring(dampingRatio = 0.82f, stiffness = 420f)),
        shape = SquircleShape(18.dp),
        border = BorderStroke(
            0.5.dp,
            MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
        ),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp),
                ) {
                    Text(
                        text = "理工大五分制绩点",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                        maxLines = 1,
                        softWrap = false,
                    )
                    RollingCounterText(
                        text = summary?.let { String.format(Locale.ROOT, "%.3f", it.overallGpa) } ?: "--",
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
                Button(
                    onClick = onSync,
                    enabled = !isSyncing && hasProfile,
                    shape = SquircleShape(12.dp),
                ) {
                    Text(
                        text = if (isSyncing) "同步中…" else "同步成绩",
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                SummaryMetric(
                    label = "加权平均分",
                    value = summary?.let { String.format(Locale.ROOT, "%.2f", it.weightedAverage) } ?: "--",
                )
                SummaryMetric(
                    label = "总学分",
                    value = summary?.let { String.format(Locale.ROOT, "%.1f", it.totalCredits) } ?: "--",
                )
                SummaryMetric(
                    label = "课程数",
                    value = summary?.courseCount?.toString() ?: "0",
                )
            }
        }
    }
}

@Composable
private fun SummaryMetric(label: String, value: String) {
    Column {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.75f),
            maxLines = 1,
            softWrap = false,
        )
        RollingCounterText(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GradeCourseCard(
    grade: GradeEntity,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = SquircleShape(16.dp),
        border = BorderStroke(
            0.5.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.50f),
        ),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 12.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text(
                    text = grade.courseName.ifBlank { "未命名课程" },
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (grade.courseNature.isNotBlank()) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = SquircleShape(6.dp),
                        ) {
                            Text(
                                text = grade.courseNature,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                    if (grade.retakeLabel.isNotBlank()) {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = SquircleShape(6.dp),
                        ) {
                            Text(
                                text = grade.retakeLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                    Text(
                        text = "${grade.credits.ifBlank { "0" }} 学分",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(vertical = 2.dp),
                    )
                }
            }

            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = grade.totalScore.ifBlank { "—" },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    softWrap = false,
                )
                Text(
                    text = grade.gradePoint?.let {
                        "绩点 ${String.format(Locale.ROOT, "%.2f", it)}"
                    } ?: "无绩点",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

@Composable
internal fun CampusSyncBanner(
    syncState: CampusSyncState,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val visible = syncState is CampusSyncState.Success || syncState is CampusSyncState.Error
    val message = when (syncState) {
        is CampusSyncState.Success -> syncState.message
        is CampusSyncState.Error -> syncState.message
        else -> ""
    }
    val isError = syncState is CampusSyncState.Error
    AnimatedVisibility(
        visible = visible,
        enter = expandVertically(spring(dampingRatio = 0.82f, stiffness = 420f)) + fadeIn(tween(150)),
        exit = shrinkVertically(spring(stiffness = 460f)) + fadeOut(tween(120)),
        modifier = modifier,
    ) {
        StatusBanner(
            message = message,
            isError = isError,
            onDismiss = onDismiss,
            modifier = Modifier.padding(bottom = 4.dp),
        )
    }
}

@Composable
internal fun CampusSmsChallengeDialog(
    challenge: CampusSyncState.SmsChallenge,
    onSubmit: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var code by remember(challenge.phoneTail) { mutableStateOf("") }
    FortressBottomSheet(
        title = "短信验证",
        onDismiss = onDismiss,
        scrollable = true,
    ) {
        Text(
            text = "请输入发送至尾号 ${challenge.phoneTail} 手机号的短信验证码。",
            fontSize = 13.5.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        challenge.errorMessage?.let { msg ->
            Text(
                text = msg,
                fontSize = 12.5.sp,
                color = MaterialTheme.colorScheme.error,
            )
        }
        OutlinedTextField(
            value = code,
            onValueChange = { code = it },
            label = { Text("短信验证码") },
            singleLine = true,
            shape = SquircleShape(14.dp),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedButton(
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
                shape = SquircleShape(14.dp),
                onClick = onDismiss,
            ) {
                Text("取消", maxLines = 1, softWrap = false)
            }
            Button(
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
                shape = SquircleShape(14.dp),
                onClick = { onSubmit(code) },
            ) {
                Text("提交验证", maxLines = 1, softWrap = false)
            }
        }
    }
}
