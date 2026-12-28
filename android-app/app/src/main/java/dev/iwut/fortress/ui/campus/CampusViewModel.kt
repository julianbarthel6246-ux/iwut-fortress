package dev.iwut.fortress.ui.campus

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.iwut.fortress.data.AcademicNotificationEntity
import dev.iwut.fortress.data.AppSettingsEntity
import dev.iwut.fortress.data.CampusRepository
import dev.iwut.fortress.data.ExamEntity
import dev.iwut.fortress.data.GradeEntity
import dev.iwut.fortress.data.UserProfileEntity
import dev.iwut.fortress.ui.ScheduleMutationCallback
import dev.iwut.fortress.ui.dispatchScheduleMutated
import dev.iwut.fortress.ui.formatFriendlyError
import dev.iwut.fortress.wlan.WlanLoginRunner
import dev.iwut.fortress.wlan.WlanRunState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import uniffi.iwut_core.AcademicSystem
import uniffi.iwut_core.GradeSummary
import uniffi.iwut_core.IwutException

enum class CampusPendingAction {
    SYNC_GRADES,
    SYNC_EXAMS,
}

sealed interface CampusSyncState {
    data object Idle : CampusSyncState
    data class Loading(val label: String) : CampusSyncState
    data class SmsChallenge(
        val phoneTail: String,
        val pendingAction: CampusPendingAction,
        val errorMessage: String? = null,
    ) : CampusSyncState
    data class Success(val message: String) : CampusSyncState
    data class Error(val message: String) : CampusSyncState
}

data class CampusUiState(
    val profile: UserProfileEntity? = null,
    val settings: AppSettingsEntity = AppSettingsEntity(),
    val grades: List<GradeEntity> = emptyList(),
    val gradeSummary: GradeSummary? = null,
    val exams: List<ExamEntity> = emptyList(),
    val notifications: List<AcademicNotificationEntity> = emptyList(),
    val unreadNotificationCount: Int = 0,
    val wlanState: WlanRunState = WlanRunState.Idle,
    val syncState: CampusSyncState = CampusSyncState.Idle,
    val showGradesEntry: Boolean = true,
)

