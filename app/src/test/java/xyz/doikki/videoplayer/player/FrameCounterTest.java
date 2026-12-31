package xyz.doikki.videoplayer.player;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class FrameCounterTest {
    @Test public void preservesRealZeroAndBothIntegerWidths() {
        assertEquals("0", FrameCounter.format(0));
        assertEquals("0", FrameCounter.format(0L));
        assertEquals("73", FrameCounter.format(73));
        assertEquals("2147483648", FrameCounter.format(2_147_483_648L));
    }

    @Test public void invalidCountersAreNotReportedAsZero() {
        for (Object value : new Object[]{null, -1, -1L, "0", 0.0, false}) {
            assertEquals("unavailable", FrameCounter.format(value));
        }
    }
}
