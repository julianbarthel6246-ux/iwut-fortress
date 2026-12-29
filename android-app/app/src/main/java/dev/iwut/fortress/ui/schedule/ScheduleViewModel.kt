package dev.iwut.fortress.ui.schedule

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.iwut.fortress.data.AcademicNotificationEntity
import dev.iwut.fortress.data.AppSettingsEntity
import dev.iwut.fortress.data.CampusRepository
import dev.iwut.fortress.data.CourseEntity
import dev.iwut.fortress.data.PaletteEntity
import dev.iwut.fortress.data.UserProfileEntity
import dev.iwut.fortress.notification.CampusTime
import dev.iwut.fortress.sandbox.IsolatedShareResult
import dev.iwut.fortress.security.launchWithCredentials
import dev.iwut.fortress.ui.ScheduleMutationCallback
import dev.iwut.fortress.ui.dispatchScheduleMutated
import dev.iwut.fortress.ui.formatFriendlyError
import dev.iwut.fortress.util.runCatchingCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import uniffi.iwut_core.IwutException
import uniffi.iwut_core.LabCaptcha
import uniffi.iwut_core.MobileAccountOption

enum class PendingSyncAction {
    BIND_PROFILE,
    SYNC_SCHEDULE,
}

data class MobileAuthState(
    val mobile: String = "",
    val captchaBytes: ByteArray? = null,
    val captchaCode: String = "",
    val smsCode: String = "",
    val smsSent: Boolean = false,
    val accountOptions: List<MobileAccountOption> = emptyList(),
    val selectedAccount: String? = null,
    val serviceUrl: String = DEFAULT_MOBILE_SERVICE_URL,
    val loading: Boolean = false,
    val error: String? = null,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MobileAuthState) return false
        return mobile == other.mobile &&
            captchaBytes.contentEquals(other.captchaBytes) &&
            captchaCode == other.captchaCode &&
            smsCode == other.smsCode &&
            smsSent == other.smsSent &&
            accountOptions == other.accountOptions &&
            selectedAccount == other.selectedAccount &&
            serviceUrl == other.serviceUrl &&
            loading == other.loading &&
            error == other.error
    }

    override fun hashCode(): Int {
        var result = mobile.hashCode()
        result = 31 * result + (captchaBytes?.contentHashCode() ?: 0)
        result = 31 * result + captchaCode.hashCode()
        result = 31 * result + smsCode.hashCode()
        result = 31 * result + smsSent.hashCode()
        result = 31 * result + accountOptions.hashCode()
        result = 31 * result + (selectedAccount?.hashCode() ?: 0)
        result = 31 * result + serviceUrl.hashCode()
        result = 31 * result + loading.hashCode()
        result = 31 * result + (error?.hashCode() ?: 0)
        return result
    }

    companion object {
        const val DEFAULT_MOBILE_SERVICE_URL = "https://talent.whut.edu.cn/"
    }
}

sealed interface SyncState {
    data object Idle : SyncState
    data class Loading(val label: String) : SyncState
    data class SmsChallenge(
        val phoneTail: String,
        val pendingAction: PendingSyncAction = PendingSyncAction.SYNC_SCHEDULE,
        val errorMessage: String? = null,
    ) : SyncState
    data class MobileAuth(val state: MobileAuthState) : SyncState
    data class LabCaptchaPrompt(
        val captcha: LabCaptcha,
        val errorMessage: String? = null,
    ) : SyncState
    data class Error(val message: String) : SyncState
    data class Success(val message: String, val closeSheet: Boolean = false) : SyncState
}

data class ScheduleUiState(
    val courses: List<CourseEntity> = emptyList(),
    val profile: UserProfileEntity? = null,
    val palettes: List<PaletteEntity> = emptyList(),
    val selectedPalette: PaletteEntity? = null,
    val settings: AppSettingsEntity = AppSettingsEntity(),
    val currentActualWeek: Int = 1,
    val selectedWeek: Int = 1,
    val hasCasCredentials: Boolean = false,
    val hasLabCredentials: Boolean = false,
    val syncState: SyncState = SyncState.Idle,
    val pendingShareImport: IsolatedShareResult? = null,
    val activeError: String? = null,
)

