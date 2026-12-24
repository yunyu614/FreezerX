package dev.freezerx.app.power

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import dev.freezerx.app.channel.ClientChannel

/** Quick Settings tile so users can pause or resume FreezerX right from the shade. */
class FreezerTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        syncTile()
    }

    override fun onClick() {
        super.onClick()
        val channel = ClientChannel.get()
        channel.updateConfig { it.copy(global = it.global.copy(masterEnabled = !it.global.masterEnabled)) }
        syncTile()
    }

    private fun syncTile() {
        val tile = qsTile ?: return
        val channel = ClientChannel.get()
        val enabled = channel.config.value.global.masterEnabled
        val frozen = channel.snapshot.value?.stats?.frozen ?: 0
        tile.state = if (enabled) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "FreezerX"
        tile.subtitle = if (enabled) "已冻 $frozen 个" else "已暂停"
        tile.updateTile()
    }
}
