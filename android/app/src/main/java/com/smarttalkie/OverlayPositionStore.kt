package com.smarttalkie

import android.content.Context

/** Position keys are independent from the runtime-owned overlay options. */
internal class OverlayPositionStore(context: Context) {
    private val preferences = context.getSharedPreferences("overlay_position", Context.MODE_PRIVATE)
    private fun key(landscape: Boolean) = if (landscape) "landscape" else "portrait"
    fun load(landscape: Boolean): OverlaySavedPosition? {
        val key = key(landscape)
        if (!preferences.contains("${key}_x") || !preferences.contains("${key}_y")) return null
        return OverlaySavedPosition(preferences.getFloat("${key}_x", 1f), preferences.getFloat("${key}_y", 0.8f))
    }
    fun save(landscape: Boolean, position: OverlaySavedPosition) {
        val key = key(landscape)
        preferences.edit().putFloat("${key}_x", position.x).putFloat("${key}_y", position.y).apply()
    }
    fun clear() { preferences.edit().clear().apply() }
}
