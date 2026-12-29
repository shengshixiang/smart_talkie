package com.smarttalkie

import org.junit.Assert.*
import org.junit.Test

class LeaseClockTest {
    @Test fun freshHeartbeatsRecoverAfterOneSlowRoundTrip() {
        val c = LeaseClock()
        c.reset(100_000, 100)
        // A ping spent most of its 1622 ms in transit to the server.
        c.observe(101_622, 1722, 1622)
        assertEquals(678L, c.deadline(104_122, 1722, 2500) - 1722)
        c.observe(102_582, 2722, 80)
        c.observe(103_582, 3722, 80)
        // A new grant needs to survive the next 1 s heartbeat. Keep the
        // full current RTT plus the 200 ms safety margin.
        assertEquals(2220L, c.deadline(106_082, 3722, 2500) - 3722)
    }

    @Test fun freshSampleDoesNotResurrectAnExpiredDeadline() {
        val c = LeaseClock()
        c.reset(100_000, 0)
        c.observe(101_600, 1600, 1600)
        assertEquals(2300L, c.deadline(104_100, 2300, 2500))
        c.observe(102_560, 2600, 80)
        assertEquals(2600L, c.deadline(104_100, 2600, 2500))
        // A new connection must not inherit estimates from the old one.
        c.reset(102_600, 2600)
        assertEquals(4900L, c.deadline(105_100, 2600, 2500))
    }

    @Test fun staleTimestampWithNewerArrivalCannotExtendLease() {
        val c = LeaseClock()
        c.reset(100_000, 0)
        c.observe(100_950, 1000, 100)
        c.observe(101_000, 2000, 20)
        assertEquals(3250L, c.deadline(103_500, 2000, 2500))
    }

    @Test fun elapsedTimeAndRttReduceLeaseInsteadOfExtendingIt() {
        val c = LeaseClock(); c.reset(100_000, 100)
        assertEquals(2400L, c.deadline(102_500, 100, 2500))
        assertEquals(2400L, c.deadline(102_500, 700, 2500))
        c.observe(100_500, 900, 800)
        assertEquals(1900L, c.deadline(102_500, 900, 2500))
        c.observe(99_000, 1000, 0)
        assertEquals(1900L, c.deadline(102_500, 1000, 2500))
        assertEquals(4000L, c.deadline(102_500, 4000, 2500))
    }
}
