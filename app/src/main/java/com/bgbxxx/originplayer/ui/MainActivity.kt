package com.bgbxxx.originplayer.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.bgbxxx.originplayer.BuildConfig
import com.bgbxxx.originplayer.R
import com.bgbxxx.originplayer.data.PlayerPrefs
import com.bgbxxx.originplayer.overlay.OverlayWindowManager
import com.bgbxxx.originplayer.updater.AppUpdater
import com.bgbxxx.originplayer.updater.ReleaseInfo
import kotlinx.coroutines.launch
import com.bgbxxx.originplayer.data.PlayerSettings
import com.bgbxxx.originplayer.media.MediaHubService
import com.bgbxxx.originplayer.media.MediaSessionSnapshot
import com.bgbxxx.originplayer.overlay.OverlayPreviewBus
import com.bgbxxx.originplayer.overlay.PlayerOverlayGeometry
import com.bgbxxx.originplayer.service.EdgeAccessibilityService
import com.bgbxxx.originplayer.theme.ColorSourceMode
import com.bgbxxx.originplayer.theme.PlayerThemeResolver
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {

    private lateinit var prefs: PlayerPrefs

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        prefs = PlayerPrefs(this)

        setContent {
            OriginPlayerSettingsScreen(prefs = prefs)
        }
    }
}

private data class PermissionState(
    val notificationAccessGranted: Boolean,
    val accessibilityGranted: Boolean,
    val accessibilityEnabledInSettings: Boolean,
    val batteryUnrestricted: Boolean
)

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
    return PermissionState(
        notificationAccessGranted = listeners.contains(pkg),
        accessibilityGranted = EdgeAccessibilityService.isRunning.value,
        accessibilityEnabledInSettings = accessibility.contains(pkg),
        batteryUnrestricted = pm?.isIgnoringBatteryOptimizations(pkg) == true
    )
}

