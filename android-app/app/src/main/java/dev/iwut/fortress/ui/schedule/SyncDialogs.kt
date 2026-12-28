package dev.iwut.fortress.ui.schedule

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.iwut.fortress.security.withEncodedCredentials
import dev.iwut.fortress.ui.components.FortressBottomSheet
import java.util.Arrays

@Composable
fun SyncBottomSheet(
    uiState: ScheduleUiState,
    onSyncAcademic: (usernameBytes: ByteArray?, passwordBytes: ByteArray?) -> Unit,
    onSubmitSmsCode: (String) -> Unit,
    onCancelSmsChallenge: () -> Unit,
    onStartMobileAuth: () -> Unit,
    onRefreshMobileCaptcha: () -> Unit,
    onSendMobileSms: (mobile: String, captcha: String) -> Unit,
    onSubmitMobileLogin: (mobile: String, code: String, account: String?) -> Unit,
    onStartLabSync: () -> Unit,
    onSubmitLabSync: (
        usernameBytes: ByteArray?,
        passwordBytes: ByteArray?,
        captchaKey: String,
        captchaCode: String,
    ) -> Unit,
    onClearSyncState: () -> Unit,
    onDismiss: () -> Unit,
) {
    var casUser by remember { mutableStateOf("") }
    var casPass by remember { mutableStateOf("") }
    var casInputError by remember { mutableStateOf<String?>(null) }
    var showCasInputs by remember(uiState.hasCasCredentials) { mutableStateOf(!uiState.hasCasCredentials) }

    val sheetTitle = when (uiState.syncState) {
        is SyncState.SmsChallenge -> "短信验证"
        is SyncState.MobileAuth -> "短信验证码登录"
        is SyncState.LabCaptchaPrompt -> "同步实验课表"
        else -> "同步课表"
    }

    FortressBottomSheet(
        title = sheetTitle,
        onDismiss = {
            casPass = ""
            onClearSyncState()
            onDismiss()
        },
        scrollable = true,
    ) {
        when (val sync = uiState.syncState) {
            is SyncState.Loading -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
                    Text(sync.label, style = MaterialTheme.typography.bodyMedium)
                }
            }

            is SyncState.SmsChallenge -> {
                SmsChallengeSection(
                    phoneTail = sync.phoneTail,
                    errorMessage = sync.errorMessage,
                    onSubmit = onSubmitSmsCode,
                    onCancel = onCancelSmsChallenge,
                )
            }

            is SyncState.MobileAuth -> {
                MobileAuthSection(
                    state = sync.state,
                    onRefreshCaptcha = onRefreshMobileCaptcha,
                    onSendSms = onSendMobileSms,
                    onSubmitLogin = onSubmitMobileLogin,
                    onBack = onClearSyncState,
                )
            }

            is SyncState.LabCaptchaPrompt -> {
                LabCaptchaSection(
                    captchaKey = sync.captcha.key,
                    imageDataUri = sync.captcha.imageDataUri,
                    hasSavedLabCreds = uiState.hasLabCredentials,
                    errorMessage = sync.errorMessage,
                    onSubmit = onSubmitLabSync,
                    onRefresh = onStartLabSync,
                    onCancel = onClearSyncState,
                )
            }

            else -> {
                if (sync is SyncState.Error) {
                    InlineNoticeBanner(message = sync.message, isError = true)
                } else if (sync is SyncState.Success) {
                    InlineNoticeBanner(message = sync.message, isError = false)
                }

                val profile = uiState.profile
                val subtitle = when {
                    uiState.hasCasCredentials && !showCasInputs -> "已保存账号，点击下方按钮即可同步"
                    profile != null -> {
                        val role = if (profile.academicSystem == "MASTER") "研究生" else "本科生"
                        val identity = if (uiState.settings.hideStudentIdentity) {
                            "已隐藏"
                        } else {
                            "${profile.name} (${profile.studentId})"
                        }
                        "当前账号：$identity · $role"
                    }
                    else -> "登录智慧理工大统一认证以同步课表"
                }
                Text(
                    text = subtitle,
                    fontSize = 13.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                if (showCasInputs) {
                    OutlinedTextField(
                        value = casUser,
                        onValueChange = {
                            casUser = it
                            casInputError = null
                        },
                        label = { Text("学号 / 统一认证账号") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = casPass,
                        onValueChange = {
                            casPass = it
                            casInputError = null
                        },
                        label = { Text("密码") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            autoCorrectEnabled = false,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    casInputError?.let { msg ->
                        Text(msg, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.error)
                    }
                } else {
                    TextButton(onClick = { showCasInputs = true }) {
                        Text("切换或更新账号")
                    }
                }

                Button(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    shape = RoundedCornerShape(14.dp),
                    onClick = {
                        if (showCasInputs) {
                            val trimmedUser = casUser.trim()
                            val hasUser = trimmedUser.isNotEmpty()
                            val hasPass = casPass.isNotEmpty()
                            when {
                                hasUser && hasPass -> {
                                    casInputError = null
                                    val rawPass = casPass
                                    casPass = ""
                                    withEncodedCredentials(trimmedUser, rawPass, onSyncAcademic)
                                }
                                hasUser || hasPass -> {
                                    casInputError = "请同时填写账号和密码"
                                }
                                uiState.hasCasCredentials -> {
                                    casInputError = null
                                    onSyncAcademic(null, null)
                                }
                                else -> {
                                    casInputError = "请填写账号和密码"
                                }
                            }
                        } else {
                            casInputError = null
                            onSyncAcademic(null, null)
                        }
                    },
                ) {
                    Text(
                        text = "同步教务课表",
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
                    shape = RoundedCornerShape(14.dp),
                    onClick = onStartMobileAuth,
                ) {
                    Text(text = "短信验证码登录", maxLines = 1, softWrap = false)
                }

                HorizontalDivider(
                    thickness = 0.6.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "实验教学课表",
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    TextButton(onClick = onStartLabSync) {
                        Text("去同步", maxLines = 1, softWrap = false)
                    }
                }
            }
        }
    }
}

@Composable
private fun InlineNoticeBanner(message: String, isError: Boolean) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = if (isError) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            MaterialTheme.colorScheme.primaryContainer
        },
    ) {
        Text(
            text = message,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            color = if (isError) {
                MaterialTheme.colorScheme.onErrorContainer
            } else {
                MaterialTheme.colorScheme.onPrimaryContainer
            },
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
        )
    }
}

