package dev.iwut.fortress.ui

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.School
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.iwut.fortress.FortressApp
import dev.iwut.fortress.data.CampusRepository
import dev.iwut.fortress.dnd.CourseDndScheduler
import dev.iwut.fortress.notification.CampusTime
import dev.iwut.fortress.notification.ReminderScheduler
import dev.iwut.fortress.sandbox.IsolatedShareParserClient
import dev.iwut.fortress.security.LockState
import dev.iwut.fortress.ui.schedule.ScheduleScreen
import dev.iwut.fortress.ui.schedule.ScheduleViewModel
import dev.iwut.fortress.ui.security.BiometricLockOverlay
import dev.iwut.fortress.widget.WidgetAlarmReceiver
import kotlinx.coroutines.flow.MutableStateFlow

private enum class FortressTab(val label: String, val icon: ImageVector) {
    SCHEDULE("课表", Icons.Rounded.CalendarMonth),
    CAMPUS("校园", Icons.Rounded.School),
    TOOLS("工具", Icons.Rounded.Build),
    SECURITY("安全", Icons.Rounded.Security),
}

class MainActivity : FragmentActivity() {
    private val pendingDeepLinkFlow = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Default FLAG_SECURE immediately before first frame so zero unmasked frame ever renders.
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE,
        )

        captureShareDeepLink(intent)

        val app = application as FortressApp
        setContent {
            FortressTheme {
                FortressRoot(
                    activity = this,
                    app = app,
                    pendingDeepLinkFlow = pendingDeepLinkFlow,
                    onConsumeDeepLink = { pendingDeepLinkFlow.value = null },
                    onApplyFlagSecure = ::applyFlagSecure,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        captureShareDeepLink(intent)
    }

    private fun applyFlagSecure(enabled: Boolean) {
        if (enabled) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    private fun captureShareDeepLink(intent: Intent?) {
        if (intent?.action != Intent.ACTION_VIEW) return
        val uri = intent.data ?: return
        val scheme = uri.scheme?.lowercase() ?: return
        val host = uri.host?.lowercase() ?: return
        if (scheme == "iwut" && host in SHARE_HOSTS) {
            pendingDeepLinkFlow.value = uri.toString()
        }
    }

    companion object {
        private val SHARE_HOSTS = setOf("share", "scan", "import")
    }
}

@Composable
private fun FortressRoot(
    activity: FragmentActivity,
    app: FortressApp,
    pendingDeepLinkFlow: MutableStateFlow<String?>,
    onConsumeDeepLink: () -> Unit,
    onApplyFlagSecure: (Boolean) -> Unit,
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    var repository by remember { mutableStateOf<CampusRepository?>(null) }
    var initError by remember { mutableStateOf<String?>(null) }
    val lockState by app.sessionLock.lockState.collectAsState()
    val pendingDeepLink by pendingDeepLinkFlow.collectAsState()

    LaunchedEffect(Unit) {
        runCatching { app.getRepository() }
            .onSuccess { repository = it }
            .onFailure { err -> initError = err.message ?: "安全存储初始化失败" }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        val loadedRepo = repository
        if (loadedRepo == null) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (initError != null) {
                    Text(
                        text = initError ?: "初始化失败",
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(24.dp),
                    )
                } else {
                    CircularProgressIndicator()
                }
            }
        } else {
            val scheduleViewModel: ScheduleViewModel = viewModel(
                factory = ScheduleViewModel.Factory(
                    repository = loadedRepo,
                    parseShare = { raw -> IsolatedShareParserClient.parse(app, raw) },
                    onScheduleMutated = { courses, exams, settings, termStart ->
                        ReminderScheduler.rescheduleAll(app, courses, exams, settings, termStart)
                        val intervals = CampusTime.buildCourseDndIntervals(
                            courses = courses,
                            termStart = termStart,
                            nowMs = System.currentTimeMillis(),
                        )
                        CourseDndScheduler.sync(app, settings.courseDndEnabled, intervals)
                        WidgetAlarmReceiver.refreshAllAndSchedule(app)
                    },
                    onShowChanges = { notices ->
                        ReminderScheduler.showAcademicChanges(app, notices)
                    },
                ),
            )
            val uiState by scheduleViewModel.uiState.collectAsState()

            LaunchedEffect(uiState.settings.flagSecureEnabled) {
                onApplyFlagSecure(uiState.settings.flagSecureEnabled)
            }

            LaunchedEffect(pendingDeepLink, lockState) {
                if (lockState != LockState.Unlocked) return@LaunchedEffect
                val raw = pendingDeepLink ?: return@LaunchedEffect
                selectedTab = 0
                onConsumeDeepLink()
                scheduleViewModel.ingestShareText(raw)
            }

            if (lockState != LockState.Unlocked) {
                BiometricLockOverlay(
                    activity = activity,
                    vault = app.vault,
                    sessionLock = app.sessionLock,
                    lockState = lockState,
                    onTier2Reset = {
                        initError = null
                    },
                )
            } else {
                Scaffold(
                    bottomBar = {
                        NavigationBar {
                            FortressTab.entries.forEachIndexed { index, tab ->
                                NavigationBarItem(
                                    selected = selectedTab == index,
                                    onClick = { selectedTab = index },
                                    icon = { Icon(tab.icon, contentDescription = tab.label) },
                                    label = { Text(tab.label) },
                                )
                            }
                        }
                    },
                ) { innerPadding ->
                    when (FortressTab.entries[selectedTab]) {
                        FortressTab.SCHEDULE -> ScheduleScreen(
                            uiState = uiState,
                            viewModel = scheduleViewModel,
                            modifier = Modifier.padding(innerPadding),
                        )
                        FortressTab.CAMPUS -> TabPlaceholderScreen(
                            title = "校园",
                            description = "成绩查询、绩点统计、考试安排与校历同步入口已就绪，将在 Task 9 完整接入。",
                            modifier = Modifier.padding(innerPadding),
                        )
                        FortressTab.TOOLS -> TabPlaceholderScreen(
                            title = "工具",
                            description = "主题配色、课表壁纸、系统日历导出、上课勿扰与校园网快捷登录将在 Task 9 完整接入。",
                            modifier = Modifier.padding(innerPadding),
                        )
                        FortressTab.SECURITY -> SecurityStubScreen(
                            strongBoxActive = app.vault.isStrongBoxActive(),
                            flagSecureEnabled = uiState.settings.flagSecureEnabled,
                            initError = initError,
                            modifier = Modifier.padding(innerPadding),
                        )
                    }
                }
            }
        }

        if (loadedRepo == null && lockState != LockState.Unlocked) {
            BiometricLockOverlay(
                activity = activity,
                vault = app.vault,
                sessionLock = app.sessionLock,
                lockState = lockState,
                onTier2Reset = {
                    initError = null
                },
            )
        }
    }
}

@Composable
private fun TabPlaceholderScreen(
    title: String,
    description: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(title, style = MaterialTheme.typography.headlineSmall)
        Text(
            text = description,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SecurityStubScreen(
    strongBoxActive: Boolean,
    flagSecureEnabled: Boolean,
    initError: String?,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("安全与隐私状态", style = MaterialTheme.typography.headlineSmall)
        if (initError != null) {
            Text("• 存储告警：$initError", color = MaterialTheme.colorScheme.error)
        }
        Text("• 硬件密钥库：${if (strongBoxActive) "StrongBox 独立安全芯片" else "TEE 可信执行环境"}")
        Text("• 本地数据库：SQLCipher AES-256 全库加密（禁止云备份与设备迁移）")
        Text("• 协议核心：Rust + rustls + Zeroizing 内存清零（无 WebView）")
        Text("• 遥测与热更新：已彻底移除（零第三方服务器通信）")
        Text("• 界面防窥：FLAG_SECURE ${if (flagSecureEnabled) "已启用" else "已关闭"}")
    }
}
