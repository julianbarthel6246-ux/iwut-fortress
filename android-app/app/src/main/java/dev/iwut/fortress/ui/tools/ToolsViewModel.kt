package dev.iwut.fortress.ui.tools

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.iwut.fortress.calendar.CalendarSyncManager
import dev.iwut.fortress.calendar.WritableCalendar
import dev.iwut.fortress.data.AppSettingsEntity
import dev.iwut.fortress.data.CampusRepository
import dev.iwut.fortress.data.CourseEntity
import dev.iwut.fortress.data.ExamEntity
import dev.iwut.fortress.data.PaletteEntity
import dev.iwut.fortress.dnd.CourseDndScheduler
import dev.iwut.fortress.dnd.CourseDndStatus
import dev.iwut.fortress.notification.CampusTime
import dev.iwut.fortress.notification.ReminderScheduler
import dev.iwut.fortress.security.PanicWipeManager
import dev.iwut.fortress.util.runCatchingCancellable
import dev.iwut.fortress.widget.WidgetAlarmReceiver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File

data class ToolsUiState(
    val palettes: List<PaletteEntity> = emptyList(),
    val selectedPalette: PaletteEntity? = null,
    val settings: AppSettingsEntity = AppSettingsEntity(),
    val courses: List<CourseEntity> = emptyList(),
    val exams: List<ExamEntity> = emptyList(),
    val termStartDate: String = "",
    val dndStatus: CourseDndStatus = CourseDndStatus(),
    val notificationsGranted: Boolean = false,
    val calendarPermissionGranted: Boolean = false,
    val writableCalendars: List<WritableCalendar> = emptyList(),
    val selectedCalendarIds: Set<Long> = setOf(CalendarSyncManager.LOCAL_CALENDAR_ID),
    val isBusy: Boolean = false,
    val feedbackMessage: String? = null,
    val errorMessage: String? = null,
)