class CampusViewModel(
    private val repository: CampusRepository,
    private val onConnectWlan: () -> Unit,
    private val onScheduleMutated: ScheduleMutationCallback = { _, _, _, _ -> },
    wlanStateFlow: StateFlow<WlanRunState> = WlanLoginRunner.state,
) : ViewModel() {

    private val _uiState = MutableStateFlow(CampusUiState(wlanState = wlanStateFlow.value))
    val uiState: StateFlow<CampusUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            repository.dao.observeProfile().collect { profile ->
                _uiState.update { state ->
                    state.copy(
                        profile = profile,
                        showGradesEntry = profile == null ||
                            profile.academicSystem == AcademicSystem.BACHELOR.name,
                    )
                }
            }
        }
        viewModelScope.launch {
            repository.dao.observeSettings().collect { settings ->
                _uiState.update { state -> state.copy(settings = settings ?: AppSettingsEntity()) }
            }
        }
        viewModelScope.launch {
            repository.dao.observeGrades().collect { grades ->
                val summary = if (grades.isNotEmpty()) {
                    repository.computeGradeSummary(grades)
                } else {
                    null
                }
                _uiState.update { state ->
                    state.copy(grades = grades, gradeSummary = summary)
                }
            }
        }
        viewModelScope.launch {
            repository.dao.observeExams().collect { exams ->
                _uiState.update { state -> state.copy(exams = exams) }
            }
        }
        viewModelScope.launch {
            repository.dao.observeNotifications().collect { notices ->
                _uiState.update { state ->
                    state.copy(
                        notifications = notices,
                        unreadNotificationCount = notices.count { !it.isRead },
                    )
                }
            }
        }
        viewModelScope.launch {
            wlanStateFlow.collect { wlan ->
                _uiState.update { state -> state.copy(wlanState = wlan) }
            }
        }
    }

    fun syncGrades() {
        val currentProfile = _uiState.value.profile
        if (currentProfile?.academicSystem == AcademicSystem.MASTER.name) {
            _uiState.update {
                it.copy(syncState = CampusSyncState.Error("研究生账号暂不支持本科成绩查询"))
            }
            return
        }
        viewModelScope.launch {
            try {
                _uiState.update { it.copy(syncState = CampusSyncState.Loading("正在直连同步本科成绩…")) }
                val items = repository.syncGrades()
                _uiState.update {
                    it.copy(syncState = CampusSyncState.Success("成绩同步完成（共 ${items.size} 门）"))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IwutException.SmsVerificationRequired) {
                _uiState.update {
                    it.copy(
                        syncState = CampusSyncState.SmsChallenge(
                            phoneTail = e.phoneTail,
                            pendingAction = CampusPendingAction.SYNC_GRADES,
                        ),
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(syncState = CampusSyncState.Error(formatCampusError(e)))
                }
            }
        }
    }

    fun syncExams() {
        viewModelScope.launch {
            try {
                _uiState.update { it.copy(syncState = CampusSyncState.Loading("正在直连同步考试安排…")) }
                val items = repository.syncExams()
                repository.dispatchScheduleMutated(onScheduleMutated)
                _uiState.update {
                    it.copy(syncState = CampusSyncState.Success("考试同步完成（共 ${items.size} 场）"))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IwutException.SmsVerificationRequired) {
                _uiState.update {
                    it.copy(
                        syncState = CampusSyncState.SmsChallenge(
                            phoneTail = e.phoneTail,
                            pendingAction = CampusPendingAction.SYNC_EXAMS,
                        ),
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(syncState = CampusSyncState.Error(formatCampusError(e)))
                }
            }
        }
    }

    fun submitSmsCode(code: String) {
        val challenge = _uiState.value.syncState as? CampusSyncState.SmsChallenge ?: return
        val trimmed = code.trim()
        if (trimmed.isEmpty()) {
            _uiState.update {
                it.copy(syncState = challenge.copy(errorMessage = "请输入短信验证码"))
            }
            return
        }
        viewModelScope.launch {
            try {
                _uiState.update { it.copy(syncState = CampusSyncState.Loading("正在提交短信验证码…")) }
                repository.submitCasSmsCode(trimmed, allowRoot404 = false)
                when (challenge.pendingAction) {
                    CampusPendingAction.SYNC_GRADES -> {
                        _uiState.update { it.copy(syncState = CampusSyncState.Loading("正在同步成绩…")) }
                        val items = repository.syncGrades()
                        _uiState.update {
                            it.copy(syncState = CampusSyncState.Success("验证并同步完成（共 ${items.size} 门）"))
                        }
                    }
                    CampusPendingAction.SYNC_EXAMS -> {
                        _uiState.update { it.copy(syncState = CampusSyncState.Loading("正在同步考试…")) }
                        val items = repository.syncExams()
                        repository.dispatchScheduleMutated(onScheduleMutated)
                        _uiState.update {
                            it.copy(syncState = CampusSyncState.Success("验证并同步完成（共 ${items.size} 场）"))
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IwutException.SmsVerificationRequired) {
                _uiState.update {
                    it.copy(
                        syncState = CampusSyncState.SmsChallenge(
                            phoneTail = e.phoneTail,
                            pendingAction = challenge.pendingAction,
                        ),
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(syncState = CampusSyncState.Error(formatCampusError(e)))
                }
            }
        }
    }

    fun cancelSmsChallenge() {
        if (_uiState.value.syncState is CampusSyncState.SmsChallenge) {
            _uiState.update { it.copy(syncState = CampusSyncState.Idle) }
        }
    }

    fun clearSyncState() {
        _uiState.update { it.copy(syncState = CampusSyncState.Idle) }
    }

    fun connectWlan() {
        onConnectWlan()
    }

    fun toggleMaskIdentity() {
        viewModelScope.launch {
            val current = repository.getSettings()
            repository.updateSettings(current.copy(hideStudentIdentity = !current.hideStudentIdentity))
        }
    }

    fun markNotificationRead(id: String) {
        viewModelScope.launch {
            repository.dao.markNotificationRead(id)
        }
    }

    fun markAllNotificationsRead() {
        viewModelScope.launch {
            repository.dao.markAllNotificationsRead()
        }
    }

    fun clearNotifications() {
        viewModelScope.launch {
            repository.dao.clearNotifications()
        }
    }

    private fun formatCampusError(error: Throwable): String =
        formatFriendlyError(error, invalidCredentialsMessage = "学号或密码不正确，请前往安全中心更新")

    class Factory(
        private val repository: CampusRepository,
        private val onConnectWlan: () -> Unit,
        private val onScheduleMutated: ScheduleMutationCallback,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return CampusViewModel(
                repository = repository,
                onConnectWlan = onConnectWlan,
                onScheduleMutated = onScheduleMutated,
            ) as T
        }
    }
}
