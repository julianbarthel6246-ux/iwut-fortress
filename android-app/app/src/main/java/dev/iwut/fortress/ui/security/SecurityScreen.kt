package dev.iwut.fortress.ui.security

import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.iwut.fortress.security.KeyBackend
import dev.iwut.fortress.security.StrongBoxVault
import java.nio.CharBuffer
import java.util.Arrays

private enum class CredentialTarget(val title: String, val accountLabel: String, val hint: String) {
    CAS("智慧理工大（CAS）", "学号 / 统一认证账号", "用于教务课表、成绩与考试直连同步，开启生物识别锁时受 Tier-2 会话密钥保护。"),
    LAB("实验教学系统（syjx）", "实验系统账号", "用于同步实验课表，开启生物识别锁时受 Tier-2 会话密钥保护。"),
    WLAN("校园网（WLAN）", "校园网认证账号", "保存在 Tier-1 硬件密钥下，供桌面快捷方式与下拉磁贴一键认证使用。"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SecurityScreen(
    activity: FragmentActivity,
    vault: StrongBoxVault,
    uiState: SecurityUiState,
    viewModel: SecurityViewModel,
    modifier: Modifier = Modifier,
) {
    var editingCredential by remember { mutableStateOf<CredentialTarget?>(null) }
    var clearingCredential by remember { mutableStateOf<CredentialTarget?>(null) }
    var showPanicWipeDialog by remember { mutableStateOf(false) }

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
                viewModel.showError(err.message ?: "无法初始化生物识别硬件密钥")
                return
            }
        val executor = ContextCompat.getMainExecutor(activity)
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                val authedCipher = result.cryptoObject?.cipher
                if (authedCipher == null) {
                    viewModel.showError("未取得硬件授权的加密器")
                    return
                }
                viewModel.enableBiometricLock(authedCipher)
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                if (errorCode != BiometricPrompt.ERROR_USER_CANCELED &&
                    errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON
                ) {
                    viewModel.showError(errString.toString())
                }
            }

