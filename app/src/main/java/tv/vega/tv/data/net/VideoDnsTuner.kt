@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package tv.vega.tv.data.net

import android.net.Uri
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import java.util.concurrent.ConcurrentHashMap

/**
 * Measures which DNS answer actually delivers one video fastest, then pins it
 * for that host through [AdaptiveDns].
 *
 * Per video, not per app: the host that serves a film is the only host whose
 * edge matters, and a resolver that is fast for one CDN can be slow for
 * another. The race runs once per host, in the background, after playback is
 * already running; it never blocks the first frame and the current resolver
 * keeps serving until a candidate wins.
 *
 * Resolvers that return the same address set are measured once: after DNS the
 * connection goes to an IP, so an identical IP set cannot deliver differently.
 * A candidate must be [SIGNIFICANT] times faster than the current one to be
 * pinned, and a refused request stops the race instead of poking the server
 * further.
 */
class VideoDnsTuner(
    private val base: OkHttpClient,
    private val adaptive: AdaptiveDns,
) {
    /** Host -> winning label, or "kept"; a host is raced at most once. */
    private val raced = ConcurrentHashMap<String, String>()
    // newKeySet is API 24; minSdk is 21.
    private val running: MutableSet<String> =
        java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private val bootstrap: OkHttpClient by lazy { OkHttpClient.Builder().build() }

    private fun doh(url: String): Dns? = runCatching {
        DnsOverHttps.Builder().client(bootstrap).url(url.toHttpUrl()).build()
    }.getOrNull()

    /**
     * Races the resolvers for [url]. [sourceFor] must build a fresh DataSource
     * with the same headers the player uses for the given client.
     *
     * Blocking network work: call from an IO dispatcher.
     *
     * @return the winning label, "kept", or null when nothing was raced
     */
    fun tune(url: String, sourceFor: (OkHttpClient) -> DataSource): String? {
        val host = runCatching { Uri.parse(url).host }.getOrNull() ?: return null
        if (host.isBlank()) return null
        raced[host]?.let { return it }
        if (adaptive.pinnedFor(host) != null) return "pinned"
        if (!running.add(host)) return null
        try {
            val candidates = ArrayList<Pair<String, Dns>>()
            val seen = HashSet<Dns>()
            fun add(label: String, dns: Dns?) {
                if (dns != null && seen.add(dns)) candidates.add(label to dns)
            }
            add("current", adaptive.fallback)
            add("system", Dns.SYSTEM)
            add("cloudflare", doh("https://cloudflare-dns.com/dns-query"))
            add("google", doh("https://dns.google/dns-query"))

            val scores = LinkedHashMap<String, Double>()
            val scoreByAddresses = HashMap<String, Double>()
            for ((label, dns) in candidates) {
                val addresses = runCatching { dns.lookup(host) }.getOrNull().orEmpty()
                if (addresses.isEmpty()) continue
                val key = addresses.mapNotNull { it.hostAddress }.sorted().joinToString(",")
                val score = scoreByAddresses.getOrPut(key) {
                    measure(dns, url, sourceFor)
                }
                scores[label] = score
                if (score <= 0.0 && label != "current") {
                    // The server refused this extra request; do not keep
                    // opening more of them.
                    break
                }
            }
            val best = scores.entries.maxByOrNull { it.value }
            val baseline = scores["current"] ?: 0.0
            val winner = when {
                best == null || best.value <= 0.0 -> "kept"
                best.key == "current" -> "kept"
                best.value >= baseline * SIGNIFICANT -> best.key
                else -> "kept"
            }
            if (winner != "kept") {
                candidates.firstOrNull { it.first == winner }?.second?.let {
                    adaptive.pin(host, it)
                }
            }
            raced[host] = winner
            return winner
        } finally {
            running.remove(host)
        }
    }

    /** KB/s over one bounded read through [dns], or 0 on any failure. */
    private fun measure(
        dns: Dns,
        url: String,
        sourceFor: (OkHttpClient) -> DataSource,
    ): Double {
        // An own pool: OkHttpClient.newBuilder() would share the player's pool,
        // and evicting this probe's connections must never touch playback's.
        val client = base.newBuilder()
            .dns(dns)
            .connectionPool(okhttp3.ConnectionPool(0, 1, java.util.concurrent.TimeUnit.SECONDS))
            .connectTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
            .build()
        val source = sourceFor(client)
        return try {
            source.open(
                DataSpec(Uri.parse(url)).buildUpon()
                    .setPosition(0)
                    .setLength(PROBE_BYTES.toLong())
                    .build(),
            )
            val buffer = ByteArray(16 * 1024)
            var total = 0L
            val start = System.nanoTime()
            while (total < PROBE_BYTES) {
                val read = source.read(buffer, 0, buffer.size)
                if (read <= 0) break
                total += read
            }
            val ms = (System.nanoTime() - start) / 1_000_000.0
            if (ms <= 0.0) 0.0 else total / ms
        } catch (_: Throwable) {
            0.0
        } finally {
            runCatching { source.close() }
            client.connectionPool.evictAll()
        }
    }

    private companion object {
        /** Enough to rank a path, small enough to hide behind playback. */
        const val PROBE_BYTES = 64 * 1024
        /** A winner must be this much faster than what is serving now. */
        const val SIGNIFICANT = 1.3
    }
}
