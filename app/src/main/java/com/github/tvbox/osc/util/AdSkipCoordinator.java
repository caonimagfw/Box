package com.github.tvbox.osc.util;

import com.orhanobut.hawk.Hawk;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Process-wide VOD auto-skip coordinator. Playlist analysis is opportunistic:
 * it never issues extra network requests.
 */
public final class AdSkipCoordinator {
    private static final AdSkipSession SESSION = new AdSkipSession();
    private static volatile boolean restoring;
    private static volatile boolean buffering;

    private AdSkipCoordinator() {
    }

    public static void begin(String originUrl, Map<String, String> headers, int playerType) {
        boolean purify = Hawk.get(HawkConfig.VIDEO_PURIFY, true);
        // Seek accuracy is only trusted for Exo until Sony kernel checks land.
        boolean enable = purify && playerType == 2;
        SESSION.reset(originUrl, headers, enable);
        restoring = false;
        buffering = false;
    }

    public static void cancel() {
        SESSION.reset(null, null, false);
        restoring = false;
        buffering = false;
    }

    public static boolean isRestoring() {
        return restoring;
    }

    public static void finishRestore() {
        restoring = false;
        SESSION.disable();
    }

    public static void onPlaylist(String raw, String baseUrl) {
        if (!SESSION.isEnabled()) {
            return;
        }
        try {
            SESSION.setAnalysis(AdSkipDetector.analyze(raw, baseUrl, Collections.<String>emptyList()));
        } catch (Throwable ignored) {
            SESSION.disable();
        }
    }

    public static void noteUserSeek() {
        SESSION.noteUserSeek();
    }

    public static void setBuffering(boolean value) {
        buffering = value;
    }

    public static long onProgress(long positionMs, long durationMs, boolean paused, boolean dragging, long etMs) {
        return SESSION.onProgress(positionMs, durationMs, paused, dragging, buffering, etMs,
                System.currentTimeMillis());
    }

    public static boolean shouldRestoreOriginal() {
        if (!SESSION.shouldRestoreAfterError(System.currentTimeMillis())) {
            return false;
        }
        restoring = true;
        return true;
    }

    public static String originUrl() {
        return SESSION.getOriginUrl();
    }

    public static HashMap<String, String> originHeaders() {
        Map<String, String> src = SESSION.getOriginHeaders();
        if (src == null || src.isEmpty()) {
            return null;
        }
        return new HashMap<String, String>(src);
    }
}
