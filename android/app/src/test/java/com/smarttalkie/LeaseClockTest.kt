package com.smarttalkie

import org.junit.Assert.*
import org.junit.Test

class LeaseClockTest {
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