@Composable
private fun SmsChallengeSection(
    phoneTail: String,
    errorMessage: String?,
    onSubmit: (String) -> Unit,
    onCancel: () -> Unit,
) {
    var smsCode by remember { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            text = "请输入发送至尾号 $phoneTail 手机号的短信验证码。",
            fontSize = 13.5.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        errorMessage?.let { msg -> InlineNoticeBanner(msg, isError = true) }
        OutlinedTextField(
            value = smsCode,
            onValueChange = { smsCode = it },
            label = { Text("短信验证码") },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedButton(
                modifier = Modifier
                    .weight(1f)
                    .height(46.dp),
                shape = RoundedCornerShape(14.dp),
                onClick = onCancel,
            ) {
                Text("取消", maxLines = 1, softWrap = false)
            }
            Button(
                modifier = Modifier
                    .weight(1f)
                    .height(46.dp),
                shape = RoundedCornerShape(14.dp),
                onClick = { onSubmit(smsCode) },
            ) {
                Text("提交验证", maxLines = 1, softWrap = false)
            }
        }
    }
}

@Composable
private fun MobileAuthSection(
    state: MobileAuthState,
    onRefreshCaptcha: () -> Unit,
    onSendSms: (mobile: String, captcha: String) -> Unit,
    onSubmitLogin: (mobile: String, code: String, account: String?) -> Unit,
    onBack: () -> Unit,
) {
    var mobile by remember(state.mobile) { mutableStateOf(state.mobile) }
    var captcha by remember(state.captchaCode) { mutableStateOf(state.captchaCode) }
    var smsCode by remember(state.smsCode) { mutableStateOf(state.smsCode) }
    var selectedAccount by remember(state.accountOptions, state.selectedAccount) {
        mutableStateOf(state.selectedAccount ?: state.accountOptions.firstOrNull()?.idNumber)
    }
    val captchaBitmap = remember(state.captchaBytes) {
        state.captchaBytes?.takeIf { it.isNotEmpty() }?.let { bytes ->
            runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        state.error?.let { InlineNoticeBanner(it, isError = true) }
        if (state.loading) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                Text("处理中…", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        OutlinedTextField(
            value = mobile,
            onValueChange = { mobile = it },
            label = { Text("绑定手机号") },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
            modifier = Modifier.fillMaxWidth(),
        )

        // Spacious two-row captcha layout so input field is never squeezed
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color.White)
                    .clickable(onClick = onRefreshCaptcha),
                contentAlignment = Alignment.Center,
            ) {
                if (captchaBitmap != null) {
                    Image(
                        bitmap = captchaBitmap.asImageBitmap(),
                        contentDescription = "图形验证码",
                        modifier = Modifier
                            .width(120.dp)
                            .height(44.dp),
                    )
                } else {
                    Text("点击加载验证码", fontSize = 12.sp, color = Color.Gray)
                }
            }
            TextButton(onClick = onRefreshCaptcha) {
                Text("换一张", maxLines = 1, softWrap = false)
            }
        }

        OutlinedTextField(
            value = captcha,
            onValueChange = { captcha = it },
            label = { Text("图形验证码") },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth(),
        )

        OutlinedButton(
            modifier = Modifier
                .fillMaxWidth()
                .height(46.dp),
            shape = RoundedCornerShape(14.dp),
            onClick = { onSendSms(mobile, captcha) },
            enabled = !state.loading,
        ) {
            Text(
                text = if (state.smsSent) "重新发送短信验证码" else "发送短信验证码",
                maxLines = 1,
                softWrap = false,
            )
        }

        OutlinedTextField(
            value = smsCode,
            onValueChange = { smsCode = it },
            label = { Text("短信验证码") },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth(),
        )

        if (state.accountOptions.isNotEmpty()) {
            Text("请选择要登录的身份：", style = MaterialTheme.typography.labelLarge)
            state.accountOptions.forEach { opt ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { selectedAccount = opt.idNumber }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(
                        selected = selectedAccount == opt.idNumber,
                        onClick = { selectedAccount = opt.idNumber },
                    )
                    Column {
                        Text("${opt.idNumber} · ${opt.roleName}", style = MaterialTheme.typography.bodyMedium)
                        if (opt.unitName.isNotBlank()) {
                            Text(
                                opt.unitName,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedButton(
                modifier = Modifier
                    .weight(1f)
                    .height(46.dp),
                shape = RoundedCornerShape(14.dp),
                onClick = onBack,
            ) {
                Text("返回", maxLines = 1, softWrap = false)
            }
            Button(
                modifier = Modifier
                    .weight(1f)
                    .height(46.dp),
                shape = RoundedCornerShape(14.dp),
                enabled = !state.loading,
                onClick = { onSubmitLogin(mobile, smsCode, selectedAccount) },
            ) {
                Text("登录验证", maxLines = 1, softWrap = false)
            }
        }
    }
}

@Composable
private fun LabCaptchaSection(
    captchaKey: String,
    imageDataUri: String,
    hasSavedLabCreds: Boolean,
    errorMessage: String?,
    onSubmit: (
        usernameBytes: ByteArray?,
        passwordBytes: ByteArray?,
        captchaKey: String,
        captchaCode: String,
    ) -> Unit,
    onRefresh: () -> Unit,
    onCancel: () -> Unit,
) {
    var labUser by remember { mutableStateOf("") }
    var labPass by remember { mutableStateOf("") }
    var labInputError by remember { mutableStateOf<String?>(null) }
    var showCreds by remember(hasSavedLabCreds) { mutableStateOf(!hasSavedLabCreds) }
    var captchaCode by remember { mutableStateOf("") }

    val captchaBitmap = remember(imageDataUri) { decodeDataUriBitmap(imageDataUri) }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!showCreds) {
            Text(
                text = "输入图形验证码即可同步实验课表。",
                fontSize = 13.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (showCreds) {
            OutlinedTextField(
                value = labUser,
                onValueChange = {
                    labUser = it
                    labInputError = null
                },
                label = { Text("实验系统账号") },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = labPass,
                onValueChange = {
                    labPass = it
                    labInputError = null
                },
                label = { Text("实验系统密码") },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    autoCorrectEnabled = false,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            TextButton(onClick = { showCreds = true }) {
                Text("切换或更新实验账号")
            }
        }

        val combinedError = labInputError ?: errorMessage
        combinedError?.let { msg -> InlineNoticeBanner(msg, isError = true) }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color.White)
                    .clickable(onClick = onRefresh),
                contentAlignment = Alignment.Center,
            ) {
                if (captchaBitmap != null) {
                    Image(
                        bitmap = captchaBitmap.asImageBitmap(),
                        contentDescription = "实验系统验证码",
                        modifier = Modifier
                            .width(120.dp)
                            .height(44.dp),
                    )
                } else {
                    Text("点击加载验证码", fontSize = 12.sp, color = Color.Gray)
                }
            }
            TextButton(onClick = onRefresh) {
                Text("换一张", maxLines = 1, softWrap = false)
            }
        }

        OutlinedTextField(
            value = captchaCode,
            onValueChange = {
                captchaCode = it
                labInputError = null
            },
            label = { Text("图形验证码") },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth(),
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedButton(
                modifier = Modifier
                    .weight(1f)
                    .height(46.dp),
                shape = RoundedCornerShape(14.dp),
                onClick = {
                    labPass = ""
                    onCancel()
                },
            ) {
                Text("取消", maxLines = 1, softWrap = false)
            }
            Button(
                modifier = Modifier
                    .weight(1f)
                    .height(46.dp),
                shape = RoundedCornerShape(14.dp),
                onClick = {
                    if (captchaCode.isBlank()) {
                        labInputError = "请输入图形验证码"
                        return@Button
                    }
                    if (showCreds) {
                        val trimmedUser = labUser.trim()
                        val hasUser = trimmedUser.isNotEmpty()
                        val hasPass = labPass.isNotEmpty()
                        when {
                            hasUser && hasPass -> {
                                labInputError = null
                                val rawPass = labPass
                                labPass = ""
                                withEncodedCredentials(trimmedUser, rawPass) { userBytes, passBytes ->
                                    onSubmit(userBytes, passBytes, captchaKey, captchaCode)
                                }
                            }
                            hasUser || hasPass -> {
                                labInputError = "请同时填写账号和密码"
                            }
                            hasSavedLabCreds -> {
                                labInputError = null
                                onSubmit(null, null, captchaKey, captchaCode)
                            }
                            else -> {
                                labInputError = "请填写账号和密码"
                            }
                        }
                    } else {
                        labInputError = null
                        onSubmit(null, null, captchaKey, captchaCode)
                    }
                },
            ) {
                Text("开始同步", maxLines = 1, softWrap = false)
            }
        }
    }
}

private fun decodeDataUriBitmap(dataUri: String): Bitmap? = runCatching {
    val base64Part = dataUri.substringAfter(',', missingDelimiterValue = "")
    if (base64Part.isBlank()) return null
    val bytes = Base64.decode(base64Part, Base64.DEFAULT)
    try {
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    } finally {
        Arrays.fill(bytes, 0.toByte())
    }
}.getOrNull()
