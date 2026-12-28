package com.requiemsystems.tgwsproxy

import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class ProxyTileService : TileService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var listenJob: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        listenJob?.cancel()
        listenJob = scope.launch {
            val activePortFlow = ProxyService.liveMetrics
                .map { it.activePort }
                .distinctUntilChanged()
            combine(ProxyService.isRunning, activePortFlow) { running, port ->
                running to port
            }.collectLatest { (isRunning, port) ->
                renderTile(
                    overrideState = if (isRunning) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE,
                    activePort = port
                )
            }
        }
        renderTile()
    }

    override fun onStopListening() {
        listenJob?.cancel()
        listenJob = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()

        val toggleAction: () -> Unit = {
            scope.launch {
                val wasRunning = ProxyService.isRunning.value
                if (wasRunning) {
                    renderTile(Tile.STATE_INACTIVE)
                    ProxyController.stop(this@ProxyTileService)
                } else {
                    val started = ProxyController.startFromSavedSettings(
                        context = this@ProxyTileService,
                        showInvalidPortToast = true
                    )
                    renderTile(if (started) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE)
                }
            }
        }

        if (isLocked) {
            unlockAndRun(toggleAction)
        } else {
            toggleAction()
        }
    }

    override fun onDestroy() {
        listenJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    private fun renderTile(overrideState: Int? = null, activePort: Int = ProxyService.liveMetrics.value.activePort) {
        qsTile?.apply {
            label = getString(R.string.app_name)
            icon = Icon.createWithResource(this@ProxyTileService, R.drawable.ic_qs_proxy)
            state = overrideState ?: if (ProxyService.isRunning.value) {
                Tile.STATE_ACTIVE
            } else {
                Tile.STATE_INACTIVE
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                subtitle = if (state == Tile.STATE_ACTIVE) {
                    getString(R.string.tile_connected_port, activePort)
                } else {
                    getString(R.string.tile_disconnected)
                }
            }
            contentDescription = label
            updateTile()
        }
    }

    companion object {
        fun requestSync(context: Context) {
            runCatching {
                requestListeningState(context, ComponentName(context, ProxyTileService::class.java))
            }
        }
    }
}
