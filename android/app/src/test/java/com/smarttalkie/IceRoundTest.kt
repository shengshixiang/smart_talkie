package com.smarttalkie

import org.junit.Assert.*
import org.junit.Test

class IceRoundTest {
    @Test fun candidateThenNullThenCandidateHasSingleTerminalMarker() {
        val sent = mutableListOf<String?>()
        val round = IceRound<String>({ it }, sent::add)
        round.ready()
        assertEquals(IceRound.Result.ACCEPTED, round.accept("one"))
        assertEquals(IceRound.Result.DUPLICATE, round.accept("one"))
        assertEquals(IceRound.Result.ACCEPTED, round.accept(null))
        assertEquals(IceRound.Result.DUPLICATE, round.accept(null))
        assertEquals(IceRound.Result.AFTER_END, round.accept("two"))
        assertEquals(listOf("one", null), sent)
    }
    @Test fun remoteEndBeforeDescriptionFlushesAfterAllCandidatesInOrder() {
        val added = mutableListOf<String?>()
        val round = IceRound<String>({ it }, added::add)
        round.accept("a"); round.accept("b"); round.accept(null)
        assertTrue(round.ended); assertTrue(added.isEmpty())
        round.ready(); round.ready()
        assertEquals(listOf("a", "b", null), added)
        assertEquals(IceRound.Result.AFTER_END, round.accept("late"))
    }
    @Test fun reconnectRoundCannotConsumeOldRoundCallbacks() {
        val oldSent = mutableListOf<String?>(); val newSent = mutableListOf<String?>()
        val old = IceRound<String>({ it }, oldSent::add)
        old.accept("old"); old.close()
        val fresh = IceRound<String>({ it }, newSent::add); fresh.ready(); fresh.accept("new")
        old.ready(); assertEquals(IceRound.Result.CLOSED, old.accept(null))
        assertTrue(oldSent.isEmpty()); assertEquals(listOf("new"), newSent)
    }
    @Test fun boundedCacheRejectsThe257thDistinctCandidate() {
        val round = IceRound<String>({ it }, {})
        repeat(256) { assertEquals(IceRound.Result.ACCEPTED, round.accept("$it")) }
        assertEquals(IceRound.Result.LIMIT, round.accept("overflow"))
    }
}
