package tv.vega.tv.data.net

import okhttp3.Dns
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap

/**
 * DNS whose answer can change per host at runtime.
 *
 * The shared OkHttp clients are built once with this instance. A background
 * measurement ([VideoDnsTuner]) can then pin a different resolver for one
 * video host without rebuilding a client or dropping its connection pool:
 * OkHttp asks [lookup] for each new connection, and an already-open connection
 * keeps its address.
 *
 * [fallback] is the resolver the user configured (system DNS when DoH is off).
 * A pin only exists after a measurement beat the fallback by a clear margin.
 *
 * Answers from a DoH (or pinned) resolver are cached for a minute: without
 * this every new range connection paid another HTTPS round trip (measured
 * 0.2-0.8 s) while the system resolver answers in ~0.05 s. System DNS is not
 * cached here - the OS already does it, and a second cache would only keep a
 * stale address after a network change.
 */
class AdaptiveDns(@Volatile var fallback: Dns = Dns.SYSTEM) : Dns {
    private class Entry(val expiresAt: Long, val addresses: List<InetAddress>)

    private val pinned = ConcurrentHashMap<String, Dns>()
    private val answers = ConcurrentHashMap<String, Entry>()

    override fun lookup(hostname: String): List<InetAddress> {
        val dns = pinned[hostname] ?: fallback
        if (dns === Dns.SYSTEM) {
            return dns.lookup(hostname)
        }
        val now = System.currentTimeMillis()
        answers[hostname]?.let { if (it.expiresAt > now) return it.addresses }
        val addresses = dns.lookup(hostname)
        answers[hostname] = Entry(now + TTL_MS, addresses)
        return addresses
    }

    fun pinnedFor(hostname: String): Dns? = pinned[hostname]

    fun pin(hostname: String, dns: Dns) {
        pinned[hostname] = dns
        // The old answer belongs to the old resolver.
        answers.remove(hostname)
    }

    /** Drops every pin and cached answer; a resolver setting change makes them stale. */
    fun clear() {
        pinned.clear()
        answers.clear()
    }

    private companion object {
        const val TTL_MS = 60_000L
    }
}
