package dev.iwut.fortress.ui

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.School
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.iwut.fortress.FortressApp
import dev.iwut.fortress.data.CampusRepository
import dev.iwut.fortress.dnd.CourseDndScheduler
import dev.iwut.fortress.notification.CampusTime
import dev.iwut.fortress.notification.ReminderScheduler
import dev.iwut.fortress.sandbox.IsolatedShareParserClient
import dev.iwut.fortress.security.LockState
import dev.iwut.fortress.ui.campus.CampusScreen
import dev.iwut.fortress.ui.campus.CampusViewModel
import dev.iwut.fortress.ui.campus.ExamsScreen
import dev.iwut.fortress.ui.campus.GradesScreen
import dev.iwut.fortress.ui.campus.NotificationsScreen
import dev.iwut.fortress.ui.schedule.ScheduleScreen
import dev.iwut.fortress.ui.schedule.ScheduleViewModel
import dev.iwut.fortress.ui.security.BiometricLockOverlay
import dev.iwut.fortress.ui.security.SecurityScreen
import dev.iwut.fortress.ui.security.SecurityViewModel
import dev.iwut.fortress.ui.tools.ToolsScreen
import dev.iwut.fortress.ui.tools.ToolsViewModel
import dev.iwut.fortress.util.runCatchingCancellable
import dev.iwut.fortress.widget.WidgetAlarmReceiver
import dev.iwut.fortress.wlan.WlanLoginRunner
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

private enum class FortressTab(val label: String, val icon: ImageVector) {
    SCHEDULE("课表", Icons.Rounded.CalendarMonth),
    CAMPUS("校园", Icons.Rounded.School),
    TOOLS("工具", Icons.Rounded.Build),
    SECURITY("安全", Icons.Rounded.Security),
}

private enum class CampusRoute {
    HUB,
    GRADES,
    EXAMS,
    NOTIFICATIONS,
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
        enableEdgeToEdge()

        if (savedInstanceState == null) {
            captureShareDeepLink(intent)
        }

