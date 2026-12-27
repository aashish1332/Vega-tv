package tv.vega.tv.data.providers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression coverage for the "No provider" card-tap failure: Home renders
 * every installed provider's feed, but a missing or stale persisted active ref
 * must never leave detail with nothing to resolve against.
 */
class ActiveProviderResolverTest {
    private val zenda = "Zenda-Cross:4khdhub"
    private val uhd = "Zenda-Cross:uhdmovies"
    private val vega = "Zenda-Cross:vega"

    @Test
    fun keepsStoredChoiceWhenStillInstalled() {
        assertEquals(uhd, ActiveProviderResolver.resolve(uhd, listOf(zenda, uhd)))
        assertFalse(ActiveProviderResolver.needsRepair(uhd, uhd))
    }

    @Test
    fun missingActiveRefFallsBackToFirstInstalled() {
        val resolved = ActiveProviderResolver.resolve(null, listOf(zenda, uhd))
        assertEquals(zenda, resolved)
        assertTrue(ActiveProviderResolver.needsRepair(null, resolved!!))

        val blank = ActiveProviderResolver.resolve("   ", listOf(zenda, uhd))
        assertEquals(zenda, blank)
    }

    @Test
    fun staleActiveRefFromUninstalledOrBlockedProviderRecovers() {
        // The stored provider is no longer in the installed list (uninstalled,
        // renamed, or filtered by ProviderPolicy).
        assertEquals(zenda, ActiveProviderResolver.resolve("Zenda-Cross:removed", listOf(zenda, uhd)))
    }

    @Test
    fun bareProviderValueIsAcceptedOnlyWhenUnambiguous() {
        assertEquals(uhd, ActiveProviderResolver.resolve("uhdmovies", listOf(zenda, uhd)))
        // Two sources publish the same value. A bare value cannot say which
        // one was meant, so it falls back deterministically to the first ref.
        val two = listOf("Zenda-Cross:vega", "Other-Cross:vega")
        val resolved = ActiveProviderResolver.resolve("vega", two)
        assertEquals("Zenda-Cross:vega", resolved)
        // If the stored choice was the other source's vega, it is kept.
        assertEquals("Other-Cross:vega", ActiveProviderResolver.resolve("Other-Cross:vega", two))
    }

    @Test
    fun bareAndPaddedStoredRefsAreCanonicalised() {
        assertEquals(zenda, ActiveProviderResolver.resolve("4khdhub", listOf(zenda, uhd)))
        assertTrue(ActiveProviderResolver.needsRepair("4khdhub", zenda))
        assertEquals(zenda, ActiveProviderResolver.resolve("  $zenda  ", listOf(zenda, uhd)))
        assertTrue(ActiveProviderResolver.needsRepair("  $zenda  ", zenda))
    }

    @Test
    fun nothingInstalledResolvesToNull() {
        assertNull(ActiveProviderResolver.resolve(zenda, emptyList()))
    }

    @Test
    fun validLaterProviderIsPreserved() {
        assertEquals(vega, ActiveProviderResolver.resolve(vega, listOf(zenda, uhd, vega)))
    }
}
