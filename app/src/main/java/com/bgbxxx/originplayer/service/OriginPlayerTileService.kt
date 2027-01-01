package com.bgbxxx.originplayer.service

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.bgbxxx.originplayer.R
import com.bgbxxx.originplayer.data.PlayerPrefs
import com.bgbxxx.originplayer.overlay.OverlayHostCoordinator
import com.bgbxxx.originplayer.ui.MainActivity

class OriginPlayerTileService : TileService() {

    private val prefs: PlayerPrefs by lazy { PlayerPrefs(applicationContext) }

    override fun onStartListening() {
        super.onStartListening()
        OverlayHostCoordinator.reconcile(this)
        syncTile()
    }

    override fun onClick() {
        super.onClick()
        if (!OverlayHostCoordinator.isHostActive.value) {
            openAppSettings()
            syncTile()
            return
        }
        prefs.update { it.copy(overlayPaused = !it.overlayPaused) }
        syncTile()
    }

    private fun openAppSettings() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pi = PendingIntent.getActivity(
                    this,
                    0,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                startActivityAndCollapse(pi)
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }
        }
    }

    private fun syncTile() {
        val tile = qsTile ?: return
        val hostActive = OverlayHostCoordinator.isHostActive.value
        val paused = prefs.read().overlayPaused

        tile.label = getString(R.string.app_name)
        tile.icon = Icon.createWithResource(this, R.drawable.ic_md3_music_note)

        when {
            !hostActive -> {
                // Keep tile clickable (STATE_INACTIVE instead of STATE_UNAVAILABLE) so tap opens settings
                tile.state = Tile.STATE_INACTIVE
                tile.subtitle = getString(R.string.qs_tile_disabled)
            }
            paused -> {
                tile.state = Tile.STATE_INACTIVE
                tile.subtitle = getString(R.string.qs_tile_paused)
            }
            else -> {
                tile.state = Tile.STATE_ACTIVE
                tile.subtitle = getString(R.string.qs_tile_active)
            }
        }
        tile.updateTile()
    }

    companion object {
        fun requestTileRefresh(context: Context) {
            runCatching {
                requestListeningState(
                    context.applicationContext,
                    ComponentName(context.applicationContext, OriginPlayerTileService::class.java)
                )
            }
        }
    }
}
