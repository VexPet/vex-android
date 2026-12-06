package app.vex.pet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.5.1 efficiency policies: offline backoff and a calmer proposals refresh. Pure functions, no Android. */
class EfficiencyTest {
    @Test fun noBackoffWhileHealthy() {
        assertEquals(3_000L, LaptopPoll.backoffMs(3_000L, 0))
        assertEquals(30_000L, LaptopPoll.backoffMs(30_000L, 0))
        assertEquals(3_000L, LaptopPoll.backoffMs(3_000L, -2))
    }

    @Test fun tailscaleBacksOffToThirtySeconds() {
        val seq = (1..8).map { LaptopPoll.backoffMs(LaptopPoll.TAILSCALE_MS, it) }
        assertEquals(listOf(6_000L, 12_000L, 24_000L, 30_000L, 30_000L, 30_000L, 30_000L, 30_000L), seq)
    }

    @Test fun tunnelBacksOffToTwoMinutesAndNeverBelowBase() {
        val seq = (1..6).map { LaptopPoll.backoffMs(LaptopPoll.TUNNEL_MS, it) }
        assertEquals(listOf(60_000L, 120_000L, 120_000L, 120_000L, 120_000L, 120_000L), seq)
        assertTrue(seq.all { it >= LaptopPoll.TUNNEL_MS })
    }

    @Test fun hugeFailureCountsDoNotOverflow() {
        assertEquals(30_000L, LaptopPoll.backoffMs(3_000L, 10_000))
        assertEquals(120_000L, LaptopPoll.backoffMs(30_000L, Int.MAX_VALUE))
    }

    @Test fun proposalsFetchedAtOnceThenAtMostEveryFifteenSeconds() {
        assertTrue(LaptopPoll.proposalsDue(0L, 1_000L, false))
        assertFalse(LaptopPoll.proposalsDue(1_000L, 4_000L, false))
        assertFalse(LaptopPoll.proposalsDue(1_000L, 15_999L, false))
        assertTrue(LaptopPoll.proposalsDue(1_000L, 16_000L, false))
    }

    @Test fun forceAndClockGoingBackwardsAlwaysFetch() {
        assertTrue(LaptopPoll.proposalsDue(10_000L, 10_500L, true))
        assertTrue(LaptopPoll.proposalsDue(10_000L, 9_000L, false))
    }
}
