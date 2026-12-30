package com.smarttalkie

import android.content.Context

/** Device-local choices only. Listening and in-flight gestures never survive a restart. */
internal class OverlayPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("overlay_options", Context.MODE_PRIVATE)

    fun read() = OverlayOptions(
        enabled = prefs.getBoolean("enabled", false),
        size = OverlaySize.entries.find { it.name == prefs.getString("size", null) } ?: OverlaySize.MEDIUM,
        idleOpacity = prefs.getFloat("opacity", .5f).coerceIn(.1f, 1f),
        snap = prefs.getBoolean("snap", true),
        vibrate = prefs.getBoolean("vibrate", true)
    )

    fun save(options: OverlayOptions) {
        prefs.edit().putBoolean("enabled", options.enabled).putString("size", options.size.name)
            .putFloat("opacity", options.idleOpacity).putBoolean("snap", options.snap)
            .putBoolean("vibrate", options.vibrate).apply()
    }
}
