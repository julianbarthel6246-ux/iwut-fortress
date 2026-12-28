package dev.iwut.fortress.ui.security

import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import dev.iwut.fortress.security.LockState
import dev.iwut.fortress.security.SessionLockManager
import dev.iwut.fortress.security.StrongBoxVault
import dev.iwut.fortress.security.VaultBiometricInvalidatedException
import dev.iwut.fortress.security.VaultDecryptionException
import dev.iwut.fortress.ui.components.launchBiometricPrompt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Full-screen unlock gate enforcing strict `BIOMETRIC_STRONG` + `CryptoObject`
 * and non-destructive Tier-2 invalidation recovery.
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
    var activePrompt by remember { mutableStateOf<BiometricPrompt?>(null) }

    DisposableEffect(lockState) {
        onDispose {
            activePrompt?.cancelAuthentication()
            activePrompt = null
        }
    }

    fun launchStrongBiometricPrompt() {
        val cipher = try {
            vault.prepareTier2UnwrapCipher()
        } catch (_: VaultBiometricInvalidatedException) {
            scope.launch { sessionLock.markBiometricInvalidated() }
            return
        } catch (e: Exception) {
            errorMessage = e.message ?: "无法唤起生物识别验证"
            return
        }

        if (cipher == null) {
            scope.launch { sessionLock.markBiometricInvalidated() }
            return
        }

        activePrompt?.cancelAuthentication()
        activePrompt = launchBiometricPrompt(
            activity = activity,
            cipher = cipher,
            title = "解锁应用",
            subtitle = "验证身份以继续使用",
            missingCipherMessage = "身份验证未完成",
            onAuthenticated = { authedCipher ->
                activePrompt = null
                try {
                    val kek = vault.unlockSessionKek(authedCipher)
                    errorMessage = null
                    sessionLock.unlock(kek)
                } catch (_: VaultBiometricInvalidatedException) {
                    scope.launch { sessionLock.markBiometricInvalidated() }
                } catch (e: VaultDecryptionException) {
                    errorMessage = e.message ?: "解锁失败，请重试"
                }
            },
            onError = { errorMessage = it },
        )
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
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(24.dp),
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
                    if (lockState == LockState.Locked) {
                        Box(
                            modifier = Modifier
                                .size(68.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Fingerprint,
                                contentDescription = null,
                                modifier = Modifier.size(38.dp),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Text(
                            text = "已锁定",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            text = "验证身份以继续使用",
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
                        Spacer(modifier = Modifier.height(6.dp))
                        Button(
                            onClick = ::launchStrongBiometricPrompt,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp),
                        ) {
                            Text("使用生物识别解锁", fontWeight = FontWeight.SemiBold)
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .size(68.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.error.copy(alpha = 0.12f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.WarningAmber,
                                contentDescription = null,
                                modifier = Modifier.size(36.dp),
                                tint = MaterialTheme.colorScheme.error,
                            )
                        }
                        Text(
                            text = "生物识别已变更",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            text = "本地课表与记录完好无损。重置后即可进入，如需联网同步请重新绑定账号。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Button(
                            onClick = {
                                scope.launch {
                                    withContext(Dispatchers.IO) {
                                        vault.resetInvalidatedTier2Lock()
                                    }
                                    sessionLock.refreshStateAfterDisableOrReset()
                                    onTier2Reset()
                                }
                            },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = Color.White,
                            ),
                        ) {
                            Text("重置并进入", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}