@Composable
private fun OriginPlayerSettingsScreen(prefs: PlayerPrefs) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val settings by prefs.settings.collectAsStateWithLifecycle()
    val sessions by MediaHubService.sessions.collectAsStateWithLifecycle()
    val selectedPkg by MediaHubService.selectedPackage.collectAsStateWithLifecycle()
    val a11yRunning by EdgeAccessibilityService.isRunning.collectAsStateWithLifecycle()
    val keyboardVisible by EdgeAccessibilityService.isKeyboardVisible.collectAsStateWithLifecycle()
    val triggerAttached by OverlayWindowManager.triggerAttached.collectAsStateWithLifecycle()
    val crossWindowBlurEnabled by OverlayWindowManager.crossWindowBlurEnabled.collectAsStateWithLifecycle()
    val overlayError by OverlayWindowManager.lastError.collectAsStateWithLifecycle()
    val previewState by OverlayPreviewBus.state.collectAsStateWithLifecycle()

    val coroutineScope = rememberCoroutineScope()
    var permissions by remember { mutableStateOf(readPermissionState(context)) }
    var updateUiState by remember { mutableStateOf<UpdateUiState>(UpdateUiState.Idle) }

    fun triggerUpdateCheck() {
        if (updateUiState is UpdateUiState.Checking) return
        updateUiState = UpdateUiState.Checking
        coroutineScope.launch {
            val result = AppUpdater.checkLatestRelease()
            updateUiState = result.fold(
                onSuccess = { release ->
                    if (release.isUpdateAvailable) UpdateUiState.Available(release)
                    else UpdateUiState.UpToDate(release)
                },
                onFailure = { err ->
                    UpdateUiState.Error(err.message ?: "Не удалось проверить обновления")
                }
            )
        }
    }

    fun openReleaseDownload(release: ReleaseInfo) {
        AppUpdater.openReleaseDownload(context, release).onFailure { err ->
            updateUiState = UpdateUiState.Error(err.message ?: "Не удалось открыть ссылку на APK")
        }
    }

    LaunchedEffect(Unit) {
        triggerUpdateCheck()
    }

    DisposableEffect(lifecycleOwner, a11yRunning) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> permissions = readPermissionState(context)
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
    val resolvedPalette = remember(settings, activeSession?.albumArt) {
        PlayerThemeResolver.resolve(
            context = context,
            mode = settings.colorSourceMode,
            albumArt = activeSession?.albumArt,
            custom = settings.toCustomColorConfig()
        )
    }

    val accent = Color(resolvedPalette.accentArgb)
    val onAccent = Color(resolvedPalette.onAccentArgb)
    val bg = Color(0xFF130F12)
    val cardBg = Color(0xFF1E181C)

    val scheme = darkColorScheme(
        primary = accent,
        onPrimary = onAccent,
        background = bg,
        surface = cardBg,
        onSurface = Color(0xFFF6EEF0),
        onSurfaceVariant = Color(0xFFBBAEB3)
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
                        text = "OriginPlayer",
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.ExtraBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "MD3E медиа-шторка с живым размытием для Android 12+",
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
                        onCheckClick = { triggerUpdateCheck() },
                        onDownloadClick = { release -> openReleaseDownload(release) }
                    )
                }

                item {
                    PermissionsSection(
                        state = permissions,
                        accent = accent,
                        cardBg = cardBg,
                        onRequestNotification = {
                            context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                        },
                        onRequestAccessibility = {
                            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        },
                        onRequestBattery = {
                            val opened = runCatching {
                                context.startActivity(
                                    Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                                )
                            }.isSuccess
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
                    LayoutSettingsCard(
                        settings = settings,
                        accent = accent,
                        onAccent = onAccent,
                        cardBg = cardBg,
                        a11yRunning = a11yRunning,
                        a11yEnabledInSettings = permissions.accessibilityEnabledInSettings,
                        triggerAttached = triggerAttached,
                        keyboardVisible = keyboardVisible,
                        crossWindowBlurEnabled = crossWindowBlurEnabled,
                        overlayError = overlayError,
                        gestureZonePreviewPinned = previewState.gestureZonePinned,
                        windowSizePreviewPinned = previewState.windowSizePinned,
                        onScaleChange = { v ->
                            prefs.update { it.copy(scaleFactor = v) }
                            OverlayPreviewBus.pulseWindowSize()
                        },
                        onBlurRadiusChange = { dp ->
                            prefs.update { it.copy(blurRadiusDp = dp) }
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
                        onHideOnKeyboardToggle = { enabled ->
                            prefs.update { it.copy(hideOnKeyboard = enabled) }
                        },
                        onTriggerWidthChange = { dp ->
                            prefs.update { it.copy(triggerWidthDp = dp) }
                            OverlayPreviewBus.pulseGestureZone()
                        },
                        onTriggerHeightChange = { dp ->
                            prefs.update { it.copy(triggerHeightDp = dp) }
                            OverlayPreviewBus.pulseGestureZone()
                        },
                        onTriggerOffsetChange = { dp ->
                            prefs.update { it.copy(triggerBottomOffsetDp = dp) }
                            OverlayPreviewBus.pulseGestureZone()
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
        }
    }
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
                        text = "Обновления (GitHub Releases)",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Текущая сборка: $currentLabel",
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
                        Icon(Icons.Rounded.Refresh, contentDescription = "Проверить обновления")
                    }
                }
            }

            when (state) {
                UpdateUiState.Idle, UpdateUiState.Checking -> {
                    Text(
                        text = "Проверяю последний rolling-релиз...",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                is UpdateUiState.UpToDate -> {
                    Text(
                        text = "Установлена актуальная сборка (${state.release.title}).",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFB5F1CC)
                    )
                }

                is UpdateUiState.Available -> {
                    val sizeText = AppUpdater.formatBytes(state.release.assetSizeBytes)
                    Text(
                        text = "Доступна новая сборка: ${state.release.title}" +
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
                        Text("Скачать APK", fontWeight = FontWeight.Bold)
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
                        Text("Повторить")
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
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    painter = painterResource(R.drawable.ic_md3_music_note),
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (session != null) {
                        "Активный плеер: ${session.appLabel} ($sessionCount)"
                    } else {
                        "Нет активных медиа-сессий"
                    },
                    style = MaterialTheme.typography.labelLarge,
                    color = accent
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = session?.title ?: "Включи трек в любом плеере",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = session?.artist ?: "После выдачи доступа к уведомлениям трек появится здесь",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (session != null) {
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FilledTonalIconButton(onClick = { MediaHubService.skipPrevious() }) {
                        Icon(
                            painter = painterResource(R.drawable.ic_md3_skip_previous),
                            contentDescription = "Previous"
                        )
                    }
                    FilledTonalIconButton(
                        onClick = { MediaHubService.togglePlayPause() },
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = accent,
                            contentColor = onAccent
                        )
                    ) {
                        Icon(
                            painter = painterResource(
                                if (session.isPlaying) R.drawable.ic_md3_pause else R.drawable.ic_md3_play
                            ),
                            contentDescription = "Play/Pause"
                        )
                    }
                    FilledTonalIconButton(onClick = { MediaHubService.skipNext() }) {
                        Icon(
                            painter = painterResource(R.drawable.ic_md3_skip_next),
                            contentDescription = "Next"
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
    accent: Color,
    cardBg: Color,
    onRequestNotification: () -> Unit,
    onRequestAccessibility: () -> Unit,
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
                text = "Разрешения",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            PermissionRow(
                title = "Доступ к уведомлениям",
                subtitle = "Перехват всех плееров, обложек и очереди",
                granted = state.notificationAccessGranted,
                accent = accent,
                onClick = onRequestNotification
            )
            PermissionRow(
                title = "Спец. возможности (Blur & Edge)",
                subtitle = "Живой блюр, зона свайпа и отслеживание клавиатуры",
                granted = state.accessibilityGranted,
                accent = accent,
                onClick = onRequestAccessibility
            )
            PermissionRow(
                title = "Фоновая работа",
                subtitle = "Исключение из энергосбережения",
                granted = state.batteryUnrestricted,
                accent = accent,
                onClick = onRequestBattery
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
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Color(0xFF282126))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = if (granted) Icons.Rounded.CheckCircle else Icons.Rounded.Warning,
            contentDescription = null,
            tint = if (granted) Color(0xFFB5F1CC) else accent,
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
                text = "Цвета плеера",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val modes = listOf(
                    ColorSourceMode.ALBUM_ART to "Обложка",
                    ColorSourceMode.WALLPAPER to "Обои",
                    ColorSourceMode.CUSTOM to "Свои"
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
                    text = "Акцент",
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
                    text = "Фон карточки",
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
                                    color = if (selected) accent else Color(0xFF4A4046),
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
    a11yRunning: Boolean,
    a11yEnabledInSettings: Boolean,
    triggerAttached: Boolean,
    keyboardVisible: Boolean,
    crossWindowBlurEnabled: Boolean,
    overlayError: String?,
    gestureZonePreviewPinned: Boolean,
    windowSizePreviewPinned: Boolean,
    onScaleChange: (Float) -> Unit,
    onBlurRadiusChange: (Int) -> Unit,
    onLandscapeToggle: (Boolean) -> Unit,
    onShowEdgeIndicatorToggle: (Boolean) -> Unit,
    onEdgeIndicatorAlphaChange: (Float) -> Unit,
    onEdgeIndicatorWaveToggle: (Boolean) -> Unit,
    onHideOnKeyboardToggle: (Boolean) -> Unit,
    onTriggerWidthChange: (Int) -> Unit,
    onTriggerHeightChange: (Int) -> Unit,
    onTriggerOffsetChange: (Int) -> Unit,
    onGestureZonePreviewToggle: (Boolean) -> Unit,
    onWindowSizePreviewToggle: (Boolean) -> Unit,
    onTestOverlayClick: () -> Unit
) {
    val portraitW = (PlayerOverlayGeometry.PORTRAIT_BASE_WIDTH_DP * settings.scaleFactor).roundToInt()
    val portraitH = (PlayerOverlayGeometry.PORTRAIT_BASE_HEIGHT_DP * settings.scaleFactor).roundToInt()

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
                text = "Размер окна и зона жеста",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )

            if (!a11yRunning) {
                Text(
                    text = if (a11yEnabledInSettings) {
                        "Сервис спец. возможностей включён в настройках, но система его не запустила — выключи и снова включи тумблер OriginPlayer в Спец. возможностях."
                    } else {
                        "Включи «Спец. возможности (Blur & Edge)» выше, чтобы видеть предпросмотр прямо поверх экрана и блокировать жест «Назад»."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = accent
                )
            } else {
                Text(
                    text = "Полоска: " +
                        (if (triggerAttached) "активна" else "скрыта") +
                        " • Клавиатура: " +
                        (if (keyboardVisible) "открыта" else "скрыта") +
                        " • Живой блюр: " +
                        (if (crossWindowBlurEnabled) "вкл" else "откл. системой"),
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFB5F1CC)
                )
            }
            if (!overlayError.isNullOrBlank()) {
                Text(
                    text = "Ошибка оверлея: $overlayError",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFFFB4AB)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Предпросмотр области жеста", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "Подсветить зону блокировки жеста «Назад» у правого края",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = gestureZonePreviewPinned,
                    onCheckedChange = onGestureZonePreviewToggle,
                    enabled = a11yRunning,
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
                    Text("Предпросмотр размеров окна", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "Показать реальные границы окна плеера поверх экрана",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = windowSizePreviewPinned,
                    onCheckedChange = onWindowSizePreviewToggle,
                    enabled = a11yRunning,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = onAccent,
                        checkedTrackColor = accent
                    )
                )
            }

            Column {
                Text(
                    text = "Масштаб плеера: ${(settings.scaleFactor * 100).roundToInt()}% (${portraitW}×${portraitH} dp)",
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
                Text(
                    text = if (settings.blurRadiusDp > 0) {
                        "Сила живого размытия: ${settings.blurRadiusDp} dp"
                    } else {
                        "Сила живого размытия: выкл"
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

            Column {
                Text(
                    text = "Ширина зоны свайпа: ${settings.triggerWidthDp} dp",
                    style = MaterialTheme.typography.bodyMedium
                )
                Slider(
                    value = settings.triggerWidthDp.toFloat(),
                    onValueChange = { onTriggerWidthChange(it.roundToInt()) },
                    valueRange = 12f..40f,
                    colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent)
                )
            }

            Column {
                Text(
                    text = "Высота зоны свайпа: ${settings.triggerHeightDp} dp",
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    text = "Системный жест «Назад» блокируется внутри зоны (лимит Android — 200 dp)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Slider(
                    value = settings.triggerHeightDp.toFloat(),
                    onValueChange = { onTriggerHeightChange(it.roundToInt()) },
                    valueRange = 72f..200f,
                    colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent)
                )
            }

            Column {
                Text(
                    text = "Отступ зоны снизу: ${settings.triggerBottomOffsetDp} dp",
                    style = MaterialTheme.typography.bodyMedium
                )
                Slider(
                    value = settings.triggerBottomOffsetDp.toFloat(),
                    onValueChange = { onTriggerOffsetChange(it.roundToInt()) },
                    valueRange = 24f..320f,
                    colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Тонкий индикатор у края", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "Едва заметная полоска, чтобы помнить где свайпать",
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
                        text = "Яркость индикатора: ${(settings.edgeIndicatorAlpha * 100f).roundToInt()}%",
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
                        Text("MD3E-волна при воспроизведении", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Плавная вертикальная волна пока играет музыка (пауза при выключенном экране)",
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

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Скрывать при клавиатуре", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "Прятать полоску жеста и не открывать плеер при открытой клавиатуре",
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
                    Text("Горизонтальный режим", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "Компактная колонка справа в ландшафте",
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

            // Edge glow row removed

            FilledTonalButton(
                onClick = onTestOverlayClick,
                enabled = a11yRunning,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = accent,
                    contentColor = onAccent
                )
            ) {
                Text(
                    text = "Тест шторки с живым размытием",
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}
