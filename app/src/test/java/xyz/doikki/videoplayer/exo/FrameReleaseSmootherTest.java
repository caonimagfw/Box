package xyz.doikki.videoplayer.exo;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class FrameReleaseSmootherTest {
    private static final long FRAME_US = 41_708;
    private static final long BASE_NS = 1_000_000_000L;

    private static long release(long frame) {
        return BASE_NS + frame * FRAME_US * 1000L;
    }

    @Test public void filtersVsyncSnapGlitchKeepingEvenCadence() {
        FrameReleaseSmoother smoother = new FrameReleaseSmoother();
        for (long frame = 0; frame < 20; frame++) {
            smoother.adjust(frame * FRAME_US, release(frame), 0, true);
        }
        long previous = smoother.adjust(20 * FRAME_US, release(20), 0, true);
        // Frame 21 snapped onto frame 20's vsync: 41.7ms early.
        long glitch = smoother.adjust(21 * FRAME_US, release(20), 0, true);
        long spacingMs = (glitch - previous) / 1_000_000L;
        assertTrue(spacingMs >= 38 && spacingMs <= 42);
    }

    @Test public void resetsOnLargeJumpAndPassesThroughWhenInactiveOrImmediate() {
        FrameReleaseSmoother smoother = new FrameReleaseSmoother();
        smoother.adjust(0, release(0), 0, true);
        long seeked = release(0) + 500_000_000L;
        assertEquals(seeked, smoother.adjust(FRAME_US, seeked, 0, true));
        assertEquals(release(5), smoother.adjust(5 * FRAME_US, release(5), 0, false));
        long now = release(6);
        assertEquals(now, smoother.adjust(6 * FRAME_US, now, now, true));
    }

    @Test public void firstSamplePassesThroughUnchanged() {
        FrameReleaseSmoother smoother = new FrameReleaseSmoother();
        assertEquals(release(3), smoother.adjust(3 * FRAME_US, release(3), 0, true));
    }

    @Test public void dropsRepeatedOrEarlierTimestampsOnly() {
        FrameReleaseSmoother smoother = new FrameReleaseSmoother();
        assertFalse(smoother.shouldDrop(80_000, true));
        assertFalse(smoother.shouldDrop(120_000, true));
        assertTrue(smoother.shouldDrop(120_000, true));
        assertTrue(smoother.shouldDrop(80_000, true));
        assertFalse(smoother.shouldDrop(160_000, true));
        assertFalse(smoother.shouldDrop(240_000, true));
    }

    @Test public void seekBackwardAndInactiveFramesAreNeverDropped() {
        FrameReleaseSmoother smoother = new FrameReleaseSmoother();
        assertFalse(smoother.shouldDrop(5_000_000, true));
        assertFalse(smoother.shouldDrop(3_000_000, true));
        assertFalse(smoother.shouldDrop(3_000_000, false));
        assertFalse(smoother.shouldDrop(3_000_000, true));
    }

    @Test public void passthroughKeepsExoReleaseTimesAndNeverDrops() {
        FrameReleaseSmoother smoother = new FrameReleaseSmoother(true);
        for (long frame = 0; frame < 20; frame++) {
            assertEquals(release(frame), smoother.adjust(frame * FRAME_US, release(frame), 0, true));
        }
        assertEquals(release(20), smoother.adjust(21 * FRAME_US, release(20), 0, true));
        assertFalse(smoother.shouldDrop(120_000, true));
        assertFalse(smoother.shouldDrop(120_000, true));
        assertFalse(smoother.shouldDrop(80_000, true));
    }
}
