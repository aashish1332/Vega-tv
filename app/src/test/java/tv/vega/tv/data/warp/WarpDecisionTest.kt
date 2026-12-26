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

    @Test fun playbackReloadsOnlyWhenPreparedPathIsStale() {
        // Direct playback started while WARP was still being proved.
        assertTrue(warpNeedsPlaybackReload(WarpPhase.CONNECTED, "a", false, "a"))
        assertFalse(warpNeedsPlaybackReload(WarpPhase.NOT_NEEDED, "a", false, "a"))
        assertFalse(warpNeedsPlaybackReload(WarpPhase.NOT_CONNECTED, "a", false, "a"))
        // Playback started through WARP, which was later dropped or revoked.
        assertFalse(warpNeedsPlaybackReload(WarpPhase.CONNECTED, "a", true, "a"))
        assertTrue(warpNeedsPlaybackReload(WarpPhase.NOT_CONNECTED, "a", true, "a"))
        assertTrue(warpNeedsPlaybackReload(WarpPhase.NOT_NEEDED, "a", true, "a"))
        // Not prepared yet, another link, or blank: nothing to reload.
        assertFalse(warpNeedsPlaybackReload(WarpPhase.CONNECTED, null, false, "a"))
        assertFalse(warpNeedsPlaybackReload(WarpPhase.CONNECTED, "b", false, "a"))
        assertFalse(warpNeedsPlaybackReload(WarpPhase.NOT_CONNECTED, "a", true, ""))
    }

    @Test fun playbackOnATornDownTunnelIsAlwaysStale() {
        // Prepared through the previous link's tunnel, then that tunnel was
        // stopped: reload even when this link's own verdict is also CONNECTED,
        // and reload direct when the verdict says direct.
        assertTrue(warpNeedsPlaybackReload(WarpPhase.CONNECTED, "a", preparedWithWarp = true, link = "a", preparedOnStaleTunnel = true))
        assertTrue(warpNeedsPlaybackReload(WarpPhase.NOT_NEEDED, "a", preparedWithWarp = true, link = "a", preparedOnStaleTunnel = true))
        assertTrue(warpNeedsPlaybackReload(WarpPhase.NOT_CONNECTED, "a", preparedWithWarp = true, link = "a", preparedOnStaleTunnel = true))
        // A direct prepare was never on a tunnel: a tunnel generation bump
        // does not make it stale.
        assertFalse(warpNeedsPlaybackReload(WarpPhase.NOT_NEEDED, "a", preparedWithWarp = false, link = "a", preparedOnStaleTunnel = true))
        // Reloading again after the stale decision (now prepared on the new
        // tunnel, generation current) settles: no endless reload loop.
        assertFalse(warpNeedsPlaybackReload(WarpPhase.CONNECTED, "a", preparedWithWarp = true, link = "a", preparedOnStaleTunnel = false))
    }

    @Test fun droppedTunnelIsDetectedOnlyForTheSettledConnectedLink() {
        assertTrue(warpTunnelDropped(true, "a", "a", WarpPhase.CONNECTED, tunnelUp = false))
        // Tunnel still up, verdict not connected, other link, disabled: no.
        assertFalse(warpTunnelDropped(true, "a", "a", WarpPhase.CONNECTED, tunnelUp = true))
        assertFalse(warpTunnelDropped(true, "a", "a", WarpPhase.NOT_CONNECTED, tunnelUp = false))
        assertFalse(warpTunnelDropped(true, "a", "a", WarpPhase.CHECKING, tunnelUp = false))
        assertFalse(warpTunnelDropped(true, "b", "a", WarpPhase.CONNECTED, tunnelUp = false))
        assertFalse(warpTunnelDropped(true, null, "a", WarpPhase.CONNECTED, tunnelUp = false))
        assertFalse(warpTunnelDropped(true, "a", "a", null, tunnelUp = false))
        assertFalse(warpTunnelDropped(false, "a", "a", WarpPhase.CONNECTED, tunnelUp = false))
        assertFalse(warpTunnelDropped(true, "", "", WarpPhase.CONNECTED, tunnelUp = false))
    }

    @Test fun failoverWaitsForWarpAndNeverAbandonsStreamEarly() {
        // Assessment still in flight, or verdict belongs to another link.
        assertTrue(shouldHoldFailover(true, null, "a", 0, 0))
        assertTrue(shouldHoldFailover(true, "b", "a", 0, 0))
        // A requested re-prepare has not landed yet. Covers direct -> WARP
        // (connected verdict) and the rejected reconnect of a dead tunnel
        // that reloads direct: the error belongs to the replaced path.
        assertTrue(shouldHoldFailover(true, "a", "a", 0, 1))
        // Settled verdict and playback prepared at the latest revision:
        // ordinary errors, whether that path is WARP or direct.
        assertFalse(shouldHoldFailover(true, "a", "a", 1, 1))
        assertFalse(shouldHoldFailover(true, "a", "a", 0, 0))
        // A prepare that failed leaves the revisions equal: never hold the
        // error card forever for a path that will not be rebuilt.
        assertTrue(shouldHoldFailover(true, "a", "a", 1, 2))
        assertFalse(shouldHoldFailover(true, "a", "a", 2, 2))
        // WARP disabled or blank link: never hold.
        assertFalse(shouldHoldFailover(false, null, "a", 0, 0))
        assertFalse(shouldHoldFailover(true, null, "", 0, 0))
    }

    @Test fun headStartIsBoundedButLongEnoughForDnsCheck() {
        assertTrue(WARP_PLAYBACK_HEAD_START_MS >= 8_000L)
        assertTrue(WARP_PLAYBACK_HEAD_START_MS <= 15_000L)
    }

    @Test fun badgeAlwaysNamesWarpPhase() {
        assertEquals("WARP: connected", WarpUiState(WarpPhase.CONNECTED, "").label)
        assertEquals("WARP: not connected", WarpUiState(WarpPhase.NOT_NEEDED, "").label)
        assertEquals("WARP: not connected", WarpUiState(WarpPhase.NOT_CONNECTED, "").label)
        assertEquals("WARP: checking stream…", WarpUiState(WarpPhase.CHECKING, "").label)
        assertEquals("WARP: connecting…", WarpUiState(WarpPhase.CONNECTING, "").label)
    }

    @Test fun badgeIsPartOfTheChromeAndHidesWithIt() {
        // Controls up: the live WARP state is visible.
        assertTrue(shouldShowWarpBadge(showUI = true, menuOpen = false, switching = false, autoNext = false))
        // Chrome auto-hidden: the badge disappears with the rest of the UI
        // instead of sitting over the picture for the whole film.
        assertFalse(shouldShowWarpBadge(showUI = false, menuOpen = false, switching = false, autoNext = false))
        // The menu panel, a server switch and the auto-next card withdraw the
        // normal chrome, so the badge yields to them too.
        assertFalse(shouldShowWarpBadge(showUI = true, menuOpen = true, switching = false, autoNext = false))
        assertFalse(shouldShowWarpBadge(showUI = true, menuOpen = false, switching = true, autoNext = false))
        assertFalse(shouldShowWarpBadge(showUI = true, menuOpen = false, switching = false, autoNext = true))
        assertFalse(shouldShowWarpBadge(showUI = false, menuOpen = false, switching = false, autoNext = true))
    }
}
