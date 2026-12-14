package com.github.tvbox.osc.player.controller;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class VodControllerPolicyTest {

    @Test
    public void clockPollingStopsWhenAllClockUiHiddenOrWindowInvisible() {
        assertFalse(VodController.shouldPollClock(true, false, false, false));
        assertFalse(VodController.shouldPollClock(false, true, true, true));
        assertTrue(VodController.shouldPollClock(true, true, false, false));
        assertTrue(VodController.shouldPollClock(true, false, true, false));
        assertTrue(VodController.shouldPollClock(true, false, false, true));
    }

    @Test
    public void speedPollingStopsWhenControlsScreenDisplayAndBufferingAllHidden() {
        assertFalse(VodController.shouldPollSpeed(true, false, false, false));
        assertFalse(VodController.shouldPollSpeed(false, true, true, true));
        assertTrue(VodController.shouldPollSpeed(true, true, false, false));
        assertTrue(VodController.shouldPollSpeed(true, false, true, false));
        assertTrue(VodController.shouldPollSpeed(true, false, false, true));
    }
}
