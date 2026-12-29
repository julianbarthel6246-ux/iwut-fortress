package dev.iwut.fortress

import android.app.Application
import android.os.Process
import androidx.work.Configuration
import dev.iwut.fortress.calendar.CalendarSyncManager
import dev.iwut.fortress.data.CampusRepository
import dev.iwut.fortress.data.EncryptedDatabase
import dev.iwut.fortress.data.UniffiCampusProtocolBridge
import dev.iwut.fortress.dnd.CourseDndScheduler
import dev.iwut.fortress.notification.ReminderRefreshWorker
import dev.iwut.fortress.notification.ReminderScheduler
import dev.iwut.fortress.security.PanicWipeManager
import dev.iwut.fortress.security.SessionLockManager
import dev.iwut.fortress.security.StrongBoxVault
import dev.iwut.fortress.util.runCatchingCancellable
import dev.iwut.fortress.widget.WidgetAlarmReceiver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import uniffi.iwut_core.IwutSession
import uniffi.iwut_core.generateVisitorId

class FortressApp : Application(), Configuration.Provider {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().build()

    val vault: StrongBoxVault by lazy { StrongBoxVault(this) }

    @Volatile
    private var activeRepository: CampusRepository? = null
    private val initMutex = Mutex()

    val sessionLock: SessionLockManager by lazy {
        SessionLockManager(
            vault = vault,
            scope = appScope,
            onSessionCleared = { activeRepository?.clearSession() },
        )
    }

    val panicWipeManager: PanicWipeManager by lazy {
        PanicWipeManager(
            context = this,
            vault = vault,
            sessionLock = sessionLock,
            clearRustSession = {
                try {
                    activeRepository?.clearSession()
                } finally {
                    activeRepository = null
                }
            },
            defaultCancelSystemIntegrations = {
                runCatching { ReminderRefreshWorker.cancel(this@FortressApp) }
                runCatching { ReminderScheduler.cancelAll(this@FortressApp) }
                runCatching { CourseDndScheduler.clearAll(this@FortressApp) }
                runCatching { WidgetAlarmReceiver.cancelAlarm(this@FortressApp) }
                runCatchingCancellable {
                    withContext(Dispatchers.IO) {
                        CalendarSyncManager.clearSynced(this@FortressApp)
                        CalendarSyncManager.clearPreferencesOnly(this@FortressApp)
                    }
                }
            },
            defaultResetWidgetsAfterWipe = {
                WidgetAlarmReceiver.resetAll(this@FortressApp)
            },
        )
    }

    override fun onCreate() {
        super.onCreate()
        initializeForProcess(
            isIsolated = Process.isIsolated(),
            processName = getProcessName(),
            packageName = packageName,
            attachSessionLock = { sessionLock.attachToProcessLifecycle() },
            scheduleRefreshWorker = { ReminderRefreshWorker.schedulePeriodic(this) },
        )
    }

    /** Lazily constructs the Rust-backed repository off the main thread. */
    suspend fun getRepository(): CampusRepository =
        activeRepository ?: initMutex.withLock {
            activeRepository ?: withContext(Dispatchers.IO) {
                val db = EncryptedDatabase.getInstance(this@FortressApp, vault)
                try {
                    val settings = db.campusDao().getSettings()
                    val visitorId = vault.getOrCreateVisitorId { generateVisitorId() }
                    val session = IwutSession(
                        visitorId = visitorId,
                        strictPinning = settings?.strictTlsPinning ?: true,
                    )
                    CampusRepository(
                        db = db,
                        vault = vault,
                        sessionLock = sessionLock,
                        bridge = UniffiCampusProtocolBridge(session),
                    ).also { repo ->
                        repo.ensureDefaults()
                        activeRepository = repo
                    }
                } catch (e: Exception) {
                    // Never retain a broken SQLCipher handle across retries.
                    EncryptedDatabase.closeAndResetInstance()
                    throw e
                }
            }
        }

    companion object {
        /**
         * Guards process-wide initialization so isolated/secondary processes (notably
         * `IsolatedShareParserService` with `android:isolatedProcess="true"`) never touch
         * `StrongBoxVault`, `SharedPreferences`, `SessionLockManager`, or `WorkManager`.
         */
        internal fun initializeForProcess(
            isIsolated: Boolean,
            processName: String?,
            packageName: String,
            attachSessionLock: () -> Unit,
            scheduleRefreshWorker: () -> Unit,
        ): Boolean {
            if (isIsolated || processName != packageName) return false
            attachSessionLock()
            scheduleRefreshWorker()
            return true
        }
    }
}
