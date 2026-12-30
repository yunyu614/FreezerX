package dev.freezerx.app.power

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import dev.freezerx.app.channel.ClientChannel

/** Quick Settings tile so users can pause or resume FreezerX right from the shade. */
class FreezerTileService : TileService() {

    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val snapshotListener: () -> Unit = {
        mainHandler.post { syncTile() }
    }

    override fun onStartListening() {
        super.onStartListening()
        dev.freezerx.app.root.RootFreezerController.get(this).startAsync()
        ClientChannel.get().addSnapshotListener(snapshotListener)
        syncTile()
    }

    override fun onStopListening() {
        ClientChannel.get().removeSnapshotListener(snapshotListener)
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        val action = Runnable {
            val ctrl = dev.freezerx.app.root.RootFreezerController.get(this)
            ctrl.startAsync()
            val channel = ClientChannel.get()
            val nextEnabled = !channel.config.value.global.masterEnabled
            channel.updateConfig { it.copy(global = it.global.copy(masterEnabled = nextEnabled)) }
            if (!nextEnabled) {
                ctrl.thawAll()
            }
            syncTile()
        }
        if (isLocked) unlockAndRun(action) else action.run()
    }

    private fun syncTile() {
        val tile = qsTile ?: return
        val channel = ClientChannel.get()
        val enabled = channel.config.value.global.masterEnabled
        val snap = channel.snapshot.value
        tile.state = if (enabled) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "FreezerX"
        tile.subtitle = when {
            !enabled -> "已暂停"
            snap == null -> "守护中"
            else -> "已冻 ${snap.stats.frozen} 个"
        }
        tile.updateTile()
    }
}
