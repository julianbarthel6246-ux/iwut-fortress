package dev.iwut.fortress.ui.schedule

import android.graphics.Bitmap
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import dev.iwut.fortress.data.CourseEntity
import dev.iwut.fortress.notification.CampusTime
import dev.iwut.fortress.qr.QrScannerScreen
import dev.iwut.fortress.ui.ScheduleGrid
import dev.iwut.fortress.ui.components.decodeSampledBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScheduleScreen(
    uiState: ScheduleUiState,
    viewModel: ScheduleViewModel,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val pagerState = rememberPagerState(
        initialPage = (uiState.selectedWeek - 1).coerceIn(0, CampusTime.MAX_WEEK - 1),
        pageCount = { CampusTime.MAX_WEEK },
    )

    var showWeekPicker by remember { mutableStateOf(false) }
    var showSyncSheet by remember { mutableStateOf(false) }
    var showQrScanner by remember { mutableStateOf(false) }
    var activeCluster by remember { mutableStateOf<CourseSlotCluster?>(null) }
    var editingCourse by remember { mutableStateOf<Pair<String?, List<CourseEntity>>?>(null) }
    var sharingCourse by remember { mutableStateOf<Triple<String, String, List<CourseEntity>>?>(null) }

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

    Box(modifier = modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .clickable { showWeekPicker = true }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = "第 ${uiState.selectedWeek} 周",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Icon(
                                        imageVector = Icons.Rounded.KeyboardArrowDown,
                                        contentDescription = "选择周次",
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                val subtitle = uiState.profile?.termCode?.takeIf { it.isNotBlank() }
                                    ?: "离线硬件加密课表"
                                Text(
                                    text = subtitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        if (uiState.selectedWeek != uiState.currentActualWeek) {
                            AssistChip(
                                onClick = { viewModel.jumpToCurrentWeek() },
                                label = { Text("本周") },
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = { showQrScanner = true }) {
                        Icon(Icons.Rounded.QrCodeScanner, contentDescription = "扫码导入")
                    }
                    IconButton(onClick = { editingCourse = null to emptyList() }) {
                        Icon(Icons.Rounded.Add, contentDescription = "添加课程")
                    }
                    IconButton(
                        onClick = {
                            if (uiState.syncState is SyncState.Success) {
                                viewModel.clearSyncState()
                            }
                            showSyncSheet = true
                        },
                    ) {
                        Icon(Icons.Rounded.Sync, contentDescription = "同步课表")
                    }
                },
            )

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

        val syncSuccessNotice = (uiState.syncState as? SyncState.Success)
            ?.takeIf { !showSyncSheet && it.closeSheet }
        val snackbarMessage = uiState.activeError ?: syncSuccessNotice?.message
        if (snackbarMessage != null) {
            Snackbar(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(16.dp),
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

        if (showQrScanner) {
            QrScannerScreen(
                onQrScanned = { rawText ->
                    showQrScanner = false
                    viewModel.ingestShareText(rawText)
                },
                onClose = { showQrScanner = false },
            )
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

private const val MAX_WALLPAPER_DIM = 1440
