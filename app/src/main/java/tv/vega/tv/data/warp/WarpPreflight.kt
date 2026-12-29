package tv.vega.tv.data.warp

import android.util.Log
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Finds which Cloudflare WARP edge currently answers a real WireGuard
 * handshake, before the player raises its VPN.
 *
 * <p>Why this exists: WARP registrations name `engage.cloudflareclient.com`,
 * which resolves to a fixed anycast edge (162.159.192.1 over IPv4, which
 * WireGuard's resolver prefers, or 2606:4700:d0::a29f:c001 over IPv4-less
 * paths) on UDP 2408. On some networks that edge, or UDP 2408 itself, is
 * filtered while another anycast edge on 500/1701/4500 works. WireGuard's
 * backend starts the tunnel against that one edge and a dead peer only shows
 * up as "tunnel up, no traffic", so the player used to report "stream
 * unreachable through WARP" and give up on WARP entirely. Probing handshakes
 * first finds a live edge in a couple of seconds and the tunnel is then
 * started against that verified address.
 */
internal object WarpPreflight {
    private const val TAG = "VegaWarp"
    private val RANDOM = SecureRandom()

    /**
     * Per-pass wait. Handshakes measured on 2026-12-29 answered in roughly
     * 190-480 ms from a PC; 2000 ms leaves headroom for a slow TV uplink
     * while a silent pass still finishes within a few seconds.
     */
    const val DEFAULT_TIMEOUT_MS = 2_000L

    /**
     * Faster first try for the endpoint that worked last time: it answered
     * recently, so a quick unanswered probe means "re-verify the rest" rather
     * than "wait a full pass timeout".
     */
    const val QUICK_TIMEOUT_MS = 900L

    class Result(
        val verified: List<WarpEndpoint>,
        val attempts: Int,
        val failed: String? = null,
    )

    data class ProbeHit(val endpoint: WarpEndpoint, val rttMs: Long)

    /**
     * Probes one parallel pass of up to [WARP_PREFLIGHT_CANDIDATES] resolved
     * candidates and returns those whose response authenticated, fastest
     * first. Blocks for at most `QUICK_TIMEOUT_MS + timeoutMs` plus bounded
     * hostname resolution.
     *
     * <p>The last known good endpoint is tried alone first so a returning
     * session skips the full pass when the previous edge still answers.
     *
     * <p>Hostnames are resolved before probing and each address becomes its
     * own candidate, so the endpoint reported as verified is the exact literal
     * address the handshake came from. WireGuard's backend prefers IPv4 when
     * a hostname has both families; a hostname-level check could otherwise
     * verify IPv6 and start the tunnel on a dead IPv4 edge.
     */
    fun findVerified(
        meta: WarpMeta,
        persistedEndpoint: WarpEndpoint?,
        keys: WarpSession.HandshakeKeys,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        quickTimeoutMs: Long = QUICK_TIMEOUT_MS,
        plan: List<WarpEndpoint> = warpCandidatePlan(meta, persistedEndpoint),
        resolveHost: (String) -> List<String> = ::lookupHostAddresses,
        probe: (WarpEndpoint, WarpSession.HandshakeKeys, Long) -> ProbeHit? = ::probeOne,
    ): Result {
        val candidates = resolveProbeCandidates(plan, resolveHost = resolveHost)
        var attempts = 0
        var remaining = candidates
        // Fast path: a literal last-known-good edge is tried alone first.
        val lastGood = meta.lastGood?.let { good -> candidates.firstOrNull { it == good } }
        if (lastGood != null) {
            attempts += 1
            val hit = runCatching { probe(lastGood, keys, quickTimeoutMs) }.getOrNull()
            if (hit != null) {
                return Result(listOf(lastGood), attempts)
            }
            remaining = candidates.filter { it != lastGood }
        }
        attempts += remaining.size
        val hits = probeAll(remaining, keys, timeoutMs, probe)
        return Result(
            hits.sortedBy { it.rttMs }.map { it.endpoint }.distinct(),
            attempts,
        )
    }

    /**
     * Grace period after the first answer to collect other replies that are
     * in flight (alternate edges to fall back on), without letting a silent
     * candidate hold a pass that already found a working edge.
     */
    private const val FIRST_HIT_GRACE_MS = 600L

