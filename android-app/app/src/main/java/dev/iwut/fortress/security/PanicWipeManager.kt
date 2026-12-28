package dev.iwut.fortress.security

import android.content.Context
import dev.iwut.fortress.data.EncryptedDatabase
import dev.iwut.fortress.util.runCatchingCancellable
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
        runCatchingCancellable { clearRustSession() }
        sessionLock.lockNow()

        // 2. Cancel alarms, notifications, WorkManager jobs, and DND rules
        runCatchingCancellable { onCancelSystemIntegrations() }

        // 3. Close Room singleton and remove SQLCipher DB files, local wallpapers, and shared QR cache
        EncryptedDatabase.closeAndResetInstance()
        listOf(
            EncryptedDatabase.DATABASE_NAME,
            "${EncryptedDatabase.DATABASE_NAME}-wal",
            "${EncryptedDatabase.DATABASE_NAME}-shm",
            "${EncryptedDatabase.DATABASE_NAME}-journal",
        ).forEach { name ->
            appContext.getDatabasePath(name).delete()
        }
        File(appContext.filesDir, WALLPAPERS_DIR).deleteRecursively()
        File(appContext.cacheDir, SHARED_QR_DIR).deleteRecursively()

        // 4. Destroy KeyStore keys and synchronously wipe SharedPreferences, then sync lock state
        vault.wipeAllKeysAndPrefs()
        sessionLock.refreshStateAfterDisableOrReset()

        // 5. Reset Glance widgets after DB & keys are gone so they render empty without recreating DB
        runCatchingCancellable { defaultResetWidgetsAfterWipe() }
    }

    companion object {
        const val WALLPAPERS_DIR = "wallpapers"
        const val SHARED_QR_DIR = "shared_qr"
    }
}
