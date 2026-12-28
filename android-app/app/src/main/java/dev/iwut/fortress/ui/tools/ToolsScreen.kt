package dev.iwut.fortress.ui.tools

import android.Manifest
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.net.toUri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Wallpaper
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.iwut.fortress.calendar.CalendarSyncManager
import dev.iwut.fortress.data.PaletteEntity
import dev.iwut.fortress.qr.QrCodec
import dev.iwut.fortress.security.PanicWipeManager
import dev.iwut.fortress.ui.components.QrSharePreviewContent
import dev.iwut.fortress.ui.components.SettingToggleRow
import dev.iwut.fortress.ui.components.StatusBanner
import dev.iwut.fortress.ui.components.decodeSampledBitmap
import dev.iwut.fortress.ui.parsePaletteColor
import dev.iwut.fortress.ui.parsePaletteColorsJson
import dev.iwut.fortress.ui.parsePaletteOverridesJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.iwut_core.PaletteColorOverride
import uniffi.iwut_core.SharedPalettePayload
import uniffi.iwut_core.encodePaletteShare
import java.io.File
import kotlin.math.roundToInt

private val REMINDER_LEAD_OPTIONS = listOf(5, 10, 15, 20, 30)
private val DEFAULT_CUSTOM_COLORS = listOf(
    "#3B82F6",
    "#10B981",
    "#F59E0B",
    "#EF4444",
    "#8B5CF6",
    "#06B6D4",
    "#EC4899",
    "#6366F1",
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ToolsScreen(
    uiState: ToolsUiState,
    viewModel: ToolsViewModel,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    var showShareQrPalette by remember { mutableStateOf<PaletteEntity?>(null) }
    var showCreatePaletteDialog by remember { mutableStateOf(false) }

    var sliderOpacity by remember(uiState.settings.cardOpacity) {
        mutableFloatStateOf(uiState.settings.cardOpacity)
    }
    var sliderCorner by remember(uiState.settings.cardCornerRadiusDp) {
        mutableFloatStateOf(uiState.settings.cardCornerRadiusDp)
    }
    var sliderBlur by remember(uiState.settings.wallpaperBlurDp) {
        mutableFloatStateOf(uiState.settings.wallpaperBlurDp)
    }

    var previewBitmap by remember(uiState.settings.wallpaperUri) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(uiState.settings.wallpaperUri) {
        val uriStr = uiState.settings.wallpaperUri
        previewBitmap = if (uriStr.isNullOrBlank()) {
            null
        } else {
            withContext(Dispatchers.IO) { decodeSampledBitmap(context, uriStr.toUri(), maxDim = 480) }
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshSystemPermissions()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val wallpaperPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { pickedUri ->
        if (pickedUri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val savedUri = withContext(Dispatchers.IO) {
                copyWallpaperToPrivateStorage(context, pickedUri)
            }
            if (savedUri != null) {
                viewModel.setWallpaperUri(savedUri)
            } else {
                viewModel.showError("壁纸导入失败，请尝试其他图片")
            }
        }
    }

    var pendingReminderAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val notificationPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        viewModel.refreshSystemPermissions()
        val action = pendingReminderAction
        pendingReminderAction = null
        if (granted) {
            action?.invoke()
        } else {
            viewModel.showError("未授予通知权限，无法开启提醒")
        }
    }

    var pendingCalendarSync by remember { mutableStateOf(false) }
    val calendarPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        viewModel.refreshSystemPermissions()
        val allGranted = results[Manifest.permission.READ_CALENDAR] == true &&
            results[Manifest.permission.WRITE_CALENDAR] == true
        val shouldSync = pendingCalendarSync
        pendingCalendarSync = false
        if (allGranted && shouldSync) {
            viewModel.syncToSystemCalendar()
        } else if (!allGranted) {
            viewModel.showError("未授予日历读写权限")
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        TopAppBar(
            navigationIcon = {
                if (onBack != null) {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "返回",
                        )
                    }
                }
            },
            title = {
                Text(
                    text = "外观与工具",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )
            },
        )

        val bannerMessage = uiState.errorMessage ?: uiState.feedbackMessage
        if (bannerMessage != null) {
            StatusBanner(
                message = bannerMessage,
                isError = uiState.errorMessage != null,
                onDismiss = viewModel::clearMessages,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // --- 1. Appearance & Palettes ---
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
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
                            Text(
                                text = "主题配色与外观",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            TextButton(onClick = { showCreatePaletteDialog = true }) {
                                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("新建配色")
                            }
                        }

                        // Horizontal picker for 10 built-in + custom palettes
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            uiState.palettes.forEach { palette ->
                                PaletteChipCard(
                                    palette = palette,
                                    onSelect = { viewModel.selectPalette(palette.name) },
                                    onDelete = if (!palette.isBuiltin) {
                                        { viewModel.deleteCustomPalette(palette.name) }
                                    } else {
                                        null
                                    },
                                )
                            }
                        }

                        uiState.selectedPalette?.let { selected ->
                            OutlinedButton(
                                onClick = { showShareQrPalette = selected },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(Icons.Rounded.QrCode2, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("分享当前配色二维码（${selected.name}）")
                            }
                        }

                        HorizontalDivider()

                        // Live mini preview card
                        AppearanceMiniPreview(
                            palette = uiState.selectedPalette,
                            wallpaperBitmap = previewBitmap,
                            opacity = sliderOpacity,
                            cornerRadiusDp = sliderCorner,
                            blurDp = sliderBlur,
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    wallpaperPicker.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                                    )
                                },
                            ) {
                                Icon(Icons.Rounded.Wallpaper, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("选择本地壁纸")
                            }
                            if (!uiState.settings.wallpaperUri.isNullOrBlank()) {
                                OutlinedButton(onClick = viewModel::clearWallpaper) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "清除壁纸")
                                }
                            }
                        }

                        Text(
                            text = "卡片不透明度：${(sliderOpacity * 100).roundToInt()}%",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Slider(
                            value = sliderOpacity,
                            onValueChange = { sliderOpacity = it },
                            onValueChangeFinished = { viewModel.updateCardOpacity(sliderOpacity) },
                            valueRange = 0.3f..1.0f,
                        )

                        Text(
                            text = "卡片圆角：${sliderCorner.roundToInt()} dp",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Slider(
                            value = sliderCorner,
                            onValueChange = { sliderCorner = it },
                            onValueChangeFinished = { viewModel.updateCardCornerRadius(sliderCorner) },
                            valueRange = 0f..20f,
                        )

                        Text(
                            text = "壁纸模糊度：${sliderBlur.roundToInt()} dp",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Slider(
                            value = sliderBlur,
                            onValueChange = { sliderBlur = it },
                            onValueChangeFinished = { viewModel.updateWallpaperBlur(sliderBlur) },
                            valueRange = 0f..24f,
                        )

                        SettingToggleRow(
                            title = "始终显示午间与傍晚节次",
                            subtitle = "展开第 6、7、13 节（关闭时仅在该时段有课时显示）",
                            checked = uiState.settings.showMiddaySections,
                            onCheckedChange = viewModel::setShowMiddaySections,
                        )
                    }
                }
            }

            // --- 2. Reminders ---
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "课程与考试提醒",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PermissionBadge(
                                label = "通知权限",
                                granted = uiState.notificationsGranted,
                            )
                            PermissionBadge(
                                label = "精准闹钟",
                                granted = uiState.dndStatus.exactAlarmAccess,
                            )
                        }

                        if (!uiState.dndStatus.exactAlarmAccess && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            OutlinedButton(onClick = { openExactAlarmSettings(context) }) {
                                Text("前往授予精准闹钟权限")
                            }
                        }

                        SettingToggleRow(
                            title = "课前倒计时提醒",
                            subtitle = "提前提醒即将开始的课程",
                            checked = uiState.settings.courseReminderEnabled,
                            onCheckedChange = { enable ->
                                if (enable && !uiState.notificationsGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    pendingReminderAction = { viewModel.setCourseReminderEnabled(true) }
                                    notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                } else {
                                    viewModel.setCourseReminderEnabled(enable)
                                }
                            },
                        )

                        Text(
                            text = "提前提醒时间",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            REMINDER_LEAD_OPTIONS.forEach { mins ->
                                FilterChip(
                                    selected = uiState.settings.reminderMinutes == mins,
                                    onClick = { viewModel.setReminderMinutes(mins) },
                                    label = { Text("${mins}分钟") },
                                )
                            }
                        }

                        HorizontalDivider()

                        SettingToggleRow(
                            title = "考试提醒",
                            subtitle = "考前一天 22:00 与考前 1 小时自动提醒",
                            checked = uiState.settings.examReminderEnabled,
                            onCheckedChange = { enable ->
                                if (enable && !uiState.notificationsGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    pendingReminderAction = { viewModel.setExamReminderEnabled(true) }
                                    notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                } else {
                                    viewModel.setExamReminderEnabled(enable)
                                }
                            },
                        )
                    }
                }
            }

            // --- 3. Auto-DND ---
            item {
                val policyAccess = uiState.dndStatus.policyAccess
                val exactAccess = uiState.dndStatus.exactAlarmAccess
                val ruleEnabled = uiState.dndStatus.ruleEnabled

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "上课自动勿扰",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "上课时自动开启勿扰，下课自动恢复",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            PermissionBadge(label = "勿扰策略权限", granted = policyAccess)
                            PermissionBadge(label = "精准闹钟", granted = exactAccess)
                            PermissionBadge(label = "系统规则启用", granted = ruleEnabled)
                        }

                        SettingToggleRow(
                            title = "启用上课自动勿扰",
                            subtitle = "上课时段自动切换至优先勿扰，下课自动恢复",
                            checked = uiState.settings.courseDndEnabled,
                            onCheckedChange = viewModel::setCourseDndEnabled,
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (!policyAccess) {
                                OutlinedButton(
                                    modifier = Modifier.weight(1f),
                                    onClick = { openDndPolicySettings(context) },
                                ) {
                                    Text("授予勿扰权限")
                                }
                            }
                            if (!exactAccess && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                OutlinedButton(
                                    modifier = Modifier.weight(1f),
                                    onClick = { openExactAlarmSettings(context) },
                                ) {
                                    Text("精准闹钟设置")
                                }
                            }
                        }
                    }
                }
            }

            // --- 4. System Calendar Sync ---
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "系统日历同步",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "将课表写入系统日历，支持随时清除",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        CalendarOptionRow(
                            title = "课表本地日历",
                            subtitle = "保存在本机日历，随时可一键清除",
                            checked = CalendarSyncManager.LOCAL_CALENDAR_ID in uiState.selectedCalendarIds,
                            onToggle = {
                                viewModel.toggleCalendarSelection(CalendarSyncManager.LOCAL_CALENDAR_ID)
                            },
                        )

                        uiState.writableCalendars.forEach { cal ->
                            CalendarOptionRow(
                                title = cal.displayName,
                                subtitle = cal.accountName.ifBlank { "设备可写日历" },
                                checked = cal.id in uiState.selectedCalendarIds,
                                onToggle = { viewModel.toggleCalendarSelection(cal.id) },
                            )
                        }

                        if (!uiState.calendarPermissionGranted) {
                            OutlinedButton(
                                onClick = {
                                    calendarPermLauncher.launch(
                                        arrayOf(
                                            Manifest.permission.READ_CALENDAR,
                                            Manifest.permission.WRITE_CALENDAR,
                                        ),
                                    )
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("授权日历权限以查看设备日历")
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                modifier = Modifier.weight(1f),
                                enabled = !uiState.isBusy,
                                onClick = {
                                    if (uiState.calendarPermissionGranted) {
                                        viewModel.syncToSystemCalendar()
                                    } else {
                                        pendingCalendarSync = true
                                        calendarPermLauncher.launch(
                                            arrayOf(
                                                Manifest.permission.READ_CALENDAR,
                                                Manifest.permission.WRITE_CALENDAR,
                                            ),
                                        )
                                    }
                                },
                            ) {
                                Text("同步到系统日历")
                            }
                            OutlinedButton(
                                modifier = Modifier.weight(1f),
                                enabled = !uiState.isBusy,
                                onClick = viewModel::clearSyncedCalendars,
                            ) {
                                Text("清除已同步日历")
                            }
                        }
                    }
                }
            }

            // --- 5. Dual Desktop Widgets ---
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "双桌面小组件",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "支持小号（今日下一节）与中号（今日课表）桌面小组件，并在下课与每日 00:00:01 自动刷新。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        SettingToggleRow(
                            title = "小组件隐私遮罩",
                            subtitle = "在桌面上隐藏课程名称与教室详情",
                            checked = uiState.settings.widgetPrivacyMask,
                            onCheckedChange = viewModel::setWidgetPrivacyMask,
                        )

                        OutlinedButton(
                            onClick = viewModel::refreshWidgetsNow,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("立即刷新小组件")
                        }
                    }
                }
            }
        }
    }

    showShareQrPalette?.let { palette ->
        PaletteQrShareDialog(
            palette = palette,
            onDismiss = { showShareQrPalette = null },
        )
    }

    if (showCreatePaletteDialog) {
        CreateCustomPaletteDialog(
            onDismiss = { showCreatePaletteDialog = false },
            onCreate = { name, colors ->
                showCreatePaletteDialog = false
                viewModel.createCustomPalette(name, colors)
            },
        )
    }
}

