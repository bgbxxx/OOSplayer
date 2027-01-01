package com.bgbxxx.originplayer.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.service.notification.NotificationListenerService
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.core.graphics.ColorUtils
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bgbxxx.originplayer.BuildConfig
import com.bgbxxx.originplayer.R
import com.bgbxxx.originplayer.data.BlurFallbackMode
import com.bgbxxx.originplayer.data.EdgeSide
import com.bgbxxx.originplayer.data.EdgeTriggerVisibility
import com.bgbxxx.originplayer.data.MediaAppFilterMode
import com.bgbxxx.originplayer.data.PlayerCardStyle
import com.bgbxxx.originplayer.data.PlayerPrefs
import com.bgbxxx.originplayer.data.PlayerSettings
import com.bgbxxx.originplayer.media.MediaHubService
import com.bgbxxx.originplayer.media.MediaSessionSnapshot
import com.bgbxxx.originplayer.overlay.OverlayHostCoordinator
import com.bgbxxx.originplayer.overlay.OverlayPreviewBus
import com.bgbxxx.originplayer.overlay.OverlayWindowManager
import com.bgbxxx.originplayer.overlay.PlayerOverlayGeometry
import com.bgbxxx.originplayer.service.EdgeAccessibilityService
import com.bgbxxx.originplayer.theme.ColorSourceMode
import com.bgbxxx.originplayer.theme.CustomColorConfig
import com.bgbxxx.originplayer.theme.PlayerThemeResolver
import com.bgbxxx.originplayer.updater.AppUpdater
import com.bgbxxx.originplayer.updater.ReleaseInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.Collator
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {

    private lateinit var prefs: PlayerPrefs

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        window.isNavigationBarContrastEnforced = false
        prefs = PlayerPrefs(this)

        setContent {
            OriginPlayerSettingsScreen(prefs = prefs)
        }
    }
}

private data class PermissionState(
    val notificationAccessGranted: Boolean,
    val notificationEnabledInSettings: Boolean,
    val accessibilityGranted: Boolean,
    val accessibilityEnabledInSettings: Boolean,
    val overlayAccessGranted: Boolean,
    val batteryUnrestricted: Boolean
)

private fun isPackageEnabledInSecureList(flattenedList: String, packageName: String): Boolean {
    if (flattenedList.isBlank()) return false
    return flattenedList.split(':').any { entry ->
        val trimmed = entry.trim()
        if (trimmed.isEmpty()) return@any false
        ComponentName.unflattenFromString(trimmed)?.packageName == packageName ||
            trimmed.startsWith("$packageName/")
    }
}

private fun readPermissionState(context: Context): PermissionState {
    val pkg = context.packageName
    val listeners = Settings.Secure.getString(
        context.contentResolver,
        "enabled_notification_listeners"
    ).orEmpty()
    val accessibility = Settings.Secure.getString(
        context.contentResolver,
        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
    ).orEmpty()
    val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    val notifInSettings = isPackageEnabledInSecureList(listeners, pkg)
    return PermissionState(
        notificationAccessGranted = MediaHubService.isConnected.value,
        notificationEnabledInSettings = notifInSettings,
        accessibilityGranted = EdgeAccessibilityService.isRunning.value,
        accessibilityEnabledInSettings = isPackageEnabledInSecureList(accessibility, pkg),
        overlayAccessGranted = Settings.canDrawOverlays(context),
        batteryUnrestricted = pm?.isIgnoringBatteryOptimizations(pkg) == true
    )
}

private fun openSettingsWithFallback(context: Context, intent: Intent) {
    val opened = runCatching { context.startActivity(intent) }.isSuccess
    if (!opened) {
        runCatching {
            context.startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:${context.packageName}")
                )
            )
        }
    }
}

