package dev.iwut.fortress.ui.schedule

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
import java.nio.CharBuffer
import java.util.Arrays

@OptIn(ExperimentalMaterial3Api::class)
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

    ModalBottomSheet(onDismissRequest = {
        onClearSyncState()
        onDismiss()
    }) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("同步课表与实验教学", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)

            when (val sync = uiState.syncState) {
                is SyncState.Loading -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(24.dp))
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
                        Text(sync.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    } else if (sync is SyncState.Success) {
                        Text(sync.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }

                    val profile = uiState.profile
                    if (profile != null) {
                        Text(
                            text = "已绑定：${if (uiState.settings.hideStudentIdentity) "已隐藏身份" else "${profile.name} (${profile.studentId})"} · " +
                                if (profile.academicSystem == "MASTER") "研究生系统" else "本科生教务系统",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        Text(
                            text = "首次同步请填写智慧理工大统一认证账号，凭据将仅保存在本地硬件安全密钥库中。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    if (showCasInputs) {
                        OutlinedTextField(
                            value = casUser,
                            onValueChange = {
                                casUser = it
                                casInputError = null
                            },
                            label = { Text("学号 / 统一认证账号") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = casPass,
                            onValueChange = {
                                casPass = it
                                casInputError = null
                            },
                            label = { Text("智慧理工大密码") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Password,
                                autoCorrectEnabled = false,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        casInputError?.let { msg ->
                            Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                    } else {
                        TextButton(onClick = { showCasInputs = true }) {
                            Text("更新智慧理工大账号或密码")
                        }
                    }

                    Button(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            if (showCasInputs) {
                                val trimmedUser = casUser.trim()
                                val hasUser = trimmedUser.isNotEmpty()
                                val hasPass = casPass.isNotEmpty()
                                when {
                                    hasUser && hasPass -> {
                                        casInputError = null
                                        val userChars = trimmedUser.toCharArray()
                                        val passChars = casPass.toCharArray()
                                        casPass = ""
                                        val userBytes = encodeAndZeroChars(userChars)
                                        val passBytes = encodeAndZeroChars(passChars)
                                        try {
                                            onSyncAcademic(userBytes, passBytes)
                                        } finally {
                                            Arrays.fill(userBytes, 0.toByte())
                                            Arrays.fill(passBytes, 0.toByte())
                                        }
                                    }
                                    hasUser || hasPass -> {
                                        casInputError = "请同时填写学号/账号和密码"
                                    }
                                    uiState.hasCasCredentials -> {
                                        casInputError = null
                                        onSyncAcademic(null, null)
                                    }
                                    else -> {
                                        casInputError = "请填写学号/账号和密码"
                                    }
                                }
                            } else {
                                casInputError = null
                                onSyncAcademic(null, null)
                            }
                        },
                    ) {
                        Text(if (uiState.hasCasCredentials && !showCasInputs) "立即同步教务课表" else "绑定并同步教务课表")
                    }

                    OutlinedButton(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = onStartMobileAuth,
                    ) {
                        Text("短信验证码登录（loginByMorE 备选）")
                    }

                    HorizontalDivider()

                    Text("实验教学系统（syjx）", style = MaterialTheme.typography.titleSmall)
                    OutlinedButton(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = onStartLabSync,
                    ) {
                        Text("获取验证码并同步实验课表")
                    }
                }
            }
        }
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
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = "统一认证触发短信二次验证（#PM1）",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = "请输入发送至尾号 $phoneTail 手机号的短信验证码。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        errorMessage?.let { msg ->
            Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        OutlinedTextField(
            value = smsCode,
            onValueChange = { smsCode = it },
            label = { Text("短信验证码") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                modifier = Modifier.weight(1f),
                onClick = onCancel,
            ) {
                Text("取消")
            }
            Button(
                modifier = Modifier.weight(1f),
                onClick = { onSubmit(smsCode) },
            ) {
                Text("提交验证")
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

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("短信验证码登录（loginByMorE）", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        state.error?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        if (state.loading) {
            CircularProgressIndicator(modifier = Modifier.size(22.dp))
        }

        OutlinedTextField(
            value = mobile,
            onValueChange = { mobile = it },
            label = { Text("绑定手机号") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
            modifier = Modifier.fillMaxWidth(),
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = captcha,
                onValueChange = { captcha = it },
                label = { Text("图形验证码") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            captchaBitmap?.let { bmp ->
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "图形验证码",
                    modifier = Modifier
                        .width(104.dp)
                        .height(44.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.White)
                        .clickable(onClick = onRefreshCaptcha),
                )
            }
            TextButton(onClick = onRefreshCaptcha) {
                Text("换一张")
            }
        }

        OutlinedButton(
            modifier = Modifier.fillMaxWidth(),
            onClick = { onSendSms(mobile, captcha) },
            enabled = !state.loading,
        ) {
            Text(if (state.smsSent) "重新发送短信验证码" else "发送短信验证码")
        }

        OutlinedTextField(
            value = smsCode,
            onValueChange = { smsCode = it },
            label = { Text("短信验证码") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth(),
        )

        if (state.accountOptions.isNotEmpty()) {
            Text("检测到多个身份账号，请选择：", style = MaterialTheme.typography.labelLarge)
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
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(modifier = Modifier.weight(1f), onClick = onBack) {
                Text("返回")
            }
            Button(
                modifier = Modifier.weight(1f),
                enabled = !state.loading,
                onClick = { onSubmitLogin(mobile, smsCode, selectedAccount) },
            ) {
                Text("登录验证")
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

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("同步实验教学系统课表", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        if (showCreds) {
            OutlinedTextField(
                value = labUser,
                onValueChange = {
                    labUser = it
                    labInputError = null
                },
                label = { Text("实验系统账号") },
                singleLine = true,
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
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    autoCorrectEnabled = false,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            TextButton(onClick = { showCreds = true }) {
                Text("更新实验系统账号或密码")
            }
        }

        val combinedError = labInputError ?: errorMessage
        combinedError?.let { msg ->
            Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = captchaCode,
                onValueChange = {
                    captchaCode = it
                    labInputError = null
                },
                label = { Text("验证码") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            captchaBitmap?.let { bmp ->
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "实验系统验证码",
                    modifier = Modifier
                        .width(110.dp)
                        .height(44.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.White)
                        .clickable(onClick = onRefresh),
                )
            }
            TextButton(onClick = onRefresh) {
                Text("刷新")
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(modifier = Modifier.weight(1f), onClick = onCancel) {
                Text("取消")
            }
            Button(
                modifier = Modifier.weight(1f),
                onClick = {
                    if (captchaCode.isBlank()) {
                        labInputError = "请输入实验系统验证码"
                        return@Button
                    }
                    if (showCreds) {
                        val trimmedUser = labUser.trim()
                        val hasUser = trimmedUser.isNotEmpty()
                        val hasPass = labPass.isNotEmpty()
                        when {
                            hasUser && hasPass -> {
                                labInputError = null
                                val userChars = trimmedUser.toCharArray()
                                val passChars = labPass.toCharArray()
                                labPass = ""
                                val userBytes = encodeAndZeroChars(userChars)
                                val passBytes = encodeAndZeroChars(passChars)
                                try {
                                    onSubmit(userBytes, passBytes, captchaKey, captchaCode)
                                } finally {
                                    Arrays.fill(userBytes, 0.toByte())
                                    Arrays.fill(passBytes, 0.toByte())
                                }
                            }
                            hasUser || hasPass -> {
                                labInputError = "请同时填写实验系统账号和密码"
                            }
                            hasSavedLabCreds -> {
                                labInputError = null
                                onSubmit(null, null, captchaKey, captchaCode)
                            }
                            else -> {
                                labInputError = "请填写实验系统账号和密码"
                            }
                        }
                    } else {
                        labInputError = null
                        onSubmit(null, null, captchaKey, captchaCode)
                    }
                },
            ) {
                Text("同步实验课表")
            }
        }
    }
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
