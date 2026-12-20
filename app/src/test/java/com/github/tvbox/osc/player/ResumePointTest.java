package com.github.tvbox.osc.player;

import org.junit.Test;
import static org.junit.Assert.*;

public class ResumePointTest {
    @Test public void rebuildingKeepsConfirmedPointButChangingEpisodeClearsIt() {
        ResumePoint point = new ResumePoint();
        point.bind("one");
        assertTrue(point.sample(100, 5300, 10000, 1));
        point.bind("one");
        assertFalse(point.sample(200, 0, 10000, 1));
        assertFalse(point.sample(300, 9900, 10000, 1));
        assertEquals(Long.valueOf(5300), point.target());
        point.bind("two");
        assertNull(point.target());
    }

    @Test public void seekBackToZeroOverridesHistoryButIsNotSavedBeforeProgress() {
        ResumePoint point = new ResumePoint();
        point.bind("episode");
        point.sample(0, 9000, 12000, 1);
        point.seek(0, 100);
        assertFalse(point.sample(110, 9000, 12000, 1));
        assertFalse(point.sample(120, 0, 12000, 1));
        assertEquals(Long.valueOf(0), point.target());
        assertEquals(Long.valueOf(9000), point.confirmed());
        assertTrue(point.sample(620, 500, 12000, 1));
        assertEquals(Long.valueOf(500), point.confirmed());
    }

    @Test public void zeroIsValidAndUnknownDurationIsNotProgress() {
        ResumePoint point = new ResumePoint();
        point.bind("episode");
        assertFalse(point.sample(0, 120, -1, 1));
        assertNull(point.target());
        assertTrue(point.sample(500, 0, 15000, 1));
        assertEquals(Long.valueOf(0), point.target());
        point.bind(null);
        assertNull(point.confirmed());
    }
}
