package dev.iwut.fortress.testutil

import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.StrongBoxUnavailableException
import dev.iwut.fortress.data.CampusProtocolBridge
import dev.iwut.fortress.security.HardwareKeyProvider
import dev.iwut.fortress.security.KeyBackend
import dev.iwut.fortress.security.VaultBiometricInvalidatedException
import dev.iwut.fortress.security.VaultKeyMissingException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestDispatcher
import org.junit.Assert.assertTrue
import uniffi.iwut_core.AcademicSystem
import uniffi.iwut_core.CourseChangeNotice
import uniffi.iwut_core.CourseItem
import uniffi.iwut_core.ExamItem
import uniffi.iwut_core.GradeItem
import uniffi.iwut_core.GradeSummary
import uniffi.iwut_core.LabCaptcha
import uniffi.iwut_core.StudentProfile
import uniffi.iwut_core.TermSchedule
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

@OptIn(ExperimentalCoroutinesApi::class)
internal fun awaitCondition(
    dispatcher: TestDispatcher,
    timeoutMs: Long = 5_000L,
    predicate: () -> Boolean,
) {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline) {
        dispatcher.scheduler.advanceUntilIdle()
        if (predicate()) return
        Thread.sleep(10L)
    }
    dispatcher.scheduler.advanceUntilIdle()
    assertTrue("Timed out after ${timeoutMs}ms waiting for condition", predicate())
}

internal class FakeHardwareKeyProvider(
    private val simulateStrongBoxUnavailable: Boolean = true,
) : HardwareKeyProvider {
    private val keys = mutableMapOf<String, SecretKey>()
    private val invalidated = mutableSetOf<String>()

    var strongBoxFallbackTriggered: Boolean = false
    var transientDecryptFailuresRemaining: Int = 0
    var lastForceTee: Boolean = false

    override fun hasKey(alias: String): Boolean = keys.containsKey(alias)

    override fun getOrCreateTier1Key(alias: String, forceTee: Boolean): Pair<SecretKey, KeyBackend> {
        lastForceTee = forceTee
        keys[alias]?.let {
            return it to if (strongBoxFallbackTriggered || forceTee) KeyBackend.TEE else KeyBackend.STRONGBOX
        }
        return generate(alias, forceTee)
    }

    override fun createTier2BioKey(alias: String, forceTee: Boolean): Pair<SecretKey, KeyBackend> {
        lastForceTee = forceTee
        invalidated.remove(alias)
        return generate(alias, forceTee)
    }

    override fun getExistingKey(alias: String): SecretKey? = keys[alias]

    override fun deleteKey(alias: String) {
        keys.remove(alias)
        invalidated.remove(alias)
    }

    override fun createEncryptCipher(alias: String, isTier2: Boolean, forceTee: Boolean): Cipher {
        lastForceTee = forceTee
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
        if (!isTier2 && transientDecryptFailuresRemaining > 0) {
            transientDecryptFailuresRemaining -= 1
            throw StrongBoxUnavailableException("Simulated StrongBox busy")
        }
        val key = keys[alias] ?: if (isTier2) {
            throw VaultBiometricInvalidatedException()
        } else {
            throw VaultKeyMissingException(alias)
        }
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        }
    }

    fun invalidateKey(alias: String) {
        invalidated.add(alias)
    }

    private fun generate(alias: String, forceTee: Boolean): Pair<SecretKey, KeyBackend> {
        val backend = when {
            forceTee -> KeyBackend.TEE
            simulateStrongBoxUnavailable -> {
                try {
                    throw StrongBoxUnavailableException("No StrongBox in JVM test")
                } catch (_: StrongBoxUnavailableException) {
                    strongBoxFallbackTriggered = true
                    KeyBackend.TEE
                }
            }
            else -> KeyBackend.STRONGBOX
        }
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        keys[alias] = key
        return key to backend
    }
}

internal class FakeCampusBridge : CampusProtocolBridge {
    var nextNotices: List<CourseChangeNotice> = emptyList()
    var diffError: Throwable? = null
    var bindError: Throwable? = null
    var scheduleError: Throwable? = null
    var nextScheduleCourses: List<CourseItem> = emptyList()
    var nextLabCaptcha: LabCaptcha = LabCaptcha("k", "data:image/png;base64,")
    var nextProfile: StudentProfile? = StudentProfile(
        studentId = "20230001",
        name = "测试",
        cardId = "10001",
        college = "计算机学院",
        eduLevel = "本科",
        academicSystem = AcademicSystem.BACHELOR,
    )
    var clearSessionCount: Int = 0
    val clearSessionCalled: Boolean get() = clearSessionCount > 0
    var bindProfileCallCount: Int = 0
    var fetchLabCoursesCount: Int = 0
    var fetchMasterScheduleCalled: Boolean = false
    val strictPinningCalls: MutableList<Boolean> = mutableListOf()

    override suspend fun bindProfile(username: ByteArray, password: ByteArray): StudentProfile {
        bindProfileCallCount += 1
        bindError?.let { throw it }
        return nextProfile ?: error("nextProfile not set")
    }

    override suspend fun clearSession() {
        clearSessionCount += 1
    }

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
    ): List<CourseItem> {
        fetchLabCoursesCount += 1
        return emptyList()
    }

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
    ): List<CourseChangeNotice> {
        diffError?.let { throw it }
        return nextNotices
    }

    override fun computeGradeSummary(grades: List<GradeItem>): GradeSummary = error("unused")
}
