package com.smarttalkie

/** Permission and the negotiated direction are independent. A device failure
 * must survive ICE retries, focus changes and duplicate permission callbacks. */
internal class MicrophonePolicy {
    var granted = false
        private set
    var unavailable = false
        private set
    val wantsSender get() = granted && !unavailable

    fun permission(allowed: Boolean) {
        if (allowed != granted) unavailable = false
        granted = allowed
    }

    fun failed() { unavailable = granted }
    fun retry() { unavailable = false }

    fun canRequest(hasSender: Boolean) = wantsSender && hasSender

    // v1 accepts one offer per socket. Stop capture immediately, but let
    // the current speaker finish before exchanging a working receiver.
    fun needsNewConnection(hasSender: Boolean, remoteSpeaking: Boolean) =
        !remoteSpeaking && hasSender != wantsSender
}
