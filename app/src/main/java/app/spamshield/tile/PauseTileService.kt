package app.spamshield.tile

import android.content.ComponentName
import android.content.Context
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.text.format.DateFormat
import app.spamshield.SpamShieldApp
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** "Spam Shield" in Quick Settings: on while protecting, off while paused. Tap to pause for an hour or resume. */
class PauseTileService : TileService() {

    override fun onStartListening() = refresh()

    override fun onClick() {
        val app = SpamShieldApp.get(this)
        app.scope.launch {
            val now = System.currentTimeMillis()
            val paused = app.settings.current().isPaused(now)
            app.settings.setPausedUntil(if (paused) 0L else now + TILE_PAUSE_MINUTES * 60_000L)
            refresh()
        }
    }

    private fun refresh() {
        val app = SpamShieldApp.get(this)
        app.scope.launch {
            val until = app.settings.current().pausedUntil
            withContext(Dispatchers.Main) { render(until) }
        }
    }

    private fun render(pausedUntil: Long) {
        val tile = qsTile ?: return
        val paused = pausedUntil > System.currentTimeMillis()
        tile.label = "Spam Shield"
        tile.state = if (paused) Tile.STATE_INACTIVE else Tile.STATE_ACTIVE
        tile.subtitle = if (paused) "Paused until ${PauseText.time(this, pausedUntil)}" else "On"
        tile.updateTile()
    }

    companion object {
        const val TILE_PAUSE_MINUTES = 60

        /** Asks Android to redraw the tile, e.g. after pausing or resuming from the app. */
        fun requestUpdate(context: Context) {
            runCatching {
                requestListeningState(context, ComponentName(context, PauseTileService::class.java))
            }
        }
    }
}

object PauseText {
    /** "5:30 PM" or "17:30", following the phone's 12/24-hour setting. */
    fun time(context: Context, millis: Long): String = DateFormat.getTimeFormat(context).format(Date(millis))
}
