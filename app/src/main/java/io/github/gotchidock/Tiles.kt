package io.github.gotchidock

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** Quick Settings tile: open the app and start the link. */
class OpenTile : TileService() {
    override fun onClick() {
        super.onClick()
        DockService.start(this)
        val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE))
        } else {
            @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
            startActivityAndCollapse(intent)
        }
    }
}

/** Quick Settings tile: turn the background link on or off without opening the app. */
class LinkTile : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        refresh()
    }

    override fun onClick() {
        super.onClick()
        if (dock.store.saved.value.settings.enabled) DockService.stop(this) else DockService.start(this)
        refresh()
    }

    private fun refresh() {
        val tile = qsTile ?: return
        tile.state = if (dock.store.saved.value.settings.enabled) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.updateTile()
    }
}

/** Quick Settings tile: restart pwnagotchi on the connected Pi. It is inert with no Pi. */
class RestartTile : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        refresh()
    }

    override fun onClick() {
        super.onClick()
        if (connected()) dock.commandAsync("restart_auto")
        refresh()
    }

    /** A Pi is reachable only when the current device is among the connected ones. */
    private fun connected(): Boolean {
        val id = dock.store.saved.value.device?.id ?: return false
        return dock.live.value.pis.containsKey(id)
    }

    private fun refresh() {
        val tile = qsTile ?: return
        tile.state = if (connected()) Tile.STATE_INACTIVE else Tile.STATE_UNAVAILABLE
        tile.updateTile()
    }
}
