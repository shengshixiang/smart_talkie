package com.smarttalkie

import org.junit.Assert.*
import org.junit.Test

class OverlayPositionTest {
    private val portrait = OverlayBounds(12, 28, 388, 780)
    private val landscape = OverlayBounds(36, 12, 780, 360)

    @Test fun positionsRespectSafeAreaAndSnapToNearestSide() {
        assertEquals(OverlayPoint(12, 724), portrait.clamp(OverlayPoint(-200, 900), 56))
        assertEquals(OverlayPoint(332, 28), portrait.clamp(OverlayPoint(900, -200), 56))
        assertEquals(OverlayPoint(12, 400), portrait.snap(OverlayPoint(150, 400), 56))
        assertEquals(OverlayPoint(332, 400), portrait.snap(OverlayPoint(200, 400), 56))
        assertEquals(OverlayPoint(12, 400), portrait.snap(OverlayPoint(172, 400), 56))
    }

    @Test fun normalizedPositionsSurviveSizeChangesAndSeparateOrientations() {
        val portraitSaved = portrait.save(OverlayPoint(332, 724), 56)
        val landscapeSaved = landscape.save(OverlayPoint(36, 12), 56)
        assertEquals(OverlayPoint(320, 712), portrait.restore(portraitSaved, 68))
        assertEquals(OverlayPoint(36, 12), landscape.restore(landscapeSaved, 68))
        assertEquals(OverlayPoint(332, 724), portrait.restore(portraitSaved, 56))
        assertEquals(OverlayPoint(36, 12), landscape.restore(landscapeSaved, 56))
    }

    @Test fun invalidOrOldStoredCoordinatesCannotEscapeSafeArea() {
        assertEquals(OverlayPoint(12, 724), portrait.restore(OverlaySavedPosition(-1f, 2f), 56))
        val fallback = portrait.restore(null, 56)
        assertEquals(fallback, portrait.restore(OverlaySavedPosition(Float.NaN, Float.POSITIVE_INFINITY), 56))
        assertEquals(OverlaySavedPosition(0f, 1f), portrait.save(OverlayPoint(-100, 999), 56))
    }

    @Test fun tinyAreaHasFinitePositionAndStableClamping() {
        val bounds = OverlayBounds(10, 20, 30, 40)
        assertEquals(OverlayPoint(10, 20), bounds.restore(null, 56))
        assertEquals(OverlaySavedPosition(0f, 0f), bounds.save(OverlayPoint(20, 30), 56))
        assertEquals(OverlayPoint(10, 20), bounds.snap(OverlayPoint(20, 30), 56))
    }

    @Test fun closeZoneUsesSafeBottomAndHasExactBoundary() {
        assertFalse(portrait.inCloseZone(100f, 699f, 80))
        assertTrue(portrait.inCloseZone(100f, 700f, 80))
        assertTrue(portrait.inCloseZone(12f, 780f, 80))
        assertFalse(portrait.inCloseZone(11f, 750f, 80))
        assertFalse(portrait.inCloseZone(389f, 750f, 80))
        assertFalse(portrait.inCloseZone(100f, 781f, 80))
    }
}
