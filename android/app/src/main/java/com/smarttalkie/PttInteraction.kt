package com.smarttalkie

/**
 * There is exactly one floor. A gesture cannot migrate between the Activity
 * and the floating window, even if the other surface becomes eligible.
 */
internal class PttInteraction(
    private val floor: FloorMachine,
    private val sendState: () -> Unit,
) {
    private var overlayId: String? = null
    val overlayActive get() = overlayId != null && overlayId == floor.requestId

    private fun foreground(value: Boolean) {
        if (floor.foreground != value) {
            floor.environment(foreground = value)
            sendState()
        }
    }

    /** Called after any local or remote floor change, and before granting or opening the mic. */
    fun sync(activityReady: Boolean, overlayHeld: Boolean) {
        if (floor.requestId != null && (if (overlayActive) !overlayHeld || activityReady else !activityReady)) {
            floor.end(if (overlayActive) "OVERLAY_HIDDEN" else "BACKGROUND")
        }
        if (!overlayActive) overlayId = null
        foreground(activityReady || overlayActive)
    }

    fun pressOverlay(id: String, overlayHeld: Boolean): Boolean {
        if (!overlayHeld || floor.foreground || floor.requestId != null || !floor.channelAvailable) return false
        overlayId = id
        // Same ordered WebSocket as floor_request. Revocation takes the reverse order.
        foreground(true)
        floor.press(id)
        if (!overlayActive) {
            // A rejected press has no ID for the view to release later.
            overlayId = null
            foreground(false)
        }
        return overlayActive
    }

    fun release(id: String?, reason: String, overlay: Boolean) {
        if (overlay != overlayActive || (id != null && id != floor.requestId)) return
        floor.end(reason)
        if (overlay) {
            overlayId = null
            foreground(false)
        }
    }
}
