package dev.iwut.fortress.security

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Arrays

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
) : DefaultLifecycleObserver {
    private val stateLock = Any()
    private var sessionKek: ByteArray? = null
    private var backgroundTimerJob: Job? = null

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
            backgroundTimerJob?.cancel()
            backgroundTimerJob = scope.launch {
                delay(timeoutMs)
                if (isActive) {
                    performLock(cancelTimer = false)
                }
            }
        }
    }

    fun onForeground() {
        synchronized(stateLock) {
            backgroundTimerJob?.cancel()
            backgroundTimerJob = null
        }
    }

    suspend fun lockNow() {
        performLock(cancelTimer = true)
    }

    suspend fun markBiometricInvalidated() {
        synchronized(stateLock) {
            backgroundTimerJob?.cancel()
            backgroundTimerJob = null
            zeroAndClearKekLocked()
            _lockState.value = LockState.BiometricInvalidated
        }
        runCatching { onSessionCleared() }
    }

    fun refreshStateAfterDisableOrReset() {
        synchronized(stateLock) {
            backgroundTimerJob?.cancel()
            backgroundTimerJob = null
            zeroAndClearKekLocked()
            _lockState.value = if (vault.isBiometricLockEnabled()) {
                LockState.Locked
            } else {
                LockState.Unlocked
            }
        }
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

    private suspend fun performLock(cancelTimer: Boolean) {
        synchronized(stateLock) {
            if (cancelTimer) {
                backgroundTimerJob?.cancel()
            }
            backgroundTimerJob = null
            zeroAndClearKekLocked()
            _lockState.value = LockState.Locked
        }
        runCatching { onSessionCleared() }
    }

    private fun zeroAndClearKekLocked() {
        sessionKek?.let { Arrays.fill(it, 0.toByte()) }
        sessionKek = null
    }

    companion object {
        const val BACKGROUND_LOCK_TIMEOUT_MS = 60_000L
    }
}
