package dev.iwut.fortress.security

import android.content.Context
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.StrongBoxUnavailableException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.iwut.fortress.data.AcademicNotificationEntity
import dev.iwut.fortress.data.BuiltinPalettes
import dev.iwut.fortress.data.CampusProtocolBridge
import dev.iwut.fortress.data.CampusRepository
import dev.iwut.fortress.data.CourseEntity
import dev.iwut.fortress.data.CourseSource
import dev.iwut.fortress.data.EncryptedDatabase
import dev.iwut.fortress.data.UserProfileEntity
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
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
import uniffi.iwut_core.LabCaptcha
import uniffi.iwut_core.StudentProfile
import uniffi.iwut_core.TermSchedule
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SecurityAndDatabaseTest {
    private lateinit var context: Context
    private lateinit var keyProvider: FakeHardwareKeyProvider
    private lateinit var vault: StrongBoxVault
    private var inMemoryDb: EncryptedDatabase? = null

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences(StrongBoxVault.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        keyProvider = FakeHardwareKeyProvider(simulateStrongBoxUnavailable = true)
        vault = StrongBoxVault(context, keyProvider)
    }

    @After
    fun tearDown() {
        inMemoryDb?.close()
        inMemoryDb = null
        EncryptedDatabase.closeAndResetInstance()
    }

    @Test
    fun test_sqlcipher_raw_key_format_is_64_hex_and_not_zeroed_before_open() {
        val rawKey = vault.getOrCreateSqlCipherRawKey()
        assertEquals("SQLCipher raw key literal must be 67 ASCII bytes", 67, rawKey.size)

        val keyLiteral = String(rawKey, Charsets.US_ASCII)
        assertTrue(
            "Expected x'<64 lowercase hex>', got '$keyLiteral'",
            Regex("^x'[0-9a-f]{64}'$").matches(keyLiteral),
        )
        assertEquals(KeyBackend.TEE, vault.keyBackend())
        assertFalse(vault.isStrongBoxActive())
        assertTrue(keyProvider.strongBoxFallbackTriggered)

        // Fresh vault instance must read the exact same key persisted synchronously via .commit()
        val secondVault = StrongBoxVault(context, keyProvider)
        val reloaded = secondVault.getOrCreateSqlCipherRawKey()
        assertArrayEquals(rawKey, reloaded)

        // buildRawPassphrase must hand non-zero bytes to SupportOpenHelperFactory (no premature zeroing)
        val passphraseForOpen = EncryptedDatabase.buildRawPassphrase(vault)
        assertArrayEquals(rawKey, passphraseForOpen)
        assertTrue(passphraseForOpen.any { it != 0.toByte() })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun test_session_lock_manager_wipes_kek_after_60s_background() = runTest {
        var clearedCount = 0
        val lockManager = SessionLockManager(
            vault = vault,
            scope = this,
            onSessionCleared = { clearedCount += 1 },
            timeoutMs = 60_000L,
        )

        val kek = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val originalCopy = kek.copyOf()
        lockManager.unlock(kek)
        assertEquals(LockState.Unlocked, lockManager.lockState.value)

        // Move to background for 59 seconds: still unlocked, KEK intact
        lockManager.onBackground()
        advanceTimeBy(59_000L)
        runCurrent()
        assertEquals(LockState.Unlocked, lockManager.lockState.value)
        assertArrayEquals(originalCopy, kek)
        assertEquals(0, clearedCount)

        // Cross the 60-second threshold: transitions to Locked, KEK wiped to 0x00, session cleared
        advanceTimeBy(1_000L)
        runCurrent()
        assertEquals(LockState.Locked, lockManager.lockState.value)
        assertTrue("Session KEK must be overwritten with zeroes", kek.all { it == 0.toByte() })
        assertEquals(1, clearedCount)

        // Returning to foreground before 60s must cancel the lock timer
        val kek2 = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val originalCopy2 = kek2.copyOf()
        lockManager.unlock(kek2)
        lockManager.onBackground()
        advanceTimeBy(30_000L)
        runCurrent()
        lockManager.onForeground()
        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(LockState.Unlocked, lockManager.lockState.value)
        assertArrayEquals(originalCopy2, kek2)
        assertEquals(1, clearedCount)
    }

    @Test
    fun test_biometric_invalidation_resets_tier2_without_wiping_tier1_db_key() {
        val dbKeyBefore = vault.getOrCreateSqlCipherRawKey()
        vault.saveSecret(StrongBoxVault.SLOT_WLAN_USER, "wlan_user".toByteArray(Charsets.UTF_8))
        vault.saveSecret(StrongBoxVault.SLOT_WLAN_PASS, "wlan_pass".toByteArray(Charsets.UTF_8))
        vault.saveSecret(StrongBoxVault.SLOT_CAS_USER, "20230001".toByteArray(Charsets.UTF_8))
        vault.saveSecret(StrongBoxVault.SLOT_CAS_PASS, "cas_secret".toByteArray(Charsets.UTF_8))
        vault.saveSecret(StrongBoxVault.SLOT_LAB_USER, "lab_user".toByteArray(Charsets.UTF_8))
        vault.saveSecret(StrongBoxVault.SLOT_LAB_PASS, "lab_secret".toByteArray(Charsets.UTF_8))

        val sessionKek = vault.enableBiometricLock()
        assertTrue(vault.isBiometricLockEnabled())
        assertTrue(vault.hasSecret(StrongBoxVault.SLOT_WRAPPED_SESSION_KEK))

        // While biometric lock is ON, reading CAS/Lab without Session KEK must fail
        try {
            vault.loadSecret(StrongBoxVault.SLOT_CAS_PASS, sessionKek = null)
            fail("Expected VaultAuthRequiredException without Session KEK")
        } catch (_: VaultAuthRequiredException) {
            // Expected
        }
        assertArrayEquals(
            "cas_secret".toByteArray(Charsets.UTF_8),
            vault.loadSecret(StrongBoxVault.SLOT_CAS_PASS, sessionKek = sessionKek),
        )
        assertArrayEquals(
            "lab_secret".toByteArray(Charsets.UTF_8),
            vault.loadSecret(StrongBoxVault.SLOT_LAB_PASS, sessionKek = sessionKek),
        )

        // Simulate new fingerprint enrollment invalidating Tier-2 bio_key
        keyProvider.invalidateKey(StrongBoxVault.BIO_KEY_ALIAS)
        try {
            vault.unlockSessionKek()
            fail("Expected VaultBiometricInvalidatedException after bio_key invalidation")
        } catch (_: VaultBiometricInvalidatedException) {
            // Expected
        }

        // Non-destructive reset clears Tier-2 slots only, keeping Tier-1 DB key and WLAN intact
        vault.resetInvalidatedTier2Lock()
        assertFalse(vault.isBiometricLockEnabled())
        assertFalse(vault.hasSecret(StrongBoxVault.SLOT_WRAPPED_SESSION_KEK))
        assertFalse(vault.hasSecret(StrongBoxVault.SLOT_CAS_USER))
        assertFalse(vault.hasSecret(StrongBoxVault.SLOT_CAS_PASS))
        assertFalse(vault.hasSecret(StrongBoxVault.SLOT_LAB_USER))
        assertFalse(vault.hasSecret(StrongBoxVault.SLOT_LAB_PASS))
        assertNull(vault.loadSecret(StrongBoxVault.SLOT_CAS_USER))

        assertArrayEquals(dbKeyBefore, vault.getOrCreateSqlCipherRawKey())
        assertArrayEquals(
            "wlan_user".toByteArray(Charsets.UTF_8),
            vault.loadSecret(StrongBoxVault.SLOT_WLAN_USER),
        )
        assertArrayEquals(
            "wlan_pass".toByteArray(Charsets.UTF_8),
            vault.loadSecret(StrongBoxVault.SLOT_WLAN_PASS),
        )
    }

    @Test
    fun test_repository_atomic_sync_rolls_back_on_error_and_preserves_manual_courses() = runTest {
        val db = Room.inMemoryDatabaseBuilder(context, EncryptedDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        inMemoryDb = db
        val dao = db.campusDao()

        val fakeBridge = FakeCampusBridge()
        val lockManager = SessionLockManager(vault = vault, scope = this)
        val repo = CampusRepository(
            db = db,
            vault = vault,
            sessionLock = lockManager,
            bridge = fakeBridge,
            clockMs = { 1_700_000_000_000L },
        )

        repo.ensureDefaults()
        assertEquals(10, dao.getAllPalettes().size)
        assertEquals(BuiltinPalettes.DEFAULT_NAME, dao.getAllPalettes().first { it.isSelected }.name)

        dao.upsertProfile(
            UserProfileEntity(
                studentId = "20230001",
                name = "测试同学",
                cardId = "10001",
                college = "计算机学院",
                eduLevel = "本科",
                academicSystem = "BACHELOR",
                termCode = "2026-2027-1",
                termStartDate = "2026-09-07",
                lastSyncedAt = 100L,
            ),
        )
        dao.insertCourses(
            listOf(
                CourseEntity(
                    name = "高等数学",
                    room = "鉴主101",
                    teacher = "张老师",
                    dayOfWeek = 1,
                    sectionStart = 1,
                    sectionEnd = 2,
                    weekStart = 1,
                    weekEnd = 16,
                    timeMode = "sections",
                    source = CourseSource.IMPORTED,
                ),
                CourseEntity(
                    name = "手动研讨课",
                    room = "图书馆302",
                    teacher = "自己",
                    dayOfWeek = 3,
                    sectionStart = 5,
                    sectionEnd = 6,
                    weekStart = 2,
                    weekEnd = 10,
                    timeMode = "sections",
                    source = CourseSource.MANUAL,
                ),
                CourseEntity(
                    name = "大学物理实验",
                    room = "理学院301",
                    teacher = "李老师",
                    dayOfWeek = 4,
                    sectionStart = 8,
                    sectionEnd = 10,
                    weekStart = 3,
                    weekEnd = 3,
                    timeMode = "sections",
                    source = CourseSource.LAB,
                ),
            ),
        )

        val updatedSchedule = TermSchedule(
            studentId = "20230001",
            termCode = "2026-2027-1",
            termStartDate = "2026-09-07",
            courses = listOf(
                CourseItem(
                    name = "高等数学",
                    room = "博学北楼202",
                    teacher = "张老师",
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
            ),
        )

        val firstNotices = listOf(
            CourseChangeNotice(
                id = "notice-1",
                courseName = "高等数学",
                summary = "教室变更：鉴主101 → 博学北楼202",
                detailJson = "{}",
                createdAtMs = 1_700_000_000_000L,
            ),
        )
        fakeBridge.nextNotices = firstNotices

        val syncResult = repo.applyImportedSchedule(updatedSchedule)
        assertEquals(3, syncResult.courseCount)
        assertEquals(1, syncResult.changeNotices.size)

        val afterSuccess = dao.getAllCourses()
        assertEquals(3, afterSuccess.size)
        assertEquals("博学北楼202", afterSuccess.first { it.name == "高等数学" }.room)
        assertNotNull(afterSuccess.find { it.name == "手动研讨课" && it.source == CourseSource.MANUAL })
        assertNotNull(afterSuccess.find { it.name == "大学物理实验" && it.source == CourseSource.LAB })
        val notifications: List<AcademicNotificationEntity> = dao.getAllNotifications()
        assertEquals(1, notifications.size)
        assertEquals("notice-1", notifications.first().id)

        // Now force a mid-transaction exception after courses are replaced -> full rollback!
        fakeBridge.diffError = IllegalStateException("mid-sync boom")
        val brokenSchedule = updatedSchedule.copy(
            courses = listOf(
                updatedSchedule.courses.first().copy(room = "不应提交的教室999"),
            ),
        )
        try {
            repo.applyImportedSchedule(brokenSchedule)
            fail("Expected mid-sync IllegalStateException")
        } catch (e: IllegalStateException) {
            assertEquals("mid-sync boom", e.message)
        }

        val afterRollback = dao.getAllCourses()
        assertEquals(3, afterRollback.size)
        assertEquals("博学北楼202", afterRollback.first { it.name == "高等数学" }.room)
        assertNotNull(afterRollback.find { it.name == "手动研讨课" && it.source == CourseSource.MANUAL })
        assertEquals(1, dao.getAllNotifications().size)
    }

    @Test
    fun test_repository_cross_semester_sync_emits_zero_course_change_notices() = runTest {
        val db = Room.inMemoryDatabaseBuilder(context, EncryptedDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        inMemoryDb = db
        val dao = db.campusDao()

        val fakeBridge = FakeCampusBridge().apply {
            nextNotices = listOf(
                CourseChangeNotice(
                    id = "should-not-emit",
                    courseName = "高等数学",
                    summary = "不应触发的跨学期异动",
                    detailJson = "[]",
                    createdAtMs = 1_700_000_000_000L,
                ),
            )
        }
        val lockManager = SessionLockManager(vault = vault, scope = this)
        val repo = CampusRepository(
            db = db,
            vault = vault,
            sessionLock = lockManager,
            bridge = fakeBridge,
            clockMs = { 1_700_000_000_000L },
        )
        repo.ensureDefaults()

        dao.upsertProfile(
            UserProfileEntity(
                studentId = "20230001",
                name = "测试同学",
                cardId = "10001",
                college = "计算机学院",
                eduLevel = "本科",
                academicSystem = "BACHELOR",
                termCode = "2025-2026-2",
                termStartDate = "2026-03-02",
                lastSyncedAt = 100L,
            ),
        )
        dao.insertCourses(
            listOf(
                CourseEntity(
                    name = "高等数学",
                    room = "鉴主101",
                    teacher = "张老师",
                    dayOfWeek = 1,
                    sectionStart = 1,
                    sectionEnd = 2,
                    weekStart = 1,
                    weekEnd = 16,
                    timeMode = "sections",
                    source = CourseSource.IMPORTED,
                ),
            ),
        )

        val nextTermSchedule = TermSchedule(
            studentId = "20230001",
            termCode = "2026-2027-1",
            termStartDate = "2026-09-07",
            courses = listOf(
                CourseItem(
                    name = "数据结构",
                    room = "南湖301",
                    teacher = "李老师",
                    dayOfWeek = 2u,
                    sectionStart = 3u,
                    sectionEnd = 4u,
                    weekStart = 1u,
                    weekEnd = 16u,
                    startTime = null,
                    endTime = null,
                    timeMode = "sections",
                    note = null,
                    seat = null,
                    source = CourseSource.IMPORTED,
                ),
            ),
        )

        val result = repo.applyImportedSchedule(nextTermSchedule)
        assertEquals(1, result.courseCount)
        assertTrue("Cross-semester sync must emit 0 change notices", result.changeNotices.isEmpty())
        assertTrue(dao.getAllNotifications().isEmpty())
        assertEquals("2026-2027-1", dao.getProfile()?.termCode)
        assertEquals("2026-09-07", dao.getProfile()?.termStartDate)

        // Same termCode with blank termStartDate preserves existing termStartDate and emits 0 notices
        val blankStartSchedule = nextTermSchedule.copy(termStartDate = "")
        val blankStartResult = repo.applyImportedSchedule(blankStartSchedule)
        assertTrue(blankStartResult.changeNotices.isEmpty())
        assertTrue(dao.getAllNotifications().isEmpty())
        assertEquals("2026-09-07", dao.getProfile()?.termStartDate)

        // Same termCode with non-blank termStartDate resumes diffing
        val sameTermSchedule = nextTermSchedule.copy(termStartDate = "2026-09-07")
        val sameTermResult = repo.applyImportedSchedule(sameTermSchedule)
        assertEquals(1, sameTermResult.changeNotices.size)
        assertEquals(1, dao.getAllNotifications().size)

        // Cross-semester sync with blank termStartDate must NOT inherit prior semester's start date
        val futureBlankStartSchedule = nextTermSchedule.copy(
            termCode = "2026-2027-2",
            termStartDate = "",
        )
        val futureBlankResult = repo.applyImportedSchedule(futureBlankStartSchedule)
        assertTrue(futureBlankResult.changeNotices.isEmpty())
        assertEquals("2026-2027-2", dao.getProfile()?.termCode)
        assertEquals("", dao.getProfile()?.termStartDate)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun test_session_lock_manager_doze_elapsed_clock_wipes_on_foreground() = runTest {
        var fakeElapsedMs = 1_000L
        var clearedCount = 0
        val lockManager = SessionLockManager(
            vault = vault,
            scope = this,
            onSessionCleared = { clearedCount += 1 },
            timeoutMs = 60_000L,
            elapsedRealtimeMs = { fakeElapsedMs },
        )

        val kek = ByteArray(32).also { SecureRandom().nextBytes(it) }
        lockManager.unlock(kek)
        lockManager.onBackground()

        // Simulate Android Doze / suspend-to-RAM: elapsedRealtime advances >60s while coroutine delay does NOT fire
        fakeElapsedMs += 60_000L
        lockManager.onForeground()
        assertEquals(LockState.Locked, lockManager.lockState.value)
        assertTrue("Session KEK must be zeroed immediately on foreground after Doze", kek.all { it == 0.toByte() })

        runCurrent()
        assertEquals(1, clearedCount)

        // Foregrounding before 60s elapsed keeps session unlocked
        val kek2 = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val copy2 = kek2.copyOf()
        lockManager.unlock(kek2)
        lockManager.onBackground()
        fakeElapsedMs += 59_999L
        lockManager.onForeground()
        runCurrent()
        assertEquals(LockState.Unlocked, lockManager.lockState.value)
        assertArrayEquals(copy2, kek2)
        assertEquals(1, clearedCount)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun test_session_lock_manager_stale_timer_cannot_clobber_fresh_unlock() = runTest {
        var clearedCount = 0
        val lockManager = SessionLockManager(
            vault = vault,
            scope = this,
            onSessionCleared = { clearedCount += 1 },
            timeoutMs = 60_000L,
            elapsedRealtimeMs = { 10_000L },
        )

        val oldKek = ByteArray(32).also { SecureRandom().nextBytes(it) }
        lockManager.unlock(oldKek)
        lockManager.onBackground()
        val staleJob = lockManager.currentTimerJob()
        assertNotNull(staleJob)

        // User returns to foreground and unlocks with a fresh KEK while old timer races
        lockManager.onForeground()
        val freshKek = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val freshCopy = freshKek.copyOf()
        lockManager.unlock(freshKek)

        // Stale timer job executes after foreground + fresh unlock: must be ignored
        lockManager.tryLockFromTimer(staleJob!!)
        assertEquals(LockState.Unlocked, lockManager.lockState.value)
        assertArrayEquals(freshCopy, freshKek)
        assertEquals(0, clearedCount)

        // Even a stale job racing a *second* backgrounding timer must be ignored
        lockManager.onBackground()
        val currentJob = lockManager.currentTimerJob()
        assertNotNull(currentJob)
        lockManager.tryLockFromTimer(staleJob)
        assertEquals(LockState.Unlocked, lockManager.lockState.value)
        assertArrayEquals(freshCopy, freshKek)
        assertEquals(0, clearedCount)

        // Only the active job may lock and wipe the KEK
        lockManager.tryLockFromTimer(currentJob!!)
        assertEquals(LockState.Locked, lockManager.lockState.value)
        assertTrue(freshKek.all { it == 0.toByte() })
        assertEquals(1, clearedCount)
    }

    @Test
    fun test_vault_fails_closed_on_tier1_downgrade_and_cross_slot_swap() {
        vault.saveSecret(StrongBoxVault.SLOT_VISITOR_ID, "visitor-123".toByteArray(Charsets.UTF_8))
        vault.saveSecret(StrongBoxVault.SLOT_CAS_PASS, "cas-secret".toByteArray(Charsets.UTF_8))
        val sessionKek = vault.enableBiometricLock()

        val prefs = context.getSharedPreferences(StrongBoxVault.PREFS_NAME, Context.MODE_PRIVATE)
        val validTier2Raw = prefs.getString(StrongBoxVault.SLOT_CAS_PASS, null)!!
        val visitorRaw = prefs.getString(StrongBoxVault.SLOT_VISITOR_ID, null)!!

        // 1. Cross-slot ciphertext swap: copy Tier-1 visitor_id blob into Tier-2 cas_password
        check(prefs.edit().putString(StrongBoxVault.SLOT_CAS_PASS, visitorRaw).commit())
        try {
            vault.loadSecret(StrongBoxVault.SLOT_CAS_PASS, sessionKek = sessionKek)
            fail("Expected VaultDecryptionException on Tier-1 downgrade / cross-slot swap")
        } catch (_: VaultDecryptionException) {
            // Expected
        }

        // 2. Same Tier-1 ciphertext forged with tier=2 must fail AES-GCM AAD verification
        val forgedTier2 = JSONObject(visitorRaw).put("tier", 2).toString()
        check(prefs.edit().putString(StrongBoxVault.SLOT_CAS_PASS, forgedTier2).commit())
        try {
            vault.loadSecret(StrongBoxVault.SLOT_CAS_PASS, sessionKek = sessionKek)
            fail("Expected VaultDecryptionException on forged tier=2 AAD mismatch")
        } catch (_: VaultDecryptionException) {
            // Expected
        }

        // 3. Missing tier field must fail closed
        val missingTier = JSONObject(validTier2Raw).apply { remove("tier") }.toString()
        check(prefs.edit().putString(StrongBoxVault.SLOT_CAS_PASS, missingTier).commit())
        try {
            vault.loadSecret(StrongBoxVault.SLOT_CAS_PASS, sessionKek = sessionKek)
            fail("Expected VaultDecryptionException on missing tier field")
        } catch (_: VaultDecryptionException) {
            // Expected
        }

        // 4. Cross-slot swap between two Tier-2 slots must fail AES-GCM AAD verification
        vault.saveSecret(StrongBoxVault.SLOT_LAB_PASS, "lab-secret".toByteArray(Charsets.UTF_8), sessionKek)
        val labRaw = prefs.getString(StrongBoxVault.SLOT_LAB_PASS, null)!!
        check(prefs.edit().putString(StrongBoxVault.SLOT_CAS_PASS, labRaw).commit())
        try {
            vault.loadSecret(StrongBoxVault.SLOT_CAS_PASS, sessionKek = sessionKek)
            fail("Expected VaultDecryptionException on cross-slot Tier-2 ciphertext swap")
        } catch (_: VaultDecryptionException) {
            // Expected
        }

        // 5. Cross-slot swap between two Tier-1 slots must also fail AES-GCM AAD verification
        check(prefs.edit().putString(StrongBoxVault.SLOT_WLAN_PASS, visitorRaw).commit())
        try {
            vault.loadSecret(StrongBoxVault.SLOT_WLAN_PASS)
            fail("Expected VaultDecryptionException on cross-slot Tier-1 ciphertext swap")
        } catch (_: VaultDecryptionException) {
            // Expected
        }

        // 6. Legitimate Tier-2 payload still decrypts cleanly with matching AAD & Session KEK
        check(prefs.edit().putString(StrongBoxVault.SLOT_CAS_PASS, validTier2Raw).commit())
        assertArrayEquals(
            "cas-secret".toByteArray(Charsets.UTF_8),
            vault.loadSecret(StrongBoxVault.SLOT_CAS_PASS, sessionKek = sessionKek),
        )
    }

    private class FakeHardwareKeyProvider(
        private val simulateStrongBoxUnavailable: Boolean = false,
    ) : HardwareKeyProvider {
        private val keys = mutableMapOf<String, SecretKey>()
        private val invalidated = mutableSetOf<String>()
        var strongBoxFallbackTriggered: Boolean = false

        override fun hasKey(alias: String): Boolean = keys.containsKey(alias)

        override fun getOrCreateTier1Key(alias: String): Pair<SecretKey, KeyBackend> {
            keys[alias]?.let { return it to if (strongBoxFallbackTriggered) KeyBackend.TEE else KeyBackend.STRONGBOX }
            return generate(alias)
        }

        override fun createTier2BioKey(alias: String): Pair<SecretKey, KeyBackend> {
            invalidated.remove(alias)
            return generate(alias)
        }

        override fun getExistingKey(alias: String): SecretKey? = keys[alias]

        override fun deleteKey(alias: String) {
            keys.remove(alias)
            invalidated.remove(alias)
        }

        override fun createEncryptCipher(alias: String, isTier2: Boolean): Cipher {
            if (invalidated.contains(alias)) {
                throw KeyPermanentlyInvalidatedException("Biometric enrollment changed")
            }
            val key = keys[alias] ?: throw IllegalStateException("Key '$alias' not found")
            return Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.ENCRYPT_MODE, key)
            }
        }

        override fun createDecryptCipher(alias: String, iv: ByteArray, isTier2: Boolean): Cipher {
            if (invalidated.contains(alias)) {
                throw KeyPermanentlyInvalidatedException("Biometric enrollment changed")
            }
            val key = keys[alias] ?: throw IllegalStateException("Key '$alias' not found")
            return Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            }
        }

        fun invalidateKey(alias: String) {
            invalidated.add(alias)
        }

        private fun generate(alias: String): Pair<SecretKey, KeyBackend> {
            val backend = if (simulateStrongBoxUnavailable) {
                try {
                    throw StrongBoxUnavailableException("No StrongBox in JVM test")
                } catch (_: StrongBoxUnavailableException) {
                    strongBoxFallbackTriggered = true
                    KeyBackend.TEE
                }
            } else {
                KeyBackend.STRONGBOX
            }
            val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            keys[alias] = key
            return key to backend
        }
    }

    private class FakeCampusBridge : CampusProtocolBridge {
        var nextNotices: List<CourseChangeNotice> = emptyList()
        var diffError: Throwable? = null

        override suspend fun bindProfile(username: ByteArray, password: ByteArray): StudentProfile =
            error("unused")

        override suspend fun clearSession() = Unit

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
        ): List<GradeItem> = error("unused")

        override suspend fun fetchBachelorExams(
            username: ByteArray,
            password: ByteArray,
            termCode: String,
        ): List<ExamItem> = error("unused")

        override suspend fun fetchMasterExams(
            username: ByteArray,
            password: ByteArray,
            expectedStudentId: String?,
        ): List<ExamItem> = error("unused")

        override suspend fun fetchLabCaptcha(): LabCaptcha = error("unused")

        override suspend fun fetchLabCourses(
            username: ByteArray,
            password: ByteArray,
            captchaKey: String,
            captchaCode: String,
            termStartDate: String,
        ): List<CourseItem> = error("unused")

        override suspend fun submitCasSmsCode(code: String, allowRoot404: Boolean) = Unit

        override suspend fun fetchMobileCaptcha(): ByteArray = error("unused")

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
        ): List<CourseChangeNotice> {
            diffError?.let { throw it }
            return nextNotices
        }

        override fun computeGradeSummary(grades: List<GradeItem>): GradeSummary = error("unused")
    }
}
