package dev.iwut.fortress.ui.security

import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import dev.iwut.fortress.ui.components.SquircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Badge
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PersonOutline
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.ScreenshotMonitor
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.iwut.fortress.data.UserProfileEntity
import dev.iwut.fortress.security.StrongBoxVault
import dev.iwut.fortress.security.withEncodedCredentials
import dev.iwut.fortress.ui.components.AppleConfirmSheet
import dev.iwut.fortress.ui.components.AppleSwitch
import dev.iwut.fortress.ui.components.FLOATING_NAV_BAR_CLEARANCE
import dev.iwut.fortress.ui.components.FortressBottomSheet
import dev.iwut.fortress.ui.components.MenuDivider
import dev.iwut.fortress.ui.components.MenuGroup
import dev.iwut.fortress.ui.components.MenuItem
import dev.iwut.fortress.ui.components.StatusBanner
import dev.iwut.fortress.ui.components.bounceClickable
import dev.iwut.fortress.ui.components.launchBiometricPrompt

private enum class CredentialTarget(val title: String, val accountLabel: String, val hint: String) {
    CAS("智慧理工大账号", "学号 / 统一认证账号", "用于同步课表、成绩与考试安排"),
    LAB("实验教学账号", "实验教学账号", "用于同步实验教学课表"),
    WLAN("校园网账号", "校园网认证账号", "用于一键连接校园网与桌面快捷认证"),
}

