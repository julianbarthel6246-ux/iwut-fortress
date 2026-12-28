package dev.iwut.fortress.ui.schedule

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Today
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import dev.iwut.fortress.data.CourseEntity
import dev.iwut.fortress.notification.CampusTime
import dev.iwut.fortress.ui.ScheduleGrid
import dev.iwut.fortress.ui.components.FLOATING_NAV_BAR_CLEARANCE
import dev.iwut.fortress.ui.components.MenuDivider
import dev.iwut.fortress.ui.components.MenuGroup
import dev.iwut.fortress.ui.components.MenuItem
import dev.iwut.fortress.ui.components.bounceClickable
import dev.iwut.fortress.ui.components.decodeSampledBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.withContext
import java.time.Instant

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScheduleScreen(
    uiState: ScheduleUiState,
    viewModel: ScheduleViewModel,
    onOpenScanner: () -> Unit,
    onOpenAppearance: () -> Unit,
    modifier: Modifier = Modifier,
    openSyncSignal: Int = 0,
    onConsumeOpenSyncSignal: () -> Unit = {},
) {
    val context = LocalContext.current
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val pagerState = rememberPagerState(
        initialPage = (uiState.selectedWeek - 1).coerceIn(0, CampusTime.MAX_WEEK - 1),
        pageCount = { CampusTime.MAX_WEEK },
    )

    var showMenuSheet by remember { mutableStateOf(false) }
    var showWeekPicker by remember { mutableStateOf(false) }
    var showSyncSheet by remember { mutableStateOf(false) }
    var fabExpanded by remember { mutableStateOf(false) }
    var activeCluster by remember { mutableStateOf<CourseSlotCluster?>(null) }
    var editingCourse by remember { mutableStateOf<Pair<String?, List<CourseEntity>>?>(null) }
    var sharingCourse by remember { mutableStateOf<Triple<String, String, List<CourseEntity>>?>(null) }

    BackHandler(enabled = fabExpanded) {
        fabExpanded = false
    }

    LaunchedEffect(openSyncSignal) {
        if (openSyncSignal > 0) {
            onConsumeOpenSyncSignal()
            if (uiState.syncState is SyncState.Success) {
                viewModel.clearSyncState()
            }
            showSyncSheet = true
        }
    }

    var wallpaperBitmap by remember(uiState.settings.wallpaperUri) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(uiState.settings.wallpaperUri) {
        val uriString = uiState.settings.wallpaperUri
        wallpaperBitmap = if (uriString.isNullOrBlank()) {
            null
        } else {
            withContext(Dispatchers.IO) {
                decodeSampledBitmap(context, uriString.toUri(), MAX_WALLPAPER_DIM)
            }
        }
    }

    LaunchedEffect(uiState.syncState) {
        val success = uiState.syncState as? SyncState.Success ?: return@LaunchedEffect
        if (success.closeSheet && showSyncSheet) {
            showSyncSheet = false
        }
    }

    val latestSelectedWeek by rememberUpdatedState(uiState.selectedWeek)

    LaunchedEffect(uiState.selectedWeek) {
        val targetPage = (uiState.selectedWeek - 1).coerceIn(0, CampusTime.MAX_WEEK - 1)
        if (pagerState.currentPage != targetPage) {
            pagerState.animateScrollToPage(targetPage)
        }
    }

    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage }
            .distinctUntilChanged()
            .drop(1)
            .collect { page ->
                if (page + 1 != latestSelectedWeek) {
                    viewModel.selectWeek(page + 1)
                }
            }
    }

    val termStart = uiState.profile?.termStartDate.orEmpty()
    val todayMonthDay = remember {
        val today = Instant.ofEpochMilli(System.currentTimeMillis())
            .atZone(CampusTime.SHANGHAI_ZONE)
            .toLocalDate()
        "${today.monthValue}/${today.dayOfMonth}"
    }

    fun openAcademicSync() {
        if (uiState.syncState is SyncState.Success) {
            viewModel.clearSyncState()
        }
        showSyncSheet = true
    }

    fun openLabSync() {
        viewModel.startLabSync()
        showSyncSheet = true
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(if (isDark) Color(0xFF151718) else Color.White),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Airy 52.dp header bar inside statusBarsPadding
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(if (isDark) Color(0xFF151718) else Color.White)
                    .statusBarsPadding()
                    .height(52.dp)
                    .padding(horizontal = 12.dp),
            ) {
                // Left: Menu icon
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .size(40.dp)
                        .clip(CircleShape)
                        .bounceClickable(scaleDown = 0.9f) { showMenuSheet = true },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Menu,
                        contentDescription = "课表菜单",
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(22.dp),
                    )
                }

                // Center: [ <  第 N 周  > ]
                Row(
                    modifier = Modifier.align(Alignment.Center),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    val canPrev = uiState.selectedWeek > 1
                    val canNext = uiState.selectedWeek < CampusTime.MAX_WEEK
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .bounceClickable(enabled = canPrev, scaleDown = 0.88f) {
                                viewModel.selectWeek(uiState.selectedWeek - 1)
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ChevronLeft,
                            contentDescription = "上一周",
                            tint = if (canPrev) {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.28f)
                            },
                            modifier = Modifier.size(22.dp),
                        )
                    }

                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .bounceClickable(scaleDown = 0.94f) { showWeekPicker = true }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = "第 ${uiState.selectedWeek} 周",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = "选择周次",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .bounceClickable(enabled = canNext, scaleDown = 0.88f) {
                                viewModel.selectWeek(uiState.selectedWeek + 1)
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = "下一周",
                            tint = if (canNext) {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.28f)
                            },
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }

                // Right: Elastic animated 今 M/D return-to-current-week pill
                val blueAccent = Color(0xFF007AFF)
                androidx.compose.animation.AnimatedVisibility(
                    visible = uiState.selectedWeek != uiState.currentActualWeek,
                    modifier = Modifier.align(Alignment.CenterEnd),
                    enter = scaleIn(
                        initialScale = 0.72f,
                        animationSpec = spring(
                            dampingRatio = 0.62f,
                            stiffness = 420f,
                        ),
                    ) + fadeIn(tween(150)),
                    exit = scaleOut(
                        targetScale = 0.72f,
                        animationSpec = spring(stiffness = 500f),
                    ) + fadeOut(tween(120)),
                ) {
                    Surface(
                        shape = CircleShape,
                        color = blueAccent.copy(alpha = if (isDark) 0.22f else 0.12f),
                        modifier = Modifier.bounceClickable(scaleDown = 0.9f) {
                            viewModel.jumpToCurrentWeek()
                        },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Today,
                                contentDescription = "回到本周",
                                tint = if (isDark) Color(0xFF4DA3FF) else blueAccent,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = "今 $todayMonthDay",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isDark) Color(0xFF4DA3FF) else blueAccent,
                            )
                        }
                    }
                }
            }

            HorizontalPager(
                state = pagerState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) { page ->
                ScheduleGrid(
                    courses = uiState.courses,
                    currentWeek = page + 1,
                    termStartDate = termStart,
                    selectedPalette = uiState.selectedPalette,
                    settings = uiState.settings,
                    wallpaperBitmap = wallpaperBitmap,
                    onClusterClick = { cluster -> activeCluster = cluster },
                )
            }
        }

        // Dim scrim when expandable FAB is open
        AnimatedVisibility(
            visible = fabExpanded,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(150)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.34f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { fabExpanded = false },
                    ),
            )
        }

        // Elastic Expandable FAB (clearing floating nav bar)
        ExpandableScheduleFab(
            expanded = fabExpanded,
            isDark = isDark,
            onToggle = { fabExpanded = !fabExpanded },
            onSyncAcademic = {
                fabExpanded = false
                openAcademicSync()
            },
            onSyncLab = {
                fabExpanded = false
                openLabSync()
            },
            onScanImport = {
                fabExpanded = false
                onOpenScanner()
            },
            onAddCourse = {
                fabExpanded = false
                editingCourse = null to emptyList()
            },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .navigationBarsPadding()
                .padding(end = 20.dp, bottom = FLOATING_NAV_BAR_CLEARANCE + 8.dp),
        )

        val syncSuccessNotice = (uiState.syncState as? SyncState.Success)
            ?.takeIf { !showSyncSheet && it.closeSheet }
        val snackbarMessage = uiState.activeError ?: syncSuccessNotice?.message
        if (snackbarMessage != null) {
            Snackbar(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = FLOATING_NAV_BAR_CLEARANCE + 12.dp),
                action = {
                    TextButton(
                        onClick = {
                            if (uiState.activeError != null) {
                                viewModel.dismissError()
                            } else {
                                viewModel.clearSyncState()
                            }
                        },
                    ) {
                        Text("关闭")
                    }
                },
            ) {
                Text(snackbarMessage)
            }
        }
    }

    if (showMenuSheet) {
        ModalBottomSheet(
            onDismissRequest = { showMenuSheet = false },
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            containerColor = MaterialTheme.colorScheme.background,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "课表操作",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.padding(start = 4.dp),
                )
                MenuGroup {
                    MenuItem(
                        icon = Icons.Rounded.Sync,
                        iconBg = Color(0xFF34C759),
                        label = "教务同步",
                        subtitle = "同步本学期教务课表",
                        onClick = {
                            showMenuSheet = false
                            openAcademicSync()
                        },
                    )
                    MenuDivider()
                    MenuItem(
                        icon = Icons.Rounded.Science,
                        iconBg = Color(0xFFAF52DE),
                        label = "实验同步",
                        subtitle = "同步实验教学课表",
                        onClick = {
                            showMenuSheet = false
                            openLabSync()
                        },
                    )
                    MenuDivider()
                    MenuItem(
                        icon = Icons.Rounded.Add,
                        iconBg = Color(0xFF007AFF),
                        label = "添加课程",
                        subtitle = "手动创建自定义课程时段",
                        onClick = {
                            showMenuSheet = false
                            editingCourse = null to emptyList()
                        },
                    )
                    MenuDivider()
                    MenuItem(
                        icon = Icons.Rounded.QrCodeScanner,
                        iconBg = Color(0xFFFF9500),
                        label = "扫码导入",
                        subtitle = "扫描课程或配色分享二维码",
                        onClick = {
                            showMenuSheet = false
                            onOpenScanner()
                        },
                    )
                    MenuDivider()
                    MenuItem(
                        icon = Icons.Rounded.Palette,
                        iconBg = Color(0xFF5856D6),
                        label = "配色与外观",
                        subtitle = "切换主题配色、壁纸与卡片样式",
                        onClick = {
                            showMenuSheet = false
                            onOpenAppearance()
                        },
                    )
                }
            }
        }
    }

    if (showWeekPicker) {
        WeekPickerBottomSheet(
            selectedWeek = uiState.selectedWeek,
            currentActualWeek = uiState.currentActualWeek,
            onSelectWeek = viewModel::selectWeek,
            onJumpToCurrent = viewModel::jumpToCurrentWeek,
            onDismiss = { showWeekPicker = false },
        )
    }

    activeCluster?.let { cluster ->
        CourseDetailBottomSheet(
            cluster = cluster,
            allCourses = uiState.courses,
            selectedPalette = uiState.selectedPalette,
            onDismiss = { activeCluster = null },
            onEditCourse = { name, slots ->
                editingCourse = name to slots
            },
            onDeleteCourse = { name, source -> viewModel.deleteCourseByName(name, source) },
            onColorOverride = { name, hex -> viewModel.setCourseColorOverride(name, hex) },
            onShareCourse = { name, teacher, slots ->
                activeCluster = null
                sharingCourse = Triple(name, teacher, slots)
            },
        )
    }

    editingCourse?.let { (prevName, prevSlots) ->
        ManualCourseEditorDialog(
            initialCourseName = prevName,
            initialSlots = prevSlots,
            defaultWeek = uiState.selectedWeek,
            onDismiss = { editingCourse = null },
            onSave = { previousName, slots ->
                editingCourse = null
                viewModel.saveManualCourse(previousName, slots)
            },
        )
    }

    sharingCourse?.let { (name, teacher, slots) ->
        CourseQrShareSheet(
            courseName = name,
            teacher = teacher,
            slots = slots,
            onDismiss = { sharingCourse = null },
        )
    }

    if (showSyncSheet) {
        SyncBottomSheet(
            uiState = uiState,
            onSyncAcademic = viewModel::syncAcademicSchedule,
            onSubmitSmsCode = viewModel::submitSmsCode,
            onCancelSmsChallenge = viewModel::cancelSmsChallenge,
            onStartMobileAuth = { viewModel.startMobileAuth() },
            onRefreshMobileCaptcha = viewModel::refreshMobileCaptcha,
            onSendMobileSms = viewModel::sendMobileSms,
            onSubmitMobileLogin = viewModel::submitMobileLogin,
            onStartLabSync = viewModel::startLabSync,
            onSubmitLabSync = viewModel::submitLabSync,
            onClearSyncState = viewModel::clearSyncState,
            onDismiss = { showSyncSheet = false },
        )
    }

    uiState.pendingShareImport?.let { shareResult ->
        ShareImportPreviewDialog(
            result = shareResult,
            onConfirm = viewModel::confirmShareImport,
            onDismiss = viewModel::dismissShareImport,
        )
    }
}

