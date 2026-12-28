package dev.iwut.fortress.data

import androidx.room.withTransaction
import dev.iwut.fortress.security.SessionLockManager
import dev.iwut.fortress.security.StrongBoxVault
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import uniffi.iwut_core.AcademicSystem
import uniffi.iwut_core.CourseChangeNotice
import uniffi.iwut_core.CourseItem
import uniffi.iwut_core.ExamItem
import uniffi.iwut_core.GradeItem
import uniffi.iwut_core.GradeSummary
import uniffi.iwut_core.IwutException
import uniffi.iwut_core.IwutSession
import uniffi.iwut_core.LabCaptcha
import uniffi.iwut_core.SharedCoursePayload
import uniffi.iwut_core.SharedPalettePayload
import uniffi.iwut_core.StudentProfile
import uniffi.iwut_core.TermSchedule
import java.util.Arrays

interface CampusProtocolBridge {
    suspend fun bindProfile(username: ByteArray, password: ByteArray): StudentProfile
    suspend fun clearSession()
    suspend fun fetchBachelorSchedule(
        username: ByteArray,
        password: ByteArray,
        expectedStudentId: String?,
    ): TermSchedule
    suspend fun fetchMasterSchedule(
        username: ByteArray,
        password: ByteArray,
        expectedStudentId: String?,
    ): TermSchedule
    suspend fun fetchBachelorGrades(
        username: ByteArray,
        password: ByteArray,
        expectedStudentId: String?,
    ): List<GradeItem>
    suspend fun fetchBachelorExams(
        username: ByteArray,
        password: ByteArray,
        termCode: String,
    ): List<ExamItem>
    suspend fun fetchMasterExams(
        username: ByteArray,
        password: ByteArray,
        expectedStudentId: String?,
    ): List<ExamItem>
    suspend fun fetchLabCaptcha(): LabCaptcha
    suspend fun fetchLabCourses(
        username: ByteArray,
        password: ByteArray,
        captchaKey: String,
        captchaCode: String,
        termStartDate: String,
    ): List<CourseItem>
    suspend fun submitCasSmsCode(code: String, allowRoot404: Boolean)
    suspend fun fetchMobileCaptcha(): ByteArray
    suspend fun sendMobileSms(mobile: String, captcha: String)
    suspend fun loginMobile(mobile: String, code: String, serviceUrl: String, account: String?)
    suspend fun setStrictPinning(enabled: Boolean)
    fun dedupeCourses(courses: List<CourseItem>): List<CourseItem>
    fun diffCourseChanges(
        previous: List<CourseItem>,
        current: List<CourseItem>,
        termStart: String,
        nowMs: Long,
    ): List<CourseChangeNotice>
    fun computeGradeSummary(grades: List<GradeItem>): GradeSummary
}

