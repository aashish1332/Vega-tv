package tv.vega.tv.data.warp

/** A WireGuard UDP endpoint (IP/hostname + port); IPv6 hosts are stored bare. */
data class WarpEndpoint(val host: String, val port: Int) {
    fun label(): String = if (host.contains(':')) "[$host]:$port" else "$host:$port"

    companion object {
        /** Accepts "1.2.3.4:2408", "host:2408" and "[2606:...]:2408"; null otherwise. */
        fun parse(raw: String?): WarpEndpoint? {
            val s = raw?.trim().orEmpty()
            if (s.isEmpty()) return null
            val host: String
            val portStr: String
            if (s.startsWith("[")) {
                val close = s.indexOf(']')
                if (close <= 1 || close + 1 >= s.length || s[close + 1] != ':') return null
                host = s.substring(1, close)
                portStr = s.substring(close + 2)
                if (!host.contains(':')) return null
            } else {
                val colon = s.lastIndexOf(':')
                if (colon <= 0) return null
                host = s.substring(0, colon)
                portStr = s.substring(colon + 1)
                if (host.contains(':') || host.contains('[') || host.contains(']')) return null
            }
            val port = portStr.toIntOrNull() ?: return null
            if (port !in 1..65535) return null
            if (host.isBlank() || host.any { it.isWhitespace() || it == '/' || it == '\\' }) return null
            return WarpEndpoint(host, port)
        }
    }
}

/**
 * What registration learned about edge endpoints, persisted next to the
 * WireGuard INI. Kept separate from the INI so existing profiles can be
 * upgraded in place and so the INI itself stays what WireGuard parses.
 */
data class WarpMeta(
    val registered: List<WarpEndpoint> = emptyList(),
    val lastGood: WarpEndpoint? = null,
) {
    fun encode(): String = buildString {
        appendLine("v1")
        lastGood?.let { appendLine("good=${it.label()}") }
        registered.forEach { appendLine("reg=${it.label()}") }
    }

    companion object {
        fun decode(raw: String?): WarpMeta {
            if (raw.isNullOrBlank()) return WarpMeta()
            var lastGood: WarpEndpoint? = null
            val registered = LinkedHashSet<WarpEndpoint>()
            raw.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.forEach { line ->
                when {
                    line == "v1" -> Unit
                    line.startsWith("good=") -> lastGood = WarpEndpoint.parse(line.removePrefix("good="))
                    line.startsWith("reg=") -> WarpEndpoint.parse(line.removePrefix("reg="))?.let { registered.add(it) }
                }
            }
            return WarpMeta(registered.take(32), lastGood)
        }
    }
}

/**
 * First band of the single preflight pass: port 2408 on the Cloudflare
 * anycast prefixes that answered real WireGuard handshakes fastest and most
 * consistently in live probes (2026-12-29, 25 of 31 probed edges answered;
 * all of these did), plus one IPv6 edge so a path without usable IPv4 is
 * covered even when the candidate list is truncated.
 */
private val WARP_SEED_TOP_2408 = listOf(
    "188.114.97.1:2408",
    "188.114.98.1:2408",
    "162.159.192.4:2408",
    "162.159.192.1:2408",
    "162.159.192.3:2408",
    "188.114.96.2:2408",
    "188.114.99.1:2408",
    "[2606:4700:d0::a29f:c001]:2408",
)

/**
 * Second band: alternate UDP ports (500/1701/4500) on several anycast
 * prefixes, plus an IPv6 edge on an alternate port. When UDP 2408 is filtered
 * these ports still reach WARP, and the IPv6 entry covers a path whose port
 * 2408 is filtered too. Interleaved by port so a prefix truncated to four
 * entries still covers all three alternate ports and both address families.
 * Every entry answered a real handshake in live probes.
 */
private val WARP_SEED_ALT = listOf(
    "188.114.97.1:500",
    "[2606:4700:d0::a29f:c001]:500",
    "188.114.98.1:1701",
    "162.159.192.4:4500",
    "188.114.98.1:500",
    "188.114.97.1:1701",
    "162.159.192.4:500",
    "188.114.98.1:4500",
)

/** Further known edges, behind the single preflight pass and the registered ones. */
private val WARP_SEED_REST = listOf(
    "162.159.192.2:2408",
    "162.159.192.5:2408",
    "162.159.192.6:2408",
    "162.159.192.7:2408",
    "162.159.192.8:2408",
    "162.159.192.9:2408",
    "162.159.192.10:2408",
    "162.159.195.1:2408",
    "162.159.195.2:2408",
    "162.159.195.3:2408",
    "162.159.195.4:2408",
    "162.159.192.1:1701",
    "162.159.192.1:4500",
    "188.114.99.1:1701",
    "188.114.99.1:4500",
    "[2606:4700:d0::a29f:c002]:2408",
    "[2606:4700:d0::a29f:c004]:2408",
    "[2606:4700:d0::a29f:c006]:2408",
)

/**
 * How many candidates one preflight probes. They run in parallel in a single
 * pass and cover the port-2408 anycast edges, alternate UDP ports and IPv6.
 * A second pass would double the worst-case wait for no extra coverage on a
 * network that lets any of these through.
 */
const val WARP_PREFLIGHT_CANDIDATES = 16

