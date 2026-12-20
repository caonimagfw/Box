package com.github.tvbox.osc.player;

final class ResumePoint {
    private String key;
    private Long confirmed;
    private Long pending;
    private long confirmedAt;
    private long seekAt;
    private long lastSample = -1;
    private long lastSampleAt;

    void bind(String nextKey) {
        if (nextKey == null || !nextKey.equals(key)) {
            confirmed = pending = null;
            key = nextKey;
        }
        lastSample = -1;
    }

    void seek(long target, long now) {
        if (target < 0) return;
        pending = target;
        seekAt = now;
        lastSample = -1;
    }

    boolean sample(long now, long position, long duration, float speed) {
        if (key == null || duration <= 0 || position < 0 || position >= duration) return false;
        float rate = speed > 0 && speed <= 8 ? speed : 1;
        if (pending != null) {
            // 定位请求可能立即回显目标值，需等落点附近的实际推进才能写入历史。
            if (position < pending - 1_000 || position > pending + (now - seekAt) * rate + 1_000) {
                lastSample = -1;
                return false;
            }
            long previous = lastSample;
            long elapsed = now - lastSampleAt;
            lastSample = position;
            lastSampleAt = now;
            if (previous < 0 || position <= previous || position - previous > elapsed * rate + 1_000) return false;
            pending = null;
        } else if (confirmed != null && (position < confirmed
                || position - confirmed > (now - confirmedAt) * rate + 1_000)) {
            return false;
        }
        confirmed = position;
        confirmedAt = now;
        return true;
    }

    Long target() {
        return pending != null ? pending : confirmed;
    }

    Long confirmed() {
        return confirmed;
    }
}
