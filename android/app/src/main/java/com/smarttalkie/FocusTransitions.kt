package com.smarttalkie

/** Compose emits initial Inactive on focus-node creation; only a real loss cancels a gesture. */
class FocusTransitions(private val lost: () -> Unit) {
    private var focused = false
    fun update(nowFocused: Boolean) {
        val wasFocused = focused
        focused = nowFocused
        if (wasFocused && !nowFocused) lost()
    }
}
