package dev.iwut.fortress.security

import android.content.Context
import dev.iwut.fortress.data.EncryptedDatabase
import java.io.File

class PanicWipeManager(
    context: Context,
    private val vault: StrongBoxVault,
    private val sessionLock: SessionLockManager,
    private val clearRustSession: suspend () -> Unit = {},
    private val defaultCancelSystemIntegrations: suspend () -> Unit = {},
    private val defaultResetWidgetsAfterWipe: suspend () -> Unit = {},
) {
    private val appContext = context.applicationContext

    suspend fun executeFullWipe(
        onCancelSystemIntegrations: suspend () -> Unit = defaultCancelSystemIntegrations,
    ) {
        // 1. Clear Rust in-memory session, then lock & zero Session KEK
        runCatching { clearRustSession() }
        sessionLock.lockNow()

        // 2. Cancel alarms, notifications, WorkManager jobs, and DND rules
        runCatching { onCancelSystemIntegrations() }

        // 3. Close Room singleton and remove SQLCipher DB files + local wallpapers
        EncryptedDatabase.closeAndResetInstance()
        listOf(
            EncryptedDatabase.DATABASE_NAME,
            "${EncryptedDatabase.DATABASE_NAME}-wal",
            "${EncryptedDatabase.DATABASE_NAME}-shm",
            "${EncryptedDatabase.DATABASE_NAME}-journal",
        ).forEach { name ->
            runCatching { appContext.getDatabasePath(name).delete() }
        }
        val wallpaperDir = File(appContext.filesDir, WALLPAPERS_DIR)
        if (wallpaperDir.exists()) {
            runCatching { wallpaperDir.deleteRecursively() }
        }

        // 4. Destroy KeyStore keys and synchronously wipe SharedPreferences
        vault.wipeAllKeysAndPrefs()

        // 5. Reset Glance widgets after DB & keys are gone so they render empty without recreating DB
        runCatching { defaultResetWidgetsAfterWipe() }
    }

    companion object {
        const val WALLPAPERS_DIR = "wallpapers"
    }
}
