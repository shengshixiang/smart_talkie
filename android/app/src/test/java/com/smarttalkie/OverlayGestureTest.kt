package com.smarttalkie

import org.junit.Assert.*
import org.junit.Test

class OverlayGestureTest {
    private class Harness {
        val effects = mutableListOf<String>()
        var result: String? = "request"
        var onPress: (() -> Unit)? = null
        val gesture = OverlayGesture(8f, {
            assertTrue("Held must be visible to actions.press", gestureHeld())
            effects += "press"
            onPress?.invoke()
            result
        }, { id, reason ->
            assertFalse("Clear held before runtime revokes eligibility", gestureHeld())
            effects += "release:$id:$reason"
        }, { _, _ -> effects += "drag" })
        private fun gestureHeld(): Boolean = gesture.held
    }

    @Test fun shortTouchAndExactHoldBoundary() {
        val h = Harness()
        h.gesture.down(100, 20f, 20f)
        h.gesture.tick(249)
        assertFalse(h.gesture.held)
        h.gesture.up()
        h.gesture.tick(250)
        assertTrue(h.effects.isEmpty())
        h.gesture.down(300, 20f, 20f)
        h.gesture.tick(449)
        assertTrue(h.effects.isEmpty())
        h.gesture.tick(450)
        h.gesture.tick(1000)
        assertEquals(listOf("press"), h.effects)
        h.gesture.up()
        assertEquals(listOf("press", "release:request:OVERLAY_UP"), h.effects)
        assertFalse(h.gesture.interacting)
    }

    @Test fun slopBoundaryBeforeHoldAndDragNeverRequests() {
        val h = Harness()
        h.gesture.down(0, 10f, 10f)
        h.gesture.move(18f, 10f, true)
        assertFalse(h.gesture.dragging)
        h.gesture.move(18.01f, 10f, true)
        assertTrue(h.gesture.dragging)
        h.gesture.tick(150)
        h.gesture.move(10f, 10f, true)
        h.gesture.tick(500)
        assertFalse(h.gesture.held)
        assertEquals(listOf("drag", "drag"), h.effects)
        h.gesture.up()
        assertFalse(h.gesture.dragging)
    }

    @Test fun insideMovementAfterThresholdIgnoresSlopButMoveOutConsumes() {
        val h = Harness()
        h.gesture.down(0, 10f, 10f)
        h.gesture.tick(150)
        h.gesture.move(29f, 20f, true)
        assertTrue(h.gesture.held)
        assertFalse(h.gesture.dragging)
        h.gesture.move(30f, 20f, false)
        assertFalse(h.gesture.held)
        h.gesture.move(10f, 10f, true)
        h.gesture.tick(1000)
        h.gesture.up()
        assertEquals(listOf("press", "release:request:OVERLAY_MOVE_OUT"), h.effects)
    }

    @Test fun nullResultClearsHoldAndConsumesUntilNextDown() {
        val h = Harness(); h.result = null
        h.gesture.down(0, 0f, 0f)
        h.gesture.tick(150)
        assertFalse(h.gesture.held)
        h.gesture.move(100f, 100f, false)
        h.gesture.tick(1000)
        h.gesture.up()
        assertEquals(listOf("press"), h.effects)
        h.result = "next"
        h.gesture.down(1100, 0f, 0f); h.gesture.tick(1250); h.gesture.up()
        assertEquals(listOf("press", "press", "release:next:OVERLAY_UP"), h.effects)
    }

    @Test fun cancellationDuringSynchronousPressReleasesReturnedRequestOnce() {
        val h = Harness()
        h.onPress = { h.gesture.cancel("OVERLAY_HIDDEN") }
        h.gesture.down(0, 0f, 0f); h.gesture.tick(150)
        h.gesture.cancel("OVERLAY_HIDDEN"); h.gesture.up(); h.gesture.tick(500)
        assertEquals(listOf("press", "release:request:OVERLAY_INVALIDATED"), h.effects)
        assertFalse(h.gesture.interacting)
    }

    @Test fun cleanupBeforeThresholdAndAfterRequestNeverRearms() {
        for (reason in listOf("OVERLAY_HIDDEN", "OVERLAY_CANCEL", "OVERLAY_OBSCURED", "OVERLAY_FOCUS_LOST",
            "OVERLAY_CONFIGURATION_CHANGED", "OVERLAY_POINTER_LOST", "OVERLAY_MULTITOUCH", "OVERLAY_STATE_INVALID")) {
            val h = Harness()
            h.gesture.down(0, 0f, 0f); h.gesture.cancel(reason); h.gesture.tick(150)
            assertTrue(h.effects.isEmpty())
            h.gesture.down(300, 0f, 0f); h.gesture.tick(450)
            h.gesture.cancel(reason); h.gesture.cancel(reason); h.gesture.tick(1000)
            assertEquals(listOf("press", "release:request:$reason"), h.effects)
            assertFalse(h.gesture.interacting)
        }
    }

    @Test fun newTouchReleasesPreviousRequestBeforeAnotherCanStart() {
        val h = Harness()
        h.gesture.down(0, 0f, 0f); h.gesture.tick(150)
        h.gesture.down(200, 0f, 0f); h.gesture.tick(350)
        assertEquals(listOf("press", "release:request:OVERLAY_NEW_TOUCH", "press"), h.effects)
    }

    @Test fun diagonalMovementUsesSquaredDistance() {
        val h = Harness()
        h.gesture.down(0, 0f, 0f)
        h.gesture.move(6f, 6f, true)
        h.gesture.tick(150)
        assertEquals(listOf("drag"), h.effects)
    }
}
