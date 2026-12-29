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
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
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
import dev.iwut.fortress.security.VaultDecryptionException
import dev.iwut.fortress.security.VaultFailureReason
import dev.iwut.fortress.ui.campus.CampusScreen
import dev.iwut.fortress.ui.campus.CampusViewModel
import dev.iwut.fortress.ui.campus.ExamsScreen
import dev.iwut.fortress.ui.campus.GradesScreen
import dev.iwut.fortress.ui.campus.NotificationsScreen
import dev.iwut.fortress.ui.components.AppleConfirmSheet
import dev.iwut.fortress.ui.components.FloatingNavBar
import dev.iwut.fortress.ui.components.FortressTab
import dev.iwut.fortress.ui.components.SpatialNavSpring
import dev.iwut.fortress.ui.components.SquircleShape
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
    var displayedSubRoute by remember { mutableStateOf(SubRoute.NONE) }
    val subRouteProgress = remember { Animatable(0f) }
    val subRouteDominant by remember { derivedStateOf { subRouteProgress.value > 0.5f } }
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
    var initFailure by remember { mutableStateOf<InitFailureInfo?>(null) }
    var showInitResetConfirm by remember { mutableStateOf(false) }
    val lockState by app.sessionLock.lockState.collectAsState()
    val pendingDeepLink by pendingDeepLinkFlow.collectAsState()
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val view = LocalView.current
    val onDarkProfileHero = !isWiping &&
        lockState == LockState.Unlocked &&
        selectedTab == FortressTab.PROFILE &&
        !subRouteDominant &&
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
        if (isWiping || repository != null || initFailure != null) return@LaunchedEffect
        runCatchingCancellable { app.getRepository() }
            .onSuccess { repository = it }
            .onFailure { err ->
                initFailure = buildInitFailureInfo(err, app.vault.isStrongBoxActive())
            }
    }

    // Hoisted outside lock/wipe branches so mid-swipe lock or panic wipe always resets sub-route state.
    LaunchedEffect(isWiping, lockState) {
        if (isWiping || lockState != LockState.Unlocked) {
            subRouteProgress.snapTo(0f)
            displayedSubRoute = SubRoute.NONE
        }
    }

    fun beginPanicWipe(preferTeeAfterWipe: Boolean = false) {
        if (isWiping) return
        isWiping = true
        initFailure = null
        showInitResetConfirm = false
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
                app.panicWipeManager.executeFullWipe(preferTeeAfterWipe = preferTeeAfterWipe)
            }.onSuccess {
                showPostWipeNotice = true
                selectedTab = FortressTab.PROFILE
                repoGeneration += 1
                isWiping = false
            }.onFailure { err ->
                initFailure = InitFailureInfo(
                    title = "清除数据未完成",
                    description = formatFriendlyError(err),
                    detail = err.javaClass.simpleName,
                    isTransient = true,
                    preferTeeOnReset = false,
                )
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
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        val failure = initFailure
                        if (failure != null) {
                            InitFailureRecoveryCard(
                                failure = failure,
                                onRetry = {
                                    initFailure = null
                                    repoGeneration += 1
                                },
                                onRequestReset = { showInitResetConfirm = true },
                            )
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
                        initFailure = null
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

                val navScope = rememberCoroutineScope()
                val haptic = LocalHapticFeedback.current
                val density = LocalDensity.current
                val maxBlurPx = with(density) { 7.dp.toPx() }
                val navTuckPx = with(density) { 36.dp.toPx() }
                val subRouteLiftPx = with(density) { 22.dp.toPx() }
                val sharedAxisSlidePx = with(density) { 26.dp.roundToPx() }
                val edgeShadowWidth = 20.dp
                val edgeShadowWidthPx = with(density) { edgeShadowWidth.toPx() }
                var pendingPopVelocity by remember { mutableFloatStateOf(0f) }
                val showSubRouteScrim by remember {
                    derivedStateOf { subRouteProgress.value > 0.001f }
                }
                val showEdgeShadow by remember {
                    derivedStateOf {
                        displayedSubRoute != SubRoute.NONE &&
                            subRouteProgress.value > 0.001f &&
                            subRouteProgress.value < 0.995f
                    }
                }

                // Wait one frame after mounting so initial Compose layout never eats the spring launch.
                LaunchedEffect(subRoute) {
                    if (subRoute != SubRoute.NONE) {
                        pendingPopVelocity = 0f
                        displayedSubRoute = subRoute
                        withFrameNanos { }
                        subRouteProgress.animateTo(
                            targetValue = 1f,
                            animationSpec = SpatialNavSpring,
                        )
                    } else if (displayedSubRoute != SubRoute.NONE) {
                        val initialVel = pendingPopVelocity
                        pendingPopVelocity = 0f
                        subRouteProgress.animateTo(
                            targetValue = 0f,
                            initialVelocity = initialVel,
                            animationSpec = SpatialNavSpring,
                        )
                        displayedSubRoute = SubRoute.NONE
                    }
                }

                BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                    val containerWidthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)

                    // Layer 1: Root 4-tab content recedes smoothly in Z-depth with quantized API 31+ hardware blur
                    val lastBlurStep = remember { intArrayOf(-1) }
                    val cachedBlurEffect = remember { arrayOfNulls<androidx.compose.ui.graphics.RenderEffect>(1) }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                val p = subRouteProgress.value.coerceIn(0f, 1f)
                                val bgScale = 1f - 0.045f * p
                                scaleX = bgScale
                                scaleY = bgScale
                                alpha = 1f - 0.10f * p
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                    val step = if (p > 0.01f && p < 0.999f) {
                                        (p * 14f).toInt().coerceIn(1, 14)
                                    } else if (p >= 0.999f) {
                                        14
                                    } else {
                                        0
                                    }
                                    if (step != lastBlurStep[0]) {
                                        lastBlurStep[0] = step
                                        cachedBlurEffect[0] = if (step > 0) {
                                            val blurPx = (step / 14f * maxBlurPx).coerceAtLeast(0.5f)
                                            android.graphics.RenderEffect
                                                .createBlurEffect(
                                                    blurPx,
                                                    blurPx,
                                                    android.graphics.Shader.TileMode.CLAMP,
                                                )
                                                .asComposeRenderEffect()
                                        } else {
                                            null
                                        }
                                    }
                                    renderEffect = cachedBlurEffect[0]
                                }
                            },
                    ) {
                        AnimatedContent(
                            targetState = selectedTab,
                            transitionSpec = {
                                val forward = targetState.ordinal >= initialState.ordinal
                                val enter = fadeIn(
                                    animationSpec = tween(
                                        durationMillis = 175,
                                        delayMillis = 85,
                                        easing = LinearOutSlowInEasing,
                                    ),
                                ) + slideInHorizontally(
                                    animationSpec = spring(dampingRatio = 0.88f, stiffness = 460f),
                                ) { if (forward) sharedAxisSlidePx else -sharedAxisSlidePx } + scaleIn(
                                    animationSpec = spring(dampingRatio = 0.88f, stiffness = 460f),
                                    initialScale = 0.985f,
                                )
                                val exit = fadeOut(
                                    animationSpec = tween(
                                        durationMillis = 95,
                                        easing = FastOutLinearInEasing,
                                    ),
                                ) + slideOutHorizontally(
                                    animationSpec = tween(
                                        durationMillis = 260,
                                        easing = FastOutSlowInEasing,
                                    ),
                                ) { if (forward) -sharedAxisSlidePx else sharedAxisSlidePx } + scaleOut(
                                    animationSpec = tween(durationMillis = 260),
                                    targetScale = 0.985f,
                                )
                                enter togetherWith exit
                            },
                            label = "mainTabTransition",
                            modifier = Modifier.fillMaxSize(),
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
                    }

                    // Independent Floating Liquid-Glass Nav Bar gracefully tucks down as sub-screens expand
                    FloatingNavBar(
                        selectedTab = selectedTab,
                        onSelectTab = { tab -> selectedTab = tab },
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .graphicsLayer {
                                val p = subRouteProgress.value.coerceIn(0f, 1f)
                                translationY = p * navTuckPx
                                val navScale = 1f - 0.08f * p
                                scaleX = navScale
                                scaleY = navScale
                                alpha = (1f - p * 1.65f).coerceIn(0f, 1f)
                            },
                    )

                    // Layer 2: Soft GPU depth scrim over root tabs while a sub-route is pushed (blocks mid-swipe taps)
                    if (showSubRouteScrim) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer { alpha = subRouteProgress.value * 0.20f }
                                .background(Color.Black)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = {},
                                ),
                        )
                    }

                    // Layer 3: Opaque pushed sub-route with spatial card-expand & dynamic corner-radius morph
                    val activeSubRoute = displayedSubRoute
                    if (activeSubRoute != SubRoute.NONE) {
                        if (showEdgeShadow) {
                            Box(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .width(edgeShadowWidth)
                                    .graphicsLayer {
                                        val p = subRouteProgress.value.coerceIn(0f, 1f)
                                        translationX =
                                            (1f - p) * containerWidthPx * 0.22f - edgeShadowWidthPx
                                        alpha = p
                                    }
                                    .background(
                                        Brush.horizontalGradient(
                                            listOf(
                                                Color.Transparent,
                                                Color.Black.copy(alpha = 0.14f),
                                            ),
                                        ),
                                    ),
                            )
                        }

                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    val p = subRouteProgress.value.coerceIn(0f, 1f)
                                    val s = 0.945f + 0.055f * p
                                    val inTransit = p < 0.995f
                                    scaleX = s
                                    scaleY = s
                                    translationX = (1f - p) * size.width * 0.22f
                                    translationY = (1f - p) * subRouteLiftPx
                                    alpha = (p * 1.45f).coerceIn(0f, 1f)
                                    clip = inTransit
                                    shape = if (inTransit) {
                                        RoundedCornerShape(((1f - p) * 28f).coerceAtLeast(0f).dp)
                                    } else {
                                        RectangleShape
                                    }
                                },
                        ) {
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

                        // Stationary interactive 20dp left-edge swipe-back strip BELOW the 52dp top bar
                        // Mounted only while subRoute != NONE so touches during exit never restore a ghost screen
                        if (subRoute != SubRoute.NONE) {
                            val flickVelocityPxPerSec = with(density) { 550.dp.toPx() }
                            Box(
                                modifier = Modifier
                                    .align(Alignment.CenterStart)
                                    .fillMaxHeight()
                                    .statusBarsPadding()
                                    .padding(top = 52.dp)
                                    .width(20.dp)
                                    .pointerInput(activeSubRoute, containerWidthPx) {
                                        var dragTotal = 0f
                                        val velocityTracker = VelocityTracker()
                                        detectHorizontalDragGestures(
                                            onDragStart = {
                                                dragTotal = 0f
                                                velocityTracker.resetTracking()
                                            },
                                            onHorizontalDrag = { change, dragAmount ->
                                                if (subRoute == SubRoute.NONE) return@detectHorizontalDragGestures
                                                change.consume()
                                                velocityTracker.addPosition(
                                                    change.uptimeMillis,
                                                    change.position,
                                                )
                                                dragTotal = (dragTotal + dragAmount).coerceAtLeast(0f)
                                                val targetProgress =
                                                    (1f - dragTotal / containerWidthPx).coerceIn(0f, 1f)
                                                navScope.launch {
                                                    subRouteProgress.snapTo(targetProgress)
                                                }
                                            },
                                            onDragCancel = {
                                                dragTotal = 0f
                                                velocityTracker.resetTracking()
                                                if (subRoute != SubRoute.NONE) {
                                                    navScope.launch {
                                                        subRouteProgress.animateTo(
                                                            targetValue = 1f,
                                                            animationSpec = SpatialNavSpring,
                                                        )
                                                    }
                                                }
                                            },
                                            onDragEnd = {
                                                val vx = velocityTracker.calculateVelocity().x
                                                val shouldPop =
                                                    dragTotal > containerWidthPx * 0.28f ||
                                                        vx > flickVelocityPxPerSec
                                                val normalizedVel = -(vx / containerWidthPx).coerceIn(-6f, 6f)
                                                dragTotal = 0f
                                                velocityTracker.resetTracking()
                                                if (subRoute == SubRoute.NONE) return@detectHorizontalDragGestures
                                                if (shouldPop) {
                                                    pendingPopVelocity = normalizedVel
                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    subRoute = SubRoute.NONE
                                                } else {
                                                    navScope.launch {
                                                        subRouteProgress.animateTo(
                                                            targetValue = 1f,
                                                            initialVelocity = normalizedVel,
                                                            animationSpec = SpatialNavSpring,
                                                        )
                                                    }
                                                }
                                            },
                                        )
                                    },
                            )
                        }
                    }

                    // Full-screen offline QR scanner overlay with smooth spatial spring reveal
                    AnimatedVisibility(
                        visible = showQrScanner,
                        enter = slideInVertically(
                            initialOffsetY = { it / 6 },
                            animationSpec = spring(dampingRatio = 0.86f, stiffness = 430f),
                        ) + scaleIn(
                            initialScale = 0.96f,
                            animationSpec = spring(dampingRatio = 0.86f, stiffness = 430f),
                        ) + fadeIn(tween(180)),
                        exit = slideOutVertically(
                            targetOffsetY = { it / 6 },
                            animationSpec = spring(dampingRatio = 0.9f, stiffness = 480f),
                        ) + scaleOut(
                            targetScale = 0.96f,
                            animationSpec = tween(180),
                        ) + fadeOut(tween(150)),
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
                    initFailure = null
                    if (repository == null) {
                        repoGeneration += 1
                    }
                    WidgetAlarmReceiver.refreshAllAndSchedule(app)
                },
            )
        }

        if (showInitResetConfirm) {
            val failure = initFailure
            AppleConfirmSheet(
                title = "重置并重新进入",
                description = "将清除无法读取的本地加密数据与旧账号缓存，并立即重新初始化应用。进入后可重新绑定账号并同步课表。",
                confirmText = "重置并进入",
                destructive = true,
                onDismiss = { showInitResetConfirm = false },
                onConfirm = {
                    beginPanicWipe(preferTeeAfterWipe = failure?.preferTeeOnReset == true)
                },
            )
        }
    }
}

