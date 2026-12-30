package com.smarttalkie

import org.junit.Assert.*
import org.junit.Test

class PttInteractionTest {
    private val events = mutableListOf<String>()
    private val floor = FloorMachine({
        events += when (it) {
            is FloorMachine.Effect.Request -> "request"
            is FloorMachine.Effect.Confirm -> "confirm"
            is FloorMachine.Effect.StartCapture -> "start"
            is FloorMachine.Effect.StopCapture -> "stop"
            is FloorMachine.Effect.Cancel -> "cancel"
            is FloorMachine.Effect.Release -> "release"
        }
    }).apply {
        environment(listening = true, connected = true, mediaReady = true, audioFocus = true,
            permission = true, listeners = 1)
    }
    private val gate = PttInteraction(floor) { events += "foreground=${floor.foreground}" }

    private fun talk() {
        events.clear()
        assertTrue(gate.pressOverlay("bubble", true))
        gate.sync(false, true)
        floor.grant("bubble", "lease", 1)
        floor.confirmed("lease", 42)
        assertTrue(floor.transmitting)
    }

    @Test fun announcesTemporaryEligibilityAndStopsBeforeRevokingIt() {
        talk()
        assertEquals(listOf("foreground=true", "request", "confirm", "start"), events)
        gate.release("bubble", "UP", overlay = true)
        assertFalse(floor.foreground)
        assertFalse(floor.transmitting)
        assertEquals(listOf("stop", "release", "foreground=false"), events.subList(4, 7))
    }

    @Test fun hiddenOrBusyNeverAdvertisesEligibility() {
        events.clear()
        assertFalse(gate.pressOverlay("hidden", false))
        floor.environment(busy = true)
        assertFalse(gate.pressOverlay("busy", true))
        floor.environment(busy = false, listeners = 0)
        assertFalse(gate.pressOverlay("alone", true))
        assertFalse(floor.foreground)
        assertFalse(events.any { it.startsWith("foreground=") || it == "request" })
    }

    @Test fun releaseDuringConfirmationDoesNotStartEvenAfterNextResume() {
        assertTrue(gate.pressOverlay("bubble", true))
        floor.grant("bubble", "lease", 1)
        gate.sync(false, false)
        gate.sync(true, false)
        floor.confirmed("lease", 42)
        assertFalse(events.contains("start"))
        assertNull(floor.requestId)
        assertTrue(floor.canRequest)
    }

    @Test fun unrelatedReleasesNeverEndNewerOrDifferentSurfaceRequests() {
        talk()
        gate.release(null, "STALE_ACTIVITY_LOSS", overlay = false)
        gate.release("old", "UP", overlay = true)
        assertTrue(floor.transmitting)
        gate.sync(true, false)
        assertFalse(floor.transmitting)
        floor.press("activity")
        gate.release("bubble", "UP", overlay = true)
        assertEquals("activity", floor.requestId)
        assertFalse(gate.pressOverlay("other", true))
        gate.sync(false, true)
        assertNull(floor.requestId)
        assertFalse(floor.foreground)
    }

    @Test fun lossOfHoldOrFocusRequiresANewGesture() {
        talk()
        gate.sync(false, false)
        assertFalse(floor.transmitting)
        gate.sync(false, true)
        assertFalse(floor.foreground)
        talk()
        floor.environment(audioFocus = false)
        gate.sync(false, true)
        floor.environment(audioFocus = true)
        gate.sync(false, true)
        assertFalse(gate.overlayActive)
        assertFalse(floor.transmitting)
        assertFalse(floor.foreground)
    }

    @Test fun serverRevokeAndExpiryDropTemporaryEligibilityWhileFingerIsDown() {
        talk()
        floor.revoked("lease")
        gate.sync(false, true)
        assertFalse(floor.foreground)
        talk()
        floor.tick(2501)
        gate.sync(false, true)
        assertFalse(floor.foreground)
        assertFalse(gate.overlayActive)
    }

    @Test fun denialConsumesGestureAndDiscardsLateGrants() {
        assertTrue(gate.pressOverlay("a", true))
        floor.denied("a")
        gate.sync(false, true)
        floor.grant("a", "lease", 0)
        floor.confirmed("lease", 40)
        assertFalse(floor.foreground)
        assertFalse(events.contains("start"))
    }
}
