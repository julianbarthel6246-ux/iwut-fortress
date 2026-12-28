package dev.iwut.fortress.ui.security

import android.security.keystore.KeyPermanentlyInvalidatedException
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import dev.iwut.fortress.security.LockState
import dev.iwut.fortress.security.SessionLockManager
import dev.iwut.fortress.security.StrongBoxVault
import dev.iwut.fortress.security.VaultBiometricInvalidatedException
import dev.iwut.fortress.security.VaultDecryptionException
import kotlinx.coroutines.launch

/**
 * Full-screen Material 3 unlock gate enforcing strict `BIOMETRIC_STRONG` + `CryptoObject`
 * (zero weak-biometric or device PIN fallback) and non-destructive Tier-2 invalidation recovery.
 */
@Composable
fun BiometricLockOverlay(
    activity: FragmentActivity,
    vault: StrongBoxVault,
    sessionLock: SessionLockManager,
    lockState: LockState,
    onTier2Reset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (lockState == LockState.Unlocked) return

    val scope = rememberCoroutineScope()
    var errorMessage by remember(lockState) { mutableStateOf<String?>(null) }

    fun launchStrongBiometricPrompt() {
        val cipher = try {
            vault.prepareTier2UnwrapCipher()
        } catch (_: VaultBiometricInvalidatedException) {
            scope.launch { sessionLock.markBiometricInvalidated() }
            return
        } catch (_: KeyPermanentlyInvalidatedException) {
            scope.launch { sessionLock.markBiometricInvalidated() }
            return
        } catch (e: Exception) {
            errorMessage = e.message ?: "无法初始化硬件解密器"
            return
        }

        if (cipher == null) {
            scope.launch { sessionLock.markBiometricInvalidated() }
            return
        }

        val executor = ContextCompat.getMainExecutor(activity)
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                val authedCipher = result.cryptoObject?.cipher
                if (authedCipher == null) {
                    errorMessage = "未获得硬件授权的解密凭据"
                    return
                }
                try {
                    val kek = vault.unlockSessionKek(authedCipher)
                    errorMessage = null
                    sessionLock.unlock(kek)
                } catch (_: VaultBiometricInvalidatedException) {
                    scope.launch { sessionLock.markBiometricInvalidated() }
                } catch (_: KeyPermanentlyInvalidatedException) {
                    scope.launch { sessionLock.markBiometricInvalidated() }
                } catch (e: VaultDecryptionException) {
                    errorMessage = e.message ?: "会话密钥解封失败"
                }
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                if (errorCode != BiometricPrompt.ERROR_USER_CANCELED &&
                    errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON
                ) {
                    errorMessage = errString.toString()
                }
            }

            override fun onAuthenticationFailed() {
                errorMessage = "生物识别未通过，请重试"
            }
        }

        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle("解锁 iWUT Fortress")
            .setSubtitle("仅支持强生物识别（BIOMETRIC_STRONG）")
            .setNegativeButtonText("取消")
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .build()

        runCatching {
            BiometricPrompt(activity, executor, callback)
                .authenticate(promptInfo, BiometricPrompt.CryptoObject(cipher))
        }.onFailure { err ->
            errorMessage = err.message ?: "无法唤起强生物识别验证"
        }
    }

    LaunchedEffect(lockState) {
        if (lockState == LockState.Locked) {
            launchStrongBiometricPrompt()
        }
    }

    Surface(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        color = MaterialTheme.colorScheme.background,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
                elevation = CardDefaults.cardElevation(defaultElevation = 4.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (lockState == LockState.Locked) {
                        Icon(
                            imageVector = Icons.Rounded.Fingerprint,
                            contentDescription = null,
                            modifier = Modifier.size(64.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = "已开启硬件生物识别锁",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            text = "为保护智慧理工大与实验系统凭据，请使用强生物识别解锁当前会话。应用不支持弱识别或设备 PIN 回退。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        errorMessage?.let { msg ->
                            Text(
                                text = msg,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                textAlign = TextAlign.Center,
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Button(
                            onClick = ::launchStrongBiometricPrompt,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("立即使用生物识别解锁")
                        }
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.WarningAmber,
                            contentDescription = null,
                            modifier = Modifier.size(64.dp),
                            tint = MaterialTheme.colorScheme.error,
                        )
                        Text(
                            text = "生物识别密钥已失效",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            text = "检测到系统生物识别信息发生变更，Tier-2 硬件密钥已永久失效并清除。您的本地加密课表、成绩与考试记录完好无损，未被删除。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            text = "重置后可立即查看本地数据，如需联网同步请重新绑定智慧理工大与实验系统凭据。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Button(
                            onClick = {
                                vault.resetInvalidatedTier2Lock()
                                sessionLock.refreshStateAfterDisableOrReset()
                                onTier2Reset()
                            },
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                            ),
                        ) {
                            Text("重置生物识别锁并进入")
                        }
                    }
                }
            }
        }
    }
}
