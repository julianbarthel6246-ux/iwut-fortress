package dev.iwut.fortress.ui.tools

import android.Manifest
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.EventNote
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DoNotDisturbOn
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Opacity
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RoundedCorner
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.ViewAgenda
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Wallpaper
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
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
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.iwut.fortress.calendar.CalendarSyncManager
import dev.iwut.fortress.data.PaletteEntity
import dev.iwut.fortress.qr.QrCodec
import dev.iwut.fortress.security.PanicWipeManager
import dev.iwut.fortress.ui.components.AppleConfirmSheet
import dev.iwut.fortress.ui.components.AppleSubScreenScaffold
import dev.iwut.fortress.ui.components.AppleSwitch
import dev.iwut.fortress.ui.components.FortressBottomSheet
import dev.iwut.fortress.ui.components.MenuDivider
import dev.iwut.fortress.ui.components.MenuGroup
import dev.iwut.fortress.ui.components.MenuItem
import dev.iwut.fortress.ui.components.QrSharePreviewContent
import dev.iwut.fortress.ui.components.SquircleShape
import dev.iwut.fortress.ui.components.StatusBanner
import dev.iwut.fortress.ui.components.bounceClickable
import dev.iwut.fortress.ui.components.decodeSampledBitmap
import dev.iwut.fortress.ui.parsePaletteColor
import dev.iwut.fortress.ui.parsePaletteColorsJson
import dev.iwut.fortress.ui.parsePaletteOverridesJson
import dev.iwut.fortress.ui.resolveBlendedTextColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.iwut_core.PaletteColorOverride
import uniffi.iwut_core.SharedPalettePayload
import uniffi.iwut_core.encodePaletteShare
import java.io.File
import kotlin.math.roundToInt

private val REMINDER_LEAD_OPTIONS = listOf(5, 10, 15, 20, 30)

internal val CURATED_PALETTE_SWATCHES = listOf(
    "#76BDFF", "#54D6B0", "#FFA088", "#BCB0FF", "#FFA1C4", "#57CCE8",
    "#FFBE63", "#7FD47B", "#DAA3FA", "#9CBDFF", "#3474D4", "#1F8267",
    "#C24F36", "#6254C9", "#BC4372", "#207A9E", "#AE6516", "#3E7E42",
    "#007AFF", "#34C759", "#FF9500", "#FF3B30", "#AF52DE", "#64748B",
)

