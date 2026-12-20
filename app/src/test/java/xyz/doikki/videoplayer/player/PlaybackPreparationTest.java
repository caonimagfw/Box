package xyz.doikki.videoplayer.player;

import org.junit.Test;

import static org.junit.Assert.*;
import static xyz.doikki.videoplayer.player.PlaybackPreparation.Action.*;

public class PlaybackPreparationTest {
    @Test public void aliPreparedSignalsAndSeekCompletionAreConsumedOnce() {
        PlaybackPreparation state = new PlaybackPreparation(8100L);
        assertEquals(SEEK, state.prepared(9000));
        assertEquals(IGNORE, state.prepared(9000));
        assertFalse(state.acceptPosition());
        assertEquals(READY, state.seekComplete());
        assertEquals(IGNORE, state.seekComplete());
        assertTrue(state.acceptPosition());
        state.seeking();
        assertFalse(state.acceptPosition());
        assertEquals(IGNORE, state.seekComplete());
        assertTrue(state.acceptPosition());
    }

    @Test public void systemPauseDuringSeekSurvivesCompletion() {
        PlaybackPreparation state = new PlaybackPreparation(500L);
        assertEquals(SEEK, state.prepared(-1));
        assertFalse(state.requestPlay(true));
        assertFalse(state.requestPlay(false));
        assertEquals(READY, state.seekComplete());
        assertFalse(state.shouldStart());
        assertTrue(state.requestPlay(true));
    }

    @Test public void cancelledSeekCannotRestartPlayback() {
        PlaybackPreparation state = new PlaybackPreparation(1L);
        assertEquals(SEEK, state.prepared(0));
        state.cancel();
        assertEquals(IGNORE, state.seekComplete());
        assertFalse(state.shouldStart());
        assertEquals(IGNORE, state.prepared(100));
    }

    @Test public void ijkOnlyOverridesAutoStartForExplicitResume() {
        PlaybackPreparation ordinary = new PlaybackPreparation(null);
        assertFalse(ordinary.controlsStart());
        assertEquals(READY, ordinary.prepared(0));
        PlaybackPreparation zero = new PlaybackPreparation(0L);
        assertTrue(zero.controlsStart());
        assertEquals(READY, zero.prepared(0));
        assertTrue(zero.shouldStart());
        assertEquals(IGNORE, zero.prepared(0));
    }

    @Test public void outOfRangeNeverStarts() {
        for (long target : new long[]{-1, 300, 301}) {
            PlaybackPreparation state = new PlaybackPreparation(target);
            assertEquals(ERROR, state.prepared(300));
            assertFalse(state.shouldStart());
        }
    }

    @Test public void loadingOnlyForwardsPairedPlaybackEvents() {
        PlaybackPreparation state = new PlaybackPreparation(200L);
        assertFalse(state.loadingChanged(true, false));
        assertEquals(SEEK, state.prepared(500));
        assertFalse(state.loadingChanged(true, true));
        assertEquals(READY, state.seekComplete());
        assertFalse(state.loadingChanged(false, true));
        assertTrue(state.loadingChanged(true, true));
        assertFalse(state.loadingChanged(true, true));
        assertTrue(state.loadingChanged(false, true));
        assertFalse(state.loadingChanged(false, true));
        state.cancel();
        assertFalse(state.loadingChanged(true, true));
    }

    @Test public void exoStallRefreshBlocksBothRetryBudgets() {
        for (int limit : new int[]{1, 3}) {
            assertFalse(PlaybackPreparation.canRetry(true, 0, limit));
            assertTrue(PlaybackPreparation.canRetry(false, limit - 1, limit));
            assertFalse(PlaybackPreparation.canRetry(false, limit, limit));
        }
    }

    @Test public void exoRetriesPreservePendingTargetThenUseLatestSeekablePosition() {
        PlaybackPreparation state = new PlaybackPreparation(500L);
        assertEquals(Long.valueOf(500), state.retryTarget(true, false, 0));
        assertEquals(Long.valueOf(120), state.retryTarget(false, true, 120));
        assertEquals(Long.valueOf(0), state.retryTarget(false, true, 0));
        assertNull(new PlaybackPreparation(null).retryTarget(false, false, 400));
    }
}
