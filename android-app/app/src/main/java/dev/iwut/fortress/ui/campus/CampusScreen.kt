package dev.iwut.fortress.ui.campus

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.EventNote
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.AccountBalance
import androidx.compose.material.icons.rounded.AccountBalanceWallet
import androidx.compose.material.icons.rounded.Assessment
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CalendarToday
import androidx.compose.material.icons.rounded.MeetingRoom
import androidx.compose.material.icons.rounded.Newspaper
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.NotificationsPaused
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.School
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Widgets
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WorkspacePremium
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.iwut.fortress.ui.components.FLOATING_NAV_BAR_CLEARANCE
import dev.iwut.fortress.ui.components.SquircleShape
import dev.iwut.fortress.ui.components.bounceClickable
import dev.iwut.fortress.ui.components.staggeredEntrance
import dev.iwut.fortress.wlan.WlanRunState

private data class FunctionGridItem(
    val label: String,
    val icon: ImageVector,
    val color: Color,
    val showBadgeDot: Boolean = false,
    val isLoading: Boolean = false,
    val onClick: () -> Unit,
)

@Composable
fun CampusScreen(
    uiState: CampusUiState,
    onConnectWlan: () -> Unit,
    onOpenWlanCredentials: () -> Unit,
    onOpenBindAccount: () -> Unit,
    onOpenGrades: () -> Unit,
    onOpenExams: () -> Unit,
    onOpenNotifications: () -> Unit,
    onOpenAppearance: () -> Unit,
    onOpenReminders: () -> Unit,
    onOpenCalendarWidget: () -> Unit,
    onOpenScanner: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    var portalNotice by remember { mutableStateOf<String?>(null) }

    fun openPortalUrl(url: String) {
        val opened = OfficialPortals.openPortal(context, url)
        portalNotice = if (opened) null else "无法打开该链接，请检查系统浏览器设置"
    }

    val academicItems = buildList {
        if (uiState.showGradesEntry) {
            add(
                FunctionGridItem(
                    label = "成绩查询",
                    icon = Icons.Rounded.Assessment,
                    color = Color(0xFF3B82F6),
                    onClick = onOpenGrades,
                ),
            )
        }
        add(
            FunctionGridItem(
                label = "考试安排",
                icon = Icons.AutoMirrored.Rounded.EventNote,
                color = Color(0xFFF59E0B),
                onClick = onOpenExams,
            ),
        )
        add(
            FunctionGridItem(
                label = "校园通知",
                icon = Icons.Rounded.Notifications,
                color = Color(0xFFEF4444),
                showBadgeDot = uiState.unreadNotificationCount > 0,
                onClick = onOpenNotifications,
            ),
        )
        add(
            FunctionGridItem(
                label = "校园网认证",
                icon = Icons.Rounded.Wifi,
                color = Color(0xFF10B981),
                isLoading = uiState.wlanState == WlanRunState.Connecting,
                onClick = {
                    if (uiState.wlanState == WlanRunState.MissingCredentials) {
                        onOpenWlanCredentials()
                    } else {
                        onConnectWlan()
                    }
                },
            ),
        )
    }

    val portalItems = remember {
        val primaryStyles = mapOf(
            "zhlgd" to (Icons.Rounded.AccountBalance to Color(0xFF007AFF)),
            "jwxt" to (Icons.Rounded.School to Color(0xFF34C759)),
            "yjsgl" to (Icons.Rounded.WorkspacePremium to Color(0xFFAF52DE)),
            "syjx" to (Icons.Rounded.Science to Color(0xFFFF9500)),
        )
        val lifeStyles = mapOf(
            "ic_booking" to ("IC 空间" to (Icons.Rounded.MeetingRoom to Color(0xFF0EA5E9))),
            "dorm_electricity" to ("宿舍电费" to (Icons.Rounded.Bolt to Color(0xFFF59E0B))),
            "campus_net_pay" to ("网费缴纳" to (Icons.Rounded.AccountBalanceWallet to Color(0xFF10B981))),
            "whut_news" to ("校园新闻" to (Icons.Rounded.Newspaper to Color(0xFFEF4444))),
        )
        buildList {
            OfficialPortals.CAMPUS_PORTALS.forEach { portal ->
                val (icon, color) = primaryStyles[portal.id]
                    ?: (Icons.Rounded.AccountBalance to Color(0xFF007AFF))
                add(
                    FunctionGridItem(
                        label = portal.title,
                        icon = icon,
                        color = color,
                        onClick = { openPortalUrl(portal.url) },
                    ),
                )
            }
            OfficialPortals.ALL.forEach { portal ->
                val style = lifeStyles[portal.id]
                val label = style?.first ?: portal.title
                val icon = style?.second?.first ?: Icons.Rounded.Newspaper
                val color = style?.second?.second ?: Color(0xFF007AFF)
                add(
                    FunctionGridItem(
                        label = label,
                        icon = icon,
                        color = color,
                        onClick = { openPortalUrl(portal.url) },
                    ),
                )
            }
        }
    }

    val utilityItems = listOf(
        FunctionGridItem(
            label = "外观与配色",
            icon = Icons.Rounded.Palette,
            color = Color(0xFF5856D6),
            onClick = onOpenAppearance,
        ),
        FunctionGridItem(
            label = "提醒与勿扰",
            icon = Icons.Rounded.NotificationsPaused,
            color = Color(0xFFFF9500),
            onClick = onOpenReminders,
        ),
        FunctionGridItem(
            label = "日历同步",
            icon = Icons.Rounded.CalendarToday,
            color = Color(0xFF34C759),
            onClick = onOpenCalendarWidget,
        ),
        FunctionGridItem(
            label = "桌面小组件",
            icon = Icons.Rounded.Widgets,
            color = Color(0xFF0EA5E9),
            onClick = onOpenCalendarWidget,
        ),
        FunctionGridItem(
            label = "扫一扫",
            icon = Icons.Rounded.QrCodeScanner,
            color = Color(0xFFEC4899),
            onClick = onOpenScanner,
        ),
    )

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = "功能",
                fontSize = 30.sp,
                lineHeight = 36.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                text = "校园服务与常用工具",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        HorizontalDivider(
            thickness = 0.5.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.75f),
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 16.dp,
                bottom = navBarBottom + FLOATING_NAV_BAR_CLEARANCE + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (uiState.profile == null) {
                item(key = "unbound-card") {
                    UnboundPromptCard(
                        isDark = isDark,
                        onClick = onOpenBindAccount,
                        modifier = Modifier.staggeredEntrance(0, key = "campus-unbound"),
                    )
                }
            }

            if (uiState.wlanState != WlanRunState.Idle || portalNotice != null) {
                item(key = "status-strip") {
                    val isWlanMissing = uiState.wlanState == WlanRunState.MissingCredentials
                    val isError = portalNotice != null ||
                        uiState.wlanState == WlanRunState.AuthFailed ||
                        uiState.wlanState == WlanRunState.NetworkError ||
                        uiState.wlanState == WlanRunState.NotOnWifi ||
                        isWlanMissing
                    val message = portalNotice ?: "校园网：${uiState.wlanState.subtitle}"
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = SquircleShape(14.dp),
                        color = if (isError) {
                            MaterialTheme.colorScheme.errorContainer
                        } else {
                            MaterialTheme.colorScheme.secondaryContainer
                        },
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = message,
                                fontSize = 13.sp,
                                color = if (isError) {
                                    MaterialTheme.colorScheme.onErrorContainer
                                } else {
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                },
                                modifier = Modifier.weight(1f),
                            )
                            if (isWlanMissing && portalNotice == null) {
                                TextButton(onClick = onOpenWlanCredentials) {
                                    Text("去设置")
                                }
                            } else if (portalNotice != null) {
                                TextButton(onClick = { portalNotice = null }) {
                                    Text("关闭")
                                }
                            }
                        }
                    }
                }
            }

            item(key = "section-academic") {
                FunctionSectionCard(
                    title = "学业服务",
                    items = academicItems,
                    isDark = isDark,
                    modifier = Modifier.staggeredEntrance(1, key = "campus-academic"),
                )
            }

            item(key = "section-portals") {
                FunctionSectionCard(
                    title = "校园门户",
                    items = portalItems,
                    isDark = isDark,
                    modifier = Modifier.staggeredEntrance(2, key = "campus-portals"),
                )
            }

            item(key = "section-utilities") {
                FunctionSectionCard(
                    title = "实用工具",
                    items = utilityItems,
                    isDark = isDark,
                    modifier = Modifier.staggeredEntrance(3, key = "campus-utilities"),
                )
            }
        }
    }
}

