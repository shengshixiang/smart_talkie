package com.smarttalkie

/** Pure state machine. All inputs and effects must run on the owner's serial dispatcher.
 * A microphone grant is valid only for the currently held request on this connection.
 * The first effect of every cancellation is StopCapture, before any network I/O.
 */
class FloorMachine(private val effects: (Effect) -> Unit, private val trace: (String) -> Unit = {}) {
    sealed interface Effect {
        data class Request(val requestId: String) : Effect
        data class Cancel(val requestId: String) : Effect
        data class Release(val requestId: String, val floorId: String) : Effect
        data class StartCapture(val floorId: String) : Effect
        data object StopCapture : Effect
        data class Confirm(val floorId: String) : Effect
    }
    var listening = false; private set
    var foreground = false; private set
    var connected = false; private set
    var mediaReady = false; private set
    var audioFocus = false; private set
    var permission = false; private set
    var listeners = 0; private set
    var busy = false; private set
    var held = false; private set
    var requestId: String? = null; private set
    var floorId: String? = null; private set
    var startedAt = 0L; private set
    var leaseUntil = 0L; private set
    var talkUntil = 0L; private set
    private var capturing = false
    val transmitting get() = capturing
    val channelAvailable get() = listening && connected && mediaReady && audioFocus &&
        permission && listeners > 0 && !busy && requestId == null
    val canRequest get() = foreground && channelAvailable

    fun environment(
        listening: Boolean = this.listening, foreground: Boolean = this.foreground,
        connected: Boolean = this.connected, mediaReady: Boolean = this.mediaReady,
        audioFocus: Boolean = this.audioFocus, permission: Boolean = this.permission,
        listeners: Int = this.listeners, busy: Boolean = this.busy,
    ) {
        this.listening = listening; this.foreground = foreground; this.connected = connected
        this.mediaReady = mediaReady; this.audioFocus = audioFocus; this.permission = permission
        this.listeners = listeners; this.busy = busy
        val reason = when {
            !listening -> "LISTENING_STOPPED"; !foreground -> "BACKGROUND"; !connected -> "CONTROL_LOST"
            !mediaReady -> "MEDIA_LOST"; !audioFocus -> "AUDIO_FOCUS_LOST"; !permission -> "PERMISSION_LOST"
            listeners < 1 -> "NO_LISTENERS"; else -> null
        }
        if (reason != null && (requestId != null || capturing)) end(reason)
    }

    fun press(id: String) {
        if (!canRequest) return
        held = true; requestId = id
        trace("floor_request request_id=$id")
        effects(Effect.Request(id))
    }

    fun grant(id: String, grantId: String, now: Long, leaseUntil: Long = now + 2500, talkUntil: Long = now + 60_000) {
        // A repeated grant for the active lease is harmless; never release our live lease.
        if (id == requestId && grantId == floorId) return
        if (id != requestId || !held || !listening || !foreground || !connected ||
            !mediaReady || !audioFocus || !permission || listeners < 1 || floorId != null ||
            leaseUntil <= now || talkUntil <= now) {
            trace("grant_ignored request_id=$id lease_id=$grantId")
            effects(Effect.Release(id, grantId))
            return
        }
        floorId = grantId; startedAt = now
        this.leaseUntil = leaseUntil; this.talkUntil = minOf(talkUntil, now + 60_000)
        trace("grant_confirming request_id=$id lease_id=$grantId leaseRemainingMs=${leaseUntil - now}")
        effects(Effect.Confirm(grantId))
    }

    fun confirmed(id: String, now: Long) {
        if (id != floorId || capturing) return
        if (!held || !listening || !foreground || !connected || !mediaReady || !audioFocus ||
            !permission || listeners < 1 || now >= leaseUntil || now >= talkUntil) { end("CONFIRM_INVALIDATED"); return }
        capturing = true
        trace("capture_authorized request_id=$requestId lease_id=$id")
        effects(Effect.StartCapture(id))
    }

    fun denied(id: String) { if (id == requestId) end("SERVER_DENIED") else trace("denial_ignored request_id=$id") }
    fun revoked(id: String, reason: String = "SERVER_REVOKED") {
        if (id == floorId) end(reason) else trace("revocation_ignored lease_id=$id")
    }
    fun error(id: String?, code: String) {
        if (id != null && id != requestId) { trace("error_ignored request_id=$id code=$code"); return }
        end("SERVER_ERROR_$code")
    }
    fun renew(id: String, now: Long, until: Long) {
        if (id != floorId) return
        if (now >= leaseUntil) { end("PONG_AFTER_LEASE_EXPIRY"); return }
        leaseUntil = maxOf(leaseUntil, minOf(until, talkUntil))
        trace("lease_renewed lease_id=$id remainingMs=${leaseUntil - now}")
    }
    fun tick(now: Long) {
        if (floorId != null && (now >= talkUntil || now >= leaseUntil)) end(if (now >= talkUntil) "MAX_DURATION" else "LOCAL_LEASE_EXPIRED")
    }
    fun end(reason: String = "USER_RELEASE") {
        if (requestId != null) trace("floor_stop reason=$reason request_id=$requestId lease_id=${floorId ?: "none"} micCapturing=$capturing")
        effects(Effect.StopCapture)
        val request = requestId
        val floor = floorId
        held = false; requestId = null; floorId = null; capturing = false; startedAt = 0; leaseUntil = 0; talkUntil = 0
        if (request != null) {
            if (floor != null) effects(Effect.Release(request, floor))
            else effects(Effect.Cancel(request))
        }
    }
}
