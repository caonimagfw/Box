package xyz.doikki.videoplayer.exo;

/**
 * Smooths the presentation-time to release-time offset so SurfaceFlinger, not Choreographer, picks the vsync,
 * and spaces out frames whose timestamps collide with the previous frame.
 */
final class FrameReleaseSmoother {
    private static final long RESET_THRESHOLD_NS = 50_000_000L;
    private static final long IMMEDIATE_RELEASE_NS = 1_000_000L;
    private static final long MIN_INTERVAL_NS = 10_000_000L;
    private static final long MAX_INTERVAL_NS = 100_000_000L;
    private static final int SMOOTHING_FACTOR = 16;

    private boolean hasOffset;
    private long offsetNs;
    private long lastReleaseNs;
    private long lastPresentationNs;
    private long intervalNs;

    void reset() {
        hasOffset = false;
        intervalNs = 0;
    }

    /**
     * @param presentationTimeUs frame timestamp in microseconds
     * @param releaseTimeNs release time chosen by ExoPlayer, in {@link System#nanoTime()} base
     * @param nowNs current {@link System#nanoTime()}
     * @param active false when the renderer is not started or not at 1.0x speed
     * @return release time to pass to MediaCodec, in nanoseconds
     */
    long adjust(long presentationTimeUs, long releaseTimeNs, long nowNs, boolean active) {
        if (!active) {
            reset();
            return releaseTimeNs;
        }
        // Forced renders (first frame, paused seek) use "now"; their offset is meaningless.
        if (releaseTimeNs - nowNs < IMMEDIATE_RELEASE_NS) return releaseTimeNs;
        long presentationNs = presentationTimeUs * 1000L;
        long sampleNs = releaseTimeNs - presentationNs;
        // Vsync snapping errors stay within ~3 vsyncs; larger jumps are seeks, resumes or clock resyncs.
        if (!hasOffset || Math.abs(sampleNs - offsetNs) > RESET_THRESHOLD_NS) {
            hasOffset = true;
            offsetNs = sampleNs;
            intervalNs = 0;
            return remember(presentationNs, releaseTimeNs);
        }
        offsetNs += (sampleNs - offsetNs) / SMOOTHING_FACTOR;
        long smoothedNs = presentationNs + offsetNs;
        long spacingNs = presentationNs - lastPresentationNs;
        if (spacingNs >= MIN_INTERVAL_NS && spacingNs <= MAX_INTERVAL_NS) {
            intervalNs = intervalNs == 0 ? spacingNs : intervalNs + (spacingNs - intervalNs) / SMOOTHING_FACTOR;
        }
        // Some streams stamp a frame with the previous frame's time and leave a hole after it; showing both
        // in one vsync flashes a 1-vsync frame, so shift it into the hole, bounded to one frame of A/V delay.
        if (intervalNs > 0 && smoothedNs - lastReleaseNs < intervalNs / 2) {
            long shiftedNs = lastReleaseNs + intervalNs;
            if (shiftedNs - smoothedNs <= intervalNs * 3 / 2) smoothedNs = shiftedNs;
        }
        return remember(presentationNs, smoothedNs);
    }

    private long remember(long presentationNs, long releaseNs) {
        lastPresentationNs = presentationNs;
        lastReleaseNs = releaseNs;
        return releaseNs;
    }
}
