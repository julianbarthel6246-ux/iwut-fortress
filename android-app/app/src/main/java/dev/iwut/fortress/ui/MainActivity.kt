package dev.iwut.fortress.ui

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowInsetsControllerCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.iwut.fortress.FortressApp
import dev.iwut.fortress.data.CampusRepository
import dev.iwut.fortress.data.CourseEntity
import dev.iwut.fortress.dnd.CourseDndScheduler
import dev.iwut.fortress.notification.CampusTime
import dev.iwut.fortress.notification.ReminderScheduler
import dev.iwut.fortress.qr.QrScannerScreen
import dev.iwut.fortress.sandbox.IsolatedShareParserClient
import dev.iwut.fortress.security.LockState
import dev.iwut.fortress.ui.campus.CampusScreen
import dev.iwut.fortress.ui.campus.CampusViewModel
import dev.iwut.fortress.ui.campus.ExamsScreen
import dev.iwut.fortress.ui.campus.GradesScreen
import dev.iwut.fortress.ui.campus.NotificationsScreen
import dev.iwut.fortress.ui.components.FloatingNavBar
import dev.iwut.fortress.ui.components.FortressTab
import dev.iwut.fortress.ui.home.HomeScreen
import dev.iwut.fortress.ui.schedule.CourseDetailBottomSheet
import dev.iwut.fortress.ui.schedule.CourseQrShareSheet
import dev.iwut.fortress.ui.schedule.CourseSlotCluster
import dev.iwut.fortress.ui.schedule.ManualCourseEditorDialog
import dev.iwut.fortress.ui.schedule.ScheduleScreen
import dev.iwut.fortress.ui.schedule.ScheduleViewModel
import dev.iwut.fortress.ui.security.BiometricLockOverlay
import dev.iwut.fortress.ui.security.SecurityScreen
import dev.iwut.fortress.ui.security.SecurityViewModel
import dev.iwut.fortress.ui.tools.AppearanceScreen
import dev.iwut.fortress.ui.tools.CalendarAndWidgetScreen
import dev.iwut.fortress.ui.tools.RemindersScreen
import dev.iwut.fortress.ui.tools.ToolsViewModel
import dev.iwut.fortress.util.runCatchingCancellable
import dev.iwut.fortress.widget.WidgetAlarmReceiver
import dev.iwut.fortress.wlan.WlanLoginRunner
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

