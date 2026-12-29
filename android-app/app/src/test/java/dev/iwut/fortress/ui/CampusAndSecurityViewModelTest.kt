package dev.iwut.fortress.ui

import android.content.Context
import android.security.keystore.StrongBoxUnavailableException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.iwut.fortress.data.AppSettingsEntity
import dev.iwut.fortress.data.CampusProtocolBridge
import dev.iwut.fortress.data.CampusRepository
import dev.iwut.fortress.data.CourseEntity
import dev.iwut.fortress.data.CourseSource
import dev.iwut.fortress.data.EncryptedDatabase
import dev.iwut.fortress.data.GradeEntity
import dev.iwut.fortress.data.UserProfileEntity
import dev.iwut.fortress.security.HardwareKeyProvider
import dev.iwut.fortress.security.KeyBackend
import dev.iwut.fortress.security.LockState
import dev.iwut.fortress.security.PanicWipeManager
import dev.iwut.fortress.security.SessionLockManager
import dev.iwut.fortress.security.StrongBoxVault
import dev.iwut.fortress.ui.campus.CampusViewModel
import dev.iwut.fortress.ui.campus.OfficialPortals
import dev.iwut.fortress.ui.campus.parseDetailLines
import dev.iwut.fortress.ui.security.SecurityViewModel
import dev.iwut.fortress.ui.tools.ToolsViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import uniffi.iwut_core.AcademicSystem
import uniffi.iwut_core.CourseChangeNotice
import uniffi.iwut_core.CourseItem
import uniffi.iwut_core.ExamItem
import uniffi.iwut_core.GradeItem
import uniffi.iwut_core.GradeSummary
import uniffi.iwut_core.LabCaptcha
import uniffi.iwut_core.StudentProfile
import uniffi.iwut_core.TermSchedule
import java.io.File
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CampusAndSecurityViewModelTest {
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
    fun test_official_portals_allows_only_whut_edu_cn_and_blocks_third_party() {
        assertEquals(4, OfficialPortals.ALL.size)
        for (portal in OfficialPortals.ALL) {
            assertTrue(
                "Expected built-in portal to pass allowlist: ${portal.url}",
                OfficialPortals.isAllowedOfficialPortalUrl(portal.url),
            )
            assertFalse(
                "Built-in portal must never reference tokenteam.net: ${portal.url}",
                portal.url.contains("tokenteam.net", ignoreCase = true),
            )
        }

        val blockedUrls = listOf(
            "https://classroom-iwut.tokenteam.net",
            "https://whut.edu.cn.evil.com",
            "https://evilwhut.edu.cn",
            "https://.whut.edu.cn",
            "https://zhlgd.whut.edu.cn/tpass/login?service=https://evil.com/",
            "https://zhlgd.whut.edu.cn/tpass/login?service=https%3A%2F%2Fevil.com%2F",
            "https://zhlgd.whut.edu.cn/tpass/login?service=https://zw.whut.edu.cn&service=https://evil.com/",
            "javascript:alert(1)",
            "http://user:pass@i.whut.edu.cn",
            "https://i.whut.edu.cn\\@evil.com",
            "ftp://i.whut.edu.cn/file",
            "",
        )
        for (bad in blockedUrls) {
            assertFalse(
                "Expected disallowed URL to be blocked: $bad",
                OfficialPortals.isAllowedOfficialPortalUrl(bad),
            )
        }
    }

    @Test
    fun test_campus_viewmodel_hides_grades_for_master_student_and_shows_for_bachelor() = runTest {
        val bridge = FakeCampusBridge()
        val sessionLock = SessionLockManager(vault = vault, scope = this)
        val repo = CampusRepository(
            db = db,
            vault = vault,
            sessionLock = sessionLock,
            bridge = bridge,
        )
        repo.ensureDefaults()

        val viewModel = CampusViewModel(
            repository = repo,
            onConnectWlan = {},
            onScheduleMutated = { _, _, _, _ -> },
        )
        awaitUntil { true }

        // Unbound profile shows Grades entry prompt cleanly.
        assertTrue(viewModel.uiState.value.showGradesEntry)

        // Master account hides Grades entry.
        db.campusDao().upsertProfile(
            UserProfileEntity(
                studentId = "20249001",
                name = "研究生测试",
                cardId = "90001",
                college = "计算机学院",
                eduLevel = "硕士",
                academicSystem = AcademicSystem.MASTER.name,
                termCode = "2025-2026-2",
                termStartDate = "2026-03-02",
                lastSyncedAt = 100L,
            ),
        )
        awaitUntil { viewModel.uiState.value.profile?.academicSystem == AcademicSystem.MASTER.name }
        assertFalse(viewModel.uiState.value.showGradesEntry)

        // Bachelor account shows Grades entry.
        db.campusDao().upsertProfile(
            UserProfileEntity(
                studentId = "20230001",
                name = "本科生测试",
                cardId = "10001",
                college = "计算机学院",
                eduLevel = "本科",
                academicSystem = AcademicSystem.BACHELOR.name,
                termCode = "2025-2026-2",
                termStartDate = "2026-03-02",
                lastSyncedAt = 200L,
            ),
        )
        awaitUntil { viewModel.uiState.value.profile?.academicSystem == AcademicSystem.BACHELOR.name }
        assertTrue(viewModel.uiState.value.showGradesEntry)

        // Unknown academic system still shows Grades entry (only MASTER hides it).
        db.campusDao().upsertProfile(
            UserProfileEntity(
                studentId = "20230002",
                name = "未知学历测试",
                cardId = "10002",
                college = "计算机学院",
                eduLevel = "",
                academicSystem = AcademicSystem.UNKNOWN.name,
                termCode = "2025-2026-2",
                termStartDate = "2026-03-02",
                lastSyncedAt = 300L,
            ),
        )
        awaitUntil { viewModel.uiState.value.profile?.academicSystem == AcademicSystem.UNKNOWN.name }
        assertTrue(viewModel.uiState.value.showGradesEntry)
    }

    @Test
    fun test_security_viewmodel_panic_wipe_resets_all_ui_state() = runTest {
        val bridge = FakeCampusBridge()
        val sessionLock = SessionLockManager(vault = vault, scope = this)
        val repo = CampusRepository(
            db = db,
            vault = vault,
            sessionLock = sessionLock,
            bridge = bridge,
        )
        repo.ensureDefaults()

        // Seed profile, course, grade, customized settings, wallpaper, and all 3 credential pairs.
        db.campusDao().upsertProfile(
            UserProfileEntity(
                studentId = "20230001",
                name = "张三",
                cardId = "12345",
                college = "计算机学院",
                eduLevel = "本科",
                academicSystem = AcademicSystem.BACHELOR.name,
                termCode = "2025-2026-2",
                termStartDate = "2026-03-02",
                lastSyncedAt = 999L,
            ),
        )
        db.campusDao().insertCourses(
            listOf(
                CourseEntity(
                    name = "高等数学",
                    room = "鉴主101",
                    teacher = "李老师",
                    dayOfWeek = 1,
                    sectionStart = 1,
                    sectionEnd = 2,
                    weekStart = 1,
                    weekEnd = 16,
                    source = CourseSource.IMPORTED,
                ),
            ),
        )
        db.campusDao().insertGrades(
            listOf(
                GradeEntity(
                    id = "g1",
                    term = "2025-2026-1",
                    courseName = "高等数学",
                    courseCode = "MATH101",
                    courseNature = "必修",
                    totalScore = "92",
                    credits = "5.0",
                    gradePoint = 4.2,
                    retakeLabel = "",
                ),
            ),
        )
        db.campusDao().upsertSettings(
            AppSettingsEntity(
                flagSecureEnabled = false,
                widgetPrivacyMask = true,
                strictTlsPinning = false,
                wallpaperUri = "file:///tmp/bg.img",
            ),
        )
        val wallpaperDir = File(context.filesDir, PanicWipeManager.WALLPAPERS_DIR).apply { mkdirs() }
        val wallpaperFile = File(wallpaperDir, "bg.img").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val sharedQrDir = File(context.cacheDir, PanicWipeManager.SHARED_QR_DIR).apply { mkdirs() }
        val sharedQrFile = File(sharedQrDir, "course_share.png").apply { writeBytes(byteArrayOf(4, 5, 6)) }

        vault.saveSecret(StrongBoxVault.SLOT_CAS_USER, "20230001".toByteArray(Charsets.UTF_8))
        vault.saveSecret(StrongBoxVault.SLOT_CAS_PASS, "cas-pass".toByteArray(Charsets.UTF_8))
        vault.saveSecret(StrongBoxVault.SLOT_LAB_USER, "lab-user".toByteArray(Charsets.UTF_8))
        vault.saveSecret(StrongBoxVault.SLOT_LAB_PASS, "lab-pass".toByteArray(Charsets.UTF_8))
        vault.saveSecret(StrongBoxVault.SLOT_WLAN_USER, "wlan-user".toByteArray(Charsets.UTF_8))
        vault.saveSecret(StrongBoxVault.SLOT_WLAN_PASS, "wlan-pass".toByteArray(Charsets.UTF_8))

        var integrationsCancelled = false
        var widgetsReset = false
        var wipeCallbackCalled = false
        val panicWipeManager = PanicWipeManager(
            context = context,
            vault = vault,
            sessionLock = sessionLock,
            clearRustSession = { bridge.clearSession() },
            defaultCancelSystemIntegrations = { integrationsCancelled = true },
            defaultResetWidgetsAfterWipe = { widgetsReset = true },
        )

        val viewModel = SecurityViewModel(
            repository = repo,
            vault = vault,
            sessionLock = sessionLock,
            panicWipeManager = panicWipeManager,
            onRefreshWidgets = {},
            onWipeCompleted = { wipeCallbackCalled = true },
        )
        awaitUntil { viewModel.uiState.value.profile != null }
        assertTrue(viewModel.uiState.value.hasCasCredentials)
        assertTrue(viewModel.uiState.value.hasLabCredentials)
        assertTrue(viewModel.uiState.value.hasWlanCredentials)
        assertFalse(viewModel.uiState.value.settings.flagSecureEnabled)

        viewModel.executePanicWipe()
        awaitUntil { viewModel.uiState.value.wipeCompleted }

        assertTrue(integrationsCancelled)
        assertTrue(widgetsReset)
        assertTrue(wipeCallbackCalled)
        assertTrue(bridge.clearSessionCalled)
        assertFalse(wallpaperFile.exists())
        assertFalse(sharedQrFile.exists())
        assertFalse(sharedQrDir.exists())
        assertFalse(vault.hasSecret(StrongBoxVault.SLOT_CAS_USER))
        assertFalse(vault.hasSecret(StrongBoxVault.SLOT_CAS_PASS))
        assertFalse(vault.hasSecret(StrongBoxVault.SLOT_LAB_USER))
        assertFalse(vault.hasSecret(StrongBoxVault.SLOT_LAB_PASS))
        assertFalse(vault.hasSecret(StrongBoxVault.SLOT_WLAN_USER))
        assertFalse(vault.hasSecret(StrongBoxVault.SLOT_WLAN_PASS))
        assertEquals(LockState.Unlocked, sessionLock.lockState.value)

        val stateAfter = viewModel.uiState.value
        assertNull(stateAfter.profile)
        assertEquals(AppSettingsEntity(), stateAfter.settings)
        assertFalse(stateAfter.hasCasCredentials)
        assertFalse(stateAfter.hasLabCredentials)
        assertFalse(stateAfter.hasWlanCredentials)
        assertFalse(stateAfter.biometricLockEnabled)
    }

    @Test
    fun test_security_viewmodel_strict_tls_pinning_propagates_to_bridge() = runTest {
        val bridge = FakeCampusBridge()
        val sessionLock = SessionLockManager(vault = vault, scope = this)
        val repo = CampusRepository(
            db = db,
            vault = vault,
            sessionLock = sessionLock,
            bridge = bridge,
        )
        repo.ensureDefaults()
        val panicWipeManager = PanicWipeManager(
            context = context,
            vault = vault,
            sessionLock = sessionLock,
        )
        val viewModel = SecurityViewModel(
            repository = repo,
            vault = vault,
            sessionLock = sessionLock,
            panicWipeManager = panicWipeManager,
        )
        awaitUntil { viewModel.uiState.value.settings.strictTlsPinning }

        viewModel.setStrictTlsPinning(false)
        awaitUntil { !viewModel.uiState.value.settings.strictTlsPinning }

        assertEquals(listOf(false), bridge.strictPinningCalls)
        assertFalse(db.campusDao().getSettings()!!.strictTlsPinning)

        // Unrelated setting changes with unchanged strictTlsPinning must NOT call setStrictPinning
        viewModel.setFlagSecureEnabled(false)
        awaitUntil { !viewModel.uiState.value.settings.flagSecureEnabled }
        assertEquals(listOf(false), bridge.strictPinningCalls)
    }

    @Test
    fun test_security_viewmodel_failed_panic_wipe_keeps_observers_active() = runTest {
        val bridge = FakeCampusBridge()
        val sessionLock = SessionLockManager(vault = vault, scope = this)
        val repo = CampusRepository(
            db = db,
            vault = vault,
            sessionLock = sessionLock,
            bridge = bridge,
        )
        repo.ensureDefaults()
        val panicWipeManager = PanicWipeManager(
            context = context,
            vault = vault,
            sessionLock = sessionLock,
        )
        val viewModel = SecurityViewModel(
            repository = repo,
            vault = vault,
            sessionLock = sessionLock,
            panicWipeManager = panicWipeManager,
            executeWipe = { error("simulated wipe failure") },
        )
        awaitUntil { viewModel.uiState.value.settings.flagSecureEnabled }

        viewModel.executePanicWipe()
        awaitUntil { !viewModel.uiState.value.isWiping && viewModel.uiState.value.errorMessage != null }
        assertFalse(viewModel.uiState.value.wipeCompleted)

        // Subsequent DB profile & settings updates must still flow into SecurityViewModel.
        db.campusDao().upsertProfile(
            UserProfileEntity(
                studentId = "20239999",
                name = "仍可观察",
                cardId = "54321",
                college = "计算机学院",
                eduLevel = "本科",
                academicSystem = AcademicSystem.BACHELOR.name,
                termCode = "2025-2026-2",
                termStartDate = "2026-03-02",
                lastSyncedAt = 123L,
            ),
        )
        db.campusDao().upsertSettings(
            AppSettingsEntity(flagSecureEnabled = false),
        )
        awaitUntil {
            viewModel.uiState.value.profile?.studentId == "20239999" &&
                !viewModel.uiState.value.settings.flagSecureEnabled
        }
    }

    @Test
    fun test_tools_viewmodel_unrelated_settings_update_preserves_calendar_selection() = runTest {
        val bridge = FakeCampusBridge()
        val sessionLock = SessionLockManager(vault = vault, scope = this)
        val repo = CampusRepository(
            db = db,
            vault = vault,
            sessionLock = sessionLock,
            bridge = bridge,
        )
        repo.ensureDefaults()

        val viewModel = ToolsViewModel(
            appContext = context,
            repository = repo,
        )
        // Wait for initial Room collectors to emit (palettes + settings).
        awaitUntil { viewModel.uiState.value.palettes.isNotEmpty() }

        // User checks an additional calendar without saving yet.
        viewModel.toggleCalendarSelection(42L)
        assertEquals(setOf(-1L, 42L), viewModel.uiState.value.selectedCalendarIds)

        // An unrelated settings update emits the same syncedCalendarIdsJson ("[]").
        viewModel.setShowMiddaySections(true)
        awaitUntil { viewModel.uiState.value.settings.showMiddaySections }

        assertEquals(setOf(-1L, 42L), viewModel.uiState.value.selectedCalendarIds)

        // Changing syncedCalendarIdsJson still updates selectedCalendarIds.
        db.campusDao().upsertSettings(
            db.campusDao().getSettings()!!.copy(syncedCalendarIdsJson = "[99]"),
        )
        awaitUntil { viewModel.uiState.value.selectedCalendarIds == setOf(99L) }
    }

    @Test
    fun test_panic_wipe_resets_locked_biometric_state_and_rethrows_cancellation() = runTest {
        val sessionKek = vault.enableBiometricLock()
        val sessionLock = SessionLockManager(vault = vault, scope = this)
        sessionLock.unlock(sessionKek)
        assertTrue(vault.isBiometricLockEnabled())

        val sharedQrDir = File(context.cacheDir, PanicWipeManager.SHARED_QR_DIR).apply { mkdirs() }
        val qrFile = File(sharedQrDir, "course_share.png").apply { writeBytes(byteArrayOf(9, 9)) }
        val calPrefs = context.getSharedPreferences("iwut_fortress_calendar_sync", Context.MODE_PRIVATE)
        check(calPrefs.edit().putString("local_calendar_ids", "[7]").commit())

        val manager = PanicWipeManager(
            context = context,
            vault = vault,
            sessionLock = sessionLock,
        )
        manager.executeFullWipe()

        assertFalse(qrFile.exists())
        assertTrue(calPrefs.all.isEmpty())
        assertFalse(vault.isBiometricLockEnabled())
        assertEquals(LockState.Unlocked, sessionLock.lockState.value)

        var threwCancellation = false
        val cancellingManager = PanicWipeManager(
            context = context,
            vault = vault,
            sessionLock = sessionLock,
            clearRustSession = { throw CancellationException("cancelled") },
        )
        try {
            cancellingManager.executeFullWipe()
        } catch (_: CancellationException) {
            threwCancellation = true
        }
        assertTrue("CancellationException must propagate from PanicWipeManager", threwCancellation)
    }

    @Test
    fun test_parse_detail_lines_parses_rust_json_array_schema() {
        val rustDetailJson = """
            [
              {
                "previous": {
                  "day": 2,
                  "sectionStart": 1,
                  "sectionEnd": 2,
                  "room": "南湖博学北楼201",
                  "teacher": "张老师"
                },
                "current": {
                  "day": 2,
                  "sectionStart": 1,
                  "sectionEnd": 2,
                  "room": "鉴湖主楼305",
                  "teacher": "张老师"
                },
                "previousWeeks": [3, 4, 5],
                "currentWeeks": [3, 4, 5]
              },
              {
                "previous": {
                  "day": 4,
                  "sectionStart": 8,
                  "sectionEnd": 9,
                  "startTime": "14:00",
                  "endTime": "15:35",
                  "room": "西教201",
                  "teacher": "王老师"
                },
                "current": null,
                "previousWeeks": [1, 3, 4, 6],
                "currentWeeks": []
              },
              {
                "previous": null,
                "current": {
                  "day": 5,
                  "sectionStart": 3,
                  "sectionEnd": 3,
                  "room": "",
                  "teacher": ""
                },
                "previousWeeks": [],
                "currentWeeks": [8]
              }
            ]
        """.trimIndent()

        val lines = parseDetailLines(rustDetailJson)
        assertEquals(4, lines.size)
        assertEquals("• 原：第3-5周 周二 第1-2节 南湖博学北楼201（张老师）", lines[0])
        assertEquals("• 新：第3-5周 周二 第1-2节 鉴湖主楼305（张老师）", lines[1])
        assertEquals("• 取消：第1、3-4、6周 周四 14:00-15:35 西教201（王老师）", lines[2])
        assertEquals("• 新增：第8周 周五 第3节 教室待定", lines[3])

        assertTrue(parseDetailLines("").isEmpty())
        assertTrue(parseDetailLines("[]").isEmpty())
        assertTrue(parseDetailLines("{not-an-array}").isEmpty())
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
        var clearSessionCalled: Boolean = false
        val strictPinningCalls: MutableList<Boolean> = mutableListOf()

        override suspend fun bindProfile(username: ByteArray, password: ByteArray): StudentProfile =
            error("unused")

        override suspend fun clearSession() {
            clearSessionCalled = true
        }

        override suspend fun fetchBachelorSchedule(
            username: ByteArray,
            password: ByteArray,
            expectedStudentId: String?,
        ): TermSchedule = error("unused")

        override suspend fun fetchMasterSchedule(
            username: ByteArray,
            password: ByteArray,
            expectedStudentId: String?,
        ): TermSchedule = error("unused")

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

        override suspend fun fetchLabCaptcha(): LabCaptcha = error("unused")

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

        override suspend fun setStrictPinning(enabled: Boolean) {
            strictPinningCalls += enabled
        }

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