class ToolsViewModel(
    private val appContext: Context,
    private val repository: CampusRepository,
) : ViewModel() {

    private var lastAppliedSyncedCalendarIdsJson: String? = null
    private var userModifiedCalendarSelection: Boolean = false

    private val _uiState = MutableStateFlow(ToolsUiState())
    val uiState: StateFlow<ToolsUiState> = _uiState.asStateFlow()

    init {
        refreshSystemPermissions()
        viewModelScope.launch {
            repository.dao.observePalettes().collect { palettes ->
                val selected = palettes.firstOrNull { it.isSelected } ?: palettes.firstOrNull()
                _uiState.update { it.copy(palettes = palettes, selectedPalette = selected) }
            }
        }
        viewModelScope.launch {
            repository.dao.observeSettings().collect { settings ->
                val resolved = settings ?: AppSettingsEntity()
                val previousJson = lastAppliedSyncedCalendarIdsJson
                val nextSelectedCalendarIds = when {
                    previousJson == null -> {
                        lastAppliedSyncedCalendarIdsJson = resolved.syncedCalendarIdsJson
                        if (!userModifiedCalendarSelection) {
                            CalendarSyncManager.parseSyncedCalendarIds(resolved.syncedCalendarIdsJson)
                                .ifEmpty { setOf(CalendarSyncManager.LOCAL_CALENDAR_ID) }
                        } else {
                            null
                        }
                    }
                    resolved.syncedCalendarIdsJson != previousJson -> {
                        lastAppliedSyncedCalendarIdsJson = resolved.syncedCalendarIdsJson
                        userModifiedCalendarSelection = false
                        CalendarSyncManager.parseSyncedCalendarIds(resolved.syncedCalendarIdsJson)
                            .ifEmpty { setOf(CalendarSyncManager.LOCAL_CALENDAR_ID) }
                    }
                    else -> null
                }
                _uiState.update { state ->
                    state.copy(
                        settings = resolved,
                        selectedCalendarIds = nextSelectedCalendarIds ?: state.selectedCalendarIds,
                    )
                }
            }
        }
        viewModelScope.launch {
            repository.dao.observeCourses().collect { courses ->
                _uiState.update { it.copy(courses = courses) }
            }
        }
        viewModelScope.launch {
            repository.dao.observeExams().collect { exams ->
                _uiState.update { it.copy(exams = exams) }
            }
        }
        viewModelScope.launch {
            repository.dao.observeProfile().collect { profile ->
                _uiState.update { it.copy(termStartDate = profile?.termStartDate.orEmpty()) }
            }
        }
    }

    fun refreshSystemPermissions() {
        val dndStatus = CourseDndScheduler.status(appContext)
        val notifGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        val calGranted = CalendarSyncManager.hasCalendarPermissions(appContext)
        val writable = if (calGranted) {
            CalendarSyncManager.getWritableCalendars(appContext)
        } else {
            emptyList()
        }
        _uiState.update {
            it.copy(
                dndStatus = dndStatus,
                notificationsGranted = notifGranted,
                calendarPermissionGranted = calGranted,
                writableCalendars = writable,
            )
        }
        if (dndStatus.policyAccess && _uiState.value.settings.courseDndEnabled && !dndStatus.ruleEnabled) {
            viewModelScope.launch {
                val refreshed = withContext(Dispatchers.IO) {
                    CourseDndScheduler.refresh(appContext)
                    CourseDndScheduler.status(appContext)
                }
                _uiState.update { it.copy(dndStatus = refreshed) }
            }
        }
    }

    fun clearMessages() {
        _uiState.update { it.copy(feedbackMessage = null, errorMessage = null) }
    }

    fun showMessage(message: String) {
        _uiState.update { it.copy(feedbackMessage = message, errorMessage = null) }
    }

    fun showError(message: String) {
        _uiState.update { it.copy(errorMessage = message, feedbackMessage = null) }
    }

    fun selectPalette(name: String) {
        viewModelScope.launch {
            runCatchingCancellable { repository.selectPalette(name) }
                .onFailure { err -> showError(err.message ?: "切换配色失败") }
        }
    }

    fun createCustomPalette(rawName: String, colors: List<String>) {
        val name = rawName.trim()
        if (name.isEmpty()) {
            showError("请输入自定义配色名称")
            return
        }
        val cleanColors = colors.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleanColors.isEmpty()) {
            showError("请至少保留一个颜色值")
            return
        }
        viewModelScope.launch {
            runCatchingCancellable {
                val existing = repository.dao.getAllPalettes().firstOrNull { it.name == name }
                if (existing?.isBuiltin == true) {
                    error("不可覆盖内置配色名称")
                }
                val colorsJson = JSONArray().apply { cleanColors.forEach { put(it) } }.toString()
                repository.dao.upsertPalette(
                    PaletteEntity(
                        name = name,
                        colorsJson = colorsJson,
                        overridesJson = existing?.overridesJson ?: "{}",
                        isBuiltin = false,
                        isSelected = false,
                    ),
                )
                repository.dao.selectPalette(name)
            }.onSuccess {
                showMessage("已创建并应用配色「$name」")
            }.onFailure { err ->
                showError(err.message ?: "创建自定义配色失败")
            }
        }
    }

    fun deleteCustomPalette(name: String) {
        viewModelScope.launch {
            runCatchingCancellable {
                repository.dao.deleteCustomPalette(name)
                val remaining = repository.dao.getAllPalettes()
                if (remaining.none { it.isSelected }) {
                    remaining.firstOrNull()?.let { repository.dao.selectPalette(it.name) }
                }
            }.onSuccess {
                showMessage("已删除自定义配色「$name」")
            }.onFailure { err ->
                showError(err.message ?: "删除失败")
            }
        }
    }

    fun setWallpaperUri(uriString: String?) {
        viewModelScope.launch {
            updateSettingsInternal { it.copy(wallpaperUri = uriString) }
            if (uriString != null) {
                showMessage("已更新本地课表壁纸")
            }
        }
    }

    fun clearWallpaper() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val dir = File(appContext.filesDir, PanicWipeManager.WALLPAPERS_DIR)
                if (dir.exists()) {
                    dir.listFiles()?.forEach { it.delete() }
                }
            }
            updateSettingsInternal { it.copy(wallpaperUri = null) }
            showMessage("已清除课表壁纸")
        }
    }

    fun updateCardOpacity(opacity: Float) {
        viewModelScope.launch {
            updateSettingsInternal { it.copy(cardOpacity = opacity.coerceIn(0.3f, 1.0f)) }
        }
    }

    fun updateCardCornerRadius(radiusDp: Float) {
        viewModelScope.launch {
            updateSettingsInternal { it.copy(cardCornerRadiusDp = radiusDp.coerceIn(0f, 20f)) }
        }
    }

    fun updateWallpaperBlur(blurDp: Float) {
        viewModelScope.launch {
            updateSettingsInternal { it.copy(wallpaperBlurDp = blurDp.coerceIn(0f, 24f)) }
        }
    }

    fun setShowMiddaySections(show: Boolean) {
        viewModelScope.launch {
            updateSettingsInternal { it.copy(showMiddaySections = show) }
        }
    }

    fun setCourseReminderEnabled(enabled: Boolean) {
        viewModelScope.launch {
            val updated = updateSettingsInternal { it.copy(courseReminderEnabled = enabled) } ?: return@launch
            rescheduleReminders(updated)
            showMessage(if (enabled) "已开启上课提醒" else "已关闭上课提醒")
        }
    }

    fun setReminderMinutes(minutes: Int) {
        val clamped = minutes.coerceIn(1, 60)
        viewModelScope.launch {
            val updated = updateSettingsInternal { it.copy(reminderMinutes = clamped) } ?: return@launch
            if (updated.courseReminderEnabled) {
                rescheduleReminders(updated)
            }
            showMessage("提醒提前时间已设为 $clamped 分钟")
        }
    }

    fun setExamReminderEnabled(enabled: Boolean) {
        viewModelScope.launch {
            val updated = updateSettingsInternal { it.copy(examReminderEnabled = enabled) } ?: return@launch
            rescheduleReminders(updated)
            showMessage(if (enabled) "已开启考试提醒" else "已关闭考试提醒")
        }
    }

    fun setCourseDndEnabled(enabled: Boolean) {
        viewModelScope.launch {
            val updated = updateSettingsInternal { it.copy(courseDndEnabled = enabled) } ?: return@launch
            val state = _uiState.value
            val intervals = CampusTime.buildCourseDndIntervals(
                courses = state.courses,
                termStart = state.termStartDate,
                nowMs = System.currentTimeMillis(),
            )
            CourseDndScheduler.sync(appContext, updated.courseDndEnabled, intervals)
            refreshSystemPermissions()
            showMessage(if (enabled) "已启用上课自动勿扰规则" else "已关闭上课自动勿扰")
        }
    }

    fun toggleCalendarSelection(calendarId: Long) {
        userModifiedCalendarSelection = true
        _uiState.update { state ->
            val next = state.selectedCalendarIds.toMutableSet()
            if (!next.add(calendarId)) {
                next.remove(calendarId)
            }
            if (next.isEmpty()) {
                next.add(CalendarSyncManager.LOCAL_CALENDAR_ID)
            }
            state.copy(selectedCalendarIds = next)
        }
    }

    fun syncToSystemCalendar() {
        val state = _uiState.value
        if (state.isBusy) return
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, feedbackMessage = null, errorMessage = null) }
            try {
                val result = withContext(Dispatchers.IO) {
                    CalendarSyncManager.syncCourses(
                        context = appContext,
                        courses = state.courses,
                        termStart = state.termStartDate,
                        targetCalendarIds = state.selectedCalendarIds.toList(),
                        reminderMinutes = state.settings.reminderMinutes,
                    )
                }
                if (result.success) {
                    val json = JSONArray().apply {
                        result.resolvedCalendarIds.forEach { put(it) }
                    }.toString()
                    updateSettingsInternal { it.copy(syncedCalendarIdsJson = json) }
                    showMessage("已同步 ${result.syncedCount} 门课程到系统日历")
                } else {
                    showError(result.error ?: "系统日历同步失败")
                }
            } finally {
                _uiState.update { it.copy(isBusy = false) }
                refreshSystemPermissions()
            }
        }
    }

    fun clearSyncedCalendars() {
        if (_uiState.value.isBusy) return
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, feedbackMessage = null, errorMessage = null) }
            try {
                val ok = withContext(Dispatchers.IO) {
                    CalendarSyncManager.clearSynced(appContext)
                }
                if (ok) {
                    updateSettingsInternal { it.copy(syncedCalendarIdsJson = "[]") }
                    showMessage("已清除所有已同步的课表日历")
                } else {
                    showError("清除失败，请确认已授予日历读写权限")
                }
            } finally {
                _uiState.update { it.copy(isBusy = false) }
                refreshSystemPermissions()
            }
        }
    }

    fun setWidgetPrivacyMask(enabled: Boolean) {
        viewModelScope.launch {
            updateSettingsInternal { it.copy(widgetPrivacyMask = enabled) }
            WidgetAlarmReceiver.refreshAllAndSchedule(appContext)
            showMessage(if (enabled) "已开启小组件隐私遮罩" else "已关闭小组件隐私遮罩")
        }
    }

    fun refreshWidgetsNow() {
        WidgetAlarmReceiver.refreshAllAndSchedule(appContext)
        showMessage("已触发桌面小组件刷新")
    }

    private suspend fun updateSettingsInternal(
        transform: (AppSettingsEntity) -> AppSettingsEntity,
    ): AppSettingsEntity? = runCatchingCancellable {
        val current = repository.getSettings()
        val next = transform(current)
        repository.updateSettings(next)
        next
    }.onFailure { err ->
        showError(err.message ?: "保存设置失败")
    }.getOrNull()

    private fun rescheduleReminders(settings: AppSettingsEntity) {
        val state = _uiState.value
        ReminderScheduler.rescheduleAll(
            context = appContext,
            courses = state.courses,
            exams = state.exams,
            settings = settings,
            termStart = state.termStartDate,
        )
    }

    class Factory(
        private val appContext: Context,
        private val repository: CampusRepository,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return ToolsViewModel(
                appContext = appContext.applicationContext,
                repository = repository,
            ) as T
        }
    }

    companion object {
        const val WALLPAPER_FILE_PREFIX = "bg_"
    }
}