// =====================================================================
// 1. 外观与配色 (AppearanceScreen)
// =====================================================================
@Composable
fun AppearanceScreen(
    uiState: ToolsUiState,
    viewModel: ToolsViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val hasWallpaper = !uiState.settings.wallpaperUri.isNullOrBlank()

    var showShareQrPalette by remember { mutableStateOf<PaletteEntity?>(null) }
    var showCreatePaletteSheet by remember { mutableStateOf(false) }
    var showWallpaperSheet by remember { mutableStateOf(false) }
    var showManagePalettesSheet by remember { mutableStateOf(false) }
    var deletePaletteTarget by remember { mutableStateOf<PaletteEntity?>(null) }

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

    val customPalettes = remember(uiState.palettes) {
        uiState.palettes.filter { !it.isBuiltin }
    }

    AppleSubScreenScaffold(
        title = "外观与配色",
        onBack = onBack,
        modifier = modifier,
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 14.dp,
                bottom = navBarBottom + 28.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            val bannerMessage = uiState.errorMessage ?: uiState.feedbackMessage
            if (bannerMessage != null) {
                item(key = "banner") {
                    StatusBanner(
                        message = bannerMessage,
                        isError = uiState.errorMessage != null,
                        onDismiss = viewModel::clearMessages,
                    )
                }
            }

            // Live preview card at top
            item(key = "preview") {
                AppearanceMiniPreview(
                    palette = uiState.selectedPalette,
                    wallpaperBitmap = previewBitmap,
                    opacity = sliderOpacity,
                    cornerRadiusDp = sliderCorner,
                    blurDp = sliderBlur,
                )
            }

            // Palettes group
            item(key = "palettes") {
                MenuGroup(title = "配色方案") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 14.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        uiState.palettes.forEach { palette ->
                            PaletteSwatchCard(
                                palette = palette,
                                onSelect = { viewModel.selectPalette(palette.name) },
                            )
                        }
                    }
                    MenuDivider(startPadding = 16.dp)
                    MenuItem(
                        icon = Icons.Rounded.Add,
                        iconBg = Color(0xFF007AFF),
                        label = "新建配色",
                        onClick = { showCreatePaletteSheet = true },
                    )
                    if (customPalettes.isNotEmpty()) {
                        MenuDivider()
                        MenuItem(
                            icon = Icons.Rounded.DeleteOutline,
                            iconBg = Color(0xFFFF3B30),
                            label = "管理自定义配色",
                            value = "${customPalettes.size} 个",
                            onClick = { showManagePalettesSheet = true },
                        )
                    }
                    uiState.selectedPalette?.let { selected ->
                        MenuDivider()
                        MenuItem(
                            icon = Icons.Rounded.QrCode2,
                            iconBg = Color(0xFF5856D6),
                            label = "分享当前配色",
                            value = selected.name,
                            onClick = { showShareQrPalette = selected },
                        )
                    }
                }
            }

            // Wallpaper group
            item(key = "wallpaper") {
                MenuGroup(title = "课表壁纸") {
                    MenuItem(
                        icon = Icons.Rounded.Wallpaper,
                        iconBg = Color(0xFFFF2D55),
                        label = "背景壁纸",
                        value = if (hasWallpaper) "已设置" else "未设置",
                        onClick = { showWallpaperSheet = true },
                    )
                    AnimatedVisibility(
                        visible = hasWallpaper,
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut(),
                    ) {
                        Column {
                            MenuDivider()
                            StyleSliderRow(
                                icon = Icons.Rounded.Wallpaper,
                                iconBg = Color(0xFFAF52DE),
                                label = "壁纸模糊",
                                valueText = "${((sliderBlur / 24f) * 100).roundToInt()}%",
                                value = sliderBlur,
                                valueRange = 0f..24f,
                                onValueChange = { sliderBlur = it },
                                onValueChangeFinished = { viewModel.updateWallpaperBlur(sliderBlur) },
                            )
                        }
                    }
                }
            }

            // Card style group
            item(key = "style") {
                MenuGroup(
                    title = "课表样式",
                    footer = "关闭午间与傍晚节次后，第 6、7、13 节仅在该时段有课时自动显示。",
                ) {
                    StyleSliderRow(
                        icon = Icons.Rounded.Opacity,
                        iconBg = Color(0xFF0EA5E9),
                        label = "卡片透明度",
                        valueText = "${(sliderOpacity * 100).roundToInt()}%",
                        value = sliderOpacity,
                        valueRange = 0.3f..1.0f,
                        onValueChange = { sliderOpacity = it },
                        onValueChangeFinished = { viewModel.updateCardOpacity(sliderOpacity) },
                    )
                    MenuDivider()
                    StyleSliderRow(
                        icon = Icons.Rounded.RoundedCorner,
                        iconBg = Color(0xFF34C759),
                        label = "卡片圆角",
                        valueText = "${sliderCorner.roundToInt()}",
                        value = sliderCorner,
                        valueRange = 0f..20f,
                        onValueChange = { sliderCorner = it },
                        onValueChangeFinished = { viewModel.updateCardCornerRadius(sliderCorner) },
                    )
                    MenuDivider()
                    MenuItem(
                        icon = Icons.Rounded.ViewAgenda,
                        iconBg = Color(0xFFFF9500),
                        label = "显示午间与傍晚节次",
                        trailing = {
                            AppleSwitch(
                                checked = uiState.settings.showMiddaySections,
                                onCheckedChange = viewModel::setShowMiddaySections,
                            )
                        },
                    )
                }
            }
        }
    }

    if (showWallpaperSheet) {
        FortressBottomSheet(
            title = "课表壁纸",
            onDismiss = { showWallpaperSheet = false },
            scrollable = false,
        ) {
            MenuGroup {
                MenuItem(
                    icon = Icons.Rounded.Wallpaper,
                    iconBg = Color(0xFF007AFF),
                    label = "从相册选择图片",
                    onClick = {
                        showWallpaperSheet = false
                        wallpaperPicker.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                        )
                    },
                )
                if (hasWallpaper) {
                    MenuDivider()
                    MenuItem(
                        icon = Icons.Rounded.DeleteOutline,
                        iconBg = Color(0xFFFF3B30),
                        label = "移除当前壁纸",
                        labelColor = MaterialTheme.colorScheme.error,
                        onClick = {
                            showWallpaperSheet = false
                            viewModel.clearWallpaper()
                        },
                    )
                }
            }
        }
    }

    if (showManagePalettesSheet) {
        FortressBottomSheet(
            title = "管理自定义配色",
            onDismiss = { showManagePalettesSheet = false },
            scrollable = true,
        ) {
            MenuGroup {
                customPalettes.forEachIndexed { idx, palette ->
                    if (idx > 0) MenuDivider(startPadding = 16.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = palette.name,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val swatches = parsePaletteColorsJson(palette.colorsJson)
                                .take(5)
                                .mapNotNull { parsePaletteColor(it, opacityOverride = 1f) }
                            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                swatches.forEach { c ->
                                    Box(
                                        modifier = Modifier
                                            .size(12.dp)
                                            .clip(CircleShape)
                                            .background(c),
                                    )
                                }
                            }
                        }
                        TextButton(
                            onClick = {
                                showManagePalettesSheet = false
                                deletePaletteTarget = palette
                            },
                        ) {
                            Text("删除", color = MaterialTheme.colorScheme.error, maxLines = 1, softWrap = false)
                        }
                    }
                }
            }
        }
    }

    deletePaletteTarget?.let { target ->
        AppleConfirmSheet(
            title = "删除配色",
            description = "确定要删除自定义配色「${target.name}」吗？",
            confirmText = "删除",
            destructive = true,
            onDismiss = { deletePaletteTarget = null },
            onConfirm = {
                deletePaletteTarget = null
                viewModel.deleteCustomPalette(target.name)
            },
        )
    }

    showShareQrPalette?.let { palette ->
        PaletteQrShareSheet(
            palette = palette,
            onDismiss = { showShareQrPalette = null },
        )
    }

    if (showCreatePaletteSheet) {
        VisualCreatePaletteSheet(
            onDismiss = { showCreatePaletteSheet = false },
            onCreate = { name, colors ->
                showCreatePaletteSheet = false
                viewModel.createCustomPalette(name, colors)
            },
        )
    }
}