@Composable
private fun OriginPlayerSettingsScreen(prefs: PlayerPrefs) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val settings by prefs.settings.collectAsStateWithLifecycle()
    val sessions by MediaHubService.sessions.collectAsStateWithLifecycle()
    val selectedPkg by MediaHubService.selectedPackage.collectAsStateWithLifecycle()
    val seenMediaPackages by MediaHubService.seenPackages.collectAsStateWithLifecycle()
    val mediaConnected by MediaHubService.isConnected.collectAsStateWithLifecycle()
    val a11yRunning by EdgeAccessibilityService.isRunning.collectAsStateWithLifecycle()
    val overlayHostActive by OverlayHostCoordinator.isHostActive.collectAsStateWithLifecycle()
    val keyboardVisible by EdgeAccessibilityService.isKeyboardVisible.collectAsStateWithLifecycle()
    val triggerAttached by OverlayWindowManager.triggerAttached.collectAsStateWithLifecycle()
    val crossWindowBlurEnabled by OverlayWindowManager.crossWindowBlurEnabled.collectAsStateWithLifecycle()
    val overlayError by OverlayWindowManager.lastError.collectAsStateWithLifecycle()
    val previewState by OverlayPreviewBus.state.collectAsStateWithLifecycle()

    val coroutineScope = rememberCoroutineScope()
    var permissions by remember { mutableStateOf(readPermissionState(context)) }
    var themeRefreshTick by remember { mutableIntStateOf(0) }
    var updateUiState by remember { mutableStateOf<UpdateUiState>(UpdateUiState.Idle) }
    var showAppPickerDialog by remember { mutableStateOf(false) }

    fun triggerUpdateCheck(forceRefresh: Boolean) {
        if (updateUiState is UpdateUiState.Checking) return
        updateUiState = UpdateUiState.Checking
        coroutineScope.launch {
            val result = AppUpdater.checkLatestRelease(context, forceRefresh = forceRefresh)
            updateUiState = result.fold(
                onSuccess = { release ->
                    if (release.isUpdateAvailable) UpdateUiState.Available(release)
                    else UpdateUiState.UpToDate(release)
                },
                onFailure = { err ->
                    UpdateUiState.Error(err.message ?: context.getString(R.string.updates_err_check))
                }
            )
        }
    }

    fun openReleaseDownload(release: ReleaseInfo) {
        AppUpdater.openReleaseDownload(context, release).onFailure { err ->
            updateUiState = UpdateUiState.Error(err.message ?: context.getString(R.string.updates_err_open))
        }
    }

    LaunchedEffect(Unit) {
        triggerUpdateCheck(forceRefresh = false)
    }

    LaunchedEffect(a11yRunning, mediaConnected) {
        permissions = readPermissionState(context)
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    val state = readPermissionState(context)
                    permissions = state
                    if (state.notificationEnabledInSettings && !state.notificationAccessGranted) {
                        runCatching {
                            NotificationListenerService.requestRebind(
                                ComponentName(context.applicationContext, MediaHubService::class.java)
                            )
                        }
                    }
                    OverlayHostCoordinator.reconcile(context)
                    themeRefreshTick++
                }
                Lifecycle.Event.ON_STOP -> OverlayPreviewBus.clearAllPreviews()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        permissions = readPermissionState(context)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            OverlayPreviewBus.clearAllPreviews()
        }
    }

    val activeSession = sessions.firstOrNull { it.packageName == selectedPkg } ?: sessions.firstOrNull()
    // Settings UI is always locked to system wallpaper (Material You), independent of player track/mode
    val settingsPalette = remember(themeRefreshTick) {
        PlayerThemeResolver.resolve(
            context = context,
            mode = ColorSourceMode.WALLPAPER,
            albumArt = null,
            custom = CustomColorConfig(
                accentArgb = 0xFFF9B4C7.toInt(),
                surfaceArgb = 0xFF181316.toInt()
            )
        )
    }

    val accent = Color(settingsPalette.accentArgb)
    val onAccent = Color(settingsPalette.onAccentArgb)
    val opaqueIsland = ColorUtils.setAlphaComponent(settingsPalette.surfaceIslandArgb, 255)
    val opaquePill = ColorUtils.setAlphaComponent(settingsPalette.surfacePillArgb, 255)
    val bg = Color(ColorUtils.blendARGB(opaqueIsland, android.graphics.Color.BLACK, 0.38f))
    val cardBg = Color(opaqueIsland)
    val surfaceVariantBg = Color(opaquePill)

    val scheme = darkColorScheme(
        primary = accent,
        onPrimary = onAccent,
        background = bg,
        surface = cardBg,
        surfaceVariant = surfaceVariantBg,
        onSurface = Color(settingsPalette.onSurfaceArgb),
        onSurfaceVariant = Color(settingsPalette.onSurfaceMutedArgb)
    )

    MaterialTheme(colorScheme = scheme) {
        Surface(modifier = Modifier.fillMaxSize(), color = bg) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                item {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.app_name),
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.ExtraBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = stringResource(R.string.app_subtitle),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                item {
                    LiveMediaPreviewCard(
                        session = activeSession,
                        sessionCount = sessions.size,
                        accent = accent,
                        onAccent = onAccent,
                        cardBg = cardBg
                    )
                }

                item {
                    AppUpdateCard(
                        state = updateUiState,
                        accent = accent,
                        onAccent = onAccent,
                        cardBg = cardBg,
                        onCheckClick = { triggerUpdateCheck(forceRefresh = true) },
                        onDownloadClick = { release -> openReleaseDownload(release) }
                    )
                }

                item {
                    PermissionsSection(
                        state = permissions,
                        overlayHostActive = overlayHostActive,
                        accent = accent,
                        cardBg = cardBg,
                        onRequestNotification = {
                            openSettingsWithFallback(
                                context,
                                Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                            )
                        },
                        onRequestAccessibility = {
                            openSettingsWithFallback(
                                context,
                                Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                            )
                        },
                        onRequestOverlay = {
                            openSettingsWithFallback(
                                context,
                                Intent(
                                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    Uri.parse("package:${context.packageName}")
                                )
                            )
                        },
                        onRequestBattery = {
                            openSettingsWithFallback(
                                context,
                                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                            )
                        }
                    )
                }

                item {
                    ColorSettingsCard(
                        settings = settings,
                        accent = accent,
                        onAccent = onAccent,
                        cardBg = cardBg,
                        onChangeMode = { mode -> prefs.update { it.copy(colorSourceMode = mode) } },
                        onPickCustomAccent = { argb -> prefs.update { it.copy(customAccentArgb = argb) } },
                        onPickCustomSurface = { argb -> prefs.update { it.copy(customSurfaceArgb = argb) } }
                    )
                }

                item {
                    MediaAppFilterCard(
                        mode = settings.mediaAppFilterMode,
                        selectedPackages = settings.filteredMediaPackages,
                        accent = accent,
                        onAccent = onAccent,
                        cardBg = cardBg,
                        onModeChange = { nextMode ->
                            prefs.update { it.copy(mediaAppFilterMode = nextMode) }
                            MediaHubService.refreshFilter()
                        },
                        onOpenPicker = { showAppPickerDialog = true },
                        onClearSelection = {
                            prefs.update { it.copy(filteredMediaPackages = emptySet()) }
                            MediaHubService.refreshFilter()
                        }
                    )
                }

                item {
                    LayoutSettingsCard(
                        settings = settings,
                        accent = accent,
                        onAccent = onAccent,
                        cardBg = cardBg,
                        overlayHostActive = overlayHostActive,
                        a11yRunning = a11yRunning,
                        a11yEnabledInSettings = permissions.accessibilityEnabledInSettings,
                        triggerAttached = triggerAttached,
                        keyboardVisible = keyboardVisible,
                        crossWindowBlurEnabled = crossWindowBlurEnabled,
                        overlayError = overlayError,
                        gestureZonePreviewPinned = previewState.gestureZonePinned,
                        windowSizePreviewPinned = previewState.windowSizePinned,
                        onResumeOverlayClick = {
                            prefs.update { it.copy(overlayPaused = false) }
                        },
                        onCardStyleChange = { style ->
                            prefs.update { it.copy(cardStyle = style) }
                            OverlayPreviewBus.pulseWindowSize()
                        },
                        onBlurFallbackModeChange = { mode ->
                            prefs.update { it.copy(blurFallbackMode = mode) }
                        },
                        onEdgeSideChange = { side ->
                            prefs.update { it.copy(edgeSide = side) }
                            OverlayPreviewBus.pulseGestureZone()
                        },
                        onTriggerVisibilityChange = { mode ->
                            prefs.update { it.copy(triggerVisibility = mode) }
                        },
                        onScaleChange = { v ->
                            if (v != settings.scaleFactor) {
                                prefs.update { it.copy(scaleFactor = v) }
                                OverlayPreviewBus.pulseWindowSize()
                            }
                        },
                        onVerticalPositionChange = { pct ->
                            if (pct != settings.playerVerticalPositionPct) {
                                prefs.update { it.copy(playerVerticalPositionPct = pct) }
                                OverlayPreviewBus.pulseWindowSize()
                            }
                        },
                        onBlurRadiusChange = { dp ->
                            if (dp != settings.blurRadiusDp) {
                                prefs.update { it.copy(blurRadiusDp = dp) }
                            }
                        },
                        onAutoHideChange = { sec ->
                            prefs.update { it.copy(autoHideSeconds = sec) }
                        },
                        onLandscapeToggle = { enabled -> prefs.update { it.copy(allowLandscape = enabled) } },
                        onShowEdgeIndicatorToggle = { enabled ->
                            prefs.update { it.copy(showEdgeIndicator = enabled) }
                        },
                        onEdgeIndicatorAlphaChange = { alpha ->
                            prefs.update { it.copy(edgeIndicatorAlpha = alpha) }
                        },
                        onEdgeIndicatorWaveToggle = { enabled ->
                            prefs.update { it.copy(edgeIndicatorWave = enabled) }
                        },
                        onBlockOnLockscreenToggle = { enabled ->
                            prefs.update { it.copy(blockOnLockscreen = enabled) }
                        },
                        onOutsideTouchThroughToggle = { enabled ->
                            prefs.update { it.copy(allowOutsideTouchThrough = enabled) }
                        },
                        onHideOnKeyboardToggle = { enabled ->
                            prefs.update { it.copy(hideOnKeyboard = enabled) }
                        },
                        onTriggerWidthChange = { dp ->
                            if (dp != settings.triggerWidthDp) {
                                prefs.update { it.copy(triggerWidthDp = dp) }
                                OverlayPreviewBus.pulseGestureZone()
                            }
                        },
                        onTriggerHeightChange = { dp ->
                            if (dp != settings.triggerHeightDp) {
                                prefs.update { it.copy(triggerHeightDp = dp) }
                                OverlayPreviewBus.pulseGestureZone()
                            }
                        },
                        onTriggerOffsetChange = { pct ->
                            if (pct != settings.triggerVerticalPositionPct) {
                                prefs.update { it.copy(triggerVerticalPositionPct = pct) }
                                OverlayPreviewBus.pulseGestureZone()
                            }
                        },
                        onGestureZonePreviewToggle = { pinned ->
                            OverlayPreviewBus.setGestureZonePinned(pinned)
                        },
                        onWindowSizePreviewToggle = { pinned ->
                            OverlayPreviewBus.setWindowSizePinned(pinned)
                        },
                        onTestOverlayClick = {
                            OverlayPreviewBus.requestOpenPlayerOverlay()
                        }
                    )
                }

                item { Spacer(Modifier.height(28.dp)) }
            }

            if (showAppPickerDialog) {
                MediaAppPickerDialog(
                    mode = settings.mediaAppFilterMode,
                    selectedPackages = settings.filteredMediaPackages,
                    seenPackages = seenMediaPackages,
                    accent = accent,
                    onAccent = onAccent,
                    cardBg = cardBg,
                    onTogglePackage = { pkg ->
                        prefs.update { cur ->
                            val nextSet = if (pkg in cur.filteredMediaPackages) {
                                cur.filteredMediaPackages - pkg
                            } else {
                                cur.filteredMediaPackages + pkg
                            }
                            cur.copy(filteredMediaPackages = nextSet)
                        }
                        MediaHubService.refreshFilter()
                    },
                    onDismiss = { showAppPickerDialog = false }
                )
            }
        }
    }
}

