package dev.iwut.fortress.security

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.UserNotAuthenticatedException
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.security.KeyStore
import java.security.KeyStoreException
import java.security.ProviderException
import java.security.SecureRandom
import java.util.Arrays
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

enum class KeyBackend {
    STRONGBOX,
    TEE,
}

enum class VaultFailureReason {
    TRANSIENT_HARDWARE,
    KEY_MISSING,
    INVALIDATED_OR_CORRUPT,
}

class VaultAuthRequiredException(cause: Throwable? = null) :
    SecurityException("Biometric authentication required", cause)

class VaultBiometricInvalidatedException(cause: Throwable? = null) :
    SecurityException("Biometric key permanently invalidated by enrollment change", cause)

class VaultKeyMissingException(alias: String, cause: Throwable? = null) :
    SecurityException("Hardware key '$alias' is missing", cause)

class VaultDecryptionException(
    message: String,
    cause: Throwable? = null,
    val reason: VaultFailureReason = VaultFailureReason.INVALIDATED_OR_CORRUPT,
) : SecurityException(message, cause)

internal interface HardwareKeyProvider {
    fun hasKey(alias: String): Boolean
    fun getOrCreateTier1Key(alias: String, forceTee: Boolean = false): Pair<SecretKey, KeyBackend>
    fun createTier2BioKey(alias: String, forceTee: Boolean = false): Pair<SecretKey, KeyBackend>
    fun getExistingKey(alias: String): SecretKey?
    fun deleteKey(alias: String)
    fun createEncryptCipher(alias: String, isTier2: Boolean, forceTee: Boolean = false): Cipher
    fun createDecryptCipher(alias: String, iv: ByteArray, isTier2: Boolean): Cipher
}

private class AndroidKeyStoreProvider(
    private val deviceHasStrongBox: Boolean,
) : HardwareKeyProvider {
    private fun keyStore(): KeyStore =
        KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    override fun hasKey(alias: String): Boolean = keyStore().containsAlias(alias)

    override fun getOrCreateTier1Key(alias: String, forceTee: Boolean): Pair<SecretKey, KeyBackend> {
        val ks = keyStore()
        (ks.getKey(alias, null) as? SecretKey)?.let { existing ->
            val inferred = if (deviceHasStrongBox && !forceTee) KeyBackend.STRONGBOX else KeyBackend.TEE
            return existing to inferred
        }
        return generateAesKey(alias, requireBioAuth = false, forceTee = forceTee)
    }

    override fun createTier2BioKey(alias: String, forceTee: Boolean): Pair<SecretKey, KeyBackend> {
        deleteKey(alias)
        return generateAesKey(alias, requireBioAuth = true, forceTee = forceTee)
    }

    override fun getExistingKey(alias: String): SecretKey? =
        keyStore().getKey(alias, null) as? SecretKey

    override fun deleteKey(alias: String) {
        val ks = keyStore()
        if (ks.containsAlias(alias)) {
            ks.deleteEntry(alias)
        }
    }

    override fun createEncryptCipher(alias: String, isTier2: Boolean, forceTee: Boolean): Cipher {
        val key = if (isTier2) {
            getExistingKey(alias) ?: createTier2BioKey(alias, forceTee = forceTee).first
        } else {
            getOrCreateTier1Key(alias, forceTee = forceTee).first
        }
        return Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.ENCRYPT_MODE, key)
        }
    }

    override fun createDecryptCipher(alias: String, iv: ByteArray, isTier2: Boolean): Cipher {
        // Never silently regenerate a missing key during decrypt — overwriting the alias
        // destroys any chance of recovering the encrypted slot.
        val key = if (isTier2) {
            getExistingKey(alias)
                ?: throw VaultBiometricInvalidatedException()
        } else {
            getExistingKey(alias)
                ?: throw VaultKeyMissingException(alias)
        }
        return Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        }
    }

    private fun generateAesKey(
        alias: String,
        requireBioAuth: Boolean,
        forceTee: Boolean,
    ): Pair<SecretKey, KeyBackend> {
        if (deviceHasStrongBox && !forceTee) {
            try {
                return buildAndGenerateKey(alias, requireBioAuth, useStrongBox = true) to KeyBackend.STRONGBOX
            } catch (_: ProviderException) {
                // Automatic TEE fallback when StrongBox is unavailable, exhausted, or rejected by OEM HAL
                runCatching { deleteKey(alias) }
            }
        }
        return buildAndGenerateKey(alias, requireBioAuth, useStrongBox = false) to KeyBackend.TEE
    }

    private fun buildAndGenerateKey(
        alias: String,
        requireBioAuth: Boolean,
        useStrongBox: Boolean,
    ): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val builder = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)

        if (useStrongBox) {
            builder.setIsStrongBoxBacked(true)
        }
        if (requireBioAuth) {
            builder.setUserAuthenticationRequired(true)
            builder.setInvalidatedByBiometricEnrollment(true)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                builder.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
            } else {
                @Suppress("DEPRECATION")
                builder.setUserAuthenticationValidityDurationSeconds(-1)
            }
        }

        generator.init(builder.build())
        return generator.generateKey()
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val GCM_TAG_BITS = 128
    }
}

