package com.github.tvbox.osc.util;

import org.junit.Test;

import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class AdSkipSessionTest {

    private static AdSkipSession armed() {
        AdSkipSession s = new AdSkipSession();
        s.reset("https://vod.example.com/index.m3u8", Collections.singletonMap("UA", "x"), true);
        AdSkipDetector.Result r = new AdSkipDetector.Result(false, 300_000L,
                Collections.singletonList(new AdSkipDetector.Range(60_000L, 78_000L)),
                Collections.<AdSkipDetector.Range>emptyList());
        s.setAnalysis(r);
        return s;
    }

    @Test
    public void skipsOnceWhenCrossingRange() {
        AdSkipSession s = armed();
        assertEquals(-1L, s.onProgress(1_000L, 300_000L, false, false, false, 0L, 0L));
        assertEquals(78_000L, s.onProgress(60_200L, 300_000L, false, false, false, 0L, 10L));
        assertEquals(-1L, s.onProgress(78_100L, 300_000L, false, false, false, 0L, 20L));
        assertEquals(-1L, s.onProgress(90_000L, 300_000L, false, false, false, 0L, 30L));
    }

    @Test
    public void userSeekInsideRangeDoesNotAutoSkip() {
        AdSkipSession s = armed();
        s.onProgress(1_000L, 300_000L, false, false, false, 0L, 0L);
        s.noteUserSeek();
        assertEquals(-1L, s.onProgress(65_000L, 300_000L, false, false, false, 0L, 10L));
        assertEquals(-1L, s.onProgress(70_000L, 300_000L, false, false, false, 0L, 20L));
    }

    @Test
    public void pauseBufferDragAndEtSuppressSkip() {
        AdSkipSession s = armed();
        s.onProgress(1_000L, 300_000L, false, false, false, 0L, 0L);
        assertEquals(-1L, s.onProgress(60_200L, 300_000L, true, false, false, 0L, 10L));
        assertEquals(-1L, s.onProgress(60_200L, 300_000L, false, true, false, 0L, 11L));
        assertEquals(-1L, s.onProgress(60_200L, 300_000L, false, false, true, 0L, 12L));
        assertEquals(-1L, s.onProgress(60_200L, 300_000L, false, false, false, 250_000L, 13L));
    }

    @Test
    public void durationMismatchDisables() {
        AdSkipSession s = armed();
        assertEquals(-1L, s.onProgress(1_000L, 120_000L, false, false, false, 0L, 0L));
        assertFalse(s.isEnabled());
    }

    @Test
    public void seekTimeoutDisables() {
        AdSkipSession s = armed();
        s.onProgress(1_000L, 300_000L, false, false, false, 0L, 0L);
        assertEquals(78_000L, s.onProgress(60_200L, 300_000L, false, false, false, 0L, 100L));
        assertEquals(-1L, s.onProgress(60_500L, 300_000L, false, false, false, 0L, 100L + AdSkipSession.SEEK_SETTLE_MS + 1));
        assertFalse(s.isEnabled());
    }

    @Test
    public void restoreOnceAfterSkipError() {
        AdSkipSession s = armed();
        s.onProgress(1_000L, 300_000L, false, false, false, 0L, 0L);
        s.onProgress(60_200L, 300_000L, false, false, false, 0L, 1000L);
        assertTrue(s.shouldRestoreAfterError(2000L));
        assertFalse(s.shouldRestoreAfterError(2500L));
        assertFalse(s.isEnabled());
        assertEquals("https://vod.example.com/index.m3u8", s.getOriginUrl());
    }

    @Test
    public void firstSampleDoesNotSkip() {
        AdSkipSession s = armed();
        assertEquals(-1L, s.onProgress(61_000L, 300_000L, false, false, false, 0L, 0L));
    }

    @Test
    public void disabledAnalysisYieldsNoSeek() {
        AdSkipSession s = new AdSkipSession();
        s.reset("https://x", null, false);
        AdSkipDetector.Result r = new AdSkipDetector.Result(false, 300_000L,
                Collections.singletonList(new AdSkipDetector.Range(60_000L, 78_000L)),
                Collections.<AdSkipDetector.Range>emptyList());
        s.setAnalysis(r);
        s.onProgress(1_000L, 300_000L, false, false, false, 0L, 0L);
        assertEquals(-1L, s.onProgress(60_200L, 300_000L, false, false, false, 0L, 10L));
    }
}
