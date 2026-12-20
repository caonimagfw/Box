package xyz.doikki.videoplayer.exo;

/**
 * Smooths the presentation-time to release-time offset so SurfaceFlinger, not Choreographer, picks the vsync,
 * and rejects frames whose timestamp does not advance past the last rendered frame.
 */
final class FrameReleaseSmoother {
    private static final long RESET_THRESHOLD_NS = 50_000_000L;
    private static final long IMMEDIATE_RELEASE_NS = 1_000_000L;
    private static final long SEEK_BACKWARD_US = 1_000_000L;
    private static final int SMOOTHING_FACTOR = 16;

    private final boolean passthrough;
    private boolean hasOffset;
    private long offsetNs;
    private boolean hasRendered;
    private long lastRenderedUs;

    FrameReleaseSmoother() {
        this(false);
    }

    /** @param passthrough true to keep ExoPlayer's own vsync-snapped release times and never drop frames */
    FrameReleaseSmoother(boolean passthrough) {
        this.passthrough = passthrough;
    }

    void reset() {
        hasOffset = false;
        hasRendered = false;
    }

    /**
     * Returns whether a frame must be dropped because its timestamp is not after the last rendered frame.
     * SurfaceFlinger clamps such a buffer to the previous desired time and flashes it for one vsync.
     */
    boolean shouldDrop(long presentationTimeUs, boolean active) {
        if (passthrough) return false;
        if (!active) {
            reset();
            return false;
        }
        // A large backward jump is a seek or loop, not a stray frame.
        if (hasRendered && presentationTimeUs <= lastRenderedUs
                && lastRenderedUs - presentationTimeUs < SEEK_BACKWARD_US) {
            return true;
        }
        hasRendered = true;
        lastRenderedUs = presentationTimeUs;
        return false;
    }

    /**
     * @param presentationTimeUs frame timestamp in microseconds
     * @param releaseTimeNs release time chosen by ExoPlayer, in {@link System#nanoTime()} base
     * @param nowNs current {@link System#nanoTime()}
     * @param active false when the renderer is not started or not at 1.0x speed
     * @return release time to pass to MediaCodec, in nanoseconds
     */
    long adjust(long presentationTimeUs, long releaseTimeNs, long nowNs, boolean active) {
        if (passthrough) return releaseTimeNs;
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
            return releaseTimeNs;
        }
        offsetNs += (sampleNs - offsetNs) / SMOOTHING_FACTOR;
        return presentationNs + offsetNs;
    }
}
