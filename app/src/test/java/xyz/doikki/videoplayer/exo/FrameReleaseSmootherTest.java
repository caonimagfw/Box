package xyz.doikki.videoplayer.exo;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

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
        assertEquals(true, spacingMs >= 38 && spacingMs <= 42);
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

    @Test public void duplicateTimestampIsShiftedIntoFollowingHole() {
        FrameReleaseSmoother smoother = new FrameReleaseSmoother();
        long[] ptsMs = {0, 40, 80, 120, 120, 160, 240, 280};
        long[] released = new long[ptsMs.length];
        for (int i = 0; i < ptsMs.length; i++) {
            long ptsUs = ptsMs[i] * 1000;
            released[i] = smoother.adjust(ptsUs, BASE_NS + ptsUs * 1000, 0, true);
        }
        for (int i = 1; i < released.length; i++) {
            assertEquals("frame " + i, 40, (released[i] - released[i - 1]) / 1_000_000L);
        }
    }

    @Test public void shiftNeverExceedsOneAndHalfFrames() {
        FrameReleaseSmoother smoother = new FrameReleaseSmoother();
        long first = 0;
        for (long ms = 0; ms <= 400; ms += 40) first = smoother.adjust(ms * 1000, BASE_NS + ms * 1_000_000L, 0, true);
        long second = smoother.adjust(400_000, BASE_NS + 400_000_000L, 0, true);
        long third = smoother.adjust(400_000, BASE_NS + 400_000_000L, 0, true);
        assertEquals(40, (second - first) / 1_000_000L);
        assertEquals(true, third - (BASE_NS + 400_000_000L) <= 60_000_000L);
    }
}
