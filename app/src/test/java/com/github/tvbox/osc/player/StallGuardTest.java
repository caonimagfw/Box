package com.github.tvbox.osc.player;

import org.junit.Test;
import static org.junit.Assert.*;

public class StallGuardTest {
    @Test public void thresholdIsMeasuredFromFirstStationaryBufferSample() {
        StallGuard guard = new StallGuard();
        guard.sample(0, 0, true, false);
        guard.sample(500, 500, true, false);
        for (long t = 1000; t < 11000; t += 500) assertFalse(guard.sample(t, 500, true, true));
        assertFalse(guard.sample(10999, 500, true, true));
        assertTrue(guard.sample(11000, 500, true, true));
        assertFalse(guard.sample(11000, 500, true, true));
        for (long t = 11500; t <= 30000; t += 500) assertFalse(guard.sample(t, 500, true, true));
    }

    @Test public void claimSurvivesRebuildUntilThreeSecondsOfProgress() {
        StallGuard guard = new StallGuard(1000);
        guard.claim();
        guard.interrupt();
        for (long t = 0; t < 3000; t += 500) {
            guard.sample(t, t, true, false);
            assertTrue(guard.claimed());
        }
        guard.sample(3000, 3000, true, false);
        assertFalse(guard.claimed());
        assertFalse(guard.sample(3500, 3000, true, true));
        assertTrue(guard.sample(4500, 3000, true, true));
        guard.reset();
        assertFalse(guard.claimed());
    }

    @Test public void pauseGapInitialBufferAndMovingPositionDoNotTrigger() {
        StallGuard guard = new StallGuard(500);
        for (int t = 0; t < 2000; t += 500) assertFalse(guard.sample(t, 0, true, true));
        guard.sample(2000, 500, true, false);
        assertFalse(guard.sample(2500, 500, true, true));
        assertFalse(guard.sample(5000, 500, true, true));
        guard.sample(5500, 1000, true, false);
        assertFalse(guard.sample(6000, 1000, true, true));
        assertFalse(guard.sample(6500, 1000, false, true));
        for (int t = 7000; t < 12000; t += 500) assertFalse(guard.sample(t, t, true, true));
    }

    @Test public void vodAutoRefreshIsIndependentFromLiveAutoRefresh() {
        assertTrue(StallGuard.VOD_AUTO_REFRESH_ENABLED);
        assertFalse(StallGuard.AUTO_REFRESH_ENABLED);
    }
}
