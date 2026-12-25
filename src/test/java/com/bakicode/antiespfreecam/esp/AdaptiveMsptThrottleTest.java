package com.bakicode.antiespfreecam.esp;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class AdaptiveMsptThrottleTest {

    @Test
    void stretchesInterval2To4To8AndPrioritizesPlayersAbove42Mspt() {
        AdaptiveMsptThrottle throttle = new AdaptiveMsptThrottle();

        // Below 42ms -> NORMAL, 2-tick interval, scans both players and passive/non-player entities
        assertEquals(AdaptiveMsptThrottle.State.NORMAL,
                throttle.evaluate(25.0D, true, 42.0D, 48.0D, 2, 4, 8));
        assertEquals(2, throttle.getCurrentIntervalTicks());
        assertFalse(throttle.isPlayerPriorityMode());
        assertTrue(throttle.shouldScanNonPlayers());

        // Verify 2-tick cadence
        assertTrue(throttle.shouldScanThisTick(10L));
        assertFalse(throttle.shouldScanThisTick(11L));
        assertTrue(throttle.shouldScanThisTick(12L));

        // 42ms..47.9ms -> ELEVATED, 4-tick interval, player-priority mode (non-players halved)
        assertEquals(AdaptiveMsptThrottle.State.ELEVATED,
                throttle.evaluate(43.5D, true, 42.0D, 48.0D, 2, 4, 8));
        assertEquals(4, throttle.getCurrentIntervalTicks());
        assertTrue(throttle.isPlayerPriorityMode());

        assertFalse(throttle.shouldScanThisTick(13L));
        assertFalse(throttle.shouldScanThisTick(14L));
        assertFalse(throttle.shouldScanThisTick(15L));
        assertTrue(throttle.shouldScanThisTick(16L)); // scanSequence=3 -> odd -> players only
        assertFalse(throttle.shouldScanNonPlayers());
        assertTrue(throttle.shouldScanThisTick(20L)); // scanSequence=4 -> even -> passive allowed
        assertTrue(throttle.shouldScanNonPlayers());

        // >= 48ms -> CRITICAL, 8-tick interval, players ONLY (defers passive entities)
        assertEquals(AdaptiveMsptThrottle.State.CRITICAL,
                throttle.evaluate(51.0D, true, 42.0D, 48.0D, 2, 4, 8));
        assertEquals(8, throttle.getCurrentIntervalTicks());
        assertTrue(throttle.isPlayerPriorityMode());
        assertFalse(throttle.shouldScanNonPlayers());

        assertFalse(throttle.shouldScanThisTick(27L));
        assertTrue(throttle.shouldScanThisTick(28L));
        assertFalse(throttle.shouldScanNonPlayers());

        // Recovers cleanly when MSPT drops back below 42ms
        assertEquals(AdaptiveMsptThrottle.State.NORMAL,
                throttle.evaluate(18.0D, true, 42.0D, 48.0D, 2, 4, 8));
        assertEquals(2, throttle.getCurrentIntervalTicks());
        assertFalse(throttle.isPlayerPriorityMode());
        assertTrue(throttle.shouldScanNonPlayers());
    }
}
