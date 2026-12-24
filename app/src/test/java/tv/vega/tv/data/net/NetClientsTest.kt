package tv.vega.tv.data.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Test
import tv.vega.tv.data.settings.ProxyPref

/**
 * The shared object must initialize. Its properties are initialized in
 * declaration order, and the client builder writes to the adaptive resolver:
 * when the client was declared first, the object died with an NPE at class
 * init and the provider bridge reported "Java exception was raised during
 * method invocation".
 */
class NetClientsTest {
    @Test
    fun sharedClientUsesTheAdaptiveResolver() {
        assertNotNull(NetClients.http)
        assertNotNull(NetClients.adaptiveDns.fallback)
        assertSame(NetClients.adaptiveDns, NetClients.http.dns)
    }

    @Test
    fun disabledProxyReportsOffWithoutProbing() {
        var probed = false
        val state = checkProxy(ProxyPref(mode = "off")) { _, _ ->
            probed = true
            true
        }
        assertEquals(ProxyStatus.OFF, state)
        assertEquals(false, probed)
    }

    @Test
    fun reachableProxyIsActive() {
        val state = checkProxy(ProxyPref(mode = "socks5", host = "127.0.0.1", port = 1080)) { host, port ->
            host == "127.0.0.1" && port == 1080
        }
        assertEquals(ProxyStatus.ACTIVE, state)
    }

    @Test
    fun deadProxyIsIgnoredInsteadOfBreakingNetworking() {
        val state = checkProxy(ProxyPref(mode = "http", host = "127.0.0.1", port = 1080)) { _, _ -> false }
        assertEquals(ProxyStatus.UNREACHABLE, state)
    }
}
