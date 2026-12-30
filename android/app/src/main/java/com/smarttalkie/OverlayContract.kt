package com.smarttalkie

enum class OverlaySize { SMALL, MEDIUM, LARGE }

data class OverlayOptions(
    val enabled: Boolean = false,
    val size: OverlaySize = OverlaySize.MEDIUM,
    val idleOpacity: Float = 0.5f,
    val snap: Boolean = true,
    val vibrate: Boolean = true,
)

// The window never receives a member name, session, token or user ID.
enum class OverlayMode { READY, REQUESTING, TALKING, RECEIVING, NO_LISTENERS, OFFLINE }
data class OverlayFrame(val mode: OverlayMode, val secondsLeft: Int = 60)

interface OverlayActions {
    /** Called once at the hold threshold. A null result consumes this press. */
    fun press(): String?
    fun release(requestId: String, reason: String)
    fun close()
    fun unavailable()
}

interface OverlaySurface {
    fun show(options: OverlayOptions, frame: OverlayFrame)
    fun hide()
    fun resetPosition()
    /** Check actual attached/visible window and a live, uncancelled hold. */
    fun isHeldAndVisible(): Boolean
}
