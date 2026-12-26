package com.github.tvbox.osc.player;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class SystemPlaybackRecoveryTest {
    @Test
    public void countsOnlyStartedAttemptsAndKeepsBudgetAcrossSuccess() {
        SystemPlaybackRecovery recovery = new SystemPlaybackRecovery();
        assertEquals(1_000L, recovery.schedule(100));
        assertEquals(-1L, recovery.schedule(101));
        assertEquals(0, recovery.attempts());
        assertTrue(recovery.begin(1_100));
        assertEquals(2_000L, recovery.schedule(2_000));
        assertTrue(recovery.begin(4_000));
        recovery.recovered();
        assertFalse(recovery.isRecovering());
        assertEquals(4_000L, recovery.schedule(50_000));
        assertTrue(recovery.begin(54_000));
        assertEquals(-1L, recovery.schedule(54_001));
        assertEquals(3, recovery.attempts());
    }

    @Test
    public void deadlineDoesNotMoveAndStopRequiresNewSession() {
        SystemPlaybackRecovery recovery = new SystemPlaybackRecovery();
        assertEquals(1_000L, recovery.schedule(100));
        assertTrue(recovery.begin(1_100));
        assertEquals(2_000L, recovery.schedule(40_000));
        assertFalse(recovery.begin(45_100));
        recovery.stop();
        assertEquals(-1L, recovery.schedule(46_000));
        recovery.reset();
        assertEquals(1_000L, recovery.schedule(46_000));
    }

    @Test
    public void stablePlaybackResetsAttemptsOnlyWhenRecoveryIsIdle() {
        SystemPlaybackRecovery recovery = new SystemPlaybackRecovery();
        assertEquals(1_000L, recovery.schedule(100));
        assertTrue(recovery.begin(1_100));
        recovery.resetAttempts();
        assertEquals(1, recovery.attempts());
        assertEquals(2_000L, recovery.schedule(2_000));
        recovery.resetAttempts();
        assertEquals(1, recovery.attempts());
        recovery.recovered();
        recovery.resetAttempts();
        assertEquals(0, recovery.attempts());
        assertEquals(1_000L, recovery.schedule(50_000));
        assertTrue(recovery.begin(51_000));
        recovery.stop();
        recovery.resetAttempts();
        assertEquals(1, recovery.attempts());
    }
}
