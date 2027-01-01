# OriginPlayer R8/ProGuard rules
# Shrink dead code/resources without obfuscating names (keeps readable stacktraces & avoids Play Protect heuristics)
-dontobfuscate

# Keep services, custom overlay views, and enums used with valueOf()
-keep class com.bgbxxx.originplayer.media.MediaHubService { *; }
-keep class com.bgbxxx.originplayer.service.EdgeAccessibilityService { *; }
-keep class com.bgbxxx.originplayer.service.OriginPlayerTileService { *; }
-keep class com.bgbxxx.originplayer.overlay.EdgeTriggerView { *; }
-keep class com.bgbxxx.originplayer.overlay.WindowSizePreviewView { *; }
-keep class com.bgbxxx.originplayer.overlay.PlayerOverlayView { *; }
-keep class com.bgbxxx.originplayer.overlay.ExpressiveButtonGroup { *; }
-keep class com.bgbxxx.originplayer.overlay.WavySeekBarView { *; }
-keep class com.bgbxxx.originplayer.overlay.VinylDiscView { *; }
-keep class com.bgbxxx.originplayer.overlay.BackdropBlurView { *; }
-keep class com.bgbxxx.originplayer.overlay.OriginCardActivity { *; }
-keep enum com.bgbxxx.originplayer.theme.ColorSourceMode { *; }
-keep enum com.bgbxxx.originplayer.data.EdgeSide { *; }
-keep enum com.bgbxxx.originplayer.data.PlayerCardStyle { *; }
-keep enum com.bgbxxx.originplayer.data.BlurFallbackMode { *; }
-keep enum com.bgbxxx.originplayer.data.EdgeTriggerVisibility { *; }
-keep enum com.bgbxxx.originplayer.data.MediaAppFilterMode { *; }
# OverlayHostMode is internal-only (no valueOf() lookup)
