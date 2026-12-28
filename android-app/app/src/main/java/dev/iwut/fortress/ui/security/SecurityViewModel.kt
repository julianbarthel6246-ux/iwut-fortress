package dev.iwut.fortress.ui.security

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.iwut.fortress.data.AppSettingsEntity
import dev.iwut.fortress.data.CampusRepository
import dev.iwut.fortress.data.UserProfileEntity
import dev.iwut.fortress.security.KeyBackend
import dev.iwut.fortress.security.PanicWipeManager
import dev.iwut.fortress.security.SessionLockManager
import dev.iwut.fortress.security.StrongBoxVault
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Arrays
import javax.crypto.Cipher

data class SecurityUiState(
    val keyBackend: KeyBackend = KeyBackend.TEE,
    val biometricLockEnabled: Boolean = false,
    val profile: UserProfileEntity? = null,
    val settings: AppSettingsEntity = AppSettingsEntity(),
    val hasCasCredentials: Boolean = false,
    val hasLabCredentials: Boolean = false,
    val hasWlanCredentials: Boolean = false,
    val isWiping: Boolean = false,
    val wipeCompleted: Boolean = false,
    val feedbackMessage: String? = null,
    val errorMessage: String? = null,
)

class SecurityViewModel(
    private val repository: CampusRepository,
    private val vault: StrongBoxVault,
    private val sessionLock: SessionLockManager,
    private val panicWipeManager: PanicWipeManager,
    private val onRefreshWidgets: () -> Unit = {},
    private val onWipeCompleted: () -> Unit = {},
    initialWipeNotice: Boolean = false,
    private val executeWipe: suspend () -> Unit = { panicWipeManager.executeFullWipe() },
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        SecurityUiState(
            keyBackend = vault.keyBackend(),
            biometricLockEnabled = vault.isBiometricLockEnabled(),
            hasCasCredentials = hasCasSecrets(),
            hasLabCredentials = hasLabSecrets(),
            hasWlanCredentials = hasWlanSecrets(),
            feedbackMessage = if (initialWipeNotice) "所有本地加密数据、密钥与凭据已销毁" else null,
        ),
    )
    val uiState: StateFlow<SecurityUiState> = _uiState.asStateFlow()

    private val observerJobs = mutableListOf<Job>()

    init {
        startObservers()
    }

    private fun startObservers() {
        observerJobs.forEach { it.cancel() }
        observerJobs.clear()
        observerJobs += viewModelScope.launch {
            repository.dao.observeProfile().collect { profile ->
                _uiState.update { it.copy(profile = profile) }
            }
        }
        observerJobs += viewModelScope.launch {
            repository.dao.observeSettings().collect { settings ->
                _uiState.update { it.copy(settings = settings ?: AppSettingsEntity()) }
            }
        }
    }

    override fun onCleared() {
        observerJobs.forEach { it.cancel() }
        observerJobs.clear()
        super.onCleared()
    }

    fun refreshVaultStatus() {
        _uiState.update {
            it.copy(
                keyBackend = vault.keyBackend(),
                biometricLockEnabled = vault.isBiometricLockEnabled(),
                hasCasCredentials = hasCasSecrets(),
                hasLabCredentials = hasLabSecrets(),
                hasWlanCredentials = hasWlanSecrets(),
            )
        }
    }

    fun clearMessages() {
        _uiState.update { it.copy(feedbackMessage = null, errorMessage = null) }
    }

    fun showError(message: String) {
        _uiState.update { it.copy(errorMessage = message, feedbackMessage = null) }
    }

    fun setStrictTlsPinning(enabled: Boolean) {
        viewModelScope.launch {
            runCatching {
                val current = repository.getSettings()
                repository.updateSettings(current.copy(strictTlsPinning = enabled))
            }.onSuccess {
                _uiState.update {
                    it.copy(
                        feedbackMessage = if (enabled) "已开启严格 DigiCert + SPKI 证书锁定" else "已关闭严格证书锁定",
                        errorMessage = null,
                    )
                }
            }.onFailure { err ->
                showError(err.message ?: "更新 TLS 配置失败")
            }
        }
    }

    fun setFlagSecureEnabled(enabled: Boolean) {
        viewModelScope.launch {
            runCatching {
                val current = repository.getSettings()
                repository.updateSettings(current.copy(flagSecureEnabled = enabled))
            }.onSuccess {
                _uiState.update {
                    it.copy(
                        feedbackMessage = if (enabled) "已启用 FLAG_SECURE 防截屏防录屏" else "已关闭 FLAG_SECURE 防护",
                        errorMessage = null,
                    )
                }
            }.onFailure { err ->
                showError(err.message ?: "更新防截屏配置失败")
            }
        }
    }

    fun setWidgetPrivacyMask(enabled: Boolean) {
        viewModelScope.launch {
            runCatching {
                val current = repository.getSettings()
                repository.updateSettings(current.copy(widgetPrivacyMask = enabled))
                onRefreshWidgets()
            }.onSuccess {
                _uiState.update {
                    it.copy(
                        feedbackMessage = if (enabled) "已开启小组件隐私遮罩" else "已关闭小组件隐私遮罩",
                        errorMessage = null,
                    )
                }
            }.onFailure { err ->
                showError(err.message ?: "更新小组件隐私遮罩失败")
            }
        }
    }

    fun enableBiometricLock(authedEncryptCipher: Cipher) {
        runCatching {
            val kek = vault.enableBiometricLock(authedEncryptCipher)
            sessionLock.unlock(kek)
            refreshVaultStatus()
            _uiState.update {
                it.copy(
                    feedbackMessage = "已启用强生物识别硬件锁（后台 60 秒自动擦除会话密钥）",
                    errorMessage = null,
                )
            }
        }.onFailure { err ->
            showError(err.message ?: "启用生物识别锁失败")
        }
    }

    fun disableBiometricLock() {
        viewModelScope.launch {
            runCatching {
                sessionLock.withSessionKek { kek ->
                    requireNotNull(kek) { "会话已锁定，请先完成生物识别解锁" }
                    vault.disableBiometricLock(kek)
                }
                sessionLock.refreshStateAfterDisableOrReset()
                refreshVaultStatus()
            }.onSuccess {
                _uiState.update {
                    it.copy(
                        feedbackMessage = "已关闭生物识别锁，凭据已安全迁移至 Tier-1 硬件密钥",
                        errorMessage = null,
                    )
                }
            }.onFailure { err ->
                showError(err.message ?: "关闭生物识别锁失败")
            }
        }
    }

    fun saveCasCredentials(usernameBytes: ByteArray, passwordBytes: ByteArray) {
        val userCopy = usernameBytes.copyOf()
        val passCopy = passwordBytes.copyOf()
        Arrays.fill(usernameBytes, 0.toByte())
        Arrays.fill(passwordBytes, 0.toByte())

        viewModelScope.launch {
            try {
                if (userCopy.isEmpty() || passCopy.isEmpty()) {
                    showError("学号与密码均不能为空")
                    return@launch
                }
                repository.saveCasCredentials(userCopy, passCopy)
                refreshVaultStatus()
                _uiState.update {
                    it.copy(feedbackMessage = "已加密保存智慧理工大（CAS）凭据", errorMessage = null)
                }
            } catch (e: Exception) {
                showError(e.message ?: "保存 CAS 凭据失败")
            } finally {
                Arrays.fill(userCopy, 0.toByte())
                Arrays.fill(passCopy, 0.toByte())
            }
        }
    }

    fun clearCasCredentials() {
        viewModelScope.launch {
            runCatching {
                vault.removeSecret(StrongBoxVault.SLOT_CAS_USER)
                vault.removeSecret(StrongBoxVault.SLOT_CAS_PASS)
                repository.clearSession()
                refreshVaultStatus()
            }.onSuccess {
                _uiState.update {
                    it.copy(feedbackMessage = "已清除智慧理工大（CAS）凭据", errorMessage = null)
                }
            }.onFailure { err ->
                showError(err.message ?: "清除 CAS 凭据失败")
            }
        }
    }

    fun saveLabCredentials(usernameBytes: ByteArray, passwordBytes: ByteArray) {
        val userCopy = usernameBytes.copyOf()
        val passCopy = passwordBytes.copyOf()
        Arrays.fill(usernameBytes, 0.toByte())
        Arrays.fill(passwordBytes, 0.toByte())

        viewModelScope.launch {
            try {
                if (userCopy.isEmpty() || passCopy.isEmpty()) {
                    showError("账号与密码均不能为空")
                    return@launch
                }
                repository.saveLabCredentials(userCopy, passCopy)
                refreshVaultStatus()
                _uiState.update {
                    it.copy(feedbackMessage = "已加密保存实验教学系统（syjx）凭据", errorMessage = null)
                }
            } catch (e: Exception) {
                showError(e.message ?: "保存实验系统凭据失败")
            } finally {
                Arrays.fill(userCopy, 0.toByte())
                Arrays.fill(passCopy, 0.toByte())
            }
        }
    }

    fun clearLabCredentials() {
        viewModelScope.launch {
            runCatching {
                vault.removeSecret(StrongBoxVault.SLOT_LAB_USER)
                vault.removeSecret(StrongBoxVault.SLOT_LAB_PASS)
                refreshVaultStatus()
            }.onSuccess {
                _uiState.update {
                    it.copy(feedbackMessage = "已清除实验教学系统凭据", errorMessage = null)
                }
            }.onFailure { err ->
                showError(err.message ?: "清除实验系统凭据失败")
            }
        }
    }

    fun saveWlanCredentials(usernameBytes: ByteArray, passwordBytes: ByteArray) {
        val userCopy = usernameBytes.copyOf()
        val passCopy = passwordBytes.copyOf()
        Arrays.fill(usernameBytes, 0.toByte())
        Arrays.fill(passwordBytes, 0.toByte())

        viewModelScope.launch {
            try {
                if (userCopy.isEmpty() || passCopy.isEmpty()) {
                    showError("校园网账号与密码均不能为空")
                    return@launch
                }
                vault.saveSecret(StrongBoxVault.SLOT_WLAN_USER, userCopy, sessionKek = null)
                vault.saveSecret(StrongBoxVault.SLOT_WLAN_PASS, passCopy, sessionKek = null)
                refreshVaultStatus()
                _uiState.update {
                    it.copy(feedbackMessage = "已加密保存校园网（WLAN）凭据", errorMessage = null)
                }
            } catch (e: Exception) {
                showError(e.message ?: "保存校园网凭据失败")
            } finally {
                Arrays.fill(userCopy, 0.toByte())
                Arrays.fill(passCopy, 0.toByte())
            }
        }
    }

    fun clearWlanCredentials() {
        viewModelScope.launch {
            runCatching {
                vault.removeSecret(StrongBoxVault.SLOT_WLAN_USER)
                vault.removeSecret(StrongBoxVault.SLOT_WLAN_PASS)
                refreshVaultStatus()
            }.onSuccess {
                _uiState.update {
                    it.copy(feedbackMessage = "已清除校园网（WLAN）凭据", errorMessage = null)
                }
            }.onFailure { err ->
                showError(err.message ?: "清除校园网凭据失败")
            }
        }
    }

    fun executePanicWipe() {
        if (_uiState.value.isWiping) return
        viewModelScope.launch {
            _uiState.update { it.copy(isWiping = true, errorMessage = null, feedbackMessage = null) }
            try {
                observerJobs.forEach { it.cancel() }
                observerJobs.clear()

                executeWipe()
                sessionLock.refreshStateAfterDisableOrReset()

                _uiState.value = SecurityUiState(
                    keyBackend = vault.keyBackend(),
                    biometricLockEnabled = vault.isBiometricLockEnabled(),
                    profile = null,
                    settings = AppSettingsEntity(),
                    hasCasCredentials = false,
                    hasLabCredentials = false,
                    hasWlanCredentials = false,
                    isWiping = false,
                    wipeCompleted = true,
                    feedbackMessage = "所有本地加密数据、密钥与凭据已销毁",
                )
                onWipeCompleted()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                startObservers()
                _uiState.update {
                    it.copy(
                        isWiping = false,
                        errorMessage = e.message ?: "销毁数据失败",
                    )
                }
            }
        }
    }

    private fun hasCasSecrets(): Boolean =
        vault.hasSecret(StrongBoxVault.SLOT_CAS_USER) &&
            vault.hasSecret(StrongBoxVault.SLOT_CAS_PASS)

    private fun hasLabSecrets(): Boolean =
        vault.hasSecret(StrongBoxVault.SLOT_LAB_USER) &&
            vault.hasSecret(StrongBoxVault.SLOT_LAB_PASS)

    private fun hasWlanSecrets(): Boolean =
        vault.hasSecret(StrongBoxVault.SLOT_WLAN_USER) &&
            vault.hasSecret(StrongBoxVault.SLOT_WLAN_PASS)

    class Factory(
        private val repository: CampusRepository,
        private val vault: StrongBoxVault,
        private val sessionLock: SessionLockManager,
        private val panicWipeManager: PanicWipeManager,
        private val onRefreshWidgets: () -> Unit,
        private val onWipeCompleted: () -> Unit,
        private val initialWipeNotice: Boolean,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return SecurityViewModel(
                repository = repository,
                vault = vault,
                sessionLock = sessionLock,
                panicWipeManager = panicWipeManager,
                onRefreshWidgets = onRefreshWidgets,
                onWipeCompleted = onWipeCompleted,
                initialWipeNotice = initialWipeNotice,
            ) as T
        }
    }
}
