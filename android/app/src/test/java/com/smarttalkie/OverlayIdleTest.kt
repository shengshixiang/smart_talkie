package com.smarttalkie

import org.junit.Assert.*
import org.junit.Test

class OverlayIdleTest {
    @Test fun fadesOnlyAtThreeSecondsAndTouchImmediatelyRestoresFullOpacity() {
        val idle = OverlayIdle(); idle.interact(100)
        assertEquals(1f, idle.opacity(3099, false, 0.5f))
        assertEquals(0.5f, idle.opacity(3100, false, 0.5f))
        idle.interact(3101)
        assertEquals(1f, idle.opacity(3101, false, 0.5f))
        assertEquals(0.5f, idle.opacity(6101, false, 0.5f))
    }

    @Test fun receivingAndTalkingRemainBrightAndRestartTheWholeIdleDelay() {
        val idle = OverlayIdle()
        assertEquals(0.5f, idle.opacity(3000, false, 0.5f))
        // The window marks receiving, requesting, talking and live interaction as active.
        assertEquals(1f, idle.opacity(4000, true, 0.5f))
        assertEquals(1f, idle.opacity(20_000, true, 0.5f))
        assertEquals(1f, idle.opacity(20_001, false, 0.5f))
        assertEquals(1f, idle.opacity(23_000, false, 0.5f))
        assertEquals(0.5f, idle.opacity(23_001, false, 0.5f))
    }

    @Test fun invalidOpacityRemainsVisibleAndUsesDefaultForNonfiniteValues() {
        assertEquals(0.1f, OverlayIdle().opacity(3000, false, -10f))
        assertEquals(1f, OverlayIdle().opacity(3000, false, 10f))
        assertEquals(0.5f, OverlayIdle().opacity(3000, false, Float.NaN))
        assertEquals(0.5f, OverlayIdle().opacity(3000, false, Float.POSITIVE_INFINITY))
    }
}