class UniffiCampusProtocolBridge(
    private val session: IwutSession,
) : CampusProtocolBridge {
    override suspend fun bindProfile(username: ByteArray, password: ByteArray): StudentProfile =
        session.bindProfile(username, password)

    override suspend fun clearSession() = session.clearSession()

    override suspend fun fetchBachelorSchedule(
        username: ByteArray,
        password: ByteArray,
        expectedStudentId: String?,
    ): TermSchedule = session.fetchBachelorSchedule(username, password, expectedStudentId)

    override suspend fun fetchMasterSchedule(
        username: ByteArray,
        password: ByteArray,
        expectedStudentId: String?,
    ): TermSchedule = session.fetchMasterSchedule(username, password, expectedStudentId)

    override suspend fun fetchBachelorGrades(
        username: ByteArray,
        password: ByteArray,
        expectedStudentId: String?,
    ): List<GradeItem> = session.fetchBachelorGrades(username, password, expectedStudentId)

    override suspend fun fetchBachelorExams(
        username: ByteArray,
        password: ByteArray,
        termCode: String,
    ): List<ExamItem> = session.fetchBachelorExams(username, password, termCode)

    override suspend fun fetchMasterExams(
        username: ByteArray,
        password: ByteArray,
        expectedStudentId: String?,
    ): List<ExamItem> = session.fetchMasterExams(username, password, expectedStudentId)

    override suspend fun fetchLabCaptcha(): LabCaptcha = session.fetchLabCaptcha()

    override suspend fun fetchLabCourses(
        username: ByteArray,
        password: ByteArray,
        captchaKey: String,
        captchaCode: String,
        termStartDate: String,
    ): List<CourseItem> =
        session.fetchLabCourses(username, password, captchaKey, captchaCode, termStartDate)

    override suspend fun submitCasSmsCode(code: String, allowRoot404: Boolean) =
        session.submitCasSmsCode(code, allowRoot404)

    override suspend fun fetchMobileCaptcha(): ByteArray = session.fetchMobileCaptcha()

    override suspend fun sendMobileSms(mobile: String, captcha: String) =
        session.sendMobileSms(mobile, captcha)

    override suspend fun loginMobile(
        mobile: String,
        code: String,
        serviceUrl: String,
        account: String?,
    ) = session.loginMobile(mobile, code, serviceUrl, account)

    override suspend fun setStrictPinning(enabled: Boolean) = session.setStrictPinning(enabled)

    override fun dedupeCourses(courses: List<CourseItem>): List<CourseItem> =
        uniffi.iwut_core.dedupeCourses(courses)

    override fun diffCourseChanges(
        previous: List<CourseItem>,
        current: List<CourseItem>,
        termStart: String,
        nowMs: Long,
    ): List<CourseChangeNotice> =
        uniffi.iwut_core.diffCourseChanges(previous, current, termStart, nowMs)

    override fun computeGradeSummary(grades: List<GradeItem>): GradeSummary =
        uniffi.iwut_core.computeGradeSummary(grades)
}

data class ScheduleSyncResult(
    val courseCount: Int,
    val changeNotices: List<AcademicNotificationEntity>,
)

