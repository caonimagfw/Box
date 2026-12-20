package com.github.tvbox.osc.ui.activity;

import com.github.tvbox.osc.bean.LiveChannelItem;
import com.github.tvbox.osc.player.StallGuard;

final class LivePlaybackTimeout {
    enum Action { NONE, CHANGE_SOURCE, REPLAY, REPLAY_STALL }

    private final LiveChannelItem channel;
    private final int source;
    private final boolean enabled;
    private StallGuard guard;
    private long thresholdMs;
    private Action pending = Action.NONE;
    private long deadlineMs;
    private boolean sampling;
    private boolean buffering;
    private boolean advanced;
    private boolean observed;
    private long lastPosition = -1;

    LivePlaybackTimeout(LiveChannelItem channel, boolean enabled, int setting, boolean recovering) {
        this.channel = channel;
        source = channel.getSourceIndex();
        this.enabled = enabled;
        configure(setting);
        if (recovering) guard.claim();
    }

    boolean matches(LiveChannelItem current) {
        return channel == current && source == current.getSourceIndex();
    }

    void configure(int setting) {
        long threshold = setting == 0 ? 30_000L : setting * 5_000L;
        if (threshold == thresholdMs) return;
        boolean claimed = guard != null && guard.claimed();
        thresholdMs = threshold;
        guard = new StallGuard(threshold);
        if (claimed) guard.claim();
    }

    void interrupt() {
        sampling = false;
        buffering = false;
        breakContinuity();
    }

    void breakContinuity() {
        lastPosition = -1;
        boolean claimed = guard.claimed();
        guard.reset();
        if (claimed) guard.claim();
    }

    void cancelChangeSource() {
        if (pending == Action.CHANGE_SOURCE) pending = Action.NONE;
    }

    boolean observed() {
        return observed;
    }

    boolean changesBuffering(boolean next) {
        return !sampling || buffering != next;
    }

    void playing() {
        pending = Action.NONE;
        sampling = true;
        buffering = false;
    }

    void waiting(long uptimeMs, int setting, boolean isBuffering, boolean error) {
        configure(setting);
        pending = Action.NONE;
        if (isBuffering) {
            sampling = true;
            buffering = true;
        } else {
            interrupt();
            advanced = false;
        }
        if (enabled && (guard.claimed() || (isBuffering && advanced))) return;
        pending = setting == 0 ? Action.REPLAY : Action.CHANGE_SOURCE;
        deadlineMs = uptimeMs + (error && setting != 0 ? 0 : thresholdMs);
    }

    long delayMs(long uptimeMs, boolean foreground) {
        long delay = pending == Action.NONE ? -1 : Math.max(0, deadlineMs - uptimeMs);
        if (sampling && foreground && (delay < 0 || delay > 500)) return 500;
        return delay;
    }

    Action tick(long uptimeMs, long elapsedMs, long position, boolean eligible) {
        observed = false;
        if (sampling) {
            if (eligible && !buffering && lastPosition >= 0 && position > lastPosition) advanced = true;
            lastPosition = eligible ? position : -1;
            observed = guard.sample(elapsedMs, position, eligible, buffering);
        }
        if (pending != Action.NONE && uptimeMs >= deadlineMs) {
            Action action = pending;
            pending = Action.NONE;
            sampling = false;
            return action;
        }
        if (!observed || !enabled || !advanced) return Action.NONE;
        sampling = false;
        return Action.REPLAY_STALL;
    }
}