            override fun onAuthenticationFailed() {
                viewModel.showError("生物识别未通过，请重试")
            }
        }
        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle("启用强生物识别硬件锁")
            .setSubtitle("仅使用 BIOMETRIC_STRONG 绑定 Tier-2 密钥")
            .setNegativeButtonText("取消")
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .build()

        runCatching {
            BiometricPrompt(activity, executor, callback)
                .authenticate(promptInfo, BiometricPrompt.CryptoObject(cipher))
        }.onFailure { err ->
            viewModel.showError(err.message ?: "无法唤起强生物识别")
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                Text(
                    text = "安全与隐私中心",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )
            },
        )

        val feedback = uiState.feedbackMessage
        val error = uiState.errorMessage
        if (feedback != null || error != null) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                color = if (error != null) {
                    MaterialTheme.colorScheme.errorContainer
                } else {
                    MaterialTheme.colorScheme.secondaryContainer
                },
                shape = RoundedCornerShape(10.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = error ?: feedback.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (error != null) {
                            MaterialTheme.colorScheme.onErrorContainer
                        } else {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        },
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = viewModel::clearMessages) {
                        Text("关闭")
                    }
                }
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // --- 1. Live Security Audit Panel ---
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
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.VerifiedUser,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = "实时安全审计",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }

                        AuditRow(
                            label = "硬件密钥后端",
                            value = when (uiState.keyBackend) {
                                KeyBackend.STRONGBOX -> "StrongBox 独立安全芯片"
                                KeyBackend.TEE -> "TEE 可信执行环境"
                            },
                            highlight = uiState.keyBackend == KeyBackend.STRONGBOX,
                        )
                        AuditRow(
                            label = "本地加密数据库",
                            value = "SQLCipher 4.6 Raw 256-bit Key · cipher_memory_security=ON · secure_delete=ON",
                            highlight = true,
                        )
                        AuditRow(
                            label = "网络与 TLS 引擎",
                            value = "rustls + ring · *.whut.edu.cn 白名单 · 零第三方通信 · 零 WebView",
                            highlight = true,
                        )
                        AuditRow(
                            label = "生物识别锁状态",
                            value = if (uiState.biometricLockEnabled) "已启用（Tier-2 硬件绑定）" else "未启用（Tier-1 硬件加密）",
                            highlight = uiState.biometricLockEnabled,
                        )

                        HorizontalDivider()

                        SecurityToggleRow(
                            title = "严格 DigiCert OV + SPKI 证书锁定",
                            subtitle = "验证学校服务器证书链与公钥指纹，防止校园网中间人劫持",
                            checked = uiState.settings.strictTlsPinning,
                            onCheckedChange = viewModel::setStrictTlsPinning,
                        )
                    }
                }
            }

            // --- 2. Privacy & Hardware Lock Controls ---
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
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Fingerprint,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = "隐私防护与硬件锁",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }

                        SecurityToggleRow(
                            title = "强生物识别硬件锁",
                            subtitle = if (uiState.biometricLockEnabled) {
                                "后台 60 秒自动擦除内存会话密钥（无弱识别与 PIN 回退）"
                            } else if (biometricSupported) {
                                "开启后 CAS / 实验凭据将受 Tier-2 密钥保护；后台 60 秒自动擦除内存会话密钥"
                            } else {
                                explainBiometricUnavailable(biometricAuthStatus)
                            },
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

                        HorizontalDivider()

                        SecurityToggleRow(
                            title = "FLAG_SECURE 防截屏防录屏",
                            subtitle = "默认开启，阻止系统截图、录屏与最近任务缩略图泄密",
                            checked = uiState.settings.flagSecureEnabled,
                            onCheckedChange = viewModel::setFlagSecureEnabled,
                        )

                        HorizontalDivider()

                        SecurityToggleRow(
                            title = "小组件隐私遮罩",
                            subtitle = "桌面小组件中隐藏真实课程名称与教室",
                            checked = uiState.settings.widgetPrivacyMask,
                            onCheckedChange = viewModel::setWidgetPrivacyMask,
                        )
                    }
                }
            }

            // --- 3. Credential Vault Management ---
            item {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Key,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "加密凭据保险箱",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            item {
                CredentialVaultCard(
                    target = CredentialTarget.CAS,
                    isSaved = uiState.hasCasCredentials,
                    onEdit = { editingCredential = CredentialTarget.CAS },
                    onClear = { clearingCredential = CredentialTarget.CAS },
                )
            }
            item {
                CredentialVaultCard(
                    target = CredentialTarget.LAB,
                    isSaved = uiState.hasLabCredentials,
                    onEdit = { editingCredential = CredentialTarget.LAB },
                    onClear = { clearingCredential = CredentialTarget.LAB },
                )
            }
            item {
                CredentialVaultCard(
                    target = CredentialTarget.WLAN,
                    isSaved = uiState.hasWlanCredentials,
                    onEdit = { editingCredential = CredentialTarget.WLAN },
                    onClear = { clearingCredential = CredentialTarget.WLAN },
                )
            }

            // --- 4. Two-Step Panic Wipe ---
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f),
                    ),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Shield,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                            )
                            Text(
                                text = "应急销毁",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        Text(
                            text = "彻底删除本地 SQLCipher 加密数据库、Android Keystore 硬件密钥、所有账号凭据、壁纸、提醒/勿扰规则与已同步日历。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Button(
                            onClick = { showPanicWipeDialog = true },
                            enabled = !uiState.isWiping,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            if (uiState.isWiping) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onError,
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteForever,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            Text(
                                text = if (uiState.isWiping) " 正在销毁…" else " 一键销毁所有本地数据",
                            )
                        }
                    }
                }
            }
        }
    }

    editingCredential?.let { target ->
        CredentialBindingDialog(
            target = target,
            onDismiss = { editingCredential = null },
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
        AlertDialog(
            onDismissRequest = { clearingCredential = null },
            title = { Text("清除${target.title}凭据") },
            text = { Text("确定要从本地硬件密钥库中删除${target.title}账号与密码吗？") },
            dismissButton = {
                TextButton(onClick = { clearingCredential = null }) {
                    Text("取消")
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        clearingCredential = null
                        when (target) {
                            CredentialTarget.CAS -> viewModel.clearCasCredentials()
                            CredentialTarget.LAB -> viewModel.clearLabCredentials()
                            CredentialTarget.WLAN -> viewModel.clearWlanCredentials()
                        }
                    },
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                ) {
                    Text("清除")
                }
            },
        )
    }

    if (showPanicWipeDialog) {
        AlertDialog(
            onDismissRequest = { showPanicWipeDialog = false },
            title = { Text("确认销毁所有本地数据？") },
            text = {
                Text(
                    "此操作不可逆！将立即执行：\n" +
                        "1. 清零内存会话密钥并关闭加密会话\n" +
                        "2. 取消所有课程/考试提醒、勿扰规则与已同步日历\n" +
                        "3. 物理删除 SQLCipher 加密数据库与本地壁纸\n" +
                        "4. 销毁 StrongBox / TEE 密钥别名与所有保存的凭据",
                )
            },
            dismissButton = {
                OutlinedButton(onClick = { showPanicWipeDialog = false }) {
                    Text("取消")
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showPanicWipeDialog = false
                        viewModel.executePanicWipe()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) {
                    Text("确认彻底销毁")
                }
            },
        )
    }
}