class CampusRepository(
    private val db: EncryptedDatabase,
    private val vault: StrongBoxVault,
    private val sessionLock: SessionLockManager,
    private val bridge: CampusProtocolBridge,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    val dao: CampusDao = db.campusDao()

    @Volatile
    private var casCredentialsChanged: Boolean = false

    fun observeVaultRevision(): StateFlow<Long> = vault.revision

    fun needsProfileRebind(): Boolean = casCredentialsChanged

    suspend fun ensureDefaults() {
        dao.insertPalettesIfAbsent(BuiltinPalettes.ALL)
        val existingDefault = dao.getPalette(BuiltinPalettes.DEFAULT_NAME)
        if (existingDefault != null &&
            existingDefault.isBuiltin &&
            existingDefault.colorsJson in BuiltinPalettes.MIGRATABLE_DEFAULT_COLORS_JSON
        ) {
            dao.upsertPalette(existingDefault.copy(colorsJson = BuiltinPalettes.DEFAULT_COLORS_JSON))
        }
        dao.insertSettingsIfAbsent(AppSettingsEntity())
    }

    fun hasCasCredentials(): Boolean =
        vault.hasSecret(StrongBoxVault.SLOT_CAS_USER) &&
            vault.hasSecret(StrongBoxVault.SLOT_CAS_PASS)

    fun hasLabCredentials(): Boolean =
        vault.hasSecret(StrongBoxVault.SLOT_LAB_USER) &&
            vault.hasSecret(StrongBoxVault.SLOT_LAB_PASS)

    suspend fun saveCasCredentials(username: ByteArray, password: ByteArray) {
        bridge.clearSession()
        saveCasCredentialsWithoutClearing(username, password)
        casCredentialsChanged = true
    }

    suspend fun clearCasCredentials() {
        vault.removeSecret(StrongBoxVault.SLOT_CAS_USER)
        vault.removeSecret(StrongBoxVault.SLOT_CAS_PASS)
        bridge.clearSession()
        casCredentialsChanged = true
    }

    /**
     * Verifies candidate CAS credentials against the remote server before persisting them.
     * If step 1 password verification succeeds and triggers an SMS challenge, credentials are
     * persisted without clearing the pending CAS session so SMS submission can complete binding.
     */
    suspend fun verifyAndBindCasCredentials(
        username: ByteArray,
        password: ByteArray,
    ): UserProfileEntity {
        bridge.clearSession()
        val profile = try {
            bridge.bindProfile(username, password)
        } catch (e: IwutException.SmsVerificationRequired) {
            saveCasCredentialsWithoutClearing(username, password)
            casCredentialsChanged = true
            throw e
        }
        saveCasCredentialsWithoutClearing(username, password)
        return upsertBoundProfile(profile)
    }

    private suspend fun saveCasCredentialsWithoutClearing(
        username: ByteArray,
        password: ByteArray,
    ) {
        sessionLock.withSessionKek { kek ->
            vault.saveSecret(StrongBoxVault.SLOT_CAS_USER, username, kek)
            vault.saveSecret(StrongBoxVault.SLOT_CAS_PASS, password, kek)
        }
    }

    suspend fun saveLabCredentials(username: ByteArray, password: ByteArray) {
        sessionLock.withSessionKek { kek ->
            vault.saveSecret(StrongBoxVault.SLOT_LAB_USER, username, kek)
            vault.saveSecret(StrongBoxVault.SLOT_LAB_PASS, password, kek)
        }
    }

    suspend fun submitCasSmsCode(code: String, allowRoot404: Boolean) =
        bridge.submitCasSmsCode(code, allowRoot404)

    suspend fun fetchMobileCaptcha(): ByteArray = bridge.fetchMobileCaptcha()

    suspend fun sendMobileSms(mobile: String, captcha: String) =
        bridge.sendMobileSms(mobile, captcha)

    suspend fun loginMobile(
        mobile: String,
        code: String,
        serviceUrl: String,
        account: String?,
    ) = bridge.loginMobile(mobile, code, serviceUrl, account)

    suspend fun bindProfileFromVault(): UserProfileEntity = withCasCredentials { user, pass ->
        val profile = bridge.bindProfile(user, pass)
        upsertBoundProfile(profile)
    }

    suspend fun bindProfileFromActiveSession(): UserProfileEntity {
        val profile = bridge.bindProfile(ByteArray(0), ByteArray(0))
        return upsertBoundProfile(profile)
    }

    private suspend fun upsertBoundProfile(profile: StudentProfile): UserProfileEntity =
        db.withTransaction {
            val existing = dao.getProfile()
            val accountSwitched = existing != null && existing.studentId != profile.studentId
            if (accountSwitched) {
                dao.deleteCoursesExceptSource(CourseSource.MANUAL)
                dao.replaceAllGrades(emptyList())
                dao.replaceAllExams(emptyList())
                dao.clearNotifications()
            }
            val entity = UserProfileEntity(
                studentId = profile.studentId,
                name = profile.name,
                cardId = profile.cardId,
                college = profile.college,
                eduLevel = profile.eduLevel,
                academicSystem = profile.academicSystem.name,
                termCode = if (accountSwitched) "" else existing?.termCode.orEmpty(),
                termStartDate = if (accountSwitched) "" else existing?.termStartDate.orEmpty(),
                lastSyncedAt = clockMs(),
            )
            dao.upsertProfile(entity)
            casCredentialsChanged = false
            entity
        }

    private suspend fun ensureCurrentProfile(): UserProfileEntity =
        if (casCredentialsChanged) {
            bindProfileFromVault()
        } else {
            dao.getProfile() ?: bindProfileFromVault()
        }

    private suspend fun fetchScheduleForProfile(
        user: ByteArray,
        pass: ByteArray,
        profile: UserProfileEntity,
    ): TermSchedule = when (profile.academicSystem) {
        AcademicSystem.MASTER.name ->
            bridge.fetchMasterSchedule(user, pass, profile.studentId)
        else ->
            bridge.fetchBachelorSchedule(user, pass, profile.studentId)
    }

    suspend fun syncSchedule(): ScheduleSyncResult {
        val profile = ensureCurrentProfile()
        val schedule = withCasCredentials { user, pass ->
            fetchScheduleForProfile(user, pass, profile)
        }
        return applyImportedSchedule(schedule)
    }

    suspend fun syncScheduleFromActiveSession(): ScheduleSyncResult {
        val profile = dao.getProfile() ?: bindProfileFromActiveSession()
        val schedule = if (hasCasCredentials()) {
            withCasCredentials { user, pass ->
                fetchScheduleForProfile(user, pass, profile)
            }
        } else {
            fetchScheduleForProfile(ByteArray(0), ByteArray(0), profile)
        }
        return applyImportedSchedule(schedule)
    }

    internal suspend fun applyImportedSchedule(
        schedule: TermSchedule,
        nowMs: Long = clockMs(),
    ): ScheduleSyncResult = db.withTransaction {
        val existingProfile = dao.getProfile()
        val previous = dao.getAllCourses()
        val preserved = previous.filter { it.source != CourseSource.IMPORTED }
        val combined = schedule.courses + preserved.map { it.toCourseItem() }
        val deduped = bridge.dedupeCourses(combined)

        dao.replaceAllCourses(deduped.map { it.toEntity() })

        val shouldDiff = existingProfile != null &&
            existingProfile.termCode.isNotBlank() &&
            existingProfile.termCode == schedule.termCode &&
            schedule.termStartDate.isNotBlank() &&
            previous.any { it.source == CourseSource.IMPORTED }
        val notices = if (shouldDiff) {
            bridge.diffCourseChanges(
                previous = previous.map { it.toCourseItem() },
                current = deduped,
                termStart = schedule.termStartDate,
                nowMs = nowMs,
            ).map { it.toEntity() }
        } else {
            emptyList()
        }
        if (notices.isNotEmpty()) {
            dao.insertNotifications(notices)
        }

        existingProfile?.let { existing ->
            val nextTermCode = schedule.termCode.ifBlank { existing.termCode }
            val nextTermStartDate = schedule.termStartDate.ifBlank {
                if (nextTermCode == existing.termCode) existing.termStartDate else ""
            }
            dao.upsertProfile(
                existing.copy(
                    termCode = nextTermCode,
                    termStartDate = nextTermStartDate,
                    lastSyncedAt = nowMs,
                ),
            )
        }
        ScheduleSyncResult(courseCount = deduped.size, changeNotices = notices)
    }

    suspend fun syncGrades(): List<GradeEntity> {
        val profile = ensureCurrentProfile()
        if (profile.academicSystem == AcademicSystem.MASTER.name) {
            error("研究生账号暂不支持本科成绩查询")
        }
        val items = withCasCredentials { user, pass ->
            bridge.fetchBachelorGrades(user, pass, profile.studentId)
        }
        val entities = items.map { it.toEntity() }
        dao.replaceAllGrades(entities)
        return entities
    }

    suspend fun syncExams(): List<ExamEntity> {
        val profile = ensureCurrentProfile()
        val items = withCasCredentials { user, pass ->
            when (profile.academicSystem) {
                AcademicSystem.MASTER.name ->
                    bridge.fetchMasterExams(user, pass, profile.studentId)
                else ->
                    bridge.fetchBachelorExams(user, pass, profile.termCode)
            }
        }
        val entities = items.map { it.toEntity() }
        dao.replaceAllExams(entities)
        return entities
    }

    suspend fun fetchLabCaptcha(): LabCaptcha = bridge.fetchLabCaptcha()

    suspend fun syncLabCourses(captchaKey: String, captchaCode: String): List<CourseEntity> {
        val profile = dao.getProfile() ?: error("请先绑定智慧理工大账号")
        check(profile.termStartDate.isNotBlank()) { "请先同步教务课表以获取本学期开学日期" }
        val labCourses = withLabCredentials { user, pass ->
            bridge.fetchLabCourses(user, pass, captchaKey, captchaCode, profile.termStartDate)
        }
        return db.withTransaction {
            val others = dao.getAllCourses().filter { it.source != CourseSource.LAB }
            val deduped = bridge.dedupeCourses(others.map { it.toCourseItem() } + labCourses)
            val entities = deduped.map { it.toEntity() }
            dao.replaceAllCourses(entities)
            entities
        }
    }

    suspend fun saveManualCourseSlots(previousName: String?, slots: List<CourseEntity>) {
        dao.saveManualCourseSlots(previousName, slots)
    }

    suspend fun deleteCourseByName(name: String, source: String? = null) {
        if (source == null) {
            dao.deleteCoursesByName(name)
        } else {
            dao.deleteCoursesByNameAndSource(name, source)
        }
    }

    suspend fun setCourseColorOverride(courseName: String, colorHex: String?) = db.withTransaction {
        val palettes = dao.getAllPalettes()
        val selected = palettes.firstOrNull { it.isSelected }
            ?: palettes.firstOrNull { it.name == BuiltinPalettes.DEFAULT_NAME }
            ?: return@withTransaction
        val overrides = runCatching { JSONObject(selected.overridesJson) }.getOrDefault(JSONObject())
        if (colorHex.isNullOrBlank()) {
            overrides.remove(courseName)
        } else {
            overrides.put(courseName, colorHex)
        }
        dao.upsertPalette(selected.copy(overridesJson = overrides.toString()))
    }

    suspend fun importSharedCourse(payload: SharedCoursePayload) {
        val entities = payload.slots.map { slot ->
            CourseEntity(
                name = payload.name,
                room = slot.room,
                teacher = payload.teacher,
                dayOfWeek = slot.dayOfWeek.toInt(),
                sectionStart = slot.sectionStart.toInt(),
                sectionEnd = slot.sectionEnd.toInt(),
                weekStart = slot.weekStart.toInt(),
                weekEnd = slot.weekEnd.toInt(),
                startTime = slot.startTime,
                endTime = slot.endTime,
                timeMode = slot.timeMode ?: if (!slot.startTime.isNullOrBlank() && !slot.endTime.isNullOrBlank()) "time" else "sections",
                note = slot.note,
                seat = slot.seat,
                source = CourseSource.MANUAL,
            )
        }
        dao.saveManualCourseSlots(previousName = payload.name, slots = entities)
    }

    suspend fun importSharedPalette(payload: SharedPalettePayload): String = db.withTransaction {
        val existing = dao.getAllPalettes().associateBy { it.name }
        var targetName = payload.name.ifBlank { "导入配色" }
        if (existing[targetName]?.isBuiltin == true) {
            targetName = "$targetName (导入)"
        }
        val colorsJson = JSONArray().apply { payload.colors.forEach { put(it) } }.toString()
        val overridesJson = JSONObject().apply {
            payload.overrides.forEach { put(it.courseName, it.color) }
        }.toString()
        dao.upsertPalette(
            PaletteEntity(
                name = targetName,
                colorsJson = colorsJson,
                overridesJson = overridesJson,
                isBuiltin = false,
                isSelected = false,
            ),
        )
        dao.selectPalette(targetName)
        targetName
    }

    fun computeGradeSummary(grades: List<GradeEntity>): GradeSummary =
        bridge.computeGradeSummary(grades.map { it.toGradeItem() })

    suspend fun getSettings(): AppSettingsEntity = dao.getSettings() ?: AppSettingsEntity()

    suspend fun updateSettings(settings: AppSettingsEntity) {
        val previousPinning = dao.getSettings()?.strictTlsPinning ?: AppSettingsEntity().strictTlsPinning
        dao.upsertSettings(settings)
        if (previousPinning != settings.strictTlsPinning) {
            bridge.setStrictPinning(settings.strictTlsPinning)
        }
    }

    suspend fun selectPalette(name: String) = dao.selectPalette(name)

    suspend fun clearSession() = bridge.clearSession()

    private suspend inline fun <T> withCasCredentials(
        crossinline block: suspend (username: ByteArray, password: ByteArray) -> T,
    ): T = withSecretPair(StrongBoxVault.SLOT_CAS_USER, StrongBoxVault.SLOT_CAS_PASS, "未绑定智慧理工大账号", block)

    private suspend inline fun <T> withLabCredentials(
        crossinline block: suspend (username: ByteArray, password: ByteArray) -> T,
    ): T = withSecretPair(StrongBoxVault.SLOT_LAB_USER, StrongBoxVault.SLOT_LAB_PASS, "未保存实验教学系统凭据", block)

    private suspend inline fun <T> withSecretPair(
        userSlot: String,
        passSlot: String,
        missingMessage: String,
        crossinline block: suspend (username: ByteArray, password: ByteArray) -> T,
    ): T = sessionLock.withSessionKek { kek ->
        var user: ByteArray? = null
        var pass: ByteArray? = null
        try {
            user = vault.loadSecret(userSlot, kek)
            pass = vault.loadSecret(passSlot, kek)
            if (user == null || pass == null) {
                error(missingMessage)
            }
            block(user, pass)
        } finally {
            user?.let { Arrays.fill(it, 0.toByte()) }
            pass?.let { Arrays.fill(it, 0.toByte()) }
        }
    }
}

