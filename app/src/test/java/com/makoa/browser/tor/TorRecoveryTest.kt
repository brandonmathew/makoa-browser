package com.makoa.browser.tor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TorRecoveryTest {

    @Test
    fun `backoff grows and caps at 60s`() {
        assertEquals(2_000L, TorRecoveryPolicy.backoffMs(1))
        assertEquals(5_000L, TorRecoveryPolicy.backoffMs(2))
        assertEquals(10_000L, TorRecoveryPolicy.backoffMs(3))
        assertEquals(60_000L, TorRecoveryPolicy.backoffMs(6))
        assertEquals(60_000L, TorRecoveryPolicy.backoffMs(100))
    }

    @Test
    fun `config errors never auto-retry`() {
        assertTrue(
            TorRecoveryPolicy.isConfigError("Bridge lines invalid: line 1"),
        )
        assertTrue(
            TorRecoveryPolicy.isConfigError(
                "Bridges are on but no bridge lines are saved",
            ),
        )
        assertFalse(
            TorRecoveryPolicy.isConfigError("Tor service disconnected"),
        )
        assertFalse(TorRecoveryPolicy.isConfigError("bootstrap stalled"))
    }

    @Test
    fun `torrc circuit defaults explicit, dirtiness unchanged`() {
        val torrc = TorConfig.buildTorrc()
        assertTrue(torrc.contains("LearnCircuitBuildTimeout 1"))
        assertTrue(torrc.contains("CircuitBuildTimeout 60"))
        assertTrue(torrc.contains("MaxCircuitDirtiness 600"))
        assertTrue(torrc.contains("MaxClientCircuitsPending 32"))
    }

    @Test
    fun `newnym spacing waits out the 10s rate limit`() {
        assertEquals(0L, TorRecoveryPolicy.newnymWaitMs(0L, 100_000L))
        assertEquals(
            10_000L,
            TorRecoveryPolicy.newnymWaitMs(100_000L, 100_000L),
        )
        assertEquals(
            4_000L,
            TorRecoveryPolicy.newnymWaitMs(100_000L, 106_000L),
        )
        assertEquals(0L, TorRecoveryPolicy.newnymWaitMs(100_000L, 110_000L))
        assertEquals(0L, TorRecoveryPolicy.newnymWaitMs(100_000L, 200_000L))
    }
}