    private fun probeAll(
        candidates: List<WarpEndpoint>,
        keys: WarpSession.HandshakeKeys,
        timeoutMs: Long,
        probe: (WarpEndpoint, WarpSession.HandshakeKeys, Long) -> ProbeHit?,
    ): List<ProbeHit> {
        if (candidates.isEmpty()) return emptyList()
        val pool = Executors.newFixedThreadPool(candidates.size) { runnable ->
            Thread(runnable, "vega-warp-probe").apply { isDaemon = true }
        }
        val completion = ExecutorCompletionService<ProbeHit?>(pool)
        return try {
            candidates.forEach { endpoint ->
                completion.submit { runCatching { probe(endpoint, keys, timeoutMs) }.getOrNull() }
            }
            val deadline = System.nanoTime() + (timeoutMs + 500L) * 1_000_000L
            val hits = ArrayList<ProbeHit>()
            var completed = 0
            var graceDeadline = Long.MAX_VALUE
            while (completed < candidates.size) {
                val until = if (hits.isEmpty()) deadline else minOf(graceDeadline, deadline)
                val leftMs = (until - System.nanoTime()) / 1_000_000L
                if (leftMs <= 0L) break
                // Collect in completion order: a slow or hung candidate never
                // delays results that are ready.
                val future = completion.poll(leftMs, TimeUnit.MILLISECONDS) ?: break
                completed++
                val hit = runCatching { future.get() }.getOrNull() ?: continue
                hits.add(hit)
                if (hits.size == 1) {
                    graceDeadline = System.nanoTime() + FIRST_HIT_GRACE_MS * 1_000_000L
                }
                // Enough verified fallbacks for every tunnel attempt; no need
                // to wait out the grace period for more.
                if (hits.size >= WARP_MAX_VERIFIED_ATTEMPTS) break
            }
            hits
        } finally {
            pool.shutdownNow()
        }
    }

    /**
     * Sends one WireGuard initiation to [endpoint] and waits for a verified
     * response. Returns null on timeout, address failure, a cookie reply only,
     * or a response that fails MAC/decryption checks.
     */
    private fun probeOne(
        endpoint: WarpEndpoint,
        keys: WarpSession.HandshakeKeys,
        timeoutMs: Long,
    ): ProbeHit? {
        val addresses = runCatching { InetAddress.getAllByName(endpoint.host).toList() }
            .getOrElse {
                Log.i(TAG, "preflight DNS failed for ${endpoint.label()}: ${it.javaClass.simpleName}")
                return null
            }
        if (addresses.isEmpty()) return null
        // A resolved candidate is a literal IP and reaches here with one
        // address. The multi-address path remains for a hostname whose lookup
        // failed during expansion and is probed as-is, preferring IPv4 the
        // way WireGuard's own resolver does.
        val ordered = addresses.sortedBy { it.address.size }
        val senderIndex = RANDOM.nextInt()
        val seed = ByteArray(32).also { RANDOM.nextBytes(it) }
        val nowMs = System.currentTimeMillis()
        val init = WarpHandshake.createInitiation(
            privateKey = keys.privateKey,
            publicKey = keys.publicKey,
            peerPublicKey = keys.peerPublicKey,
            senderIndex = senderIndex,
            ephemeralSeed = seed,
            timestampSeconds = nowMs / 1000L,
            timestampNanos = ((nowMs % 1000L) * 1_000_000L).toInt(),
        )
        // One socket per candidate address until one answers. All addresses
        // share one deadline so an address that fails instantly (no IPv6
        // route) leaves the full timeout to the next one.
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        for (address in ordered.take(3)) {
            val socket = DatagramSocket()
            try {
                socket.connect(InetSocketAddress(address, endpoint.port))
                val started = System.nanoTime()
                socket.send(DatagramPacket(init.packet, init.packet.size))
                val buf = ByteArray(256)
                while (true) {
                    val leftMs = ((deadline - System.nanoTime()) / 1_000_000L).toInt()
                    if (leftMs <= 0) break
                    socket.soTimeout = leftMs
                    val packet = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(packet)
                    } catch (_: SocketTimeoutException) {
                        break
                    }
                    val response = buf.copyOf(packet.length)
                    if (WarpHandshake.verifyResponse(
                            init, keys.privateKey, keys.publicKey, keys.peerPublicKey, response,
                        )
                    ) {
                        val rtt = (System.nanoTime() - started) / 1_000_000L
                        return ProbeHit(endpoint, rtt)
                    }
                    // Type 3 cookie or garbage: keep waiting for a real
                    // response until the deadline.
                }
            } catch (e: Throwable) {
                Log.i(TAG, "preflight ${endpoint.label()} -> ${address.hostAddress} failed: ${e.javaClass.simpleName}")
            } finally {
                runCatching { socket.close() }
            }
        }
        return null
    }
}

