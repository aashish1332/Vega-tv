package tv.vega.tv.data.net

import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.InetAddress

private fun fakeAddress(last: Int): InetAddress =
    InetAddress.getByAddress(byteArrayOf(10, 0, 0, last.toByte()))

private fun resolver(vararg last: Int): Dns = object : Dns {
    override fun lookup(hostname: String): List<InetAddress> = last.map { fakeAddress(it) }
}

/** Counts how often the network resolver was actually asked. */
private class CountingResolver(private val last: Int) : Dns {
    var calls = 0
    override fun lookup(hostname: String): List<InetAddress> {
        calls++
        return listOf(fakeAddress(last))
    }
}

/**
 * AdaptiveDns is the piece that makes a per-video resolver pin possible
 * without rebuilding a client, and its answer cache is what keeps DoH from
 * paying a round trip per connection. These tests use fake resolvers only:
 * the network behaviour is not asserted here.
 */
class AdaptiveDnsTest {
    @Test
    fun usesFallbackUntilPinned() {
        val adaptive = AdaptiveDns(resolver(1))
        assertEquals(listOf(fakeAddress(1)), adaptive.lookup("example.test"))
    }

    @Test
    fun pinAppliesOnlyToItsHost() {
        val adaptive = AdaptiveDns(resolver(1))
        adaptive.pin("a.test", resolver(2))
        assertEquals(listOf(fakeAddress(2)), adaptive.lookup("a.test"))
        assertEquals(listOf(fakeAddress(1)), adaptive.lookup("b.test"))
    }

    @Test
    fun clearDropsEveryPin() {
        val adaptive = AdaptiveDns(resolver(1))
        adaptive.pin("a.test", resolver(2))
        adaptive.clear()
        assertEquals(listOf(fakeAddress(1)), adaptive.lookup("a.test"))
    }

    @Test
    fun newFallbackKeepsPinnedHosts() {
        val adaptive = AdaptiveDns(resolver(1))
        adaptive.pin("a.test", resolver(2))
        adaptive.fallback = resolver(3)
        assertEquals(listOf(fakeAddress(2)), adaptive.lookup("a.test"))
        assertEquals(listOf(fakeAddress(3)), adaptive.lookup("b.test"))
    }

    @Test
    fun repeatsAreServedFromTheCache() {
        val counting = CountingResolver(1)
        val adaptive = AdaptiveDns(counting)
        assertEquals(listOf(fakeAddress(1)), adaptive.lookup("a.test"))
        assertEquals(listOf(fakeAddress(1)), adaptive.lookup("a.test"))
        assertEquals(1, counting.calls)
    }

    @Test
    fun pinInvalidatesTheCachedAnswer() {
        val counting = CountingResolver(1)
        val adaptive = AdaptiveDns(counting)
        adaptive.lookup("a.test")
        adaptive.pin("a.test", resolver(2))
        assertEquals(listOf(fakeAddress(2)), adaptive.lookup("a.test"))
        assertEquals(1, counting.calls)
    }

    @Test
    fun clearInvalidatesTheCache() {
        val counting = CountingResolver(1)
        val adaptive = AdaptiveDns(counting)
        adaptive.lookup("a.test")
        adaptive.clear()
        adaptive.lookup("a.test")
        assertEquals(2, counting.calls)
    }
}
