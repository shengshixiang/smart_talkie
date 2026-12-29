package com.smarttalkie

import org.junit.Assert.*
import org.junit.Test

class RaceRegressionTest {
    @Test fun rejectedOldRequestsAndStaleLeaseErrorsCannotStopCurrentWinner() {
        val effects = mutableListOf<FloorMachine.Effect>()
        val floor = FloorMachine(effects::add)
        floor.environment(listening = true, foreground = true, connected = true, mediaReady = true,
            audioFocus = true, permission = true, listeners = 2)
        floor.press("old"); floor.end(); floor.press("winner"); floor.grant("winner", "lease", 0); floor.confirmed("lease", 40)
        effects.clear()
        floor.denied("old"); floor.revoked("old-lease"); floor.error("old", "STALE_LEASE")
        floor.grant("old", "old-lease", 80)
        assertTrue(floor.transmitting)
        assertEquals(listOf(FloorMachine.Effect.Release("old", "old-lease")), effects)
        floor.error("winner", "STALE_LEASE")
        assertFalse(floor.transmitting)
        assertEquals(FloorMachine.Effect.StopCapture, effects[1])
    }
    @Test fun oldSnapshotCannotOverrideNewerGrantButCurrentRevocationCan() {
        val versions = StateVersions()
        assertTrue(versions.accept(10)); versions.granted(12)
        assertFalse(versions.accept(11)); assertTrue(versions.accept(12))
        assertFalse(versions.accept(12)); assertTrue(versions.accept(13))
        versions.reset(); assertTrue(versions.accept(1))
    }
    @Test fun recompositionInactiveDoesNotCancelButActualFocusLossDoes() {
        var cancelled = 0
        val focus = FocusTransitions { cancelled++ }
        repeat(100) { focus.update(false) }; assertEquals(0, cancelled)
        focus.update(true); focus.update(true); focus.update(false); focus.update(false)
        assertEquals(1, cancelled)
    }
}
