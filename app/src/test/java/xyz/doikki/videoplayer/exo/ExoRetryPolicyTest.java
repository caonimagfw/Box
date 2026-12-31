package xyz.doikki.videoplayer.exo;

import androidx.media3.common.C;
import androidx.media3.common.PlaybackException;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ExoRetryPolicyTest {
    @Test
    public void networkAndIoErrorsAreRetryableButDecodeAndParseErrorsAreNot() {
        assertTrue(ExoRetryPolicy.isRetryableNetworkError(PlaybackException.ERROR_CODE_IO_UNSPECIFIED, -1));
        assertTrue(ExoRetryPolicy.isRetryableNetworkError(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, -1));
        assertTrue(ExoRetryPolicy.isRetryableNetworkError(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT, -1));
        assertTrue(ExoRetryPolicy.isRetryableNetworkError(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 500));
        assertTrue(ExoRetryPolicy.isRetryableNetworkError(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 503));
        assertTrue(ExoRetryPolicy.isRetryableNetworkError(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 408));
        assertTrue(ExoRetryPolicy.isRetryableNetworkError(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 429));
        assertTrue(ExoRetryPolicy.isRetryableNetworkError(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, -1));
        assertFalse(ExoRetryPolicy.isRetryableNetworkError(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 400));
        assertFalse(ExoRetryPolicy.isRetryableNetworkError(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 403));
        assertFalse(ExoRetryPolicy.isRetryableNetworkError(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 404));
        assertFalse(ExoRetryPolicy.isRetryableNetworkError(PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED, -1));
        assertFalse(ExoRetryPolicy.isRetryableNetworkError(PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED, -1));
        assertFalse(ExoRetryPolicy.isRetryableNetworkError(PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED, -1));
        assertFalse(ExoRetryPolicy.isRetryableNetworkError(PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED, -1));
        assertFalse(ExoRetryPolicy.isRetryableNetworkError(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, -1));
    }

    @Test
    public void playerRetryDelaysBackOffAndCap() {
        assertEquals(3, ExoRetryPolicy.MAX_NETWORK_RETRIES);
        assertEquals(1_000L, ExoRetryPolicy.playerRetryDelayMs(0));
        assertEquals(2_000L, ExoRetryPolicy.playerRetryDelayMs(1));
        assertEquals(4_000L, ExoRetryPolicy.playerRetryDelayMs(2));
        assertEquals(4_000L, ExoRetryPolicy.playerRetryDelayMs(3));
        assertEquals(1_000L, ExoRetryPolicy.playerRetryDelayMs(-1));
    }

    @Test
    public void loadPolicyFailsFastFor403404410AndCapsRetries() {
        assertTrue(ExoRetryPolicy.isFatalHttpStatus(403));
        assertTrue(ExoRetryPolicy.isFatalHttpStatus(404));
        assertTrue(ExoRetryPolicy.isFatalHttpStatus(410));
        assertFalse(ExoRetryPolicy.isFatalHttpStatus(500));
        assertFalse(ExoRetryPolicy.isFatalHttpStatus(503));
        assertEquals(4, ExoRetryPolicy.MAX_LOAD_RETRIES);
        assertEquals(500L, ExoRetryPolicy.loadRetryDelayMs(1));
        assertEquals(1_000L, ExoRetryPolicy.loadRetryDelayMs(2));
        assertEquals(1_500L, ExoRetryPolicy.loadRetryDelayMs(3));
        assertEquals(2_000L, ExoRetryPolicy.loadRetryDelayMs(4));
        assertEquals(C.TIME_UNSET, ExoRetryPolicy.loadRetryDelayMs(5));
        assertEquals(C.TIME_UNSET, ExoRetryPolicy.loadRetryDelayMs(0));
    }
}
