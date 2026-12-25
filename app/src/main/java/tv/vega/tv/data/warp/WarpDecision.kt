package tv.vega.tv.data.warp

/** WARP must beat the direct path by at least this factor to be kept. */
const val WARP_SPEED_MARGIN = 1.3

/**
 * A stream slower than this through every resolver (KB/s) would buffer on a
 * TV: 600 KB/s is about 4.8 Mbit/s, the bitrate of a 1080p stream.
 */
const val WARP_SLOW_KBPS = 600.0

/**
 * True only when the stream is slow through ALL DNS resolvers, i.e. no
 * resolver delivered at least [slowKbps].
 *
 * A failed probe is 0.0 / non-finite and counts as slow. When no resolver
 * measured anything the path is not known to be fast, so WARP may be tried.
 */
fun shouldTryWarp(dnsSpeedsKbps: List<Double>, slowKbps: Double = WARP_SLOW_KBPS): Boolean {
    if (!(slowKbps > 0.0)) return false
    val best = dnsSpeedsKbps.filter { it.isFinite() }.maxOrNull() ?: return true
    return best < slowKbps
}

/**
 * Pure path decision for the player's WARP comparison.
 *
 * Both arguments are KB/s measured by the same bounded probe. A failed probe
 * is 0.0; WARP is kept only when it actually delivered data and either the
 * direct probe also failed or WARP is clearly faster than direct.
 */
fun shouldKeepWarp(directKbps: Double, warpKbps: Double): Boolean {
    if (!directKbps.isFinite() || !warpKbps.isFinite()) return false
    if (warpKbps <= 0.0) return false
    if (directKbps <= 0.0) return true
    return warpKbps > directKbps * WARP_SPEED_MARGIN
}

/** What the player badge shows about the WARP tunnel. */
enum class WarpPhase { CHECKING, CONNECTING, CONNECTED, NOT_NEEDED, NOT_CONNECTED }

/**
 * A stall re-runs WARP only after a settled verdict that left no tunnel. An
 * assessment already in flight must finish (restarting it would discard the
 * measurement, consent or probe), and a connected tunnel is never torn down.
 */
fun shouldRetryWarpOnStall(phase: WarpPhase?): Boolean =
    phase == WarpPhase.NOT_NEEDED || phase == WarpPhase.NOT_CONNECTED

/**
 * Persistent WARP indicator state. [detail] is a short human reason or the
 * measured speeds, shown next to the phase label.
 */
data class WarpUiState(val phase: WarpPhase, val detail: String) {
    val label: String
        get() = when (phase) {
            WarpPhase.CHECKING -> "WARP: checking stream…"
            WarpPhase.CONNECTING -> "WARP: connecting…"
            WarpPhase.CONNECTED -> "WARP: connected"
            WarpPhase.NOT_NEEDED -> "WARP: not connected"
            WarpPhase.NOT_CONNECTED -> "WARP: not connected"
        }
}

/** One-line DNS score list such as "current 320 KB/s · system failed". */
fun formatDnsSpeeds(speeds: List<Pair<String, Double>>): String {
    if (speeds.isEmpty()) return "no resolver measured"
    return speeds.joinToString(" · ") { (label, kbps) ->
        if (kbps.isFinite() && kbps > 0.0) "$label ${kbps.toInt()} KB/s" else "$label failed"
    }
}