fun CourseEntity.toCourseItem(): CourseItem = CourseItem(
    name = name,
    room = room,
    teacher = teacher,
    dayOfWeek = dayOfWeek.coerceIn(0, 255).toUByte(),
    sectionStart = sectionStart.coerceIn(0, 255).toUByte(),
    sectionEnd = sectionEnd.coerceIn(0, 255).toUByte(),
    weekStart = weekStart.coerceIn(0, 255).toUByte(),
    weekEnd = weekEnd.coerceIn(0, 255).toUByte(),
    startTime = startTime,
    endTime = endTime,
    timeMode = timeMode,
    note = note,
    seat = seat,
    source = source,
)

fun CourseItem.toEntity(): CourseEntity = CourseEntity(
    name = name,
    room = room,
    teacher = teacher,
    dayOfWeek = dayOfWeek.toInt(),
    sectionStart = sectionStart.toInt(),
    sectionEnd = sectionEnd.toInt(),
    weekStart = weekStart.toInt(),
    weekEnd = weekEnd.toInt(),
    startTime = startTime,
    endTime = endTime,
    timeMode = timeMode,
    note = note,
    seat = seat,
    source = source,
)

fun GradeItem.toEntity(): GradeEntity = GradeEntity(
    id = id,
    term = term,
    courseName = courseName,
    courseCode = courseCode,
    courseNature = courseNature,
    totalScore = totalScore,
    credits = credits,
    gradePoint = gradePoint,
    retakeLabel = retakeLabel,
)

fun GradeEntity.toGradeItem(): GradeItem = GradeItem(
    id = id,
    term = term,
    courseName = courseName,
    courseCode = courseCode,
    courseNature = courseNature,
    totalScore = totalScore,
    credits = credits,
    gradePoint = gradePoint,
    retakeLabel = retakeLabel,
)

fun ExamItem.toEntity(): ExamEntity = ExamEntity(
    id = id,
    courseName = courseName,
    courseCode = courseCode,
    sequence = sequence,
    rawStatus = rawStatus,
    date = date,
    startTime = startTime,
    endTime = endTime,
    startAt = startAt,
    endAt = endAt,
    location = location,
    seat = seat,
    teacher = teacher,
    description = description,
    arranged = arranged,
)

fun CourseChangeNotice.toEntity(): AcademicNotificationEntity = AcademicNotificationEntity(
    id = id,
    kind = "course_change",
    courseName = courseName,
    summary = summary,
    detailJson = detailJson,
    createdAtMs = createdAtMs,
    isRead = false,
)