@Composable
private fun PaletteChipCard(
    palette: PaletteEntity,
    onSelect: () -> Unit,
    onDelete: (() -> Unit)?,
) {
    val swatches = remember(palette.colorsJson) {
        parsePaletteColorsJson(palette.colorsJson)
            .take(4)
            .mapNotNull { parsePaletteColor(it, opacityOverride = 1f) }
    }
    val borderColor = if (palette.isSelected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }

    Surface(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .border(
                width = if (palette.isSelected) 2.dp else 1.dp,
                color = borderColor,
                shape = RoundedCornerShape(12.dp),
            )
            .clickable(onClick = onSelect),
        color = if (palette.isSelected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
        },
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = palette.name,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (palette.isSelected) FontWeight.SemiBold else FontWeight.Medium,
                )
                if (palette.isSelected) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
                if (onDelete != null) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = "删除配色",
                        modifier = Modifier
                            .size(16.dp)
                            .clickable(onClick = onDelete),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                swatches.forEach { color ->
                    Box(
                        modifier = Modifier
                            .size(14.dp)
                            .clip(CircleShape)
                            .background(color),
                    )
                }
            }
        }
    }
}

@Composable
private fun AppearanceMiniPreview(
    palette: PaletteEntity?,
    wallpaperBitmap: Bitmap?,
    opacity: Float,
    cornerRadiusDp: Float,
    blurDp: Float,
) {
    val swatches = remember(palette?.colorsJson, opacity) {
        val raw = palette?.let { parsePaletteColorsJson(it.colorsJson) }.orEmpty()
        raw.take(3).mapNotNull { parsePaletteColor(it, opacityOverride = opacity) }
            .ifEmpty {
                listOf(
                    Color(0xFF5B9BD5).copy(alpha = opacity),
                    Color(0xFF70AD47).copy(alpha = opacity),
                    Color(0xFFED7D31).copy(alpha = opacity),
                )
            }
    }
    val shape = RoundedCornerShape(cornerRadiusDp.coerceIn(0f, 20f).dp)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(92.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        wallpaperBitmap?.let { bmp ->
            val blurMod = if (blurDp > 0f) Modifier.blur(blurDp.coerceAtMost(24f).dp) else Modifier
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .then(blurMod),
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.12f)),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val labels = listOf("高等数学\n@鉴主101", "大学物理\n@东院202", "数据结构\n@博学北301")
            swatches.forEachIndexed { index, color ->
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxSize()
                        .clip(shape)
                        .background(color)
                        .padding(8.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(
                        text = labels.getOrElse(index) { "示例课程" },
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }
    }
}

@Composable
private fun PaletteQrShareDialog(
    palette: PaletteEntity,
    onDismiss: () -> Unit,
) {
    var shareState by remember(palette) { mutableStateOf<Result<Pair<String, Bitmap>>?>(null) }

    // Off-main-thread encoding + ZXing QR generation.
    LaunchedEffect(palette) {
        shareState = withContext(Dispatchers.Default) {
            runCatching {
                val colors = parsePaletteColorsJson(palette.colorsJson)
                val overrides = parsePaletteOverridesJson(palette.overridesJson)
                    .map { (course, color) -> PaletteColorOverride(courseName = course, color = color) }
                val payload = SharedPalettePayload(
                    name = palette.name,
                    version = 1u,
                    colors = colors,
                    overrides = overrides,
                )
                val url = encodePaletteShare(payload)
                val bitmap = QrCodec.generateQrBitmap(url, sizePx = 640)
                url to bitmap
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("分享配色「${palette.name}」") },
        text = {
            QrSharePreviewContent(
                shareState = shareState,
                contentDescription = "配色分享二维码",
                clipboardLabel = "配色分享",
            )
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭")
            }
        },
    )
}

@Composable
private fun CreateCustomPaletteDialog(
    onDismiss: () -> Unit,
    onCreate: (name: String, colors: List<String>) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var colorsText by remember { mutableStateOf(DEFAULT_CUSTOM_COLORS.joinToString(", ")) }
    var localError by remember { mutableStateOf<String?>(null) }

    val parsedColors = remember(colorsText) {
        parseCustomPaletteColorTokens(colorsText)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("新建自定义配色") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = {
                        name = it
                        localError = null
                    },
                    label = { Text("配色名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = colorsText,
                    onValueChange = {
                        colorsText = it
                        localError = null
                    },
                    label = { Text("色值列表（逗号分隔 #RRGGBB 或 rgba）") },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    parsedColors.forEach { raw ->
                        val color = parsePaletteColor(raw, opacityOverride = 1f)
                        if (color != null) {
                            Box(
                                modifier = Modifier
                                    .size(20.dp)
                                    .clip(CircleShape)
                                    .background(color),
                            )
                        }
                    }
                }
                localError?.let { msg ->
                    Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val trimmed = name.trim()
                    when {
                        trimmed.isEmpty() -> localError = "请输入配色名称"
                        parsedColors.isEmpty() -> localError = "请至少填写一个有效色值（如 #3B82F6）"
                        else -> onCreate(trimmed, parsedColors)
                    }
                },
            ) {
                Text("创建并应用")
            }
        },
    )
}

