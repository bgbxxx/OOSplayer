# OriginPlayer R8/ProGuard rules
-keep class com.bgbxxx.originplayer.media.MediaHubService { *; }
-keep class com.bgbxxx.originplayer.service.EdgeAccessibilityService { *; }
-keep class com.bgbxxx.originplayer.blur.ProgressiveBlurBackdropView {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
}
-keep class com.bgbxxx.originplayer.blur.SmoothFadeListContainer {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
}
-keep class com.bgbxxx.originplayer.overlay.EdgeTriggerView { *; }
-keep class com.bgbxxx.originplayer.overlay.WindowSizePreviewView { *; }
-keep class com.bgbxxx.originplayer.overlay.PlayerOverlayView { *; }
-keep enum com.bgbxxx.originplayer.theme.ColorSourceMode { *; }
