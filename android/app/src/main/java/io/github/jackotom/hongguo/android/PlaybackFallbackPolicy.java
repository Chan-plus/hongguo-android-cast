package io.github.jackotom.hongguo.android;

/** Pure policy helpers for TV/phone playback black-screen detection, prewarm defaults, and
 *  decoder fallback progression (VideoView -> Media3 -> libVLC). Kept free of Android UI types
 *  so unit tests can run standalone on any JVM (JDK 11+). */
final class PlaybackFallbackPolicy {
    static final long VIDEO_VIEW_FIRST_FRAME_TIMEOUT_MS = 4500L;
    static final long PREWARM_FIRST_FRAME_TIMEOUT_MS = 3000L;
    static final long AUDIO_ONLY_NO_DIMENSION_TIMEOUT_MS = 2500L;
    static final long MEDIA3_FIRST_FRAME_TIMEOUT_MS = 5500L;

    private PlaybackFallbackPolicy() { }

    /** Older native TV boxes/ROMs (Android 5.0-9.0, e.g. ~2020 Xiaomi TV) frequently expose
     *  single-instance HW MediaCodec / fragile SurfaceFlinger overlays where a 1x1 hidden
     *  prewarm VideoView causes black screen with sound. Default prewarm off there; keep it on
     *  for Android 10+ and phone/WebView flavors. */
    static boolean defaultPrewarmEnabled(boolean nativeUi, int sdkInt) {
        return !(nativeUi && sdkInt < 29);
    }

    /** Returns the next fallback decoder mode ("media3" or "sw"), or null when no further
     *  fallback should be attempted. Respects explicit "hw" (never fall back). */
    static String nextFallbackMode(String requestedDecoderMode,
                                   boolean hasMedia3,
                                   boolean hasVlc,
                                   boolean triedMedia3,
                                   boolean triedVlc) {
        String mode = requestedDecoderMode == null ? "auto" : requestedDecoderMode;
        if ("hw".equals(mode)) {
            return null;
        }
        if ("sw".equals(mode)) {
            return (!triedVlc && hasVlc) ? "sw" : null;
        }
        // For both "media3" and "auto": try Media3 ExoPlayer first (keeps HW accel + reliable
        // onRenderedFirstFrame), then cascade to libVLC CPU software decode if available.
        if (!triedMedia3 && hasMedia3) {
            return "media3";
        }
        if (!triedVlc && hasVlc) {
            return "sw";
        }
        return null;
    }

    /** Returns true when VideoView appears stuck in a silent black-screen state (prepared and
     *  actively playing in the foreground without buffering, yet never rendered a first frame
     *  or reported valid video dimensions within the timeout window). */
    static boolean isVideoViewBlackScreen(boolean prepared,
                                          boolean frameRendered,
                                          boolean buffering,
                                          boolean completed,
                                          boolean userPaused,
                                          boolean foreground,
                                          boolean softActive,
                                          boolean audioOnlyActive,
                                          int videoWidth,
                                          int videoHeight,
                                          long elapsedSinceStartMs,
                                          boolean fromPrewarm) {
        if (!prepared || frameRendered || buffering || completed || userPaused
                || !foreground || softActive || audioOnlyActive) {
            return false;
        }
        if (videoWidth <= 0 || videoHeight <= 0) {
            return elapsedSinceStartMs >= AUDIO_ONLY_NO_DIMENSION_TIMEOUT_MS;
        }
        long threshold = fromPrewarm ? PREWARM_FIRST_FRAME_TIMEOUT_MS : VIDEO_VIEW_FIRST_FRAME_TIMEOUT_MS;
        return elapsedSinceStartMs >= threshold;
    }
}