private data class AppFilterEntry(
    val packageName: String,
    val label: String,
    val isSystem: Boolean
)

private fun loadFilterableApps(
    context: Context,
    selectedPackages: Set<String>,
    seenPackages: Set<String>
): List<AppFilterEntry> {
    val pm = context.packageManager
    val selfPkg = context.packageName
    val allPackages = LinkedHashSet<String>()
    allPackages.addAll(selectedPackages)
    allPackages.addAll(seenPackages)

    runCatching {
        pm.queryIntentServices(Intent("android.media.browse.MediaBrowserService"), 0)
            .mapNotNull { it.serviceInfo?.packageName }
            .forEach { allPackages.add(it) }
    }
    runCatching {
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        pm.queryIntentActivities(launcherIntent, 0)
            .mapNotNull { it.activityInfo?.packageName }
            .forEach { allPackages.add(it) }
    }
    runCatching {
        pm.getInstalledApplications(0)
            .mapNotNull { it.packageName }
            .forEach { allPackages.add(it) }
    }
    allPackages.remove(selfPkg)

    val collator = Collator.getInstance().apply { strength = Collator.PRIMARY }
    return allPackages
        .map { pkg ->
            val info = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull()
            val label = info?.let {
                runCatching { pm.getApplicationLabel(it).toString().ifBlank { pkg } }.getOrDefault(pkg)
            } ?: pkg
            val isSystem = info != null && (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            AppFilterEntry(
                packageName = pkg,
                label = label,
                isSystem = isSystem
            )
        }
        .sortedWith { a, b ->
            val cmp = collator.compare(a.label, b.label)
            if (cmp != 0) cmp else a.packageName.compareTo(b.packageName)
        }
}

@Composable
private fun MediaAppFilterCard(
    mode: MediaAppFilterMode,
    selectedPackages: Set<String>,
    accent: Color,
    onAccent: Color,
    cardBg: Color,
    onModeChange: (MediaAppFilterMode) -> Unit,
    onOpenPicker: () -> Unit,
    onClearSelection: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = cardBg,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.app_filter_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = stringResource(R.string.app_filter_sub),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val modes = listOf(
                    MediaAppFilterMode.ALL to stringResource(R.string.app_filter_mode_all),
                    MediaAppFilterMode.ALLOWLIST to stringResource(R.string.app_filter_mode_allow),
                    MediaAppFilterMode.BLOCKLIST to stringResource(R.string.app_filter_mode_block)
                )
                modes.forEach { (itemMode, label) ->
                    FilterChip(
                        selected = mode == itemMode,
                        onClick = { onModeChange(itemMode) },
                        label = { Text(label) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = accent,
                            selectedLabelColor = onAccent
                        )
                    )
                }
            }

            if (mode != MediaAppFilterMode.ALL) {
                if (mode == MediaAppFilterMode.ALLOWLIST && selectedPackages.isEmpty()) {
                    Text(
                        text = stringResource(R.string.app_filter_empty_allow_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = accent
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilledTonalButton(
                        onClick = onOpenPicker,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = accent,
                            contentColor = onAccent
                        )
                    ) {
                        val btnText = if (selectedPackages.isEmpty()) {
                            stringResource(R.string.app_filter_pick_btn)
                        } else {
                            stringResource(R.string.app_filter_pick_btn_count, selectedPackages.size)
                        }
                        Text(text = btnText, fontWeight = FontWeight.Bold)
                    }
                    if (selectedPackages.isNotEmpty()) {
                        OutlinedButton(
                            onClick = onClearSelection,
                            shape = RoundedCornerShape(16.dp)
                        ) {
                            Text(text = stringResource(R.string.app_filter_clear_btn))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MediaAppPickerDialog(
    mode: MediaAppFilterMode,
    selectedPackages: Set<String>,
    seenPackages: Set<String>,
    accent: Color,
    onAccent: Color,
    cardBg: Color,
    onTogglePackage: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    var showSystemApps by remember { mutableStateOf(false) }
    var apps by remember { mutableStateOf<List<AppFilterEntry>?>(null) }

    LaunchedEffect(seenPackages) {
        apps = withContext(Dispatchers.IO) {
            loadFilterableApps(context, selectedPackages, seenPackages)
        }
    }

    val filtered = remember(apps, query, showSystemApps) {
        val list = apps ?: return@remember emptyList()
        val q = query.trim().lowercase()
        list.filter { entry ->
            (showSystemApps || !entry.isSystem) &&
                (q.isEmpty() || entry.label.lowercase().contains(q) || entry.packageName.lowercase().contains(q))
        }
    }

    val dialogTitle = if (mode == MediaAppFilterMode.ALLOWLIST) {
        stringResource(R.string.app_filter_dialog_allow_title)
    } else {
        stringResource(R.string.app_filter_dialog_block_title)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = cardBg,
        shape = RoundedCornerShape(28.dp),
        title = {
            Text(
                text = dialogTitle,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    placeholder = { Text(stringResource(R.string.app_filter_search_hint)) },
                    leadingIcon = {
                        Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(20.dp))
                    },
                    trailingIcon = if (query.isNotEmpty()) {
                        {
                            Icon(
                                Icons.Rounded.Close,
                                contentDescription = null,
                                modifier = Modifier
                                    .size(20.dp)
                                    .clickable { query = "" }
                            )
                        }
                    } else null
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { showSystemApps = !showSystemApps }
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.app_filter_show_system),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = showSystemApps,
                        onCheckedChange = { showSystemApps = it },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = onAccent,
                            checkedTrackColor = accent
                        )
                    )
                }

                val loadedApps = apps
                if (loadedApps == null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(220.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(color = accent, strokeWidth = 2.4.dp)
                    }
                } else if (filtered.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(140.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = stringResource(R.string.app_filter_no_matches),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(340.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(filtered, key = { it.packageName }) { entry ->
                            val checked = entry.packageName in selectedPackages
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                                    .clickable { onTogglePackage(entry.packageName) }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = { onTogglePackage(entry.packageName) },
                                    colors = CheckboxDefaults.colors(
                                        checkedColor = accent,
                                        checkmarkColor = onAccent
                                    )
                                )
                                Spacer(Modifier.width(6.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = entry.label,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = entry.packageName,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    text = stringResource(R.string.app_filter_done_btn),
                    color = accent,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    )
}

private sealed interface UpdateUiState {
    data object Idle : UpdateUiState
    data object Checking : UpdateUiState
    data class UpToDate(val release: ReleaseInfo) : UpdateUiState
    data class Available(val release: ReleaseInfo) : UpdateUiState
    data class Error(val message: String) : UpdateUiState
}

@Composable
private fun AppUpdateCard(
    state: UpdateUiState,
    accent: Color,
    onAccent: Color,
    cardBg: Color,
    onCheckClick: () -> Unit,
    onDownloadClick: (ReleaseInfo) -> Unit
) {
    val context = LocalContext.current
    val currentLabel = "v${BuildConfig.VERSION_NAME}"

    Surface(
        shape = RoundedCornerShape(28.dp),
        color = cardBg,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_md3_update),
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.updates_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = stringResource(R.string.updates_current_build, currentLabel),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (state is UpdateUiState.Checking) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.2.dp,
                        color = accent
                    )
                } else {
                    FilledTonalIconButton(onClick = onCheckClick) {
                        Icon(
                            Icons.Rounded.Refresh,
                            contentDescription = stringResource(R.string.cd_check_updates)
                        )
                    }
                }
            }

            when (state) {
                UpdateUiState.Idle, UpdateUiState.Checking -> {
                    Text(
                        text = stringResource(R.string.updates_checking),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                is UpdateUiState.UpToDate -> {
                    Text(
                        text = stringResource(R.string.updates_up_to_date, state.release.title),
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFB5F1CC)
                    )
                }

                is UpdateUiState.Available -> {
                    val sizeText = AppUpdater.formatBytes(context, state.release.assetSizeBytes)
                    Text(
                        text = stringResource(R.string.updates_available, state.release.title) +
                            if (sizeText.isNotEmpty()) " ($sizeText)" else "",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = accent
                    )
                    if (state.release.changelog.isNotBlank()) {
                        Text(
                            text = state.release.changelog,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 6,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    FilledTonalButton(
                        onClick = { onDownloadClick(state.release) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(18.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = accent,
                            contentColor = onAccent
                        )
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_md3_download),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.updates_download_apk), fontWeight = FontWeight.Bold)
                    }
                }

                is UpdateUiState.Error -> {
                    Text(
                        text = state.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFFFB4AB)
                    )
                    OutlinedButton(
                        onClick = onCheckClick,
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Text(stringResource(R.string.updates_retry))
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveMediaPreviewCard(
    session: MediaSessionSnapshot?,
    sessionCount: Int,
    accent: Color,
    onAccent: Color,
    cardBg: Color
) {
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = cardBg,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = if (sessionCount > 1) {
                    Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { MediaHubService.cycleSession() }
                        .padding(vertical = 2.dp, horizontal = 4.dp)
                } else {
                    Modifier
                }
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_md3_music_note),
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (session != null) {
                        stringResource(R.string.preview_active_player, session.appLabel, sessionCount)
                    } else {
                        stringResource(R.string.preview_no_sessions)
                    },
                    style = MaterialTheme.typography.labelLarge,
                    color = accent
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = session?.title ?: stringResource(R.string.preview_no_track_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = session?.artist ?: stringResource(R.string.preview_no_track_artist),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (session != null) {
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FilledTonalIconButton(onClick = { MediaHubService.skipPrevious(session.packageName) }) {
                        Icon(
                            painter = painterResource(R.drawable.ic_md3_skip_previous),
                            contentDescription = stringResource(R.string.cd_previous)
                        )
                    }
                    FilledTonalIconButton(
                        onClick = { MediaHubService.togglePlayPause(session.packageName) },
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = accent,
                            contentColor = onAccent
                        )
                    ) {
                        Icon(
                            painter = painterResource(
                                if (session.isPlaying) R.drawable.ic_md3_pause else R.drawable.ic_md3_play
                            ),
                            contentDescription = stringResource(R.string.cd_play_pause)
                        )
                    }
                    FilledTonalIconButton(onClick = { MediaHubService.skipNext(session.packageName) }) {
                        Icon(
                            painter = painterResource(R.drawable.ic_md3_skip_next),
                            contentDescription = stringResource(R.string.cd_next)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionsSection(
    state: PermissionState,
    overlayHostActive: Boolean,
    accent: Color,
    cardBg: Color,
    onRequestNotification: () -> Unit,
    onRequestAccessibility: () -> Unit,
    onRequestOverlay: () -> Unit,
    onRequestBattery: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = cardBg,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.permissions_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            PermissionRow(
                title = stringResource(R.string.perm_notification_title),
                subtitle = stringResource(R.string.perm_notification_sub),
                granted = state.notificationAccessGranted,
                accent = accent,
                onClick = onRequestNotification
            )
            PermissionRow(
                title = stringResource(R.string.perm_overlay_title),
                subtitle = stringResource(R.string.perm_overlay_sub),
                granted = state.overlayAccessGranted,
                accent = accent,
                onClick = onRequestOverlay
            )
            PermissionRow(
                title = stringResource(R.string.perm_battery_title),
                subtitle = stringResource(R.string.perm_battery_sub),
                granted = state.batteryUnrestricted,
                accent = accent,
                onClick = onRequestBattery
            )
            PermissionRow(
                title = stringResource(R.string.perm_a11y_title),
                subtitle = stringResource(R.string.perm_a11y_sub),
                granted = state.accessibilityGranted,
                optional = overlayHostActive,
                accent = accent,
                onClick = onRequestAccessibility
            )
        }
    }
}

@Composable
private fun PermissionRow(
    title: String,
    subtitle: String,
    granted: Boolean,
    accent: Color,
    onClick: () -> Unit,
    optional: Boolean = false
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val statusIcon = when {
            granted -> Icons.Rounded.CheckCircle
            optional -> Icons.Rounded.Info
            else -> Icons.Rounded.Warning
        }
        val statusTint = when {
            granted -> Color(0xFFB5F1CC)
            optional -> MaterialTheme.colorScheme.onSurfaceVariant
            else -> accent
        }
        Icon(
            imageVector = statusIcon,
            contentDescription = null,
            tint = statusTint,
            modifier = Modifier.size(22.dp)
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ColorSettingsCard(
    settings: PlayerSettings,
    accent: Color,
    onAccent: Color,
    cardBg: Color,
    onChangeMode: (ColorSourceMode) -> Unit,
    onPickCustomAccent: (Int) -> Unit,
    onPickCustomSurface: (Int) -> Unit
) {
    val accentPresets = remember {
        listOf(
            0xFFF9B4C7.toInt(),
            0xFFB5F1CC.toInt(),
            0xFFB8C7FF.toInt(),
            0xFFFFCFA6.toInt(),
            0xFFE2B8FF.toInt(),
            0xFFFFFFFF.toInt()
        )
    }
    val surfacePresets = remember {
        listOf(
            0xFF181316.toInt(),
            0xFF101318.toInt(),
            0xFF111714.toInt(),
            0xFF000000.toInt()
        )
    }

    Surface(
        shape = RoundedCornerShape(28.dp),
        color = cardBg,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = stringResource(R.string.colors_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val modes = listOf(
                    ColorSourceMode.ALBUM_ART to stringResource(R.string.color_mode_album),
                    ColorSourceMode.WALLPAPER to stringResource(R.string.color_mode_wallpaper),
                    ColorSourceMode.CUSTOM to stringResource(R.string.color_mode_custom)
                )
                modes.forEach { (mode, label) ->
                    FilterChip(
                        selected = settings.colorSourceMode == mode,
                        onClick = { onChangeMode(mode) },
                        label = { Text(label) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = accent,
                            selectedLabelColor = onAccent
                        )
                    )
                }
            }

            if (settings.colorSourceMode == ColorSourceMode.CUSTOM) {
                Text(
                    text = stringResource(R.string.colors_accent_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    accentPresets.forEach { argb ->
                        val selected = settings.customAccentArgb == argb
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(Color(argb))
                                .then(
                                    if (selected) Modifier.border(2.5.dp, Color.White, CircleShape)
                                    else Modifier
                                )
                                .clickable { onPickCustomAccent(argb) }
                        )
                    }
                }

                Text(
                    text = stringResource(R.string.colors_card_bg_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    surfacePresets.forEach { argb ->
                        val selected = settings.customSurfaceArgb == argb
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(Color(argb))
                                .border(
                                    width = if (selected) 2.5.dp else 1.dp,
                                    color = if (selected) accent else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
                                    shape = CircleShape
                                )
                                .clickable { onPickCustomSurface(argb) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LayoutSettingsCard(
    settings: PlayerSettings,
    accent: Color,
    onAccent: Color,
    cardBg: Color,
    overlayHostActive: Boolean,
    a11yRunning: Boolean,
    a11yEnabledInSettings: Boolean,
    triggerAttached: Boolean,
    keyboardVisible: Boolean,
    crossWindowBlurEnabled: Boolean,
    overlayError: String?,
    gestureZonePreviewPinned: Boolean,
    windowSizePreviewPinned: Boolean,
    onResumeOverlayClick: () -> Unit,
    onCardStyleChange: (PlayerCardStyle) -> Unit,
    onBlurFallbackModeChange: (BlurFallbackMode) -> Unit,
    onEdgeSideChange: (EdgeSide) -> Unit,
    onTriggerVisibilityChange: (EdgeTriggerVisibility) -> Unit,
    onScaleChange: (Float) -> Unit,
    onVerticalPositionChange: (Int) -> Unit,
    onBlurRadiusChange: (Int) -> Unit,
    onAutoHideChange: (Int) -> Unit,
    onLandscapeToggle: (Boolean) -> Unit,
    onShowEdgeIndicatorToggle: (Boolean) -> Unit,
    onEdgeIndicatorAlphaChange: (Float) -> Unit,
    onEdgeIndicatorWaveToggle: (Boolean) -> Unit,
    onBlockOnLockscreenToggle: (Boolean) -> Unit,
    onOutsideTouchThroughToggle: (Boolean) -> Unit,
    onHideOnKeyboardToggle: (Boolean) -> Unit,
    onTriggerWidthChange: (Int) -> Unit,
    onTriggerHeightChange: (Int) -> Unit,
    onTriggerOffsetChange: (Int) -> Unit,
    onGestureZonePreviewToggle: (Boolean) -> Unit,
    onWindowSizePreviewToggle: (Boolean) -> Unit,
    onTestOverlayClick: () -> Unit
) {
    val (baseW, baseH) = PlayerOverlayGeometry.basePortraitSizeDp(settings.cardStyle)
    val portraitW = (baseW * settings.scaleFactor).roundToInt()
    val portraitH = (baseH * settings.scaleFactor).roundToInt()

    Surface(
        shape = RoundedCornerShape(28.dp),
        color = cardBg,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = stringResource(R.string.layout_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )

            if (!overlayHostActive) {
                Text(
                    text = if (a11yEnabledInSettings && !a11yRunning) {
                        stringResource(R.string.a11y_rebind_hint)
                    } else {
                        stringResource(R.string.a11y_enable_hint)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = accent
                )
            } else {
                val stripText = when {
                    settings.overlayPaused -> stringResource(R.string.status_strip_paused)
                    triggerAttached -> stringResource(R.string.status_strip_active)
                    else -> stringResource(R.string.status_strip_hidden)
                }
                val blurText = stringResource(
                    if (crossWindowBlurEnabled) R.string.status_blur_on else R.string.status_blur_off
                )
                val statusText = if (a11yRunning) {
                    val kbText = stringResource(
                        if (keyboardVisible) R.string.status_kb_open else R.string.status_kb_hidden
                    )
                    stringResource(R.string.status_summary, stripText, kbText, blurText)
                } else {
                    stringResource(R.string.status_summary_no_a11y, stripText, blurText)
                }
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (settings.overlayPaused) accent else Color(0xFFB5F1CC)
                )
            }

            if (settings.overlayPaused) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.paused_banner_text),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(
                        onClick = onResumeOverlayClick,
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text(stringResource(R.string.paused_banner_resume))
                    }
                }
            }

            if (!overlayError.isNullOrBlank()) {
                Text(
                    text = stringResource(R.string.overlay_error_fmt, overlayError),
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFFFB4AB)
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = stringResource(R.string.card_style_label),
                    style = MaterialTheme.typography.bodyMedium
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val styles = listOf(
                        PlayerCardStyle.COMPACT to stringResource(R.string.style_compact),
                        PlayerCardStyle.ORIGIN_CARD to stringResource(R.string.style_origin_card),
                        PlayerCardStyle.MD3E_CARD to stringResource(R.string.style_md3e_card),
                        PlayerCardStyle.ARTWORK_GLASS to stringResource(R.string.style_artwork_glass),
                        PlayerCardStyle.VINYL to stringResource(R.string.style_vinyl),
                        PlayerCardStyle.MINI_PILL to stringResource(R.string.style_mini_pill)
                    )
                    styles.forEach { (style, label) ->
                        FilterChip(
                            selected = settings.cardStyle == style,
                            onClick = { onCardStyleChange(style) },
                            label = { Text(label) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = accent,
                                selectedLabelColor = onAccent
                            )
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = stringResource(R.string.edge_side_label),
                    style = MaterialTheme.typography.bodyMedium
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val sides = listOf(
                        EdgeSide.LEFT to stringResource(R.string.edge_side_left),
                        EdgeSide.RIGHT to stringResource(R.string.edge_side_right)
                    )
                    sides.forEach { (side, label) ->
                        FilterChip(
                            selected = settings.edgeSide == side,
                            onClick = { onEdgeSideChange(side) },
                            label = { Text(label) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = accent,
                                selectedLabelColor = onAccent
                            )
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.preview_gesture_title), style = MaterialTheme.typography.bodyMedium)
                    Text(
                        stringResource(R.string.preview_gesture_sub),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = gestureZonePreviewPinned,
                    onCheckedChange = onGestureZonePreviewToggle,
                    enabled = overlayHostActive,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = onAccent,
                        checkedTrackColor = accent
                    )
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.preview_window_title), style = MaterialTheme.typography.bodyMedium)
                    Text(
                        stringResource(R.string.preview_window_sub),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = windowSizePreviewPinned,
                    onCheckedChange = onWindowSizePreviewToggle,
                    enabled = overlayHostActive,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = onAccent,
                        checkedTrackColor = accent
                    )
                )
            }

            Column {
                Text(
                    text = stringResource(
                        R.string.slider_scale_fmt,
                        (settings.scaleFactor * 100f).roundToInt(),
                        portraitW,
                        portraitH
                    ),
                    style = MaterialTheme.typography.bodyMedium
                )
                Slider(
                    value = settings.scaleFactor,
                    onValueChange = { onScaleChange((it * 20f).roundToInt() / 20f) },
                    valueRange = 0.75f..1.25f,
                    colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent)
                )
            }

            Column {
                val defaultVertPct = when (settings.cardStyle) {
                    PlayerCardStyle.ORIGIN_CARD -> 42
                    PlayerCardStyle.MD3E_CARD -> 50
                    else -> 0
                }
                val displayVertPct = if (settings.playerVerticalPositionPct in 0..100) {
                    settings.playerVerticalPositionPct
                } else {
                    defaultVertPct
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (settings.playerVerticalPositionPct in 0..100) {
                            stringResource(R.string.slider_vertical_pos_fmt, settings.playerVerticalPositionPct)
                        } else {
                            stringResource(R.string.slider_vertical_pos_auto)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    if (settings.playerVerticalPositionPct in 0..100) {
                        Text(
                            text = stringResource(R.string.slider_vertical_pos_reset),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = accent,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onVerticalPositionChange(-1) }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
                Slider(
                    value = displayVertPct.toFloat(),
                    onValueChange = { onVerticalPositionChange(((it / 5f).roundToInt() * 5).coerceIn(0, 100)) },
                    valueRange = 0f..100f,
                    colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent)
                )
            }

            Column {
                Text(
                    text = if (settings.blurRadiusDp > 0) {
                        stringResource(R.string.slider_blur_fmt, settings.blurRadiusDp)
                    } else {
                        stringResource(R.string.slider_blur_off)
                    },
                    style = MaterialTheme.typography.bodyMedium
                )
                Slider(
                    value = settings.blurRadiusDp.toFloat(),
                    onValueChange = { onBlurRadiusChange(it.roundToInt()) },
                    valueRange = 0f..40f,
                    colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent)
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = stringResource(R.string.fallback_blur_label),
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    text = stringResource(
                        if (crossWindowBlurEnabled) R.string.fallback_blur_hint_active
                        else R.string.fallback_blur_hint_used
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val modes = listOf(
                        BlurFallbackMode.DIM to stringResource(R.string.fallback_dim),
                        BlurFallbackMode.ALBUM_AMBIENT to stringResource(R.string.fallback_album),
                        BlurFallbackMode.SCREENSHOT_BLUR to stringResource(R.string.fallback_screenshot)
                    )
                    modes.forEach { (mode, label) ->
                        FilterChip(
                            selected = settings.blurFallbackMode == mode,
                            onClick = { onBlurFallbackModeChange(mode) },
                            label = { Text(label) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = accent,
                                selectedLabelColor = onAccent
                            )
                        )
                    }
                }
                if (settings.blurFallbackMode == BlurFallbackMode.SCREENSHOT_BLUR && !a11yRunning) {
                    Text(
                        text = stringResource(R.string.optional_a11y_required_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = accent
                    )
                }
            }

            Column {
                Text(
                    text = stringResource(R.string.slider_width_fmt, settings.triggerWidthDp),
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    text = stringResource(R.string.slider_width_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Slider(
                    value = settings.triggerWidthDp.coerceIn(12, 48).toFloat(),
                    onValueChange = { onTriggerWidthChange(it.roundToInt()) },
                    valueRange = 12f..48f,
                    colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent)
                )
            }

            Column {
                Text(
                    text = stringResource(R.string.slider_height_fmt, settings.triggerHeightDp.coerceIn(72, 196)),
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    text = stringResource(R.string.slider_height_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Slider(
                    value = settings.triggerHeightDp.coerceIn(72, 196).toFloat(),
                    onValueChange = { onTriggerHeightChange(it.roundToInt()) },
                    valueRange = 72f..196f,
                    colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent)
                )
            }

            Column {
                Text(
                    text = stringResource(R.string.slider_trigger_pos_fmt, settings.triggerVerticalPositionPct),
                    style = MaterialTheme.typography.bodyMedium
                )
                Slider(
                    value = settings.triggerVerticalPositionPct.toFloat(),
                    onValueChange = { onTriggerOffsetChange(it.roundToInt().coerceIn(0, 100)) },
                    valueRange = 0f..100f,
                    colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.edge_indicator_title), style = MaterialTheme.typography.bodyMedium)
                    Text(
                        stringResource(R.string.edge_indicator_sub),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = settings.showEdgeIndicator,
                    onCheckedChange = onShowEdgeIndicatorToggle,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = onAccent,
                        checkedTrackColor = accent
                    )
                )
            }

            if (settings.showEdgeIndicator) {
                Column {
                    Text(
                        text = stringResource(
                            R.string.edge_indicator_alpha_fmt,
                            (settings.edgeIndicatorAlpha * 100f).roundToInt()
                        ),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Slider(
                        value = settings.edgeIndicatorAlpha,
                        onValueChange = { onEdgeIndicatorAlphaChange((it * 20f).roundToInt() / 20f) },
                        valueRange = 0.15f..1.0f,
                        colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent)
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.edge_indicator_wave_title),
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Text(
                            stringResource(R.string.edge_indicator_wave_sub),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = settings.edgeIndicatorWave,
                        onCheckedChange = onEdgeIndicatorWaveToggle,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = onAccent,
                            checkedTrackColor = accent
                        )
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = stringResource(R.string.trigger_visibility_label),
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    text = stringResource(R.string.trigger_visibility_sub),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val visModes = listOf(
                        EdgeTriggerVisibility.ALWAYS to stringResource(R.string.trigger_visibility_always),
                        EdgeTriggerVisibility.ACTIVE_MEDIA to stringResource(R.string.trigger_visibility_active),
                        EdgeTriggerVisibility.PLAYING_ONLY to stringResource(R.string.trigger_visibility_playing)
                    )
                    visModes.forEach { (mode, label) ->
                        FilterChip(
                            selected = settings.triggerVisibility == mode,
                            onClick = { onTriggerVisibilityChange(mode) },
                            label = { Text(label) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = accent,
                                selectedLabelColor = onAccent
                            )
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = stringResource(R.string.auto_hide_label),
                    style = MaterialTheme.typography.bodyMedium
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val options = listOf(0, 5, 8, 12)
                    options.forEach { sec ->
                        val label = if (sec == 0) {
                            stringResource(R.string.auto_hide_off)
                        } else {
                            stringResource(R.string.auto_hide_sec_fmt, sec)
                        }
                        FilterChip(
                            selected = settings.autoHideSeconds == sec,
                            onClick = { onAutoHideChange(sec) },
                            label = { Text(label) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = accent,
                                selectedLabelColor = onAccent
                            )
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.outside_touch_title), style = MaterialTheme.typography.bodyMedium)
                    Text(
                        stringResource(R.string.outside_touch_sub),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = settings.allowOutsideTouchThrough,
                    onCheckedChange = onOutsideTouchThroughToggle,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = onAccent,
                        checkedTrackColor = accent
                    )
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.block_lockscreen_title), style = MaterialTheme.typography.bodyMedium)
                    Text(
                        stringResource(R.string.block_lockscreen_sub),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = settings.blockOnLockscreen,
                    onCheckedChange = onBlockOnLockscreenToggle,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = onAccent,
                        checkedTrackColor = accent
                    )
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.hide_keyboard_title), style = MaterialTheme.typography.bodyMedium)
                    Text(
                        stringResource(R.string.hide_keyboard_sub) + if (!a11yRunning) {
                            " (" + stringResource(R.string.optional_a11y_required_note) + ")"
                        } else {
                            ""
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = settings.hideOnKeyboard,
                    onCheckedChange = onHideOnKeyboardToggle,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = onAccent,
                        checkedTrackColor = accent
                    )
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.landscape_title), style = MaterialTheme.typography.bodyMedium)
                    Text(
                        stringResource(R.string.landscape_sub),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = settings.allowLandscape,
                    onCheckedChange = onLandscapeToggle,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = onAccent,
                        checkedTrackColor = accent
                    )
                )
            }

            FilledTonalButton(
                onClick = onTestOverlayClick,
                enabled = overlayHostActive,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = accent,
                    contentColor = onAccent
                )
            ) {
                Text(
                    text = stringResource(R.string.test_overlay_btn),
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}
