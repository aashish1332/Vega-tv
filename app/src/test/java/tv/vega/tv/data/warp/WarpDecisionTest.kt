package tv.vega.tv.data.warp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WarpDecisionTest {
    @Test fun keepsWarpOnlyWhenClearlyFaster() {
        assertTrue(shouldKeepWarp(100.0, 200.0))
        assertFalse(shouldKeepWarp(100.0, 130.0))
        assertFalse(shouldKeepWarp(100.0, 120.0))
        assertTrue(shouldKeepWarp(100.0, 131.0))
    }

    @Test fun failedProbesNeverPickWarpBlind() {
        assertFalse(shouldKeepWarp(0.0, 0.0))
        assertFalse(shouldKeepWarp(50.0, 0.0))
        assertTrue(shouldKeepWarp(0.0, 10.0))
        assertTrue(shouldKeepWarp(-1.0, 10.0))
    }

    @Test fun nonFiniteValuesAreRejected() {
        assertFalse(shouldKeepWarp(Double.NaN, 50.0))
        assertFalse(shouldKeepWarp(50.0, Double.POSITIVE_INFINITY))
        assertFalse(shouldKeepWarp(50.0, Double.NaN))
    }

    @Test fun parsesCloudflareTraceFields() {
        val body = """
            fl=123f45
            h=www.cloudflare.com
            ip=203.0.113.7
            ts=1700000000.123
            warp=on
            loc=NP
        """.trimIndent()
        assertEquals("ip=203.0.113.7 warp=on loc=NP", parseCloudflareTrace(body))
    }

    @Test fun traceWithoutIpIsNull() {
        assertNull(parseCloudflareTrace("fl=1\nwarp=off\n"))
    }

    @Test fun traceMissingWarpAndLocUsesQuestionMarks() {
        assertEquals("ip=198.51.100.1 warp=? loc=?", parseCloudflareTrace("ip=198.51.100.1\n"))
    }

    @Test fun onlyExplicitWarpOffCountsAsBypass() {
        assertTrue(traceSaysWarpOff("ip=203.0.113.7 warp=off loc=IN"))
        assertFalse(traceSaysWarpOff("ip=203.0.113.7 warp=on loc=IN"))
        assertFalse(traceSaysWarpOff("ip=203.0.113.7 warp=? loc=IN"))
        assertFalse(traceSaysWarpOff(null))
    }

    @Test fun triesWarpOnlyWhenEveryResolverIsSlow() {
        assertTrue(shouldTryWarp(listOf(120.0, 340.0, 599.0)))
        // One fast resolver is enough: WARP must not be connected.
        assertFalse(shouldTryWarp(listOf(120.0, 600.0, 90.0)))
        assertFalse(shouldTryWarp(listOf(2500.0)))
        // All failed: nothing is known to be fast, so WARP may rescue it.
        assertTrue(shouldTryWarp(listOf(0.0, 0.0, -1.0)))
        assertTrue(shouldTryWarp(emptyList()))
        assertTrue(shouldTryWarp(listOf(Double.NaN, 50.0)))
        assertFalse(shouldTryWarp(listOf(100.0), slowKbps = 0.0))
    }

    @Test fun formatsDnsScoresForBadgeAndLog() {
        assertEquals(
            "current 320 KB/s · system failed",
            formatDnsSpeeds(listOf("current" to 320.4, "system" to 0.0)),
        )
        assertEquals("no resolver measured", formatDnsSpeeds(emptyList()))
    }

    @Test fun stallRetriesWarpOnlyAfterSettledVerdict() {
        assertTrue(shouldRetryWarpOnStall(WarpPhase.NOT_NEEDED))
        assertTrue(shouldRetryWarpOnStall(WarpPhase.NOT_CONNECTED))
        assertFalse(shouldRetryWarpOnStall(WarpPhase.CHECKING))
        assertFalse(shouldRetryWarpOnStall(WarpPhase.CONNECTING))
        assertFalse(shouldRetryWarpOnStall(WarpPhase.CONNECTED))
        assertFalse(shouldRetryWarpOnStall(null))
    }

    @Test fun badgeAlwaysNamesWarpPhase() {
        assertEquals("WARP: connected", WarpUiState(WarpPhase.CONNECTED, "").label)
        assertEquals("WARP: not connected", WarpUiState(WarpPhase.NOT_NEEDED, "").label)
        assertEquals("WARP: not connected", WarpUiState(WarpPhase.NOT_CONNECTED, "").label)
        assertEquals("WARP: checking stream…", WarpUiState(WarpPhase.CHECKING, "").label)
        assertEquals("WARP: connecting…", WarpUiState(WarpPhase.CONNECTING, "").label)
    }
}
