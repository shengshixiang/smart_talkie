package com.smarttalkie

/** Convert server deadlines to elapsed time, allowing for the full RTT of each pong. */
class LeaseClock {
    private var serverSample = 0L
    private var upperBase = 0L
    private var monotonicBase = 0L
    private var lastEstimate = 0L

    fun reset(serverNow: Long, now: Long) {
        serverSample = serverNow
        upperBase = serverNow
        monotonicBase = now
        lastEstimate = serverNow
    }

    fun observe(serverNow: Long, now: Long, roundTrip: Long) {
        val elapsed = now - monotonicBase
        val upper = serverNow + roundTrip.coerceAtLeast(0)
        // Reject stale observations, including a whole interval behind the previous lower bound.
        if (elapsed < 0 || serverNow < serverSample || upper < serverSample + elapsed) return
        // A fresh pong supplies its own upper bound. Projecting a past RTT spike
        // forward forever can leave less than one heartbeat for every future grant.
        serverSample = serverNow
        upperBase = upper
        monotonicBase = now
    }

    fun deadline(epoch: Long, now: Long, maxDuration: Long): Long {
        lastEstimate = maxOf(lastEstimate, upperBase + now - monotonicBase)
        return now + (epoch - lastEstimate - 200).coerceIn(0, maxDuration)
    }
}