/**
 * At most this many tunnel attempts when a preflight handshake succeeded.
 * Verified endpoints come first (fastest first); if fewer than this many
 * verified, the remaining attempts fall back to unverified candidates. Two
 * cover a transient failure on the fastest edge without stretching a failed
 * assessment (each rejected attempt can cost its connect/probe timeouts).
 */
const val WARP_MAX_VERIFIED_ATTEMPTS = 2

/**
 * Without a verified handshake, UDP to WARP is probably blocked (the tunnel
 * would use the same UDP path the probes just found silent), so one real
 * tunnel attempt is the sanity check. More would spend many seconds each on
 * candidates that are probably dead too.
 */
const val WARP_MAX_UNVERIFIED_ATTEMPTS = 1

/**
 * Ordered endpoints for one WARP attempt: last known good first, then the
 * edge registration was assigned to, then Cloudflare's well-known anycast
 * edges: first the UDP-2408 edges and one IPv6 edge, then alternate ports
 * and more IPv6. The default hostname is skipped because its resolved
 * addresses are literal seeds already; custom profile hostnames stay.
 */
private const val DEFAULT_WARP_HOST = "engage.cloudflareclient.com"

fun warpCandidatePlan(
    meta: WarpMeta,
    persistedEndpoint: WarpEndpoint? = null,
): List<WarpEndpoint> {
    val plan = LinkedHashSet<WarpEndpoint>()
    meta.lastGood?.let(plan::add)
    // A custom profile endpoint must not be displaced by Cloudflare's seeds.
    // The default hostname is skipped: it resolves to 162.159.192.1 (IPv4 is
    // preferred by WireGuard) and 2606:4700:d0::a29f:c001, both of which are
    // already literal seed candidates. Probing the name would only add a DNS
    // lookup right when every resolver is known to be slow.
    val customPersisted = persistedEndpoint != null &&
        !persistedEndpoint.host.equals(DEFAULT_WARP_HOST, ignoreCase = true)
    if (customPersisted) {
        plan.add(persistedEndpoint!!)
    }
    val primary = meta.registered.firstOrNull()
    if (primary != null) {
        plan.add(WarpEndpoint(primary.host, 2408))
    }
    WARP_SEED_TOP_2408.forEach { WarpEndpoint.parse(it)?.let(plan::add) }
    // The assigned edge's other registered ports (500/1701/4500) right after
    // the port-2408 band: live probes saw an edge answer on 500 while its
    // 2408 timed out.
    if (primary != null) {
        meta.registered.asSequence()
            .filter { it.host == primary.host && it.port != 2408 }
            .take(3)
            .forEach(plan::add)
    }
    WARP_SEED_ALT.forEach { WarpEndpoint.parse(it)?.let(plan::add) }
    WARP_SEED_REST.forEach { WarpEndpoint.parse(it)?.let(plan::add) }
    // Any remaining registration entries (alternate ports, IPv6, the
    // hostname) come last; they stay available to the tunnel attempt list.
    meta.registered.forEach(plan::add)
    return plan.toList()
}

/**
 * Endpoints to actually try with the tunnel, in order:
 * - verified handshakes first (already ordered fastest-first), then the
 *   first unverified candidates from [plan] if fewer than
 *   [WARP_MAX_VERIFIED_ATTEMPTS] verified, capped at that total. A verified
 *   handshake proves the path now, but one transient failure must not end
 *   the assessment after a single attempt;
 * - when nothing verified, a short prefix of [plan] left for the tunnel to
 *   prove or reject (UDP may be blocked, but a tunnel with its own routing
 *   may still carry it).
 */
fun warpEndpointsToTry(
    plan: List<WarpEndpoint>,
    verified: List<WarpEndpoint>,
): List<WarpEndpoint> {
    val confirmed = verified.distinct()
    if (confirmed.isEmpty()) return plan.distinct().take(WARP_MAX_UNVERIFIED_ATTEMPTS)
    val fallback = plan.distinct().filterNot { it in confirmed }
    return (confirmed + fallback).take(WARP_MAX_VERIFIED_ATTEMPTS)
}

/** Builds the persisted registration candidates from WarpApi's response fields. */
internal fun warpRegisteredEndpoints(
    v4: String?,
    v6: String?,
    host: String?,
    ports: List<Int>,
): List<WarpEndpoint> {
    val out = LinkedHashSet<WarpEndpoint>()
    val portList = (listOf(2408, 500, 1701, 4500) + ports).filter { it in 1..65535 }.distinct()
    val v4Host = v4?.substringBefore(':')?.takeIf { it.isNotBlank() }
    val v6Host = v6?.removePrefix("[")?.substringBefore(']')?.takeIf { it.isNotBlank() }
    val hostOnly = host?.trim()?.let { raw ->
        WarpEndpoint.parse(raw)?.host ?: raw.takeIf {
            it.isNotBlank() && !it.contains(':') && !it.contains('/') && it.none(Char::isWhitespace)
        }
    }
    // The API's v4 field is the edge it assigned this registration to; try
    // that edge on every published port first (order: 2408, then the rest).
    if (v4Host != null) portList.forEach { out.add(WarpEndpoint(v4Host, it)) }
    // The hostname is kept for future edge changes, but after the explicit
    // anycast seeds the planner adds, never before them.
    if (hostOnly != null && !hostOnly.equals(v4Host, ignoreCase = true)) {
        portList.forEach { out.add(WarpEndpoint(hostOnly, it)) }
    }
    if (v6Host != null) portList.forEach { out.add(WarpEndpoint(v6Host, it)) }
    return out.toList()
}