class StrongBoxVault internal constructor(
    context: Context,
    private val keyProvider: HardwareKeyProvider,
) {
    constructor(context: Context) : this(
        context.applicationContext,
        AndroidKeyStoreProvider(
            deviceHasStrongBox = context.applicationContext.packageManager
                .hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE),
        ),
    )

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val lock = Any()
    private val random = SecureRandom()

    private val _revision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = _revision.asStateFlow()

    fun keyBackend(): KeyBackend {
        val stored = prefs.getString(KEY_BACKEND, null)
        if (stored != null) {
            return runCatching { KeyBackend.valueOf(stored) }.getOrDefault(KeyBackend.TEE)
        }
        if (prefs.getBoolean(KEY_PREFER_TEE_TIER1, false)) {
            return KeyBackend.TEE
        }
        return if (appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)) {
            KeyBackend.STRONGBOX
        } else {
            KeyBackend.TEE
        }
    }

    fun isStrongBoxActive(): Boolean = keyBackend() == KeyBackend.STRONGBOX

    fun isBiometricLockEnabled(): Boolean = prefs.getBoolean(KEY_BIO_LOCK_ENABLED, false)

    fun hasSecret(slot: String): Boolean = prefs.contains(slot)

    /**
     * Generates or loads the 256-bit CSPRNG database key from Tier-1 storage and returns the
     * ASCII UTF-8 bytes of `x'<64 lowercase hex>'` (67 bytes), bypassing SQLCipher PBKDF2.
     * No intermediate JVM String is allocated for the key material.
     */
    fun getOrCreateSqlCipherRawKey(): ByteArray = synchronized(lock) {
        val rawKey = if (hasSecret(SLOT_DB_KEY)) {
            loadTier1SecretLocked(SLOT_DB_KEY)
                ?: throw VaultDecryptionException("Database master key slot vanished mid-read")
        } else {
            ByteArray(32).also { generated ->
                random.nextBytes(generated)
                saveTier1SecretLocked(SLOT_DB_KEY, generated)
            }
        }
        return try {
            formatSqlCipherRawKey(rawKey)
        } finally {
            Arrays.fill(rawKey, 0.toByte())
        }
    }

    fun getOrCreateVisitorId(generator: () -> String): String = synchronized(lock) {
        if (hasSecret(SLOT_VISITOR_ID)) {
            val existing = loadTier1SecretLocked(SLOT_VISITOR_ID)
            if (existing != null) {
                return try {
                    String(existing, Charsets.UTF_8)
                } finally {
                    Arrays.fill(existing, 0.toByte())
                }
            }
        }
        val fresh = generator()
        val bytes = fresh.toByteArray(Charsets.UTF_8)
        try {
            saveTier1SecretLocked(SLOT_VISITOR_ID, bytes)
        } finally {
            Arrays.fill(bytes, 0.toByte())
        }
        return fresh
    }

    fun saveSecret(slot: String, plaintext: ByteArray, sessionKek: ByteArray? = null) = synchronized(lock) {
        val useTier2 = slot in TIER2_ELIGIBLE_SLOTS && isBiometricLockEnabled()
        val payload = if (useTier2) {
            val kek = sessionKek ?: throw VaultAuthRequiredException()
            encryptWithSessionKek(slot, plaintext, kek)
        } else {
            ensureTier1KeyLocked()
            encryptWithTier1Locked(slot, plaintext)
        }
        commitOrThrow(prefs.edit().putString(slot, payload))
        _revision.value += 1
    }

    fun loadSecret(slot: String, sessionKek: ByteArray? = null): ByteArray? = synchronized(lock) {
        val raw = prefs.getString(slot, null) ?: return null
        val obj = parseVaultJson(slot, raw)
        val requiresTier2 = slot in TIER2_ELIGIBLE_SLOTS && isBiometricLockEnabled()
        if (requiresTier2) {
            if (obj.optInt(JSON_TIER, -1) != TIER_SESSION_KEK) {
                throw VaultDecryptionException(
                    "Tier-2 slot '$slot' has missing or downgraded tier while biometric lock is enabled",
                )
            }
            val kek = sessionKek ?: throw VaultAuthRequiredException()
            return decryptWithSessionKek(slot, obj, kek)
        }
        return when (obj.optInt(JSON_TIER, -1)) {
            TIER_BG -> decryptWithTier1Locked(slot, obj)
            TIER_SESSION_KEK -> {
                val kek = sessionKek ?: throw VaultAuthRequiredException()
                decryptWithSessionKek(slot, obj, kek)
            }
            else -> throw VaultDecryptionException("Vault slot '$slot' has missing or invalid tier")
        }
    }

    fun removeSecret(slot: String) = synchronized(lock) {
        commitOrThrow(prefs.edit().remove(slot))
        _revision.value += 1
    }

    /**
     * Prepares a fresh Tier-2 `bio_key` Cipher in ENCRYPT_MODE for `BiometricPrompt.CryptoObject`.
     */
    fun prepareTier2WrapCipher(): Cipher = synchronized(lock) {
        check(!isBiometricLockEnabled()) { "Biometric lock is already enabled" }
        val forceTee = prefs.getBoolean(KEY_PREFER_TEE_TIER1, false)
        val (_, backend) = keyProvider.createTier2BioKey(BIO_KEY_ALIAS, forceTee = forceTee)
        recordKeyBackendLocked(backend)
        return try {
            keyProvider.createEncryptCipher(BIO_KEY_ALIAS, isTier2 = true, forceTee = forceTee)
        } catch (e: KeyPermanentlyInvalidatedException) {
            throw VaultBiometricInvalidatedException(e)
        }
    }

    /**
     * Prepares the Tier-2 `bio_key` Cipher in DECRYPT_MODE for `BiometricPrompt.CryptoObject`.
     */
    fun prepareTier2UnwrapCipher(): Cipher? = synchronized(lock) {
        val raw = prefs.getString(SLOT_WRAPPED_SESSION_KEK, null) ?: return null
        val obj = parseVaultJson(SLOT_WRAPPED_SESSION_KEK, raw)
        val iv = decodeBase64Field(SLOT_WRAPPED_SESSION_KEK, obj, JSON_IV)
        if (keyProvider.getExistingKey(BIO_KEY_ALIAS) == null) {
            throw VaultBiometricInvalidatedException()
        }
        return try {
            keyProvider.createDecryptCipher(BIO_KEY_ALIAS, iv, isTier2 = true)
        } catch (e: KeyPermanentlyInvalidatedException) {
            throw VaultBiometricInvalidatedException(e)
        }
    }

    /**
     * Atomically enables Tier-2 biometric lock by generating a random 256-bit Session KEK,
     * wrapping it with `bio_key`, migrating existing CAS & Lab secrets to Session KEK encryption,
     * and committing all slot updates in a single synchronous `.commit()`.
     * Caller assumes ownership of the returned `sessionKek` array and must zero it on lock.
     */
    fun enableBiometricLock(authenticatedEncryptCipher: Cipher? = null): ByteArray = synchronized(lock) {
        check(!isBiometricLockEnabled()) { "Biometric lock is already enabled" }
        val stagedPlaintexts = mutableMapOf<String, ByteArray>()
        val sessionKek = ByteArray(32).also { random.nextBytes(it) }
        var createdNewKey = false
        try {
            for (slot in TIER2_ELIGIBLE_SLOTS) {
                loadTier1SecretLocked(slot)?.let { stagedPlaintexts[slot] = it }
            }

            val wrapCipher = if (authenticatedEncryptCipher != null) {
                authenticatedEncryptCipher
            } else {
                val forceTee = prefs.getBoolean(KEY_PREFER_TEE_TIER1, false)
                val (_, backend) = keyProvider.createTier2BioKey(BIO_KEY_ALIAS, forceTee = forceTee)
                createdNewKey = true
                recordKeyBackendLocked(backend)
                keyProvider.createEncryptCipher(BIO_KEY_ALIAS, isTier2 = true, forceTee = forceTee)
            }

            val wrappedPayload = encryptWithCipher(
                SLOT_WRAPPED_SESSION_KEK,
                sessionKek,
                wrapCipher,
                TIER_SESSION_KEK,
            )
            val editor = prefs.edit()
                .putString(SLOT_WRAPPED_SESSION_KEK, wrappedPayload)
                .putBoolean(KEY_BIO_LOCK_ENABLED, true)

            for ((slot, plaintext) in stagedPlaintexts) {
                editor.putString(slot, encryptWithSessionKek(slot, plaintext, sessionKek))
            }
            commitOrThrow(editor)
            _revision.value += 1
            sessionKek
        } catch (e: Exception) {
            Arrays.fill(sessionKek, 0.toByte())
            if (createdNewKey) {
                runCatching { keyProvider.deleteKey(BIO_KEY_ALIAS) }
            }
            throw when (e) {
                is KeyPermanentlyInvalidatedException -> VaultBiometricInvalidatedException(e)
                is UserNotAuthenticatedException -> VaultAuthRequiredException(e)
                else -> e
            }
        } finally {
            stagedPlaintexts.values.forEach { Arrays.fill(it, 0.toByte()) }
        }
    }

    /**
     * Unwraps the persisted Session KEK using Tier-2 `bio_key`.
     */
    fun unlockSessionKek(authenticatedDecryptCipher: Cipher? = null): ByteArray = synchronized(lock) {
        val raw = prefs.getString(SLOT_WRAPPED_SESSION_KEK, null)
            ?: throw VaultDecryptionException("Wrapped session KEK is missing")
        val obj = parseVaultJson(SLOT_WRAPPED_SESSION_KEK, raw)
        if (obj.optInt(JSON_TIER, -1) != TIER_SESSION_KEK) {
            throw VaultDecryptionException("Wrapped session KEK has missing or invalid tier")
        }
        val iv = decodeBase64Field(SLOT_WRAPPED_SESSION_KEK, obj, JSON_IV)
        val ct = decodeBase64Field(SLOT_WRAPPED_SESSION_KEK, obj, JSON_CT)
        return try {
            val cipher = authenticatedDecryptCipher ?: run {
                if (keyProvider.getExistingKey(BIO_KEY_ALIAS) == null) {
                    throw VaultBiometricInvalidatedException()
                }
                keyProvider.createDecryptCipher(BIO_KEY_ALIAS, iv, isTier2 = true)
            }
            cipher.updateAAD(buildAad(SLOT_WRAPPED_SESSION_KEK, TIER_SESSION_KEK))
            cipher.doFinal(ct)
        } catch (e: VaultBiometricInvalidatedException) {
            throw e
        } catch (e: VaultAuthRequiredException) {
            throw e
        } catch (e: KeyPermanentlyInvalidatedException) {
            throw VaultBiometricInvalidatedException(e)
        } catch (e: UserNotAuthenticatedException) {
            throw VaultAuthRequiredException(e)
        } catch (e: Exception) {
            throw VaultDecryptionException("Failed to unwrap session KEK", e)
        } finally {
            Arrays.fill(ct, 0.toByte())
        }
    }

    /**
     * Atomically migrates CAS & Lab credentials back to Tier-1 (`bg_key`), disables biometric lock,
     * and deletes Tier-2 `bio_key`.
     */
    fun disableBiometricLock(sessionKek: ByteArray) = synchronized(lock) {
        val stagedPlaintexts = mutableMapOf<String, ByteArray>()
        try {
            ensureTier1KeyLocked()
            for (slot in TIER2_ELIGIBLE_SLOTS) {
                val raw = prefs.getString(slot, null) ?: continue
                val obj = parseVaultJson(slot, raw)
                val tier = obj.optInt(JSON_TIER, -1)
                if (isBiometricLockEnabled() && tier != TIER_SESSION_KEK) {
                    throw VaultDecryptionException(
                        "Tier-2 slot '$slot' has missing or downgraded tier during migration",
                    )
                }
                stagedPlaintexts[slot] = when (tier) {
                    TIER_SESSION_KEK -> decryptWithSessionKek(slot, obj, sessionKek)
                    TIER_BG -> decryptWithTier1Locked(slot, obj)
                    else -> throw VaultDecryptionException("Vault slot '$slot' has missing or invalid tier")
                }
            }

            val editor = prefs.edit()
                .remove(SLOT_WRAPPED_SESSION_KEK)
                .putBoolean(KEY_BIO_LOCK_ENABLED, false)
            for ((slot, plaintext) in stagedPlaintexts) {
                editor.putString(slot, encryptWithTier1Locked(slot, plaintext))
            }
            commitOrThrow(editor)
            runCatching { keyProvider.deleteKey(BIO_KEY_ALIAS) }
            _revision.value += 1
        } finally {
            stagedPlaintexts.values.forEach { Arrays.fill(it, 0.toByte()) }
        }
    }

    /**
     * Non-destructive recovery after `KeyPermanentlyInvalidatedException`:
     * deletes `bio_key`, `wrapped_session_kek`, and Tier-2 encrypted CAS/Lab slots while keeping
     * Tier-1 (`bg_key`, `sqlcipher_master_key`, WLAN creds, `visitor_id`, local Room DB) intact.
     */
    fun resetInvalidatedTier2Lock() = synchronized(lock) {
        runCatching { keyProvider.deleteKey(BIO_KEY_ALIAS) }
        val editor = prefs.edit()
            .remove(SLOT_WRAPPED_SESSION_KEK)
            .putBoolean(KEY_BIO_LOCK_ENABLED, false)
        for (slot in TIER2_ELIGIBLE_SLOTS) {
            editor.remove(slot)
        }
        commitOrThrow(editor)
        _revision.value += 1
    }

    fun wipeAllKeysAndPrefs(preferTeeAfterWipe: Boolean = false) = synchronized(lock) {
        try {
            val editor = prefs.edit().clear()
            if (preferTeeAfterWipe) {
                editor.putBoolean(KEY_PREFER_TEE_TIER1, true)
            }
            commitOrThrow(editor)
        } finally {
            runCatching { keyProvider.deleteKey(BG_KEY_ALIAS) }
            runCatching { keyProvider.deleteKey(BIO_KEY_ALIAS) }
            _revision.value += 1
        }
    }

    private fun ensureTier1KeyLocked() {
        if (!keyProvider.hasKey(BG_KEY_ALIAS)) {
            val forceTee = prefs.getBoolean(KEY_PREFER_TEE_TIER1, false)
            val (_, backend) = keyProvider.getOrCreateTier1Key(BG_KEY_ALIAS, forceTee = forceTee)
            recordKeyBackendLocked(backend)
        }
    }

    private fun recordKeyBackendLocked(backend: KeyBackend) {
        commitOrThrow(prefs.edit().putString(KEY_BACKEND, backend.name))
    }

    private fun saveTier1SecretLocked(slot: String, plaintext: ByteArray) {
        ensureTier1KeyLocked()
        val payload = encryptWithTier1Locked(slot, plaintext)
        commitOrThrow(prefs.edit().putString(slot, payload))
        _revision.value += 1
    }

    private fun parseVaultJson(slot: String, raw: String): JSONObject =
        runCatching { JSONObject(raw) }
            .getOrElse { throw VaultDecryptionException("Corrupt vault payload in '$slot'", it) }

    private fun decodeBase64Field(slot: String, obj: JSONObject, key: String): ByteArray =
        try {
            Base64.decode(obj.getString(key), Base64.NO_WRAP)
        } catch (e: Exception) {
            throw VaultDecryptionException("Corrupt vault field '$key' in '$slot'", e)
        }

    private fun loadTier1SecretLocked(slot: String): ByteArray? {
        val raw = prefs.getString(slot, null) ?: return null
        val obj = parseVaultJson(slot, raw)
        if (obj.optInt(JSON_TIER, -1) != TIER_BG) {
            throw VaultDecryptionException("Tier-1 slot '$slot' has missing or invalid tier")
        }
        return decryptWithTier1Locked(slot, obj)
    }

    private fun encryptWithTier1Locked(slot: String, plaintext: ByteArray): String {
        val forceTee = prefs.getBoolean(KEY_PREFER_TEE_TIER1, false)
        val cipher = keyProvider.createEncryptCipher(BG_KEY_ALIAS, isTier2 = false, forceTee = forceTee)
        return encryptWithCipher(slot, plaintext, cipher, TIER_BG)
    }

    private fun decryptWithTier1Locked(slot: String, obj: JSONObject): ByteArray {
        val iv = decodeBase64Field(slot, obj, JSON_IV)
        val ct = decodeBase64Field(slot, obj, JSON_CT)
        var lastError: Exception? = null
        try {
            for (attempt in TIER1_DECRYPT_RETRY_DELAYS_MS.indices) {
                try {
                    val cipher = keyProvider.createDecryptCipher(BG_KEY_ALIAS, iv, isTier2 = false)
                    cipher.updateAAD(buildAad(slot, TIER_BG))
                    return cipher.doFinal(ct)
                } catch (e: VaultKeyMissingException) {
                    throw VaultDecryptionException(
                        message = "Failed to decrypt vault slot '$slot' (key missing)",
                        cause = e,
                        reason = VaultFailureReason.KEY_MISSING,
                    )
                } catch (e: Exception) {
                    lastError = e
                    val isTransient = isTransientKeystoreError(e)
                    if (!isTransient || attempt == TIER1_DECRYPT_RETRY_DELAYS_MS.lastIndex) {
                        val reason = classifyTier1Failure(e)
                        throw VaultDecryptionException(
                            message = "Failed to decrypt vault slot '$slot' (${e.javaClass.simpleName})",
                            cause = e,
                            reason = reason,
                        )
                    }
                    val delayMs = TIER1_DECRYPT_RETRY_DELAYS_MS[attempt]
                    if (delayMs > 0L) {
                        runCatching { Thread.sleep(delayMs) }
                    }
                }
            }
            val err = lastError
            throw VaultDecryptionException(
                message = "Failed to decrypt vault slot '$slot'",
                cause = err,
                reason = err?.let(::classifyTier1Failure) ?: VaultFailureReason.INVALIDATED_OR_CORRUPT,
            )
        } finally {
            Arrays.fill(ct, 0.toByte())
        }
    }

    private fun isTransientKeystoreError(e: Throwable): Boolean =
        e is ProviderException || e is KeyStoreException

    private fun classifyTier1Failure(e: Throwable): VaultFailureReason = when (e) {
        is VaultKeyMissingException -> VaultFailureReason.KEY_MISSING
        is KeyPermanentlyInvalidatedException -> VaultFailureReason.INVALIDATED_OR_CORRUPT
        is ProviderException, is KeyStoreException -> VaultFailureReason.TRANSIENT_HARDWARE
        else -> VaultFailureReason.INVALIDATED_OR_CORRUPT
    }

    private fun encryptWithSessionKek(slot: String, plaintext: ByteArray, sessionKek: ByteArray): String {
        val key = SecretKeySpec(sessionKek, "AES")
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.ENCRYPT_MODE, key)
        }
        return encryptWithCipher(slot, plaintext, cipher, TIER_SESSION_KEK)
    }

    private fun decryptWithSessionKek(slot: String, obj: JSONObject, sessionKek: ByteArray): ByteArray {
        val iv = decodeBase64Field(slot, obj, JSON_IV)
        val ct = decodeBase64Field(slot, obj, JSON_CT)
        return try {
            val key = SecretKeySpec(sessionKek, "AES")
            val cipher = Cipher.getInstance(TRANSFORMATION).apply {
                init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            }
            cipher.updateAAD(buildAad(slot, TIER_SESSION_KEK))
            cipher.doFinal(ct)
        } catch (e: Exception) {
            throw VaultDecryptionException("Failed to decrypt Tier-2 vault slot '$slot'", e)
        } finally {
            Arrays.fill(ct, 0.toByte())
        }
    }

    private fun encryptWithCipher(slot: String, plaintext: ByteArray, cipher: Cipher, tier: Int): String {
        cipher.updateAAD(buildAad(slot, tier))
        val ciphertext = cipher.doFinal(plaintext)
        return try {
            JSONObject()
                .put(JSON_IV, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
                .put(JSON_CT, Base64.encodeToString(ciphertext, Base64.NO_WRAP))
                .put(JSON_TIER, tier)
                .toString()
        } finally {
            Arrays.fill(ciphertext, 0.toByte())
        }
    }

    private fun buildAad(slot: String, tier: Int): ByteArray =
        "$slot|$tier".toByteArray(Charsets.UTF_8)

    private fun commitOrThrow(editor: android.content.SharedPreferences.Editor) {
        check(editor.commit()) { "Synchronous SharedPreferences.commit() failed for vault" }
    }

    private fun formatSqlCipherRawKey(rawKey: ByteArray): ByteArray {
        require(rawKey.size == 32) { "Expected 32-byte SQLCipher master key" }
        val hex = "0123456789abcdef"
        val out = ByteArray(3 + rawKey.size * 2)
        out[0] = 'x'.code.toByte()
        out[1] = '\''.code.toByte()
        for (i in rawKey.indices) {
            val v = rawKey[i].toInt() and 0xFF
            out[2 + i * 2] = hex[v ushr 4].code.toByte()
            out[3 + i * 2] = hex[v and 0x0F].code.toByte()
        }
        out[out.lastIndex] = '\''.code.toByte()
        return out
    }

    companion object {
        internal const val PREFS_NAME = "iwut_fortress_vault"
        internal const val BG_KEY_ALIAS = "dev.iwut.fortress.bg_key"
        internal const val BIO_KEY_ALIAS = "dev.iwut.fortress.bio_key"

        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128

        private const val JSON_IV = "iv"
        private const val JSON_CT = "ct"
        private const val JSON_TIER = "tier"
        private const val TIER_BG = 1
        private const val TIER_SESSION_KEK = 2

        private const val KEY_BIO_LOCK_ENABLED = "bio_lock_enabled"
        private const val KEY_BACKEND = "key_backend"
        private const val KEY_PREFER_TEE_TIER1 = "prefer_tee_tier1"
        private val TIER1_DECRYPT_RETRY_DELAYS_MS = longArrayOf(120L, 280L, 0L)

        const val SLOT_DB_KEY = "sqlcipher_master_key"
        const val SLOT_WRAPPED_SESSION_KEK = "wrapped_session_kek"
        const val SLOT_VISITOR_ID = "visitor_id"
        const val SLOT_CAS_USER = "cas_username"
        const val SLOT_CAS_PASS = "cas_password"
        const val SLOT_LAB_USER = "lab_username"
        const val SLOT_LAB_PASS = "lab_password"
        const val SLOT_WLAN_USER = "wlan_username"
        const val SLOT_WLAN_PASS = "wlan_password"

        val TIER2_ELIGIBLE_SLOTS = setOf(
            SLOT_CAS_USER,
            SLOT_CAS_PASS,
            SLOT_LAB_USER,
            SLOT_LAB_PASS,
        )
    }
}