private enum class SubRoute {
    NONE,
    GRADES,
    EXAMS,
    NOTIFICATIONS,
    APPEARANCE,
    REMINDERS,
    CALENDAR_WIDGET,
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
        requestMaxRefreshRate()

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

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        requestMaxRefreshRate()
    }

    private fun requestMaxRefreshRate() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        runCatching {
            val activeDisplay = display ?: return
            val current = activeDisplay.mode
            val bestMode = activeDisplay.supportedModes
                .filter {
                    it.physicalWidth == current.physicalWidth &&
                        it.physicalHeight == current.physicalHeight
                }
                .maxByOrNull { it.refreshRate }
                ?: return
            if (bestMode.modeId != current.modeId) {
                window.attributes = window.attributes.apply {
                    preferredDisplayModeId = bestMode.modeId
                }
            }
        }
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
    var selectedTab by remember { mutableStateOf(FortressTab.HOME) }
    var subRoute by remember { mutableStateOf(SubRoute.NONE) }
    var showQrScanner by remember { mutableStateOf(false) }
    var openSyncSignal by remember { mutableIntStateOf(0) }
    var openWlanDialogSignal by remember { mutableIntStateOf(0) }
    var profileHeroAtTop by remember { mutableStateOf(true) }
    var homeDetailCluster by remember { mutableStateOf<CourseSlotCluster?>(null) }
    var homeEditingCourse by remember { mutableStateOf<Pair<String?, List<CourseEntity>>?>(null) }
    var homeSharingCourse by remember { mutableStateOf<Triple<String, String, List<CourseEntity>>?>(null) }

    var repository by remember { mutableStateOf<CampusRepository?>(null) }
    var repoGeneration by rememberSaveable { mutableIntStateOf(0) }
    var isWiping by remember { mutableStateOf(false) }
    var showPostWipeNotice by remember { mutableStateOf(false) }
    var initError by remember { mutableStateOf<String?>(null) }
    val lockState by app.sessionLock.lockState.collectAsState()
    val pendingDeepLink by pendingDeepLinkFlow.collectAsState()
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val view = LocalView.current
    val onDarkProfileHero = !isWiping &&
        lockState == LockState.Unlocked &&
        selectedTab == FortressTab.PROFILE &&
        subRoute == SubRoute.NONE &&
        !showQrScanner &&
        profileHeroAtTop
    val useDarkStatusBarIcons = !isDark && !showQrScanner && !onDarkProfileHero
    val useDarkNavBarIcons = !isDark && !showQrScanner
    SideEffect {
        if (!view.isInEditMode) {
            WindowInsetsControllerCompat(activity.window, view).apply {
                isAppearanceLightStatusBars = useDarkStatusBarIcons
                isAppearanceLightNavigationBars = useDarkNavBarIcons
            }
        }
    }

    LaunchedEffect(repoGeneration, isWiping) {
        if (isWiping || repository != null || initError != null) return@LaunchedEffect
        runCatchingCancellable { app.getRepository() }
            .onSuccess { repository = it }
            .onFailure { err -> initError = err.message ?: "存储初始化失败" }
    }

    fun beginPanicWipe() {
        if (isWiping) return
        isWiping = true
        initError = null
        showPostWipeNotice = false
        onApplyFlagSecure(true)
        subRoute = SubRoute.NONE
        showQrScanner = false
        homeDetailCluster = null
        homeEditingCourse = null
        homeSharingCourse = null
        repository = null
        activity.lifecycleScope.launch {
            // Clear all ViewModels (cancelling all Room Flow collectors) BEFORE closing/deleting SQLCipher DB.
            activity.viewModelStore.clear()
            runCatchingCancellable {
                app.panicWipeManager.executeFullWipe()
            }.onSuccess {
                showPostWipeNotice = true
                selectedTab = FortressTab.PROFILE
                repoGeneration += 1
                isWiping = false
            }.onFailure { err ->
                initError = err.message ?: "清除数据失败"
                isWiping = false
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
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
                        text = "正在清除本地数据…",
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
                        subRoute = SubRoute.NONE
                        showQrScanner = false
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
                if (!campusUiState.showGradesEntry && subRoute == SubRoute.GRADES) {
                    subRoute = SubRoute.NONE
                }
            }

            LaunchedEffect(pendingDeepLink, lockState) {
                if (lockState != LockState.Unlocked) return@LaunchedEffect
                val raw = pendingDeepLink ?: return@LaunchedEffect
                selectedTab = FortressTab.SCHEDULE
                subRoute = SubRoute.NONE
                showQrScanner = false
                onConsumeDeepLink()
                scheduleViewModel.ingestShareText(raw)
            }

            if (lockState == LockState.Unlocked) {
                BackHandler(enabled = subRoute != SubRoute.NONE) {
                    subRoute = SubRoute.NONE
                }

                val subRouteProgress by animateFloatAsState(
                    targetValue = if (subRoute != SubRoute.NONE) 1f else 0f,
                    animationSpec = spring(dampingRatio = 0.88f, stiffness = 400f),
                    label = "subRouteParallax",
                )
                val showSubRouteScrim by remember {
                    derivedStateOf { subRouteProgress > 0.001f }
                }
                val density = LocalDensity.current
                val parallaxShiftPx = with(density) { 24.dp.toPx() }

                Box(modifier = Modifier.fillMaxSize()) {
                    // Main 4-tab content area with smooth directional spring slide + fade & GPU parallax under pushed SubRoute
                    AnimatedContent(
                        targetState = selectedTab,
                        transitionSpec = {
                            val forward = targetState.ordinal >= initialState.ordinal
                            val slideSpec = spring<IntOffset>(dampingRatio = 0.86f, stiffness = 420f)
                            (slideInHorizontally(animationSpec = slideSpec) { width ->
                                if (forward) width / 12 else -width / 12
                            } + fadeIn(tween(200))).togetherWith(
                                slideOutHorizontally(animationSpec = slideSpec) { width ->
                                    if (forward) -width / 12 else width / 12
                                } + fadeOut(tween(150)),
                            )
                        },
                        label = "mainTabTransition",
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                val p = subRouteProgress
                                val s = 1f - 0.035f * p
                                scaleX = s
                                scaleY = s
                                translationX = -parallaxShiftPx * p
                            },
                    ) { tab ->
                        when (tab) {
                            FortressTab.HOME -> HomeScreen(
                                scheduleState = scheduleUiState,
                                campusState = campusUiState,
                                onOpenNotifications = { subRoute = SubRoute.NOTIFICATIONS },
                                onOpenExams = { subRoute = SubRoute.EXAMS },
                                onOpenSync = {
                                    selectedTab = FortressTab.SCHEDULE
                                    openSyncSignal += 1
                                },
                                onOpenScanner = { showQrScanner = true },
                                onSelectCourse = { course ->
                                    homeDetailCluster = CourseSlotCluster(
                                        dayOfWeek = course.dayOfWeek,
                                        sectionStart = course.sectionStart,
                                        sectionEnd = course.sectionEnd,
                                        courses = listOf(course),
                                    )
                                },
                                onOpenSchedule = { selectedTab = FortressTab.SCHEDULE },
                            )

                            FortressTab.SCHEDULE -> ScheduleScreen(
                                uiState = scheduleUiState,
                                viewModel = scheduleViewModel,
                                onOpenScanner = { showQrScanner = true },
                                onOpenAppearance = { subRoute = SubRoute.APPEARANCE },
                                openSyncSignal = openSyncSignal,
                                onConsumeOpenSyncSignal = { openSyncSignal = 0 },
                            )

                            FortressTab.FUNCTIONS -> CampusScreen(
                                uiState = campusUiState,
                                onConnectWlan = campusViewModel::connectWlan,
                                onOpenWlanCredentials = {
                                    selectedTab = FortressTab.PROFILE
                                    openWlanDialogSignal += 1
                                },
                                onOpenBindAccount = {
                                    selectedTab = FortressTab.SCHEDULE
                                    openSyncSignal += 1
                                },
                                onOpenGrades = {
                                    if (campusUiState.showGradesEntry) {
                                        subRoute = SubRoute.GRADES
                                    }
                                },
                                onOpenExams = { subRoute = SubRoute.EXAMS },
                                onOpenNotifications = { subRoute = SubRoute.NOTIFICATIONS },
                                onOpenAppearance = { subRoute = SubRoute.APPEARANCE },
                                onOpenReminders = { subRoute = SubRoute.REMINDERS },
                                onOpenCalendarWidget = { subRoute = SubRoute.CALENDAR_WIDGET },
                                onOpenScanner = { showQrScanner = true },
                            )

                            FortressTab.PROFILE -> SecurityScreen(
                                activity = activity,
                                vault = app.vault,
                                uiState = securityUiState,
                                viewModel = securityViewModel,
                                onToggleMaskIdentity = campusViewModel::toggleMaskIdentity,
                                onConnectWlan = campusViewModel::connectWlan,
                                onOpenAppearance = { subRoute = SubRoute.APPEARANCE },
                                onOpenReminders = { subRoute = SubRoute.REMINDERS },
                                onOpenCalendarWidget = { subRoute = SubRoute.CALENDAR_WIDGET },
                                openWlanDialogSignal = openWlanDialogSignal,
                                onConsumeOpenWlanSignal = { openWlanDialogSignal = 0 },
                                onHeroVisibilityChanged = { profileHeroAtTop = it },
                                onBeginPanicWipe = ::beginPanicWipe,
                            )
                        }
                    }

                    // Soft depth scrim while a sub-route is pushed over main tabs
                    if (showSubRouteScrim) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer { alpha = subRouteProgress }
                                .background(Color.Black.copy(alpha = 0.14f)),
                        )
                    }

                    // Sub-screen overlay (Grades, Exams, Notifications, Tools) with full-width iOS push/pop spring
                    AnimatedContent(
                        targetState = subRoute,
                        transitionSpec = {
                            if (targetState != SubRoute.NONE) {
                                (slideInHorizontally(
                                    animationSpec = spring(dampingRatio = 0.88f, stiffness = 400f),
                                ) { it } + fadeIn(tween(180)))
                                    .togetherWith(
                                        slideOutHorizontally(
                                            animationSpec = spring(dampingRatio = 0.90f, stiffness = 440f),
                                        ) { -it / 4 } + fadeOut(tween(120)),
                                    )
                            } else {
                                fadeIn(tween(120)).togetherWith(
                                    slideOutHorizontally(
                                        animationSpec = spring(dampingRatio = 0.90f, stiffness = 440f),
                                    ) { it } + fadeOut(tween(150)),
                                )
                            }
                        },
                        label = "subRouteTransition",
                        modifier = Modifier.fillMaxSize(),
                    ) { activeSubRoute ->
                        when (activeSubRoute) {
                            SubRoute.NONE -> Unit
                            SubRoute.GRADES -> GradesScreen(
                                uiState = campusUiState,
                                onBack = { subRoute = SubRoute.NONE },
                                onSyncGrades = campusViewModel::syncGrades,
                                onSubmitSmsCode = campusViewModel::submitSmsCode,
                                onCancelSmsChallenge = campusViewModel::cancelSmsChallenge,
                                onClearSyncState = campusViewModel::clearSyncState,
                            )
                            SubRoute.EXAMS -> ExamsScreen(
                                uiState = campusUiState,
                                onBack = { subRoute = SubRoute.NONE },
                                onSyncExams = campusViewModel::syncExams,
                                onSubmitSmsCode = campusViewModel::submitSmsCode,
                                onCancelSmsChallenge = campusViewModel::cancelSmsChallenge,
                                onClearSyncState = campusViewModel::clearSyncState,
                            )
                            SubRoute.NOTIFICATIONS -> NotificationsScreen(
                                notifications = campusUiState.notifications,
                                onBack = { subRoute = SubRoute.NONE },
                                onMarkRead = campusViewModel::markNotificationRead,
                                onMarkAllRead = campusViewModel::markAllNotificationsRead,
                                onClearAll = campusViewModel::clearNotifications,
                            )
                            SubRoute.APPEARANCE -> AppearanceScreen(
                                uiState = toolsUiState,
                                viewModel = toolsViewModel,
                                onBack = { subRoute = SubRoute.NONE },
                            )
                            SubRoute.REMINDERS -> RemindersScreen(
                                uiState = toolsUiState,
                                viewModel = toolsViewModel,
                                onBack = { subRoute = SubRoute.NONE },
                            )
                            SubRoute.CALENDAR_WIDGET -> CalendarAndWidgetScreen(
                                uiState = toolsUiState,
                                viewModel = toolsViewModel,
                                onBack = { subRoute = SubRoute.NONE },
                            )
                        }
                    }

                    // Floating Capsule Bottom Navigation Bar
                    AnimatedVisibility(
                        visible = subRoute == SubRoute.NONE && !showQrScanner,
                        modifier = Modifier.align(Alignment.BottomCenter),
                        enter = slideInVertically(
                            initialOffsetY = { it },
                            animationSpec = spring(dampingRatio = 0.72f, stiffness = 360f),
                        ) + fadeIn(tween(180)),
                        exit = slideOutVertically(
                            targetOffsetY = { it },
                            animationSpec = spring(stiffness = 460f),
                        ) + fadeOut(tween(140)),
                    ) {
                        FloatingNavBar(
                            selectedTab = selectedTab,
                            onSelectTab = { tab -> selectedTab = tab },
                        )
                    }

                    // Full-screen offline QR scanner overlay with smooth vertical spring reveal
                    AnimatedVisibility(
                        visible = showQrScanner,
                        enter = slideInVertically(
                            initialOffsetY = { it / 6 },
                            animationSpec = spring(dampingRatio = 0.84f, stiffness = 400f),
                        ) + fadeIn(tween(200)),
                        exit = slideOutVertically(
                            targetOffsetY = { it / 6 },
                            animationSpec = spring(stiffness = 460f),
                        ) + fadeOut(tween(160)),
                    ) {
                        QrScannerScreen(
                            onQrScanned = { rawText ->
                                showQrScanner = false
                                subRoute = SubRoute.NONE
                                selectedTab = FortressTab.SCHEDULE
                                scheduleViewModel.ingestShareText(rawText)
                            },
                            onClose = { showQrScanner = false },
                        )
                    }
                }

                // Course detail/edit/share sheets triggered from HomeScreen
                homeDetailCluster?.let { cluster ->
                    CourseDetailBottomSheet(
                        cluster = cluster,
                        allCourses = scheduleUiState.courses,
                        selectedPalette = scheduleUiState.selectedPalette,
                        onDismiss = { homeDetailCluster = null },
                        onEditCourse = { name, slots ->
                            homeEditingCourse = name to slots
                        },
                        onDeleteCourse = { name, source ->
                            scheduleViewModel.deleteCourseByName(name, source)
                        },
                        onColorOverride = { name, hex ->
                            scheduleViewModel.setCourseColorOverride(name, hex)
                        },
                        onShareCourse = { name, teacher, slots ->
                            homeDetailCluster = null
                            homeSharingCourse = Triple(name, teacher, slots)
                        },
                    )
                }

                homeEditingCourse?.let { (prevName, prevSlots) ->
                    ManualCourseEditorDialog(
                        initialCourseName = prevName,
                        initialSlots = prevSlots,
                        defaultWeek = scheduleUiState.selectedWeek,
                        onDismiss = { homeEditingCourse = null },
                        onSave = { previousName, slots ->
                            homeEditingCourse = null
                            scheduleViewModel.saveManualCourse(previousName, slots)
                        },
                    )
                }

                homeSharingCourse?.let { (name, teacher, slots) ->
                    CourseQrShareSheet(
                        courseName = name,
                        teacher = teacher,
                        slots = slots,
                        onDismiss = { homeSharingCourse = null },
                    )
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
