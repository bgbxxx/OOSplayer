package com.bgbxxx.originplayer.media

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.ref.WeakReference

data class MediaSessionSnapshot(
    val packageName: String,
    val appLabel: String,
    val title: String,
    val artist: String,
    val albumArt: Bitmap?,
    val isPlaying: Boolean,
    val positionMs: Long,
    val durationMs: Long,
    val lastPositionUpdateMs: Long,
    val playbackSpeed: Float,
    val hasLikeAction: Boolean
) {
    fun currentEstimatedPositionMs(): Long {
        if (!isPlaying) {
            return if (durationMs > 0L) positionMs.coerceIn(0L, durationMs) else positionMs.coerceAtLeast(0L)
        }
        val elapsed = (SystemClock.elapsedRealtime() - lastPositionUpdateMs).coerceAtLeast(0L)
        val estimated = positionMs + (elapsed * playbackSpeed).toLong()
        return if (durationMs > 0L) estimated.coerceIn(0L, durationMs) else estimated.coerceAtLeast(0L)
    }
}

class MediaHubService : NotificationListenerService() {

    private var mediaSessionManager: MediaSessionManager? = null
    private val trackedControllers = LinkedHashMap<String, MediaController>()
    private val controllerCallbacks = LinkedHashMap<String, MediaController.Callback>()
    private val appLabelCache = HashMap<String, String>()

