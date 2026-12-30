package com.smarttalkie

import org.junit.Assert.*
import org.junit.Test

class MicrophonePolicyTest {
    private val mic = MicrophonePolicy()

    @Test fun repeatedDenialsNeverRequireANewReceiver() {
        repeat(20) {
            mic.permission(false)
            assertFalse(mic.wantsSender)
            assertFalse(mic.needsNewConnection(hasSender = false, remoteSpeaking = false))
            assertFalse(mic.canRequest(hasSender = true))
        }
    }

    @Test fun grantWaitsForTheSpeakerAndANewSender() {
        mic.permission(true)
        assertFalse(mic.needsNewConnection(hasSender = false, remoteSpeaking = true))
        assertFalse(mic.canRequest(hasSender = false))
        assertTrue(mic.needsNewConnection(hasSender = false, remoteSpeaking = false))
        assertFalse(mic.needsNewConnection(hasSender = true, remoteSpeaking = false))
        assertTrue(mic.canRequest(hasSender = true))
    }

    @Test fun initFailureSticksAcrossPermissionChecksAndTransportRetries() {
        mic.permission(true)
        mic.failed()
        assertTrue(mic.needsNewConnection(hasSender = true, remoteSpeaking = false))
        repeat(20) {
            mic.permission(true)
            assertTrue(mic.unavailable)
            assertFalse(mic.wantsSender)
            assertFalse(mic.canRequest(hasSender = true))
            assertFalse(mic.needsNewConnection(hasSender = false, remoteSpeaking = false))
        }
        mic.retry()
        assertTrue(mic.wantsSender)
        assertFalse(mic.canRequest(hasSender = false))
    }

    @Test fun revocationCancelsDeferredUpgrade() {
        mic.permission(true)
        assertFalse(mic.needsNewConnection(hasSender = false, remoteSpeaking = true))
        mic.permission(false)
        mic.retry()
        assertFalse(mic.wantsSender)
        assertFalse(mic.needsNewConnection(hasSender = false, remoteSpeaking = false))
    }

    @Test fun captureErrorOrRevocationStopsBeforeReleaseAndNeverResumesAnOldGesture() {
        for (revoke in listOf(false, true)) {
            val events = mutableListOf<FloorMachine.Effect>()
            val floor = FloorMachine({ events += it })
            mic.permission(true)
            floor.environment(listening = true, foreground = true, connected = true,
                mediaReady = true, audioFocus = true, permission = mic.canRequest(true), listeners = 1)
            floor.press("first")
            floor.grant("first", "lease", 10)
            floor.confirmed("lease", 11)
            assertTrue(floor.transmitting)
            events.clear()
            if (revoke) mic.permission(false) else mic.failed()
            floor.environment(permission = mic.canRequest(true))
            assertEquals(listOf(FloorMachine.Effect.StopCapture,
                FloorMachine.Effect.Release("first", "lease")), events)
            assertFalse(floor.transmitting)
            assertTrue(floor.connected && floor.mediaReady && floor.listening)
            mic.permission(true)
            mic.retry()
            floor.environment(permission = mic.canRequest(true))
            floor.confirmed("lease", 12)
            assertTrue(floor.canRequest)
            assertFalse(floor.transmitting)
        }
    }
}