/** True for an IPv4 dotted literal or any IPv6 literal (which contains ':'). */
internal fun looksLikeIpLiteral(host: String): Boolean =
    host.contains(':') || (host.isNotEmpty() && host.all { it.isDigit() || it == '.' })

/**
 * Resolves hostname candidates to literal addresses, IPv4 first, and expands
 * them to individual probe endpoints. Literal candidates pass through
 * untouched. Expansion stops as soon as enough candidates exist for one
 * preflight pass, so a long seed list never triggers extra DNS lookups. A
 * hostname whose lookup fails is kept as-is and fails during the probe.
 *
 * <p>Every lookup is bounded by [resolveTimeoutMs]. The whole preflight runs
 * precisely when the device's resolvers are slow, so one hanging lookup must
 * not be able to stall the literal candidates.
 */
internal fun resolveProbeCandidates(
    plan: List<WarpEndpoint>,
    limit: Int = WARP_PREFLIGHT_CANDIDATES,
    resolveTimeoutMs: Long = 1_000L,
    resolveHost: (String) -> List<String> = ::lookupHostAddresses,
): List<WarpEndpoint> {
    val out = LinkedHashSet<WarpEndpoint>(limit)
    if (plan.none { !looksLikeIpLiteral(it.host) }) {
        for (endpoint in plan) {
            if (out.size >= limit) break
            out.add(endpoint)
        }
        return out.toList()
    }
    val resolver = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "vega-warp-dns").apply { isDaemon = true }
    }
    val cache = HashMap<String, List<String>>()
    try {
        for (endpoint in plan) {
            if (out.size >= limit) break
            if (looksLikeIpLiteral(endpoint.host)) {
                out.add(endpoint)
                continue
            }
            val hosts = cache.getOrPut(endpoint.host) {
                resolveBounded(endpoint.host, resolveTimeoutMs, resolver, resolveHost)
            }
            if (hosts.isEmpty()) {
                out.add(endpoint)
            } else {
                for (host in hosts) {
                    if (out.size >= limit) break
                    out.add(WarpEndpoint(host, endpoint.port))
                }
            }
        }
    } finally {
        resolver.shutdownNow()
    }
    return out.toList()
}

private fun resolveBounded(
    host: String,
    timeoutMs: Long,
    resolver: java.util.concurrent.ExecutorService,
    resolveHost: (String) -> List<String>,
): List<String> {
    val future = resolver.submit<List<String>> { resolveHost(host) }
    return try {
        future.get(timeoutMs, TimeUnit.MILLISECONDS).orEmpty()
            .filter { it.isNotBlank() && looksLikeIpLiteral(it) }
            .distinct()
            .sortedBy { if (it.contains(':')) 1 else 0 } // IPv4 first, as WireGuard does
            .take(3)
    } catch (_: java.util.concurrent.TimeoutException) {
        future.cancel(true)
        emptyList()
    } catch (_: Throwable) {
        emptyList()
    }
}

/**
 * Resolves [host] to literal IP strings with IPv4 addresses first, matching
 * the preference in WireGuard's InetEndpoint.getResolved().
 */
internal fun lookupHostAddresses(host: String): List<String> =
    InetAddress.getAllByName(host).toList()
        .sortedBy { it.address.size }
        .mapNotNull { it.hostAddress }
        .filter { it.isNotBlank() }
