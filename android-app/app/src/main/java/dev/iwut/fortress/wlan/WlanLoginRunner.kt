package dev.iwut.fortress.wlan

import android.content.Context
import android.widget.Toast
import dev.iwut.fortress.security.StrongBoxVault
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Arrays
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

enum class WlanRunState(val subtitle: String, val isActive: Boolean, val toastText: String?) {
    Idle("点击连接校园网", isActive = false, toastText = null),
    Connecting("正在认证…", isActive = true, toastText = null),
    Connected("已连接校园网", isActive = true, toastText = "已连接校园网"),
    AlreadyOnline("网络已在线", isActive = true, toastText = "当前网络已在线"),
    NotOnWifi("未连接 Wi-Fi", isActive = false, toastText = "请先连接校园网 Wi-Fi"),
    AuthFailed("认证失败", isActive = false, toastText = "校园网认证失败"),
    NetworkError("网络不可用", isActive = false, toastText = "校园网网关不可用"),
    MissingCredentials("未保存凭据", isActive = false, toastText = "请先在设置中保存校园网凭据"),
}

object WlanLoginRunner {
    private val runnerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inFlight = AtomicBoolean(false)
    private val resetLock = Any()
    private val runGeneration = AtomicLong(0L)
    private var resetJob: Job? = null

    private val _state = MutableStateFlow(WlanRunState.Idle)
    val state: StateFlow<WlanRunState> = _state.asStateFlow()

    fun launchConnect(context: Context, vault: StrongBoxVault, showToast: Boolean = false) {
        val appContext = context.applicationContext
        runnerScope.launch {
            val result = connect(appContext, vault)
            if (showToast) {
                val msg = resolveToastMessage(result)
                if (msg != null) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(appContext, msg, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    internal fun resolveToastMessage(result: WlanResult): String? = when (result.status) {
        WlanStatus.CONNECTED -> WlanRunState.Connected.toastText
        WlanStatus.ALREADY_ONLINE -> WlanRunState.AlreadyOnline.toastText
        WlanStatus.NOT_ON_WIFI -> WlanRunState.NotOnWifi.toastText
        WlanStatus.AUTH_FAILED -> result.message?.takeIf { it.isNotBlank() }
            ?: WlanRunState.AuthFailed.toastText
        WlanStatus.NETWORK_ERROR -> result.message?.takeIf { it.isNotBlank() }
            ?: WlanRunState.NetworkError.toastText
    }

    suspend fun connect(context: Context, vault: StrongBoxVault): WlanResult {
        if (!inFlight.compareAndSet(false, true)) {
            return WlanResult(WlanStatus.NETWORK_ERROR, "正在认证中")
        }
        val generation = synchronized(resetLock) {
            resetJob?.cancel()
            resetJob = null
            runGeneration.incrementAndGet()
        }
        _state.value = WlanRunState.Connecting

        val appContext = context.applicationContext
        return try {
            withContext(Dispatchers.IO) {
                val userBytes = runCatching { vault.loadSecret(StrongBoxVault.SLOT_WLAN_USER) }.getOrNull()
                val passBytes = runCatching { vault.loadSecret(StrongBoxVault.SLOT_WLAN_PASS) }.getOrNull()
                try {
                    if (userBytes == null || passBytes == null || userBytes.isEmpty() || passBytes.isEmpty()) {
                        _state.value = WlanRunState.MissingCredentials
                        return@withContext WlanResult(WlanStatus.AUTH_FAILED, "未保存校园网凭据")
                    }
                    val result = WlanAuthenticator(appContext).login(userBytes, passBytes)
                    _state.value = when (result.status) {
                        WlanStatus.CONNECTED -> WlanRunState.Connected
                        WlanStatus.ALREADY_ONLINE -> WlanRunState.AlreadyOnline
                        WlanStatus.NOT_ON_WIFI -> WlanRunState.NotOnWifi
                        WlanStatus.AUTH_FAILED -> WlanRunState.AuthFailed
                        WlanStatus.NETWORK_ERROR -> WlanRunState.NetworkError
                    }
                    result
                } finally {
                    userBytes?.let { Arrays.fill(it, 0.toByte()) }
                    passBytes?.let { Arrays.fill(it, 0.toByte()) }
                }
            }
        } catch (e: CancellationException) {
            _state.value = WlanRunState.Idle
            throw e
        } catch (e: Exception) {
            _state.value = WlanRunState.NetworkError
            WlanResult(WlanStatus.NETWORK_ERROR, e.message)
        } finally {
            synchronized(resetLock) {
                inFlight.set(false)
                if (runGeneration.get() == generation) {
                    resetJob?.cancel()
                    resetJob = runnerScope.launch {
                        delay(RESET_DELAY_MS)
                        synchronized(resetLock) {
                            if (runGeneration.get() == generation && !inFlight.get()) {
                                _state.value = WlanRunState.Idle
                            }
                        }
                    }
                }
            }
        }
    }

    private const val RESET_DELAY_MS = 3_000L
}
