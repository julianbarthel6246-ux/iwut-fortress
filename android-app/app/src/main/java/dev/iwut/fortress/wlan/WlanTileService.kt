package dev.iwut.fortress.wlan

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import dev.iwut.fortress.security.StrongBoxVault
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Arrays

class WlanTileService : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onClick() {
        super.onClick()
        qsTile?.apply {
            state = Tile.STATE_ACTIVE
            subtitle = "正在认证..."
            updateTile()
        }

        scope.launch {
            val vault = StrongBoxVault(applicationContext, requireBiometricAuth = false)
            val userBytes = runCatching { vault.loadSecret(StrongBoxVault.SLOT_WLAN_USER) }.getOrNull()
            val passBytes = runCatching { vault.loadSecret(StrongBoxVault.SLOT_WLAN_PASS) }.getOrNull()
            if (userBytes == null || passBytes == null) {
                userBytes?.let { Arrays.fill(it, 0.toByte()) }
                passBytes?.let { Arrays.fill(it, 0.toByte()) }
                updateSubtitleOnMain(Tile.STATE_INACTIVE, "未保存校园网凭据")
                return@launch
            }
            val result = try {
                WlanAuthenticator(applicationContext).login(
                    String(userBytes, Charsets.UTF_8),
                    String(passBytes, Charsets.UTF_8),
                )
            } finally {
                Arrays.fill(userBytes, 0.toByte())
                Arrays.fill(passBytes, 0.toByte())
            }

            when (result.status) {
                WlanStatus.CONNECTED -> updateSubtitleOnMain(Tile.STATE_ACTIVE, "已连接校园网")
                WlanStatus.ALREADY_ONLINE -> updateSubtitleOnMain(Tile.STATE_ACTIVE, "网络已在线")
                WlanStatus.NOT_ON_WIFI -> updateSubtitleOnMain(Tile.STATE_INACTIVE, "未连接 Wi-Fi")
                WlanStatus.AUTH_FAILED -> updateSubtitleOnMain(Tile.STATE_INACTIVE, result.message ?: "认证失败")
                WlanStatus.NETWORK_ERROR -> updateSubtitleOnMain(Tile.STATE_INACTIVE, "网络不可用")
            }
        }
    }

    private suspend fun updateSubtitleOnMain(state: Int, text: String) {
        withContext(Dispatchers.Main) {
            qsTile?.apply {
                this.state = state
                subtitle = text
                updateTile()
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
