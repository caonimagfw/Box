package com.github.tvbox.osc.player;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class SystemPlaybackRecoveryTest {
    @Test
    public void countsOnlyStartedAttemptsAndKeepsBudgetAcrossSuccess() {
        SystemPlaybackRecovery recovery = new SystemPlaybackRecovery();
        assertEquals(500L, recovery.schedule(100));
        assertEquals(-1L, recovery.schedule(101));
        assertEquals(0, recovery.attempts());
        assertTrue(recovery.begin(600));
        assertEquals(1_000L, recovery.schedule(600));
        assertTrue(recovery.begin(1_600));
        recovery.recovered();
        assertFalse(recovery.isRecovering());
        assertEquals(2_000L, recovery.schedule(50_000));
        assertTrue(recovery.begin(52_000));
        assertEquals(-1L, recovery.schedule(52_001));
        assertEquals(3, recovery.attempts());
    }

    @Test
    public void deadlineDoesNotMoveAndStopRequiresNewSession() {
        SystemPlaybackRecovery recovery = new SystemPlaybackRecovery();
        assertEquals(500L, recovery.schedule(100));
        assertTrue(recovery.begin(600));
        assertEquals(1_000L, recovery.schedule(40_000));
        assertFalse(recovery.begin(45_100));
        recovery.stop();
        assertEquals(-1L, recovery.schedule(46_000));
        recovery.reset();
        assertEquals(500L, recovery.schedule(46_000));
    }

    @Test
    public void stablePlaybackResetsAttemptsOnlyWhenRecoveryIsIdle() {
        SystemPlaybackRecovery recovery = new SystemPlaybackRecovery();
        assertEquals(500L, recovery.schedule(100));
        assertTrue(recovery.begin(600));
        recovery.resetAttempts();
        assertEquals(1, recovery.attempts());
        assertEquals(1_000L, recovery.schedule(600));
        recovery.resetAttempts();
        assertEquals(1, recovery.attempts());
        recovery.recovered();
        recovery.resetAttempts();
        assertEquals(0, recovery.attempts());
        assertEquals(500L, recovery.schedule(50_000));
        assertTrue(recovery.begin(50_500));
        recovery.stop();
        recovery.resetAttempts();
        assertEquals(1, recovery.attempts());
    }
}