// =====================================================================
// 2. 提醒与勿扰 (RemindersScreen)
// =====================================================================
@Composable
fun RemindersScreen(
    uiState: ToolsUiState,
    viewModel: ToolsViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    var showLeadTimeSheet by remember { mutableStateOf(false) }
    var pendingReminderAction by remember { mutableStateOf<(() -> Unit)?>(null) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshSystemPermissions()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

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

    val needsNotifPermission = (uiState.settings.courseReminderEnabled || uiState.settings.examReminderEnabled) &&
        !uiState.notificationsGranted
    val needsExactAlarm = (uiState.settings.courseReminderEnabled || uiState.settings.courseDndEnabled) &&
        !uiState.dndStatus.exactAlarmAccess &&
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val needsDndPolicy = uiState.settings.courseDndEnabled && !uiState.dndStatus.policyAccess

    AppleSubScreenScaffold(
        title = "提醒与勿扰",
        onBack = onBack,
        modifier = modifier,
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 14.dp,
                bottom = navBarBottom + 28.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            val bannerMessage = uiState.errorMessage ?: uiState.feedbackMessage
            if (bannerMessage != null) {
                item(key = "banner") {
                    StatusBanner(
                        message = bannerMessage,
                        isError = uiState.errorMessage != null,
                        onDismiss = viewModel::clearMessages,
                    )
                }
            }

            item(key = "reminders") {
                MenuGroup(
                    title = "课程与考试提醒",
                    footer = "考试将在考前一天 22:00 与考前 1 小时提醒。",
                ) {
                    MenuItem(
                        icon = Icons.Rounded.NotificationsActive,
                        iconBg = Color(0xFF007AFF),
                        label = "课前提醒",
                        trailing = {
                            AppleSwitch(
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
                        },
                    )
                    MenuDivider()
                    MenuItem(
                        icon = Icons.Rounded.Schedule,
                        iconBg = Color(0xFF34C759),
                        label = "提前时间",
                        value = "${uiState.settings.reminderMinutes} 分钟",
                        onClick = { showLeadTimeSheet = true },
                    )
                    MenuDivider()
                    MenuItem(
                        icon = Icons.AutoMirrored.Rounded.EventNote,
                        iconBg = Color(0xFFFF9500),
                        label = "考试提醒",
                        trailing = {
                            AppleSwitch(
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
                        },
                    )
                }
            }

            item(key = "dnd") {
                MenuGroup(
                    title = "上课自动勿扰",
                    footer = "上课时段自动切换至勿扰模式，下课后自动恢复。",
                ) {
                    MenuItem(
                        icon = Icons.Rounded.DoNotDisturbOn,
                        iconBg = Color(0xFF5856D6),
                        label = "上课时自动勿扰",
                        trailing = {
                            AppleSwitch(
                                checked = uiState.settings.courseDndEnabled,
                                onCheckedChange = viewModel::setCourseDndEnabled,
                            )
                        },
                    )
                }
            }

            if (needsNotifPermission || needsExactAlarm || needsDndPolicy) {
                item(key = "permissions") {
                    MenuGroup(
                        title = "待完成授权",
                        footer = "授予所需系统权限后，提醒与自动勿扰将按时生效。",
                    ) {
                        var first = true
                        if (needsNotifPermission) {
                            first = false
                            MenuItem(
                                icon = Icons.Rounded.NotificationsActive,
                                iconBg = Color(0xFFFF3B30),
                                label = "允许发送通知",
                                value = "去开启",
                                onClick = {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    }
                                },
                            )
                        }
                        if (needsExactAlarm) {
                            if (!first) MenuDivider()
                            first = false
                            MenuItem(
                                icon = Icons.Rounded.Alarm,
                                iconBg = Color(0xFFFF9500),
                                label = "允许精准定时",
                                value = "去设置",
                                onClick = { openExactAlarmSettings(context) },
                            )
                        }
                        if (needsDndPolicy) {
                            if (!first) MenuDivider()
                            MenuItem(
                                icon = Icons.Rounded.DoNotDisturbOn,
                                iconBg = Color(0xFF5856D6),
                                label = "允许勿扰访问",
                                value = "去设置",
                                onClick = { openDndPolicySettings(context) },
                            )
                        }
                    }
                }
            }
        }
    }

    if (showLeadTimeSheet) {
        FortressBottomSheet(
            title = "提前提醒时间",
            onDismiss = { showLeadTimeSheet = false },
            scrollable = false,
        ) {
            MenuGroup {
                REMINDER_LEAD_OPTIONS.forEachIndexed { idx, mins ->
                    if (idx > 0) MenuDivider(startPadding = 16.dp)
                    val selected = uiState.settings.reminderMinutes == mins
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .bounceClickable(scaleDown = 0.98f) {
                                viewModel.setReminderMinutes(mins)
                                showLeadTimeSheet = false
                            }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "提前 $mins 分钟",
                            fontSize = 15.5.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        )
                        if (selected) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

// =====================================================================
// 3. 日历与小组件 (CalendarAndWidgetScreen)
// =====================================================================
@Composable
fun CalendarAndWidgetScreen(
    uiState: ToolsUiState,
    viewModel: ToolsViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    var pendingCalendarSync by remember { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshSystemPermissions()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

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

    AppleSubScreenScaffold(
        title = "日历与小组件",
        onBack = onBack,
        modifier = modifier,
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 14.dp,
                bottom = navBarBottom + 28.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            val bannerMessage = uiState.errorMessage ?: uiState.feedbackMessage
            if (bannerMessage != null) {
                item(key = "banner") {
                    StatusBanner(
                        message = bannerMessage,
                        isError = uiState.errorMessage != null,
                        onDismiss = viewModel::clearMessages,
                    )
                }
            }

            item(key = "calendar-list") {
                MenuGroup(
                    title = "系统日历",
                    footer = "默认写入独立本地日历，可随时一键清除。",
                ) {
                    CalendarOptionRow(
                        title = "本地课表日历",
                        subtitle = "独立于其他账户，方便统一管理",
                        checked = CalendarSyncManager.LOCAL_CALENDAR_ID in uiState.selectedCalendarIds,
                        onToggle = {
                            viewModel.toggleCalendarSelection(CalendarSyncManager.LOCAL_CALENDAR_ID)
                        },
                    )
                    uiState.writableCalendars.forEach { cal ->
                        MenuDivider(startPadding = 54.dp)
                        CalendarOptionRow(
                            title = cal.displayName,
                            subtitle = cal.accountName.ifBlank { "设备日历" },
                            checked = cal.id in uiState.selectedCalendarIds,
                            onToggle = { viewModel.toggleCalendarSelection(cal.id) },
                        )
                    }
                    if (!uiState.calendarPermissionGranted) {
                        MenuDivider(startPadding = 16.dp)
                        MenuItem(
                            icon = Icons.Rounded.CalendarMonth,
                            iconBg = Color(0xFF34C759),
                            label = "授权读取设备日历",
                            onClick = {
                                calendarPermLauncher.launch(
                                    arrayOf(
                                        Manifest.permission.READ_CALENDAR,
                                        Manifest.permission.WRITE_CALENDAR,
                                    ),
                                )
                            },
                        )
                    }
                }
            }

            item(key = "calendar-actions") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                        shape = SquircleShape(14.dp),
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
                        Text(
                            text = "同步课表到系统日历",
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    OutlinedButton(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp),
                        shape = SquircleShape(14.dp),
                        enabled = !uiState.isBusy,
                        onClick = viewModel::clearSyncedCalendars,
                    ) {
                        Text(
                            text = "清除已同步事件",
                            fontSize = 15.sp,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }

            item(key = "widgets") {
                MenuGroup(
                    title = "桌面小组件",
                    footer = "支持桌面小号与中号课表组件，课间自动更新。",
                ) {
                    MenuItem(
                        icon = Icons.Rounded.VisibilityOff,
                        iconBg = Color(0xFF6366F1),
                        label = "小组件隐藏课程详情",
                        subtitle = "在桌面上隐藏课程名与教室",
                        trailing = {
                            AppleSwitch(
                                checked = uiState.settings.widgetPrivacyMask,
                                onCheckedChange = viewModel::setWidgetPrivacyMask,
                            )
                        },
                    )
                    MenuDivider()
                    MenuItem(
                        icon = Icons.Rounded.Refresh,
                        iconBg = Color(0xFF0EA5E9),
                        label = "立即刷新桌面小组件",
                        onClick = viewModel::refreshWidgetsNow,
                    )
                }
            }
        }
    }
}

// =====================================================================
// Shared Appearance & Utility Components
// =====================================================================
@Composable
private fun StyleSliderRow(
    icon: ImageVector,
    iconBg: Color,
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(SquircleShape(8.dp))
                    .background(iconBg),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(17.dp),
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = label,
                fontSize = 15.5.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                softWrap = false,
            )
            Text(
                text = valueText,
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
            )
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            valueRange = valueRange,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 36.dp),
        )
    }
}

@Composable
private fun PaletteSwatchCard(
    palette: PaletteEntity,
    onSelect: () -> Unit,
) {
    val swatches = remember(palette.colorsJson) {
        parsePaletteColorsJson(palette.colorsJson)
            .take(4)
            .mapNotNull { parsePaletteColor(it, opacityOverride = 1f) }
    }
    val selected = palette.isSelected
    val borderColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
        },
        animationSpec = spring(stiffness = 460f),
        label = "paletteBorderColor",
    )
    val cardBg by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
        } else {
            MaterialTheme.colorScheme.background
        },
        animationSpec = spring(stiffness = 460f),
        label = "paletteCardBg",
    )
    val borderWidth by animateDpAsState(
        targetValue = if (selected) 2.dp else 0.7.dp,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 460f),
        label = "paletteBorderW",
    )

    Surface(
        modifier = Modifier
            .bounceClickable(scaleDown = 0.94f, onClick = onSelect),
        shape = SquircleShape(14.dp),
        color = cardBg,
        border = BorderStroke(
            width = borderWidth,
            color = borderColor,
        ),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp),
            horizontalAlignment = Alignment.Start,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = palette.name,
                    fontSize = 13.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    softWrap = false,
                )
                AnimatedVisibility(
                    visible = selected,
                    enter = scaleIn(
                        initialScale = 0.4f,
                        animationSpec = spring(dampingRatio = 0.55f, stiffness = 500f),
                    ) + fadeIn(tween(120)),
                    exit = scaleOut(targetScale = 0.4f, animationSpec = tween(100)) + fadeOut(tween(100)),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(14.dp),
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
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val backdrop = if (isDark) Color(0xFF151718) else Color.White
    val animatedOpacity by animateFloatAsState(
        targetValue = opacity,
        animationSpec = spring(dampingRatio = 0.85f, stiffness = 460f),
        label = "previewOpacity",
    )
    val animatedCorner by animateDpAsState(
        targetValue = cornerRadiusDp.coerceIn(0f, 20f).dp,
        animationSpec = spring(dampingRatio = 0.85f, stiffness = 460f),
        label = "previewCorner",
    )
    val baseColors = remember(palette?.colorsJson) {
        val raw = palette?.let { parsePaletteColorsJson(it.colorsJson) }.orEmpty()
        raw.take(3).mapNotNull { parsePaletteColor(it, opacityOverride = 1f) }
            .ifEmpty {
                listOf(
                    Color(0xFF007AFF),
                    Color(0xFF34C759),
                    Color(0xFFFF9500),
                )
            }
    }
    val shape = remember(animatedCorner) { SquircleShape(animatedCorner) }
    val swatches = baseColors.map { it.copy(alpha = animatedOpacity) }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .height(104.dp),
        shape = SquircleShape(18.dp),
        color = backdrop,
        border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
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
                        .background(backdrop.copy(alpha = 0.28f)),
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val labels = listOf("高等数学" to "鉴主 101", "大学物理" to "东院 202", "数据结构" to "博学 301")
                swatches.forEachIndexed { index, color ->
                    val (title, room) = labels.getOrElse(index) { "示例课程" to "教学楼" }
                    val ink = resolveBlendedTextColor(background = color, backdrop = backdrop)
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxSize()
                            .clip(shape)
                            .background(color)
                            .padding(horizontal = 9.dp, vertical = 9.dp),
                        verticalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = title,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = ink,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = room,
                            fontSize = 10.sp,
                            color = ink.copy(alpha = 0.85f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PaletteQrShareSheet(
    palette: PaletteEntity,
    onDismiss: () -> Unit,
) {
    var shareState by remember(palette) { mutableStateOf<Result<Pair<String, Bitmap>>?>(null) }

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

    FortressBottomSheet(
        title = "分享配色「${palette.name}」",
        onDismiss = onDismiss,
        scrollable = true,
    ) {
        QrSharePreviewContent(
            shareState = shareState,
            contentDescription = "配色分享二维码",
            clipboardLabel = "配色分享",
            helperText = "扫码即可导入这套配色方案",
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VisualCreatePaletteSheet(
    onDismiss: () -> Unit,
    onCreate: (name: String, colors: List<String>) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    val selectedColors = remember {
        mutableStateListOf("#76BDFF", "#54D6B0", "#FFA088", "#BCB0FF")
    }
    var localError by remember { mutableStateOf<String?>(null) }

    FortressBottomSheet(
        title = "新建配色",
        onDismiss = onDismiss,
        scrollable = true,
    ) {
        OutlinedTextField(
            value = name,
            onValueChange = {
                name = it
                localError = null
            },
            label = { Text("配色名称") },
            placeholder = { Text("例如：春日清新") },
            singleLine = true,
            shape = SquircleShape(14.dp),
            modifier = Modifier.fillMaxWidth(),
        )

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "已选颜色（点击下方色块增减）",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "${selectedColors.size} 个",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (selectedColors.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    selectedColors.forEach { hex ->
                        val c = parsePaletteColor(hex) ?: Color.Gray
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(c)
                                .bounceClickable(scaleDown = 0.85f) {
                                    if (selectedColors.size > 1) {
                                        selectedColors.remove(hex)
                                    }
                                },
                        )
                    }
                }
            }
        }

        HorizontalDivider(
            thickness = 0.5.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
        )

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            CURATED_PALETTE_SWATCHES.forEach { hex ->
                val color = parsePaletteColor(hex) ?: Color.Gray
                val isSelected = hex in selectedColors
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(color)
                        .border(
                            width = if (isSelected) 2.5.dp else 0.dp,
                            color = if (isSelected) MaterialTheme.colorScheme.onSurface else Color.Transparent,
                            shape = CircleShape,
                        )
                        .bounceClickable(scaleDown = 0.88f) {
                            localError = null
                            if (isSelected) {
                                selectedColors.remove(hex)
                            } else if (selectedColors.size < 12) {
                                selectedColors.add(hex)
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    if (isSelected) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = resolveBlendedTextColor(color, Color.White),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }

        localError?.let { msg ->
            Text(msg, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.error)
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedButton(
                onClick = onDismiss,
                shape = SquircleShape(14.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
            ) {
                Text("取消", maxLines = 1, softWrap = false)
            }
            Button(
                shape = SquircleShape(14.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
                onClick = {
                    val trimmed = name.trim()
                    when {
                        trimmed.isEmpty() -> localError = "请输入配色名称"
                        selectedColors.isEmpty() -> localError = "请至少选择一个颜色"
                        else -> onCreate(trimmed, selectedColors.toList())
                    }
                },
            ) {
                Text("创建并应用", fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
            }
        }
    }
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
private fun CalendarOptionRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onToggle: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = { onToggle() })
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
