package xyz.doikki.videoplayer.exo;

import androidx.media3.common.C;
import androidx.media3.common.PlaybackException;

final class ExoRetryPolicy {
    static final int MAX_NETWORK_RETRIES = 3;
    static final int MAX_LOAD_RETRIES = 4;
    private static final long[] PLAYER_RETRY_DELAYS_MS = {1_000L, 2_000L, 4_000L};
    private static final long LOAD_RETRY_DELAY_STEP_MS = 500;

    private ExoRetryPolicy() {
    }

    static boolean isRetryableNetworkError(int errorCode, int httpStatus) {
        switch (errorCode) {
            case PlaybackException.ERROR_CODE_IO_UNSPECIFIED:
            case PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED:
            case PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT:
                return true;
            case PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS:
                if (httpStatus < 0) return true;
                return httpStatus >= 500 || httpStatus == 408 || httpStatus == 429;
            default:
                return false;
        }
    }

    static long playerRetryDelayMs(int retryIndex) {
        int index = Math.max(0, Math.min(retryIndex, PLAYER_RETRY_DELAYS_MS.length - 1));
        return PLAYER_RETRY_DELAYS_MS[index];
    }

    static boolean isFatalHttpStatus(int httpStatus) {
        return httpStatus == 403 || httpStatus == 404 || httpStatus == 410;
    }

    static long loadRetryDelayMs(int errorCount) {
        if (errorCount <= 0 || errorCount > MAX_LOAD_RETRIES) return C.TIME_UNSET;
        return LOAD_RETRY_DELAY_STEP_MS * errorCount;
    }
}
