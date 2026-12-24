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
}
