package com.smarttalkie

/** One immutable ICE generation per WebSocket/PeerConnection; never reused for reconnect.
 * Null is an explicit terminal item, buffered after candidates until description is ready.
 */
class IceRound<T>(private val key: (T) -> String, private val emit: (T?) -> Unit) {
    enum class Result { ACCEPTED, DUPLICATE, AFTER_END, CLOSED, LIMIT }
    private val seen = mutableSetOf<String>()
    private val pending = mutableListOf<T?>()
    private var descriptionReady = false
    private var closed = false
    var ended = false; private set
    fun accept(candidate: T?): Result {
        if (closed) return Result.CLOSED
        if (candidate == null) {
            if (ended) return Result.DUPLICATE
            ended = true
        } else {
            if (ended) return Result.AFTER_END
            val id = key(candidate)
            if (id in seen) return Result.DUPLICATE
            if (seen.size >= 256) return Result.LIMIT
            seen.add(id)
        }
        if (descriptionReady) emit(candidate) else pending.add(candidate)
        return Result.ACCEPTED
    }
    fun ready() {
        if (closed || descriptionReady) return
        descriptionReady = true
        val batch = pending.toList(); pending.clear()
        batch.forEach { if (!closed) emit(it) }
    }
    fun close() { closed = true; pending.clear(); seen.clear() }
}
