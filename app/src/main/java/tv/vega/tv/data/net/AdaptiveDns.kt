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
 */
class AdaptiveDns(@Volatile var fallback: Dns = Dns.SYSTEM) : Dns {
    private val pinned = ConcurrentHashMap<String, Dns>()

    override fun lookup(hostname: String): List<InetAddress> =
        (pinned[hostname] ?: fallback).lookup(hostname)

    fun pinnedFor(hostname: String): Dns? = pinned[hostname]

    fun pin(hostname: String, dns: Dns) {
        pinned[hostname] = dns
    }

    /** Drops every pin; a resolver setting change makes them stale. */
    fun clear() {
        pinned.clear()
    }
}
