package dev.iwut.fortress.security

import android.os.SystemClock
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import dev.iwut.fortress.util.runCatchingCancellable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Arrays
import kotlin.coroutines.coroutineContext

enum class LockState {
    Unlocked,
    Locked,
    BiometricInvalidated,
}

class SessionLockManager(
    private val vault: StrongBoxVault,
    private val scope: CoroutineScope,
    private val onSessionCleared: suspend () -> Unit = {},
    private val timeoutMs: Long = BACKGROUND_LOCK_TIMEOUT_MS,
    private val elapsedRealtimeMs: () -> Long = { SystemClock.elapsedRealtime() },
) : DefaultLifecycleObserver {
    private val stateLock = Any()
    private var sessionKek: ByteArray? = null
    private var backgroundTimerJob: Job? = null
    private var backgroundedAtMs: Long? = null

    private val _lockState = MutableStateFlow(
        if (vault.isBiometricLockEnabled()) LockState.Locked else LockState.Unlocked,
    )
    val lockState: StateFlow<LockState> = _lockState.asStateFlow()

    fun attachToProcessLifecycle() {
        ProcessLifecycleOwner.get().lifecycle.addObserver(this)
    }

    override fun onStart(owner: LifecycleOwner) {
        onForeground()
    }

    override fun onStop(owner: LifecycleOwner) {
        onBackground()
    }

    /**
     * Unlocks the session with the provided 32-byte Session KEK.
     * Ownership of `kek` transfers to this manager, which zeroes the array upon lock/timeout.
     */
    fun unlock(kek: ByteArray) {
        synchronized(stateLock) {
            backgroundTimerJob?.cancel()
            backgroundTimerJob = null
            backgroundedAtMs = null
            val previous = sessionKek
            if (previous != null && previous !== kek) {
                Arrays.fill(previous, 0.toByte())
            }
            sessionKek = kek
            _lockState.value = LockState.Unlocked
        }
    }

    fun onBackground() {
        synchronized(stateLock) {
            if (sessionKek == null && !vault.isBiometricLockEnabled()) {
                return
            }
            if (backgroundedAtMs == null) {
                backgroundedAtMs = elapsedRealtimeMs()
            }
            backgroundTimerJob?.cancel()
            backgroundTimerJob = scope.launch {
                delay(timeoutMs)
                performLock(cancelTimer = false, expectedJob = coroutineContext[Job])
            }
        }
    }

    fun onForeground() {
        var expired = false
        synchronized(stateLock) {
            val startedAt = backgroundedAtMs
            backgroundedAtMs = null
            backgroundTimerJob?.cancel()
            backgroundTimerJob = null
            if (startedAt != null && elapsedRealtimeMs() - startedAt >= timeoutMs) {
                zeroAndClearKekLocked()
                _lockState.value = LockState.Locked
                expired = true
            }
        }
        if (expired) {
            scope.launch {
                runCatchingCancellable { onSessionCleared() }
            }
        }
    }

    suspend fun lockNow() {
        performLock(cancelTimer = true, expectedJob = null)
    }

    /**
     * Zeroes the in-memory Session KEK and cancels any pending background lock timer
     * without transitioning [lockState] to [LockState.Locked] (used during panic wipe).
     */
    fun wipeKekSilently() {
        synchronized(stateLock) {
            backgroundTimerJob?.cancel()
            backgroundTimerJob = null
            backgroundedAtMs = null
            zeroAndClearKekLocked()
        }
    }

    suspend fun markBiometricInvalidated() {
        synchronized(stateLock) {
            backgroundTimerJob?.cancel()
            backgroundTimerJob = null
            backgroundedAtMs = null
            zeroAndClearKekLocked()
            _lockState.value = LockState.BiometricInvalidated
        }
        runCatchingCancellable { onSessionCleared() }
    }

    fun refreshStateAfterDisableOrReset() {
        synchronized(stateLock) {
            backgroundTimerJob?.cancel()
            backgroundTimerJob = null
            backgroundedAtMs = null
            zeroAndClearKekLocked()
            _lockState.value = if (vault.isBiometricLockEnabled()) {
                LockState.Locked
            } else {
                LockState.Unlocked
            }
        }
    }

    internal fun currentTimerJob(): Job? = synchronized(stateLock) { backgroundTimerJob }

    internal suspend fun tryLockFromTimer(timerJob: Job) {
        performLock(cancelTimer = false, expectedJob = timerJob)
    }

    /**
     * Executes `block` with a short-lived defensive copy of the active Session KEK (when
     * biometric lock is enabled) and zeroes that copy in `finally`.
     */
    suspend fun <T> withSessionKek(block: suspend (ByteArray?) -> T): T {
        if (!vault.isBiometricLockEnabled()) {
            return block(null)
        }
        val copy = synchronized(stateLock) {
            sessionKek?.copyOf() ?: throw VaultAuthRequiredException()
        }
        return try {
            block(copy)
        } finally {
            Arrays.fill(copy, 0.toByte())
        }
    }

    private suspend fun performLock(cancelTimer: Boolean, expectedJob: Job?) {
        var shouldClear = false
        synchronized(stateLock) {
            if (expectedJob != null && backgroundTimerJob !== expectedJob) {
                return
            }
            if (cancelTimer) {
                backgroundTimerJob?.cancel()
            }
            backgroundTimerJob = null
            backgroundedAtMs = null
            zeroAndClearKekLocked()
            _lockState.value = LockState.Locked
            shouldClear = true
        }
        if (shouldClear) {
            runCatchingCancellable { onSessionCleared() }
        }
    }

    private fun zeroAndClearKekLocked() {
        sessionKek?.let { Arrays.fill(it, 0.toByte()) }
        sessionKek = null
    }

    companion object {
        const val BACKGROUND_LOCK_TIMEOUT_MS = 60_000L
    }
}
