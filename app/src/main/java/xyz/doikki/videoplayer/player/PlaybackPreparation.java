package xyz.doikki.videoplayer.player;

public final class PlaybackPreparation {
    public enum Action { IGNORE, SEEK, READY, ERROR }
    private enum Phase { PREPARING, SEEKING, READY, CANCELLED }

    public final Long targetMs;
    private Phase phase = Phase.PREPARING;
    private boolean play = true;
    private boolean seeking;

    public PlaybackPreparation(Long targetMs) {
        this.targetMs = targetMs;
    }

    public boolean controlsStart() {
        return targetMs != null;
    }

    public Action prepared(long durationMs) {
        if (phase != Phase.PREPARING) return Action.IGNORE;
        if (targetMs != null && (targetMs < 0 || (durationMs > 0 && targetMs >= durationMs))) {
            cancel();
            return Action.ERROR;
        }
        if (targetMs != null && targetMs > 0) {
            phase = Phase.SEEKING;
            return Action.SEEK;
        }
        phase = Phase.READY;
        return Action.READY;
    }

    public void seeking() {
        seeking = true;
    }

    public Action seekComplete() {
        seeking = false;
        if (phase != Phase.SEEKING) return Action.IGNORE;
        phase = Phase.READY;
        return Action.READY;
    }

    public boolean acceptPosition() {
        return phase == Phase.READY && !seeking;
    }

    public boolean requestPlay(boolean value) {
        play = value;
        return phase == Phase.READY || (!controlsStart() && phase == Phase.PREPARING);
    }

    public boolean shouldStart() {
        return phase == Phase.READY && play;
    }

    public void cancel() {
        phase = Phase.CANCELLED;
    }

    private boolean buffering;

    public boolean loadingChanged(boolean loading, boolean started) {
        if (loading && (!started || !acceptPosition())) return false;
        if (phase == Phase.CANCELLED || buffering == loading) return false;
        buffering = loading;
        return true;
    }

    public static boolean canRetry(boolean stallRefresh, int attempts, int limit) {
        return !stallRefresh && attempts < limit;
    }

    public Long retryTarget(boolean preparing, boolean seekableVod, long positionMs) {
        if (preparing || !seekableVod || positionMs < 0) return targetMs;
        return positionMs;
    }
}
