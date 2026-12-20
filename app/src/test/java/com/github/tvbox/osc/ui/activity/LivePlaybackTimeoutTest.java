package com.github.tvbox.osc.ui.activity;

import com.github.tvbox.osc.bean.LiveChannelItem;
import com.github.tvbox.osc.ui.activity.LivePlaybackTimeout.Action;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class LivePlaybackTimeoutTest {
    private final LiveChannelItem channel = new LiveChannelItem();

    private LivePlaybackTimeout started(boolean enabled) {
        LivePlaybackTimeout timeout = new LivePlaybackTimeout(channel, enabled, 1, false);
        timeout.playing();
        timeout.tick(0, 0, 0, true);
        timeout.tick(500, 500, 500, true);
        timeout.waiting(1000, 1, true, false);
        return timeout;
    }

    private void stalledUntil(LivePlaybackTimeout timeout, long start, long end, long position) {
        for (long now = start; now < end; now += 500) {
            assertEquals(Action.NONE, timeout.tick(now, now, position, true));
        }
    }

    @Test
    public void connectionAndIndependentErrorsKeepOriginalActions() {
        for (boolean enabled : new boolean[]{false, true}) {
            LivePlaybackTimeout timeout = new LivePlaybackTimeout(channel, enabled, 2, false);
            timeout.waiting(0, 2, false, false);
            assertEquals(10000, timeout.delayMs(0, true));
            assertEquals(Action.CHANGE_SOURCE, timeout.tick(10000, 10000, -1, false));
            timeout.waiting(11000, 0, false, false);
            assertEquals(Action.REPLAY, timeout.tick(41000, 41000, -1, false));
            timeout = started(enabled);
            timeout.waiting(1500, 1, false, true);
            assertEquals(Action.CHANGE_SOURCE, timeout.tick(1500, 1500, -1, false));
            timeout.waiting(2000, 0, false, true);
            assertEquals(30000, timeout.delayMs(2000, true));
            assertEquals(Action.REPLAY, timeout.tick(32000, 32000, -1, false));
        }
    }

    @Test
    public void observationDoesNotConsumeOrRescheduleOriginalTimeout() {
        LivePlaybackTimeout timeout = started(false);
        stalledUntil(timeout, 1000, 6000, 500);
        assertEquals(Action.CHANGE_SOURCE, timeout.tick(6000, 6000, 500, true));
        assertTrue(timeout.observed());
        timeout = started(false);
        stalledUntil(timeout, 1000, 4000, 500);
        timeout.waiting(4000, 1, true, false);
        stalledUntil(timeout, 4000, 6000, 500);
        assertEquals(Action.NONE, timeout.tick(6000, 6000, 500, true));
        assertTrue(timeout.observed());
        assertEquals(Action.CHANGE_SOURCE, timeout.tick(9000, 9000, 500, true));
    }

    @Test
    public void repeatedBufferingReplaysOnlyOnceWithoutSourceChange() {
        LivePlaybackTimeout timeout = started(true);
        stalledUntil(timeout, 1000, 4000, 500);
        timeout.waiting(4000, 1, true, false);
        stalledUntil(timeout, 4000, 6000, 500);
        assertEquals(Action.REPLAY_STALL, timeout.tick(6000, 6000, 500, true));
        assertEquals(-1, timeout.delayMs(6000, true));
        assertEquals(Action.NONE, timeout.tick(9000, 9000, 500, true));
    }

    @Test
    public void reconstructionCannotLoopUntilThreeSecondsOfProgress() {
        LivePlaybackTimeout timeout = new LivePlaybackTimeout(channel, true, 1, true);
        timeout.waiting(0, 1, false, false);
        assertEquals(-1, timeout.delayMs(0, true));
        timeout.waiting(500, 0, false, true);
        assertEquals(-1, timeout.delayMs(500, true));
        timeout.playing();
        for (long now = 1000; now <= 3500; now += 500) timeout.tick(now, now, now, true);
        timeout.waiting(4000, 1, true, false);
        stalledUntil(timeout, 4000, 10000, 3500);
        timeout.playing();
        for (long now = 10000; now <= 13000; now += 500) timeout.tick(now, now, now - 6500, true);
        timeout.waiting(13500, 1, true, false);
        stalledUntil(timeout, 13500, 18500, 6500);
        assertEquals(Action.REPLAY_STALL, timeout.tick(18500, 18500, 6500, true));
    }

    @Test
    public void movingPositionAndInterruptionPreventReplay() {
        LivePlaybackTimeout timeout = started(true);
        for (long now = 1000; now < 8000; now += 500) {
            assertEquals(Action.NONE, timeout.tick(now, now, now, true));
        }
        stalledUntil(timeout, 8000, 12500, 7500);
        timeout.breakContinuity();
        stalledUntil(timeout, 12500, 19000, 7500);
    }

    @Test
    public void channelOrSourceChangeInvalidatesPendingWork() {
        LivePlaybackTimeout timeout = started(true);
        assertTrue(timeout.matches(channel));
        assertFalse(timeout.matches(new LiveChannelItem()));
        channel.setSourceIndex(1);
        assertFalse(timeout.matches(channel));
    }
}
