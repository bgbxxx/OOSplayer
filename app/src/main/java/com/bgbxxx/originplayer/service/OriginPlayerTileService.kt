package com.bgbxxx.originplayer.service

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.bgbxxx.originplayer.R
import com.bgbxxx.originplayer.data.PlayerPrefs

class OriginPlayerTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        syncTile()
    }

    override fun onClick() {
        super.onClick()
        if (!EdgeAccessibilityService.isRunning.value) {
            openAccessibilitySettings()
            syncTile()
            return
        }
        val prefs = PlayerPrefs(this)
        prefs.update { it.copy(overlayPaused = !it.overlayPaused) }
        syncTile()
    }

    private fun openAccessibilitySettings() {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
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
        val a11yRunning = EdgeAccessibilityService.isRunning.value
        val paused = PlayerPrefs(this).read().overlayPaused

        tile.label = getString(R.string.app_name)
        tile.icon = Icon.createWithResource(this, R.drawable.ic_md3_music_note)

        when {
            !a11yRunning -> {
                tile.state = Tile.STATE_UNAVAILABLE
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
