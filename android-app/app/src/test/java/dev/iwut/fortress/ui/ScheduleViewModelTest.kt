package dev.iwut.fortress.ui

import android.content.Context
import android.security.keystore.StrongBoxUnavailableException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.iwut.fortress.data.CampusProtocolBridge
import dev.iwut.fortress.data.CampusRepository
import dev.iwut.fortress.data.CourseEntity
import dev.iwut.fortress.data.CourseSource
import dev.iwut.fortress.data.EncryptedDatabase
import dev.iwut.fortress.data.UserProfileEntity
import dev.iwut.fortress.sandbox.IsolatedShareResult
import dev.iwut.fortress.security.HardwareKeyProvider
import dev.iwut.fortress.security.KeyBackend
import dev.iwut.fortress.security.SessionLockManager
import dev.iwut.fortress.security.StrongBoxVault
import dev.iwut.fortress.ui.schedule.ScheduleViewModel
import dev.iwut.fortress.ui.schedule.SyncState
import dev.iwut.fortress.ui.schedule.groupOverlappingCourses
import dev.iwut.fortress.ui.schedule.visibleSections
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import uniffi.iwut_core.CourseChangeNotice
import uniffi.iwut_core.CourseItem
import uniffi.iwut_core.ExamItem
import uniffi.iwut_core.GradeItem
import uniffi.iwut_core.GradeSummary
import uniffi.iwut_core.IwutException
import uniffi.iwut_core.LabCaptcha
import uniffi.iwut_core.StudentProfile
import uniffi.iwut_core.TermSchedule
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScheduleViewModelTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var context: Context
    private lateinit var vault: StrongBoxVault
    private lateinit var db: EncryptedDatabase

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences(StrongBoxVault.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        vault = StrongBoxVault(context, FakeHardwareKeyProvider())
        db = Room.inMemoryDatabaseBuilder(context, EncryptedDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
        EncryptedDatabase.closeAndResetInstance()
        Dispatchers.resetMain()
    }

    @Test
    fun test_schedule_slot_grouper_stacks_overlapping_courses_without_hiding_any() {
        val math = CourseEntity(
            id = 1L,
            name = "高等数学",
            room = "鉴主101",
            teacher = "张老师",
            dayOfWeek = 1,
            sectionStart = 1,
            sectionEnd = 2,
            weekStart = 1,
            weekEnd = 16,
            source = CourseSource.IMPORTED,
        )
        val physics = CourseEntity(
            id = 2L,
            name = "大学物理",
            room = "鉴主202",
            teacher = "李老师",
            dayOfWeek = 1,
            sectionStart = 2,
            sectionEnd = 3,
            weekStart = 1,
            weekEnd = 16,
            source = CourseSource.IMPORTED,
        )
        val separate = CourseEntity(
            id = 3L,
            name = "英语",
            room = "东院301",
            teacher = "王老师",
            dayOfWeek = 1,
            sectionStart = 8,
            sectionEnd = 9,
            weekStart = 1,
            weekEnd = 16,
            source = CourseSource.IMPORTED,
        )
        val wrongWeek = CourseEntity(
            id = 4L,
            name = "结课课程",
            room = "东院101",
            teacher = "赵老师",
            dayOfWeek = 1,
            sectionStart = 1,
            sectionEnd = 2,
            weekStart = 10,
            weekEnd = 12,
            source = CourseSource.IMPORTED,
        )

        val clusters = groupOverlappingCourses(
            courses = listOf(physics, separate, math, wrongWeek),
            week = 3,
        )

        assertEquals(2, clusters.size)
        val merged = clusters[0]
        assertEquals(1, merged.dayOfWeek)
        assertEquals(1, merged.sectionStart)
        assertEquals(3, merged.sectionEnd)
        assertEquals(listOf("高等数学", "大学物理"), merged.courses.map { it.name })

        val isolated = clusters[1]
        assertEquals(1, isolated.dayOfWeek)
        assertEquals(8, isolated.sectionStart)
        assertEquals(9, isolated.sectionEnd)
        assertEquals(listOf("英语"), isolated.courses.map { it.name })
    }

    @Test
    fun test_schedule_viewmodel_week_math_handles_midday_collapse_and_manual_save() = runTest {
        val coreOnly = listOf(
            CourseEntity(
                id = 1L,
                name = "编译原理",
                room = "鉴主301",
                teacher = "陈老师",
                dayOfWeek = 2,
                sectionStart = 1,
                sectionEnd = 2,
                weekStart = 1,
                weekEnd = 16,
                source = CourseSource.IMPORTED,
            ),
        )
        val collapsed = visibleSections(coursesInWeek = coreOnly, showMiddaySections = false)
        assertFalse(6 in collapsed)
        assertFalse(7 in collapsed)
        assertFalse(13 in collapsed)
        assertEquals(listOf(1, 2, 3, 4, 5, 8, 9, 10, 11, 12, 14, 15, 16), collapsed)

        val middayCourse = CourseEntity(
            id = 2L,
            name = "午间实验",
            room = "实验楼201",
            teacher = "刘老师",
            dayOfWeek = 3,
            sectionStart = 6,
            sectionEnd = 6,
            weekStart = 1,
            weekEnd = 16,
            source = CourseSource.LAB,
        )
        val expanded = visibleSections(
            coursesInWeek = coreOnly + middayCourse,
            showMiddaySections = false,
        )
        assertTrue(6 in expanded)
        assertFalse(7 in expanded)
        assertFalse(13 in expanded)

        val bridge = FakeCampusBridge()
        val sessionLock = SessionLockManager(vault = vault, scope = this)
        val repo = CampusRepository(
            db = db,
            vault = vault,
            sessionLock = sessionLock,
            bridge = bridge,
            clockMs = { 1_773_014_400_000L },
        )
        repo.ensureDefaults()
        db.campusDao().upsertProfile(
            UserProfileEntity(
                studentId = "20230001",
                name = "测试",
                cardId = "10001",
                college = "计算机学院",
                eduLevel = "本科",
                academicSystem = "BACHELOR",
                termCode = "2025-2026-2",
                termStartDate = "2026-03-02",
                lastSyncedAt = 1L,
            ),
        )

        val viewModel = ScheduleViewModel(
            repository = repo,
            parseShare = { IsolatedShareResult.Error("unused") },
            clockMs = { 1_773_014_400_000L }, // 2026-03-09 00:00:00 UTC -> Week 2 in Asia/Shanghai
        )
        awaitUntil { viewModel.uiState.value.profile != null }
        assertEquals(2, viewModel.uiState.value.currentActualWeek)
        assertEquals(2, viewModel.uiState.value.selectedWeek)

        val slots = listOf(
            CourseEntity(
                name = "操作系统研讨",
                room = "博学北101",
                teacher = "自己",
                dayOfWeek = 1,
                sectionStart = 6,
                sectionEnd = 6,
                weekStart = 1,
                weekEnd = 8,
                timeMode = "sections",
                source = CourseSource.MANUAL,
            ),
            CourseEntity(
                name = "操作系统研讨",
                room = "博学北102",
                teacher = "自己",
                dayOfWeek = 4,
                sectionStart = 14,
                sectionEnd = 15,
                weekStart = 1,
                weekEnd = 8,
                startTime = "19:00",
                endTime = "20:35",
                timeMode = "time",
                source = CourseSource.MANUAL,
            ),
        )
        viewModel.saveManualCourse(previousName = null, slots = slots)
        awaitUntil { viewModel.uiState.value.courses.count { it.name == "操作系统研讨" } == 2 }
        val saved = db.campusDao().getAllCourses().filter { it.name == "操作系统研讨" }
        assertEquals(2, saved.size)
        assertTrue(saved.all { it.source == CourseSource.MANUAL })
        val afterSaveState = viewModel.uiState.value
        val sectionsAfterSave = visibleSections(
            coursesInWeek = afterSaveState.courses.filter { 2 in it.weekStart..it.weekEnd },
            showMiddaySections = afterSaveState.settings.showMiddaySections,
        )
        assertTrue(6 in sectionsAfterSave)
    }

    @Test
    fun test_schedule_viewmodel_sms_challenge_state_transitions_and_clears_on_cancel() = runTest {
        val bridge = FakeCampusBridge().apply {
            scheduleError = IwutException.SmsVerificationRequired("8899")
        }
        val sessionLock = SessionLockManager(vault = vault, scope = this)
        val repo = CampusRepository(
            db = db,
            vault = vault,
            sessionLock = sessionLock,
            bridge = bridge,
        )
        repo.ensureDefaults()
        db.campusDao().upsertProfile(
            UserProfileEntity(
                studentId = "20230001",
                name = "测试",
                cardId = "10001",
                college = "计算机学院",
                eduLevel = "本科",
                academicSystem = "BACHELOR",
                termCode = "2025-2026-2",
                termStartDate = "2026-03-02",
                lastSyncedAt = 1L,
            ),
        )

        val viewModel = ScheduleViewModel(
            repository = repo,
            parseShare = { IsolatedShareResult.Error("unused") },
        )
        advanceUntilIdle()

        viewModel.syncAcademicSchedule(
            usernameBytes = "20230001".toByteArray(Charsets.UTF_8),
            passwordBytes = "hunter2".toByteArray(Charsets.UTF_8),
        )
        awaitUntil { viewModel.uiState.value.syncState is SyncState.SmsChallenge }
        val state = viewModel.uiState.value.syncState
        assertTrue("Expected SmsChallenge, got $state", state is SyncState.SmsChallenge)
        assertEquals("8899", (state as SyncState.SmsChallenge).phoneTail)

        viewModel.cancelSmsChallenge()
        assertEquals(SyncState.Idle, viewModel.uiState.value.syncState)
    }

    @Test
    fun test_cold_launch_advances_selected_week_to_current_actual_week() = runTest {
        val bridge = FakeCampusBridge()
        val sessionLock = SessionLockManager(vault = vault, scope = this)
        val repo = CampusRepository(
            db = db,
            vault = vault,
            sessionLock = sessionLock,
            bridge = bridge,
        )
        repo.ensureDefaults()

        // Cold launch before Room emits any profile: defaults to week 1 without pinning.
        val week3Ms = 1_773_619_200_000L // 2026-03-16 00:00:00 UTC -> Week 3 for termStart 2026-03-02
        val viewModel = ScheduleViewModel(
            repository = repo,
            parseShare = { IsolatedShareResult.Error("unused") },
            clockMs = { week3Ms },
        )
        assertEquals(1, viewModel.uiState.value.selectedWeek)

        db.campusDao().upsertProfile(
            UserProfileEntity(
                studentId = "20230001",
                name = "测试",
                cardId = "10001",
                college = "计算机学院",
                eduLevel = "本科",
                academicSystem = "BACHELOR",
                termCode = "2025-2026-2",
                termStartDate = "2026-03-02",
                lastSyncedAt = 1L,
            ),
        )

        awaitUntil { viewModel.uiState.value.profile != null }
        assertEquals(3, viewModel.uiState.value.currentActualWeek)
        assertEquals(3, viewModel.uiState.value.selectedWeek)
    }

    @Test
    fun test_empty_sms_and_lab_captcha_preserve_active_challenge_with_inline_error() = runTest {
        val bridge = FakeCampusBridge().apply {
            scheduleError = IwutException.SmsVerificationRequired("8899")
            nextLabCaptcha = LabCaptcha("k-lab-42", "data:image/png;base64,")
        }
        val sessionLock = SessionLockManager(vault = vault, scope = this)
        val repo = CampusRepository(
            db = db,
            vault = vault,
            sessionLock = sessionLock,
            bridge = bridge,
        )
        repo.ensureDefaults()
        db.campusDao().upsertProfile(
            UserProfileEntity(
                studentId = "20230001",
                name = "测试",
                cardId = "10001",
                college = "计算机学院",
                eduLevel = "本科",
                academicSystem = "BACHELOR",
                termCode = "2025-2026-2",
                termStartDate = "2026-03-02",
                lastSyncedAt = 1L,
            ),
        )

        val viewModel = ScheduleViewModel(
            repository = repo,
            parseShare = { IsolatedShareResult.Error("unused") },
        )
        awaitUntil { viewModel.uiState.value.profile != null }

        // 1. Empty SMS code preserves active SmsChallenge with inline error.
        viewModel.syncAcademicSchedule(
            usernameBytes = "20230001".toByteArray(Charsets.UTF_8),
            passwordBytes = "secret".toByteArray(Charsets.UTF_8),
        )
        awaitUntil { viewModel.uiState.value.syncState is SyncState.SmsChallenge }
        viewModel.submitSmsCode("   ")
        val smsAfterEmpty = viewModel.uiState.value.syncState as SyncState.SmsChallenge
        assertEquals("8899", smsAfterEmpty.phoneTail)
        assertTrue(!smsAfterEmpty.errorMessage.isNullOrBlank())

        // 2. Empty Lab captcha preserves active LabCaptchaPrompt and does NOT save Lab credentials.
        viewModel.startLabSync()
        awaitUntil { viewModel.uiState.value.syncState is SyncState.LabCaptchaPrompt }
        viewModel.submitLabSync(
            usernameBytes = "lab_user".toByteArray(Charsets.UTF_8),
            passwordBytes = "lab_pass".toByteArray(Charsets.UTF_8),
            captchaKey = "k-lab-42",
            captchaCode = "   ",
        )
        awaitUntil {
            val s = viewModel.uiState.value.syncState
            s is SyncState.LabCaptchaPrompt && !s.errorMessage.isNullOrBlank()
        }
        val labAfterEmpty = viewModel.uiState.value.syncState as SyncState.LabCaptchaPrompt
        assertEquals("k-lab-42", labAfterEmpty.captcha.key)
        assertFalse(vault.hasSecret(StrongBoxVault.SLOT_LAB_USER))
        assertFalse(vault.hasSecret(StrongBoxVault.SLOT_LAB_PASS))
    }

    @Test
    fun test_new_cas_credentials_always_rebind_profile_even_when_old_profile_exists() = runTest {
        val bridge = FakeCampusBridge().apply {
            nextProfile = StudentProfile(
                studentId = "20249999",
                name = "新同学",
                cardId = "20002",
                college = "自动化学院",
                eduLevel = "硕士",
                academicSystem = uniffi.iwut_core.AcademicSystem.MASTER,
            )
        }
        val sessionLock = SessionLockManager(vault = vault, scope = this)
        val repo = CampusRepository(
            db = db,
            vault = vault,
            sessionLock = sessionLock,
            bridge = bridge,
        )
        repo.ensureDefaults()
        db.campusDao().upsertProfile(
            UserProfileEntity(
                studentId = "20230001",
                name = "旧同学",
                cardId = "10001",
                college = "计算机学院",
                eduLevel = "本科",
                academicSystem = "BACHELOR",
                termCode = "2025-2026-2",
                termStartDate = "2026-03-02",
                lastSyncedAt = 1L,
            ),
        )

        val viewModel = ScheduleViewModel(
            repository = repo,
            parseShare = { IsolatedShareResult.Error("unused") },
        )
        awaitUntil { viewModel.uiState.value.profile?.studentId == "20230001" }

        viewModel.syncAcademicSchedule(
            usernameBytes = "20249999".toByteArray(Charsets.UTF_8),
            passwordBytes = "newpass".toByteArray(Charsets.UTF_8),
        )
        awaitUntil { viewModel.uiState.value.syncState is SyncState.Success }

        assertEquals(1, bridge.bindProfileCallCount)
        assertTrue(bridge.fetchMasterScheduleCalled)
        val updated = db.campusDao().getProfile()
        assertEquals("20249999", updated?.studentId)
        assertEquals("MASTER", updated?.academicSystem)
    }

    @Test
    fun test_invalid_cas_credentials_are_not_persisted_and_mobile_login_runs_closed_loop() = runTest {
        val bridge = FakeCampusBridge().apply {
            bindError = IwutException.InvalidCredentials()
        }
        val sessionLock = SessionLockManager(vault = vault, scope = this)
        val repo = CampusRepository(
            db = db,
            vault = vault,
            sessionLock = sessionLock,
            bridge = bridge,
        )
        repo.ensureDefaults()

        val viewModel = ScheduleViewModel(
            repository = repo,
            parseShare = { IsolatedShareResult.Error("unused") },
        )
        advanceUntilIdle()

        // Invalid password must NOT persist CAS credentials into the vault
        viewModel.syncAcademicSchedule(
            usernameBytes = "20230001".toByteArray(Charsets.UTF_8),
            passwordBytes = "wrong".toByteArray(Charsets.UTF_8),
        )
        awaitUntil { viewModel.uiState.value.syncState is SyncState.Error }
        assertFalse(vault.hasSecret(StrongBoxVault.SLOT_CAS_USER))
        assertFalse(vault.hasSecret(StrongBoxVault.SLOT_CAS_PASS))
        assertFalse(viewModel.uiState.value.hasCasCredentials)

        // Mobile SMS login without stored CAS credentials binds profile & syncs via empty-cred active session
        bridge.bindError = null
        bridge.nextScheduleCourses = listOf(
            CourseItem(
                name = "离散数学",
                room = "鉴主205",
                teacher = "刘老师",
                dayOfWeek = 1u,
                sectionStart = 1u,
                sectionEnd = 2u,
                weekStart = 1u,
                weekEnd = 16u,
                startTime = null,
                endTime = null,
                timeMode = "sections",
                note = null,
                seat = null,
                source = CourseSource.IMPORTED,
            ),
        )
        viewModel.startMobileAuth()
        awaitUntil { viewModel.uiState.value.syncState is SyncState.MobileAuth }

        viewModel.submitMobileLogin("13800138000", "123456")
        awaitUntil { viewModel.uiState.value.syncState is SyncState.Success }

        val success = viewModel.uiState.value.syncState as SyncState.Success
        assertEquals("短信认证并同步成功，共 1 门课程", success.message)
        assertTrue(success.closeSheet)
        assertEquals(1, db.campusDao().getAllCourses().size)
        assertEquals("20230001", db.campusDao().getProfile()?.studentId)

        // Vault revision updates reflect immediately in ScheduleViewModel
        vault.saveSecret(StrongBoxVault.SLOT_CAS_USER, "20230001".toByteArray(Charsets.UTF_8))
        vault.saveSecret(StrongBoxVault.SLOT_CAS_PASS, "validpass".toByteArray(Charsets.UTF_8))
        awaitUntil { viewModel.uiState.value.hasCasCredentials }
        assertTrue(viewModel.uiState.value.hasCasCredentials)
    }

    private fun awaitUntil(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            testDispatcher.scheduler.advanceUntilIdle()
            if (predicate()) return
            Thread.sleep(10L)
        }
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue("Timed out after ${timeoutMs}ms waiting for condition", predicate())
    }

    private class FakeHardwareKeyProvider : HardwareKeyProvider {
        private val keys = mutableMapOf<String, SecretKey>()

        override fun hasKey(alias: String): Boolean = keys.containsKey(alias)

        override fun getOrCreateTier1Key(alias: String, forceTee: Boolean): Pair<SecretKey, KeyBackend> {
            keys[alias]?.let { return it to KeyBackend.TEE }
            return generate(alias)
        }

        override fun createTier2BioKey(alias: String): Pair<SecretKey, KeyBackend> = generate(alias)

        override fun getExistingKey(alias: String): SecretKey? = keys[alias]

        override fun deleteKey(alias: String) {
            keys.remove(alias)
        }

        override fun createEncryptCipher(alias: String, isTier2: Boolean): Cipher =
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.ENCRYPT_MODE, keys.getValue(alias))
            }

        override fun createDecryptCipher(alias: String, iv: ByteArray, isTier2: Boolean): Cipher =
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, keys.getValue(alias), GCMParameterSpec(128, iv))
            }

        private fun generate(alias: String): Pair<SecretKey, KeyBackend> {
            try {
                throw StrongBoxUnavailableException("test")
            } catch (_: StrongBoxUnavailableException) {
                val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
                keys[alias] = key
                return key to KeyBackend.TEE
            }
        }
    }

    private class FakeCampusBridge : CampusProtocolBridge {
        var bindError: Throwable? = null
        var scheduleError: Throwable? = null
        var nextScheduleCourses: List<CourseItem> = emptyList()
        var nextLabCaptcha: LabCaptcha = LabCaptcha("k", "data:image/png;base64,")
        var nextProfile: StudentProfile = StudentProfile(
            studentId = "20230001",
            name = "测试",
            cardId = "10001",
            college = "计算机学院",
            eduLevel = "本科",
            academicSystem = uniffi.iwut_core.AcademicSystem.BACHELOR,
        )
        var bindProfileCallCount: Int = 0
        var fetchMasterScheduleCalled: Boolean = false

        override suspend fun bindProfile(username: ByteArray, password: ByteArray): StudentProfile {
            bindProfileCallCount += 1
            bindError?.let { throw it }
            return nextProfile
        }

        override suspend fun clearSession() = Unit

        override suspend fun fetchBachelorSchedule(
            username: ByteArray,
            password: ByteArray,
            expectedStudentId: String?,
        ): TermSchedule {
            scheduleError?.let { throw it }
            return TermSchedule(expectedStudentId ?: "20230001", "2025-2026-2", "2026-03-02", nextScheduleCourses)
        }

        override suspend fun fetchMasterSchedule(
            username: ByteArray,
            password: ByteArray,
            expectedStudentId: String?,
        ): TermSchedule {
            fetchMasterScheduleCalled = true
            scheduleError?.let { throw it }
            return TermSchedule(expectedStudentId ?: "20249999", "2025-2026-2", "2026-03-02", nextScheduleCourses)
        }

        override suspend fun fetchBachelorGrades(
            username: ByteArray,
            password: ByteArray,
            expectedStudentId: String?,
        ): List<GradeItem> = emptyList()

        override suspend fun fetchBachelorExams(
            username: ByteArray,
            password: ByteArray,
            termCode: String,
        ): List<ExamItem> = emptyList()

        override suspend fun fetchMasterExams(
            username: ByteArray,
            password: ByteArray,
            expectedStudentId: String?,
        ): List<ExamItem> = emptyList()

        override suspend fun fetchLabCaptcha(): LabCaptcha = nextLabCaptcha

        override suspend fun fetchLabCourses(
            username: ByteArray,
            password: ByteArray,
            captchaKey: String,
            captchaCode: String,
            termStartDate: String,
        ): List<CourseItem> = emptyList()

        override suspend fun submitCasSmsCode(code: String, allowRoot404: Boolean) = Unit

        override suspend fun fetchMobileCaptcha(): ByteArray = ByteArray(0)

        override suspend fun sendMobileSms(mobile: String, captcha: String) = Unit

        override suspend fun loginMobile(
            mobile: String,
            code: String,
            serviceUrl: String,
            account: String?,
        ) = Unit

        override suspend fun setStrictPinning(enabled: Boolean) = Unit

        override fun dedupeCourses(courses: List<CourseItem>): List<CourseItem> = courses

        override fun diffCourseChanges(
            previous: List<CourseItem>,
            current: List<CourseItem>,
            termStart: String,
            nowMs: Long,
        ): List<CourseChangeNotice> = emptyList()

        override fun computeGradeSummary(grades: List<GradeItem>): GradeSummary =
            error("unused")
    }
}
