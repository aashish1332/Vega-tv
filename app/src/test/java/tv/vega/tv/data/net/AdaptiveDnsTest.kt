package tv.vega.tv.data.net

import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.InetAddress

/**
 * AdaptiveDns is the piece that makes a per-video resolver pin possible
 * without rebuilding a client. These tests use fake resolvers only: the
 * network behaviour is not asserted here.
 */
class AdaptiveDnsTest {
    private fun address(last: Int): InetAddress =
        InetAddress.getByAddress(byteArrayOf(10, 0, 0, last.toByte()))

    private fun resolver(vararg last: Int): Dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> = last.map { address(it) }
    }

    @Test
    fun usesFallbackUntilPinned() {
        val adaptive = AdaptiveDns(resolver(1))
        assertEquals(listOf(address(1)), adaptive.lookup("example.test"))
    }

    @Test
    fun pinAppliesOnlyToItsHost() {
        val adaptive = AdaptiveDns(resolver(1))
        adaptive.pin("a.test", resolver(2))
        assertEquals(listOf(address(2)), adaptive.lookup("a.test"))
        assertEquals(listOf(address(1)), adaptive.lookup("b.test"))
    }

    @Test
    fun clearDropsEveryPin() {
        val adaptive = AdaptiveDns(resolver(1))
        adaptive.pin("a.test", resolver(2))
        adaptive.clear()
        assertEquals(listOf(address(1)), adaptive.lookup("a.test"))
    }

    @Test
    fun newFallbackKeepsPinnedHosts() {
        val adaptive = AdaptiveDns(resolver(1))
        adaptive.pin("a.test", resolver(2))
        adaptive.fallback = resolver(3)
        assertEquals(listOf(address(2)), adaptive.lookup("a.test"))
        assertEquals(listOf(address(3)), adaptive.lookup("b.test"))
    }
}
