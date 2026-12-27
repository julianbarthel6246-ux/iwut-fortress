package dev.iwut.fortress.security

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.UserNotAuthenticatedException
import android.util.Base64
import org.json.JSONObject
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Arrays
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class VaultAuthRequiredException(cause: Throwable) :
    SecurityException("Biometric authentication required", cause)

class VaultDecryptionException(message: String, cause: Throwable? = null) :
    SecurityException(message, cause)

class StrongBoxVault(
    context: Context,
    private val requireBiometricAuth: Boolean = false,
) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val hasStrongBox: Boolean =
        appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)

    fun isStrongBoxActive(): Boolean = hasStrongBox

    fun hasSecret(slot: String): Boolean = prefs.contains(slot)

    fun saveSecret(slot: String, plaintext: ByteArray) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        try {
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        } catch (e: UserNotAuthenticatedException) {
            throw VaultAuthRequiredException(e)
        }
        val ciphertext = cipher.doFinal(plaintext)
        val payload = JSONObject()
            .put("iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .put("ct", Base64.encodeToString(ciphertext, Base64.NO_WRAP))
            .toString()
        prefs.edit().putString(slot, payload).apply()
        Arrays.fill(ciphertext, 0.toByte())
    }

    fun loadSecret(slot: String): ByteArray? {
        val raw = prefs.getString(slot, null) ?: return null
        return try {
            val obj = JSONObject(raw)
            val iv = Base64.decode(obj.getString("iv"), Base64.NO_WRAP)
            val ct = Base64.decode(obj.getString("ct"), Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            cipher.doFinal(ct)
        } catch (e: UserNotAuthenticatedException) {
            throw VaultAuthRequiredException(e)
        } catch (e: Exception) {
            throw VaultDecryptionException("Failed to decrypt vault slot '$slot'", e)
        }
    }

    fun getOrCreateDatabasePassphrase(): ByteArray {
        if (hasSecret(SLOT_DB_KEY)) {
            return loadSecret(SLOT_DB_KEY)
                ?: throw VaultDecryptionException("Database passphrase slot vanished mid-read")
        }
        val key = ByteArray(32)
        SecureRandom().nextBytes(key)
        saveSecret(SLOT_DB_KEY, key)
        return key
    }

    fun wipeAll() {
        prefs.edit().clear().apply()
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        if (ks.containsAlias(KEY_ALIAS)) {
            ks.deleteEntry(KEY_ALIAS)
        }
    }

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val builder = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)

        if (hasStrongBox) {
            builder.setIsStrongBoxBacked(true)
        }
        if (requireBiometricAuth) {
            builder.setUserAuthenticationRequired(true)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                builder.setUserAuthenticationParameters(
                    AUTH_VALIDITY_SECONDS,
                    KeyProperties.AUTH_BIOMETRIC_STRONG,
                )
            } else {
                @Suppress("DEPRECATION")
                builder.setUserAuthenticationValidityDurationSeconds(AUTH_VALIDITY_SECONDS)
            }
        }

        generator.init(builder.build())
        return generator.generateKey()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val PREFS_NAME = "iwut_fortress_vault"
        private const val KEY_ALIAS = "dev.iwut.fortress.master_key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val AUTH_VALIDITY_SECONDS = 30

        const val SLOT_CAS_USER = "cas_username"
        const val SLOT_CAS_PASS = "cas_password"
        const val SLOT_WLAN_USER = "wlan_username"
        const val SLOT_WLAN_PASS = "wlan_password"
        private const val SLOT_DB_KEY = "sqlcipher_passphrase"
    }
}