class ScheduleViewModel(
    private val repository: CampusRepository,
    private val parseShare: suspend (String) -> IsolatedShareResult,
    private val onScheduleMutated: ScheduleMutationCallback = { _, _, _, _ -> },
    private val onShowChanges: (List<AcademicNotificationEntity>) -> Unit = {},
    private val clockMs: () -> Long = System::currentTimeMillis,
) : ViewModel() {

    @Volatile
    private var hasInitializedWeek: Boolean = false
    private var activeSyncJob: kotlinx.coroutines.Job? = null
    private var syncGeneration: Long = 0L

    private fun launchSyncTask(block: suspend (gen: Long) -> Unit) {
        activeSyncJob?.cancel()
        val gen = ++syncGeneration
        activeSyncJob = viewModelScope.launch {
            try {
                block(gen)
            } finally {
                if (syncGeneration == gen) {
                    activeSyncJob = null
                }
            }
        }
    }

    private fun isSyncCurrent(gen: Long): Boolean = syncGeneration == gen

    private val _uiState = MutableStateFlow(
        ScheduleUiState(
            hasCasCredentials = repository.hasCasCredentials(),
            hasLabCredentials = repository.hasLabCredentials(),
        ),
    )
    val uiState: StateFlow<ScheduleUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            repository.dao.observeCourses().collect { courses ->
                _uiState.update { state ->
                    state.copy(
                        courses = courses,
                        hasCasCredentials = repository.hasCasCredentials(),
                        hasLabCredentials = repository.hasLabCredentials(),
                    )
                }
            }
        }
        viewModelScope.launch {
            repository.dao.observeProfile().collect { profile ->
                val termStart = profile?.termStartDate.orEmpty()
                val computedWeek = if (termStart.isNotBlank()) {
                    CampusTime.currentWeek(termStart, clockMs())
                } else {
                    1
                }.coerceIn(1, CampusTime.MAX_WEEK)
                _uiState.update { state ->
                    state.copy(
                        profile = profile,
                        currentActualWeek = computedWeek,
                        selectedWeek = if (hasInitializedWeek) state.selectedWeek else computedWeek,
                        hasCasCredentials = repository.hasCasCredentials(),
                        hasLabCredentials = repository.hasLabCredentials(),
                    )
                }
            }
        }
        viewModelScope.launch {
            repository.dao.observePalettes().collect { palettes ->
                val selectedPalette = palettes.firstOrNull { it.isSelected } ?: palettes.firstOrNull()
                _uiState.update { state ->
                    state.copy(palettes = palettes, selectedPalette = selectedPalette)
                }
            }
        }
        viewModelScope.launch {
            repository.dao.observeSettings().collect { settings ->
                _uiState.update { state ->
                    state.copy(settings = settings ?: AppSettingsEntity())
                }
            }
        }
        viewModelScope.launch {
            repository.observeVaultRevision().collect {
                _uiState.update { state ->
                    state.copy(
                        hasCasCredentials = repository.hasCasCredentials(),
                        hasLabCredentials = repository.hasLabCredentials(),
                    )
                }
            }
        }
    }

    fun selectWeek(week: Int) {
        val clamped = week.coerceIn(1, CampusTime.MAX_WEEK)
        hasInitializedWeek = true
        _uiState.update { it.copy(selectedWeek = clamped) }
    }

    fun jumpToCurrentWeek() {
        hasInitializedWeek = true
        _uiState.update { it.copy(selectedWeek = it.currentActualWeek.coerceIn(1, CampusTime.MAX_WEEK)) }
    }

    fun clearSyncState() {
        syncGeneration += 1
        activeSyncJob?.cancel()
        activeSyncJob = null
        _uiState.update {
            it.copy(
                syncState = SyncState.Idle,
                hasCasCredentials = repository.hasCasCredentials(),
                hasLabCredentials = repository.hasLabCredentials(),
            )
        }
    }

    fun dismissError() {
        _uiState.update { it.copy(activeError = null) }
    }

    fun syncAcademicSchedule(
        usernameBytes: ByteArray? = null,
        passwordBytes: ByteArray? = null,
    ) {
        viewModelScope.launchWithCredentials(usernameBytes, passwordBytes) { userCopy, passCopy ->
            var currentAction = PendingSyncAction.SYNC_SCHEDULE
            try {
                val credentialsUpdated = userCopy != null && passCopy != null
                if (credentialsUpdated) {
                    currentAction = PendingSyncAction.BIND_PROFILE
                    _uiState.update { it.copy(syncState = SyncState.Loading("正在验证并绑定智慧理工大身份…")) }
                    repository.verifyAndBindCasCredentials(userCopy, passCopy)
                    _uiState.update { it.copy(hasCasCredentials = repository.hasCasCredentials()) }
                } else if (repository.dao.getProfile() == null || repository.needsProfileRebind()) {
                    currentAction = PendingSyncAction.BIND_PROFILE
                    _uiState.update { it.copy(syncState = SyncState.Loading("正在绑定智慧理工大身份…")) }
                    repository.bindProfileFromVault()
                }
                currentAction = PendingSyncAction.SYNC_SCHEDULE
                _uiState.update { it.copy(syncState = SyncState.Loading("正在同步课表…")) }
                val result = repository.syncSchedule()
                if (result.changeNotices.isNotEmpty()) {
                    onShowChanges(result.changeNotices)
                }
                repository.dispatchScheduleMutated(onScheduleMutated)
                hasInitializedWeek = false
                _uiState.update {
                    it.copy(
                        syncState = SyncState.Success("课表同步完成（共 ${result.courseCount} 条）"),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IwutException.SmsVerificationRequired) {
                _uiState.update {
                    it.copy(
                        syncState = SyncState.SmsChallenge(
                            phoneTail = e.phoneTail,
                            pendingAction = currentAction,
                        ),
                    )
                }
            } catch (e: Exception) {
                _uiState.update { it.copy(syncState = SyncState.Error(formatFriendlyError(e))) }
            }
        }
    }

    fun submitSmsCode(code: String) {
        val current = _uiState.value.syncState as? SyncState.SmsChallenge ?: return
        val trimmed = code.trim()
        if (trimmed.isEmpty()) {
            _uiState.update {
                it.copy(syncState = current.copy(errorMessage = "请输入短信验证码"))
            }
            return
        }
        viewModelScope.launch {
            var pendingAction = current.pendingAction
            try {
                _uiState.update { it.copy(syncState = SyncState.Loading("正在提交短信验证码…")) }
                val allowRoot404 = pendingAction == PendingSyncAction.BIND_PROFILE
                repository.submitCasSmsCode(trimmed, allowRoot404)
                if (pendingAction == PendingSyncAction.BIND_PROFILE) {
                    _uiState.update { it.copy(syncState = SyncState.Loading("正在绑定身份信息…")) }
                    repository.bindProfileFromVault()
                }
                pendingAction = PendingSyncAction.SYNC_SCHEDULE
                _uiState.update { it.copy(syncState = SyncState.Loading("正在同步课表…")) }
                val result = repository.syncSchedule()
                if (result.changeNotices.isNotEmpty()) {
                    onShowChanges(result.changeNotices)
                }
                repository.dispatchScheduleMutated(onScheduleMutated)
                hasInitializedWeek = false
                _uiState.update {
                    it.copy(
                        syncState = SyncState.Success("验证并同步完成（共 ${result.courseCount} 条）"),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IwutException.SmsVerificationRequired) {
                _uiState.update {
                    it.copy(
                        syncState = SyncState.SmsChallenge(
                            phoneTail = e.phoneTail,
                            pendingAction = pendingAction,
                        ),
                    )
                }
            } catch (e: Exception) {
                _uiState.update { it.copy(syncState = SyncState.Error(formatFriendlyError(e))) }
            }
        }
    }

    fun cancelSmsChallenge() {
        if (_uiState.value.syncState is SyncState.SmsChallenge) {
            clearSyncState()
        }
    }

    fun startMobileAuth(serviceUrl: String = MobileAuthState.DEFAULT_MOBILE_SERVICE_URL) {
        activeSyncJob?.cancel()
        val gen = ++syncGeneration
        activeSyncJob = viewModelScope.launch {
            _uiState.update {
                it.copy(syncState = SyncState.MobileAuth(MobileAuthState(serviceUrl = serviceUrl, loading = true)))
            }
            runCatchingCancellable { repository.fetchMobileCaptcha() }
                .onSuccess { bytes ->
                    if (!isSyncCurrent(gen)) return@onSuccess
                    _uiState.update {
                        it.copy(
                            syncState = SyncState.MobileAuth(
                                MobileAuthState(serviceUrl = serviceUrl, captchaBytes = bytes, loading = false),
                            ),
                        )
                    }
                }
                .onFailure { err ->
                    if (!isSyncCurrent(gen)) return@onFailure
                    _uiState.update {
                        it.copy(
                            syncState = SyncState.MobileAuth(
                                MobileAuthState(
                                    serviceUrl = serviceUrl,
                                    loading = false,
                                    error = formatFriendlyError(err),
                                ),
                            ),
                        )
                    }
                }
        }
    }

    fun refreshMobileCaptcha() {
        val current = (_uiState.value.syncState as? SyncState.MobileAuth)?.state ?: return
        activeSyncJob?.cancel()
        val gen = ++syncGeneration
        activeSyncJob = viewModelScope.launch {
            _uiState.update {
                it.copy(syncState = SyncState.MobileAuth(current.copy(loading = true, error = null)))
            }
            runCatchingCancellable { repository.fetchMobileCaptcha() }
                .onSuccess { bytes ->
                    if (!isSyncCurrent(gen)) return@onSuccess
                    _uiState.update {
                        it.copy(
                            syncState = SyncState.MobileAuth(
                                current.copy(captchaBytes = bytes, captchaCode = "", loading = false, error = null),
                            ),
                        )
                    }
                }
                .onFailure { err ->
                    if (!isSyncCurrent(gen)) return@onFailure
                    _uiState.update {
                        it.copy(
                            syncState = SyncState.MobileAuth(
                                current.copy(loading = false, error = formatFriendlyError(err)),
                            ),
                        )
                    }
                }
        }
    }

    fun sendMobileSms(mobile: String, captcha: String) {
        val current = (_uiState.value.syncState as? SyncState.MobileAuth)?.state ?: return
        val trimmedMobile = mobile.trim()
        val trimmedCaptcha = captcha.trim()
        if (trimmedMobile.isEmpty() || trimmedCaptcha.isEmpty()) {
            _uiState.update {
                it.copy(syncState = SyncState.MobileAuth(current.copy(error = "请填写手机号与图形验证码")))
            }
            return
        }
        activeSyncJob?.cancel()
        val gen = ++syncGeneration
        activeSyncJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    syncState = SyncState.MobileAuth(
                        current.copy(mobile = trimmedMobile, captchaCode = trimmedCaptcha, loading = true, error = null),
                    ),
                )
            }
            runCatchingCancellable { repository.sendMobileSms(trimmedMobile, trimmedCaptcha) }
                .onSuccess {
                    if (!isSyncCurrent(gen)) return@onSuccess
                    _uiState.update {
                        it.copy(
                            syncState = SyncState.MobileAuth(
                                current.copy(
                                    mobile = trimmedMobile,
                                    captchaCode = trimmedCaptcha,
                                    smsSent = true,
                                    loading = false,
                                    error = null,
                                ),
                            ),
                        )
                    }
                }
                .onFailure { err ->
                    if (!isSyncCurrent(gen)) return@onFailure
                    _uiState.update {
                        it.copy(
                            syncState = SyncState.MobileAuth(
                                current.copy(
                                    mobile = trimmedMobile,
                                    captchaCode = trimmedCaptcha,
                                    loading = false,
                                    error = formatFriendlyError(err),
                                ),
                            ),
                        )
                    }
                }
        }
    }

    fun submitMobileLogin(mobile: String, code: String, account: String? = null) {
        val current = (_uiState.value.syncState as? SyncState.MobileAuth)?.state ?: return
        val trimmedMobile = mobile.trim()
        val trimmedCode = code.trim()
        if (trimmedMobile.isEmpty() || trimmedCode.isEmpty()) {
            _uiState.update {
                it.copy(syncState = SyncState.MobileAuth(current.copy(error = "请填写手机号与短信验证码")))
            }
            return
        }
        activeSyncJob?.cancel()
        val gen = ++syncGeneration
        activeSyncJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    syncState = SyncState.MobileAuth(
                        current.copy(
                            mobile = trimmedMobile,
                            smsCode = trimmedCode,
                            selectedAccount = account,
                            loading = true,
                            error = null,
                        ),
                    ),
                )
            }
            try {
                repository.loginMobile(
                    mobile = trimmedMobile,
                    code = trimmedCode,
                    serviceUrl = current.serviceUrl,
                    account = account,
                )
                if (!isSyncCurrent(gen)) return@launch
                _uiState.update { it.copy(syncState = SyncState.Loading("正在绑定身份信息…")) }
                repository.bindProfileFromActiveSession()
                if (!isSyncCurrent(gen)) return@launch
                _uiState.update { it.copy(syncState = SyncState.Loading("正在同步课表…")) }
                val result = repository.syncScheduleFromActiveSession()
                if (result.changeNotices.isNotEmpty()) {
                    onShowChanges(result.changeNotices)
                }
                repository.dispatchScheduleMutated(onScheduleMutated)
                hasInitializedWeek = false
                if (!isSyncCurrent(gen)) return@launch
                _uiState.update {
                    it.copy(
                        syncState = SyncState.Success(
                            message = "短信认证并同步成功，共 ${result.courseCount} 门课程",
                            closeSheet = true,
                        ),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IwutException.MobileAccountSelectionRequired) {
                if (!isSyncCurrent(gen)) return@launch
                _uiState.update {
                    it.copy(
                        syncState = SyncState.MobileAuth(
                            current.copy(
                                mobile = trimmedMobile,
                                smsCode = trimmedCode,
                                accountOptions = e.accounts,
                                selectedAccount = e.accounts.firstOrNull()?.idNumber,
                                loading = false,
                                error = null,
                            ),
                        ),
                    )
                }
            } catch (e: Exception) {
                if (!isSyncCurrent(gen)) return@launch
                _uiState.update {
                    it.copy(
                        syncState = SyncState.MobileAuth(
                            current.copy(
                                mobile = trimmedMobile,
                                smsCode = trimmedCode,
                                loading = false,
                                error = formatFriendlyError(e),
                            ),
                        ),
                    )
                }
            }
        }
    }

    fun startLabSync() {
        launchSyncTask { gen ->
            _uiState.update { it.copy(syncState = SyncState.Loading("正在获取实验系统验证码…")) }
            runCatchingCancellable { repository.fetchLabCaptcha() }
                .onSuccess { captcha ->
                    if (!isSyncCurrent(gen)) return@onSuccess
                    _uiState.update { it.copy(syncState = SyncState.LabCaptchaPrompt(captcha)) }
                }
                .onFailure { err ->
                    if (!isSyncCurrent(gen)) return@onFailure
                    _uiState.update { it.copy(syncState = SyncState.Error(formatFriendlyError(err))) }
                }
        }
    }

    fun submitLabSync(
        usernameBytes: ByteArray?,
        passwordBytes: ByteArray?,
        captchaKey: String,
        captchaCode: String,
    ) {
        viewModelScope.launchWithCredentials(usernameBytes, passwordBytes) { userCopy, passCopy ->
            try {
                val trimmedCode = captchaCode.trim()
                if (trimmedCode.isEmpty()) {
                    _uiState.update { state ->
                        val activePrompt = state.syncState as? SyncState.LabCaptchaPrompt
                        if (activePrompt != null) {
                            state.copy(syncState = activePrompt.copy(errorMessage = "请输入实验系统验证码"))
                        } else {
                            state.copy(syncState = SyncState.Error("请输入实验系统验证码"))
                        }
                    }
                    return@launchWithCredentials
                }
                if (userCopy != null && passCopy != null) {
                    repository.saveLabCredentials(userCopy, passCopy)
                    _uiState.update { it.copy(hasLabCredentials = repository.hasLabCredentials()) }
                }
                _uiState.update { it.copy(syncState = SyncState.Loading("正在同步实验课表…")) }
                val merged = repository.syncLabCourses(captchaKey, trimmedCode)
                repository.dispatchScheduleMutated(onScheduleMutated)
                _uiState.update {
                    it.copy(syncState = SyncState.Success("实验课表已同步（当前共 ${merged.size} 条）"))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(syncState = SyncState.Error(formatFriendlyError(e))) }
            }
        }
    }

    fun saveManualCourse(previousName: String?, slots: List<CourseEntity>) {
        if (slots.isEmpty()) {
            _uiState.update { it.copy(activeError = "至少需要添加一个上课时间段") }
            return
        }
        viewModelScope.launch {
            runCatchingCancellable {
                repository.saveManualCourseSlots(previousName, slots)
                repository.dispatchScheduleMutated(onScheduleMutated)
            }.onFailure { err ->
                _uiState.update { it.copy(activeError = formatFriendlyError(err)) }
            }
        }
    }

    fun deleteCourseByName(name: String, source: String? = null) {
        viewModelScope.launch {
            runCatchingCancellable {
                repository.deleteCourseByName(name, source)
                repository.dispatchScheduleMutated(onScheduleMutated)
            }.onFailure { err ->
                _uiState.update { it.copy(activeError = formatFriendlyError(err)) }
            }
        }
    }

    fun setCourseColorOverride(courseName: String, colorHex: String?) {
        viewModelScope.launch {
            runCatchingCancellable {
                repository.setCourseColorOverride(courseName, colorHex)
            }.onFailure { err ->
                _uiState.update { it.copy(activeError = formatFriendlyError(err)) }
            }
        }
    }

    fun ingestShareText(rawText: String) {
        if (rawText.isBlank()) {
            _uiState.update { it.copy(activeError = "分享内容为空") }
            return
        }
        viewModelScope.launch {
            val result = runCatchingCancellable { parseShare(rawText) }
                .getOrElse { IsolatedShareResult.Error(formatFriendlyError(it)) }
            _uiState.update { it.copy(pendingShareImport = result) }
        }
    }

    fun confirmShareImport() {
        val pending = _uiState.value.pendingShareImport ?: return
        _uiState.update { it.copy(pendingShareImport = null) }
        viewModelScope.launch {
            when (pending) {
                is IsolatedShareResult.Course -> {
                    runCatchingCancellable {
                        repository.importSharedCourse(pending.payload)
                        repository.dispatchScheduleMutated(onScheduleMutated)
                    }.onFailure { err ->
                        _uiState.update { it.copy(activeError = formatFriendlyError(err)) }
                    }
                }
                is IsolatedShareResult.Palette -> {
                    runCatchingCancellable {
                        repository.importSharedPalette(pending.payload)
                    }.onFailure { err ->
                        _uiState.update { it.copy(activeError = formatFriendlyError(err)) }
                    }
                }
                is IsolatedShareResult.Error -> Unit
            }
        }
    }

    fun dismissShareImport() {
        _uiState.update { it.copy(pendingShareImport = null) }
    }

    class Factory(
        private val repository: CampusRepository,
        private val parseShare: suspend (String) -> IsolatedShareResult,
        private val onScheduleMutated: ScheduleMutationCallback,
        private val onShowChanges: (List<AcademicNotificationEntity>) -> Unit,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return ScheduleViewModel(
                repository = repository,
                parseShare = parseShare,
                onScheduleMutated = onScheduleMutated,
                onShowChanges = onShowChanges,
            ) as T
        }
    }
}
