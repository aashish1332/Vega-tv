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
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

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
    // Serialises probe transfers between tune() and measureResolvers(): the
    // two background checks must never open competing connections to the
    // same stream host, and a stream server must only see one probe at a time.
    // A blocking lock (both callers run on IO threads) lets measureResolvers
    // stay a plain blocking call instead of needing runBlocking.
    private val probeLock = ReentrantLock(true)
    // A tuner belongs to one player session. Closing it on player exit stops
    // a tune() still finishing on its background thread from pinning a host
    // after the exit cleanup already cleared the player-scoped answers.
    private val lifecycle = Any()
    @Volatile
    private var closed = false
    // DoH bootstrap for resolver measurement. Short timeouts: a resolver
    // that cannot answer DNS quickly is not useful for deciding whether a
    // video is fast, and must never hold the WARP check hostage.
    private val bootstrap: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .callTimeout(4, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }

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
        if (closed) return null
        val host = runCatching { Uri.parse(url).host }.getOrNull() ?: return null
        if (host.isBlank()) return null
        raced[host]?.let { return it }
        if (adaptive.pinnedFor(host) != null) return "pinned"
        if (!running.add(host)) return null
        try {
            val candidates = candidates()
            val scores = LinkedHashMap<String, Double>()
            val scoreByAddresses = HashMap<String, Double>()
            for ((label, dns) in candidates) {
                if (closed) return null
                val addresses = runCatching { dns.lookup(host) }.getOrNull().orEmpty()
                if (addresses.isEmpty()) continue
                val key = addresses.mapNotNull { it.hostAddress }.sorted().joinToString(",")
                val score = scoreByAddresses.getOrPut(key) {
                    probeLock.withLock { measure(dns, url, sourceFor) }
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
            // Pinning and closing are ordered by the same monitor, and the
            // caller clears AdaptiveDns right after close(): a pin can either
            // land before close (and be cleared with it) or not at all.
            synchronized(lifecycle) {
                if (closed) return null
                if (winner != "kept") {
                    candidates.firstOrNull { it.first == winner }?.second?.let {
                        adaptive.pin(host, it)
                    }
                }
                raced[host] = winner
            }
            return winner
        } finally {
            running.remove(host)
        }
    }

    /**
     * Ends this tuner's player session: a race still in flight stops before
     * its next probe and will not pin anything. Call before clearing
     * AdaptiveDns on player exit.
     */
    fun close() {
        synchronized(lifecycle) { closed = true }
    }

    private fun candidates(): List<Pair<String, Dns>> {
        val list = ArrayList<Pair<String, Dns>>()
        val seen = HashSet<Dns>()
        fun add(label: String, dns: Dns?) {
            if (dns != null && seen.add(dns)) list.add(label to dns)
        }
        add("current", adaptive.fallback)
        add("system", Dns.SYSTEM)
        add("cloudflare", doh("https://cloudflare-dns.com/dns-query"))
        add("google", doh("https://dns.google/dns-query"))
        return list
    }

    /**
     * Measures the stream's speed through resolver candidates without
     * pinning or side effects. [probe] does the actual transfer with the
     * client it is handed (each client resolves only through one resolver).
     * Blocking: call it on an IO thread. Measurement is sequential and
     * serialised with [tune] through the same probe lock, because stream hosts
     * (e.g. Pixeldrain) punish concurrent range requests. It stops as soon as
     * a score satisfies [stopWhen] (one fast resolver already proves WARP is
     * not needed, so the candidates after it are omitted instead of opening
     * needless connections), or as soon as [shouldStop] reports that the
     * caller was cancelled (for example the viewer switched server).
     *
     * @return label -> KB/s in candidate order; 0.0 means that resolver
     *         failed or delivered nothing. Every candidate is reported unless
     *         [stopWhen] ended the run early.
     */
    fun measureResolvers(
        url: String,
        stopWhen: (Double) -> Boolean = { false },
        shouldStop: () -> Boolean = { false },
        probe: (OkHttpClient) -> Double,
    ): List<Pair<String, Double>> {
        val host = runCatching { Uri.parse(url).host }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: return emptyList()
        val scores = ArrayList<Pair<String, Double>>()
        val byAddresses = HashMap<String, Double>()
        for ((label, dns) in candidates()) {
            if (shouldStop()) break
            val addresses = runCatching { dns.lookup(host) }.getOrNull().orEmpty()
            if (shouldStop()) break
            if (addresses.isEmpty()) {
                scores.add(label to 0.0)
                if (stopWhen(0.0)) break
                continue
            }
            val key = addresses.mapNotNull { it.hostAddress }.sorted().joinToString(",")
            val known = byAddresses[key]
            if (known != null) {
                scores.add(label to known)
                if (stopWhen(known)) break
                continue
            }
            val client = clientFor(dns)
            var measured: Double? = null
            try {
                probeLock.withLock {
                    if (!shouldStop()) measured = probe(client)
                }
            } catch (_: Throwable) {
                measured = null
            } finally {
                client.connectionPool.evictAll()
            }
            if (shouldStop()) break
            val raw = measured ?: 0.0
            val score = if (raw.isFinite() && raw > 0.0) raw else 0.0
            byAddresses[key] = score
            scores.add(label to score)
            if (stopWhen(score)) break
        }
        return scores
    }

    /** Client bound to one resolver with its own pool, safe to evict after. */
    private fun clientFor(dns: Dns): OkHttpClient =
        // An own pool: OkHttpClient.newBuilder() would share the player's pool,
        // and evicting this probe's connections must never touch playback's.
        base.newBuilder()
            .dns(dns)
            .connectionPool(okhttp3.ConnectionPool(0, 1, java.util.concurrent.TimeUnit.SECONDS))
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .callTimeout(7, TimeUnit.SECONDS)
            .build()

    /** KB/s over one bounded read through [dns], or 0 on any failure. */
    private fun measure(
        dns: Dns,
        url: String,
        sourceFor: (OkHttpClient) -> DataSource,
    ): Double {
        val client = clientFor(dns)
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
