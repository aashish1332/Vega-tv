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
 * How long playback may wait for the first WARP verdict before starting the
 * direct path. It covers measuring resolvers plus a short tunnel proof, not
 * the VPN consent dialog (the user decides how long that stays up): after
 * this the stream starts direct, and a later CONNECTED verdict re-prepares it
 * through the tunnel.
 */
const val WARP_PLAYBACK_HEAD_START_MS = 12_000L

/**
 * After a verdict, does playback already prepared for [link] need to be
 * re-prepared because the path it started on is not the chosen one?
 *
 * Direct playback started while WARP was still being proved must be rebuilt
 * once WARP is connected. A playback started on WARP must be rebuilt when the
 * tunnel was dropped. Nothing to do when [link] was not prepared yet: the
 * playback effect starts on the final path by itself.
 */
fun warpNeedsPlaybackReload(
    verdict: WarpPhase,
    preparedForLink: String?,
    preparedWithWarp: Boolean,
    link: String,
): Boolean {
    if (link.isBlank() || preparedForLink != link) return false
    return preparedWithWarp != (verdict == WarpPhase.CONNECTED)
}

/**
 * While WARP is configured and its verdict for [link] is still pending (or a
 * connected verdict has not yet been turned into a WARP playback), a playback
 * error or a slow-buffer failover is the broken direct path talking: it must
 * not abandon the stream WARP is fixing. Once a verdict is settled and
 * playback uses that path, ordinary failover resumes.
 *
 * [preparedAtRev] is the reload revision the last successful prepare for
 * [link] was started at, and [reloadRev] the latest one requested. They differ
 * exactly while a connected verdict's re-prepare is still pending. If the
 * re-prepare already ran and the tunnel was not up (so it prepared direct),
 * failover is not held: there is nothing left for WARP to switch to.
 */
fun shouldHoldFailover(
    warpConfigured: Boolean,
    verdictForLink: String?,
    link: String,
    phase: WarpPhase?,
    preparedForLink: String?,
    preparedAtRev: Int,
    reloadRev: Int,
): Boolean {
    if (!warpConfigured) return false
    if (link.isBlank()) return false
    if (verdictForLink != link) return true
    if (phase != WarpPhase.CONNECTED) return false
    return preparedForLink != link || preparedAtRev != reloadRev
}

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