private data class InitFailureInfo(
    val title: String,
    val description: String,
    val detail: String?,
    val isTransient: Boolean,
    val preferTeeOnReset: Boolean,
)

private fun buildInitFailureInfo(error: Throwable, isStrongBoxActive: Boolean): InitFailureInfo {
    val vaultErr = generateSequence(error) { it.cause }
        .filterIsInstance<VaultDecryptionException>()
        .firstOrNull()
    if (vaultErr != null) {
        val causeName = vaultErr.cause?.javaClass?.simpleName ?: vaultErr.reason.name
        return when (vaultErr.reason) {
            VaultFailureReason.TRANSIENT_HARDWARE -> InitFailureInfo(
                title = "存储暂时不可用",
                description = "系统存储组件暂时无响应，本地数据仍保留。请稍后点击重试；若重启手机后仍如此，可选择重置。",
                detail = "原因：$causeName",
                isTransient = true,
                preferTeeOnReset = false,
            )
            VaultFailureReason.KEY_MISSING, VaultFailureReason.INVALIDATED_OR_CORRUPT -> InitFailureInfo(
                title = "本地数据无法读取",
                description = "系统密钥与本地加密数据已不匹配（常见于系统更新或密钥库重置）。你可以先重试，或重置后重新进入并同步课表。",
                detail = "原因：$causeName",
                isTransient = false,
                preferTeeOnReset = isStrongBoxActive,
            )
        }
    }
    return InitFailureInfo(
        title = "启动未完成",
        description = formatFriendlyError(error),
        detail = error.javaClass.simpleName.takeIf { it.isNotBlank() }?.let { "原因：$it" },
        isTransient = true,
        preferTeeOnReset = false,
    )
}

@Composable
private fun InitFailureRecoveryCard(
    failure: InitFailureInfo,
    onRetry: () -> Unit,
    onRequestReset: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = SquircleShape(24.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            width = 0.6.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.error.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.WarningAmber,
                    contentDescription = null,
                    modifier = Modifier.size(34.dp),
                    tint = MaterialTheme.colorScheme.error,
                )
            }
            Text(
                text = failure.title,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
            )
            Text(
                text = failure.description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            failure.detail?.let { detailText ->
                Text(
                    text = detailText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                    textAlign = TextAlign.Center,
                )
            }
            if (failure.isTransient) {
                Button(
                    onClick = onRetry,
                    shape = SquircleShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    Text("重试", fontWeight = FontWeight.SemiBold)
                }
                TextButton(onClick = onRequestReset) {
                    Text("重置并进入…", color = MaterialTheme.colorScheme.error)
                }
            } else {
                Button(
                    onClick = onRequestReset,
                    shape = SquircleShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = Color.White,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    Text("重置并进入", fontWeight = FontWeight.SemiBold)
                }
                OutlinedButton(
                    onClick = onRetry,
                    shape = SquircleShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp),
                ) {
                    Text("重试", fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}
