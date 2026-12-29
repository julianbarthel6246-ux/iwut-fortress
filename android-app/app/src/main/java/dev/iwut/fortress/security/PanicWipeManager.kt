package dev.iwut.fortress.security

import android.content.Context
import dev.iwut.fortress.calendar.CalendarSyncManager
import dev.iwut.fortress.data.EncryptedDatabase
import dev.iwut.fortress.util.runCatchingCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
        preferTeeAfterWipe: Boolean = false,
    ) {
        // 1. Clear Rust in-memory session and zero Session KEK silently without flashing lock UI
        runCatchingCancellable { clearRustSession() }
        sessionLock.wipeKekSilently()

        withContext(Dispatchers.IO) {
            // 2. Cancel alarms, notifications, WorkManager jobs, DND rules, and calendar sync state
            runCatchingCancellable { onCancelSystemIntegrations() }
            runCatching { CalendarSyncManager.clearPreferencesOnly(appContext) }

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

            // 4. Destroy KeyStore keys and synchronously wipe SharedPreferences
            vault.wipeAllKeysAndPrefs(preferTeeAfterWipe = preferTeeAfterWipe)
        }
        sessionLock.refreshStateAfterDisableOrReset()

        // 5. Reset Glance widgets after DB & keys are gone so they render empty without recreating DB
        runCatchingCancellable { defaultResetWidgetsAfterWipe() }
    }

    companion object {
        const val WALLPAPERS_DIR = "wallpapers"
        const val SHARED_QR_DIR = "shared_qr"
    }
}
