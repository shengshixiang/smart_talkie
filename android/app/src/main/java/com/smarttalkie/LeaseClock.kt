package com.smarttalkie

/** Conservative server-epoch → monotonic conversion; a delayed clock update cannot go backwards. */
class LeaseClock {
    private var serverBase = 0L
    private var monotonicBase = 0L
    fun reset(serverNow: Long, now: Long) { serverBase = serverNow; monotonicBase = now }
    fun observe(serverNow: Long, now: Long, roundTrip: Long) {
        serverBase = maxOf(serverNow + roundTrip.coerceAtLeast(0), serverBase + now - monotonicBase)
        monotonicBase = now
    }
    fun deadline(epoch: Long, now: Long, maxDuration: Long): Long =
        now + (epoch - (serverBase + now - monotonicBase) - 200).coerceIn(0, maxDuration)
}
