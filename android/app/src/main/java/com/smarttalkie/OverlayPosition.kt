package com.smarttalkie

internal data class OverlayPoint(val x: Int, val y: Int)
internal data class OverlaySavedPosition(val x: Float, val y: Float)

/** Bounds describe the safe full-display rectangle; positions are the bubble's top left. */
internal data class OverlayBounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    fun clamp(point: OverlayPoint, size: Int) = OverlayPoint(
        point.x.coerceIn(left, maxOf(left, right - size)),
        point.y.coerceIn(top, maxOf(top, bottom - size)),
    )
    fun restore(saved: OverlaySavedPosition?, size: Int): OverlayPoint {
        val width = maxOf(0, right - left - size)
        val height = maxOf(0, bottom - top - size)
        val x = saved?.x?.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 1f
        val y = saved?.y?.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0.8f
        return clamp(OverlayPoint(left + (width * x).toInt(), top + (height * y).toInt()), size)
    }
    fun save(point: OverlayPoint, size: Int): OverlaySavedPosition {
        val p = clamp(point, size)
        return OverlaySavedPosition(
            (p.x - left).toFloat() / maxOf(1, right - left - size),
            (p.y - top).toFloat() / maxOf(1, bottom - top - size),
        )
    }
    fun snap(point: OverlayPoint, size: Int): OverlayPoint {
        val p = clamp(point, size)
        return p.copy(x = if (p.x - left <= right - size - p.x) left else maxOf(left, right - size))
    }
    fun inCloseZone(x: Float, y: Float, zoneHeight: Int) =
        x >= left && x <= right && y >= maxOf(top, bottom - zoneHeight) && y <= bottom
}
