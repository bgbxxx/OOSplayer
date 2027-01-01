package com.bgbxxx.originplayer.media

import android.app.ActivityOptions
import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.media.MediaMetadata
import android.media.Rating
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.bgbxxx.originplayer.R
import com.bgbxxx.originplayer.data.MediaAppFilterMode
import com.bgbxxx.originplayer.data.PlayerPrefs
import com.bgbxxx.originplayer.data.PlayerSettings
import com.bgbxxx.originplayer.overlay.OverlayHostCoordinator
import com.bgbxxx.originplayer.theme.PlayerThemeResolver
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.ref.WeakReference
import java.util.Locale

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
    val hasLikeAction: Boolean,
    val isLiked: Boolean
) {
    fun currentEstimatedPositionMs(): Long {
        // Guard against PLAYBACK_POSITION_UNKNOWN (-1) and uninitialized lastPositionUpdateTime (0L),
        // which otherwise extrapolates SystemClock.elapsedRealtime() (device uptime) as track time.
        if (positionMs < 0L) return -1L
        if (!isPlaying) {
            return if (durationMs > 0L) positionMs.coerceIn(0L, durationMs) else positionMs.coerceAtLeast(0L)
        }
        if (lastPositionUpdateMs <= 0L) {
            if (positionMs == 0L && durationMs <= 0L) return -1L
            return if (durationMs > 0L) positionMs.coerceIn(0L, durationMs) else positionMs.coerceAtLeast(0L)
        }
        val elapsed = (SystemClock.elapsedRealtime() - lastPositionUpdateMs).coerceAtLeast(0L)
        val estimated = positionMs + (elapsed * playbackSpeed).toLong()
        return if (durationMs > 0L) estimated.coerceIn(0L, durationMs) else estimated.coerceAtLeast(0L)
    }
}

class MediaHubService : NotificationListenerService() {

    private data class LikeCandidates(
        val notificationAction: Notification.Action?,
        val customAction: PlaybackState.CustomAction?,
        val ratingType: Int?,
        val isLiked: Boolean
    ) {
        val available: Boolean
            get() = notificationAction != null || customAction != null || ratingType != null
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var playerPrefs: PlayerPrefs? = null
    private var mediaSessionManager: MediaSessionManager? = null
    private val trackedControllers = LinkedHashMap<String, MediaController>()
    private val controllerCallbacks = LinkedHashMap<String, MediaController.Callback>()
    private val appLabelCache = HashMap<String, String>()
    private val debouncedPublishRunnable = Runnable { publishSnapshots() }

    private val sessionsChangedListener =
        MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
            syncControllers(controllers.orEmpty())
        }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instanceRef = WeakReference(this)
        playerPrefs = PlayerPrefs(applicationContext)
        _isConnected.value = true

        val manager = getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
        mediaSessionManager = manager
        val component = ComponentName(this, MediaHubService::class.java)