@Composable
private fun UnboundPromptCard(
    isDark: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent = MaterialTheme.colorScheme.primary
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .bounceClickable(scaleDown = 0.97f, onClick = onClick),
        shape = SquircleShape(18.dp),
        color = if (isDark) Color(0xFF1A273A) else Color(0xFFEFF6FF),
        border = BorderStroke(
            width = 0.8.dp,
            color = accent.copy(alpha = if (isDark) 0.35f else 0.22f),
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(SquircleShape(12.dp))
                    .background(accent.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.PersonAdd,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(20.dp),
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "绑定智慧理工大账号",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "同步课表、成绩与考试安排",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Surface(
                shape = CircleShape,
                color = accent,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "去绑定",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                    )
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun FunctionSectionCard(
    title: String,
    items: List<FunctionGridItem>,
    isDark: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = title,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 6.dp),
        )
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = SquircleShape(18.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(
                width = 0.6.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f),
            ),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                items.chunked(4).forEach { rowItems ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                    ) {
                        rowItems.forEach { item ->
                            FunctionGridTile(
                                item = item,
                                isDark = isDark,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        repeat(4 - rowItems.size) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FunctionGridTile(
    item: FunctionGridItem,
    isDark: Boolean,
    modifier: Modifier = Modifier,
) {
    val tileTintAlpha = if (isDark) 0.22f else 0.13f

    Column(
        modifier = modifier
            .bounceClickable(scaleDown = 0.91f, onClick = item.onClick)
            .padding(vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(SquircleShape(15.dp))
                    .background(item.color.copy(alpha = tileTintAlpha)),
                contentAlignment = Alignment.Center,
            ) {
                if (item.isLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                        color = item.color,
                    )
                } else {
                    Icon(
                        imageVector = item.icon,
                        contentDescription = item.label,
                        tint = item.color,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
            if (item.showBadgeDot) {
                val pulse = rememberInfiniteTransition(label = "campusBadgePulse")
                val dotScale by pulse.animateFloat(
                    initialValue = 1f,
                    targetValue = 1.24f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(durationMillis = 900),
                        repeatMode = RepeatMode.Reverse,
                    ),
                    label = "campusDotScale",
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .graphicsLayer {
                            scaleX = dotScale
                            scaleY = dotScale
                        }
                        .size(11.dp)
                        .clip(CircleShape)
                        .background(Color(0xFFEF4444))
                        .border(1.5.dp, MaterialTheme.colorScheme.surface, CircleShape),
                )
            }
        }
        Spacer(modifier = Modifier.height(7.dp))
        Text(
            text = item.label,
            fontSize = 11.5.sp,
            lineHeight = 14.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