private data class FabActionItem(
    val label: String,
    val icon: ImageVector,
    val color: Color,
    val delayMs: Int,
    val onClick: () -> Unit,
)

@Composable
private fun ExpandableScheduleFab(
    expanded: Boolean,
    isDark: Boolean,
    onToggle: () -> Unit,
    onSyncAcademic: () -> Unit,
    onSyncLab: () -> Unit,
    onScanImport: () -> Unit,
    onAddCourse: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val actions = listOf(
        FabActionItem("教务同步", Icons.Rounded.Sync, Color(0xFF34C759), 90, onSyncAcademic),
        FabActionItem("实验同步", Icons.Rounded.Science, Color(0xFFAF52DE), 60, onSyncLab),
        FabActionItem("扫码导入", Icons.Rounded.QrCodeScanner, Color(0xFFFF9500), 30, onScanImport),
        FabActionItem("添加课程", Icons.Rounded.Add, Color(0xFF007AFF), 0, onAddCourse),
    )

    val rotation by animateFloatAsState(
        targetValue = if (expanded) 45f else 0f,
        animationSpec = spring(
            dampingRatio = 0.6f,
            stiffness = 400f,
        ),
        label = "fabIconRotation",
    )

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        actions.forEach { action ->
            AnimatedVisibility(
                visible = expanded,
                enter = fadeIn(tween(durationMillis = 150, delayMillis = action.delayMs)) +
                    slideInVertically(
                        initialOffsetY = { it / 2 },
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioMediumBouncy,
                            stiffness = Spring.StiffnessMedium,
                        ),
                    ) +
                    scaleIn(
                        initialScale = 0.8f,
                        animationSpec = spring(
                            dampingRatio = 0.65f,
                            stiffness = 420f,
                        ),
                    ),
                exit = fadeOut(tween(110)) +
                    slideOutVertically(targetOffsetY = { it / 2 }) +
                    scaleOut(targetScale = 0.8f),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.bounceClickable(scaleDown = 0.92f, onClick = action.onClick),
                ) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (isDark) Color(0xFF26292E) else Color.White,
                        shadowElevation = 6.dp,
                    ) {
                        Text(
                            text = action.label,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(46.dp)
                            .shadow(
                                elevation = 8.dp,
                                shape = CircleShape,
                                ambientColor = action.color.copy(alpha = 0.35f),
                                spotColor = action.color.copy(alpha = 0.35f),
                            )
                            .clip(CircleShape)
                            .background(action.color),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = action.icon,
                            contentDescription = action.label,
                            tint = Color.White,
                            modifier = Modifier.size(21.dp),
                        )
                    }
                }
            }
        }

        val primaryBlue = Color(0xFF007AFF)
        Box(
            modifier = Modifier
                .size(56.dp)
                .shadow(
                    elevation = 12.dp,
                    shape = CircleShape,
                    ambientColor = primaryBlue.copy(alpha = 0.4f),
                    spotColor = primaryBlue.copy(alpha = 0.4f),
                )
                .clip(CircleShape)
                .background(primaryBlue)
                .bounceClickable(scaleDown = 0.9f, onClick = onToggle),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Add,
                contentDescription = if (expanded) "收起操作" else "更多课表操作",
                tint = Color.White,
                modifier = Modifier
                    .size(26.dp)
                    .graphicsLayer { rotationZ = rotation },
            )
        }
    }
}

private const val MAX_WALLPAPER_DIM = 1440