        runCatching {
            manager?.addOnActiveSessionsChangedListener(sessionsChangedListener, component, mainHandler)
            val current = manager?.getActiveSessions(component).orEmpty()
            syncControllers(current)
        }
        OverlayHostCoordinator.onMediaServiceConnected(this)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        OverlayHostCoordinator.onConfigurationChanged(newConfig)
    }

    private fun isRelevantMediaNotification(sbn: StatusBarNotification?): Boolean {
        val notif = sbn?.notification ?: return false
        return isMediaStyleNotification(notif) || extractMediaSessionToken(notif) != null
    }

    private fun scheduleDebouncedPublish() {
        mainHandler.removeCallbacks(debouncedPublishRunnable)
        mainHandler.postDelayed(debouncedPublishRunnable, NOTIF_PUBLISH_DEBOUNCE_MS)
    }

    private fun isPackageAllowed(packageName: String, settings: PlayerSettings): Boolean {
        return when (settings.mediaAppFilterMode) {
            MediaAppFilterMode.ALL -> true
            MediaAppFilterMode.ALLOWLIST -> packageName in settings.filteredMediaPackages
            MediaAppFilterMode.BLOCKLIST -> packageName !in settings.filteredMediaPackages
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val pkg = sbn?.packageName ?: return
        val settings = playerPrefs?.read() ?: return
        if (pkg in trackedControllers && isPackageAllowed(pkg, settings) && isRelevantMediaNotification(sbn)) {
            scheduleDebouncedPublish()
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val pkg = sbn?.packageName ?: return
        val settings = playerPrefs?.read() ?: return
        if (pkg in trackedControllers && isPackageAllowed(pkg, settings) && isRelevantMediaNotification(sbn)) {
            scheduleDebouncedPublish()
        }
    }

    override fun onListenerDisconnected() {
        _isConnected.value = false
        OverlayHostCoordinator.onMediaServiceDisconnected(this)
        cleanupControllers()
        if (instanceRef?.get() === this) instanceRef = null
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        _isConnected.value = false
        OverlayHostCoordinator.onMediaServiceDisconnected(this)
        cleanupControllers()
        if (instanceRef?.get() === this) instanceRef = null
        super.onDestroy()
    }

    private fun cleanupControllers() {
        mainHandler.removeCallbacks(debouncedPublishRunnable)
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
        _selectedPackage.value = null
    }

    private fun syncControllers(controllers: List<MediaController>) {
        // Preserve first (highest-priority) session per package when an app exposes multiple sessions
        val incomingByPkg = LinkedHashMap<String, MediaController>()
        for (c in controllers) {
            incomingByPkg.putIfAbsent(c.packageName, c)
        }
        if (incomingByPkg.isNotEmpty()) {
            val prevSeen = _seenPackages.value
            val merged = prevSeen + incomingByPkg.keys
            if (merged.size != prevSeen.size) {
                _seenPackages.value = merged
            }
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
                runCatching { controller.registerCallback(callback, mainHandler) }
            }
        }

        publishSnapshots()
    }

    private fun publishSnapshots() {
        val untitled = getString(R.string.media_untitled)
        val filterSettings = playerPrefs?.read() ?: PlayerPrefs(applicationContext).read()
        val snapshots = trackedControllers.values
            .filter { isPackageAllowed(it.packageName, filterSettings) }
            .map { controller ->
                val meta = controller.metadata
                val state = controller.playbackState
                val pkg = controller.packageName
                val art = meta?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                    ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_ART)
                    ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)

                val label = resolveAppLabel(pkg)
                val title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE)
                    ?.takeIf { it.isNotBlank() }
                    ?: untitled
                val artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST)
                    ?: meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
                    ?: label

                val likeCandidates = resolveLikeCandidates(controller)
                val rawPosition = state?.position ?: PlaybackState.PLAYBACK_POSITION_UNKNOWN
                val safePosition = if (rawPosition >= 0L) rawPosition else PlaybackState.PLAYBACK_POSITION_UNKNOWN
                val rawDuration = meta?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
                val safeDuration = if (rawDuration > 0L) rawDuration else 0L
                val rawUpdateTime = state?.lastPositionUpdateTime ?: 0L
                val safeUpdateTime = if (rawUpdateTime > 0L) rawUpdateTime else 0L

                MediaSessionSnapshot(
                    packageName = pkg,
                    appLabel = label,
                    title = title,
                    artist = artist,
                    albumArt = art,
                    isPlaying = state?.state == PlaybackState.STATE_PLAYING,
                    positionMs = safePosition,
                    durationMs = safeDuration,
                    lastPositionUpdateMs = safeUpdateTime,
                    playbackSpeed = state?.playbackSpeed?.takeIf { it > 0f } ?: 1f,
                    hasLikeAction = likeCandidates.available,
                    isLiked = likeCandidates.isLiked
                )
            }

        _sessions.value = snapshots
        val currentSelected = _selectedPackage.value
        val selectedSnapshot = snapshots.firstOrNull { it.packageName == currentSelected }
        val activePlaying = snapshots.firstOrNull { it.isPlaying }
        if (selectedSnapshot == null) {
            _selectedPackage.value = activePlaying?.packageName ?: snapshots.firstOrNull()?.packageName
        } else if (!selectedSnapshot.isPlaying && activePlaying != null) {
            // Auto-follow whichever player starts playing when the currently selected one is paused
            _selectedPackage.value = activePlaying.packageName
        }

        prewarmSessionAssets(snapshots)
    }

    private fun prewarmSessionAssets(snapshots: List<MediaSessionSnapshot>) {
        if (snapshots.isEmpty()) return
        val appCtx = applicationContext
        val targets = snapshots.take(3).map { it.packageName to it.albumArt }
        runCatching {
            assetPrewarmExecutor.execute {
                for ((pkg, art) in targets) {
                    runCatching { getAppIcon(appCtx, pkg) }
                    if (art != null && !art.isRecycled) {
                        runCatching { PlayerThemeResolver.prewarmAlbumArt(art) }
                    }
                }
            }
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

    private fun resolveLikeCandidates(controller: MediaController): LikeCandidates {
        val state = controller.playbackState
        val meta = controller.metadata

        val notifAction = findLikeNotificationAction(controller)
        val customAction = findLikeCustomAction(state)

        val actionsMask = state?.actions ?: 0L
        val ratingType = runCatching { controller.ratingType }.getOrDefault(Rating.RATING_NONE)
        val validRatingType = if ((actionsMask and PlaybackState.ACTION_SET_RATING) != 0L &&
            (ratingType == Rating.RATING_HEART || ratingType == Rating.RATING_THUMB_UP_DOWN)
        ) {
            ratingType
        } else {
            null
        }

        val notifKey = notifAction?.title?.toString().orEmpty().lowercase(Locale.ROOT)
        val customKey = customAction?.let { "${it.action} ${it.name}".lowercase(Locale.ROOT) }.orEmpty()

        val liked = readLikedFromMetadata(meta)
            ?: readLikedFromExtrasSafe(notifAction?.extras)
            ?: readLikedFromExtrasSafe(customAction?.extras)
            ?: inferLikedFromKey(notifKey.ifBlank { customKey })
            ?: false

        return LikeCandidates(
            notificationAction = notifAction,
            customAction = customAction,
            ratingType = validRatingType,
            isLiked = liked
        )
    }

    private fun findLikeCustomAction(state: PlaybackState?): PlaybackState.CustomAction? {
        val actions = state?.customActions ?: return null
        return actions.firstOrNull { act ->
            val key = "${act.action} ${act.name}".lowercase(Locale.ROOT)
            isLikeActionKey(key)
        }
    }

    private fun findLikeNotificationAction(controller: MediaController): Notification.Action? {
        val notifications = runCatching { activeNotifications }.getOrNull() ?: return null
        val targetToken = controller.sessionToken
        val targetPkg = controller.packageName

        var fallbackMatch: Notification? = null
        var exactMatch: Notification? = null

        for (sbn in notifications) {
            val n = sbn.notification ?: continue
            val token = extractMediaSessionToken(n)
            if (token != null && token == targetToken) {
                exactMatch = n
                break
            }
            if (sbn.packageName == targetPkg && (token != null || isMediaStyleNotification(n))) {
                fallbackMatch = n
            }
        }

        val notif = exactMatch ?: fallbackMatch ?: return null
        val actions = notif.actions ?: return null
        return actions.firstOrNull { act ->
            if (act.actionIntent == null) return@firstOrNull false
            val title = act.title?.toString().orEmpty().lowercase(Locale.ROOT)
            isLikeActionKey(title)
        }
    }

    private fun extractMediaSessionToken(notification: Notification): MediaSession.Token? {
        val extras = notification.extras ?: return null
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                extras.getParcelable(Notification.EXTRA_MEDIA_SESSION, MediaSession.Token::class.java)
            } else {
                @Suppress("DEPRECATION")
                extras.getParcelable(Notification.EXTRA_MEDIA_SESSION)
            }
        }.getOrNull()
    }

    private fun isMediaStyleNotification(notification: Notification): Boolean {
        val template = notification.extras?.getString(Notification.EXTRA_TEMPLATE).orEmpty()
        return template.contains("MediaStyle", ignoreCase = true)
    }

    private fun readLikedFromMetadata(meta: MediaMetadata?): Boolean? {
        if (meta == null) return null
        val rating = runCatching {
            meta.getRating(MediaMetadata.METADATA_KEY_USER_RATING)
                ?: meta.getRating(MediaMetadata.METADATA_KEY_RATING)
        }.getOrNull() ?: return null
        if (!rating.isRated) return false
        return when (rating.ratingStyle) {
            Rating.RATING_HEART -> rating.hasHeart()
            Rating.RATING_THUMB_UP_DOWN -> rating.isThumbUp()
            else -> null
        }
    }

    private fun readLikedFromExtrasSafe(extras: Bundle?): Boolean? {
        if (extras == null) return null
        return runCatching {
            for (k in LIKED_EXTRA_KEYS) {
                if (extras.containsKey(k)) {
                    return@runCatching extras.getBoolean(k, false)
                }
            }
            null
        }.getOrNull()
    }

    private fun isLikeActionKey(key: String): Boolean {
        if (key.isBlank()) return false
        if (DISLIKE_KEYWORDS.any { key.contains(it) }) return false
        return LIKE_KEYWORDS.any { key.contains(it) }
    }

    private fun inferLikedFromKey(key: String): Boolean? {
        if (key.isBlank()) return null
        if (UNLIKED_STATE_KEYWORDS.any { key.contains(it) }) return false
        if (LIKED_STATE_KEYWORDS.any { key.contains(it) }) return true
        return null
    }

    private fun performLike(controller: MediaController): Boolean {
        val candidates = resolveLikeCandidates(controller)
        if (!candidates.available) return false

        candidates.notificationAction?.actionIntent?.let { pi ->
            val sent = runCatching { pi.send() }.isSuccess
            if (sent) return true
        }

        candidates.customAction?.let { custom ->
            val sent = runCatching {
                controller.transportControls.sendCustomAction(custom, custom.extras)
            }.isSuccess
            if (sent) return true
        }

        candidates.ratingType?.let { type ->
            val nextRating = when (type) {
                Rating.RATING_THUMB_UP_DOWN -> Rating.newThumbRating(!candidates.isLiked)
                else -> Rating.newHeartRating(!candidates.isLiked)
            }
            return runCatching {
                controller.transportControls.setRating(nextRating)
            }.isSuccess
        }

        return false
    }

    private fun activeController(packageName: String? = null): MediaController? {
        val settings = playerPrefs?.read() ?: PlayerPrefs(applicationContext).read()
        val allowed = trackedControllers.values.filter { isPackageAllowed(it.packageName, settings) }
        val pkg = packageName ?: _selectedPackage.value ?: return allowed.firstOrNull()
        return allowed.firstOrNull { it.packageName == pkg } ?: allowed.firstOrNull()
    }

    companion object {
        private val DISLIKE_KEYWORDS = listOf(
            "dislike",
            "дизлайк",
            "не нрав",
            "thumb_down",
            "thumbs_down",
            "thumbdown",
            "downvote",
            "ban",
            "block"
        )

        private val LIKE_KEYWORDS = listOf(
            "like",
            "fav",
            "heart",
            "love",
            "thumb_up",
            "thumbs_up",
            "thumbup",
            "star",
            "нрав",
            "лайк",
            "избр",
            "любим",
            "сердц"
        )

        private val UNLIKED_STATE_KEYWORDS = listOf(
            "добав",
            "add to",
            "add_to",
            "add_like",
            "add_fav",
            "поставить лайк",
            "save to",
            "сохранить"
        )

        private val LIKED_STATE_KEYWORDS = listOf(
            "unlike",
            "unfav",
            "unheart",
            "unlove",
            "remove_like",
            "remove_fav",
            "remove_from",
            "remove from",
            "favorited",
            "favourited",
            "in_favorites",
            "already_liked",
            "убрать",
            "удалить"
        )

        private val LIKED_EXTRA_KEYS = listOf(
            "liked",
            "is_liked",
            "isLiked",
            "favorite",
            "is_favorite",
            "isFavorite"
        )

        private const val NOTIF_PUBLISH_DEBOUNCE_MS = 80L
        private val assetPrewarmExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "OriginPlayer-AssetPrewarm").apply {
                priority = Thread.NORM_PRIORITY - 1
                isDaemon = true
            }
        }
        private var instanceRef: WeakReference<MediaHubService>? = null
        private val appIconCache = LinkedHashMap<String, Drawable>(16, 0.75f, true)

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        private val _sessions = MutableStateFlow<List<MediaSessionSnapshot>>(emptyList())
        val sessions: StateFlow<List<MediaSessionSnapshot>> = _sessions.asStateFlow()

        private val _selectedPackage = MutableStateFlow<String?>(null)
        val selectedPackage: StateFlow<String?> = _selectedPackage.asStateFlow()

        private val _seenPackages = MutableStateFlow<Set<String>>(emptySet())
        val seenPackages: StateFlow<Set<String>> = _seenPackages.asStateFlow()

        fun refreshFilter() {
            val svc = instanceRef?.get() ?: return
            svc.mainHandler.post { svc.publishSnapshots() }
        }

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
            return svc.performLike(controller)
        }

        private fun renderCleanButtonAppIcon(context: Context, raw: Drawable): Drawable {
            if (raw !is AdaptiveIconDrawable) return raw
            return runCatching {
                val iconCopy = (raw.constantState?.newDrawable(context.resources)?.mutate() as? AdaptiveIconDrawable) ?: raw
                val size = (128 * context.resources.displayMetrics.density / 3f).toInt().coerceIn(96, 160)
                val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bmp)
                // Standard Android adaptive icon viewport is 72dp inside 108dp canvas (1.5x scale)
                val pad = (size * 0.25f).toInt()
                iconCopy.background?.mutate()?.let { bg ->
                    bg.setBounds(-pad, -pad, size + pad, size + pad)
                    bg.draw(canvas)
                }
                iconCopy.foreground?.mutate()?.let { fg ->
                    fg.setBounds(-pad, -pad, size + pad, size + pad)
                    fg.draw(canvas)
                }
                BitmapDrawable(context.resources, bmp)
            }.getOrDefault(raw)
        }

        fun getAppIcon(context: Context, packageName: String?): Drawable? {
            if (packageName.isNullOrBlank()) return null
            synchronized(appIconCache) {
                appIconCache[packageName]?.let { return it }
            }
            val raw = runCatching {
                context.applicationContext.packageManager.getApplicationIcon(packageName)
            }.getOrNull() ?: return null
            val loaded = renderCleanButtonAppIcon(context.applicationContext, raw)
            synchronized(appIconCache) {
                if (appIconCache.size >= 24) {
                    val firstKey = appIconCache.keys.firstOrNull()
                    if (firstKey != null) appIconCache.remove(firstKey)
                }
                appIconCache[packageName] = loaded
            }
            return loaded
        }

        fun openPlayerApp(context: Context, packageName: String? = null): Boolean {
            val controller = instanceRef?.get()?.activeController(packageName)
            val sessionPi = controller?.sessionActivity
            if (sessionPi != null) {
                val openedViaSession = runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        val opts = ActivityOptions.makeBasic()
                            .setPendingIntentBackgroundActivityStartMode(
                                ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                            )
                            .toBundle()
                        sessionPi.send(context, 0, null, null, null, null, opts)
                    } else {
                        sessionPi.send()
                    }
                }.isSuccess
                if (openedViaSession) return true
            }

            val pkg = packageName ?: controller?.packageName ?: _selectedPackage.value ?: return false
            val launchIntent = context.packageManager.getLaunchIntentForPackage(pkg)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            } ?: return false
            return runCatching { context.startActivity(launchIntent) }.isSuccess
        }
    }
}