@Composable
private fun AuditRow(
    label: String,
    value: String,
    highlight: Boolean,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            color = if (highlight) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurface
            },
        )
    }
}

@Composable
private fun SecurityToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
        )
    }
}

@Composable
private fun CredentialVaultCard(
    target: CredentialTarget,
    isSaved: Boolean,
    onEdit: () -> Unit,
    onClear: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = target.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                )
                Surface(
                    color = if (isSaved) {
                        MaterialTheme.colorScheme.secondaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
                    shape = RoundedCornerShape(8.dp),
                ) {
                    Text(
                        text = if (isSaved) "已加密保存" else "未绑定",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isSaved) {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }
            Text(
                text = target.hint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    modifier = Modifier.weight(1f),
                    onClick = onEdit,
                ) {
                    Text(if (isSaved) "更新凭据" else "绑定凭据")
                }
                if (isSaved) {
                    TextButton(
                        onClick = onClear,
                        colors = ButtonDefaults.textButtonColors(
                            contentColor = MaterialTheme.colorScheme.error,
                        ),
                    ) {
                        Text("清除")
                    }
                }
            }
        }
    }
}

@Composable
private fun CredentialBindingDialog(
    target: CredentialTarget,
    onDismiss: () -> Unit,
    onSave: (usernameBytes: ByteArray, passwordBytes: ByteArray) -> Unit,
) {
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var inputError by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = {
            password = ""
            onDismiss()
        },
        title = { Text("绑定${target.title}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = target.hint,
                    style = MaterialTheme.typography.bodySmall,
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
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    password = ""
                    onDismiss()
                },
            ) {
                Text("取消")
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val trimmedUser = username.trim()
                    if (trimmedUser.isEmpty() || password.isEmpty()) {
                        inputError = "账号和密码均不能为空"
                        return@Button
                    }
                    val userChars = trimmedUser.toCharArray()
                    val passChars = password.toCharArray()
                    password = ""
                    val userBytes = encodeAndZeroChars(userChars)
                    val passBytes = encodeAndZeroChars(passChars)
                    try {
                        onSave(userBytes, passBytes)
                    } finally {
                        Arrays.fill(userBytes, 0.toByte())
                        Arrays.fill(passBytes, 0.toByte())
                    }
                },
            ) {
                Text("加密保存")
            }
        },
    )
}

private fun encodeAndZeroChars(chars: CharArray): ByteArray {
    val byteBuffer = Charsets.UTF_8.encode(CharBuffer.wrap(chars))
    val out = ByteArray(byteBuffer.remaining())
    byteBuffer.get(out)
    if (byteBuffer.hasArray()) {
        Arrays.fill(byteBuffer.array(), 0.toByte())
    }
    Arrays.fill(chars, '\u0000')
    return out
}

private fun explainBiometricUnavailable(status: Int): String = when (status) {
    BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE -> "当前设备无强生物识别硬件支持"
    BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE -> "强生物识别硬件当前不可用"
    BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> "请先在系统设置中录入指纹或强人脸识别"
    BiometricManager.BIOMETRIC_ERROR_SECURITY_UPDATE_REQUIRED -> "系统生物识别组件需要安全更新"
    else -> "当前设备不支持 BIOMETRIC_STRONG 硬件绑定"
}
