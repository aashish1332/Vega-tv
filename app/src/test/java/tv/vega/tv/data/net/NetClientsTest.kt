package tv.vega.tv.data.net

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Test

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
}