        val app = application as FortressApp
        setContent {
            FortressTheme {
                FortressRoot(
                    activity = this,
                    app = app,
                    pendingDeepLinkFlow = pendingDeepLinkFlow,
                    onConsumeDeepLink = {
                        pendingDeepLinkFlow.value = null
                        intent?.data = null
                    },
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
    var campusRoute by remember { mutableStateOf(CampusRoute.HUB) }
    var repository by remember { mutableStateOf<CampusRepository?>(null) }
    var repoGeneration by rememberSaveable { mutableIntStateOf(0) }
    var isWiping by remember { mutableStateOf(false) }
    var showPostWipeNotice by remember { mutableStateOf(false) }
    var initError by remember { mutableStateOf<String?>(null) }
    val lockState by app.sessionLock.lockState.collectAsState()
    val pendingDeepLink by pendingDeepLinkFlow.collectAsState()

    LaunchedEffect(repoGeneration, isWiping) {
        if (isWiping || repository != null || initError != null) return@LaunchedEffect
        runCatchingCancellable { app.getRepository() }
            .onSuccess { repository = it }
            .onFailure { err -> initError = err.message ?: "安全存储初始化失败" }
    }

    fun beginPanicWipe() {
        if (isWiping) return
        isWiping = true
        initError = null
        showPostWipeNotice = false
        onApplyFlagSecure(true)
        campusRoute = CampusRoute.HUB
        repository = null
        activity.lifecycleScope.launch {
            // Clear all ViewModels (cancelling all Room Flow collectors) BEFORE closing/deleting SQLCipher DB.
            activity.viewModelStore.clear()
            runCatchingCancellable {
                app.panicWipeManager.executeFullWipe()
            }.onSuccess {
                showPostWipeNotice = true
                selectedTab = FortressTab.SECURITY.ordinal
                repoGeneration += 1
                isWiping = false
            }.onFailure { err ->
                initError = err.message ?: "销毁数据失败"
                isWiping = false
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        val loadedRepo = repository
        if (isWiping) {
            BackHandler(enabled = true) {}
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.background,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    CircularProgressIndicator()
                    Text(
                        text = "正在彻底销毁本地加密数据与硬件密钥…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        } else if (loadedRepo == null) {
            if (lockState == LockState.Unlocked) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        if (initError != null) {
                            Column(
                                modifier = Modifier.padding(24.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text(
                                    text = initError ?: "初始化失败",
                                    color = MaterialTheme.colorScheme.error,
                                    textAlign = TextAlign.Center,
                                )
                                Button(
                                    onClick = {
                                        initError = null
                                        repoGeneration += 1
                                    },
                                ) {
                                    Text("重试")
                                }
                            }
                        } else {
                            CircularProgressIndicator()
                        }
                    }
                }
            }
        } else {
            val scheduleMutatedCallback: ScheduleMutationCallback = { courses, exams, settings, termStart ->
                ReminderScheduler.rescheduleAll(app, courses, exams, settings, termStart)
                val intervals = CampusTime.buildCourseDndIntervals(
                    courses = courses,
                    termStart = termStart,
                    nowMs = System.currentTimeMillis(),
                )
                CourseDndScheduler.sync(app, settings.courseDndEnabled, intervals)
                WidgetAlarmReceiver.refreshAllAndSchedule(app)
            }

            val scheduleViewModel: ScheduleViewModel = viewModel(
                key = "schedule-$repoGeneration",
                factory = ScheduleViewModel.Factory(
                    repository = loadedRepo,
                    parseShare = { raw -> IsolatedShareParserClient.parse(app, raw) },
                    onScheduleMutated = scheduleMutatedCallback,
                    onShowChanges = { notices ->
                        ReminderScheduler.showAcademicChanges(app, notices)
                    },
                ),
            )
            val campusViewModel: CampusViewModel = viewModel(
                key = "campus-$repoGeneration",
                factory = CampusViewModel.Factory(
                    repository = loadedRepo,
                    onConnectWlan = { WlanLoginRunner.launchConnect(app, app.vault, showToast = true) },
                    onScheduleMutated = scheduleMutatedCallback,
                ),
            )
            val toolsViewModel: ToolsViewModel = viewModel(
                key = "tools-$repoGeneration",
                factory = ToolsViewModel.Factory(
                    appContext = app,
                    repository = loadedRepo,
                ),
            )
            val securityViewModel: SecurityViewModel = viewModel(
                key = "security-$repoGeneration",
                factory = SecurityViewModel.Factory(
                    repository = loadedRepo,
                    vault = app.vault,
                    sessionLock = app.sessionLock,
                    panicWipeManager = app.panicWipeManager,
                    onRefreshWidgets = { WidgetAlarmReceiver.refreshAllAndSchedule(app) },
                    onWipeCompleted = {
                        onApplyFlagSecure(true)
                        campusRoute = CampusRoute.HUB
                        showPostWipeNotice = true
                        initError = null
                        repository = null
                        activity.viewModelStore.clear()
                        repoGeneration += 1
                    },
                    initialWipeNotice = showPostWipeNotice,
                ),
            )

            val scheduleUiState by scheduleViewModel.uiState.collectAsState()
            val campusUiState by campusViewModel.uiState.collectAsState()
            val toolsUiState by toolsViewModel.uiState.collectAsState()
            val securityUiState by securityViewModel.uiState.collectAsState()

            LaunchedEffect(scheduleUiState.settings.flagSecureEnabled) {
                onApplyFlagSecure(scheduleUiState.settings.flagSecureEnabled)
            }

            LaunchedEffect(campusUiState.showGradesEntry) {
                if (!campusUiState.showGradesEntry && campusRoute == CampusRoute.GRADES) {
                    campusRoute = CampusRoute.HUB
                }
            }

            LaunchedEffect(pendingDeepLink, lockState) {
                if (lockState != LockState.Unlocked) return@LaunchedEffect
                val raw = pendingDeepLink ?: return@LaunchedEffect
                selectedTab = FortressTab.SCHEDULE.ordinal
                campusRoute = CampusRoute.HUB
                onConsumeDeepLink()
                scheduleViewModel.ingestShareText(raw)
            }

            if (lockState == LockState.Unlocked) {
                val activeTab = FortressTab.entries[selectedTab]
                val showBottomBar = !(activeTab == FortressTab.CAMPUS && campusRoute != CampusRoute.HUB)

                BackHandler(enabled = activeTab == FortressTab.CAMPUS && campusRoute != CampusRoute.HUB) {
                    campusRoute = CampusRoute.HUB
                }

                Scaffold(
                    contentWindowInsets = ScaffoldDefaults.contentWindowInsets.only(
                        WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal,
                    ),
                    bottomBar = {
                        if (showBottomBar) {
                            NavigationBar {
                                FortressTab.entries.forEachIndexed { index, tab ->
                                    NavigationBarItem(
                                        selected = selectedTab == index,
                                        onClick = {
                                            if (selectedTab == index && tab == FortressTab.CAMPUS) {
                                                campusRoute = CampusRoute.HUB
                                            }
                                            selectedTab = index
                                        },
                                        icon = { Icon(tab.icon, contentDescription = tab.label) },
                                        label = { Text(tab.label) },
                                    )
                                }
                            }
                        }
                    },
                ) { innerPadding ->
                    val screenModifier = Modifier
                        .padding(innerPadding)
                        .consumeWindowInsets(innerPadding)
                    when (activeTab) {
                        FortressTab.SCHEDULE -> ScheduleScreen(
                            uiState = scheduleUiState,
                            viewModel = scheduleViewModel,
                            modifier = screenModifier,
                        )
                        FortressTab.CAMPUS -> when (campusRoute) {
                            CampusRoute.HUB -> CampusScreen(
                                uiState = campusUiState,
                                onToggleMaskIdentity = campusViewModel::toggleMaskIdentity,
                                onConnectWlan = campusViewModel::connectWlan,
                                onOpenWlanCredentials = {
                                    campusRoute = CampusRoute.HUB
                                    selectedTab = FortressTab.SECURITY.ordinal
                                },
                                onOpenGrades = {
                                    if (campusUiState.showGradesEntry) {
                                        campusRoute = CampusRoute.GRADES
                                    }
                                },
                                onOpenExams = { campusRoute = CampusRoute.EXAMS },
                                onOpenNotifications = { campusRoute = CampusRoute.NOTIFICATIONS },
                                modifier = screenModifier,
                            )
                            CampusRoute.GRADES -> GradesScreen(
                                uiState = campusUiState,
                                onBack = { campusRoute = CampusRoute.HUB },
                                onSyncGrades = campusViewModel::syncGrades,
                                onSubmitSmsCode = campusViewModel::submitSmsCode,
                                onCancelSmsChallenge = campusViewModel::cancelSmsChallenge,
                                onClearSyncState = campusViewModel::clearSyncState,
                                modifier = screenModifier,
                            )
                            CampusRoute.EXAMS -> ExamsScreen(
                                uiState = campusUiState,
                                onBack = { campusRoute = CampusRoute.HUB },
                                onSyncExams = campusViewModel::syncExams,
                                onSubmitSmsCode = campusViewModel::submitSmsCode,
                                onCancelSmsChallenge = campusViewModel::cancelSmsChallenge,
                                onClearSyncState = campusViewModel::clearSyncState,
                                modifier = screenModifier,
                            )
                            CampusRoute.NOTIFICATIONS -> NotificationsScreen(
                                notifications = campusUiState.notifications,
                                onBack = { campusRoute = CampusRoute.HUB },
                                onMarkRead = campusViewModel::markNotificationRead,
                                onMarkAllRead = campusViewModel::markAllNotificationsRead,
                                onClearAll = campusViewModel::clearNotifications,
                                modifier = screenModifier,
                            )
                        }
                        FortressTab.TOOLS -> ToolsScreen(
                            uiState = toolsUiState,
                            viewModel = toolsViewModel,
                            modifier = screenModifier,
                        )
                        FortressTab.SECURITY -> SecurityScreen(
                            activity = activity,
                            vault = app.vault,
                            uiState = securityUiState,
                            viewModel = securityViewModel,
                            onBeginPanicWipe = ::beginPanicWipe,
                            modifier = screenModifier,
                        )
                    }
                }
            }
        }

        if (!isWiping && lockState != LockState.Unlocked) {
            BiometricLockOverlay(
                activity = activity,
                vault = app.vault,
                sessionLock = app.sessionLock,
                lockState = lockState,
                onTier2Reset = {
                    initError = null
                    WidgetAlarmReceiver.refreshAllAndSchedule(app)
                },
            )
        }
    }
}
