package com.smarttalkie

import org.junit.Assert.*
import org.junit.Test

class FloorMachineTest {
    private val events = mutableListOf<FloorMachine.Effect>()
    private fun ready() = FloorMachine(events::add).apply {
        environment(listening = true, foreground = true, connected = true, mediaReady = true,
            audioFocus = true, permission = true, listeners = 1)
        events.clear()
    }
    @Test fun noCaptureBeforeMatchingGrant() {
        val m = ready(); m.press("a")
        assertEquals(listOf(FloorMachine.Effect.Request("a")), events)
        m.grant("old", "old-floor", 0)
        assertFalse(m.transmitting)
        assertFalse(events.any { it is FloorMachine.Effect.StartCapture })
        m.grant("a", "f", 0)
        assertFalse(m.transmitting)
        m.confirmed("f", 40)
        assertTrue(m.transmitting)
        assertEquals(listOf(FloorMachine.Effect.Confirm("f"), FloorMachine.Effect.StartCapture("f")), events.takeLast(2))
    }
    @Test fun upCancelBackgroundAndDisconnectRejectLateGrants() {
        listOf<(FloorMachine) -> Unit>(
            { it.end() }, { it.environment(foreground = false) },
            { it.environment(connected = false) }, { it.environment(listening = false) },
            { it.environment(audioFocus = false) }, { it.environment(listeners = 0) },
            { it.environment(permission = false) }, { it.environment(mediaReady = false) },
        ).forEach { cancel ->
            val m = ready(); m.press("a"); cancel(m); events.clear(); m.grant("a", "f", 1)
            assertEquals(listOf(FloorMachine.Effect.Release("a", "f")), events)
            assertFalse(m.transmitting)
        }
    }
    @Test fun stopIsFirstAndReconnectNeverRestartsMicrophone() {
        val m = ready(); m.press("a"); m.grant("a", "f", 0); m.confirmed("f", 40); events.clear()
        m.environment(connected = false)
        assertEquals(FloorMachine.Effect.StopCapture, events.first())
        assertEquals(FloorMachine.Effect.Release("a", "f"), events[1])
        m.environment(connected = true); m.grant("a", "f", 1)
        assertFalse(m.transmitting)
    }
    @Test fun oldGrantCannotOpenNewPress() {
        val m = ready(); m.press("a"); m.end(); m.press("b"); m.grant("a", "old", 1)
        assertFalse(m.transmitting); m.grant("b", "new", 2); m.confirmed("new", 42); assertTrue(m.transmitting)
    }
    @Test fun timeoutAndRevocationStopCapture() {
        val m = ready(); m.press("a"); m.grant("a", "f", 1, Long.MAX_VALUE)
        m.confirmed("f", 41)
        m.tick(60_000); assertTrue(m.transmitting)
        m.tick(60_001); assertFalse(m.transmitting)
        m.press("b"); m.grant("b", "g", 60_002); m.confirmed("g", 60_042); m.revoked("f"); assertTrue(m.transmitting)
        m.revoked("g"); assertFalse(m.transmitting)
    }
    @Test fun busyNoListenersBackgroundAndMissingPermissionBlockPress() {
        listOf<(FloorMachine) -> Unit>(
            { it.environment(busy = true) }, { it.environment(listeners = 0) },
            { it.environment(foreground = false) }, { it.environment(permission = false) },
        ).forEach { block -> val m = ready(); block(m); events.clear(); m.press("x"); assertTrue(events.isEmpty()) }
    }
    @Test fun duplicateGrantDoesNotReleaseActiveFloor() {
        val m = ready(); m.press("a"); m.grant("a", "f", 0); m.confirmed("f", 40); events.clear(); m.grant("a", "f", 41)
        assertTrue(events.isEmpty()); assertTrue(m.transmitting)
    }
    @Test fun expiredLeaseAndStalePongCannotResumeCapture() {
        val m = ready(); m.press("a"); m.grant("a", "f", 0, 2500)
        m.confirmed("f", 40)
        m.renew("wrong", 1000, 3500); m.tick(2500); assertFalse(m.transmitting)
        m.renew("f", 2501, 5000); assertFalse(m.transmitting)
        m.press("b"); events.clear(); m.grant("b", "expired", 6000, 5900)
        assertFalse(m.transmitting)
        assertFalse(events.any { it is FloorMachine.Effect.StartCapture })
    }
    @Test fun cancellationDuringVibrationCannotStartMicrophone() {
        val m = ready(); m.press("a"); m.grant("a", "f", 0); m.end(); events.clear()
        m.confirmed("f", 40)
        assertFalse(m.transmitting); assertTrue(events.isEmpty())
        m.press("b"); m.grant("b", "g", 50); m.environment(foreground = false); events.clear()
        m.confirmed("g", 90)
        assertFalse(m.transmitting); assertTrue(events.isEmpty())
    }
}
