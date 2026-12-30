package com.smarttalkie

/** Serial, monotonic-time gesture logic. Cancellation always invalidates the hold before release. */
internal class OverlayGesture(
    private val slop: Float,
    private val press: () -> String?,
    private val release: (String, String) -> Unit,
    private val drag: (Float, Float) -> Unit,
) {
    private enum class Phase { IDLE, PENDING, HELD, DRAGGING, CONSUMED }
    private var phase = Phase.IDLE
    private var generation = 0L
    private var downAt = 0L
    private var downX = 0f
    private var downY = 0f
    private var request: String? = null
    val held get() = phase == Phase.HELD
    val dragging get() = phase == Phase.DRAGGING
    val interacting get() = phase != Phase.IDLE

    fun down(now: Long, x: Float, y: Float) {
        cancel("OVERLAY_NEW_TOUCH")
        downAt = now; downX = x; downY = y
        phase = Phase.PENDING
    }

    fun tick(now: Long) {
        if (phase != Phase.PENDING || now - downAt < HOLD_MS) return
        phase = Phase.HELD
        val current = generation
        val id = press()
        // press can synchronously hide the window or invalidate the gesture.
        if (current == generation && held) {
            request = id
            if (id == null) phase = Phase.CONSUMED
        }
        else if (id != null) release(id, "OVERLAY_INVALIDATED")
    }

    fun move(x: Float, y: Float, inside: Boolean) {
        val dx = x - downX; val dy = y - downY
        val moved = dx * dx + dy * dy > slop * slop
        when (phase) {
            Phase.PENDING -> if (moved) { phase = Phase.DRAGGING; drag(dx, dy) }
            Phase.DRAGGING -> drag(dx, dy)
            Phase.HELD -> if (!inside) cancel("OVERLAY_MOVE_OUT", consume = true)
            else -> Unit
        }
    }

    fun up() = cancel("OVERLAY_UP")

    fun cancel(reason: String, consume: Boolean = false) {
        val id = request
        request = null; generation++
        phase = if (consume && phase != Phase.IDLE) Phase.CONSUMED else Phase.IDLE
        if (id != null) release(id, reason)
    }

    companion object { const val HOLD_MS = 150L }
}

internal class OverlayIdle {
    var lastInteraction = 0L; private set
    var active = false; private set
    fun interact(now: Long) { lastInteraction = now }
    fun opacity(now: Long, isActive: Boolean, configured: Float): Float {
        if (isActive || active != isActive) lastInteraction = now
        active = isActive
        return if (active || now - lastInteraction < DELAY_MS) 1f
        else if (configured.isFinite()) configured.coerceIn(0.1f, 1f) else 0.5f
    }
    companion object { const val DELAY_MS = 3000L }
}
