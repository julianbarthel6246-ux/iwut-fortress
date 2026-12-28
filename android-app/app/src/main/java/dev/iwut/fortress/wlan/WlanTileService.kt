package dev.iwut.fortress.wlan

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import dev.iwut.fortress.FortressApp
import dev.iwut.fortress.security.StrongBoxVault
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class WlanTileService : TileService() {
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var stateJob: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        stateJob?.cancel()
        stateJob = uiScope.launch {
            WlanLoginRunner.state.collect { runState ->
                renderTile(runState)
            }
        }
    }

    override fun onStopListening() {
        stateJob?.cancel()
        stateJob = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        val appContext = applicationContext
        val vault = (appContext as? FortressApp)?.vault ?: StrongBoxVault(appContext)
        val trigger = {
            WlanLoginRunner.launchConnect(appContext, vault, showToast = false)
        }
        if (isLocked) {
            unlockAndRun(trigger)
        } else {
            trigger()
        }
    }

    private fun renderTile(runState: WlanRunState) {
        val tile = qsTile ?: return
        tile.label = TILE_LABEL
        tile.subtitle = runState.subtitle
        tile.state = if (runState.isActive) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.contentDescription = "$TILE_LABEL, ${runState.subtitle}"
        tile.updateTile()
    }

    override fun onDestroy() {
        stateJob?.cancel()
        uiScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TILE_LABEL = "校园网登录"
    }
}
