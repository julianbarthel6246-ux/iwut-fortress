package dev.iwut.fortress.ui.campus

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.EventNote
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Assessment
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.iwut.fortress.data.UserProfileEntity
import dev.iwut.fortress.notification.CampusTime
import dev.iwut.fortress.notification.ExamStatus
import dev.iwut.fortress.wlan.WlanRunState
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CampusScreen(
    uiState: CampusUiState,
    onToggleMaskIdentity: () -> Unit,
    onConnectWlan: () -> Unit,
    onOpenWlanCredentials: () -> Unit,
    onOpenGrades: () -> Unit,
    onOpenExams: () -> Unit,
    onOpenNotifications: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var portalNotice by remember { mutableStateOf<String?>(null) }
    val upcomingExamCount = remember(uiState.exams) {
        val nowMs = System.currentTimeMillis()
        uiState.exams.count { exam ->
            exam.arranged && CampusTime.examStatus(
                rawStatus = exam.rawStatus,
                startAt = exam.startAt,
                endAt = exam.endAt,
                nowMs = nowMs,
            ) != ExamStatus.FINISHED
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                Text(
                    text = "校园",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )
            },
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                IdentityHeaderCard(
                    profile = uiState.profile,
                    masked = uiState.settings.hideStudentIdentity,
                    onToggleMask = onToggleMaskIdentity,
                    onBindPromptClick = onOpenWlanCredentials,
                )
            }

            item {
                WlanConnectCard(
                    wlanState = uiState.wlanState,
                    onConnect = onConnectWlan,
                    onManageCredentials = onOpenWlanCredentials,
                )
            }

            item {
                Text(
                    text = "本地教务功能",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }

            if (uiState.showGradesEntry) {
                item {
                    CampusFeatureCard(
                        icon = Icons.Rounded.Assessment,
                        title = "本科成绩与绩点",
                        subtitle = if (uiState.profile == null) {
                            "绑定本科智慧理工大账号后可直连查询"
                        } else {
                            val gpaText = uiState.gradeSummary?.let {
                                "GPA ${String.format(Locale.ROOT, "%.3f", it.overallGpa)} · 共 ${it.courseCount} 门"
                            } ?: "点击同步本科成绩与五分制绩点"
                            gpaText
                        },
                        badgeCount = 0,
                        onClick = onOpenGrades,
                    )
                }
            }

            item {
                CampusFeatureCard(
                    icon = Icons.AutoMirrored.Rounded.EventNote,
                    title = "考试安排与倒计时",
                    subtitle = if (upcomingExamCount > 0) {
                        "未来有 $upcomingExamCount 场未结束考试"
                    } else {
                        "查看考试时间、地点、座位与未安排科目"
                    },
                    badgeCount = upcomingExamCount,
                    onClick = onOpenExams,
                )
            }

            item {
                CampusFeatureCard(
                    icon = Icons.Rounded.NotificationsActive,
                    title = "课表异动通知",
                    subtitle = if (uiState.unreadNotificationCount > 0) {
                        "有 ${uiState.unreadNotificationCount} 条未读课表变更"
                    } else {
                        "调停课与时间地点变更记录"
                    },
                    badgeCount = uiState.unreadNotificationCount,
                    onClick = onOpenNotifications,
                )
            }

            item {
                Column(
                    modifier = Modifier.padding(top = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = "官方直达门户",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = OfficialPortals.SUBTITLE,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    portalNotice?.let { notice ->
                        Text(
                            text = notice,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }

            items(OfficialPortals.ALL, key = { it.id }) { portal ->
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            val opened = OfficialPortals.launchOfficialPortal(context, portal.url)
                            portalNotice = if (opened) null else "无法打开链接（域名校验未通过或缺少浏览器）"
                        },
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = portal.title,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Medium,
                                )
                                if (portal.campusNetworkOnly) {
                                    Surface(
                                        color = MaterialTheme.colorScheme.secondaryContainer,
                                        shape = RoundedCornerShape(6.dp),
                                    ) {
                                        Text(
                                            text = "校园网内",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                        )
                                    }
                                }
                            }
                            Text(
                                text = portal.subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                            contentDescription = "外部打开",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun IdentityHeaderCard(
    profile: UserProfileEntity?,
    masked: Boolean,
    onToggleMask: () -> Unit,
    onBindPromptClick: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
        ),
    ) {
        if (profile == null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "尚未绑定智慧理工大账号",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    Text(
                        text = "凭据仅加密保存在本地硬件密钥库中，可随时一键销毁。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                TextButton(onClick = onBindPromptClick) {
                    Text("去绑定")
                }
            }
        } else {
            val maskText = "****"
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
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (masked) maskText else profile.name.ifBlank { "未知姓名" },
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        val levelLabel = when (profile.academicSystem) {
                            "MASTER" -> "研究生"
                            else -> "本科生"
                        }
                        Text(
                            text = if (masked) {
                                "$maskText · $levelLabel"
                            } else {
                                "${profile.college.ifBlank { "武汉理工大学" }} · ${profile.eduLevel.ifBlank { levelLabel }}"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f),
                        )
                    }
                    IconButton(onClick = onToggleMask) {
                        Icon(
                            imageVector = if (masked) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                            contentDescription = if (masked) "显示身份信息" else "隐藏身份信息",
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    IdentityField(
                        label = "学号",
                        value = if (masked) maskText else profile.studentId.ifBlank { "—" },
                    )
                    IdentityField(
                        label = "校园卡号",
                        value = if (masked) maskText else profile.cardId.ifBlank { "—" },
                    )
                }
            }
        }
    }
}

@Composable
private fun IdentityField(label: String, value: String) {
    Column {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
        )
    }
}

@Composable
private fun WlanConnectCard(
    wlanState: WlanRunState,
    onConnect: () -> Unit,
    onManageCredentials: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                color = if (wlanState.isActive) {
                    MaterialTheme.colorScheme.secondaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceVariant
                },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.size(44.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (wlanState == WlanRunState.Connecting) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Wifi,
                            contentDescription = null,
                            tint = if (wlanState.isActive) {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                }
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "校园网一键认证",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = wlanState.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (wlanState == WlanRunState.AuthFailed || wlanState == WlanRunState.MissingCredentials) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }

            if (wlanState == WlanRunState.MissingCredentials) {
                OutlinedButton(onClick = onManageCredentials) {
                    Text("去设置")
                }
            } else {
                Button(
                    onClick = onConnect,
                    enabled = wlanState != WlanRunState.Connecting,
                ) {
                    Text(if (wlanState == WlanRunState.Connecting) "连接中" else "连接")
                }
            }
        }
    }
}

@Composable
private fun CampusFeatureCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    badgeCount: Int,
    onClick: () -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.size(42.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (badgeCount > 0) {
                Badge {
                    Text(badgeCount.toString())
                }
            }
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
