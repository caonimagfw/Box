package com.github.tvbox.osc.util;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * One VOD episode worth of auto-skip state. Fail open: any uncertainty disables further seeks.
 */
public final class AdSkipSession {
    public static final long SEEK_SETTLE_MS = 2500L;
    public static final long SEEK_TOLERANCE_MS = 2500L;
    public static final long SKIP_ERROR_WINDOW_MS = 8000L;
    public static final long DURATION_TOLERANCE_MS = 2000L;
    public static final double DURATION_TOLERANCE_RATIO = 0.02d;

    private boolean enabled;
    private boolean disabled;
    private boolean durationChecked;
    private boolean seeking;
    private boolean restoreUsed;
    private boolean userSeekPending;
    private String originUrl;
    private Map<String, String> originHeaders = Collections.emptyMap();
    private List<AdSkipDetector.Range> ranges = Collections.emptyList();
    private final Set<Integer> attempted = new HashSet<Integer>();
    private long playlistDurationMs;
    private long lastPos = -1L;
    private long seekTarget = -1L;
    private long seekStartedAt;
    private long lastSkipAt = -1L;

    public void reset(String originUrl, Map<String, String> headers, boolean enabled) {
        this.enabled = enabled;
        this.disabled = !enabled;
        this.durationChecked = false;
        this.seeking = false;
        this.restoreUsed = false;
        this.userSeekPending = false;
        this.originUrl = originUrl;
        this.originHeaders = copyHeaders(headers);
        this.ranges = Collections.emptyList();
        this.attempted.clear();
        this.playlistDurationMs = 0L;
        this.lastPos = -1L;
        this.seekTarget = -1L;
        this.seekStartedAt = 0L;
        this.lastSkipAt = -1L;
    }

    public void setAnalysis(AdSkipDetector.Result result) {
        if (disabled || result == null || result.passthrough || result.skippable.isEmpty()) {
            this.ranges = Collections.emptyList();
            this.playlistDurationMs = result == null ? 0L : result.playlistDurationMs;
            return;
        }
        this.playlistDurationMs = result.playlistDurationMs;
        this.ranges = new ArrayList<AdSkipDetector.Range>(result.skippable);
    }

    public void noteUserSeek() {
        userSeekPending = true;
        seeking = false;
    }

    public boolean isEnabled() {
        return enabled && !disabled;
    }

    public String getOriginUrl() {
        return originUrl;
    }

    public Map<String, String> getOriginHeaders() {
        return originHeaders;
    }

    /**
     * @return seek target in ms, or -1 if no seek
     */
    public long onProgress(long positionMs, long durationMs, boolean paused, boolean dragging,
                           boolean buffering, long etMs, long nowMs) {
        if (disabled || !enabled || ranges.isEmpty()) {
            lastPos = positionMs;
            return -1L;
        }
        if (paused || dragging || buffering || durationMs <= 0L || positionMs < 0L) {
            return -1L;
        }
        if (etMs > 0L && positionMs + etMs >= durationMs) {
            lastPos = positionMs;
            return -1L;
        }
        if (!durationChecked) {
            if (playlistDurationMs > 0L) {
                long tol = Math.max(DURATION_TOLERANCE_MS, (long) (playlistDurationMs * DURATION_TOLERANCE_RATIO));
                if (Math.abs(durationMs - playlistDurationMs) > tol) {
                    disabled = true;
                    lastPos = positionMs;
                    return -1L;
                }
            }
            durationChecked = true;
        }
        if (seeking) {
            if (Math.abs(positionMs - seekTarget) <= SEEK_TOLERANCE_MS) {
                seeking = false;
                lastPos = positionMs;
                return -1L;
            }
            if (nowMs - seekStartedAt > SEEK_SETTLE_MS) {
                disabled = true;
                seeking = false;
                lastPos = positionMs;
                return -1L;
            }
            return -1L;
        }
        if (userSeekPending) {
            markContainingAttempted(positionMs);
            userSeekPending = false;
            lastPos = positionMs;
            return -1L;
        }
        if (lastPos < 0L) {
            lastPos = positionMs;
            return -1L;
        }
        for (int i = 0; i < ranges.size(); i++) {
            if (attempted.contains(i)) {
                continue;
            }
            AdSkipDetector.Range range = ranges.get(i);
            if (etMs > 0L && range.endMs + etMs >= durationMs) {
                attempted.add(i);
                continue;
            }
            boolean crossed = lastPos < range.startMs && positionMs >= range.startMs && positionMs < range.endMs;
            if (!crossed) {
                continue;
            }
            attempted.add(i);
            seeking = true;
            seekTarget = range.endMs;
            seekStartedAt = nowMs;
            lastSkipAt = nowMs;
            lastPos = positionMs;
            return range.endMs;
        }
        lastPos = positionMs;
        return -1L;
    }

    public boolean shouldRestoreAfterError(long nowMs) {
        if (restoreUsed || lastSkipAt < 0L || originUrl == null || originUrl.isEmpty()) {
            return false;
        }
        if (nowMs - lastSkipAt > SKIP_ERROR_WINDOW_MS) {
            return false;
        }
        restoreUsed = true;
        disabled = true;
        enabled = false;
        seeking = false;
        return true;
    }

    public void disable() {
        disabled = true;
        enabled = false;
        seeking = false;
    }

    private void markContainingAttempted(long positionMs) {
        for (int i = 0; i < ranges.size(); i++) {
            AdSkipDetector.Range range = ranges.get(i);
            if (positionMs >= range.startMs && positionMs < range.endMs) {
                attempted.add(i);
            }
        }
    }

    private static Map<String, String> copyHeaders(Map<String, String> headers) {
        if (headers == null || headers.isEmpty()) {
            return Collections.emptyMap();
        }
        return Collections.unmodifiableMap(new HashMap<String, String>(headers));
    }
}
