package com.github.tvbox.osc.player;

public final class SystemPlaybackRecovery {
    private static final long WINDOW_MS = 45_000;
    private static final long[] RETRY_DELAYS_MS = {1_000, 2_000, 4_000};

    private long deadline;
    private int attempts;
    private boolean scheduled;
    private boolean stopped;

    public void reset() {
        deadline = 0;
        attempts = 0;
        scheduled = false;
        stopped = false;
    }

    public long schedule(long now) {
        if (scheduled || stopped || attempts >= RETRY_DELAYS_MS.length) return -1;
        if (deadline == 0) deadline = now + WINDOW_MS;
        long delay = RETRY_DELAYS_MS[attempts];
        if (delay >= remaining(now)) return -1;
        scheduled = true;
        return delay;
    }

    public boolean begin(long now) {
        if (!scheduled || stopped || remaining(now) == 0) return false;
        scheduled = false;
        attempts++;
        return true;
    }

    public long remaining(long now) {
        return Math.max(0, deadline - now);
    }

    public void recovered() {
        deadline = 0;
        scheduled = false;
    }

    public void resetAttempts() {
        if (stopped || scheduled || deadline != 0) return;
        attempts = 0;
    }

    public void stop() {
        recovered();
        stopped = true;
    }

    public int attempts() {
        return attempts;
    }

    public boolean isScheduled() {
        return scheduled;
    }

    public boolean isRecovering() {
        return deadline != 0;
    }

    public boolean isStopped() {
        return stopped;
    }
}