@Composable
fun SecurityScreen(
    activity: FragmentActivity,
    vault: StrongBoxVault,
    uiState: SecurityUiState,
    viewModel: SecurityViewModel,
    onToggleMaskIdentity: () -> Unit,
    onConnectWlan: () -> Unit,
    onOpenAppearance: () -> Unit,
    onOpenReminders: () -> Unit,
    onOpenCalendarWidget: () -> Unit,
    modifier: Modifier = Modifier,
    openCasDialogSignal: Int = 0,
    onConsumeOpenCasSignal: () -> Unit = {},
    openWlanDialogSignal: Int = 0,
    onConsumeOpenWlanSignal: () -> Unit = {},
    onHeroVisibilityChanged: (Boolean) -> Unit = {},
    onBeginPanicWipe: () -> Unit = viewModel::executePanicWipe,
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val listState = rememberLazyListState()
    val heroThresholdPx = with(LocalDensity.current) { 96.dp.roundToPx() }
    val heroAtTop by remember(listState, heroThresholdPx) {
        derivedStateOf {
            listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset < heroThresholdPx
        }
    }

    LaunchedEffect(heroAtTop) {
        onHeroVisibilityChanged(heroAtTop)
    }

    var editingCredential by remember { mutableStateOf<CredentialTarget?>(null) }
    var clearingCredential by remember { mutableStateOf<CredentialTarget?>(null) }
    var showPanicWipeSheet by remember { mutableStateOf(false) }
    var activePrompt by remember { mutableStateOf<BiometricPrompt?>(null) }

    LaunchedEffect(openCasDialogSignal) {
        if (openCasDialogSignal > 0) {
            onConsumeOpenCasSignal()
            editingCredential = CredentialTarget.CAS
        }
    }
    LaunchedEffect(openWlanDialogSignal) {
        if (openWlanDialogSignal > 0) {
            onConsumeOpenWlanSignal()
            editingCredential = CredentialTarget.WLAN
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            activePrompt?.cancelAuthentication()
            activePrompt = null
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    var resumeTick by remember { mutableIntStateOf(0) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                resumeTick += 1
                viewModel.refreshVaultStatus()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val biometricAuthStatus = remember(uiState.biometricLockEnabled, resumeTick) {
        BiometricManager.from(activity)
            .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)
    }
    val biometricSupported = biometricAuthStatus == BiometricManager.BIOMETRIC_SUCCESS

    LaunchedEffect(Unit) {
        viewModel.refreshVaultStatus()
    }

    fun launchEnableBiometricPrompt() {
        val cipher = runCatching { vault.prepareTier2WrapCipher() }
            .getOrElse { err ->
                viewModel.showError(err.message ?: "无法初始化生物识别验证")
                return
            }
        activePrompt?.cancelAuthentication()
        activePrompt = launchBiometricPrompt(
            activity = activity,
            cipher = cipher,
            title = "开启应用锁",
            subtitle = "验证身份以开启应用锁",
            missingCipherMessage = "身份验证未完成",
            onAuthenticated = { authedCipher ->
                activePrompt = null
                viewModel.enableBiometricLock(authedCipher)
            },
            onError = { msg ->
                activePrompt = null
                viewModel.showError(msg)
            },
        )
    }

    LazyColumn(
        state = listState,
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentPadding = PaddingValues(bottom = navBarBottom + FLOATING_NAV_BAR_CLEARANCE + 24.dp),
    ) {
        // Signature Blue-Indigo Gradient Hero Header with smooth GPU scroll-parallax
        item(key = "profile-hero") {
            ProfileHeroHeader(
                profile = uiState.profile,
                masked = uiState.settings.hideStudentIdentity,
                isDark = isDark,
                scrollOffsetPxProvider = {
                    if (listState.firstVisibleItemIndex == 0) {
                        listState.firstVisibleItemScrollOffset.toFloat()
                    } else {
                        600f
                    }
                },
                onToggleMask = onToggleMaskIdentity,
                onEditCas = { editingCredential = CredentialTarget.CAS },
            )
        }

        item(key = "profile-content") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(top = 6.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                val bannerMessage = uiState.errorMessage ?: uiState.feedbackMessage
                if (bannerMessage != null) {
                    StatusBanner(
                        message = bannerMessage,
                        isError = uiState.errorMessage != null,
                        onDismiss = viewModel::clearMessages,
                    )
                }

                // 1. 账号与校园网
                MenuGroup(title = "账号与校园网") {
                    MenuItem(
                        icon = Icons.Rounded.Badge,
                        iconBg = Color(0xFF007AFF),
                        label = "智慧理工大账号",
                        value = if (uiState.hasCasCredentials) "已保存" else "未绑定",
                        onClick = { editingCredential = CredentialTarget.CAS },
                    )
                    MenuDivider()
                    MenuItem(
                        icon = Icons.Rounded.Science,
                        iconBg = Color(0xFFAF52DE),
                        label = "实验教学账号",
                        value = if (uiState.hasLabCredentials) "已保存" else "未绑定",
                        onClick = { editingCredential = CredentialTarget.LAB },
                    )
                    MenuDivider()
                    MenuItem(
                        icon = Icons.Rounded.Wifi,
                        iconBg = Color(0xFF34C759),
                        label = "校园网账号",
                        value = if (!uiState.hasWlanCredentials) "未绑定" else null,
                        trailing = if (uiState.hasWlanCredentials) {
                            {
                                Surface(
                                    shape = CircleShape,
                                    color = Color(0xFF34C759).copy(alpha = if (isDark) 0.22f else 0.14f),
                                    modifier = Modifier.bounceClickable(scaleDown = 0.9f, onClick = onConnectWlan),
                                ) {
                                    Text(
                                        text = "一键连接",
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (isDark) Color(0xFF30D158) else Color(0xFF15803D),
                                        maxLines = 1,
                                        softWrap = false,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                    )
                                }
                            }
                        } else {
                            null
                        },
                        onClick = { editingCredential = CredentialTarget.WLAN },
                    )
                }

                // 2. 个性化与提醒 (each row opens its own dedicated screen!)
                MenuGroup(title = "个性化与提醒") {
                    MenuItem(
                        icon = Icons.Rounded.Palette,
                        iconBg = Color(0xFF5856D6),
                        label = "外观与配色",
                        onClick = onOpenAppearance,
                    )
                    MenuDivider()
                    MenuItem(
                        icon = Icons.Rounded.NotificationsActive,
                        iconBg = Color(0xFFFF9500),
                        label = "提醒与勿扰",
                        onClick = onOpenReminders,
                    )
                    MenuDivider()
                    MenuItem(
                        icon = Icons.Rounded.CalendarMonth,
                        iconBg = Color(0xFF34C759),
                        label = "日历与小组件",
                        onClick = onOpenCalendarWidget,
                    )
                }

                // 3. 隐私与安全 (single home for each toggle — zero duplicates!)
                MenuGroup(
                    title = "隐私与安全",
                    footer = if (uiState.biometricLockEnabled || biometricSupported) {
                        "应用锁开启后，切至后台 1 分钟自动锁定。"
                    } else {
                        explainBiometricUnavailable(biometricAuthStatus)
                    },
                ) {
                    MenuItem(
                        icon = Icons.Rounded.Fingerprint,
                        iconBg = Color(0xFFFF9500),
                        label = "应用锁",
                        enabled = uiState.biometricLockEnabled || biometricSupported,
                        trailing = {
                            AppleSwitch(
                                checked = uiState.biometricLockEnabled,
                                enabled = uiState.biometricLockEnabled || biometricSupported,
                                onCheckedChange = { enable ->
                                    if (enable) {
                                        launchEnableBiometricPrompt()
                                    } else {
                                        viewModel.disableBiometricLock()
                                    }
                                },
                            )
                        },
                    )
                    MenuDivider()
                    MenuItem(
                        icon = Icons.Rounded.ScreenshotMonitor,
                        iconBg = Color(0xFF0EA5E9),
                        label = "防截屏保护",
                        trailing = {
                            AppleSwitch(
                                checked = uiState.settings.flagSecureEnabled,
                                onCheckedChange = viewModel::setFlagSecureEnabled,
                            )
                        },
                    )
                    MenuDivider()
                    MenuItem(
                        icon = Icons.Rounded.VerifiedUser,
                        iconBg = Color(0xFF10B981),
                        label = "校内安全校验",
                        trailing = {
                            AppleSwitch(
                                checked = uiState.settings.strictTlsPinning,
                                onCheckedChange = viewModel::setStrictTlsPinning,
                            )
                        },
                    )
                }

                // 4. 数据
                MenuGroup(title = "数据") {
                    MenuItem(
                        icon = Icons.Rounded.DeleteOutline,
                        iconBg = Color(0xFFFF3B30),
                        label = "清除全部本地数据",
                        labelColor = MaterialTheme.colorScheme.error,
                        enabled = !uiState.isWiping,
                        trailing = if (uiState.isWiping) {
                            {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        } else {
                            null
                        },
                        onClick = { showPanicWipeSheet = true },
                    )
                }
            }
        }
    }

    editingCredential?.let { target ->
        val isSaved = when (target) {
            CredentialTarget.CAS -> uiState.hasCasCredentials
            CredentialTarget.LAB -> uiState.hasLabCredentials
            CredentialTarget.WLAN -> uiState.hasWlanCredentials
        }
        CredentialBindingSheet(
            target = target,
            isSaved = isSaved,
            onDismiss = { editingCredential = null },
            onRequestClear = {
                editingCredential = null
                clearingCredential = target
            },
            onSave = { userBytes, passBytes ->
                editingCredential = null
                when (target) {
                    CredentialTarget.CAS -> viewModel.saveCasCredentials(userBytes, passBytes)
                    CredentialTarget.LAB -> viewModel.saveLabCredentials(userBytes, passBytes)
                    CredentialTarget.WLAN -> viewModel.saveWlanCredentials(userBytes, passBytes)
                }
            },
        )
    }

    clearingCredential?.let { target ->
        AppleConfirmSheet(
            title = "清除${target.title}",
            description = "确定要清除本地保存的${target.title}吗？",
            confirmText = "清除",
            destructive = true,
            onDismiss = { clearingCredential = null },
            onConfirm = {
                clearingCredential = null
                when (target) {
                    CredentialTarget.CAS -> viewModel.clearCasCredentials()
                    CredentialTarget.LAB -> viewModel.clearLabCredentials()
                    CredentialTarget.WLAN -> viewModel.clearWlanCredentials()
                }
            },
        )
    }

    if (showPanicWipeSheet) {
        AppleConfirmSheet(
            title = "清除全部本地数据",
            description = "将清空本地课表、成绩、考试、壁纸、提醒与已保存账号，操作不可恢复。",
            confirmText = "确认清除",
            destructive = true,
            onDismiss = { showPanicWipeSheet = false },
            onConfirm = {
                showPanicWipeSheet = false
                onBeginPanicWipe()
            },
        )
    }
}

@Composable
private fun ProfileHeroHeader(
    profile: UserProfileEntity?,
    masked: Boolean,
    isDark: Boolean,
    scrollOffsetPxProvider: () -> Float,
    onToggleMask: () -> Unit,
    onEditCas: () -> Unit,
) {
    val bgColor = MaterialTheme.colorScheme.background
    val heroBrush = if (isDark) {
        Brush.linearGradient(listOf(Color(0xFF283772), Color(0xFF3A3573)))
    } else {
        Brush.linearGradient(listOf(Color(0xFF5298F5), Color(0xFF6B77F5)))
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clipToBounds()
            .background(heroBrush),
    ) {
        // Subtle geometric diamond watermarks with smooth GPU scroll-parallax
        Canvas(
            modifier = Modifier
                .matchParentSize()
                .graphicsLayer {
                    val scroll = scrollOffsetPxProvider().coerceIn(0f, 600f)
                    translationY = scroll * 0.28f
                    val s = 1f + (scroll / 600f) * 0.06f
                    scaleX = s
                    scaleY = s
                },
        ) {
            fun drawDiamond(cx: Float, cy: Float, radius: Float, alpha: Float) {
                val path = Path().apply {
                    moveTo(cx, cy - radius)
                    lineTo(cx + radius, cy)
                    lineTo(cx, cy + radius)
                    lineTo(cx - radius, cy)
                    close()
                }
                drawPath(path = path, color = Color.White.copy(alpha = alpha))
            }

            drawDiamond(size.width * 0.87f, size.height * 0.28f, size.height * 0.34f, 0.08f)
            drawDiamond(size.width * 0.72f, size.height * 0.62f, size.height * 0.18f, 0.05f)
            drawDiamond(size.width * 0.13f, size.height * 0.74f, size.height * 0.16f, 0.05f)
        }

        // Stationary bottom edge fade pinned strictly to the bottom of the hero
        Canvas(modifier = Modifier.matchParentSize()) {
            val fadeStart = (size.height - 20.dp.toPx()).coerceAtLeast(size.height * 0.84f)
            drawRect(
                brush = Brush.verticalGradient(
                    colors = listOf(Color.Transparent, bgColor),
                    startY = fadeStart,
                    endY = size.height,
                ),
                topLeft = Offset(0f, fadeStart),
                size = androidx.compose.ui.geometry.Size(size.width, size.height - fadeStart),
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 36.dp),
        ) {
            if (profile != null) {
                val maskText = "****"
                val levelText = profile.eduLevel.ifBlank {
                    if (profile.academicSystem == "MASTER") "硕士" else "本科"
                }
                val collegeText = profile.college.ifBlank { "武汉理工大学" }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(64.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.22f))
                            .border(1.dp, Color.White.copy(alpha = 0.36f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Person,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(34.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(14.dp))
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Text(
                            text = if (masked) maskText else profile.name.ifBlank { "同学" },
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = if (masked) "$levelText · $maskText" else "$levelText · $collegeText",
                            fontSize = 13.sp,
                            color = Color.White.copy(alpha = 0.9f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "学号 ${if (masked) maskText else profile.studentId.ifBlank { "—" }}",
                                fontSize = 12.5.sp,
                                color = Color.White.copy(alpha = 0.85f),
                                maxLines = 1,
                                softWrap = false,
                            )
                            Box(
                                modifier = Modifier
                                    .size(24.dp)
                                    .clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.18f))
                                    .bounceClickable(scaleDown = 0.86f, onClick = onToggleMask),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = if (masked) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                                    contentDescription = if (masked) "显示学号" else "隐藏学号",
                                    tint = Color.White,
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.2f))
                            .border(0.8.dp, Color.White.copy(alpha = 0.28f), CircleShape)
                            .bounceClickable(scaleDown = 0.88f, onClick = onEditCas),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Edit,
                            contentDescription = "更新账号",
                            tint = Color.White,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(SquircleShape(18.dp))
                        .bounceClickable(scaleDown = 0.97f, onClick = onEditCas)
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(60.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.22f))
                            .border(1.dp, Color.White.copy(alpha = 0.36f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PersonOutline,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(32.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(14.dp))
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Text(
                            text = "绑定智慧理工大账号",
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "同步课表、成绩与考试",
                            fontSize = 13.5.sp,
                            color = Color.White.copy(alpha = 0.9f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.9f),
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun CredentialBindingSheet(
    target: CredentialTarget,
    isSaved: Boolean,
    onDismiss: () -> Unit,
    onRequestClear: () -> Unit,
    onSave: (usernameBytes: ByteArray, passwordBytes: ByteArray) -> Unit,
) {
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var inputError by remember { mutableStateOf<String?>(null) }

    FortressBottomSheet(
        title = if (isSaved) "更新${target.title}" else "绑定${target.title}",
        onDismiss = {
            password = ""
            onDismiss()
        },
        scrollable = true,
    ) {
        Text(
            text = target.hint,
            fontSize = 13.5.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            value = username,
            onValueChange = {
                username = it
                inputError = null
            },
            label = { Text(target.accountLabel) },
            singleLine = true,
            shape = SquircleShape(14.dp),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = password,
            onValueChange = {
                password = it
                inputError = null
            },
            label = { Text("密码") },
            singleLine = true,
            shape = SquircleShape(14.dp),
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                autoCorrectEnabled = false,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        inputError?.let { msg ->
            Text(
                text = msg,
                fontSize = 12.5.sp,
                color = MaterialTheme.colorScheme.error,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedButton(
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
                shape = SquircleShape(14.dp),
                onClick = {
                    password = ""
                    onDismiss()
                },
            ) {
                Text("取消", maxLines = 1, softWrap = false)
            }
            Button(
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
                shape = SquircleShape(14.dp),
                onClick = {
                    val trimmedUser = username.trim()
                    if (trimmedUser.isEmpty() || password.isEmpty()) {
                        inputError = "账号和密码均不能为空"
                        return@Button
                    }
                    val rawPassword = password
                    password = ""
                    withEncodedCredentials(trimmedUser, rawPassword) { userBytes, passBytes ->
                        onSave(userBytes, passBytes)
                    }
                },
            ) {
                Text("保存", fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
            }
        }
        if (isSaved) {
            TextButton(
                modifier = Modifier.align(Alignment.CenterHorizontally),
                onClick = {
                    password = ""
                    onRequestClear()
                },
            ) {
                Text("清除已保存账号", color = MaterialTheme.colorScheme.error, maxLines = 1, softWrap = false)
            }
        }
    }
}

private fun explainBiometricUnavailable(status: Int): String = when (status) {
    BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE -> "当前设备不支持生物识别"
    BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE -> "生物识别暂不可用"
    BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> "请先在系统设置中录入指纹或面容"
    BiometricManager.BIOMETRIC_ERROR_SECURITY_UPDATE_REQUIRED -> "系统生物识别组件需要更新"
    else -> "当前设备暂不支持开启应用锁"
}