    private val sessionsChangedListener =
        MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
            syncControllers(controllers.orEmpty())
        }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instanceRef = WeakReference(this)

        val manager = getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
        mediaSessionManager = manager
        val component = ComponentName(this, MediaHubService::class.java)

        runCatching {
            manager?.addOnActiveSessionsChangedListener(sessionsChangedListener, component)
            val current = manager?.getActiveSessions(component).orEmpty()
            syncControllers(current)
        }
    }

    override fun onListenerDisconnected() {
        cleanupControllers()
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        cleanupControllers()
        if (instanceRef?.get() === this) instanceRef = null
        super.onDestroy()
    }

    private fun cleanupControllers() {
        runCatching {
            mediaSessionManager?.removeOnActiveSessionsChangedListener(sessionsChangedListener)
        }
        for ((pkg, controller) in trackedControllers) {
            controllerCallbacks[pkg]?.let { cb ->
                runCatching { controller.unregisterCallback(cb) }
            }
        }
        trackedControllers.clear()
        controllerCallbacks.clear()
        appLabelCache.clear()
        _sessions.value = emptyList()
    }

    private fun syncControllers(controllers: List<MediaController>) {
        val incomingByPkg = LinkedHashMap<String, MediaController>()
        for (c in controllers) {
            incomingByPkg[c.packageName] = c
        }

        val toRemove = trackedControllers.keys - incomingByPkg.keys
        for (pkg in toRemove) {
            val old = trackedControllers.remove(pkg)
            val cb = controllerCallbacks.remove(pkg)
            if (old != null && cb != null) {
                runCatching { old.unregisterCallback(cb) }
            }
        }

        for ((pkg, controller) in incomingByPkg) {
            val existing = trackedControllers[pkg]
            if (existing == null || existing.sessionToken != controller.sessionToken) {
                existing?.let { old ->
                    controllerCallbacks[pkg]?.let { cb -> runCatching { old.unregisterCallback(cb) } }
                }
                val callback = object : MediaController.Callback() {
                    override fun onMetadataChanged(metadata: MediaMetadata?) = publishSnapshots()
                    override fun onPlaybackStateChanged(state: PlaybackState?) = publishSnapshots()
                    override fun onSessionDestroyed() {
                        trackedControllers.remove(pkg)
                        controllerCallbacks.remove(pkg)
                        publishSnapshots()
                    }
                }
                trackedControllers[pkg] = controller
                controllerCallbacks[pkg] = callback
                runCatching { controller.registerCallback(callback) }
            }
        }

        publishSnapshots()
    }

    private fun publishSnapshots() {
        val snapshots = trackedControllers.values.map { controller ->
            val meta = controller.metadata
            val state = controller.playbackState
            val pkg = controller.packageName
            val art = meta?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_ART)
                ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)

            val label = resolveAppLabel(pkg)
            val title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE)
                ?.takeIf { it.isNotBlank() }
                ?: "Без названия"
            val artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST)
                ?: meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
                ?: label

            MediaSessionSnapshot(
                packageName = pkg,
                appLabel = label,
                title = title,
                artist = artist,
                albumArt = art,
                isPlaying = state?.state == PlaybackState.STATE_PLAYING,
                positionMs = state?.position ?: 0L,
                durationMs = meta?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L,
                lastPositionUpdateMs = state?.lastPositionUpdateTime ?: SystemClock.elapsedRealtime(),
                playbackSpeed = state?.playbackSpeed?.takeIf { it > 0f } ?: 1f,
                hasLikeAction = findLikeCustomAction(state) != null
            )
        }

        _sessions.value = snapshots
        val currentSelected = _selectedPackage.value
        if (currentSelected == null || snapshots.none { it.packageName == currentSelected }) {
            _selectedPackage.value = snapshots.firstOrNull { it.isPlaying }?.packageName
                ?: snapshots.firstOrNull()?.packageName
        }
    }

    private fun resolveAppLabel(packageName: String): String {
        appLabelCache[packageName]?.let { return it }
        val resolved = runCatching {
            val info = packageManager.getApplicationInfo(packageName, 0)
            packageManager.getApplicationLabel(info).toString()
        }.getOrDefault(packageName)
        appLabelCache[packageName] = resolved
        return resolved
    }

    private fun findLikeCustomAction(state: PlaybackState?): PlaybackState.CustomAction? {
        val actions = state?.customActions ?: return null
        return actions.firstOrNull { act ->
            val key = "${act.action} ${act.name}".lowercase()
            key.contains("like") ||
                key.contains("fav") ||
                key.contains("heart") ||
                key.contains("love") ||
                key.contains("нрав") ||
                key.contains("лайк")
        }
    }

    private fun activeController(packageName: String? = null): MediaController? {
        val pkg = packageName ?: _selectedPackage.value ?: return trackedControllers.values.firstOrNull()
        return trackedControllers[pkg] ?: trackedControllers.values.firstOrNull()
    }

    companion object {
        private var instanceRef: WeakReference<MediaHubService>? = null

        private val _sessions = MutableStateFlow<List<MediaSessionSnapshot>>(emptyList())
        val sessions: StateFlow<List<MediaSessionSnapshot>> = _sessions.asStateFlow()

        private val _selectedPackage = MutableStateFlow<String?>(null)
        val selectedPackage: StateFlow<String?> = _selectedPackage.asStateFlow()

        fun cycleSession() {
            val list = _sessions.value
            if (list.size <= 1) return
            val idx = list.indexOfFirst { it.packageName == _selectedPackage.value }
            val next = list[(idx + 1) % list.size]
            _selectedPackage.value = next.packageName
        }

        fun togglePlayPause(packageName: String? = null) {
            val controller = instanceRef?.get()?.activeController(packageName) ?: return
            val playing = controller.playbackState?.state == PlaybackState.STATE_PLAYING
            if (playing) controller.transportControls.pause()
            else controller.transportControls.play()
        }

        fun skipNext(packageName: String? = null) {
            instanceRef?.get()?.activeController(packageName)?.transportControls?.skipToNext()
        }

        fun skipPrevious(packageName: String? = null) {
            instanceRef?.get()?.activeController(packageName)?.transportControls?.skipToPrevious()
        }

        fun seekTo(positionMs: Long, packageName: String? = null) {
            instanceRef?.get()?.activeController(packageName)?.transportControls?.seekTo(positionMs)
        }

        fun triggerLike(packageName: String? = null): Boolean {
            val svc = instanceRef?.get() ?: return false
            val controller = svc.activeController(packageName) ?: return false
            val action = svc.findLikeCustomAction(controller.playbackState) ?: return false
            controller.transportControls.sendCustomAction(action, action.extras)
            return true
        }
    }
}