private val CUSTOM_PALETTE_COLOR_REGEX = Regex(
    """rgba?\([^)]*\)|#[0-9a-fA-F]{3,8}""",
    RegexOption.IGNORE_CASE,
)

internal fun parseCustomPaletteColorTokens(rawText: String): List<String> =
    CUSTOM_PALETTE_COLOR_REGEX.findAll(rawText)
        .map { match -> normalizePaletteColorToken(match.value) }
        .filter { parsePaletteColor(it) != null }
        .toList()

internal fun normalizePaletteColorToken(raw: String): String {
    val token = raw.trim()
    if (token.startsWith("#") && token.length == 4) {
        val r = token[1]
        val g = token[2]
        val b = token[3]
        return "#$r$r$g$g$b$b"
    }
    return token
}

@Composable
private fun PermissionBadge(label: String, granted: Boolean) {
    Surface(
        color = if (granted) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.errorContainer
        },
        shape = RoundedCornerShape(8.dp),
    ) {
        Text(
            text = "$label：${if (granted) "已就绪" else "未授权"}",
            style = MaterialTheme.typography.labelSmall,
            color = if (granted) {
                MaterialTheme.colorScheme.onSecondaryContainer
            } else {
                MaterialTheme.colorScheme.onErrorContainer
            },
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun CalendarOptionRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onToggle: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = { onToggle() })
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun openDndPolicySettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

private fun openExactAlarmSettings(context: Context) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        runCatching {
            val intent = Intent(
                Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                "package:${context.packageName}".toUri(),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }
}

private fun copyWallpaperToPrivateStorage(context: Context, pickedUri: Uri): String? {
    val dir = File(context.filesDir, PanicWipeManager.WALLPAPERS_DIR).apply { mkdirs() }
    val stamp = System.currentTimeMillis()
    val prefix = ToolsViewModel.WALLPAPER_FILE_PREFIX
    var suffix = 0
    var targetFile = File(dir, "$prefix${stamp}.img")
    while (targetFile.exists()) {
        suffix += 1
        targetFile = File(dir, "$prefix${stamp}_${suffix}.img")
    }
    val tempFile = File(dir, "${targetFile.nameWithoutExtension}.tmp")
    return try {
        val input = context.contentResolver.openInputStream(pickedUri) ?: return null
        input.use { src ->
            tempFile.outputStream().use { dst ->
                src.copyTo(dst)
            }
        }
        check(tempFile.renameTo(targetFile)) { "Wallpaper rename failed" }
        // Clean up older wallpaper files only after the new file is atomically in place.
        dir.listFiles()?.forEach { file ->
            if (file != targetFile && (file.name == "bg.img" || (file.name.startsWith(prefix) && file.name.endsWith(".img")))) {
                file.delete()
            }
        }
        Uri.fromFile(targetFile).toString()
    } catch (_: Exception) {
        tempFile.delete()
        null
    }
}
