package com.github.tvbox.osc.player;

public final class StallGuard {
    public static final boolean AUTO_REFRESH_ENABLED = false;
    public static final boolean VOD_AUTO_REFRESH_ENABLED = true;
    private static final long MAX_GAP_MS = 1_000;
    private static final long STABLE_MS = 3_000;
    private final long thresholdMs;
    private long lastTime = -1;
    private long lastPosition;
    private long bufferingSince = -1;
    private long advancingSince = -1;
    private boolean started;
    private boolean claimed;

    public StallGuard() {
        this(10_000);
    }

    public StallGuard(long thresholdMs) {
        if (thresholdMs <= 0) throw new IllegalArgumentException("thresholdMs");
        this.thresholdMs = thresholdMs;
    }

    public void reset() {
        claimed = false;
        interrupt();
    }

    public void claim() {
        claimed = true;
        interrupt();
    }

    public boolean claimed() {
        return claimed;
    }

    public void interrupt() {
        started = false;
        lastTime = bufferingSince = advancingSince = -1;
    }

    public boolean sample(long nowMs, long positionMs, boolean eligible, boolean buffering) {
        if (!eligible || positionMs < 0) {
            interrupt();
            return false;
        }
        if (lastTime < 0 || nowMs < lastTime || nowMs - lastTime > MAX_GAP_MS
                || positionMs < lastPosition || positionMs - lastPosition > 5_000) {
            interrupt();
            lastTime = nowMs;
            lastPosition = positionMs;
            return false;
        }
        long previousTime = lastTime;
        lastTime = nowMs;
        boolean advanced = positionMs > lastPosition;
        lastPosition = positionMs;
        if (advanced && !buffering) {
            started = true;
            if (advancingSince < 0) advancingSince = previousTime;
            if (nowMs - advancingSince >= STABLE_MS) claimed = false;
        } else {
            advancingSince = -1;
        }
        if (!started || claimed || !buffering || advanced) {
            bufferingSince = -1;
            return false;
        }
        if (bufferingSince < 0) bufferingSince = nowMs;
        if (nowMs - bufferingSince < thresholdMs) return false;
        claim();
        return true;
    }
}
