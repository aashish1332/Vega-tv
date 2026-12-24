package tv.vega.tv.data.warp

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** True when [url] names an HLS playlist (including signed URLs with a query). */
fun isHlsUrl(url: String): Boolean = url.contains(".m3u8", ignoreCase = true)

/**
 * The next URL to fetch to measure real media bytes behind an HLS URL.
 *
 * [playlist] is true when this is a master-playlist variant that must be
 * parsed once more; false when it is a media segment (or init segment) whose
 * bytes are the actual throughput sample.
 */
data class HlsProbeTarget(val url: String, val playlist: Boolean)

private val URI_ATTRIBUTE = Regex("""URI="([^"]+)"""")
private val BANDWIDTH_ATTRIBUTE = Regex("""BANDWIDTH=(\d+)""")

/**
 * Picks what to request next from [playlist] (served from [baseUrl]):
 * 1. a media segment following `#EXTINF` (the real video throughput sample),
 * 2. the `#EXT-X-MAP` init segment when there is no `#EXTINF` yet,
 * 3. the highest-`BANDWIDTH` master variant, or
 * 4. the first plain URI for a bare segment list.
 *
 * Returns null for an empty or unparseable playlist.
 */
fun nextHlsProbeTarget(baseUrl: String, playlist: String): HlsProbeTarget? {
    val base = baseUrl.toHttpUrlOrNull() ?: return null
    fun resolve(uri: String): String? =
        uri.trim().takeIf { it.isNotEmpty() && !it.startsWith("#") }
            ?.let { base.resolve(it)?.toString() }

    var afterExtinf = false
    var afterStreamInf: Long? = null
    var segment: String? = null
    var map: String? = null
    var firstVariant: String? = null
    var bestVariant: String? = null
    var bestBandwidth = -1L
    var plain: String? = null

    for (raw in playlist.lineSequence()) {
        val line = raw.trim()
        if (line.isEmpty()) continue
        if (line.startsWith("#")) {
            when {
                line.startsWith("#EXTINF") -> {
                    afterExtinf = true
                    afterStreamInf = null
                }
                line.startsWith("#EXT-X-STREAM-INF") -> {
                    afterExtinf = false
                    afterStreamInf = BANDWIDTH_ATTRIBUTE.find(line)
                        ?.groupValues?.get(1)?.toLongOrNull() ?: -1L
                }
                line.startsWith("#EXT-X-MAP") && map == null -> {
                    map = URI_ATTRIBUTE.find(line)?.groupValues?.get(1)?.let(::resolve)
                }
            }
            continue
        }
        val url = resolve(line) ?: continue
        if (afterExtinf) {
            if (segment == null) segment = url
            afterExtinf = false
        } else if (afterStreamInf != null) {
            val bandwidth = afterStreamInf
            if (firstVariant == null) firstVariant = url
            if (bandwidth > bestBandwidth) {
                bestBandwidth = bandwidth
                bestVariant = url
            }
            afterStreamInf = null
        } else if (plain == null) {
            plain = url
        }
    }

    return segment?.let { HlsProbeTarget(it, playlist = false) }
        ?: map?.let { HlsProbeTarget(it, playlist = false) }
        ?: (bestVariant ?: firstVariant)?.let { HlsProbeTarget(it, playlist = true) }
        ?: plain?.let { HlsProbeTarget(it, playlist = false) }
}
