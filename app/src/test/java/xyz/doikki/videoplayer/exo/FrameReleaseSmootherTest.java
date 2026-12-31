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

    private static void assertScheduled(FrameReleaseSmoother smoother, long ptsUs, long offsetNs) {
        long expectedNs = ptsUs * 1000L + offsetNs;
        assertFalse(smoother.shouldDrop(ptsUs, true));
        assertEquals(expectedNs, smoother.adjust(ptsUs, expectedNs, expectedNs - 20_000_000L, true));
    }

    @Test public void preservesRegularVariableAndGappedPresentationTimes() {
        FrameReleaseSmoother film = new FrameReleaseSmoother();
        FrameReleaseSmoother video = new FrameReleaseSmoother();
        for (int i = 0; i < 240; i++) {
            assertScheduled(film, i * 1_000_000L * 1001 / 24_000, BASE_NS);
            assertScheduled(video, i * 1_000_000L / 25, BASE_NS);
        }
        FrameReleaseSmoother smoother = new FrameReleaseSmoother();
        for (long ptsUs : new long[]{0, 40_000, 80_000, 160_000, 200_000, 233_333, 283_333}) {
            assertScheduled(smoother, ptsUs, BASE_NS);
        }
    }

    @Test public void rejectionsKeepLastAcceptedTimeUntilProgressOrLargeRewind() {
        FrameReleaseSmoother smoother = new FrameReleaseSmoother();
        assertScheduled(smoother, 2_000_000, BASE_NS);
        assertTrue(smoother.shouldDrop(2_000_000, true));
        assertTrue(smoother.shouldDrop(1_000_001, true));
        assertTrue(smoother.shouldDrop(1_960_000, true));
        assertScheduled(smoother, 2_040_000, BASE_NS);
        assertScheduled(smoother, 1_040_000, BASE_NS);
    }

    @Test public void explicitResetClearsTimestampAndReleaseOffset() {
        FrameReleaseSmoother smoother = new FrameReleaseSmoother();
        assertScheduled(smoother, 120_000, BASE_NS);
        assertTrue(smoother.shouldDrop(80_000, true));
        smoother.reset();
        assertScheduled(smoother, 80_000, BASE_NS + 10_000_000L);
    }

    @Test public void immediateReleaseKeepsOffsetButInactivePlaybackClearsIt() {
        FrameReleaseSmoother smoother = new FrameReleaseSmoother();
        assertScheduled(smoother, 40_000, BASE_NS);
        assertFalse(smoother.shouldDrop(80_000, true));
        long now = BASE_NS + 90_000_000L;
        assertEquals(now, smoother.adjust(80_000, now, now, true));
        assertTrue(smoother.shouldDrop(80_000, true));
        assertScheduled(smoother, 120_000, BASE_NS);
        assertFalse(smoother.shouldDrop(100_000, false));
        assertEquals(now, smoother.adjust(100_000, now, 0, false));
        assertScheduled(smoother, 80_000, BASE_NS + 10_000_000L);
    }

    @Test public void largeBackwardStepsAndInactiveFramesAreNeverDropped() {
        FrameReleaseSmoother smoother = new FrameReleaseSmoother();
        assertFalse(smoother.shouldDrop(5_000_000, true));
        assertFalse(smoother.shouldDrop(3_000_000, true));
        assertFalse(smoother.shouldDrop(3_000_000, false));
        assertFalse(smoother.shouldDrop(3_000_000, true));
    }
}
